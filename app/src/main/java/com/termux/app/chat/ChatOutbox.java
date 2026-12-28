package com.termux.app.chat;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.LongSupplier;

/**
 * The prompts written in the Chat View that are not known to have arrived. They are kept on disk (see
 * {@link ChatOutboxStore}), so none is lost with the app's process.
 *
 * <p>The Chat View sends the prompts of the conversation it shows. All others are sent from here: when the host has a
 * live connection (see {@link ChatSessionHub}), one after the other, in the order written. A prompt has at most one
 * {@link Prompt#owner} that works on it.
 *
 * <p>No prompt is typed twice. That one is on its way is on disk before it leaves the phone, so after a restart only
 * one that certainly never left is sent just like that. For the others the daemon is asked by the prompt's id first,
 * and it types a prompt with an id it has seen only once. On the main thread only.
 */
public final class ChatOutbox {

    enum State {
        /** It never left the phone. */
        WAITING,
        /** It went out, and there is no answer yet. */
        DISPATCHED,
        /** It went out, and nothing can tell whether it arrived but the conversation. */
        UNSURE,
        /** It did not arrive. */
        FAILED
    }

    static final class Prompt {
        /** The operation id it is sent with, each time: the daemon types it only once. */
        @NonNull final String id;
        /** Where its host is reached, which may change between SSH and the {@link ChatGateway}. */
        @NonNull private String endpoint;
        /** The name of its host, empty when it is not known. */
        @NonNull private String host;
        @NonNull String sessionId;
        /** Its conversation is on the way to this host, or has gone there; null while it is not. */
        @Nullable private String nextHost;
        /** What the conversation is called there. */
        @Nullable private String nextSession;
        /** Since when that host is looked for (uptime); 0 while it is not. */
        private long lookingSinceMs;
        /** The bubble's text (agent syntax), and what goes to the daemon. */
        @NonNull final String shown;
        @NonNull final String text;
        final boolean clearFirst;
        @Nullable final String replaces;
        final long writtenAtMs;
        private long dispatchedAtMs;
        @NonNull State state = State.WAITING;
        /** Of a failed or unsure one: why. */
        @NonNull String reason = "";
        /** Null until read from disk, see {@link #withFiles}. */
        @Nullable List<ChatPromptFile> files;
        @NonNull private JSONArray described = new JSONArray();
        @Nullable private Object owner;
        private int tries;
        /** Not to be tried before this (uptime). */
        private long notBeforeMs;

        private Prompt(@NonNull String id, @NonNull String endpoint, @NonNull String host, @NonNull String sessionId,
                       @NonNull String shown, @NonNull String text, boolean clearFirst, @Nullable String replaces,
                       long writtenAtMs) {
            this.id = id;
            this.endpoint = endpoint;
            this.host = host;
            this.sessionId = sessionId;
            this.shown = shown;
            this.text = text;
            this.clearFirst = clearFirst;
            this.replaces = replaces;
            this.writtenAtMs = writtenAtMs;
        }

        @NonNull
        private JSONObject toJson() {
            try {
                return new JSONObject().put("id", id).put("endpoint", endpoint).put("host", host)
                    .put("session", sessionId).put("shown", shown).put("text", text).put("clearFirst", clearFirst).put("replaces", replaces)
                    .put("writtenAt", writtenAtMs).put("dispatchedAt", dispatchedAtMs).put("state", state.name())
                    .put("reason", reason).put("files", described).put("nextHost", nextHost)
                    .put("nextSession", nextSession);
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
        }

        @Nullable
        private static Prompt fromJson(@NonNull JSONObject o) {
            try {
                Prompt p = new Prompt(o.getString("id"), o.getString("endpoint"), o.optString("host"),
                    o.getString("session"), o.getString("shown"), o.getString("text"), o.optBoolean("clearFirst"),
                    o.isNull("replaces") ? null : o.getString("replaces"), o.getLong("writtenAt"));
                p.dispatchedAtMs = o.optLong("dispatchedAt");
                p.state = State.valueOf(o.getString("state"));
                p.reason = o.optString("reason");
                p.nextHost = o.isNull("nextHost") ? null : o.getString("nextHost");
                p.nextSession = o.isNull("nextSession") ? null : o.getString("nextSession");
                p.described = o.getJSONArray("files");
                if (p.described.length() == 0) p.files = Collections.emptyList();
                return p;
            } catch (JSONException | IllegalArgumentException e) {
                return null;
            }
        }
    }

