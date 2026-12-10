package com.termux.app.timers;

import android.system.ErrnoException;
import android.system.Os;
import android.system.StructStat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.termux.app.intents.IntentScripts;
import dev.pschmitt.termux.shared.termux.nix.TermuxNix;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Timers: {@code NAME.timer} files in {@code ~/.config/termuxpp/timers} and {@code ~/.config/termuxpp/cron} that
 * run a command on a schedule. This class finds them and holds the decisions that need no Android services:
 * when a timer is due next, and the shell code and environment of a run. {@link TimerScheduler} arms the alarms
 * and jobs, {@link TimerRunner} runs them.
 */
public final class Timers {

    /** The directories, relative to the home; for a name in both, {@code timers} wins. */
    public static final List<String> DIRS_HOME_PATHS = Arrays.asList(".config/termuxpp/timers", ".config/termuxpp/cron");

    /** Larger files are not timers. */
    static final long MAX_FILE_SIZE = 64 * 1024;

    private Timers() {}

    /** A {@code .timer} file found on disk: either a valid {@link #timer} or an {@link #error}. */
    public static final class Entry {
        @NonNull public final String name;
        @NonNull public final File file;
        /** In the Nix guest's home (runs in the guest), else in the native one. */
        public final boolean guest;
        /** The path relative to the home it is in. */
        @NonNull public final String homePath;
        @Nullable public final TimerFile timer;
        @Nullable public final String error;

        Entry(@NonNull String name, @NonNull File file, boolean guest, @NonNull String homePath,
              @Nullable TimerFile timer, @Nullable String error) {
            this.name = name;
            this.file = file;
            this.guest = guest;
            this.homePath = homePath;
            this.timer = timer;
            this.error = error;
        }

        /** Valid and enabled. */
        public boolean active() {
            return timer != null && timer.enabled;
        }
    }

    /** The timer name of a file name, {@code null} if it is not a timer. */
    @Nullable
    public static String nameOf(@NonNull String fileName) {
        if (!fileName.endsWith(TimerFile.SUFFIX)) return null;
        String name = fileName.substring(0, fileName.length() - TimerFile.SUFFIX.length());
        return IntentScripts.isValidName(name) ? name : null;
    }

    /** All timers, by name, in the order found: the guest's before the native ones, {@code timers/} before {@code cron/}. */
    @NonNull
    public static Map<String, Entry> scan() {
        Map<String, Entry> entries = new LinkedHashMap<>();
        List<List<File>> perDir = new ArrayList<>();
        for (String dir : DIRS_HOME_PATHS) perDir.add(IntentScripts.homeFiles(dir));
        int homes = perDir.get(0).size();
        for (int home = 0; home < homes; home++) {
            boolean guest = homes > 1 && home == 0;
            for (int d = 0; d < DIRS_HOME_PATHS.size(); d++) {
                File dir = perDir.get(d).get(home);
                String[] names = dir.list();
                if (names == null) continue;
                Arrays.sort(names);
                for (String fileName : names) {
                    String name = nameOf(fileName);
                    if (name == null || entries.containsKey(name)) continue;
                    String homePath = DIRS_HOME_PATHS.get(d) + "/" + fileName;
                    File file = TermuxNix.resolveGuestPath(new File(dir, fileName));
                    entries.put(name, load(name, file, guest, homePath));
                }
            }
        }
        return entries;
    }

    @NonNull
    private static Entry load(String name, File file, boolean guest, String homePath) {
        if (!file.isFile()) return new Entry(name, file, guest, homePath, null, "not a regular file");
        String unsafe = unsafeReason(file);
        if (unsafe != null) return new Entry(name, file, guest, homePath, null, unsafe);
        if (file.length() > MAX_FILE_SIZE) return new Entry(name, file, guest, homePath, null, "larger than 64 KiB");
        try {
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            return new Entry(name, file, guest, homePath, TimerFile.parse(name, text), null);
        } catch (TimerFile.InvalidException e) {
            return new Entry(name, file, guest, homePath, null, e.getMessage());
        } catch (IOException | SecurityException e) {
            return new Entry(name, file, guest, homePath, null, "cannot read: " + e.getMessage());
        }
    }

    /** Why a file (or its directory) is refused: others than the owner may write it. {@code null} if fine. */
    @Nullable
    private static String unsafeReason(File file) {
        for (File path : new File[]{file, file.getParentFile()}) {
            if (path == null) continue;
            try {
                StructStat stat = Os.stat(path.getPath());
                if (!isSafeMode(stat.st_mode))
                    return path.getPath() + " is writable by group or others (mode "
                        + Integer.toOctalString(stat.st_mode & 07777) + ")";
            } catch (ErrnoException e) {
                return "cannot stat " + path.getPath() + ": " + e.getMessage();
            }
        }
        return null;
    }

    /** Whether a file mode keeps group and others from writing. */
    @VisibleForTesting
    static boolean isSafeMode(int mode) {
        return (mode & 0022) == 0;
    }

