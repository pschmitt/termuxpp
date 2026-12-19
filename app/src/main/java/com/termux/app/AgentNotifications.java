package com.termux.app;

import androidx.annotation.NonNull;

import dev.pschmitt.termux.shared.termux.settings.properties.TermuxPropertyConstants;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Decides when to notify about the coding agents in tmux windows, from the tmux-agentbar states the TermuxPP
 * tmux plugin reports ({@link TmuxWindows#parseReport}). A window is notified when its agent enters a state
 * worth a notification, unless the window is on screen, and the notification goes away when the agent leaves
 * that state, the window closes, the window comes on screen or the tmux client leaves the terminal. The first
 * report of an attachment only records the states, so attaching does not notify about old ones. A window that the
 * host's daemon covers is left to {@link DaemonAgentNotifications}, which notifies it from the daemon's event
 * stream: this source never posts for it and withdraws what it posted. Main thread.
 */
final class AgentNotifications {
    interface Poster {
        void post(String terminal, JSONObject window, String state);

        void cancel(String terminal, String windowId);
    }

    private final Poster poster;
    /** The agent state of each window, by terminal, from the last report; no entry before the first report. */
    private final Map<String, Map<String, String>> states = new HashMap<>();
    /** The windows with a notification, by terminal. */
    private final Map<String, Set<String>> posted = new HashMap<>();

    AgentNotifications(Poster poster) {
        this.poster = poster;
    }

    /** The states that notify in a mode of the {@code sessions.agent-notifications} setting. */
    @NonNull
    static Set<String> statesFor(String mode) {
        if (TermuxPropertyConstants.AGENT_NOTIFICATIONS_OFF.equals(mode)) return Collections.emptySet();
        if (TermuxPropertyConstants.AGENT_NOTIFICATIONS_ALL.equals(mode)) return new HashSet<>(Arrays.asList("waiting", "error", "done"));
        return new HashSet<>(Arrays.asList("waiting", "error"));
    }

    /**
     * Take the windows of a terminal after a report.
     *
     * @param windows The rows of {@link TmuxWindows}, empty when the tmux client has gone.
     * @param notify The states that notify.
     * @param onScreen Whether the terminal is on screen, so that its active window counts as seen.
     */
    void update(String terminal, JSONArray windows, Set<String> notify, boolean onScreen) {
        update(terminal, windows, notify, onScreen, id -> false);
    }

    /**
     * Like {@link #update(String, JSONArray, Set, boolean)}.
     *
     * @param covered Tells whether the daemon notifies about a window ID, which then is not notified here.
     */
    void update(String terminal, JSONArray windows, Set<String> notify, boolean onScreen,
                Predicate<String> covered) {
        if (windows.length() == 0) {
            forget(terminal);
            return;
        }
        Map<String, String> before = states.get(terminal);
        Map<String, String> now = new HashMap<>();
        Set<String> shown = posted.get(terminal);
        if (shown == null) posted.put(terminal, shown = new HashSet<>());
        for (int i = 0; i < windows.length(); i++) {
            JSONObject window = windows.optJSONObject(i);
            if (window == null) continue;
            String id = window.optString("id");
            String state = window.optString("agent");
            now.put(id, state);
            boolean seen = onScreen && window.optBoolean("active");
            if (!notify.contains(state) || seen || covered.test(id)) {
                if (shown.remove(id)) poster.cancel(terminal, id);
            } else if (before != null && !state.equals(before.get(id))) {
                shown.add(id);
                poster.post(terminal, window, state);
            }
        }
        for (Iterator<String> it = shown.iterator(); it.hasNext(); ) {
            String id = it.next();
            if (now.containsKey(id)) continue;
            it.remove();
            poster.cancel(terminal, id);
        }
        states.put(terminal, now);
    }

    /** Whether {@code windowId} is the active window of a report's rows. */
    static boolean isActiveWindow(JSONArray windows, String windowId) {
        for (int i = 0; i < windows.length(); i++) {
            JSONObject window = windows.optJSONObject(i);
            if (window != null && windowId.equals(window.optString("id"))) return window.optBoolean("active");
        }
        return false;
    }

    /** Drop a terminal's notifications and states, when its tmux client or the session has gone. */
    void forget(String terminal) {
        states.remove(terminal);
        Set<String> shown = posted.remove(terminal);
        if (shown == null) return;
        for (String id : shown) poster.cancel(terminal, id);
    }
}
