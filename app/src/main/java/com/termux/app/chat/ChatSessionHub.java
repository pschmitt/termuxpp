package com.termux.app.chat;

import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import dev.pschmitt.termux.shared.termux.TermuxConstants;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * One {@code /v1/events} stream per forwarded daemon socket ({@code $PREFIX/tmp/tpp-chatd-HOST.sock}) while it has
 * an owner: the activity while it is visible, the service while agent notifications are on. Each stream feeds a {@link HostSessionList}, so the sessions of a host and their states are
 * known without asking. A stream reconnects with backoff after an error, and a host whose socket disappears is
 * dropped. New and vanished sockets are noticed by watching the directory (inotify), not by polling. A host
 * whose daemon has no {@code /v1/events} never becomes live; callers then ask {@code /v1/sessions} as before.
 */
public final class ChatSessionHub {
    public interface Listener {
        /** The live sessions of some host changed, or a host became live or stopped being live. Main thread. */
        void onSessionsChanged();

        /** The usage of an endpoint's agents changed (a {@code usage.updated} frame or a fetch). Main thread. */
        default void onUsageChanged(@NonNull String endpointUrl) { }

        /** The daemon gave the session of a pane another id. Main thread; before {@link #onSessionsChanged}. */
        default void onSessionReplaced(@NonNull String endpointUrl, @NonNull String oldId, @NonNull String newId,
                                       @NonNull String paneId) { }
    }

    /** The owner that is somebody at the screen. */
    public static final String ON_SCREEN = "activity";
    private static final String EVENTS_PATH = "/v1/events?deltas=1";
    private static final String UNIX_PREFIX = "unix://";
    private static final long RESCAN_DEBOUNCE_MS = 250;
    private static final long BACKOFF_START_MS = 1000;
    private static final long BACKOFF_MAX_MS = 30000;

    private static final ChatSessionHub INSTANCE = new ChatSessionHub();

