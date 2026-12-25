package com.termux.app.update;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import dev.pschmitt.termux.shared.logger.Logger;
import dev.pschmitt.termux.shared.shell.command.ExecutionCommand.Runner;
import dev.pschmitt.termux.shared.termux.TermuxConstants;
import dev.pschmitt.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_SERVICE;
import dev.pschmitt.termux.shared.termux.nix.TermuxNix;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxAppSharedProperties;

/**
 * Updates the Nix guest system with {@code nixpp upgrade}, run in the background by {@code TermuxService}. nixpp
 * itself shows the progress notification and writes the log; the state shown here is read from its lock and log, so
 * an upgrade started elsewhere (a shell, the nightly job) shows up too.
 */
public final class GuestUpdate {

    private static final String LOG_TAG = "GuestUpdate";
    private static final String LOCK_FILE = "system-upgrade.lock";
    private static final String LOG_PATH = ".local/state/nixpp/upgrade.log";
    private static final int TAIL_BYTES = 8192;
    private static final int MAX_LINE = 200;
    /** How long nixpp may take to enter the guest and take its lock. */
    private static final long START_GRACE_MS = 60_000;
    private static final long WAKE_LOCK_MS = 60 * 60_000;

    public enum Phase { IDLE, RUNNING, DONE, FAILED }

    /** Where the new system comes from. */
    public enum Source {
        /** The system CI published for this host in the signed cache. */
        PUBLISHED,
        /** The latest revision, built on a leased worker. */
        BUILD
    }

    public static final class State {
        /** Whether a guest system is installed; without one there is nothing to update. */
        public final boolean installed;
        /** The short hash of the running generation. */
        @NonNull public final String generation;
        public final boolean canInstallPublished;
        public final boolean canBuild;
        @NonNull public final Phase phase;
        /** The current step or the failure. */
        @NonNull public final String detail;
        /** When the last upgrade ended, 0 if unknown. */
        public final long endedAt;

        public State(boolean installed, @NonNull String generation, boolean canInstallPublished, boolean canBuild,
                     @NonNull Phase phase, @NonNull String detail, long endedAt) {
            this.installed = installed;
            this.generation = generation;
            this.canInstallPublished = canInstallPublished;
            this.canBuild = canBuild;
            this.phase = phase;
            this.detail = detail;
            this.endedAt = endedAt;
        }
    }

    /** The outcome of the last upgrade started here; needed when it fails before nixpp opens its log. */
    private static long startedAt;
    @Nullable private static String failure;
    private static long failedAt;
    @Nullable private static PowerManager.WakeLock wakeLock;
    @Nullable private static Runnable listener;

    private GuestUpdate() {}

    /** Called on the main thread when an upgrade started here ends. */
    public static synchronized void setListener(@Nullable Runnable newListener) {
        listener = newListener;
    }

    /** The directory of nixpp's upgrade log, {@code null} without a guest. */
    @Nullable
    public static File logDirectory() {
        File home = TermuxNix.guestHome();
        return home == null ? null : new File(home, LOG_PATH).getParentFile();
    }

    @NonNull
    @WorkerThread
    public static State read() {
        boolean starting;
        String lastFailure;
        long lastFailedAt;
        synchronized (GuestUpdate.class) {
            starting = startedAt != 0 && SystemClock.elapsedRealtime() - startedAt < START_GRACE_MS;
            lastFailure = failure;
            lastFailedAt = failedAt;
        }
        return read(new File(TermuxNix.RUNTIME_DIR_PATH), TermuxNix.guestHome(), new File("/proc"), starting,
            lastFailure, lastFailedAt);
    }

