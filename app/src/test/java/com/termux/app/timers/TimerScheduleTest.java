package com.termux.app.timers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;

public class TimerScheduleTest {

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

    private static ZonedDateTime at(String local) {
        return java.time.LocalDateTime.parse(local).atZone(BERLIN);
    }

    private static String next(String schedule, String after) throws Exception {
        TimerSchedule parsed = TimerSchedule.parse(schedule);
        ZonedDateTime next = ((TimerSchedule.Calendar) parsed).next(at(after));
        return next == null ? null : next.toLocalDateTime().toString();
    }

    private static void invalid(String schedule) {
        try {
            TimerSchedule.parse(schedule);
            fail("accepted " + schedule);
        } catch (TimerSchedule.ParseException expected) {
            // fine
        }
    }

    @Test
    public void parseTellsTheSyntaxesApart() throws Exception {
        assertEquals(TimerSchedule.Kind.CRON, TimerSchedule.parse("@daily").kind);
        assertEquals(TimerSchedule.Kind.CRON, TimerSchedule.parse("*/5 * * * *").kind);
        assertEquals(TimerSchedule.Kind.CRON, TimerSchedule.parse("0 3 * * mon-fri").kind);
        assertEquals(TimerSchedule.Kind.EVERY, TimerSchedule.parse("every 15m").kind);
        assertEquals(TimerSchedule.Kind.CALENDAR, TimerSchedule.parse("daily").kind);
        assertEquals(TimerSchedule.Kind.CALENDAR, TimerSchedule.parse("Mon..Fri *-*-* 08:30").kind);
        assertEquals(TimerSchedule.Kind.CALENDAR, TimerSchedule.parse("*:0/15").kind);
    }

    @Test
    public void cronFields() throws Exception {
        assertEquals("2026-12-10T03:00", next("0 3 * * *", "2026-12-10T02:59:59"));
        assertEquals("2026-12-11T03:00", next("0 3 * * *", "2026-12-10T03:00"));
        assertEquals("2026-12-10T10:05", next("*/5 * * * *", "2026-12-10T10:01:30"));
        assertEquals("2026-12-10T10:10", next("10-30/10 * * * *", "2026-12-10T10:00"));
        // 2026-12-12 is a Saturday: the next weekday is Monday the 14th.
        assertEquals("2026-12-14T08:00", next("0 8 * * mon-fri", "2026-12-11T09:00"));
        assertEquals("2026-12-13T00:00", next("0 0 * * 0", "2026-12-12T12:00"));
        assertEquals("2026-12-13T00:00", next("0 0 * * 7", "2026-12-12T12:00"));
        assertEquals("2027-01-01T00:00", next("@yearly", "2026-12-10T12:00"));
        assertEquals("2026-12-10T13:00", next("@hourly", "2026-12-10T12:00"));
        assertEquals("2027-02-01T00:00", next("0 0 1 feb *", "2026-12-10T12:00"));
    }

    @Test
    public void cronMatchesEitherDayFieldWhenBothAreRestricted() throws Exception {
        // The 15th, or any Monday: Monday the 14th comes first.
        assertEquals("2026-12-14T00:00", next("0 0 15 * mon", "2026-12-12T00:00"));
        assertEquals("2026-12-15T00:00", next("0 0 15 * mon", "2026-12-14T00:00"));
    }

    @Test
    public void cronMayNeverMatch() throws Exception {
        assertNull(next("0 0 30 2 *", "2026-12-10T00:00"));
    }

    @Test
    public void cronRejectsNonsense() {
        invalid("@reboot");
        invalid("60 * * * *");
        invalid("* 24 * * *");
        invalid("* * 0 * *");
        invalid("* * * 13 *");
        invalid("*/0 * * * *");
        invalid("5-1 * * * *");
        invalid("1,,2 * * * *");
    }

