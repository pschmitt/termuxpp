package com.termux.boot;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.pschmitt.termux.shared.termux.shell.TermuxShellUtils;

/**
 * Boot scripts: the files of the boot directories of the native home, their settings from a {@code metadata.yaml}
 * next to them, and the command that runs one with its output in a log file of its own.
 */
public final class BootScripts {

    /** The boot directories, relative to the native home, highest precedence first. */
    static final String[] DIRECTORIES = {".config/termuxpp/boot", ".config/termux/boot", ".termux/boot"};
    /** Per-script settings in a boot directory, keyed by file name. It is never run itself. */
    public static final String METADATA = "metadata.yaml";
    /** Where the logs go, relative to the native home ({@code $XDG_STATE_HOME} default). */
    public static final String LOG_DIRECTORY = ".local/state/termuxpp/boot";

    /** Which environment a boot script runs in. */
    public enum Environment {
        /** The TermuxPP prefix's environment, with Android's {@code /system/bin} after it on {@code PATH}. */
        TERMUX,
        /**
         * Android's own: {@code /system/bin} and {@code /system/xbin} first on {@code PATH}, without the prefix's
         * {@code LD_LIBRARY_PATH} and {@code LD_PRELOAD}, for tools that break with them (exploits, su, toybox).
         */
        ANDROID;

        @NonNull
        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        @NonNull
        static Environment of(@Nullable Object value) {
            if (value instanceof String) {
                String id = ((String) value).trim().toLowerCase(Locale.ROOT);
                if (id.equals("android") || id.equals("system")) return ANDROID;
            }
            return TERMUX;
        }
    }

    private BootScripts() {}

    /**
     * The boot scripts in file name order. A name in a higher-precedence directory hides the same name in the
     * others. Hidden files and {@code metadata.yaml} are not scripts.
     */
    @NonNull
    public static List<File> list(@NonNull String home) {
        Map<String, File> scriptsByName = new LinkedHashMap<>();
        for (String relativeDirectory : DIRECTORIES) {
            File[] files = new File(home, relativeDirectory).listFiles();
            if (files == null) continue;
            for (File file : files) {
                String name = file.getName();
                if (!file.isFile() || name.startsWith(".") || name.equals(METADATA)
                    || scriptsByName.containsKey(name)) continue;
                scriptsByName.put(name, file);
            }
        }
        List<File> scripts = new ArrayList<>(scriptsByName.values());
        Collections.sort(scripts, (first, second) -> first.getName().compareTo(second.getName()));
        return scripts;
    }

    /** The environment {@code script} asks for in the {@code metadata.yaml} of its directory. */
    @NonNull
    public static Environment environment(@NonNull File script) {
        Object entry = readMetadata(script.getParentFile()).get(script.getName());
        return Environment.of(entry instanceof Map ? ((Map<?, ?>) entry).get("environment") : null);
    }

    /** The log of {@code script}: one per script name, the previous boot's kept as {@code NAME.log.1}. */
    @NonNull
    public static File logFile(@NonNull String home, @NonNull String scriptName) {
        return new File(new File(home, LOG_DIRECTORY), scriptName + ".log");
    }

    /** The script named {@code name}, or {@code null}. */
    @Nullable
    public static File find(@NonNull String home, @NonNull String name) {
        for (File script : list(home)) if (script.getName().equals(name)) return script;
        return null;
    }

    private static final java.util.regex.Pattern EXIT_LINE =
        java.util.regex.Pattern.compile("^== .* exit status (\\d+)$");

    /**
     * How the run that wrote {@code log} went: its exit status, {@code -1} while it runs (or when it was killed
     * before it could say), {@code null} for no log.
     */
    @Nullable
    public static Integer exitStatus(@NonNull File log) {
        if (!log.isFile()) return null;
        String text = tail(log, 0, 4096);
        String[] lines = text.split("\n");
        // A run skipped while this one ran notes it at the end; it says nothing about this run's status.
        int last = lines.length - 1;
        while (last > 0 && lines[last].startsWith("== ") && lines[last].contains(" skipped another run")) last--;
        java.util.regex.Matcher matcher = EXIT_LINE.matcher(lines[last]);
        return matcher.matches() ? Integer.parseInt(matcher.group(1)) : -1;
    }

    /**
     * The text of {@code log} from byte {@code offset} on, at most its last {@code max} bytes; empty when there is
     * none.
     */
    @NonNull
    public static String tail(@NonNull File log, long offset, int max) {
        return tail(log, offset, max, Long.MAX_VALUE);
    }