    @NonNull
    static State read(@NonNull File runtime, @Nullable File home, @NonNull File proc, boolean starting,
                      @Nullable String lastFailure, long lastFailedAt) {
        String current = tail(new File(runtime, "current-system")).trim();
        if (home == null || !current.matches("[a-z0-9]{32}-[^/]+"))
            return new State(false, "", false, false, Phase.IDLE, "", 0);

        boolean published = false;
        boolean build = false;
        File root = new File(runtime, "root");
        File config = TermuxNix.resolveGuestPath(
            new File(root, "nix/store/" + current + "/etc/nixpp/upgrade.json"), root);
        try {
            JSONObject json = new JSONObject(tail(config));
            published = !json.isNull("cache");
            build = !json.isNull("lease");
        } catch (JSONException e) {
            // No upgrade source is configured.
        }

        File log = new File(home, LOG_PATH);
        String line = lastLine(tail(log));
        long logTime = log.lastModified();
        boolean ended = line.startsWith(":: done") || line.startsWith(":: failed");
        Phase phase = Phase.IDLE;
        String detail = "";
        long endedAt = 0;
        // Right after a start, the lock and the log may still be those of the previous upgrade.
        if (isRunning(runtime, proc)) {
            phase = Phase.RUNNING;
            detail = ended ? "" : readable(line);
        } else if (starting) {
            phase = Phase.RUNNING;
        } else if (lastFailure != null && lastFailedAt >= logTime) {
            phase = Phase.FAILED;
            detail = readable(lastFailure);
            endedAt = lastFailedAt;
        } else if (line.startsWith(":: done")) {
            phase = Phase.DONE;
            endedAt = logTime;
        } else if (!line.isEmpty()) {
            // No outcome line: the upgrade was killed.
            phase = Phase.FAILED;
            detail = readable(line.startsWith(":: failed: ") ? line.substring(":: failed: ".length()) : line);
            endedAt = logTime;
        }
        return new State(true, current.substring(0, 7), published, build, phase, detail, endedAt);
    }

    /** Whether the process recorded in nixpp's upgrade lock is alive and still nixpp. */
    private static boolean isRunning(@NonNull File runtime, @NonNull File proc) {
        String pid = tail(new File(runtime, LOCK_FILE)).trim();
        if (!pid.matches("[0-9]{1,10}")) return false;
        for (String argument : tail(new File(proc, pid + "/cmdline")).split("\0"))
            if (argument.endsWith("nixpp")) return true;
        return false;
    }