    @Test
    public void onCalendar() throws Exception {
        assertEquals("2026-12-11T00:00", next("daily", "2026-12-10T12:00"));
        assertEquals("2026-12-14T00:00", next("weekly", "2026-12-10T12:00"));
        assertEquals("2027-01-01T00:00", next("monthly", "2026-12-10T12:00"));
        assertEquals("2027-01-01T00:00", next("quarterly", "2026-12-10T12:00"));
        assertEquals("2026-12-10T12:15", next("*:0/15", "2026-12-10T12:00"));
        assertEquals("2026-12-10T12:00:30", next("*:*:30", "2026-12-10T12:00"));
        assertEquals("2026-12-11T08:30", next("Mon..Fri *-*-* 08:30", "2026-12-10T09:00"));
        assertEquals("2026-12-14T08:30", next("Mon..Fri 08:30", "2026-12-11T09:00"));
        assertEquals("2026-12-12T10:00", next("Sat,Sun 10:00", "2026-12-11T09:00"));
        assertEquals("2026-12-12T10:00", next("Fri..Sun 10:00", "2026-12-11T10:00"));
        assertEquals("2026-12-15T00:00", next("*-*-01,15", "2026-12-10T12:00"));
        assertEquals("2026-12-24T18:00", next("12-24 18:00", "2026-12-10T12:00"));
        assertEquals("2028-02-29T00:00", next("*-02-29", "2026-12-10T12:00"));
        assertEquals("2027-06-01T09:00", next("2027-06-01 09:00", "2026-12-10T12:00"));
        assertNull(next("2025-06-01 09:00", "2026-12-10T12:00"));
    }

    @Test
    public void onCalendarRejectsWhatItDoesNotSupport() {
        invalid("Mon *-*-* 08:00 Europe/Berlin");
        invalid("Funday 08:00");
        invalid("*-13-01");
        invalid("25:00");
        invalid("tomorrow");
        invalid("");
    }

    @Test
    public void localTimeAcrossDaylightSavingTime() throws Exception {
        // 2026-03-29: 02:00 does not exist in Berlin; 02:30 is skipped that day.
        assertEquals("2026-03-30T02:30", next("30 2 * * *", "2026-03-29T01:00"));
        // 2026-10-25: 02:30 happens twice; it runs once.
        ZonedDateTime first = ((TimerSchedule.Calendar) TimerSchedule.parse("30 2 * * *"))
            .next(at("2026-10-25T01:00"));
        assertEquals("2026-10-25T02:30", first.toLocalDateTime().toString());
        ZonedDateTime second = ((TimerSchedule.Calendar) TimerSchedule.parse("30 2 * * *")).next(first);
        assertEquals("2026-10-26T02:30", second.toLocalDateTime().toString());
    }

    @Test
    public void durations() throws Exception {
        assertEquals(Duration.ofMinutes(15), TimerSchedule.parseDuration("15m"));
        assertEquals(Duration.ofMinutes(90), TimerSchedule.parseDuration("1h30m"));
        assertEquals(Duration.ofMinutes(90), TimerSchedule.parseDuration("1h 30min"));
        assertEquals(Duration.ofHours(2), TimerSchedule.parseDuration("2 hours"));
        assertEquals(Duration.ofDays(7), TimerSchedule.parseDuration("1w"));
        assertEquals(Duration.ofSeconds(45), TimerSchedule.parseDuration("45"));
        assertEquals(Duration.ofMinutes(15), ((TimerSchedule.Every) TimerSchedule.parse("every 15 minutes")).interval);
        invalid("every 30s");
        invalid("every");
        invalid("every 5 fortnights");
        invalid("every m");
    }

    @Test
    public void nextIsAlwaysLater() throws Exception {
        TimerSchedule.Calendar schedule = (TimerSchedule.Calendar) TimerSchedule.parse("*/7 * * * *");
        ZonedDateTime time = at("2026-12-10T00:00");
        for (int i = 0; i < 500; i++) {
            ZonedDateTime next = schedule.next(time);
            assertTrue(next.isAfter(time));
            time = next;
        }
    }
}
