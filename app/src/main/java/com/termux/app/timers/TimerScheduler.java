package com.termux.app.timers;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.PersistableBundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.pschmitt.termux.shared.logger.Logger;
import dev.pschmitt.termux.shared.termux.TermuxConstants;

/**
 * Arms one alarm or job per timer for its next due time. A timer without {@code [Conditions]} gets an alarm that
 * wakes the device ({@code setExactAndAllowWhileIdle}, or an inexact one with {@code Exact=false}); one with
 * conditions gets a JobScheduler job that may run from that time on once the conditions hold.
 *
 * <p>{@link #rescheduleAll} rescans the files and rearms everything. It runs when the app starts, after boot, an
 * app update, a clock or time zone change, a change in the timer directories, {@code tpp timers reload}, and on
 * every run. Timers that are due (missed while the phone was off or the app was not running) run then.
 */
public final class TimerScheduler {

    private static final String LOG_TAG = "TimerScheduler";

    static final String ACTION_FIRE = TermuxConstants.TERMUX_PACKAGE_NAME + ".TIMER_FIRE";
    static final String EXTRA_NAME = "name";
    static final String EXTRA_DUE = "due";

    /** Job ids of timers: this base plus 20 bits of the name's hash, far from ids people pick for tpp job-scheduler. */
    private static final int JOB_ID_BASE = 0x54500000;

    /** A due time this much in the past was missed rather than just reached. */
    private static final long CATCH_UP_SLACK_MS = 60_000;