    /** The end of a small text file; empty when it cannot be read. */
    @NonNull
    private static String tail(@NonNull File file) {
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            // Files in /proc report no length and are read from the start.
            input.seek(Math.max(0, input.length() - TAIL_BYTES));
            byte[] buffer = new byte[TAIL_BYTES];
            int length = 0;
            int count;
            while (length < buffer.length && (count = input.read(buffer, length, buffer.length - length)) > 0)
                length += count;
            return new String(buffer, 0, length, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    /** The last line with text, without terminal escapes. */
    @NonNull
    static String lastLine(@NonNull String text) {
        String[] lines = text.replaceAll("\u001b\\[[0-9;?]*[ -/]*[@-~]", "").split("[\r\n]+");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (!line.isEmpty()) return line.length() > MAX_LINE ? line.substring(0, MAX_LINE) + "…" : line;
        }
        return "";
    }

    /** A log line for the card: without nixpp's step marker, and store paths by name only. */
    @NonNull
    private static String readable(@NonNull String line) {
        return (line.startsWith(":: ") ? line.substring(3) : line).replaceAll("/nix/store/[a-z0-9]{32}-", "");
    }

    @NonNull
    static List<String> upgradeArguments(@NonNull String user, @NonNull Source source) {
        List<String> arguments = new ArrayList<>(Arrays.asList(TermuxNix.loginArguments(user)));
        arguments.addAll(Arrays.asList("--", "nixpp", "upgrade"));
        if (source == Source.BUILD) arguments.add("--rworker");
        return arguments;
    }

    /** Start the upgrade in the background; it goes on when the settings are closed. */
    public static void start(@NonNull Context context, @NonNull Source source) {
        Context app = context.getApplicationContext();
        synchronized (GuestUpdate.class) {
            startedAt = SystemClock.elapsedRealtime();
            failure = null;
            acquireWakeLock(app);
        }
        Intent execution = execution(upgradeArguments(user(), source), Runner.APP_SHELL, "Nix guest update");
        // TermuxService fills in the result, so the intent must stay mutable.
        int mutable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0;
        execution.putExtra(TERMUX_SERVICE.EXTRA_BACKGROUND, true);
        execution.putExtra(TERMUX_SERVICE.EXTRA_PENDING_INTENT, PendingIntent.getBroadcast(app, 0,
            new Intent(app, GuestUpdateResultReceiver.class),
            PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_UPDATE_CURRENT | mutable));
        Logger.logInfo(LOG_TAG, "Updating the Nix guest (" + source + ")");
        String error = startService(app, execution);
        if (error != null) finished(null, "", error);
    }

    /** Follow nixpp's upgrade log in a new terminal session. */
    public static void showLog(@NonNull Context context) {
        List<String> arguments = new ArrayList<>(Arrays.asList(TermuxNix.loginArguments(user())));
        arguments.addAll(Arrays.asList("--", "sh", "-c",
            "exec tail -n +1 -F \"${XDG_STATE_HOME:-$HOME/.local/state}/nixpp/upgrade.log\""));
        Intent execution = execution(arguments, Runner.TERMINAL_SESSION, "nixpp logs");
        execution.putExtra(TERMUX_SERVICE.EXTRA_SHELL_NAME, "nixpp logs");
        execution.putExtra(TERMUX_SERVICE.EXTRA_SESSION_ACTION,
            String.valueOf(TERMUX_SERVICE.VALUE_EXTRA_SESSION_ACTION_SWITCH_TO_NEW_SESSION_AND_OPEN_ACTIVITY));
        startService(context.getApplicationContext(), execution);
    }

    /** The upgrade started here ended; {@code exit} is {@code null} if it did not run to an exit. */
    static void finished(@Nullable Integer exit, @NonNull String stderr, @Nullable String error) {
        Runnable notify;
        synchronized (GuestUpdate.class) {
            startedAt = 0;
            if (exit == null || exit != 0) {
                String line = lastLine(stderr);
                failure = !line.isEmpty() ? line : error != null && !error.isEmpty() ? error : "exit status " + exit;
                failedAt = System.currentTimeMillis();
                Logger.logError(LOG_TAG, "The Nix guest update failed: " + failure);
            }
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
            wakeLock = null;
            notify = listener;
        }
        if (notify != null) notify.run();
    }

    @NonNull
    private static String user() {
        return TermuxNix.user(TermuxAppSharedProperties.getProperties());
    }

    @NonNull
    private static Intent execution(@NonNull List<String> arguments, @NonNull Runner runner, @NonNull String label) {
        Intent execution = new Intent(TERMUX_SERVICE.ACTION_SERVICE_EXECUTE, new Uri.Builder()
            .scheme(TERMUX_SERVICE.URI_SCHEME_SERVICE_EXECUTE).path(TermuxNix.NIXPP_PATH).build());
        execution.setClassName(TermuxConstants.TERMUX_PACKAGE_NAME, TermuxConstants.TERMUX_APP.TERMUX_SERVICE_NAME);
        execution.putExtra(TERMUX_SERVICE.EXTRA_ARGUMENTS, arguments.toArray(new String[0]));
        execution.putExtra(TERMUX_SERVICE.EXTRA_RUNNER, runner.getName());
        execution.putExtra(TERMUX_SERVICE.EXTRA_COMMAND_LABEL, label);
        return execution;
    }

    /** @return the error, {@code null} on success */
    @Nullable
    private static String startService(@NonNull Context context, @NonNull Intent execution) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(execution);
            else context.startService(execution);
            return null;
        } catch (RuntimeException e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Could not start the command", e);
            return "could not start: " + e.getMessage();
        }
    }

    /** Copying a system takes minutes, and the screen may turn off meanwhile. */
    private static void acquireWakeLock(@NonNull Context context) {
        PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (power == null || wakeLock != null && wakeLock.isHeld()) return;
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
            TermuxConstants.TERMUX_APP_NAME + ":guest-update");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire(WAKE_LOCK_MS);
    }
}
