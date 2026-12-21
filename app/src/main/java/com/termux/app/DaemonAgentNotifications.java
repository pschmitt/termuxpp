package com.termux.app;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.app.chat.ChatModels;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Decides when to notify about coding agents from the sessions that a host's tmux-harness daemon streams on
 * {@code /v1/events}, so that hosts followed only in the Chat View notify too. The rules are those of
 * {@link AgentNotifications}: a session is notified when its agent enters a state that the mode selects, unless
 * the conversation is on screen; the notification goes away when the state leaves, the session goes or the
 * conversation comes on screen; the first list of an endpoint only records the states.
 *
 * <p>One notification exists per conversation (host and tmux window), whichever endpoint or source sees it: a
 * host reached through two sockets notifies once, and a conversation that the Live Update shows ({@code
 * liveOwned}) is notified by the Live Update, which is posted by {@link AgentLiveNotification} and carries the
 * same text and actions. When the Live Update lets go of it, this source posts it.
 *
 * <p>Sessions are keyed by endpoint (one per tmux server, so one per host and tmux server) and pane. A lost stream
 * keeps the states and notifications, so that the snapshot after reconnecting notifies about what happened in the
 * gap; only {@link #forget} (the socket is gone) drops them. Main thread.
 */
final class DaemonAgentNotifications {
    interface Poster {
        void post(String endpoint, ChatModels.Session session, String state);

        void cancel(String endpoint, String paneId);
    }

    interface Screen {
        /** Whether the conversation of a session is on screen: in the Chat View, or as a terminal's active window. */
        boolean isOnScreen(ChatModels.Session session);
    }

    private final Poster poster;
    /** The agent state of each pane by endpoint, from the last list; no entry before the first list. */
    private final Map<String, Map<String, String>> states = new HashMap<>();
    /** The panes with a notification (and the conversation they belong to), by endpoint. */
    private final Map<String, Map<String, String>> posted = new HashMap<>();
    /** The panes whose notification the Live Update is, by endpoint: posted when it lets go of them. */
    private final Map<String, Set<String>> byLive = new HashMap<>();
    /** The endpoint that notifies about each conversation: a host reached through two sockets notifies once. */
    private final Map<String, String> owners = new HashMap<>();
    /** The windows (host and window ID) that the live streams know, by endpoint, for the terminal report source. */
    private final Map<String, Set<String>> covered = new HashMap<>();

    DaemonAgentNotifications(Poster poster) {
        this.poster = poster;
    }

    /**
     * A host name for comparing: the report of the tmux plugin reads {@code /etc/hostname} while the daemon
     * says what it was told, so {@code fnuc}, {@code FNUC} and {@code fnuc.example.org} are one host.
     */
    @NonNull
    static String hostKey(@Nullable String host) {
        if (host == null) return "";
        String name = host.trim().toLowerCase(Locale.ROOT);
        int dot = name.indexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String windowKey(String host, String windowId) {
        return hostKey(host) + "\n" + windowId;
    }

    /** What identifies a conversation across endpoints: its host and tmux window, else the endpoint's pane. */
    private static String conversationKey(String endpoint, ChatModels.Session session) {
        return session.host != null && !session.windowId.isEmpty()
            ? windowKey(session.host, session.windowId) : endpoint + "\n" + session.paneId;
    }

    boolean update(@NonNull String endpoint, @NonNull List<ChatModels.Session> sessions, @NonNull Set<String> notify,
                   @NonNull Screen screen) {
        return update(endpoint, sessions, notify, screen, session -> false);
    }

    /**
     * Take the sessions of a live endpoint after a change.
     *
     * @param liveOwned Tells whether the Live Update shows a session, which then is that session's notification:
     *                  no second one is posted for it.
     * @return Whether the windows that the daemon covers changed, so that the report source must look again.
     */
    boolean update(@NonNull String endpoint, @NonNull List<ChatModels.Session> sessions, @NonNull Set<String> notify,
                   @NonNull Screen screen, @NonNull Predicate<ChatModels.Session> liveOwned) {
        Map<String, String> before = states.get(endpoint);
        Map<String, String> now = new HashMap<>();
        Map<String, String> shown = posted.get(endpoint);
        if (shown == null) posted.put(endpoint, shown = new HashMap<>());
        Set<String> suppressed = byLive.get(endpoint);
        if (suppressed == null) byLive.put(endpoint, suppressed = new HashSet<>());
        Set<String> windows = new HashSet<>();
        for (ChatModels.Session session : sessions) {
            if (session.paneId.isEmpty()) continue;
            String pane = session.paneId;
            String state = session.state == null ? "" : session.state;
            now.put(pane, state);
            if (session.host != null && !session.windowId.isEmpty())
                windows.add(windowKey(session.host, session.windowId));
            String key = conversationKey(endpoint, session);
            String owner = owners.get(key);
            boolean foreign = owner != null && !owner.equals(endpoint);
            boolean wanted = notify.contains(state) && !foreign && !screen.isOnScreen(session);
            boolean live = wanted && liveOwned.test(session);
            if (!wanted || live) {
                if (shown.remove(pane) != null) {
                    poster.cancel(endpoint, pane);
                    owners.remove(key, endpoint);
                }
                if (live) suppressed.add(pane);
                else suppressed.remove(pane);
            } else {
                boolean released = suppressed.remove(pane);
                if (released || (before != null && !state.equals(before.get(pane)))) {
                    shown.put(pane, key);
                    owners.put(key, endpoint);
                    poster.post(endpoint, session, state);
                }
            }
        }
        for (Iterator<Map.Entry<String, String>> it = shown.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, String> entry = it.next();
            if (now.containsKey(entry.getKey())) continue;
            it.remove();
            owners.remove(entry.getValue(), endpoint);
            poster.cancel(endpoint, entry.getKey());
        }
        suppressed.retainAll(now.keySet());
        states.put(endpoint, now);
        return !windows.equals(covered.put(endpoint, windows));
    }

    /** The stream of an endpoint is down: its windows are not covered, but states and notifications stay. */
    boolean lost(@NonNull String endpoint) {
        Set<String> old = covered.remove(endpoint);
        return old != null && !old.isEmpty();
    }

    /** Drop an endpoint's notifications and states, when its socket or the notifications are gone. */
    boolean forget(@NonNull String endpoint) {
        states.remove(endpoint);
        byLive.remove(endpoint);
        Map<String, String> shown = posted.remove(endpoint);
        if (shown != null) {
            for (Map.Entry<String, String> entry : shown.entrySet()) {
                owners.remove(entry.getValue(), endpoint);
                poster.cancel(endpoint, entry.getKey());
            }
        }
        Set<String> old = covered.remove(endpoint);
        return old != null && !old.isEmpty();
    }

    /** The endpoints with states or notifications. */
    @NonNull
    Set<String> endpoints() {
        Set<String> all = new HashSet<>(states.keySet());
        all.addAll(posted.keySet());
        return all;
    }

    /** Whether a live daemon stream knows a tmux window of a host, so that it notifies about it. */
    boolean covers(String host, String windowId) {
        String key = windowKey(host, windowId);
        for (Set<String> windows : new ArrayList<>(covered.values())) if (windows.contains(key)) return true;
        return false;
    }

    /** Whether a live daemon stream of a host knows any agent window, i.e. the host's agents are notified here. */
    boolean coversHost(@Nullable String host) {
        String prefix = hostKey(host) + "\n";
        for (Set<String> windows : new ArrayList<>(covered.values()))
            for (String key : windows) if (key.startsWith(prefix)) return true;
        return false;
    }
}