    /** Hears of what happens to a prompt while it is worked on here, not of what the Chat View does itself. */
    interface Listener {
        /** Its state changed, or it was read from disk. */
        void onPromptChanged(@NonNull Prompt prompt);

        /** The agent has it. It is not in here any more. */
        void onPromptSent(@NonNull Prompt prompt);
    }

    /** The connected hosts. */
    interface Hosts {
        /** The conversations of {@code endpoint}, null while there is no live connection to it. */
        @Nullable List<ChatModels.Session> sessions(@NonNull String endpoint);

        @NonNull ChatClient client(@NonNull String endpoint);

        /** Where {@code host} is reached now, when that is not at {@code endpoint} any more; else {@code endpoint}. */
        @NonNull String reach(@NonNull String endpoint, @NonNull String host);

        /** The endpoint of a connected host by its name, or null. */
        @Nullable default String endpointOf(@NonNull String host) {
            return null;
        }

        /** Where a conversation that is not at its host any more was moved to: host and session; null when unknown. */
        @Nullable default String[] gone(@NonNull String endpoint, @NonNull String host, @NonNull String sessionId) {
            return null;
        }

        /** Whether connections are to be kept up, also without the app on screen. */
        void keepWatch(boolean on);
    }

    /** The daemon remembers the ids of the last hour: one it does not know from before that may have been typed. */
    static final long DAEMON_REMEMBERS_MS = 50 * 60_000L;
    /** A prompt nobody sent again or deleted is dropped after this long. */
    static final long KEEP_MS = 30 * 24 * 60 * 60_000L;
    /** One the agent got but never records, such as a command. */
    static final long KEEP_UNSURE_MS = 24 * 60 * 60_000L;
    /** How long the host a conversation was moved to may be without a connection. */
    static final long FOLLOW_MS = 60_000L;
    static final String AWAY_TOO_LONG = "The connection was away for too long";
    static final String NOT_RECORDED = "The agent has not recorded it yet. It may still arrive.";

    @Nullable private static ChatOutbox instance;

    @NonNull
    static ChatOutbox get(@NonNull Context context) {
        if (instance == null) {
            ChatOutbox outbox = new ChatOutbox(
                new ChatOutboxStore(new File(context.getApplicationContext().getNoBackupFilesDir(), "chat-outbox")),
                new HubHosts(), System::currentTimeMillis);
            ChatSessionHub.get().addListener(new ChatSessionHub.Listener() {
                @Override
                public void onSessionsChanged() {
                    outbox.pump();
                }

                @Override
                public void onSessionReplaced(@NonNull String endpointUrl, @NonNull String oldId,
                                              @NonNull String newId, @NonNull String paneId) {
                    outbox.moveSession(oldId, newId);
                }
            });
            instance = outbox;
        }
        return instance;
    }

    /** Reads what an earlier process left, so that it goes out without the Chat View being opened. */
    public static void start(@NonNull Context context) {
        get(context);
    }

    private static final class HubHosts implements Hosts {
        private static final String OWNER = "outbox";
        private final Map<String, ChatClient> clients = new HashMap<>();

        @Nullable
        @Override
        public List<ChatModels.Session> sessions(@NonNull String endpoint) {
            return ChatSessionHub.get().liveSessions(endpoint);
        }

        @NonNull
        @Override
        public ChatClient client(@NonNull String endpoint) {
            ChatClient client = clients.get(endpoint);
            if (client == null) {
                client = new ChatClient(endpoint, ChatSessionHub.get().token());
                clients.put(endpoint, client);
            }
            return client;
        }

        @NonNull
        @Override
        public String reach(@NonNull String endpoint, @NonNull String host) {
            return ChatSessionHub.get().reach(endpoint, host);
        }

        @Nullable
        @Override
        public String endpointOf(@NonNull String host) {
            return ChatSessionHub.get().endpointOf(host);
        }

        @Nullable
        @Override
        public String[] gone(@NonNull String endpoint, @NonNull String host, @NonNull String sessionId) {
            ChatGateway gateway = ChatGateway.get();
            ChatMove move = gateway.gone(host, endpoint, sessionId);
            return move == null || move.arrived == null ? null
                : new String[] {gateway.labelOf(move.to), move.arrived};
        }

