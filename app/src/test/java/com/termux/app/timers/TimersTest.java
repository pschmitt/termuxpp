package com.termux.app.timers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class TimersTest {

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

    private static long ms(String local) {
        return java.time.LocalDateTime.parse(local).atZone(BERLIN).toInstant().toEpochMilli();
    }

    private static String local(long millis) {
        return ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis), BERLIN).toLocalDateTime().toString();
    }

    @Test
    public void namesComeFromTimerFiles() {
        assertEquals("notes-sync", Timers.nameOf("notes-sync.timer"));
        assertNull(Timers.nameOf("notes-sync"));
        assertNull(Timers.nameOf(".hidden.timer"));
        assertNull(Timers.nameOf(".timer"));
    }

    @Test
    public void filesWritableByOthersAreRefused() {
        assertTrue(Timers.isSafeMode(0100644));
        assertTrue(Timers.isSafeMode(0100444));
        assertTrue(Timers.isSafeMode(040700));
        assertFalse(Timers.isSafeMode(0100664));
        assertFalse(Timers.isSafeMode(0100646));
    }

    @Test
    public void calendarTimersRunAtTheirNextTime() throws Exception {
        TimerSchedule daily = TimerSchedule.parse("0 3 * * *");
        long firstSeen = ms("2026-12-01T12:00");
        // Never ran, not persistent: the next 03:00 after now.
        assertEquals("2026-12-11T03:00", local(Timers.due(daily, false, firstSeen, 0, ms("2026-12-10T12:00"), BERLIN)));
        // Ran at 03:00 today, the alarm a moment early: not again today.
        assertEquals("2026-12-11T03:00",
            local(Timers.due(daily, false, firstSeen, ms("2026-12-10T03:00:01"), ms("2026-12-10T03:00"), BERLIN)));
    }

    @Test
    public void persistentTimersCatchUpOnce() throws Exception {
        TimerSchedule daily = TimerSchedule.parse("0 3 * * *");
        long lastDue = ms("2026-12-07T03:00");
        long now = ms("2026-12-10T12:00");
        // Three runs missed: due at the first of them, which is in the past, so now.
        long due = Timers.due(daily, true, ms("2026-12-01T12:00"), lastDue, now, BERLIN);
        assertEquals("2026-12-08T03:00", local(due));
        assertTrue(due <= now);
        // After that run (lastDue = now) the next one is tomorrow.
        assertEquals("2026-12-11T03:00", local(Timers.due(daily, true, 0, now, now, BERLIN)));
        // Never ran: missed times since it was first seen count.
        assertEquals("2026-12-02T03:00",
            local(Timers.due(daily, true, ms("2026-12-01T12:00"), 0, now, BERLIN)));
    }

    @Test
    public void everyCountsFromTheLastRun() throws Exception {
        TimerSchedule every = TimerSchedule.parse("every 30m");
        assertEquals("2026-12-10T12:30",
            local(Timers.due(every, false, ms("2026-12-10T12:00"), 0, ms("2026-12-10T12:10"), BERLIN)));
        assertEquals("2026-12-10T13:15",
            local(Timers.due(every, false, 0, ms("2026-12-10T12:45"), ms("2026-12-10T12:50"), BERLIN)));
        // Overdue (the phone was off): due in the past, so it runs now.
        assertTrue(Timers.due(every, false, 0, ms("2026-12-10T08:00"), ms("2026-12-10T12:00"), BERLIN)
            < ms("2026-12-10T12:00"));
    }

    @Test
    public void aLateAlarmStillRuns() {
        long armed = ms("2026-12-10T12:00");
        assertTrue(Timers.armedAndMissed(armed, 0, armed + 5_000));
        // Not yet due, already ran, never armed, or too long ago.
        assertFalse(Timers.armedAndMissed(armed, 0, armed - 1));
        assertFalse(Timers.armedAndMissed(armed, armed + 100, armed + 5_000));
        assertFalse(Timers.armedAndMissed(0, 0, armed));
        assertFalse(Timers.armedAndMissed(armed, 0, armed + Timers.LATE_ARMED_MS));
    }

    @Test
    public void neverAgain() throws Exception {
        TimerSchedule past = TimerSchedule.parse("2025-06-01 09:00");
        assertEquals(-1, Timers.due(past, false, 0, 0, ms("2026-12-10T12:00"), BERLIN));
    }

    @Test
    public void theWrapperExportsTheEnvironmentAndRunsTheCommand() throws Exception {
        List<String> command = new ArrayList<>();
        command.add("sh");
        command.add("-c");
        command.add(Timers.wrapper(5));
        command.add("tpp-timer");
        command.add("printf '%s|%s|%s' \"$TPP_TIMER_NAME\" \"$GREETING\" \"$TPP_TIMER_TRIGGER\"; exit 3");
        command.add("GREETING");
        command.add("hello world");
        command.add("TPP_TIMER_NAME");
        command.add("notes");
        command.add("TPP_TIMER_TRIGGER");
        command.add("manual");
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.environment().put("HOME", System.getProperty("java.io.tmpdir"));
        builder.redirectErrorStream(true);
        Process process = builder.start();
        String output = read(process.getInputStream());
        assertEquals(3, process.waitFor());
        assertEquals("notes|hello world|manual", output);
    }

    @Test
    public void theWrapperStopsACommandAtItsTimeout() throws Exception {
        ProcessBuilder builder = new ProcessBuilder("sh", "-c", Timers.wrapper(1), "tpp-timer", "sleep 30");
        builder.environment().put("HOME", System.getProperty("java.io.tmpdir"));
        long start = System.nanoTime();
        Process process = builder.start();
        int status = process.waitFor();
        // Without any timeout binary (unusual on a build machine) there is nothing to check.
        if (new File("/usr/bin/timeout").exists() || new File("/bin/timeout").exists()
            || System.getenv("PATH") != null && System.getenv("PATH").contains("coreutils")) {
            assertEquals(124, status);
            assertTrue((System.nanoTime() - start) / 1_000_000_000L < 20);
        }
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
