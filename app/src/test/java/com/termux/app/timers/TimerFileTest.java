package com.termux.app.timers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.time.Duration;

public class TimerFileTest {

    private static String invalid(String text) {
        try {
            TimerFile.parse("t", text);
            fail("accepted:\n" + text);
            return null;
        } catch (TimerFile.InvalidException e) {
            return e.getMessage();
        }
    }

    @Test
    public void minimal() throws Exception {
        TimerFile timer = TimerFile.parse("notes", "[Timer]\nSchedule=@daily\n[Exec]\nCommand=echo hi\n");
        assertEquals("notes", timer.name);
        assertEquals(TimerSchedule.Kind.CRON, timer.schedule.kind);
        assertEquals("echo hi", timer.command);
        assertTrue(timer.enabled);
        assertTrue(timer.exact);
        assertFalse(timer.persistent);
        assertFalse(timer.hasConditions());
        assertEquals(TimerFile.DEFAULT_TIMEOUT, timer.timeout);
        assertEquals(TimerFile.Overlap.SKIP, timer.overlap);
        assertTrue(timer.wakeLock);
        assertNull(timer.description);
    }

    @Test
    public void everything() throws Exception {
        TimerFile timer = TimerFile.parse("sync", String.join("\n",
            "# A comment",
            "[timer]",
            "Description = Sync the notes",
            "OnCalendar=Mon..Fri 08:00",
            "Persistent=yes",
            "Exact=false",
            "",
            "[Conditions]",
            "; another comment",
            "Network=unmetered",
            "Charging=true",
            "BatteryNotLow=1",
            "StorageNotLow=on",
            "Idle=false",
            "[Exec]",
            "Command=git -C ~/notes pull \\",
            "  --rebase",
            "Timeout=1h",
            "Overlap=parallel",
            "WakeLock=false",
            "Environment=A=1",
            "Environment=B=x=y",
            "Environment=A=2"));
        assertEquals("Sync the notes", timer.description);
        assertEquals(TimerSchedule.Kind.CALENDAR, timer.schedule.kind);
        assertTrue(timer.persistent);
        assertFalse(timer.exact);
        assertEquals(TimerFile.Network.UNMETERED, timer.network);
        assertTrue(timer.charging);
        assertTrue(timer.batteryNotLow);
        assertTrue(timer.storageNotLow);
        assertFalse(timer.idle);
        assertTrue(timer.hasConditions());
        assertEquals("git -C ~/notes pull --rebase", timer.command);
        assertEquals(Duration.ofHours(1), timer.timeout);
        assertEquals(TimerFile.Overlap.PARALLEL, timer.overlap);
        assertFalse(timer.wakeLock);
        assertEquals("2", timer.environment.get("A"));
        assertEquals("x=y", timer.environment.get("B"));
    }

    @Test
    public void explicitScheduleKeys() throws Exception {
        assertEquals(TimerSchedule.Kind.CRON,
            TimerFile.parse("t", "[Timer]\nCron=0 3 * * *\n[Exec]\nCommand=x").schedule.kind);
        assertEquals(TimerSchedule.Kind.EVERY,
            TimerFile.parse("t", "[Timer]\nEvery=2h\n[Exec]\nCommand=x").schedule.kind);
        assertEquals(TimerSchedule.Kind.CALENDAR,
            TimerFile.parse("t", "[Timer]\nOnCalendar=hourly\n[Exec]\nCommand=x").schedule.kind);
    }

    @Test
    public void mistakesAreReportedWithTheirLine() {
        assertTrue(invalid("[Timer]\nSchedule=@daily\n").contains("no command"));
        assertTrue(invalid("[Exec]\nCommand=x\n").contains("no schedule"));
        assertTrue(invalid("[Timer]\nSchedule=@daily\nEvery=1h\n[Exec]\nCommand=x").startsWith("line 3:"));
        assertTrue(invalid("[Timer]\nSchedule=@daily\nPersistant=true\n[Exec]\nCommand=x").contains("unknown key"));
        assertTrue(invalid("[Service]\nCommand=x").contains("unknown section"));
        assertTrue(invalid("Schedule=@daily").contains("before the first"));
        assertTrue(invalid("[Timer]\nSchedule=@daily\n[Exec]\nCommand=x\nCommand=y").contains("second Command"));
        assertTrue(invalid("[Timer]\nSchedule=@daily\n[Exec]\nCommand=x\nTimeout=2d").contains("24h"));
        assertTrue(invalid("[Timer]\nSchedule=@daily\n[Exec]\nCommand=x\nOverlap=queue").contains("Overlap"));
        assertTrue(invalid("[Timer]\nSchedule=@daily\nPersistent=maybe\n[Exec]\nCommand=x").contains("true or false"));
        assertTrue(invalid("[Timer]\nSchedule=@daily\n[Exec]\nCommand=x\nEnvironment=1A=b").contains("NAME=VALUE"));
        assertTrue(invalid("[Timer]\nSchedule=61 * * * *\n[Exec]\nCommand=x").startsWith("line 2:"));
    }

    @Test
    public void conditionsNeedAnIntervalOfAtLeastFifteenMinutes() throws Exception {
        assertTrue(invalid("[Timer]\nEvery=5m\n[Conditions]\nCharging=true\n[Exec]\nCommand=x").contains("15 minutes"));
        TimerFile.parse("t", "[Timer]\nEvery=15m\n[Conditions]\nCharging=true\n[Exec]\nCommand=x");
        TimerFile.parse("t", "[Timer]\nEvery=5m\n[Exec]\nCommand=x");
    }
}