        @Override
        public void keepWatch(boolean on) {
            if (on) {
                ChatSessionHub.get().hold(OWNER);
                return;
            }
            ChatSessionHub.get().stop(OWNER);
            for (ChatClient client : clients.values()) client.shutdown();
            clients.clear();
        }
    }

    private final ChatOutboxStore store;
    private final Hosts hosts;
    private final LongSupplier clock;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    /** In the order written. */
    private final Map<String, Prompt> prompts = new LinkedHashMap<>();
    private final Runnable pump = this::pump;
    /** The conversation on screen, whose waiting prompts the Chat View sends. */
    @Nullable private Object viewer;
    @Nullable private String shownEndpoint;
    @Nullable private String shownHost;
    @Nullable private String shownSession;
    private boolean watching;

    ChatOutbox(@NonNull ChatOutboxStore store, @NonNull Hosts hosts, @NonNull LongSupplier clock) {
        this.store = store;
        this.hosts = hosts;
        this.clock = clock;
        store.load(this::onLoaded);
    }

    private void onLoaded(@NonNull List<JSONObject> stored) {
        List<Prompt> old = new ArrayList<>();
        for (JSONObject o : stored) {
            Prompt p = Prompt.fromJson(o);
            if (p == null || prompts.containsKey(p.id)) continue;
            long keep = p.state == State.UNSURE ? KEEP_UNSURE_MS : KEEP_MS;
            if (clock.getAsLong() - p.writtenAtMs > keep) store.remove(p.id); else old.add(p);
        }
        if (old.isEmpty()) return;
        Collections.sort(old, (a, b) -> Long.compare(a.writtenAtMs, b.writtenAtMs));
        List<Prompt> written = new ArrayList<>(prompts.values());
        prompts.clear();
        for (Prompt p : old) prompts.put(p.id, p);
        for (Prompt p : written) prompts.put(p.id, p);
        for (Prompt p : old) changed(p);
        pump();
    }

    void addListener(@NonNull Listener listener) {
        listeners.add(listener);
    }

    void removeListener(@NonNull Listener listener) {
        listeners.remove(listener);
    }

