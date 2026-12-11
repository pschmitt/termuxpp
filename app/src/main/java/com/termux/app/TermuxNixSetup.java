package com.termux.app;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import dev.pschmitt.termux.shared.logger.Logger;
import dev.pschmitt.termux.shared.termux.TermuxConstants;
import dev.pschmitt.termux.shared.termux.nix.TermuxNix;
import dev.pschmitt.termux.shared.termux.shell.command.environment.TermuxShellEnvironment;

/**
 * Sets up the Nix runtime during the first-start bootstrap with {@code nixpp --json init} and turns
 * its JSON progress lines into updates of the bootstrap dialog. Not fatal: an unfinished setup is
 * resumed by {@code nixpp login} in the first session.
 */
final class TermuxNixSetup {

    private static final String LOG_TAG = "TermuxNixSetup";
    private static final int STDERR_TAIL_LINES = 20;

    /** One update of the dialog. {@code total == 0} means indeterminate progress. */
    static final class Status {
        enum Stage { ARCHIVE_FOUND, ARCHIVE_READY, ARCHIVE, EXTRACT, PREPARED, PACKAGE, CHECK, READY, SYSTEM }

        final Stage stage;
        final int index;
        final int total;
        @Nullable final String name;
        @Nullable final String detail;

        Status(Stage stage, int index, int total, @Nullable String name, @Nullable String detail) {
            this.stage = stage;
            this.index = index;
            this.total = total;
            this.name = name;
            this.detail = detail;
        }
    }

    interface Listener {
        void onStatus(@NonNull Status status);
    }

    /** Asks for a dropped archive's passphrase; blocks until answered. */
    interface Passphrases {
        /**
         * The passphrase of {@code archive} (its file name), or {@code null} to skip the archive.
         * {@code retry}: the last one was wrong.
         */
        @Nullable String ask(@NonNull String archive, boolean retry);
    }

