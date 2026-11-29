package com.termux.app.crash;

import android.content.Context;

import androidx.annotation.NonNull;

import com.termux.BuildConfig;
import com.termux.app.settings.ConfigSettings;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxPropertyConstants;

import io.sentry.Sentry;
import io.sentry.SentryEvent;
import io.sentry.android.core.SentryAndroid;
import java.util.Collections;

/**
 * Opt-in crash reporting. Events contain a stack trace and fixed app release metadata only.
 * User supplied exception messages, contexts and breadcrumbs are removed before sending.
 */
public final class CrashReporting {
    private static final String ENABLED_KEY = TermuxPropertyConstants.KEY_SENTRY_ENABLED;
    private static final long CRASH_FLUSH_TIMEOUT_MS = 2_000;
    private static Thread.UncaughtExceptionHandler previousHandler;
    private static Thread.UncaughtExceptionHandler reportingHandler;
    private static Context applicationContext;
    private static boolean initialized;

    private CrashReporting() {}

    /** Apply the current config.yaml setting after the app properties have loaded. */
    public static synchronized void refresh(@NonNull Context context) {
        applicationContext = context.getApplicationContext();
        boolean enabled = Boolean.parseBoolean(ConfigSettings.get(context, ENABLED_KEY, "false"));
        if (!enabled) {
            if (initialized) {
                Sentry.close();
                initialized = false;
            }
            return;
        }

        if (!initialized) {
            SentryAndroid.init(context.getApplicationContext(), options -> {
                options.setDsn(BuildConfig.SENTRY_DSN);
                String release = "termuxpp-android@" + BuildConfig.VERSION_NAME;
                String revision = BuildConfig.GIT_REVISION;
                if (!revision.isEmpty() && !"unknown".equals(revision)
                    && !BuildConfig.VERSION_NAME.endsWith("+" + revision)) {
                    release += "+" + revision;
                }
                options.setRelease(release);
                options.setSendDefaultPii(false);
                options.setEnableNdk(false);
                options.setEnableUncaughtExceptionHandler(false);
                options.setEnableAutoSessionTracking(false);
                options.setTracesSampleRate(0.0);
                options.setAttachScreenshot(false);
                options.setAttachViewHierarchy(false);
                options.setBeforeBreadcrumb((breadcrumb, hint) -> null);
                options.setBeforeSend((event, hint) -> sanitize(event));
            });
            initialized = true;
        }
        installUncaughtExceptionHandler();
    }

    private static void installUncaughtExceptionHandler() {
        if (reportingHandler != null && Thread.getDefaultUncaughtExceptionHandler() == reportingHandler)
            return;

        previousHandler = Thread.getDefaultUncaughtExceptionHandler();
        reportingHandler = (thread, failure) -> {
            Context context = applicationContext;
            if (context != null && Boolean.parseBoolean(
                ConfigSettings.get(context, ENABLED_KEY, "false"))) {
                Sentry.captureException(failure);
                Sentry.flush(CRASH_FLUSH_TIMEOUT_MS);
            }
            if (previousHandler != null) previousHandler.uncaughtException(thread, failure);
        };
        Thread.setDefaultUncaughtExceptionHandler(reportingHandler);
    }

    private static SentryEvent sanitize(SentryEvent event) {
        if (event == null) return null;
        Context context = applicationContext;
        if (context == null || !Boolean.parseBoolean(
            ConfigSettings.get(context, ENABLED_KEY, "false"))) return null;
        event.setMessage(null);
        event.setUser(null);
        event.setRequest(null);
        event.getContexts().clear();
        event.getTags().clear();
        event.setBreadcrumbs(Collections.emptyList());
        event.setThreads(null);
        if (event.getExceptions() != null)
            event.getExceptions().forEach(exception -> exception.setValue(null));
        return event;
    }
}
