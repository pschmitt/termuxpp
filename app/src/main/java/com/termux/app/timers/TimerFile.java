package com.termux.app.timers;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A parsed {@code NAME.timer} file. INI syntax, in the spirit of a systemd timer and its service:
 * <pre>
 * [Timer]
 * Description=Pull the notes
 * Schedule=every 30m          # or Cron=, OnCalendar=, Every= (exactly one of the four)
 * Persistent=true             # run once at the next chance after missing a time (phone off, app killed)
 * Exact=true                  # exact alarm (default), false: Android may batch it with others
 * Enabled=true
 *
 * [Conditions]                # all optional; any of them makes Android run it when they hold
 * Network=any                 # any, unmetered, not-roaming, cellular
 * Charging=true
 * BatteryNotLow=true
 * StorageNotLow=true
 * Idle=true
 *
 * [Exec]
 * Command=git -C ~/notes pull --rebase
 * Timeout=10m
 * Overlap=skip                # skip (default) or parallel
 * WakeLock=true
 * Environment=KEY=VALUE       # may repeat
 * </pre>
 * Lines starting with {@code #} or {@code ;} are comments; keys and section names ignore case. A line ending in a
 * backslash continues on the next one.
 */
public final class TimerFile {

    /** The file name suffix. */
    public static final String SUFFIX = ".timer";

    /** The default and the bounds of {@code Timeout=}. */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(10);
    public static final Duration MAX_TIMEOUT = Duration.ofHours(24);
    /** The shortest interval of a timer with conditions: Android's job scheduler would not honour less. */
    public static final Duration MIN_CONDITIONAL_INTERVAL = Duration.ofMinutes(15);

    /** Network conditions, as JobScheduler knows them. */
    public enum Network { NONE, ANY, UNMETERED, NOT_ROAMING, CELLULAR }

    public enum Overlap { SKIP, PARALLEL }

    @NonNull public final String name;
    @Nullable public final String description;
    @NonNull public final TimerSchedule schedule;
    public final boolean persistent;
    public final boolean exact;
    public final boolean enabled;

    @NonNull public final Network network;
    public final boolean charging;
    public final boolean batteryNotLow;
    public final boolean storageNotLow;
    public final boolean idle;

    @NonNull public final String command;
    @NonNull public final Duration timeout;
    @NonNull public final Overlap overlap;
    public final boolean wakeLock;
    /** {@code Environment=} in order; later ones win. */
    @NonNull public final Map<String, String> environment;

    private TimerFile(Builder b) {
        name = b.name;
        description = b.description;
        schedule = b.schedule;
        persistent = b.persistent;
        exact = b.exact;
        enabled = b.enabled;
        network = b.network;
        charging = b.charging;
        batteryNotLow = b.batteryNotLow;
        storageNotLow = b.storageNotLow;
        idle = b.idle;
        command = b.command;
        timeout = b.timeout;
        overlap = b.overlap;
        wakeLock = b.wakeLock;
        environment = Collections.unmodifiableMap(b.environment);
    }

    /** Whether it has a condition, which makes it a job rather than an alarm. */
    public boolean hasConditions() {
        return network != Network.NONE || charging || batteryNotLow || storageNotLow || idle;
    }

    /** The file could not be used; the message says where and why. */
    public static final class InvalidException extends Exception {
        public InvalidException(String message) {
            super(message);
        }
    }

    private static final Pattern ENV_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private static final class Builder {
        String name;
        String description;
        TimerSchedule schedule;
        String scheduleKey;
        boolean persistent;
        boolean exact = true;
        boolean enabled = true;
        Network network = Network.NONE;
        boolean charging;
        boolean batteryNotLow;
        boolean storageNotLow;
        boolean idle;
        String command;
        Duration timeout = DEFAULT_TIMEOUT;
        Overlap overlap = Overlap.SKIP;
        boolean wakeLock = true;
        final Map<String, String> environment = new LinkedHashMap<>();
    }

    /** Parse the text of {@code NAME.timer}. */
    @NonNull
    public static TimerFile parse(@NonNull String name, @NonNull String text) throws InvalidException {
        Builder b = new Builder();
        b.name = name;
        String section = null;
        List<String> lines = logicalLines(text);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line == null) continue;
            String where = "line " + (i + 1) + ": ";
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) continue;
            if (trimmed.startsWith("[")) {
                if (!trimmed.endsWith("]")) throw new InvalidException(where + "unterminated section header");
                section = trimmed.substring(1, trimmed.length() - 1).trim().toLowerCase(Locale.ROOT);
                if (!section.equals("timer") && !section.equals("conditions") && !section.equals("exec"))
                    throw new InvalidException(where + "unknown section [" + section
                        + "] (known: [Timer], [Conditions], [Exec])");
                continue;
            }
            int equals = trimmed.indexOf('=');
            if (equals <= 0) throw new InvalidException(where + "expected KEY=VALUE");
            if (section == null) throw new InvalidException(where + "KEY=VALUE before the first [section]");
            String key = trimmed.substring(0, equals).trim().toLowerCase(Locale.ROOT);
            String value = trimmed.substring(equals + 1).trim();
            try {
                set(b, section, key, value);
            } catch (InvalidException | TimerSchedule.ParseException e) {
                throw new InvalidException(where + e.getMessage());
            }
        }
        if (b.schedule == null)
            throw new InvalidException("no schedule: set one of Schedule=, Cron=, OnCalendar= and Every= in [Timer]");
        if (b.command == null || b.command.isEmpty())
            throw new InvalidException("no command: set Command= in [Exec]");
        TimerFile timer = new TimerFile(b);
        if (timer.hasConditions() && timer.schedule instanceof TimerSchedule.Every
            && ((TimerSchedule.Every) timer.schedule).interval.compareTo(MIN_CONDITIONAL_INTERVAL) < 0)
            throw new InvalidException("a timer with [Conditions] must not run more often than every 15 minutes");
        return timer;
    }

    /** The lines with continuations joined; a joined line leaves {@code null}s so line numbers stay right. */
    private static List<String> logicalLines(String text) {
        String[] raw = text.split("\r?\n", -1);
        List<String> lines = new ArrayList<>(raw.length);
        StringBuilder pending = null;
        int pendingIndex = -1;
        for (String line : raw) {
            boolean continues = line.endsWith("\\") && !line.trim().startsWith("#") && !line.trim().startsWith(";");
            String body = continues ? line.substring(0, line.length() - 1) : line;
            if (pending == null) {
                if (continues) {
                    pending = new StringBuilder(body.replaceAll("\\s+$", ""));
                    pendingIndex = lines.size();
                    lines.add(null);
                } else {
                    lines.add(line);
                }
            } else {
                pending.append(' ').append(body.trim());
                lines.add(null);
                if (!continues) {
                    lines.set(pendingIndex, pending.toString());
                    pending = null;
                }
            }
        }
        if (pending != null) lines.set(pendingIndex, pending.toString());
        return lines;
    }

    private static void set(Builder b, String section, String key, String value)
        throws InvalidException, TimerSchedule.ParseException {
        switch (section + "." + key) {
            case "timer.description":
                b.description = value.isEmpty() ? null : value;
                return;
            case "timer.schedule":
            case "timer.cron":
            case "timer.oncalendar":
            case "timer.every":
                if (b.scheduleKey != null)
                    throw new InvalidException("a second schedule (" + key + "= after " + b.scheduleKey
                        + "=); a timer has one");
                b.scheduleKey = key;
                switch (key) {
                    case "cron": b.schedule = TimerSchedule.cron(value); break;
                    case "oncalendar": b.schedule = TimerSchedule.onCalendar(value); break;
                    case "every": b.schedule = TimerSchedule.every(value); break;
                    default: b.schedule = TimerSchedule.parse(value);
                }
                return;
            case "timer.persistent":
                b.persistent = bool(key, value);
                return;
            case "timer.exact":
                b.exact = bool(key, value);
                return;
            case "timer.enabled":
                b.enabled = bool(key, value);
                return;
            case "conditions.network":
                switch (value.toLowerCase(Locale.ROOT).replace('_', '-')) {
                    case "": case "none": case "false": case "no": b.network = Network.NONE; return;
                    case "any": case "true": case "yes": case "connected": b.network = Network.ANY; return;
                    case "unmetered": case "wifi": b.network = Network.UNMETERED; return;
                    case "not-roaming": b.network = Network.NOT_ROAMING; return;
                    case "cellular": b.network = Network.CELLULAR; return;
                    default:
                        throw new InvalidException("Network= is one of any, unmetered, not-roaming and cellular, not "
                            + value);
                }
            case "conditions.charging":
                b.charging = bool(key, value);
                return;
            case "conditions.batterynotlow":
                b.batteryNotLow = bool(key, value);
                return;
            case "conditions.storagenotlow":
                b.storageNotLow = bool(key, value);
                return;
            case "conditions.idle":
                b.idle = bool(key, value);
                return;
            case "exec.command":
                if (b.command != null) throw new InvalidException("a second Command=; join commands with && or ;");
                b.command = value;
                return;
            case "exec.timeout": {
                Duration timeout = TimerSchedule.parseDuration(value);
                if (timeout.compareTo(MAX_TIMEOUT) > 0) throw new InvalidException("Timeout= is at most 24h");
                b.timeout = timeout;
                return;
            }
            case "exec.overlap":
                switch (value.toLowerCase(Locale.ROOT)) {
                    case "skip": b.overlap = Overlap.SKIP; return;
                    case "parallel": b.overlap = Overlap.PARALLEL; return;
                    default: throw new InvalidException("Overlap= is skip or parallel, not " + value);
                }
            case "exec.wakelock":
                b.wakeLock = bool(key, value);
                return;
            case "exec.environment": {
                int equals = value.indexOf('=');
                String name = equals < 0 ? value : value.substring(0, equals);
                if (equals < 0 || !ENV_NAME.matcher(name).matches())
                    throw new InvalidException("Environment= takes NAME=VALUE, not " + value);
                b.environment.put(name, value.substring(equals + 1));
                return;
            }
            default:
                throw new InvalidException("unknown key " + key + "= in [" + section + "]");
        }
    }

    private static boolean bool(String key, String value) throws InvalidException {
        switch (value.toLowerCase(Locale.ROOT)) {
            case "true": case "yes": case "on": case "1": return true;
            case "false": case "no": case "off": case "0": return false;
            default: throw new InvalidException(key + "= is true or false, not " + value);
        }
    }
}
