package com.termux.app.timers;

import android.app.job.JobParameters;
import android.app.job.JobService;

import dev.pschmitt.termux.shared.logger.Logger;

/** Runs a timer with {@code [Conditions]} once JobScheduler finds them met (and its due time reached). */
public class TimerJobService extends JobService {

    private static final String LOG_TAG = "TimerJobService";

    @Override
    public boolean onStartJob(JobParameters params) {
        String name = params.getExtras().getString(TimerScheduler.EXTRA_NAME);
        long due = params.getExtras().getLong(TimerScheduler.EXTRA_DUE, System.currentTimeMillis());
        if (name == null) return false;
        TimerScheduler.EXECUTOR.execute(() -> {
            try {
                TimerRunner.fire(getApplicationContext(), name, due, Timers.Trigger.SCHEDULE);
            } catch (RuntimeException e) {
                Logger.logStackTraceWithMessage(LOG_TAG, "Timer " + name + " failed", e);
            } finally {
                // The command runs on in TermuxService; the job only starts it.
                jobFinished(params, false);
            }
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
