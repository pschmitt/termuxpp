package com.termux.app.timers;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.pschmitt.termux.shared.logger.Logger;
import dev.pschmitt.termux.shared.shell.command.ExecutionCommand.Runner;
import dev.pschmitt.termux.shared.termux.TermuxConstants;
import dev.pschmitt.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_SERVICE;
import dev.pschmitt.termux.shared.termux.nix.TermuxNix;

/**
 * Runs a timer's command in the background through {@code TermuxService}, like an intent script: in the Nix guest
 * (through {@code nixpp login}) for a timer in the guest's home, else with the native shell. A partial wake lock
 * keeps the device awake until the result arrives at {@link TimerResultReceiver} or the timeout passes.
 */
public final class TimerRunner {

    private static final String LOG_TAG = "TimerRunner";

    static final String EXTRA_RUN = "run";
    static final String EXTRA_TRIGGER = "trigger";

    /** Wake locks of runs in progress, by {@code NAME/RUN}. */
    private static final Map<String, PowerManager.WakeLock> WAKE_LOCKS = new HashMap<>();

    private TimerRunner() {}

    /** What {@link #fire} did. */
    public enum Outcome {
        STARTED, SKIPPED_RUNNING, NOT_FOUND, FAILED,
        /** A scheduled run whose due time was already handled (by a rescan that found it due first). */
        ALREADY_HANDLED
    }

