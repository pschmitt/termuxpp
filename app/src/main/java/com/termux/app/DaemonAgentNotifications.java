package com.termux.app;

import androidx.annotation.NonNull;

import com.termux.app.chat.ChatModels;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Decides when to notify about coding agents from the sessions that a host's tmux-harness daemon streams on
 * {@code /v1/events}, so that hosts followed only in the Chat View notify too. The rules are those of
 * {@link AgentNotifications}: a session is notified when its agent enters a state that the mode selects, unless
 * the conversation is on screen; the notification goes away when the state leaves, the session goes or the
 * conversation comes on screen; the first list of an endpoint only records the states.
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
    /** The panes with a notification, by endpoint. */
    private final Map<String, Set<String>> posted = new HashMap<>();
    /** The windows (host and window ID) that the live streams know, by endpoint, for the terminal report source. */
    private final Map<String, Set<String>> covered = new HashMap<>();

    DaemonAgentNotifications(Poster poster) {
        this.poster = poster;
    }

    private static String windowKey(String host, String windowId) {
        return host + "\n" + windowId;
    }

    /**
     * Take the sessions of a live endpoint after a change.
     *
     * @return Whether the windows that the daemon covers changed, so that the report source must look again.
     */
    boolean update(@NonNull String endpoint, @NonNull List<ChatModels.Session> sessions, @NonNull Set<String> notify,
                   @NonNull Screen screen) {
        Map<String, String> before = states.get(endpoint);
        Map<String, String> now = new HashMap<>();
        Set<String> shown = posted.get(endpoint);
        if (shown == null) posted.put(endpoint, shown = new HashSet<>());
        Set<String> windows = new HashSet<>();
        for (ChatModels.Session session : sessions) {
            if (session.paneId.isEmpty()) continue;
            String pane = session.paneId;
            String state = session.state == null ? "" : session.state;
            now.put(pane, state);
            if (session.host != null && !session.windowId.isEmpty())
                windows.add(windowKey(session.host, session.windowId));
            if (!notify.contains(state) || screen.isOnScreen(session)) {
                if (shown.remove(pane)) poster.cancel(endpoint, pane);
            } else if (before != null && !state.equals(before.get(pane))) {
                shown.add(pane);
                poster.post(endpoint, session, state);
            }
        }
        for (Iterator<String> it = shown.iterator(); it.hasNext(); ) {
            String pane = it.next();
            if (now.containsKey(pane)) continue;
            it.remove();
            poster.cancel(endpoint, pane);
        }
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
        Set<String> shown = posted.remove(endpoint);
        if (shown != null) for (String pane : shown) poster.cancel(endpoint, pane);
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
}
