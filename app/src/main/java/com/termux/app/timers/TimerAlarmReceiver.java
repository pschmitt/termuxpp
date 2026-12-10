package com.termux.app.timers;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import dev.pschmitt.termux.shared.logger.Logger;

/**
 * A timer's alarm went off ({@link TimerScheduler#ACTION_FIRE}), or something moved every due time: boot, an app
 * update, the clock or the time zone. The work runs on the timers' thread while the broadcast (and the system's
 * wake lock for the alarm) is held open.
 */
public class TimerAlarmReceiver extends BroadcastReceiver {

    private static final String LOG_TAG = "TimerAlarmReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        PendingResult pending = goAsync();
        Context app = context.getApplicationContext();
        if (TimerScheduler.ACTION_FIRE.equals(action)) {
            String name = intent.getStringExtra(TimerScheduler.EXTRA_NAME);
            long due = intent.getLongExtra(TimerScheduler.EXTRA_DUE, System.currentTimeMillis());
            if (name == null) {
                pending.finish();
                return;
            }
            TimerScheduler.EXECUTOR.execute(() -> {
                try {
                    TimerRunner.fire(app, name, due, Timers.Trigger.SCHEDULE);
                } catch (RuntimeException e) {
                    Logger.logStackTraceWithMessage(LOG_TAG, "Timer " + name + " failed", e);
                } finally {
                    pending.finish();
                }
            });
            return;
        }
        switch (action) {
            case Intent.ACTION_BOOT_COMPLETED:
            case Intent.ACTION_MY_PACKAGE_REPLACED:
            case Intent.ACTION_TIME_CHANGED:
            case Intent.ACTION_TIMEZONE_CHANGED:
                TimerScheduler.rescheduleAllAsync(app, action.replaceFirst("^android\\.intent\\.action\\.", ""),
                    pending::finish);
                return;
            default:
                pending.finish();
        }
    }
}