    /** A new prompt, on disk from now on; {@code owner} sends it. {@code id}: null for a new one. */
    @NonNull
    Prompt add(@Nullable String id, @NonNull String endpoint, @Nullable String host, @NonNull String sessionId,
               @NonNull String shown, @NonNull String text, @NonNull List<ChatPromptFile> files, boolean clearFirst,
               @Nullable String replaces, @NonNull Object owner) {
        Prompt p = new Prompt(id != null ? id : UUID.randomUUID().toString(), endpoint,
            host != null ? host : "", sessionId, shown, text, clearFirst, replaces, clock.getAsLong());
        p.files = Collections.unmodifiableList(new ArrayList<>(files));
        try {
            p.described = ChatOutboxStore.describe(p.files);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        p.owner = owner;
        prompts.put(p.id, p);
        store.add(p.id, p.toJson(), p.files);
        return p;
    }

    /** It arrived, or the user took it back: it is forgotten, and nothing more is done for it. */
    void remove(@NonNull Prompt p) {
        if (prompts.get(p.id) != p) return;
        prompts.remove(p.id);
        store.remove(p.id);
        p.owner = null;
        schedule();
    }

    boolean holds(@NonNull Prompt p) {
        return prompts.get(p.id) == p;
    }

    /** The prompts of a conversation, in the order written. */
    @NonNull
    List<Prompt> of(@NonNull String endpoint, @Nullable String host, @NonNull String sessionId) {
        List<Prompt> found = new ArrayList<>();
        for (Prompt p : prompts.values()) {
            if (p.sessionId.equals(sessionId) && isOn(p, endpoint, host)) found.add(p);
        }
        return found;
    }

    private static boolean isOn(@NonNull Prompt p, @Nullable String endpoint, @Nullable String host) {
        return p.endpoint.equals(endpoint) || (!p.host.isEmpty() && ChatSessionResolver.sameHost(p.host, host));
    }

    /** Whether one written before {@code p} in its conversation is still on its way: {@code p} stays behind it. */
    boolean isBehindAnother(@NonNull Prompt p) {
        for (Prompt other : prompts.values()) {
            if (other == p) return false;
            if (other.sessionId.equals(p.sessionId) && isOn(other, p.endpoint, p.host)
                && (other.owner != null || other.state == State.DISPATCHED)) return true;
        }
        return false;
    }

    /** How long ago it was written. A clock that was set back says nothing: then it counts as old. */
    long ageMs(@NonNull Prompt p) {
        return since(p.writtenAtMs);
    }

    private long since(long atMs) {
        long ms = clock.getAsLong() - atMs;
        return ms < -5_000L ? Long.MAX_VALUE : Math.max(0, ms);
    }

    /** Whether the daemon, when it says that it does not know {@code p}, can be believed. */
    boolean isRemembered(@NonNull Prompt p) {
        return since(p.dispatchedAtMs) <= DAEMON_REMEMBERS_MS;
    }

    /** {@code owner} works on it from now on; false when somebody else does. */
    boolean take(@NonNull Prompt p, @NonNull Object owner) {
        if (!holds(p) || (p.owner != null && p.owner != owner)) return false;
        p.owner = owner;
        return true;
    }

    /** Whoever worked on it does not any more. */
    void release(@NonNull Prompt p) {
        p.owner = null;
        schedule();
    }

    void releaseAll(@NonNull Object owner) {
        for (Prompt p : prompts.values()) if (p.owner == owner) p.owner = null;
        if (viewer == owner) {
            viewer = null;
            shownEndpoint = null;
            shownHost = null;
            shownSession = null;
        }
        schedule();
    }

    /** The conversation that {@code viewer} has on screen; null when it shows none. */
    void setShown(@NonNull Object viewer, @Nullable String endpoint, @Nullable String host, @Nullable String sessionId) {
        this.viewer = viewer;
        shownEndpoint = endpoint;
        shownHost = host;
        shownSession = sessionId;
        schedule();
    }

    private boolean isShown(@NonNull Prompt p) {
        return p.sessionId.equals(shownSession) && isOn(p, shownEndpoint, shownHost);
    }

    /** Runs {@code send} once it is on disk that {@code p} is on its way, unless it was taken back by then. */
    void dispatch(@NonNull Prompt p, @NonNull Runnable send) {
        p.state = State.DISPATCHED;
        p.dispatchedAtMs = clock.getAsLong();
        store.update(p.id, p.toJson(), () -> {
            if (holds(p)) send.run();
        });
    }

    /** It never left the phone (after all). */
    void setWaiting(@NonNull Prompt p) {
        set(p, State.WAITING, "");
    }

    void setFailed(@NonNull Prompt p, @NonNull String reason, boolean unsure) {
        set(p, unsure ? State.UNSURE : State.FAILED, reason);
    }

    private void set(@NonNull Prompt p, @NonNull State state, @NonNull String reason) {
        if (!holds(p)) return;
        p.state = state;
        p.reason = reason;
        p.owner = null;
        store.update(p.id, p.toJson(), null);
        schedule();
    }

    /** The daemon gave a conversation another id. */
    void moveSession(@NonNull String oldId, @NonNull String newId) {
        if (oldId.equals(newId)) return;
        for (Prompt p : prompts.values()) {
            if (!p.sessionId.equals(oldId)) continue;
            p.sessionId = newId;
            store.update(p.id, p.toJson(), null);
        }
        schedule();
    }

    /** Runs {@code then} when the files of {@code p} are in memory. */
    void withFiles(@NonNull Prompt p, @NonNull Runnable then) {
        if (p.files != null) {
            then.run();
            return;
        }
        store.readFiles(p.id, p.described, files -> {
            if (!holds(p)) return;
            if (p.files == null) {
                p.files = Collections.unmodifiableList(files);
                if (files.size() < p.described.length() && p.state == State.WAITING) {
                    // Not without its attachments
                    setFailed(p, "An attachment could not be read", false);
                    changed(p);
                }
            }
            then.run();
        });
    }

    private void changed(@NonNull Prompt p) {
        for (Listener l : listeners) l.onPromptChanged(p);
    }

    private void schedule() {
        main.removeCallbacks(pump);
        main.post(pump);
    }

    /** Looks what can be done now: nothing runs while no prompt waits for anything. */
    private void pump() {
        main.removeCallbacks(pump);
        boolean wanted = false;
        long now = SystemClock.uptimeMillis();
        long next = Long.MAX_VALUE;
        // One at a time per host, and none before an earlier one of its conversation
        Set<String> busyHosts = new HashSet<>();
        Set<String> busySessions = new HashSet<>();
        for (Prompt p : new ArrayList<>(prompts.values())) {
            if (p.owner == null && (p.state == State.WAITING || p.state == State.DISPATCHED)) {
                String endpoint = hosts.reach(p.endpoint, p.host);
                if (!endpoint.equals(p.endpoint)) {
                    p.endpoint = endpoint;
                    store.update(p.id, p.toJson(), null);
                }
            }
            if (follow(p, now)) {
                next = Math.min(next, p.lookingSinceMs + FOLLOW_MS + 1);
                wanted = true;
                continue;
            }
            if (p.owner != null) {
                if (p.owner == this) busyHosts.add(p.endpoint); else busySessions.add(p.sessionId);
                wanted |= p.owner == this;
                continue;
            }
            if (p.state == State.WAITING) {
                if (isShown(p)) continue;
                long left = ChatSendTracking.WAIT_MAX_MS - ageMs(p);
                if (left < 0) {
                    setFailed(p, AWAY_TOO_LONG, false);
                    changed(p);
                    continue;
                }
                next = Math.min(next, now + left + 1);
            } else if (p.state != State.DISPATCHED) {
                continue;
            }
            // After the daemon's hour there is no hurry: it is asked when the host is connected anyway
            wanted |= p.state == State.WAITING || isRemembered(p);
            if (busyHosts.contains(p.endpoint) || busySessions.contains(p.sessionId)) continue;
            if (p.notBeforeMs > now) {
                next = Math.min(next, p.notBeforeMs);
                busySessions.add(p.sessionId);
                continue;
            }
            List<ChatModels.Session> sessions = hosts.sessions(p.endpoint);
            if (sessions == null || (p.state == State.WAITING && !hasSession(sessions, p.sessionId))) continue;
            p.owner = this;
            busyHosts.add(p.endpoint);
            if (p.state == State.WAITING) send(p); else ask(p);
        }
        if (next != Long.MAX_VALUE) main.postAtTime(pump, next);
        if (wanted != watching) {
            watching = wanted;
            hosts.keepWatch(wanted);
        }
    }

    /**
     * A conversation that was moved to another host takes its prompts along, except one that may have been typed here:
     * the other host does not know its id, so this one is asked first. True while the other host is looked for.
     */
    private boolean follow(@NonNull Prompt p, long now) {
        List<ChatModels.Session> sessions = hosts.sessions(p.endpoint);
        if (sessions == null) return false;
        for (ChatModels.Session s : sessions) {
            if (!s.id.equals(p.sessionId)) continue;
            // Until the move is done it can still be called off
            boolean leaves = s.moving != null && s.moving.arrived != null;
            setNext(p, leaves ? s.moving.to : null, leaves ? s.moving.arrived : null);
            return false;
        }
        if (p.nextHost == null) {
            String[] gone = hosts.gone(p.endpoint, p.host, p.sessionId);
            if (gone != null) setNext(p, gone[0], gone[1]);
        }
        if (p.nextHost == null || p.nextSession == null || p.owner != null || p.state == State.DISPATCHED) return false;
        String there = hosts.endpointOf(p.nextHost);
        if (there == null) {
            if (p.lookingSinceMs == 0) p.lookingSinceMs = now;
            if (now - p.lookingSinceMs < FOLLOW_MS) return true;
            if (p.state == State.WAITING) {
                p.state = State.FAILED;
                p.reason = "The conversation was moved to " + p.nextHost + ", which this app does not show";
            }
        }
        p.endpoint = there != null ? there : "";
        p.host = p.nextHost;
        p.sessionId = p.nextSession;
        p.nextHost = null;
        p.nextSession = null;
        p.lookingSinceMs = 0;
        store.update(p.id, p.toJson(), null);
        changed(p);
        return false;
    }

    private void setNext(@NonNull Prompt p, @Nullable String host, @Nullable String session) {
        if (java.util.Objects.equals(host, p.nextHost) && java.util.Objects.equals(session, p.nextSession)) return;
        p.nextHost = host;
        p.nextSession = session;
        p.lookingSinceMs = 0;
        store.update(p.id, p.toJson(), null);
    }

    private static boolean hasSession(@NonNull List<ChatModels.Session> sessions, @NonNull String id) {
        for (ChatModels.Session s : sessions) if (s.id.equals(id)) return true;
        return false;
    }

    private boolean isMine(@NonNull Prompt p) {
        return holds(p) && p.owner == this;
    }

    private void send(@NonNull Prompt p) {
        withFiles(p, () -> {
            if (!isMine(p) || p.files == null) return;
            ChatClient client = hosts.client(p.endpoint);
            ChatPromptUploads.run(client, p.sessionId, p.files, new ChatPromptUploads.Listener() {
                @Override
                public boolean goesOn() {
                    return isMine(p);
                }

                @Override
                public void onProgress(long sent, long all) { }

                @Override
                public void onDone(@NonNull List<String> ids) {
                    dispatch(p, () -> deliver(client, p, ids));
                }

                @Override
                public void onFailed(@NonNull String message) {
                    onSendError(p, ChatSendTracking.UPLOAD_FAILED + message);
                }
            });
        });
    }

    private void deliver(@NonNull ChatClient client, @NonNull Prompt p, @NonNull List<String> ids) {
        boolean[] taken = new boolean[1];
        client.sendReportListener = (delivered, queued, steered, verified) -> taken[0] = delivered || queued || steered;
        client.sendMessage(p.sessionId, p.text, ids, true, p.clearFirst, p.replaces, p.id,
            new ChatClient.Callback<Void>() {
                @Override
                public void onSuccess(Void result) {
                    if (isMine(p)) onReport(p, taken[0]);
                }

                @Override
                public void onError(@NonNull String message) {
                    if (isMine(p)) onSendError(p, message);
                }

                @Override
                public void onNotFound(@NonNull String body, @NonNull String message) {
                    if (!isMine(p)) return;
                    String next = ChatSessionResolver.replacedBy(body);
                    if (next == null || next.equals(p.sessionId)) {
                        onSendError(p, "the conversation is gone");
                        return;
                    }
                    moveSession(p.sessionId, next);
                    later(p, State.WAITING);
                }
            });
    }

    private void onReport(@NonNull Prompt p, boolean taken) {
        if (taken) {
            remove(p);
            for (Listener l : listeners) l.onPromptSent(p);
            return;
        }
        // In the agent's composer, but nothing confirms it: the conversation tells
        setFailed(p, NOT_RECORDED, true);
        changed(p);
    }

    private void onSendError(@NonNull Prompt p, @NonNull String message) {
        if (ChatSendTracking.neverLeft(message)) {
            later(p, State.WAITING);
        } else if (ChatSendTracking.mayHaveArrived(message)) {
            later(p, State.DISPATCHED);
        } else {
            setFailed(p, ChatNoticeCard.sentenceCase(ChatSendTracking.reasonOf(message)), false);
            changed(p);
        }
    }

    /** Another try after a while. */
    private void later(@NonNull Prompt p, @NonNull State state) {
        p.notBeforeMs = SystemClock.uptimeMillis() + ChatSendTracking.waitDelayMs(p.tries++);
        set(p, state, "");
        changed(p);
    }

    /** What became of a prompt that went out without an answer. */
    private void ask(@NonNull Prompt p) {
        hosts.client(p.endpoint).fetchSendOutcome(p.id, new ChatClient.Callback<ChatClient.SendOutcome>() {
            @Override
            public void onSuccess(ChatClient.SendOutcome outcome) {
                if (!isMine(p)) return;
                switch (outcome.state) {
                    case RUNNING:
                        p.notBeforeMs = SystemClock.uptimeMillis() + ChatUnansweredSends.AGAIN_MS;
                        release(p);
                        return;
                    case SENT:
                        onReport(p, outcome.delivered || outcome.queued || outcome.steered);
                        return;
                    case FAILED:
                        setFailed(p, ChatNoticeCard.sentenceCase(
                            ChatSendTracking.errorText(outcome.code, outcome.message)), outcome.mayHaveArrived);
                        break;
                    case NEVER_CAME:
                        if (isRemembered(p)) setWaiting(p);
                        else setFailed(p, "The host does not know what became of it", true);
                        break;
                    default:
                        // A daemon that knows no ids: the conversation has to tell
                        setFailed(p, "The connection broke off", true);
                }
                changed(p);
            }

            @Override
            public void onError(@NonNull String message) {
                if (!isMine(p)) return;
                p.notBeforeMs = SystemClock.uptimeMillis() + ChatSendTracking.waitDelayMs(p.tries++);
                release(p);
            }
        });
    }
}