    /** {@link #tail(File, long, int)} up to byte {@code end}, for a reader that follows a growing log. */
    @NonNull
    public static String tail(@NonNull File log, long offset, int max, long end) {
        try (java.io.RandomAccessFile file = new java.io.RandomAccessFile(log, "r")) {
            long length = Math.min(file.length(), end);
            long start = Math.max(Math.max(0, offset), length - max);
            if (start >= length) return "";
            byte[] bytes = new byte[(int) (length - start)];
            file.seek(start);
            file.readFully(bytes);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static Map<?, ?> readMetadata(@Nullable File directory) {
        File file = new File(directory, METADATA);
        if (directory == null || !file.isFile()) return Collections.emptyMap();
        try (InputStreamReader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            if (file.length() > 256 * 1024) throw new IOException("file exceeds 256 KiB");
            Object data = new Load(LoadSettings.builder().setAllowDuplicateKeys(false).build()).loadFromReader(reader);
            if (data == null) return Collections.emptyMap();
            if (!(data instanceof Map)) throw new IllegalArgumentException("expected a mapping");
            return (Map<?, ?>) data;
        } catch (IOException | RuntimeException e) {
            warn("Cannot read " + file + ": " + e.getMessage());
            return Collections.emptyMap();
        }
    }

    private static void warn(String message) {
        try {
            android.util.Log.w("termux", message);
        } catch (RuntimeException e) {
            // Unit tests run without Android's logger.
        }
    }

    /**
     * Runs the script given after the log file and the environment name, with stdout and stderr in the log. The
     * log starts with when, what and in which environment, and ends with the exit status.
     */
    static final String WRAPPER =
        "log=$1 environment=$2; shift 2\n"
            + "if [ \"$environment\" = android ]; then\n"
            + "  unset LD_LIBRARY_PATH LD_PRELOAD TERMUX_PKG_REDIRECT_SO\n"
            + "  PATH=\"/system/bin:/system/xbin${PATH:+:$PATH}\"\n"
            + "else\n"
            + "  PATH=\"${PATH:+$PATH:}/system/bin\"\n"
            + "fi\n"
            + "export PATH\n"
            + "boot=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)\n"
            // A run that is still going in this boot (it survives a soft reboot, which sends the boot broadcast
            // again) keeps its log: the new one only notes that it was skipped.
            + "pidfile=\"${log%.log}.pid\"\n"
            + "mkdir -p \"${log%/*}\" || exit\n"
            + "old_boot= old_pid=\n"
            + "[ ! -r \"$pidfile\" ] || read -r old_boot old_pid < \"$pidfile\"\n"
            + "if [ \"$old_boot\" = \"$boot\" ] && [ -n \"$old_pid\" ] && kill -0 \"$old_pid\" 2>/dev/null; then\n"
            + "  printf '== %s skipped another run: PID %s still runs\\n' \"$(date '+%F %T %z')\" \"$old_pid\" >>\"$log\"\n"
            + "  exit 0\n"
            + "fi\n"
            + "rm -f \"$pidfile\"\n"
            + "if ! (set -C; echo \"$boot $$\" >\"$pidfile\") 2>/dev/null; then\n"
            + "  printf '== %s skipped another run that started at the same time\\n' \"$(date '+%F %T %z')\" >>\"$log\"\n"
            + "  exit 0\n"
            + "fi\n"
            + "{ [ ! -e \"$log\" ] || mv -f \"$log\" \"$log.1\"; } && exec >>\"$log\" 2>&1\n"
            + "exec </dev/null\n"
            + "printf '== %s boot %s: %s (%s environment)\\n' \"$(date '+%F %T %z')\" \"$boot\" \"$*\" \"$environment\"\n"
            + "\"$@\"\n"
            + "status=$?\n"
            + "printf '== %s exit status %s\\n' \"$(date '+%F %T %z')\" \"$status\"\n"
            + "rm -f \"$pidfile\"\n"
            + "exit \"$status\"\n";

    /**
     * The arguments of {@code shell} that run {@code script} through {@link #WRAPPER}. In the Termux environment,
     * the script's interpreter is found as for any other command TermuxPP runs; in Android's, the kernel reads the
     * shebang and a script without one runs with {@code /system/bin/sh}. A script that cannot be made executable
     * (a link into the read-only Nix store) runs with the interpreter of its shebang.
     */
    @NonNull
    static List<String> arguments(@NonNull File script, @NonNull Environment environment, @NonNull File log) {
        List<String> arguments = new ArrayList<>(Arrays.asList("-c", WRAPPER, "termuxpp-boot",
            log.getAbsolutePath(), environment.id()));
        List<String> command = new ArrayList<>();
        if (environment == Environment.TERMUX)
            Collections.addAll(command, TermuxShellUtils.setupShellCommandArguments(script.getAbsolutePath(), null));
        else
            command.add(script.getAbsolutePath());
        if (command.size() == 1) {
            // The kernel would run the script itself, which needs a shebang (or ELF) and the executable bit.
            List<String> shebang = shebang(script);
            if (shebang == null && !isElf(script)) command.add(0, "/system/bin/sh");
            else if (shebang != null && !script.canExecute()) command.addAll(0, shebang);
        }
        arguments.addAll(command);
        return arguments;
    }

    /** The interpreter and its optional argument from the shebang of {@code script}, or {@code null}. */
    @Nullable
    static List<String> shebang(@NonNull File script) {
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new InputStreamReader(
                new FileInputStream(script), StandardCharsets.UTF_8), 256)) {
            String line = reader.readLine();
            if (line == null || !line.startsWith("#!")) return null;
            String text = line.substring(2).trim();
            if (text.isEmpty()) return null;
            String[] parts = text.split("\\s+", 2);
            return parts.length == 1 ? Collections.singletonList(parts[0]) : Arrays.asList(parts[0], parts[1]);
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean isElf(@NonNull File script) {
        byte[] head = new byte[4];
        try (FileInputStream in = new FileInputStream(script)) {
            return in.read(head) == 4 && head[0] == 0x7F && head[1] == 'E' && head[2] == 'L' && head[3] == 'F';
        } catch (IOException e) {
            return false;
        }
    }
}
