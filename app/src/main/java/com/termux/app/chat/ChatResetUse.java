package com.termux.app.chat;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Using a saved reset of an account's usage limits ({@code POST /v1/usage/AGENT/reset}). Two may never go for one
 * press, so a use has an operation id, with which the daemon never uses a second one:
 *
 * <ul>
 * <li>It is on disk before the request leaves, and stays there until the answer is known. Until then no other use of
 *     that account can start, only this one be asked about again, also after the app was restarted.
 * <li>There is one of these for the whole app, so a use goes on when the sheet or the activity is gone.
 * </ul>
 *
 * <p>Main thread only.
 */
final class ChatResetUse {
    /** An account on a host. */
    static final class Account {
        /** Null for the only, unnamed one. */
        @Nullable final String host;
        @NonNull final String endpoint;
        @NonNull final String agentId;
        @NonNull final String label;

        Account(@Nullable String host, @NonNull String endpoint, @NonNull String agentId, @NonNull String label) {
            this.host = host == null || host.isEmpty() ? null : host;
            this.endpoint = endpoint;
            this.agentId = agentId;
            this.label = label;
        }

        /** The same however the host is reached: over SSH or through the gateway. */
        @NonNull
        String key() {
            return (host != null ? host.split("\\.", 2)[0].toLowerCase(Locale.ROOT) : endpoint) + " " + agentId;
        }
    }

    /** A use whose answer is not known. */
    static final class Pending {
        @NonNull final String operationId;
        /** What the user agreed to; asked again, it is the same. */
        final int available;
        @Nullable final String kind;

        Pending(@NonNull String operationId, int available, @Nullable String kind) {
            this.operationId = operationId;
            this.available = available;
            this.kind = kind;
        }
    }

    /** How a request ended. */
    static final class Answer {
        enum Is {
            /** The agent told what became of it. */
            DONE,
            /** Refused; this request used none. */
            REFUSED,
            /** The way to the daemon is broken; nothing went out. */
            NEVER_LEFT,
            /** One may have been used. */
            LOST
        }

        @NonNull final Is is;
        /** {@link Is#DONE}: the outcome. {@link Is#REFUSED}: the daemon's code, or empty. */
        @NonNull final String what;
        @NonNull final String message;
        /** Those that are left; negative when not known. */
        final int left;

        private Answer(@NonNull Is is, @NonNull String what, @NonNull String message, int left) {
            this.is = is;
            this.what = what;
            this.message = message;
            this.left = left;
        }

        /** Throws when it is not the daemon's answer, or not all of it. */
        @NonNull
        static Answer of(@NonNull JSONObject o) throws JSONException {
            JSONObject resets = o.optJSONObject("resets");
            return new Answer(Is.DONE, o.getString("outcome"), "", resets == null ? -1 : resets.optInt("available", -1));
        }

        /** An error status, from the daemon or from a gateway or proxy before it. */
        @NonNull
        static Answer of(int status, @NonNull String body) {
            String code = "";
            String message = "";
            boolean risk = false;
            try {
                JSONObject o = new JSONObject(body);
                code = o.optString("code", "");
                message = o.optString("message", "");
                risk = o.optBoolean("duplicateRisk", false);
            } catch (JSONException ignored) {
                // Plain text, or a proxy's page
            }
            if ("host_unreachable".equals(code) || "not_known_yet".equals(code)) return neverLeft();
            // A server error without the daemon's word on it says nothing of what happened
            if (risk || "outcome_unknown".equals(code) || "daemon_unreachable".equals(code)
                || status >= 500 && code.isEmpty()) return lost();
            if (status == 404 && code.isEmpty()) message = "The host does not know of saved resets";
            return new Answer(Is.REFUSED, code, message.isEmpty() ? "The host refused it (HTTP " + status + ")"
                : message, -1);
        }

        @NonNull
        static Answer of(@NonNull Exception e) {
            String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            return ChatSendTracking.neverLeft(message) ? neverLeft() : lost();
        }

        @NonNull
        static Answer lost() {
            return new Answer(Is.LOST, "", ChatSendTracking.NO_ANSWER, -1);
        }

        @NonNull
        private static Answer neverLeft() {
            return new Answer(Is.NEVER_LEFT, "", ChatSendTracking.NO_CONNECTION, -1);
        }
    }

    /** Sends one request; the answer comes on the main thread. */
    interface Sender {
        void send(@NonNull Account account, @NonNull Pending use, @NonNull java.util.function.Consumer<Answer> answer);
    }

    /**
     * Hears that something of {@code key} changed: it runs, or ended. {@code problem}: why none was used, or that it
     * is not known; answers whether it shows that.
     */
    interface Listener {
        boolean onUse(@NonNull String key, boolean done, @Nullable String problem);
    }

    static final String UNKNOWN = "The answer got lost, so whether a reset was used is not known.";
    private static final String PREFS = "chat_reset_uses";
    /** Between the tries of one press. */
    private static final long[] AGAIN_MS = {500, 2000, 5000, 10_000};

    @SuppressLint("StaticFieldLeak") // The application's context
    @Nullable private static ChatResetUse instance;

    private final Context context;
    private final SharedPreferences prefs;
    private final Sender sender;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> running = new HashSet<>();
    private final List<Listener> listeners = new ArrayList<>();

    @NonNull
    static ChatResetUse get(@NonNull Context context) {
        // Another application only in tests
        if (instance == null || instance.context != context.getApplicationContext())
            instance = new ChatResetUse(context, ChatResetUse::sendToDaemon);
        return instance;
    }