    /** Rescans and runs happen here, one at a time, off the main thread. */
    static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "TermuxPP timers");
        thread.setDaemon(true);
        return thread;
    });

    private TimerScheduler() {}

    /** The result of {@link #rescheduleAll}. */
    public static final class Summary {
        public int timers;
        public int armed;
        public int invalid;
        public int ran;
    }

    /** Rescan the timer files, arm every active timer and run the ones that are due. */
    @NonNull
    public static Summary rescheduleAll(@NonNull Context context, @NonNull String reason) {
        Context app = context.getApplicationContext();
        Summary summary = new Summary();
        List<Timers.Entry> due = new ArrayList<>();
        List<Long> dueTimes = new ArrayList<>();
        synchronized (TimerState.class) {
            long now = System.currentTimeMillis();
            Map<String, Timers.Entry> entries = Timers.scan();
            Map<String, TimerState.Item> items = TimerState.items();
            for (Map.Entry<String, TimerState.Item> known : items.entrySet()) {
                Timers.Entry entry = entries.get(known.getKey());
                if ((entry == null || !entry.active()) && known.getValue().next != 0) {
                    cancel(app, known.getKey());
                    known.getValue().next = 0;
                }
            }
            for (Timers.Entry entry : entries.values()) {
                summary.timers++;
                if (entry.timer == null) {
                    summary.invalid++;
                    Logger.logError(LOG_TAG, "Ignoring timer " + entry.name + " (~/" + entry.homePath + "): " + entry.error);
                    continue;
                }
                if (!entry.timer.enabled) continue;
                TimerState.Item item = TimerState.item(entry.name, now);
                long when = dueTime(entry, item, now);
                if (when < 0) {
                    cancel(app, entry.name);
                    item.next = 0;
                } else if (when <= now) {
                    due.add(entry);
                    dueTimes.add(when);
                } else {
                    arm(app, entry, item, when, now);
                    summary.armed++;
                }
            }
            TimerState.save();
        }
        for (int i = 0; i < due.size(); i++) {
            long when = dueTimes.get(i);
            Timers.Trigger trigger = when < System.currentTimeMillis() - CATCH_UP_SLACK_MS
                ? Timers.Trigger.CATCH_UP : Timers.Trigger.SCHEDULE;
            TimerRunner.fire(app, due.get(i).name, when, trigger);
            summary.ran++;
        }
        Logger.logInfo(LOG_TAG, "Rescheduled timers (" + reason + "): " + summary.timers + " found, " + summary.armed
            + " armed, " + summary.ran + " due now, " + summary.invalid + " invalid");
        return summary;
    }

    /** {@link #rescheduleAll} on the timers' thread. */
    public static void rescheduleAllAsync(@NonNull Context context, @NonNull String reason,
                                          @Nullable Runnable done) {
        Context app = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                rescheduleAll(app, reason);
            } catch (RuntimeException e) {
                Logger.logStackTraceWithMessage(LOG_TAG, "Rescheduling timers failed", e);
            } finally {
                if (done != null) done.run();
            }
        });
    }

    private static long dueTime(@NonNull Timers.Entry entry, @NonNull TimerState.Item item, long now) {
        // Armed for a time that has passed without a run: the alarm or job is late (Android delivers alarms of
        // background apps with some delay). Run it now rather than rearming past it.
        if (Timers.armedAndMissed(item.next, item.lastDue, now)) return item.next;
        //noinspection ConstantConditions
        return Timers.due(entry.timer.schedule, entry.timer.persistent, item.firstSeen, item.lastDue, now,
            ZoneId.systemDefault());
    }

    /** Arm a timer after a run (or a skipped one) changed its state. */
    static void scheduleNext(@NonNull Context context, @NonNull Timers.Entry entry) {
        synchronized (TimerState.class) {
            long now = System.currentTimeMillis();
            TimerState.Item item = TimerState.item(entry.name, now);
            long when = dueTime(entry, item, now);
            if (when < 0) {
                cancel(context, entry.name);
                item.next = 0;
            } else {
                // Not again right away, whatever the schedule says.
                arm(context, entry, item, Math.max(when, now + CATCH_UP_SLACK_MS), now);
            }
            TimerState.save();
        }
    }

    private static void arm(@NonNull Context context, @NonNull Timers.Entry entry, @NonNull TimerState.Item item,
                            long when, long now) {
        TimerFile timer = entry.timer;
        if (timer == null) return;
        if (timer.hasConditions()) {
            cancelAlarm(context, entry.name);
            JobInfo.Builder builder = new JobInfo.Builder(jobId(entry.name),
                new ComponentName(context, TimerJobService.class))
                .setMinimumLatency(Math.max(0, when - now))
                .setRequiresCharging(timer.charging)
                .setRequiresDeviceIdle(timer.idle)
                .setPersisted(false);
            switch (timer.network) {
                case ANY: builder.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY); break;
                case UNMETERED: builder.setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED); break;
                case NOT_ROAMING:
                    builder.setRequiredNetworkType(Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                        ? JobInfo.NETWORK_TYPE_NOT_ROAMING : JobInfo.NETWORK_TYPE_ANY);
                    break;
                case CELLULAR:
                    builder.setRequiredNetworkType(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                        ? JobInfo.NETWORK_TYPE_CELLULAR : JobInfo.NETWORK_TYPE_ANY);
                    break;
                default: break;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                builder.setRequiresBatteryNotLow(timer.batteryNotLow);
                builder.setRequiresStorageNotLow(timer.storageNotLow);
            }
            PersistableBundle extras = new PersistableBundle();
            extras.putString(EXTRA_NAME, entry.name);
            extras.putLong(EXTRA_DUE, when);
            builder.setExtras(extras);
            JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler == null || scheduler.schedule(builder.build()) != JobScheduler.RESULT_SUCCESS) {
                Logger.logError(LOG_TAG, "Could not schedule the job of timer " + entry.name);
                item.next = 0;
                return;
            }
            item.job = true;
        } else {
            cancelJob(context, entry.name);
            AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (alarms == null) return;
            PendingIntent fire = PendingIntent.getBroadcast(context, 0, fireIntent(context, entry.name, when),
                PendingIntent.FLAG_UPDATE_CURRENT | immutable());
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                if (timer.exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, fire);
                else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, fire);
            } else {
                if (timer.exact) alarms.setExact(AlarmManager.RTC_WAKEUP, when, fire);
                else alarms.set(AlarmManager.RTC_WAKEUP, when, fire);
            }
            item.job = false;
        }
        item.next = when;
    }

    @NonNull
    private static Intent fireIntent(@NonNull Context context, @NonNull String name, long when) {
        // The data makes the pending intents of different timers distinct.
        return new Intent(context, TimerAlarmReceiver.class)
            .setAction(ACTION_FIRE)
            .setData(new Uri.Builder().scheme("termuxpp-timer").opaquePart(name).build())
            .putExtra(EXTRA_NAME, name)
            .putExtra(EXTRA_DUE, when);
    }

    static int immutable() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0;
    }

    static int jobId(@NonNull String name) {
        return JOB_ID_BASE + (name.hashCode() & 0xFFFFF);
    }

    /** Disarm a timer's alarm and job. */
    static void cancel(@NonNull Context context, @NonNull String name) {
        cancelAlarm(context, name);
        cancelJob(context, name);
    }

    private static void cancelAlarm(@NonNull Context context, @NonNull String name) {
        AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        PendingIntent fire = PendingIntent.getBroadcast(context, 0, fireIntent(context, name, 0),
            PendingIntent.FLAG_NO_CREATE | immutable());
        if (fire != null) {
            if (alarms != null) alarms.cancel(fire);
            fire.cancel();
        }
    }

    private static void cancelJob(@NonNull Context context, @NonNull String name) {
        JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) return;
        int id = jobId(name);
        for (JobInfo job : scheduler.getAllPendingJobs()) {
            if (job.getId() == id && TimerJobService.class.getName().equals(job.getService().getClassName())) {
                scheduler.cancel(id);
                return;
            }
        }
    }
}
