package com.termux.app.timers;

import android.content.Context;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;

import com.termux.app.intents.IntentScripts;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Rescans the timers when their directories change while the app runs: a new or edited {@code .timer} file, or a
 * Home Manager switch that replaced the links (or the directories). Changes made while the app is not running
 * are picked up at the next start, alarm or {@code tpp timers reload}.
 */
public final class TimerDirWatcher {

    private static final long DEBOUNCE_MS = 2000;
    private static final int EVENTS = FileObserver.CREATE | FileObserver.DELETE | FileObserver.MOVED_FROM
        | FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE | FileObserver.ATTRIB | FileObserver.DELETE_SELF
        | FileObserver.MOVE_SELF;

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    /** Kept here: a FileObserver that is garbage collected stops watching. */
    private static final List<FileObserver> OBSERVERS = new ArrayList<>();
    private static Context sContext;

    private static final Runnable RESCAN = () -> {
        // The directories may have appeared or been replaced.
        watch();
        TimerScheduler.rescheduleAllAsync(sContext, "files changed", null);
    };

    private TimerDirWatcher() {}

    /** Arm the timers and watch their directories; call once, on the main thread, when the app starts. */
    public static void start(@NonNull Context context) {
        sContext = context.getApplicationContext();
        watch();
        TimerScheduler.rescheduleAllAsync(sContext, "app start", null);
    }

    private static void watch() {
        for (FileObserver observer : OBSERVERS) observer.stopWatching();
        OBSERVERS.clear();
        Set<String> paths = new LinkedHashSet<>();
        for (String dir : Timers.DIRS_HOME_PATHS) {
            for (File file : IntentScripts.homeFiles(dir)) {
                paths.add(file.getPath());
                // The parent sees the directory itself appear or be replaced by a link.
                File parent = file.getParentFile();
                if (parent != null) paths.add(parent.getPath());
            }
        }
        for (String path : paths) {
            if (!new File(path).isDirectory()) continue;
            @SuppressWarnings("deprecation")
            FileObserver observer = new FileObserver(path, EVENTS) {
                @Override
                public void onEvent(int event, String name) {
                    // stopWatching() reports IN_IGNORED here, which is no change; without this check every
                    // rescan (which rewatches) would schedule the next one.
                    if ((event & EVENTS) == 0) return;
                    HANDLER.removeCallbacks(RESCAN);
                    HANDLER.postDelayed(RESCAN, DEBOUNCE_MS);
                }
            };
            observer.startWatching();
            OBSERVERS.add(observer);
        }
    }
}
