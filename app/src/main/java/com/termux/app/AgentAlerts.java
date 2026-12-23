package com.termux.app;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Which state of which conversation has alerted. The Live Update and the notifications from the daemon's events
 * hand a conversation to each other; this makes one event sound once, whoever shows it. Main thread.
 */
final class AgentAlerts {
    private static final class Seen {
        final String state;
        @Nullable final String dialog;

        Seen(String state, @Nullable String dialog) {
            this.state = state;
            this.dialog = dialog;
        }
    }

    private final Map<String, Seen> seen = new HashMap<>();

    private static String key(@Nullable String host, @NonNull String windowId) {
        return DaemonAgentNotifications.hostKey(host) + "\n" + windowId;
    }

    /** A conversation is in a state: another state than the one that alerted makes the next alert possible. */
    void observe(@Nullable String host, @NonNull String windowId, @NonNull String state) {
        Seen last = seen.get(key(host, windowId));
        if (last != null && !last.state.equals(state)) seen.remove(key(host, windowId));
    }

    /**
     * Whether this event is new, which it no longer is afterwards. Another dialog in the same state is a new one;
     * a dialog that only arrives after its state, or that is gone, is not.
     */
    boolean claim(@Nullable String host, @NonNull String windowId, @NonNull String state, @Nullable String dialog) {
        String key = key(host, windowId);
        Seen last = seen.get(key);
        if (last != null && last.state.equals(state)) {
            if (dialog == null || Objects.equals(dialog, last.dialog)) return false;
            seen.put(key, new Seen(state, dialog));
            return last.dialog != null;
        }
        seen.put(key, new Seen(state, dialog));
        return true;
    }
}