    @NonNull
    public static ChatSessionHub get() {
        return INSTANCE;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Feed> feeds = new ConcurrentHashMap<>();
    private final Map<String, Map<String, ChatClient.AgentUsage>> usage = new ConcurrentHashMap<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private String defaultUrl = "";
    @Nullable private String token;
    private final Set<String> owners = new HashSet<>();
    @Nullable private FileObserver observer;

    private final Runnable rescan = new Runnable() {
        @Override
        public void run() {
            if (owners.isEmpty()) return;
            reconcile(true);
        }
    };

    private ChatSessionHub() {
        ChatGateway.get().setListener(new ChatGateway.Listener() {
            @Override
            public void onEndpoints() {
                if (owners.isEmpty()) return;
                reconcile(false);
                notifyChanged();
            }

            @Override
            public void onSessions() {
                tellListeners();
            }

            @Override
            public void onUsage(@NonNull String endpoint, @NonNull Map<String, ChatClient.AgentUsage> usage) {
                putUsage(endpoint, usage);
            }

            @Override
            public void onReplaced(@NonNull String endpoint, @NonNull HostSessionList.Replacement r) {
                for (Listener l : listeners) l.onSessionReplaced(endpoint, r.oldId, r.newId, r.paneId);
            }
        });
    }

    public void addListener(@NonNull Listener listener) {
        listeners.add(listener);
    }

    public void removeListener(@NonNull Listener listener) {
        listeners.remove(listener);
    }

    /**
     * Opens a stream per host socket for {@code owner} and keeps an eye on the socket directory. The streams run
     * until every owner has called {@link #stop(String)}. Call on the main thread.
     */
    public void start(@NonNull String owner, @NonNull String defaultUrl, @Nullable String token) {
        this.defaultUrl = defaultUrl;
        this.token = token;
        boolean first = owners.isEmpty();
        owners.add(owner);
        if (first) watchSockets();
        reconcile(true);
        startGateway();
    }

    /**
     * Keeps the streams up for {@code owner} with the settings of the last {@link #start}, until {@link #stop}.
     * Without one in this process there is nothing to keep up. Call on the main thread.
     */
    void hold(@NonNull String owner) {
        if (!defaultUrl.isEmpty()) start(owner, defaultUrl, token);
    }

    /** The token of the last {@link #start}. */
    @Nullable
    String token() {
        return token;
    }

    /** Drops an owner; closes every stream when it was the last. Call on the main thread. */
    public void stop(@NonNull String owner) {
        if (!owners.remove(owner)) return;
        if (!owners.isEmpty()) {
            startGateway();
            return;
        }
        ChatGateway.get().stop();
        main.removeCallbacks(rescan);
        FileObserver o = observer;
        observer = null;
        if (o != null) o.stopWatching();
        for (Feed feed : feeds.values()) feed.close();
        feeds.clear();
    }

    private void startGateway() {
        boolean sshFirst = false;
        for (Feed feed : feeds.values()) sshFirst |= feed.socketPath != null && !feed.list.isLive();
        ChatGateway.get().start(owners.contains(ON_SCREEN), sshFirst);
    }

    /** Looks again at the sockets when one appears or vanishes: no timer, nothing runs while they stay as they are. */
    private void watchSockets() {
        FileObserver o = new FileObserver(TermuxConstants.TERMUX_TMP_PREFIX_DIR_PATH,
            FileObserver.CREATE | FileObserver.DELETE | FileObserver.MOVED_FROM | FileObserver.MOVED_TO) {
            @Override
            public void onEvent(int event, @Nullable String path) {
                if (path == null || !path.startsWith("tpp-chatd-") || !path.endsWith(".sock")) return;
                main.removeCallbacks(rescan);
                main.postDelayed(rescan, RESCAN_DEBOUNCE_MS);
            }
        };
        observer = o;
        o.startWatching();
    }

    /** The endpoints that have a stream, live or not. Main thread. */
    @NonNull
    public Set<String> endpoints() {
        return new HashSet<>(feeds.keySet());
    }

    /** {@code nudge}: a stream that waits for its next try takes it now. */
    private void reconcile(boolean nudge) {
        Map<String, String> wanted = new LinkedHashMap<>();
        for (String url : ChatClient.discoverEndpoints(defaultUrl)) {
            if (url.startsWith(UNIX_PREFIX)) wanted.put(url, url.substring(UNIX_PREFIX.length()));
            else if (url.startsWith(ChatGateway.ENDPOINT)) wanted.put(url, null);
        }
        boolean dropped = false;
        for (String url : new ArrayList<>(feeds.keySet())) {
            if (!wanted.containsKey(url)) {
                Feed feed = feeds.remove(url);
                if (feed != null) {
                    dropped |= feed.list.isLive();
                    feed.close();
                }
            }
        }
        for (Map.Entry<String, String> e : wanted.entrySet()) {
            Feed existing = feeds.get(e.getKey());
            if (existing == null) {
                Feed feed = new Feed(e.getKey(), e.getValue());
                feeds.put(e.getKey(), feed);
                feed.connect();
            } else if (nudge) {
                existing.nudge();
            }
        }
        if (dropped) notifyChanged();
    }

    private void notifyChanged() {
        Set<String> reached = new HashSet<>();
        for (Feed feed : feeds.values()) {
            String host = feed.socketPath != null && feed.list.isLive() ? feed.list.host() : null;
            if (host != null) reached.add(host);
        }
        ChatGateway.get().setReached(reached);
        tellListeners();
    }

    private void tellListeners() {
        boolean moving = false;
        for (Feed feed : feeds.values()) moving |= feed.socketPath != null && feed.list.isMoving();
        ChatGateway.get().setMoving(moving);
        for (Listener l : listeners) l.onSessionsChanged();
    }

    /** The live sessions of an endpoint, or null when it has no live stream. Safe from any thread. */
    @Nullable
    public List<ChatModels.Session> liveSessions(@NonNull String endpointUrl) {
        return liveSessions(endpointUrl, false);
    }

    /**
     * Like {@link #liveSessions(String)}; with {@code needSummaries} also null when the host's daemon does not
     * send titles, snippets and quick options on the stream, so the caller polls {@code /v1/sessions?summary=1}.
     */
    @Nullable
    public List<ChatModels.Session> liveSessions(@NonNull String endpointUrl, boolean needSummaries) {
        Feed feed = feeds.get(endpointUrl);
        return feed == null ? null : feed.list.sessionsFor(endpointUrl, needSummaries);
    }

    /**
     * The sessions of all hosts, when every socket we know has a live stream (with summaries, if asked for);
     * else null. Safe from any thread.
     */
    @Nullable
    public List<ChatModels.Session> allLiveSessions(boolean needSummaries) {
        if (feeds.isEmpty()) return null;
        List<ChatModels.Session> all = new ArrayList<>();
        for (Map.Entry<String, Feed> e : feeds.entrySet()) {
            List<ChatModels.Session> live = e.getValue().list.sessionsFor(e.getKey(), needSummaries);
            if (live == null) {
                if (isReplaced(e.getKey())) continue;
                return null;
            }
            all.addAll(live);
        }
        return all;
    }

    /** The sessions of the hosts that have a live stream now. */
    @NonNull
    List<ChatModels.Session> liveSessions() {
        List<ChatModels.Session> all = new ArrayList<>();
        for (Map.Entry<String, Feed> e : feeds.entrySet()) {
            List<ChatModels.Session> live = e.getValue().list.sessionsFor(e.getKey(), false);
            if (live != null) all.addAll(live);
        }
        return all;
    }

    /** What is on the shelf of an endpoint's host; null when it is not live or its daemon has no shelf. */
    @Nullable
    public List<ChatShelf.Item> shelf(@Nullable String endpointUrl) {
        Feed feed = endpointUrl == null ? null : feeds.get(endpointUrl);
        return feed == null ? null : feed.list.shelf(endpointUrl);
    }

    /** What is on the shelves of the connected hosts, newest first. */
    @NonNull
    public List<ChatShelf.Item> shelves() {
        List<List<ChatShelf.Item>> all = new ArrayList<>();
        for (Map.Entry<String, Feed> e : feeds.entrySet()) {
            List<ChatShelf.Item> shelf = e.getValue().list.shelf(e.getKey());
            if (shelf != null) all.add(shelf);
        }
        return ChatShelf.merge(all);
    }

    /** Whether this is a dead socket of a host that the gateway reaches: nobody needs to ask it. */
    boolean isReplaced(@NonNull String endpointUrl) {
        Feed feed = feeds.get(endpointUrl);
        if (feed == null || feed.socketPath == null || feed.list.isLive()) return false;
        String host = feed.list.host();
        for (Feed other : feeds.values()) {
            if (other.socketPath == null && other.list.isLive()
                && TerminalFileOpener.sameHost(host, other.list.host())) return true;
        }
        return false;
    }

    /**
     * The endpoint at which {@code host} is reached now: {@code endpoint} itself while it is live or no other is, else
     * the other way to the same daemon (SSH or the {@link ChatGateway}). Main thread.
     */
    @NonNull
    String reach(@NonNull String endpoint, @NonNull String host) {
        if (host.isEmpty() || isLive(endpoint)) return endpoint;
        for (Map.Entry<String, Feed> e : feeds.entrySet()) {
            if (e.getValue().list.isLive() && ChatSessionResolver.sameHost(host, e.getValue().list.host())) {
                return e.getKey();
            }
        }
        return endpoint;
    }

    /** The live endpoint of {@code host}, or null. */
    @Nullable
    String endpointOf(@NonNull String host) {
        for (Map.Entry<String, Feed> e : feeds.entrySet()) {
            if (e.getValue().list.isLive() && ChatSessionResolver.sameHost(host, e.getValue().list.host())) {
                return e.getKey();
            }
        }
        return null;
    }

    /** The host name of a live endpoint, or null. */
    @Nullable
    public String liveHost(@NonNull String endpointUrl) {
        Feed feed = feeds.get(endpointUrl);
        return feed == null || !feed.list.isLive() ? null : feed.list.host();
    }

    /** The usage of an endpoint's agents as last heard (event or fetch), by agent id; null before the first. */
    @Nullable
    public Map<String, ChatClient.AgentUsage> usage(@NonNull String endpointUrl) {
        return usage.get(endpointUrl);
    }

    /** Whether the endpoint's event stream is live: usage changes then arrive as events, without asking. */
    public boolean isLive(@NonNull String endpointUrl) {
        return liveHost(endpointUrl) != null;
    }

    /** Stores the usage fetched from an endpoint and tells the listeners if it differs. Main thread. */
    public void putUsage(@NonNull String endpointUrl, @NonNull Map<String, ChatClient.AgentUsage> fresh) {
        Map<String, ChatClient.AgentUsage> old = usage.put(endpointUrl, fresh);
        if (old == null || !sameUsage(old, fresh)) {
            for (Listener l : listeners) l.onUsageChanged(endpointUrl);
        }
    }

    private static boolean sameUsage(@NonNull Map<String, ChatClient.AgentUsage> a,
                                     @NonNull Map<String, ChatClient.AgentUsage> b) {
        if (a.size() != b.size()) return false;
        for (Map.Entry<String, ChatClient.AgentUsage> e : a.entrySet()) {
            ChatClient.AgentUsage x = e.getValue();
            ChatClient.AgentUsage y = b.get(e.getKey());
            if (y == null || !java.util.Objects.equals(x.pace, y.pace)
                || !java.util.Objects.equals(x.paceSource, y.paceSource)
                || !java.util.Objects.equals(x.weeklyPercent, y.weeklyPercent)
                || !java.util.Objects.equals(x.primaryPercent, y.primaryPercent)
                || !java.util.Objects.equals(x.secondaryPercent, y.secondaryPercent)
                || !java.util.Objects.equals(x.weeklyResetAt, y.weeklyResetAt)
                || !java.util.Objects.equals(x.reset, y.reset)
                || !java.util.Objects.equals(x.resets, y.resets)) {
                return false;
            }
        }
        return true;
    }

    private final class Feed {
        final String url;
        /** Null for a host behind the {@link ChatGateway}, which keeps the list and the connection. */
        @Nullable final String socketPath;
        final HostSessionList list;
        @Nullable private ChatWebSocket ws;
        private boolean closed;
        private long backoffMs = BACKOFF_START_MS;
        private final Runnable reconnect = this::connect;

        Feed(String url, @Nullable String socketPath) {
            this.url = url;
            this.socketPath = socketPath;
            HostSessionList known = socketPath == null ? ChatGateway.get().list(url) : null;
            this.list = known != null ? known : new HostSessionList();
        }

        void connect() {
            if (closed || socketPath == null) return;
            ChatWebSocket[] self = new ChatWebSocket[1];
            self[0] = new ChatWebSocket(url, socketPath, token, EVENTS_PATH, new ChatWebSocket.Listener() {
                @Override
                public void onOpen() { }

                @Override
                public void onText(@NonNull String text) {
                    main.post(() -> {
                        if (closed || ws != self[0]) return;
                        if (text.contains("\"usage.updated\"")) {
                            Map<String, ChatClient.AgentUsage> fresh = ChatUsagePace.parseFrame(text);
                            if (fresh != null) {
                                putUsage(url, fresh);
                                return;
                            }
                        }
                        boolean wasLive = list.isLive();
                        boolean changed = list.apply(text);
                        if (list.isLive() && !wasLive) backoffMs = BACKOFF_START_MS;
                        for (HostSessionList.Replacement r : list.takeReplacements()) {
                            for (Listener l : listeners) l.onSessionReplaced(url, r.oldId, r.newId, r.paneId);
                        }
                        if (changed) notifyChanged();
                    });
                }

                @Override
                public void onClosed(@NonNull String reason) {
                    main.post(() -> {
                        if (closed || ws != self[0]) return;
                        boolean wasLive = list.isLive();
                        list.reset();
                        ws = null;
                        main.postDelayed(reconnect, backoffMs);
                        backoffMs = Math.min(BACKOFF_MAX_MS, backoffMs * 2);
                        if (wasLive) notifyChanged();
                    });
                }
            });
            ws = self[0];
        }

        /** The socket changed or the app came back: a stream waiting out its backoff tries now. */
        void nudge() {
            if (closed || ws != null) return;
            main.removeCallbacks(reconnect);
            backoffMs = BACKOFF_START_MS;
            connect();
        }

        void close() {
            closed = true;
            if (socketPath == null) return;
            main.removeCallbacks(reconnect);
            ChatWebSocket current = ws;
            ws = null;
            if (current != null) current.close();
            list.reset();
        }
    }
}