    /**
     * The folder an offline archive ({@code HOST.nixpp}, optionally with {@code HOST.nixpp.passphrase}) can be
     * dropped into before the first start: the app's own folder on shared storage, which it reads without a
     * permission. Only on Android 11 and later, where no other app can write there; {@code null} before.
     */
    @Nullable
    static File archiveDirectory(@NonNull Context context) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return null;
        File folder = packageFolder(context);
        if (folder == null) return null;
        File[] archives = folder.listFiles((directory, name) -> name.endsWith(".nixpp"));
        return archives != null && archives.length > 0 ? folder : null;
    }

    /**
     * {@code Android/data/PACKAGE} on shared storage. Only adb, root and the app itself can write
     * there, and Android hands it to the app even when adb creates it. A folder adb creates below
     * it ({@code files} included) belongs to the shell user and stays unreadable for the app, so
     * archives and the marker live in this folder itself.
     */
    @Nullable
    static File packageFolder(@NonNull Context context) {
        File files = context.getExternalFilesDir(null);
        return files != null ? files.getParentFile() : null;
    }

    /** Marker in the package folder: the prefix is installed. Clearing the app's data deletes it. */
    static final String BOOTSTRAPPED_MARKER = ".bootstrapped";

    /** Tell {@code nixpp archive push} that this app is already set up. Never throws. */
    static void markBootstrapped(@NonNull Context context) {
        try {
            File folder = packageFolder(context);
            if (folder != null) new java.io.FileOutputStream(new File(folder, BOOTSTRAPPED_MARKER)).close();
        } catch (IOException | RuntimeException e) {
            Logger.logWarn(LOG_TAG, "Could not write the bootstrap marker: " + e);
        }
    }

    /** Folds nixpp's progress events into dialog updates; keeps the current package for "copy" events. */
    static final class Tracker {
        private Status current;
        /** Tracks {@code nixpp setup}: every event belongs to the "Install the system" step. */
        private final boolean system;
        private int copied;
        private int paths;
        private String stage = "start";

        Tracker() {
            this(false);
        }

        Tracker(boolean system) {
            this.system = system;
        }

        /** The update for one line of nixpp's stdout, or {@code null} when the dialog stays as it is. */
        @Nullable
        Status accept(@NonNull String line) {
            JSONObject event;
            try {
                event = new JSONObject(line);
            } catch (JSONException e) {
                // Nix's own progress (setup's stderr is merged into stdout).
                if (system && line.startsWith("copying path '")) {
                    String path = line.substring("copying path '".length());
                    int end = path.indexOf('\'');
                    return systemStatus("copying", storeName(end < 0 ? path : path.substring(0, end)), true);
                }
                return null;
            }
            if (system) {
                switch (event.optString("event")) {
                    case "system_paths":
                        paths = event.optInt("total");
                        return null;
                    case "system":
                        stage = event.optString("stage", stage);
                        return systemStatus(stage, event.isNull("detail") ? null : event.optString("detail"), false);
                    case "package":
                        return systemStatus("package", event.optString("name", null), false);
                    case "copy":
                        return systemStatus("copying", event.optString("name", null), true);
                    default:
                        return null;
                }
            }
            switch (event.optString("event")) {
                case "archive_found":
                    return new Status(Status.Stage.ARCHIVE_FOUND, 0, 0, event.optString("path", null), null);
                case "archive_ready":
                    return new Status(Status.Stage.ARCHIVE_READY, 0, 0, event.optString("path", null),
                        event.optString("user", "?") + "@" + event.optString("host", "?"));
                case "archive":
                    return current = new Status(Status.Stage.ARCHIVE, 0, 0, null, null);
                case "extract":
                    return current = new Status(Status.Stage.EXTRACT, 0, 0, null, null);
                case "prepared":
                    return current = new Status(Status.Stage.PREPARED, 0, 0, null, null);
                case "package":
                    return current = new Status(Status.Stage.PACKAGE, event.optInt("index"),
                        event.optInt("total"), event.optString("name", null), null);
                case "copy":
                    if (current == null || current.stage != Status.Stage.PACKAGE) return null;
                    return new Status(Status.Stage.PACKAGE, current.index, current.total, current.name,
                        event.optString("name", null));
                case "check":
                    return current = new Status(Status.Stage.CHECK, 0, 0, null, null);
                case "ready":
                    return current = new Status(Status.Stage.READY, 0, 0, null, null);
                default:
                    return null;
            }
        }

        /**
         * name: the stage ("copying" for one copied path), detail: what it works on, index: paths copied,
         * total: paths in the archive (0: unknown).
         */
        private Status systemStatus(@NonNull String name, @Nullable String detail, boolean copy) {
            if (copy) copied++;
            return new Status(Status.Stage.SYSTEM, copied, paths, name, detail);
        }

        private static String storeName(@NonNull String path) {
            String name = path.startsWith("/nix/store/") ? path.substring("/nix/store/".length()) : path;
            int dash = name.indexOf('-');
            return dash == 32 ? name.substring(dash + 1) : name;
        }
    }

    private TermuxNixSetup() {}

    /** Runs the setup and returns whether the runtime is ready. Never throws. */
    static boolean run(@NonNull Context context, @NonNull String user, @NonNull Listener listener,
                       @NonNull Passphrases passphrases) {
        List<String> command = new ArrayList<>();
        command.add(TermuxNix.NIXPP_PATH);
        for (String argument : TermuxNix.initArguments(user)) command.add(argument);
        File archives = archiveDirectory(context);
        if (archives != null) {
            command.add("--archive-dir");
            command.add(archives.getAbsolutePath());
        }
        Deque<String> stderrTail = new ArrayDeque<>();
        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            // The same environment as a Termux shell: HOME, PREFIX and the pkg-redirect preload.
            builder.environment().clear();
            builder.environment().putAll(new TermuxShellEnvironment().getEnvironment(context, false));
            builder.directory(new File(TermuxConstants.TERMUX_HOME_DIR_PATH));
            Logger.logInfo(LOG_TAG, "Setting up the Nix runtime for the guest user \"" + user + "\".");
            Process process = builder.start();
            // Open only while nixpp may ask for an archive passphrase: it does so before anything else.
            OutputStream stdin = archives != null ? process.getOutputStream() : null;
            String archiveName = "The archive";
            if (stdin == null) process.getOutputStream().close();
            Thread stderr = new Thread(() -> drain(process.getErrorStream(), stderrTail), "termuxpp-nix-stderr");
            stderr.start();
            Tracker tracker = new Tracker();
            try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (stdin != null) {
                        boolean asked = isPassphraseRequest(line);
                        if (asked) {
                            String passphrase = passphrases.ask(archiveName, isRetry(line));
                            if (passphrase == null) {
                                stdin.close();
                                stdin = null;
                            } else {
                                stdin.write((passphrase + "\n").getBytes(StandardCharsets.UTF_8));
                                stdin.flush();
                            }
                            continue;
                        }
                        if (line.contains("\"archive_found\"")) {
                            String path = new JSONObject(line).optString("path", "");
                            if (!path.isEmpty()) archiveName = new File(path).getName();
                        } else if (!line.contains("\"archive\"")) {
                            stdin.close();
                            stdin = null;
                        }
                    }
                    Status status = tracker.accept(line);
                    if (status != null) listener.onStatus(status);
                    else Logger.logVerbose(LOG_TAG, line);
                }
            }
            if (stdin != null) stdin.close();
            int exit = process.waitFor();
            stderr.join();
            if (exit == 0 && TermuxNix.isReady()) {
                Logger.logInfo(LOG_TAG, "The Nix runtime is ready.");
                return true;
            }
            Logger.logError(LOG_TAG, "nixpp init exited with " + exit + "; the first session resumes the setup:\n"
                + String.join("\n", tail(stderrTail)));
        } catch (IOException | InterruptedException | JSONException | RuntimeException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            Logger.logError(LOG_TAG, "Could not run nixpp init; the first session resumes the setup: " + e);
        }
        return false;
    }

    /** Where {@code nixpp init} keeps a dropped archive, unpacked, for the system install. */
    static File archiveKept() {
        return new File(TermuxNix.RUNTIME_DIR_PATH + ".archive");
    }

    /**
     * Install the system from the archive the first start unpacked ({@code nixpp setup --archive}), so the
     * first session opens in it. Returns whether it worked; when not, the kept archive stays and the first
     * session retries in the terminal. Never throws.
     */
    static boolean installArchive(@NonNull Context context, @NonNull Listener listener) {
        File archive = archiveKept();
        if (!archive.isDirectory()) return false;
        List<String> command = new ArrayList<>();
        command.add(TermuxNix.NIXPP_PATH);
        command.add("--json");
        command.add("setup");
        command.add("--archive");
        command.add(archive.getAbsolutePath());
        Deque<String> tail = new ArrayDeque<>();
        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.environment().clear();
            builder.environment().putAll(new TermuxShellEnvironment().getEnvironment(context, false));
            builder.directory(new File(TermuxConstants.TERMUX_HOME_DIR_PATH));
            builder.redirectErrorStream(true);
            Logger.logInfo(LOG_TAG, "Installing the system from " + archive);
            Process process = builder.start();
            process.getOutputStream().close();
            Tracker tracker = new Tracker(true);
            try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    Status status = tracker.accept(line);
                    if (status != null) listener.onStatus(status);
                    else {
                        tail.addLast(line);
                        if (tail.size() > 40) tail.removeFirst();
                    }
                }
            }
            int exit = process.waitFor();
            if (exit == 0) {
                Logger.logInfo(LOG_TAG, "The system is installed.");
                return true;
            }
            Logger.logError(LOG_TAG, "nixpp setup exited with " + exit + "; the first session retries:\n"
                + String.join("\n", tail));
        } catch (IOException | InterruptedException | RuntimeException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            Logger.logError(LOG_TAG, "Could not run nixpp setup; the first session retries: " + e);
        }
        return false;
    }

    static boolean isPassphraseRequest(@NonNull String line) {
        try {
            return "passphrase".equals(new JSONObject(line).optString("event"));
        } catch (JSONException e) {
            return false;
        }
    }

    static boolean isRetry(@NonNull String line) {
        try {
            return new JSONObject(line).optBoolean("retry");
        } catch (JSONException e) {
            return false;
        }
    }

    /** The bootstrap's second stage (maintainer scripts), which locks itself so it runs at most once. */
    static final String SECOND_STAGE_PATH = TermuxConstants.TERMUX_PREFIX_DIR_PATH
        + "/etc/termux/termux-bootstrap/second-stage/termux-bootstrap-second-stage.sh";

    /** Runs the bootstrap second stage when it never ran; logs its output. Never throws. */
    static void runSecondStage(@NonNull Context context) {
        File script = new File(SECOND_STAGE_PATH);
        if (!script.isFile() || new File(SECOND_STAGE_PATH + ".lock").exists()) return;
        Deque<String> output = new ArrayDeque<>();
        try {
            ProcessBuilder builder = new ProcessBuilder(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/bash",
                script.getAbsolutePath());
            builder.environment().clear();
            builder.environment().putAll(new TermuxShellEnvironment().getEnvironment(context, false));
            builder.directory(new File(TermuxConstants.TERMUX_HOME_DIR_PATH));
            builder.redirectErrorStream(true);
            Process process = builder.start();
            process.getOutputStream().close();
            drain(process.getInputStream(), output);
            int exit = process.waitFor();
            String log = String.join("\n", tail(output));
            if (exit == 0) Logger.logInfo(LOG_TAG, "The bootstrap second stage ran:\n" + log);
            else Logger.logError(LOG_TAG, "The bootstrap second stage failed with exit " + exit + ":\n" + log);
        } catch (IOException | InterruptedException | RuntimeException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            Logger.logError(LOG_TAG, "Could not run the bootstrap second stage: " + e);
        }
    }

    private static void drain(InputStream stream, Deque<String> tail) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                synchronized (tail) {
                    if (tail.size() == STDERR_TAIL_LINES) tail.removeFirst();
                    tail.addLast(line);
                }
            }
        } catch (IOException ignored) {
            // The process ended.
        }
    }

    private static List<String> tail(Deque<String> tail) {
        synchronized (tail) {
            return new ArrayList<>(tail);
        }
    }
}