    ChatResetUse(@NonNull Context context, @NonNull Sender sender) {
        this.context = context.getApplicationContext();
        this.sender = sender;
        prefs = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** With a client of its own: those of the Chat View end with it. */
    private static void sendToDaemon(@NonNull Account account, @NonNull Pending use,
                                     @NonNull java.util.function.Consumer<Answer> answer) {
        ChatClient client = new ChatClient(account.endpoint, ChatSessionHub.get().token());
        client.useReset(account.agentId, use, a -> {
            if (a.is == Answer.Is.DONE || a.is == Answer.Is.REFUSED) {
                client.fetchUsage(new ChatClient.Callback<java.util.Map<String, ChatClient.AgentUsage>>() {
                    @Override
                    public void onSuccess(java.util.Map<String, ChatClient.AgentUsage> usage) {
                        ChatSessionHub.get().putUsage(account.endpoint, usage);
                        client.shutdown();
                    }

                    @Override
                    public void onError(@NonNull String message) {
                        client.shutdown();
                    }
                });
            } else {
                client.shutdown();
            }
            answer.accept(a);
        });
    }

    void addListener(@NonNull Listener listener) {
        listeners.add(listener);
    }

    void removeListener(@NonNull Listener listener) {
        listeners.remove(listener);
    }

    boolean isRunning(@NonNull Account account) {
        return running.contains(account.key());
    }

    /** The use of this account whose answer is not known, from this run of the app or an earlier one. */
    @Nullable
    Pending pending(@NonNull Account account) {
        String stored = prefs.getString(account.key(), null);
        if (stored == null) return null;
        try {
            JSONObject o = new JSONObject(stored);
            return new Pending(o.getString("operationId"), o.getInt("available"),
                o.isNull("id") ? null : o.getString("id"));
        } catch (JSONException e) {
            return null;
        }
    }

    /**
     * Uses one, as the user just agreed to: {@code available} is the count they saw. While an earlier use is open
     * nothing is sent, and false returned.
     */
    boolean use(@NonNull Account account, int available, @Nullable String kind) {
        if (isRunning(account) || pending(account) != null) return false;
        Pending use = new Pending(UUID.randomUUID().toString(), available, kind);
        if (!store(account, use)) {
            forget(account);
            tell(account, false, "The app could not note it down, so nothing was sent.");
            return true;
        }
        run(account, use, false);
        return true;
    }

    /** Asks what became of the open one; if it never arrived it is used now. */
    boolean askAgain(@NonNull Account account) {
        Pending use = pending(account);
        if (use == null || isRunning(account)) return false;
        run(account, use, true);
        return true;
    }

    private void run(@NonNull Account account, @NonNull Pending use, boolean again) {
        running.add(account.key());
        for (Listener l : new ArrayList<>(listeners)) l.onUse(account.key(), false, null);
        send(account, use, again, 0);
    }

    /** {@code mayBeOut}: an earlier request with this id may have arrived. */
    private void send(@NonNull Account account, @NonNull Pending use, boolean mayBeOut, int tries) {
        sender.send(account, use, answer -> {
            switch (answer.is) {
                case DONE:
                    forget(account);
                    running.remove(account.key());
                    Toast.makeText(context, ChatSavedResets.outcome(answer.what, account.label, answer.left),
                        Toast.LENGTH_LONG).show();
                    tell(account, true, null);
                    return;
                case REFUSED:
                    forget(account);
                    end(account, refusal(answer, mayBeOut));
                    return;
                default:
                    boolean out = mayBeOut || answer.is == Answer.Is.LOST;
                    if (!out) {
                        forget(account);
                        end(account, answer.message + ". No reset was used.");
                    } else if (tries < AGAIN_MS.length) {
                        main.postDelayed(() -> send(account, use, true, tries + 1), AGAIN_MS[tries]);
                    } else {
                        end(account, UNKNOWN);
                    }
            }
        });
    }

    @NonNull
    static String refusal(@NonNull Answer answer, boolean again) {
        if ("resets_changed".equals(answer.what)) {
            return again ? "The saved resets have changed since, so the first request was probably carried out. "
                + "No second one was used."
                : "The saved resets have changed since. None was used; look at them again.";
        }
        String why = answer.message.substring(0, 1).toUpperCase(Locale.ROOT) + answer.message.substring(1);
        if (!why.endsWith(".")) why += ".";
        return why + (again ? " Whether the first request used one is not known." : " No reset was used.");
    }

    private void end(@NonNull Account account, @NonNull String problem) {
        running.remove(account.key());
        tell(account, false, problem);
    }

    private void tell(@NonNull Account account, boolean done, @Nullable String problem) {
        boolean shown = false;
        for (Listener l : new ArrayList<>(listeners)) shown |= l.onUse(account.key(), done, problem);
        if (problem != null && !shown) Toast.makeText(context, problem, Toast.LENGTH_LONG).show();
    }

    /** Whether it is on disk. */
    @SuppressLint("ApplySharedPref")
    private boolean store(@NonNull Account account, @NonNull Pending use) {
        try {
            JSONObject o = new JSONObject().put("operationId", use.operationId).put("available", use.available)
                .put("id", use.kind == null ? JSONObject.NULL : use.kind);
            return prefs.edit().putString(account.key(), o.toString()).commit();
        } catch (JSONException e) {
            return false;
        }
    }

    private void forget(@NonNull Account account) {
        prefs.edit().remove(account.key()).apply();
    }
}