    // ---------------------------------------------------------------------------------------------------------
    // When

    /**
     * When a timer is due, in epoch milliseconds; at or before {@code now} means now. {@code -1} if never again.
     *
     * <p>An {@code every} timer is due one interval after it last ran (or was first seen), however long ago that
     * was. A calendar timer is due at the next matching time after now; a {@code Persistent=true} one at the next
     * matching time after it last ran (or was first seen), so a time missed while the phone was off or the app
     * was not running is made up for once.
     *
     * @param firstSeen when the timer was first seen (millis)
     * @param lastDue when it last ran or was skipped for overlapping (millis), 0 if never
     */
    public static long due(@NonNull TimerSchedule schedule, boolean persistent, long firstSeen, long lastDue,
                           long now, @NonNull ZoneId zone) {
        long last = lastDue > 0 ? lastDue : firstSeen;
        if (schedule instanceof TimerSchedule.Every)
            return last + ((TimerSchedule.Every) schedule).interval.toMillis();
        long base;
        if (persistent) {
            base = last;
        } else {
            // A run that started a little early (alarm delivered before its time) must not be repeated; a clock set
            // far back must not stall the timer either.
            base = lastDue > now && lastDue - now < 120_000 ? lastDue : now;
        }
        ZonedDateTime next = ((TimerSchedule.Calendar) schedule).next(
            ZonedDateTime.ofInstant(Instant.ofEpochMilli(base), zone));
        return next == null ? -1 : next.toInstant().toEpochMilli();
    }

    /** How late an armed alarm or job may be and still count as the run it was armed for. */
    static final long LATE_ARMED_MS = 10 * 60_000;

    /**
     * Whether a timer was armed for a time that passed without a run, not long ago: its alarm or job is late,
     * and a rescan must run it rather than arm the next time.
     *
     * @param next the time it is armed for, 0 if none
     */
    public static boolean armedAndMissed(long next, long lastDue, long now) {
        return next > 0 && next <= now && next > lastDue && now - next < LATE_ARMED_MS;
    }

    // ---------------------------------------------------------------------------------------------------------
    // How

    /** How a run was started, for {@code TPP_TIMER_TRIGGER} and the log. */
    public enum Trigger {
        SCHEDULE, CATCH_UP, MANUAL;

        @NonNull
        public String label() {
            return name().toLowerCase(Locale.ROOT).replace('_', '-');
        }
    }

    /**
     * The environment of a run as name/value pairs: the timer's {@code Environment=} first, then
     * {@code TPP_TIMER_NAME}, {@code TPP_TIMER_FILE} (relative to the home), {@code TPP_TIMER_TRIGGER}
     * ({@code schedule}, {@code catch-up} or {@code manual}), {@code TPP_TIMER_SCHEDULED} (ISO time it was due) and
     * {@code TPP_TIMER_LAST_EXIT} (empty before the first run).
     */
    @NonNull
    public static List<String> environment(@NonNull Entry entry, @NonNull Trigger trigger, long scheduled,
                                           @Nullable Integer lastExit, @NonNull ZoneId zone) {
        List<String> pairs = new ArrayList<>();
        if (entry.timer != null) {
            for (Map.Entry<String, String> variable : entry.timer.environment.entrySet()) {
                pairs.add(variable.getKey());
                pairs.add(variable.getValue());
            }
        }
        pairs.addAll(Arrays.asList(
            "TPP_TIMER_NAME", entry.name,
            "TPP_TIMER_FILE", entry.homePath,
            "TPP_TIMER_TRIGGER", trigger.label(),
            "TPP_TIMER_SCHEDULED", ZonedDateTime.ofInstant(Instant.ofEpochMilli(scheduled), zone)
                .toOffsetDateTime().toString(),
            "TPP_TIMER_LAST_EXIT", lastExit == null ? "" : String.valueOf(lastExit)));
        return pairs;
    }

    /**
     * The shell code of a run: {@code $1} is the command, the name/value pairs behind it are exported, and the
     * command runs with {@code sh -c} under a timeout (exit status 124 when it hits it). The native prefix may have
     * no {@code timeout} (with the Nix guest it is nearly empty), so Android's toybox one is the fallback.
     */
    @NonNull
    public static String wrapper(long timeoutSeconds) {
        return "c=$1; shift\n"
            + "while [ \"$#\" -ge 2 ]; do export \"$1=$2\"; shift 2; done\n"
            + "cd \"$HOME\" 2>/dev/null\n"
            + "t=$(command -v timeout 2>/dev/null) || t=\n"
            + "if [ -z \"$t\" ] && [ -x /system/bin/timeout ]; then t=/system/bin/timeout; fi\n"
            + "if [ -n \"$t\" ]; then exec \"$t\" -k 10 " + timeoutSeconds + " sh -c \"$c\"; fi\n"
            + "exec sh -c \"$c\"";
    }
}
