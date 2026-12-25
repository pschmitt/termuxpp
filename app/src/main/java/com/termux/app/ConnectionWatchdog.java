package com.termux.app;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Notices a dead ssh connection of an ssh::tmux session without waiting for ssh's own keepalive (minutes): when the
 * app becomes visible and after a change of the default network (debounced), each host is probed through its
 * forwarded daemon socket. A probe that gets no connection (error or timeout, not an HTTP error) means the ssh
 * connection behind the forward is dead, and that host's ssh process is terminated, so the retry loop of
 * {@code ssh::tmux} reconnects at once. A host whose probe answers is left alone, and a host is never probed twice
 * at the same time. Without a network nothing is ended: the loop would only use up its attempts and give up.
 * When the loop has given up already, there is no ssh to end: {@link Killer#reconnect} starts the session again.
 * Runs on one thread (the main thread); probes and kills must not block it.
 */
public final class ConnectionWatchdog {

    /** Quiet time after the last network change before the hosts are probed. */
    static final long DEBOUNCE_MS = 2000;
    /** How long a probe may take before the connection counts as dead. */
    public static final int PROBE_TIMEOUT_MS = 4000;

    /** How long opening the app does not end an ssh again that is only just connecting after the last time. */
    static final long RECONNECT_MS = 30_000;

    /** Asks a host's daemon whether it answers; {@code alive} is false only for a connection error or timeout. */
    public interface Prober {
        void probe(@NonNull String host, @NonNull Consumer<Boolean> alive);
    }

    /** Terminates the ssh process of the sessions that connect a host. */
    public interface Killer {
        void killSsh(@NonNull String host);

        /** Connects a host again whose retry loop gave up; does nothing while the loop runs or the host answers. */
        default void reconnect(@NonNull String host) { }
    }

    /** What happened, for the log. */
    public interface Log {
        void info(@NonNull String message);
    }

    private final BackgroundSaver.Scheduler mScheduler;
    private final BackgroundSaver.Sessions mSessions;
    private final Prober mProber;
    private final Killer mKiller;
    private final Log mLog;
    private final BooleanSupplier mOnline;
    private final Set<String> mInFlight = new HashSet<>();
    private final Set<String> mReconnecting = new HashSet<>();
    private final Runnable mCheck = () -> checkAll(true);

    public ConnectionWatchdog(@NonNull BackgroundSaver.Scheduler scheduler, @NonNull BackgroundSaver.Sessions sessions,
                              @NonNull Prober prober, @NonNull Killer killer, @NonNull Log log,
                              @NonNull BooleanSupplier online) {
        mScheduler = scheduler;
        mSessions = sessions;
        mProber = prober;
        mKiller = killer;
        mLog = log;
        mOnline = online;
    }

    /** The app is visible again. */
    public void onVisible() {
        checkAll(false);
    }

    /** The default network changed or was lost: probes once the changes stopped for {@link #DEBOUNCE_MS}. */
    public void onNetworkChanged() {
        mScheduler.cancel(mCheck);
        mScheduler.postDelayed(mCheck, DEBOUNCE_MS);
    }

    private void checkAll(boolean networkChanged) {
        mScheduler.cancel(mCheck);
        // The next network runs this again
        if (!mOnline.getAsBoolean()) return;
        for (String host : new ArrayList<>(mSessions.hosts())) {
            // On a new network even an ssh that is still connecting starts over
            if (!networkChanged && mReconnecting.contains(host)) continue;
            if (!mInFlight.add(host)) continue;
            mProber.probe(host, alive -> {
                mInFlight.remove(host);
                if (alive || !mOnline.getAsBoolean()) return;
                mLog.info("No answer from the daemon of " + host + ": its ssh connection is dead, ending ssh");
                mKiller.killSsh(host);
                mKiller.reconnect(host);
                if (mReconnecting.add(host))
                    mScheduler.postDelayed(() -> {
                        mReconnecting.remove(host);
                        // The loop may have been at its last attempts when the network came back
                        if (mOnline.getAsBoolean()) mKiller.reconnect(host);
                    }, RECONNECT_MS);
            });
        }
    }

    /** Whether a probe of {@code host} is out (for the tests). */
    boolean isProbing(@NonNull String host) {
        return mInFlight.contains(host);
    }
}
