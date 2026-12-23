package com.termux.app.update;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.os.Build;
import android.text.format.Formatter;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.termux.BuildConfig;
import com.termux.R;
import com.termux.app.activities.SettingsActivity;
import com.termux.app.fragments.settings.UpdatesPreferencesFragment;

import java.util.concurrent.TimeUnit;

import dev.pschmitt.termux.shared.logger.Logger;
import dev.pschmitt.termux.shared.notification.NotificationUtils;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxAppSharedProperties;

/**
 * Tells that a newer TermuxPP exists: a check about once a day ({@link UpdateNoticeJobService}) and one
 * notification per newer build. It opens the Updates screen, where the download starts after a confirmation;
 * nothing is downloaded from here. Setting {@code integrations.update-notices}.
 */
public final class UpdateNotice {

    /** The Updates screen as {@link SettingsActivity#EXTRA_OPEN_SETTING} names it. */
    static final String SCREEN = UpdatesPreferencesFragment.class.getName() + "#update_app_core";

    static final int JOB_ID = 0x54600001;
    static final int NOTIFICATION_ID = 1344;
    private static final long INTERVAL_MS = TimeUnit.DAYS.toMillis(1);
    private static final String LOG_TAG = "UpdateNotice";
    private static final String CHANNEL_ID = "termux_app_updates";
    private static final String PREFERENCES = "update_notice";
    /** The commit of the build the last notice was about; gone once it is installed. */
    private static final String KEY_COMMIT = "commit";

    private UpdateNotice() {}

    /** Removes the notice when its build is installed now, and keeps the daily check scheduled. */
    public static void onAppStart(@NonNull Context context) {
        String commit = noticed(context);
        InstalledBuild installed = InstalledBuild.parse(BuildConfig.GIT_REVISION);
        if (commit != null && installed.commit != null && commit.startsWith(installed.commit)) clear(context);
        schedule(context);
    }

    private static void schedule(@NonNull Context context) {
        JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) return;
        // Scheduling it again would start the interval anew at each start of the app
        for (JobInfo job : scheduler.getAllPendingJobs()) if (job.getId() == JOB_ID) return;
        JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(context, UpdateNoticeJobService.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(INTERVAL_MS)
            .setPersisted(true)
            .build();
        if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
            Logger.logWarn(LOG_TAG, "The daily update check could not be scheduled");
        }
    }

    static boolean isEnabled(@NonNull Context context) {
        TermuxAppSharedProperties properties = TermuxAppSharedProperties.getProperties();
        if (properties == null) properties = TermuxAppSharedProperties.init(context);
        return properties.isUpdateNotices();
    }

    /** Whether a notice was shown for a build that is not installed yet. */
    public static boolean isPending(@NonNull Context context) {
        return noticed(context) != null;
    }

    /** Whether a download would use mobile data or a metered Wi-Fi. */
    public static boolean isMetered(@NonNull Context context) {
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        return manager != null && manager.isActiveNetworkMetered();
    }

    static void onChecked(@NonNull Context context, @NonNull UpdateState state) {
        if (state.phase == UpdateState.Phase.UP_TO_DATE) {
            clear(context);
        } else if (state.phase == UpdateState.Phase.AVAILABLE && state.offer != null
            // One notice per build: a dismissed one stays away
            && !state.offer.commit.equals(noticed(context))) {
            show(context, state.offer);
        }
    }

    private static void show(@NonNull Context context, @NonNull UpdateChecker.Offer offer) {
        NotificationManager manager = NotificationUtils.getNotificationManager(context);
        if (manager == null) return;
        ensureChannel(context, manager);
        Intent screen = new Intent(context, SettingsActivity.class)
            .putExtra(SettingsActivity.EXTRA_OPEN_SETTING, SCREEN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent open = PendingIntent.getActivity(context, NOTIFICATION_ID, screen,
            PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        String text = context.getString(R.string.termux_update_notice_text, offer.shortCommit(),
            Formatter.formatShortFileSize(context, offer.apk.size));
        Notification notification = new NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_service_notification)
            .setContentTitle(context.getString(R.string.termux_update_notice_title))
            .setContentText(text)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .addAction(R.drawable.ui_ic_system_update,
                context.getString(R.string.termux_update_confirm_positive), open)
            .setAutoCancel(true)
            .build();
        manager.notify(NOTIFICATION_ID, notification);
        preferences(context).edit().putString(KEY_COMMIT, offer.commit).apply();
    }

    /**
     * Quiet, but not of low importance: Android 16 groups low ones with the session notification, and a tap on
     * that group opens the terminal instead of the Updates screen.
     */
    private static void ensureChannel(@NonNull Context context, @NonNull NotificationManager manager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
            context.getString(R.string.termux_update_notice_channel), NotificationManager.IMPORTANCE_DEFAULT);
        channel.setSound(null, null);
        channel.enableVibration(false);
        manager.createNotificationChannel(channel);
    }

    static void clear(@NonNull Context context) {
        if (noticed(context) == null) return;
        preferences(context).edit().remove(KEY_COMMIT).apply();
        NotificationManager manager = NotificationUtils.getNotificationManager(context);
        if (manager != null) manager.cancel(NOTIFICATION_ID);
    }

    @Nullable
    private static String noticed(@NonNull Context context) {
        return preferences(context).getString(KEY_COMMIT, null);
    }

    private static SharedPreferences preferences(@NonNull Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }
}
