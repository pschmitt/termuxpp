package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.util.List;

/**
 * Pure rules for a conversation whose id the daemon no longer knows: the daemon replaces the id of the session in
 * a tmux pane (a guessed id by the exact one), and the Chat View must follow, not keep showing the old one.
 */
final class ChatSessionResolver {
    private ChatSessionResolver() { }

    /** The id in a 404 body {@code {"error":"replaced","replacedBy":ID}}, or null for any other answer. */
    @Nullable
    static String replacedBy(@Nullable String body) {
        if (body == null) return null;
        String t = body.trim();
        if (!t.startsWith("{")) return null;
        try {
            JSONObject obj = new JSONObject(t);
            if (!"replaced".equals(obj.optString("error", ""))) return null;
            String id = obj.optString("replacedBy", "").trim();
            return id.isEmpty() ? null : id;
        } catch (Exception e) {
            return null;
        }
    }

    /** Whether a failure text of a stream (handshake rejected) says the session is unknown. */
    static boolean isNotFoundReason(@Nullable String reason) {
        return reason != null && (reason.contains(" 404") || reason.contains("HTTP 404"));
    }

    /** Whether two host names are the same host: equal, or equal up to the first dot. Both null is the same host. */
    static boolean sameHost(@Nullable String a, @Nullable String b) {
        boolean ea = a == null || a.isEmpty();
        boolean eb = b == null || b.isEmpty();
        if (ea || eb) return ea && eb;
        if (a.equalsIgnoreCase(b)) return true;
        return a.split("\\.", 2)[0].equalsIgnoreCase(b.split("\\.", 2)[0]);
    }

    /**
     * The session that now lives in the tmux pane of {@code stale}: same host, same pane id, another id. Null when
     * there is none (the session is gone) or the pane id is unknown.
     */
    @Nullable
    static ChatModels.Session findByPane(@NonNull List<ChatModels.Session> sessions,
                                         @NonNull ChatModels.Session stale) {
        if (stale.paneId.isEmpty()) return null;
        ChatModels.Session best = null;
        for (ChatModels.Session s : sessions) {
            if (s.id.equals(stale.id) || !stale.paneId.equals(s.paneId) || !sameHost(stale.host, s.host)) continue;
            // Several in one pane (a stale entry beside the new one): the same tmux session, then the first
            if (best == null || (stale.tmuxSession.equals(s.tmuxSession) && !stale.tmuxSession.equals(best.tmuxSession))) {
                best = s;
            }
        }
        return best;
    }

    /**
     * The conversation {@code active} where it is reached now, when its host changed between SSH and the
     * {@link ChatGateway}; null when it is still reached the way it is shown, or not at all.
     */
    @Nullable
    static ChatModels.Session reachedAnew(@NonNull List<ChatModels.Session> sessions,
                                          @NonNull ChatModels.Session active) {
        if (active.endpointUrl == null) return null;
        ChatModels.Session other = null;
        for (ChatModels.Session s : sessions) {
            if (!s.id.equals(active.id) || !sameHost(active.host, s.host) || s.endpointUrl == null) continue;
            if (s.endpointUrl.equals(active.endpointUrl)) return null;
            if (s.endpointUrl.startsWith(ChatGateway.ENDPOINT) != active.endpointUrl.startsWith(ChatGateway.ENDPOINT))
                other = s;
        }
        return other == null ? null : other.withEndpoint(active.host, other.endpointUrl);
    }

    /** Whether {@code sessions} still has the conversation {@code active} (same id, same host). */
    static boolean contains(@NonNull List<ChatModels.Session> sessions, @NonNull ChatModels.Session active) {
        for (ChatModels.Session s : sessions) {
            if (s.id.equals(active.id) && sameHost(active.host, s.host)) return true;
        }
        return false;
    }

    /**
     * Where the "working" row counts from: the daemon's state-since time when it sent one for this very state,
     * else the later of the last user message and the moment the app saw the state become working. Never from a
     * conversation's old messages alone.
     */
    static long workingSinceMs(long stateSinceMs, long lastUserMs, long seenWorkingMs) {
        if (stateSinceMs > 0) return stateSinceMs;
        return Math.max(lastUserMs, seenWorkingMs);
    }

    /**
     * The conversation of tmux window {@code windowId} on {@code host} (null: any host), for a window the user
     * picked. Window and pane ids are per tmux server, so the host must match. A window with several agent panes
     * gives the one in {@code activePaneId} when that is known, else the first. Null when the window has none,
     * so the caller keeps the conversation it shows. Unlike the pick for a terminal session, the pane the
     * terminal is in now does not count: it is still the old window's until tmux has switched.
     */
    @Nullable
    static ChatModels.Session pickForWindow(@NonNull List<ChatModels.Session> sessions, @Nullable String windowId,
                                            @Nullable String host, @Nullable String activePaneId) {
        if (windowId == null || windowId.isEmpty()) return null;
        ChatModels.Session first = null;
        for (ChatModels.Session s : sessions) {
            if (!windowId.equals(s.windowId)) continue;
            if (host != null && !host.isEmpty() && !sameHost(host, s.host)) continue;
            if (activePaneId != null && activePaneId.equals(s.paneId)) return s;
            if (first == null) first = s;
        }
        return first;
    }
}