    /**
     * Run a timer now. A scheduled run (not a manual one) moves the timer's next due time on, even when it is
     * skipped because the previous run is still going ({@code Overlap=skip}).
     *
     * @param due when it was due (millis), for {@code TPP_TIMER_SCHEDULED}
     */
    @NonNull
    public static Outcome fire(@NonNull Context context, @NonNull String name, long due, @NonNull Timers.Trigger trigger) {
        Context app = context.getApplicationContext();
        Timers.Entry entry = Timers.scan().get(name);
        if (entry == null || entry.timer == null || (!entry.timer.enabled && trigger != Timers.Trigger.MANUAL)) {
            Logger.logError(LOG_TAG, "Not running timer " + name + ": "
                + (entry == null ? "it is gone" : entry.timer == null ? entry.error : "it is disabled"));
            TimerScheduler.cancel(app, name);
            return Outcome.NOT_FOUND;
        }
        TimerFile timer = entry.timer;
        ZoneId zone = ZoneId.systemDefault();
        long now = System.currentTimeMillis();
        long run;
        Integer lastExit;
        synchronized (TimerState.class) {
            TimerState.Item item = TimerState.item(name, now);
            boolean manual = trigger == Timers.Trigger.MANUAL;
            if (!manual && item.lastDue >= due) {
                // The app started for this alarm and its rescan already ran the timer.
                TimerScheduler.scheduleNext(app, entry);
                return Outcome.ALREADY_HANDLED;
            }
            if (!manual) item.lastDue = now;
            if (timer.overlap == TimerFile.Overlap.SKIP && item.isRunning(now)) {
                TimerState.save();
                String message = "skipped (" + trigger.label() + "): the run started "
                    + Instant.ofEpochMilli(item.running).atZone(zone).toOffsetDateTime() + " is still going";
                Logger.logInfo(LOG_TAG, "Timer " + name + " " + message);
                TimerState.appendLog(name, "--- " + Instant.ofEpochMilli(now).atZone(zone).toOffsetDateTime() + " "
                    + message + "\n");
                if (!manual) TimerScheduler.scheduleNext(app, entry);
                return Outcome.SKIPPED_RUNNING;
            }
            // Unique per timer even for runs in the same millisecond.
            run = Math.max(now, item.running + 1);
            lastExit = item.lastExit;
            item.lastStart = now;
            item.lastTrigger = trigger.label();
            item.running = run;
            item.runningUntil = now + timer.timeout.toMillis() + 60_000;
            TimerState.save();
        }

        if (timer.wakeLock) acquireWakeLock(app, name, run, timer.timeout.toMillis() + 60_000);

        List<String> arguments = new ArrayList<>();
        String executable;
        if (entry.guest) {
            // nixpp login is the one entry from the native side into the guest.
            executable = TermuxNix.NIXPP_PATH;
            arguments.add("login");
        } else {
            executable = "/system/bin/sh";
        }
        arguments.add("-c");
        arguments.add(Timers.wrapper(timer.timeout.getSeconds()));
        arguments.add("tpp-timer");
        arguments.add(timer.command);
        arguments.addAll(Timers.environment(entry, trigger, due, lastExit, zone));

        Intent execution = new Intent(TERMUX_SERVICE.ACTION_SERVICE_EXECUTE,
            new Uri.Builder().scheme(TERMUX_SERVICE.URI_SCHEME_SERVICE_EXECUTE).path(executable).build());
        execution.setClassName(TermuxConstants.TERMUX_PACKAGE_NAME, TermuxConstants.TERMUX_APP.TERMUX_SERVICE_NAME);
        execution.putExtra(TERMUX_SERVICE.EXTRA_ARGUMENTS, arguments.toArray(new String[0]));
        execution.putExtra(TERMUX_SERVICE.EXTRA_RUNNER, Runner.APP_SHELL.getName());
        execution.putExtra(TERMUX_SERVICE.EXTRA_BACKGROUND, true);
        execution.putExtra(TERMUX_SERVICE.EXTRA_COMMAND_LABEL, "Timer " + name);
        execution.putExtra(TERMUX_SERVICE.EXTRA_PENDING_INTENT, resultIntent(app, name, run, trigger));

        Logger.logInfo(LOG_TAG, "Running timer " + name + (entry.guest ? " in the guest" : "") + " ("
            + trigger.label() + ")");
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) app.startForegroundService(execution);
            else app.startService(execution);
        } catch (RuntimeException e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to start timer " + name, e);
            finished(app, name, run, trigger, null, "", "", "could not start: " + e.getMessage());
            return Outcome.FAILED;
        } finally {
            if (trigger != Timers.Trigger.MANUAL) TimerScheduler.scheduleNext(app, entry);
        }
        return Outcome.STARTED;
    }

    @NonNull
    private static PendingIntent resultIntent(@NonNull Context context, @NonNull String name, long run,
                                              @NonNull Timers.Trigger trigger) {
        Intent intent = new Intent(context, TimerResultReceiver.class)
            .setData(new Uri.Builder().scheme("termuxpp-timer-run").opaquePart(name + "/" + run).build())
            .putExtra(TimerScheduler.EXTRA_NAME, name)
            .putExtra(EXTRA_RUN, run)
            .putExtra(EXTRA_TRIGGER, trigger.name());
        // TermuxService fills in the result, so the intent must stay mutable.
        int mutable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0;
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_ONE_SHOT | mutable);
    }

    /**
     * Record the end of a run: its state, a log entry with the output, and the wake lock released.
     *
     * @param exit the exit status, {@code null} if the command did not run to an exit
     */
    static void finished(@NonNull Context context, @NonNull String name, long run, @NonNull Timers.Trigger trigger,
                         @Nullable Integer exit, @NonNull String stdout, @NonNull String stderr,
                         @Nullable String error) {
        ZoneId zone = ZoneId.systemDefault();
        long now = System.currentTimeMillis();
        synchronized (TimerState.class) {
            TimerState.Item item = TimerState.item(name, now);
            if (item.running == run) {
                item.running = 0;
                item.runningUntil = 0;
            }
            item.lastEnd = now;
            item.lastExit = exit == null ? -1 : exit;
            TimerState.save();
        }
        StringBuilder log = new StringBuilder()
            .append("--- ").append(Instant.ofEpochMilli(run).atZone(zone).toOffsetDateTime()).append(' ')
            .append(trigger.label()).append(": ")
            .append(exit == null ? "failed" : exit == 124 ? "timed out (exit 124)" : "exit " + exit)
            .append(" after ").append(Math.max(0, (now - run) / 1000)).append("s\n");
        if (error != null && !error.isEmpty()) log.append("error: ").append(error.trim()).append('\n');
        appendOutput(log, stdout, "");
        appendOutput(log, stderr, "stderr: ");
        TimerState.appendLog(name, log.toString());
        Logger.logInfo(LOG_TAG, "Timer " + name + " finished: " + (exit == null ? "failed" : "exit " + exit));
        releaseWakeLock(name, run);
    }

    private static void appendOutput(StringBuilder log, String output, String prefix) {
        if (output.isEmpty()) return;
        for (String line : output.split("\n", -1)) {
            if (!line.isEmpty()) log.append(prefix).append(line).append('\n');
        }
    }

    private static synchronized void acquireWakeLock(Context context, String name, long run, long timeoutMs) {
        PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (power == null) return;
        PowerManager.WakeLock lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
            TermuxConstants.TERMUX_APP_NAME + ":timer:" + name);
        lock.setReferenceCounted(false);
        lock.acquire(timeoutMs);
        WAKE_LOCKS.put(name + "/" + run, lock);
    }

    private static synchronized void releaseWakeLock(String name, long run) {
        PowerManager.WakeLock lock = WAKE_LOCKS.remove(name + "/" + run);
        if (lock != null && lock.isHeld()) lock.release();
    }
}
