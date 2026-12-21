package com.termux.app;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntSupplier;

/**
 * Saves battery while the app is not visible, in two steps that follow {@link #onHidden}:
 * <ol>
 * <li>after {@code sessions.background.pause-output-after} seconds the output of the ssh::tmux sessions stops being
 * read, so ssh stops receiving tmux redraws;</li>
 * <li>after {@code sessions.background.suspend-tmux-after} seconds the phone's tmux clients are suspended on the
 * hosts, through the daemon of each host.</li>
 * </ol>
 * {@link #onVisible} undoes both: the hosts are resumed first, and only then the pause is lifted, so the redraw the
 * resumed client sends is read. Every step runs on the one scheduler thread (the main thread), nothing polls, and a
 * timer that has not fired when the app is visible again is cancelled. The hosts that were suspended are persisted,
 * so a restart of the app resumes them.
 */
public final class BackgroundSaver {

    /** Delayed work on one thread; the main {@link android.os.Handler} in the app. */
    public interface Scheduler {
        void postDelayed(@NonNull Runnable runnable, long delayMs);

        void cancel(@NonNull Runnable runnable);
    }

    /** What a daemon answered to a suspend request. */
    public interface SuspendReply {
        /** The daemon suspended {@code clients} tmux clients of this connection. */
        void onSuspended(int clients);

        /** The daemon is older and has no such route (404): skipped. */
        void onUnsupported();

        void onFailed();
    }

    /** The tmux daemon of a host. Replies arrive on the scheduler thread; calls must not block it. */
    public interface Daemon {
        void suspend(@NonNull String host, @NonNull SuspendReply reply);

        /** Resumes the clients; {@code done} runs whatever the answer was (also 404 and errors). */
        void resume(@NonNull String host, @NonNull Runnable done);
    }

    /** What the sessions offer: the pause and the hosts they connect. */
    public interface Sessions {
        void setOutputPaused(boolean paused);

        @NonNull
        List<String> hosts();
    }

    /** The persisted set of suspended hosts. */
    public interface Store {
        @NonNull
        Set<String> load();

        void save(@NonNull Set<String> hosts);
    }

    /** How long a resume may delay lifting the pause when a daemon does not answer. */
    static final long RESUME_TIMEOUT_MS = 3000;

    private final Scheduler mScheduler;
    private final Sessions mSessions;
    private final Daemon mDaemon;
    private final Store mStore;
    private final IntSupplier mPauseAfterSeconds;
    private final IntSupplier mSuspendAfterSeconds;

    private boolean mHidden;
    private boolean mOutputPaused;
    /** Counts visible transitions, so a stale resume does not lift the pause of a later hide. */
    private int mGeneration;
    private int mResumesLeft;
    private final Set<String> mSuspendInFlight = new LinkedHashSet<>();

    private final Runnable mPause = this::pauseOutput;
    private final Runnable mSuspend = this::suspendTmux;
    private final Runnable mResumeTimeout = this::liftPauseIfVisible;

    public BackgroundSaver(@NonNull Scheduler scheduler, @NonNull Sessions sessions, @NonNull Daemon daemon,
                           @NonNull Store store, @NonNull IntSupplier pauseAfterSeconds,
                           @NonNull IntSupplier suspendAfterSeconds) {
        mScheduler = scheduler;
        mSessions = sessions;
        mDaemon = daemon;
        mStore = store;
        mPauseAfterSeconds = pauseAfterSeconds;
        mSuspendAfterSeconds = suspendAfterSeconds;
    }

    /** The app is not visible: starts the timers (the settings are read now). */
    public void onHidden() {
        if (mHidden) return;
        mHidden = true;
        mGeneration++;
        int pause = mPauseAfterSeconds.getAsInt();
        int suspend = mSuspendAfterSeconds.getAsInt();
        if (pause > 0) mScheduler.postDelayed(mPause, pause * 1000L);
        if (suspend > 0) mScheduler.postDelayed(mSuspend, suspend * 1000L);
    }

    /** The app is visible: cancels the timers, resumes the hosts, then lifts the pause. */
    public void onVisible() {
        mHidden = false;
        mGeneration++;
        mScheduler.cancel(mPause);
        mScheduler.cancel(mSuspend);
        Set<String> hosts = new LinkedHashSet<>(mStore.load());
        hosts.addAll(mSuspendInFlight);
        resumeThenLift(hosts);
    }

    /** At the start of the app: resumes hosts that a previous run left suspended, without touching the timers. */
    public void recoverPersisted() {
        Set<String> hosts = mStore.load();
        if (hosts.isEmpty()) return;
        for (String host : hosts) mDaemon.resume(host, () -> { });
        mStore.save(new LinkedHashSet<>());
    }

    private void pauseOutput() {
        mOutputPaused = true;
        mSessions.setOutputPaused(true);
    }

    private void suspendTmux() {
        for (String host : mSessions.hosts()) {
            Set<String> persisted = new LinkedHashSet<>(mStore.load());
            // Persisted first: a restart in the middle still resumes it
            if (persisted.add(host)) mStore.save(persisted);
            mSuspendInFlight.add(host);
            final int generation = mGeneration;
            mDaemon.suspend(host, new SuspendReply() {
                @Override
                public void onSuspended(int clients) {
                    mSuspendInFlight.remove(host);
                    if (generation != mGeneration) {
                        // Visible again meanwhile: undo what just landed
                        mDaemon.resume(host, () -> { });
                        forget(host);
                    } else if (clients <= 0) {
                        forget(host);
                    }
                }

                @Override
                public void onUnsupported() {
                    mSuspendInFlight.remove(host);
                    forget(host);
                }

                @Override
                public void onFailed() {
                    mSuspendInFlight.remove(host);
                    forget(host);
                }
            });
        }
    }

    private void forget(@NonNull String host) {
        Set<String> persisted = new LinkedHashSet<>(mStore.load());
        if (persisted.remove(host)) mStore.save(persisted);
    }

    private void resumeThenLift(@NonNull Set<String> hosts) {
        mSuspendInFlight.clear();
        if (hosts.isEmpty()) {
            liftPause();
            return;
        }
        final int generation = mGeneration;
        mResumesLeft = hosts.size();
        mScheduler.cancel(mResumeTimeout);
        mScheduler.postDelayed(mResumeTimeout, RESUME_TIMEOUT_MS);
        for (String host : new ArrayList<>(hosts)) {
            mDaemon.resume(host, () -> {
                forget(host);
                if (generation != mGeneration) return;
                if (--mResumesLeft <= 0) {
                    mScheduler.cancel(mResumeTimeout);
                    liftPauseIfVisible();
                }
            });
        }
    }

    private void liftPauseIfVisible() {
        if (!mHidden) liftPause();
    }

    private void liftPause() {
        if (!mOutputPaused) return;
        mOutputPaused = false;
        mSessions.setOutputPaused(false);
    }
}
