package com.termux.app;

import androidx.annotation.NonNull;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Keeps this phone's tmux clients from sizing the windows of other terminals while the Chat View covers the terminal.
 * The terminal behind the chat stays attached, and tmux ({@code window-size latest}) gives the window that client's
 * size whenever it attaches again, as after a lost connection. So every connected host is told to ignore the size of
 * this phone's clients while the chat is shown, again when a host comes back (its new client starts without the
 * flag), and to use it again when the terminal is shown.
 *
 * <p>Runs on the scheduler's thread (the main thread). Nothing polls: a host whose tmux client is not attached yet is
 * asked a few more times, then left alone until it connects again.
 */
final class ChatSizeKeeper {

    /** The daemon of a host, by its endpoint. The reply arrives on the scheduler's thread. */
    interface Daemon {
        void setIgnoreSize(@NonNull String endpoint, boolean ignore, @NonNull Reply reply);
    }

    interface Reply {
        /** @param clients how many tmux clients of this phone are in that state, or -1 for an error or an old daemon */
        void onDone(int clients);
    }

    /** The shell attaches to tmux only after the connection, and with it the daemon's socket, is up. */
    static final long RETRY_MS = 1000;
    static final int MAX_TRIES = 8;

    private final BackgroundSaver.Scheduler scheduler;
    private final Daemon daemon;
    private boolean chatVisible;
    private Set<String> live = new HashSet<>();
    /** Endpoints that were told to ignore the size and not yet to use it again. */
    private final Set<String> ignoring = new LinkedHashSet<>();
    /** A retry of an earlier state or connection does nothing. */
    private int generation;

    ChatSizeKeeper(@NonNull BackgroundSaver.Scheduler scheduler, @NonNull Daemon daemon) {
        this.scheduler = scheduler;
        this.daemon = daemon;
    }

    void onChatVisible(boolean visible) {
        if (chatVisible == visible) return;
        chatVisible = visible;
        generation++;
        if (visible) {
            for (String endpoint : live) ignore(endpoint, generation, 1);
        } else {
            for (String endpoint : new LinkedHashSet<>(ignoring)) use(endpoint);
        }
    }

    /** The endpoints whose event stream is live now. */
    void onLiveEndpoints(@NonNull Collection<String> endpoints) {
        Set<String> before = live;
        live = new HashSet<>(endpoints);
        for (String endpoint : live) {
            if (before.contains(endpoint)) continue;
            if (chatVisible) ignore(endpoint, generation, 1);
            else if (ignoring.contains(endpoint)) use(endpoint);
        }
    }

    private void ignore(@NonNull String endpoint, int forGeneration, int attempt) {
        if (forGeneration != generation || !live.contains(endpoint)) return;
        ignoring.add(endpoint);
        daemon.setIgnoreSize(endpoint, true, clients -> {
            if (!chatVisible) {
                // The terminal is shown again, and the two requests may have arrived in the other order
                if (clients > 0) use(endpoint);
            } else if (clients == 0 && attempt < MAX_TRIES) {
                scheduler.postDelayed(() -> ignore(endpoint, forGeneration, attempt + 1), RETRY_MS);
            }
        });
    }

    private void use(@NonNull String endpoint) {
        ignoring.add(endpoint);
        daemon.setIgnoreSize(endpoint, false, clients -> {
            // An error keeps it, so that it is sent when the host is live again
            if (clients < 0) return;
            if (chatVisible) ignore(endpoint, generation, 1);
            else ignoring.remove(endpoint);
        });
    }
}
