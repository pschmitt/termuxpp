package com.termux.app.timers;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import dev.pschmitt.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_SERVICE;

/** The result of a timer's run, sent by {@code TermuxService} through the run's pending intent. */
public class TimerResultReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String name = intent.getStringExtra(TimerScheduler.EXTRA_NAME);
        long run = intent.getLongExtra(TimerRunner.EXTRA_RUN, 0);
        if (name == null || run == 0) return;
        Timers.Trigger trigger;
        try {
            trigger = Timers.Trigger.valueOf(intent.getStringExtra(TimerRunner.EXTRA_TRIGGER));
        } catch (IllegalArgumentException | NullPointerException e) {
            trigger = Timers.Trigger.SCHEDULE;
        }
        Bundle result = intent.getBundleExtra(TERMUX_SERVICE.EXTRA_PLUGIN_RESULT_BUNDLE);
        Integer exit = null;
        String stdout = "";
        String stderr = "";
        String error = null;
        if (result != null) {
            if (result.containsKey(TERMUX_SERVICE.EXTRA_PLUGIN_RESULT_BUNDLE_EXIT_CODE))
                exit = result.getInt(TERMUX_SERVICE.EXTRA_PLUGIN_RESULT_BUNDLE_EXIT_CODE);
            stdout = nonNull(result.getString(TERMUX_SERVICE.EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT));
            stderr = nonNull(result.getString(TERMUX_SERVICE.EXTRA_PLUGIN_RESULT_BUNDLE_STDERR));
            error = result.getString(TERMUX_SERVICE.EXTRA_PLUGIN_RESULT_BUNDLE_ERRMSG);
        } else {
            error = "no result";
        }
        TimerRunner.finished(context.getApplicationContext(), name, run, trigger, exit, stdout, stderr, error);
    }

    private static String nonNull(String text) {
        return text == null ? "" : text;
    }
}
