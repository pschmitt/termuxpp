package com.termux.app.timers;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.BitSet;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * When a timer is due. Three syntaxes:
 * <ul>
 *   <li>cron: five fields (minute hour day-of-month month day-of-week) or a macro such as {@code @daily}</li>
 *   <li>{@code every DURATION}: a fixed interval after the previous run, such as {@code every 1h30m}</li>
 *   <li>a subset of systemd's {@code OnCalendar}: {@code [DOW] [YEAR-]MONTH-DAY [HOUR:MINUTE[:SECOND]]}
 *       and the shorthands {@code minutely}, {@code hourly}, {@code daily}, ...</li>
 * </ul>
 * {@link #parse} tells them apart; {@link #cron}, {@link #every} and {@link #onCalendar} take one syntax only.
 */
public abstract class TimerSchedule {

    /** The syntax the schedule was written in. */
    public enum Kind { CRON, EVERY, CALENDAR }

    @NonNull public final Kind kind;
    /** The schedule as written. */
    @NonNull public final String text;

    TimerSchedule(@NonNull Kind kind, @NonNull String text) {
        this.kind = kind;
        this.text = text;
    }

    /** A schedule could not be parsed; the message says why. */
    public static final class ParseException extends Exception {
        public ParseException(String message) {
            super(message);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Parsing

    private static final Pattern CRON_FIELD = Pattern.compile("[0-9A-Za-z*/,-]+");

    /** Any of the three syntaxes: a macro or five cron fields, {@code every ...}, or else {@code OnCalendar}. */
    @NonNull
    public static TimerSchedule parse(@Nullable String text) throws ParseException {
        String value = text == null ? "" : text.trim();
        if (value.isEmpty()) throw new ParseException("empty schedule");
        String lower = value.toLowerCase(Locale.ROOT);
        if (lower.startsWith("@")) return cron(value);
        if (lower.equals("every") || lower.startsWith("every ")) return every(value.substring(5));
        String[] fields = value.split("\\s+");
        if (fields.length == 5 && !value.contains(":") && !value.contains("..")) {
            boolean cronLike = true;
            for (String field : fields) cronLike &= CRON_FIELD.matcher(field).matches();
            if (cronLike) return cron(value);
        }
        return onCalendar(value);
    }

    /** An interval: {@code 15m}, {@code 1h30m}, {@code 2 hours}, {@code 1d}; at least a minute. */
    @NonNull
    public static Every every(@NonNull String text) throws ParseException {
        Duration interval = parseDuration(text);
        if (interval.compareTo(Duration.ofMinutes(1)) < 0)
            throw new ParseException("an interval must be at least 1 minute: " + text.trim());
        return new Every("every " + text.trim(), interval);
    }

    private static final Pattern DURATION_PART = Pattern.compile("(\\d+)\\s*([a-z]*)");

    /** {@code 90s}, {@code 15m}, {@code 1h30m}, {@code 2 hours}, {@code 1d}, {@code 1w}; a bare number is seconds. */
    @NonNull
    public static Duration parseDuration(@NonNull String text) throws ParseException {
        String value = text.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) throw new ParseException("empty duration");
        Matcher matcher = DURATION_PART.matcher(value);
        long seconds = 0;
        int position = 0;
        while (position < value.length()) {
            if (Character.isWhitespace(value.charAt(position))) {
                position++;
                continue;
            }
            if (!matcher.find(position) || matcher.start() != position)
                throw new ParseException("invalid duration: " + text.trim());
            long amount;
            try {
                amount = Long.parseLong(matcher.group(1));
            } catch (NumberFormatException e) {
                throw new ParseException("invalid duration: " + text.trim());
            }
            long unit = unitSeconds(matcher.group(2));
            if (unit == 0) throw new ParseException("unknown unit \"" + matcher.group(2) + "\" in " + text.trim());
            if (amount > Long.MAX_VALUE / unit / 2) throw new ParseException("duration too long: " + text.trim());
            seconds += amount * unit;
            position = matcher.end();
        }
        if (seconds <= 0) throw new ParseException("the duration must be positive: " + text.trim());
        return Duration.ofSeconds(seconds);
    }

    private static long unitSeconds(String unit) {
        switch (unit) {
            case "": case "s": case "sec": case "secs": case "second": case "seconds": return 1;
            case "m": case "min": case "mins": case "minute": case "minutes": return 60;
            case "h": case "hr": case "hrs": case "hour": case "hours": return 3600;
            case "d": case "day": case "days": return 86400;
            case "w": case "week": case "weeks": return 7 * 86400;
            default: return 0;
        }
    }

    // --- cron

    private static final String[] MONTHS = {"jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct",
        "nov", "dec"};
    private static final String[] CRON_DAYS = {"sun", "mon", "tue", "wed", "thu", "fri", "sat"};

    /** Five cron fields, or one of {@code @yearly @annually @monthly @weekly @daily @midnight @hourly}. */
    @NonNull
    public static Calendar cron(@NonNull String text) throws ParseException {
        String value = text.trim();
        String expression;
        switch (value.toLowerCase(Locale.ROOT)) {
            case "@yearly": case "@annually": expression = "0 0 1 1 *"; break;
            case "@monthly": expression = "0 0 1 * *"; break;
            case "@weekly": expression = "0 0 * * 0"; break;
            case "@daily": case "@midnight": expression = "0 0 * * *"; break;
            case "@hourly": expression = "0 * * * *"; break;
            default:
                if (value.startsWith("@"))
                    throw new ParseException("unknown cron macro " + value
                        + " (known: @yearly @annually @monthly @weekly @daily @midnight @hourly)");
                expression = value;
        }
        String[] fields = expression.split("\\s+");
        if (fields.length != 5)
            throw new ParseException("a cron schedule has 5 fields (minute hour day month weekday), not "
                + fields.length + ": " + value);
        BitSet seconds = new BitSet(60);
        seconds.set(0);
        BitSet minutes = cronField(fields[0], 0, 59, null, "minute");
        BitSet hours = cronField(fields[1], 0, 23, null, "hour");
        BitSet days = cronField(fields[2], 1, 31, null, "day of month");
        BitSet months = cronField(fields[3], 1, 12, MONTHS, "month");
        BitSet cronDays = cronField(fields[4], 0, 7, CRON_DAYS, "day of week");
        // cron counts Sunday as 0 or 7; ISO counts Monday as 1 ... Sunday as 7.
        BitSet weekdays = new BitSet(8);
        for (int day = cronDays.nextSetBit(0); day >= 0; day = cronDays.nextSetBit(day + 1))
            weekdays.set(day == 0 ? 7 : day);
        // cron: if both day fields are restricted, either matches.
        boolean daysRestricted = !fields[2].equals("*") && !fields[2].startsWith("*/");
        boolean weekdaysRestricted = !fields[4].equals("*") && !fields[4].startsWith("*/");
        return new Calendar(Kind.CRON, value, null, months, days, weekdays, hours, minutes, seconds,
            daysRestricted && weekdaysRestricted);
    }

    @NonNull
    private static BitSet cronField(String field, int min, int max, @Nullable String[] names, String what)
        throws ParseException {
        BitSet set = new BitSet(max + 1);
        for (String item : field.split(",", -1)) {
            if (item.isEmpty()) throw new ParseException("empty list item in the " + what + " field: " + field);
            int step = 1;
            String range = item;
            int slash = item.indexOf('/');
            if (slash >= 0) {
                step = number(item.substring(slash + 1), what, field);
                if (step <= 0) throw new ParseException("a step must be positive in the " + what + " field: " + field);
                range = item.substring(0, slash);
            }
            int from;
            int to;
            if (range.equals("*")) {
                from = min;
                to = max;
            } else {
                int dash = range.indexOf('-');
                from = cronValue(dash >= 0 ? range.substring(0, dash) : range, names, what, field);
                to = dash >= 0 ? cronValue(range.substring(dash + 1), names, what, field) : (slash >= 0 ? max : from);
            }
            if (from < min || to > max || from > to)
                throw new ParseException("out of range " + min + "-" + max + " in the " + what + " field: " + field);
            for (int value = from; value <= to; value += step) set.set(value);
        }
        return set;
    }

    private static int cronValue(String text, @Nullable String[] names, String what, String field)
        throws ParseException {
        if (names != null) {
            String lower = text.toLowerCase(Locale.ROOT);
            for (int i = 0; i < names.length; i++) {
                // Months are named from 1, weekdays from 0.
                if (names[i].equals(lower)) return names == MONTHS ? i + 1 : i;
            }
        }
        return number(text, what, field);
    }

    private static int number(String text, String what, String field) throws ParseException {
        if (text.isEmpty() || text.length() > 9) throw new ParseException("invalid " + what + " field: " + field);
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isDigit(text.charAt(i))) throw new ParseException("invalid " + what + " field: " + field);
        }
        return Integer.parseInt(text);
    }

    // --- OnCalendar

    private static final String[] ISO_DAYS = {"mon", "tue", "wed", "thu", "fri", "sat", "sun"};

    /**
     * The supported part of systemd's {@code OnCalendar}: {@code [WEEKDAYS] [[YEAR-]MONTH-DAY] [HOUR:MINUTE[:SECOND]]}
     * in local time, where each number is {@code *}, a value, a list ({@code 1,15}), a range ({@code 1..5}) or a
     * repetition ({@code 0/15}, {@code *}{@code /15}), weekdays like {@code Mon,Fri} or {@code Mon..Fri}; and the
     * shorthands {@code minutely hourly daily weekly monthly quarterly semiannually yearly annually}.
     */
    @NonNull
    public static Calendar onCalendar(@NonNull String text) throws ParseException {
        String value = text.trim();
        String expression;
        switch (value.toLowerCase(Locale.ROOT)) {
            case "minutely": expression = "*-*-* *:*:00"; break;
            case "hourly": expression = "*-*-* *:00:00"; break;
            case "daily": expression = "*-*-* 00:00:00"; break;
            case "weekly": expression = "Mon *-*-* 00:00:00"; break;
            case "monthly": expression = "*-*-01 00:00:00"; break;
            case "quarterly": expression = "*-01,04,07,10-01 00:00:00"; break;
            case "semiannually": case "semi-annually": expression = "*-01,07-01 00:00:00"; break;
            case "yearly": case "annually": expression = "*-01-01 00:00:00"; break;
            default: expression = value;
        }
        String[] tokens = expression.split("\\s+");
        int index = 0;
        BitSet weekdays = null;
        if (index < tokens.length && Character.isLetter(tokens[index].charAt(0))) {
            weekdays = calendarWeekdays(tokens[index], value);
            index++;
        }
        BitSet years = null;
        BitSet months = null;
        BitSet days = null;
        if (index < tokens.length && tokens[index].contains("-") && !tokens[index].contains(":")) {
            String[] date = tokens[index].split("-", -1);
            if (date.length == 3) {
                if (!date[0].equals("*")) {
                    years = calendarField(date[0], 1970, 2199, value, "year");
                }
                months = calendarField(date[1], 1, 12, value, "month");
                days = calendarField(date[2], 1, 31, value, "day");
            } else if (date.length == 2) {
                months = calendarField(date[0], 1, 12, value, "month");
                days = calendarField(date[1], 1, 31, value, "day");
            } else {
                throw new ParseException("invalid date \"" + tokens[index] + "\" in " + value);
            }
            index++;
        }
        BitSet hours = null;
        BitSet minutes = null;
        BitSet seconds = null;
        if (index < tokens.length && tokens[index].contains(":")) {
            String[] time = tokens[index].split(":", -1);
            if (time.length < 2 || time.length > 3)
                throw new ParseException("invalid time \"" + tokens[index] + "\" in " + value);
            hours = calendarField(time[0], 0, 23, value, "hour");
            minutes = calendarField(time[1], 0, 59, value, "minute");
            seconds = time.length == 3 ? calendarField(time[2], 0, 59, value, "second") : single(0);
            index++;
        }
        if (index < tokens.length)
            throw new ParseException("cannot read \"" + tokens[index] + "\" in " + value
                + " (time zones and other systemd extensions are not supported)");
        if (weekdays == null && months == null && hours == null)
            throw new ParseException("invalid calendar schedule: " + value);
        if (months == null) {
            months = all(1, 12);
            days = all(1, 31);
        }
        if (hours == null) {
            hours = single(0);
            minutes = single(0);
            seconds = single(0);
        }
        return new Calendar(Kind.CALENDAR, value, years, months, days, weekdays == null ? all(1, 7) : weekdays,
            hours, minutes, seconds, false);
    }

    @NonNull
    private static BitSet calendarWeekdays(String token, String value) throws ParseException {
        BitSet set = new BitSet(8);
        for (String item : token.split(",", -1)) {
            int dots = item.indexOf("..");
            int from = weekday(dots >= 0 ? item.substring(0, dots) : item, value);
            int to = dots >= 0 ? weekday(item.substring(dots + 2), value) : from;
            if (from <= to) {
                set.set(from, to + 1);
            } else {
                // Sat..Mon wraps around the week.
                set.set(from, 8);
                set.set(1, to + 1);
            }
        }
        return set;
    }

    private static int weekday(String text, String value) throws ParseException {
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.length() >= 3) {
            for (int i = 0; i < ISO_DAYS.length; i++) {
                String full = java.time.DayOfWeek.of(i + 1).name().toLowerCase(Locale.ROOT);
                if (lower.equals(ISO_DAYS[i]) || lower.equals(full)) return i + 1;
            }
        }
        throw new ParseException("unknown weekday \"" + text + "\" in " + value);
    }

    @NonNull
    private static BitSet calendarField(String field, int min, int max, String value, String what)
        throws ParseException {
        BitSet set = new BitSet(max + 1);
        for (String item : field.split(",", -1)) {
            if (item.isEmpty()) throw new ParseException("empty " + what + " in " + value);
            int step = 0;
            String range = item;
            int slash = item.indexOf('/');
            if (slash >= 0) {
                step = number(item.substring(slash + 1), what, value);
                if (step <= 0) throw new ParseException("a repetition must be positive: " + value);
                range = item.substring(0, slash);
            }
            int from;
            int to;
            if (range.equals("*")) {
                from = min;
                to = max;
            } else {
                int dots = range.indexOf("..");
                from = number(dots >= 0 ? range.substring(0, dots) : range, what, value);
                to = dots >= 0 ? number(range.substring(dots + 2), what, value) : (step > 0 ? max : from);
            }
            if (from < min || to > max || from > to)
                throw new ParseException(what + " out of range " + min + ".." + max + " in " + value);
            for (int v = from; v <= to; v += step > 0 ? step : 1) set.set(v);
        }
        return set;
    }

    private static BitSet single(int value) {
        BitSet set = new BitSet(value + 1);
        set.set(value);
        return set;
    }

    private static BitSet all(int from, int to) {
        BitSet set = new BitSet(to + 1);
        set.set(from, to + 1);
        return set;
    }

    // ---------------------------------------------------------------------------------------------------------
    // The two kinds of schedule

    /** A fixed interval after the previous run. */
    public static final class Every extends TimerSchedule {
        @NonNull public final Duration interval;

        Every(@NonNull String text, @NonNull Duration interval) {
            super(Kind.EVERY, text);
            this.interval = interval;
        }
    }

    /** A cron or {@code OnCalendar} schedule: the sets of values each field of the local time may take. */
    public static final class Calendar extends TimerSchedule {
        @Nullable private final BitSet years;
        @NonNull private final BitSet months;
        @NonNull private final BitSet days;
        /** ISO weekdays, 1 (Monday) to 7 (Sunday). */
        @NonNull private final BitSet weekdays;
        @NonNull private final BitSet hours;
        @NonNull private final BitSet minutes;
        @NonNull private final BitSet seconds;
        /** cron's rule: a day matches if either the day of month or the weekday matches. */
        private final boolean eitherDay;

        Calendar(@NonNull Kind kind, @NonNull String text, @Nullable BitSet years, @NonNull BitSet months,
                 @NonNull BitSet days, @NonNull BitSet weekdays, @NonNull BitSet hours, @NonNull BitSet minutes,
                 @NonNull BitSet seconds, boolean eitherDay) {
            super(kind, text);
            this.years = years;
            this.months = months;
            this.days = days;
            this.weekdays = weekdays;
            this.hours = hours;
            this.minutes = minutes;
            this.seconds = seconds;
            this.eitherDay = eitherDay;
        }

        private boolean dayMatches(ZonedDateTime time) {
            boolean day = days.get(time.getDayOfMonth());
            boolean weekday = weekdays.get(time.getDayOfWeek().getValue());
            return eitherDay ? day || weekday : day && weekday;
        }

        /**
         * The first time strictly after {@code after} (whole seconds, in its zone) that matches, or {@code null}
         * if there is none within the years the schedule allows (like February 30th). A local time that occurs
         * twice when the clocks go back matches only once; one that does not exist when they go forward is
         * skipped.
         */
        @Nullable
        public ZonedDateTime next(@NonNull ZonedDateTime after) {
            ZonedDateTime time = after.truncatedTo(ChronoUnit.SECONDS).plusSeconds(1);
            int limitYear = after.getYear() + 200;
            for (int guard = 0; guard < 2_000_000; guard++) {
                if (time.getYear() > limitYear) return null;
                if (years != null && !years.get(time.getYear())) {
                    int year = years.nextSetBit(time.getYear() + 1);
                    if (year < 0) return null;
                    time = time.withDayOfYear(1).truncatedTo(ChronoUnit.DAYS).withYear(year);
                    continue;
                }
                if (!months.get(time.getMonthValue())) {
                    time = time.withDayOfMonth(1).truncatedTo(ChronoUnit.DAYS).plusMonths(1);
                    continue;
                }
                if (!dayMatches(time)) {
                    time = time.truncatedTo(ChronoUnit.DAYS).plusDays(1);
                    continue;
                }
                if (!hours.get(time.getHour())) {
                    time = time.truncatedTo(ChronoUnit.HOURS).plusHours(1);
                    continue;
                }
                if (!minutes.get(time.getMinute())) {
                    time = time.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1);
                    continue;
                }
                if (!seconds.get(time.getSecond())) {
                    time = time.plusSeconds(1);
                    continue;
                }
                // The second pass through a repeated local hour (clocks going back) does not match again.
                if (!time.toLocalDateTime().isAfter(after.toLocalDateTime())) {
                    time = time.plusSeconds(1);
                    continue;
                }
                return time;
            }
            return null;
        }
    }
}
