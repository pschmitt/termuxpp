package dev.pschmitt.termux.shared.android;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;

import androidx.annotation.NonNull;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Counts the app's started (visible) activities, on any display. Android lets an app start
 * activities while it shows a window, so this tells a visible session, including one on a secondary
 * or virtual display, from a background caller without requiring "Display over other apps".
 */
public final class VisibleActivityTracker {

    private static final AtomicInteger sStarted = new AtomicInteger();
    private static boolean sRegistered;

    private VisibleActivityTracker() {}

    /** Start tracking the activities of {@code application}; later calls are ignored. */
    public static synchronized void register(@NonNull Application application) {
        if (sRegistered) return;
        sRegistered = true;
        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(@NonNull Activity activity, Bundle state) {}
            @Override public void onActivityStarted(@NonNull Activity activity) { onStarted(); }
            @Override public void onActivityResumed(@NonNull Activity activity) {}
            @Override public void onActivityPaused(@NonNull Activity activity) {}
            @Override public void onActivityStopped(@NonNull Activity activity) { onStopped(); }
            @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle state) {}
            @Override public void onActivityDestroyed(@NonNull Activity activity) {}
        });
    }

    static void onStarted() {
        sStarted.incrementAndGet();
    }

    static void onStopped() {
        // Never below zero: an activity that started before register() still stops later.
        sStarted.updateAndGet(count -> Math.max(0, count - 1));
    }

    /** Whether at least one activity of this process is started (visible). */
    public static boolean hasVisibleActivity() {
        return sStarted.get() > 0;
    }

    static void reset() {
        sStarted.set(0);
    }
}
