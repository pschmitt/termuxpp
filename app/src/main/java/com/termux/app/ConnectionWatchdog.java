package com.termux.app;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Notices a dead ssh connection of an ssh::tmux session without waiting for ssh's own keepalive (minutes): when the
 * app becomes visible and after a change of the default network (debounced), each host is probed through its
 * forwarded daemon socket. A probe that gets no connection (error or timeout, not an HTTP error) means the ssh
 * connection behind the forward is dead, and that host's ssh process is terminated, so the retry loop of
 * {@code ssh::tmux} reconnects at once. A host whose probe answers is left alone, and a host is never probed twice
 * at the same time. Runs on one thread (the main thread); probes and kills must not block it.
 */
public final class ConnectionWatchdog {

    /** Quiet time after the last network change before the hosts are probed. */
    static final long DEBOUNCE_MS = 2000;
    /** How long a probe may take before the connection counts as dead. */
    public static final int PROBE_TIMEOUT_MS = 4000;

    /** Asks a host's daemon whether it answers; {@code alive} is false only for a connection error or timeout. */
    public interface Prober {
        void probe(@NonNull String host, @NonNull Consumer<Boolean> alive);
    }

    /** Terminates the ssh process of the sessions that connect a host. */
    public interface Killer {
        void killSsh(@NonNull String host);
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
    private final Set<String> mInFlight = new HashSet<>();
    private final Runnable mCheck = this::checkAll;

    public ConnectionWatchdog(@NonNull BackgroundSaver.Scheduler scheduler, @NonNull BackgroundSaver.Sessions sessions,
                              @NonNull Prober prober, @NonNull Killer killer, @NonNull Log log) {
        mScheduler = scheduler;
        mSessions = sessions;
        mProber = prober;
        mKiller = killer;
        mLog = log;
    }

    /** The app is visible again. */
    public void onVisible() {
        checkAll();
    }

    /** The default network changed or was lost: probes once the changes stopped for {@link #DEBOUNCE_MS}. */
    public void onNetworkChanged() {
        mScheduler.cancel(mCheck);
        mScheduler.postDelayed(mCheck, DEBOUNCE_MS);
    }

    private void checkAll() {
        mScheduler.cancel(mCheck);
        for (String host : new ArrayList<>(mSessions.hosts())) {
            if (!mInFlight.add(host)) continue;
            mProber.probe(host, alive -> {
                mInFlight.remove(host);
                if (alive) return;
                mLog.info("No answer from the daemon of " + host + ": its ssh connection is dead, ending ssh");
                mKiller.killSsh(host);
            });
        }
    }

    /** Whether a probe of {@code host} is out (for the tests). */
    boolean isProbing(@NonNull String host) {
        return mInFlight.contains(host);
    }

    /** The ssh processes below {@code root} in a process table of {@code pid -> {ppid, isSsh}}. */
    @NonNull
    static List<Integer> sshDescendants(int root, @NonNull java.util.Map<Integer, int[]> table) {
        List<Integer> found = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        List<Integer> queue = new ArrayList<>();
        queue.add(root);
        while (!queue.isEmpty()) {
            int parent = queue.remove(queue.size() - 1);
            for (java.util.Map.Entry<Integer, int[]> e : table.entrySet()) {
                int pid = e.getKey();
                if (e.getValue()[0] != parent || !seen.add(pid)) continue;
                if (e.getValue()[1] == 1) found.add(pid);
                queue.add(pid);
            }
        }
        return found;
    }
}
