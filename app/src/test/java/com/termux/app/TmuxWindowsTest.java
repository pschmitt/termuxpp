package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
public class TmuxWindowsTest {
    private static final String TERMINAL = "terminal";
    private static final String TOKEN = "0123456789abcdef0123456789abcdef";

    private TmuxWindows windows;
    private int changes;

    @Before
    public void setUp() throws Exception {
        windows = new TmuxWindows(new Handler(Looper.getMainLooper()), () -> changes++);
        windows.update(TERMINAL, snapshot("@1"));
        changes = 0;
    }

    private static JSONArray snapshot(String active) throws Exception {
        JSONArray rows = new JSONArray();
        for (String id : new String[]{"@1", "@2"}) {
            rows.put(new JSONObject().put("id", id).put("label", id.substring(1) + "  shell")
                .put("active", id.equals(active)));
        }
        return new JSONArray().put("tmux-windows").put(TERMINAL).put(TOKEN).put(rows);
    }

    @Test
    public void adjacentWindowsWrapAndFollowAPendingChoice() throws Exception {
        windows.report("plugin", report("@1\t0\t0\tzsh\ta\n@4\t1\t0\tzsh\tb\n@5\t2\t1\tzsh\tc\n"));
        assertEquals("@1", windows.adjacent("plugin", true));
        assertEquals("@4", windows.adjacent("plugin", false));
        windows.select("plugin", "@1");
        assertEquals("@4", windows.adjacent("plugin", true));
        assertEquals("@5", windows.adjacent("plugin", false));

        windows.report("single", report("@1\t0\t1\tzsh\ta\n"));
        assertNull(windows.adjacent("single", true));
        assertNull(windows.adjacent("other", true));
    }

    @Test
    public void asksForOneNewWindowAtATime() throws Exception {
        windows.report("single", report("@1\t0\t1\tzsh\ta\n"));
        assertTrue(windows.create("single"));
        assertFalse(windows.create("single"));
        windows.report("single", report("@1\t0\t0\tzsh\ta\n@2\t1\t1\tzsh\tb\n"));
        assertTrue(windows.create("single"));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(TmuxWindows.SWITCH_TIMEOUT_MS));
        assertTrue(windows.create("single"));
        assertFalse(windows.create("other"));
    }

    @Test
    public void choosingAWindowWaitsForTmuxToConfirm() throws Exception {
        assertEquals(TmuxWindows.Selection.SWITCH_REQUESTED, windows.select(TERMINAL, "@2"));
        assertTrue(windows.isSwitchPending(TERMINAL, "@2"));
        assertTrue(windows.get(TERMINAL).getJSONObject(0).getBoolean("active"));

        assertEquals("@2", windows.update(TERMINAL, snapshot("@1")));
        assertTrue(windows.isSwitchPending(TERMINAL, "@2"));

        windows.update(TERMINAL, snapshot("@2"));
        assertFalse(windows.isSwitchPending(TERMINAL, "@2"));
        assertTrue(windows.get(TERMINAL).getJSONObject(1).getBoolean("active"));
        assertEquals(1, changes);
    }

    @Test
    public void aTimedOutChoiceCanBeRetried() throws Exception {
        windows.select(TERMINAL, "@2");
        assertEquals(TmuxWindows.Selection.SWITCH_PENDING, windows.select(TERMINAL, "@2"));

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(TmuxWindows.SWITCH_TIMEOUT_MS));
        assertFalse(windows.isSwitchPending(TERMINAL, "@2"));
        assertEquals(JSONObject.NULL, windows.update(TERMINAL, snapshot("@1")));
        assertEquals(0, changes);
        assertEquals(TmuxWindows.Selection.SWITCH_REQUESTED, windows.select(TERMINAL, "@2"));
    }

    @Test
    public void aNewChoiceDoesNotWaitForThePreviousReport() throws Exception {
        assertEquals(TmuxWindows.Selection.SWITCH_REQUESTED, windows.select(TERMINAL, "@2"));
        assertEquals("@2", windows.awaitSelection(TOKEN, 20));

        assertEquals(TmuxWindows.Selection.SWITCH_REQUESTED, windows.select(TERMINAL, "@1"));
        assertEquals("@1", windows.awaitSelection(TOKEN, 20));

        windows.update(TERMINAL, snapshot("@2"));
        assertTrue(windows.isSwitchPending(TERMINAL, "@1"));
        windows.update(TERMINAL, snapshot("@1"));
        assertFalse(windows.isSwitchPending(TERMINAL, "@1"));
    }

    @Test
    public void aWaitingHelperGetsTheChoiceAsSoonAsItIsMade() throws Exception {
        AtomicReference<String> chosen = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Thread helper = new Thread(() -> {
            try {
                chosen.set(windows.awaitSelection(TOKEN, 5000));
            } catch (InterruptedException ignored) {
                // The assertion below reports it.
            }
            done.countDown();
        });
        helper.start();
        Thread.sleep(50);
        long start = System.nanoTime();
        windows.select(TERMINAL, "@2");
        assertTrue(done.await(2, TimeUnit.SECONDS));
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1000);
        assertEquals("@2", chosen.get());

        // The choice is handed over once, not again with the next snapshot.
        assertEquals(JSONObject.NULL, windows.update(TERMINAL, snapshot("@2")));
    }

    @Test
    public void aWaitEndsEmptyWhenNothingIsChosen() throws Exception {
        assertNull(windows.awaitSelection(TOKEN, 20));
        assertNull(windows.awaitSelection("ffffffffffffffffffffffffffffffff", 20));
    }

    @Test
    public void helpersWithoutTheWaitStillGetTheChoiceWithTheirSnapshot() throws Exception {
        windows.select(TERMINAL, "@2");
        assertEquals("@2", windows.update(TERMINAL, snapshot("@1")));
        assertEquals(JSONObject.NULL, windows.update(TERMINAL, snapshot("@1")));
    }

    private static String report(String lines) {
        return TmuxWindows.REPORT_PREFIX + android.util.Base64.encodeToString(
            lines.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
    }

    @Test
    public void pluginReportsShowTheirWindowsWithProgramAndName() throws Exception {
        assertTrue(windows.report("plugin", report("@4\t1\t1\tclaude\tcode review\n@5\t2\t0\t\tsh\n")));
        assertTrue(windows.isReported("plugin"));
        JSONArray rows = windows.get("plugin");
        assertEquals(2, rows.length());
        assertEquals("1  code review", rows.getJSONObject(0).getString("label"));
        assertEquals("claude", rows.getJSONObject(0).getString("program"));
        assertTrue(rows.getJSONObject(0).getBoolean("active"));
        assertFalse(rows.getJSONObject(1).has("program"));
    }

    @Test
    public void choosingAReportedWindowDoesNotWaitForAHelper() throws Exception {
        windows.report("plugin", report("@4\t1\t1\tzsh\ta\n@5\t2\t0\tzsh\tb\n"));
        assertEquals(TmuxWindows.Selection.SWITCH_REQUESTED, windows.select("plugin", "@5"));
        assertFalse(windows.get("plugin").getJSONObject(1).getBoolean("active"));
        // Nothing is queued for a helper: the service types the choice into the terminal instead.
        assertNull(windows.awaitSelection(TOKEN, 20));
        windows.report("plugin", report("@4\t1\t0\tzsh\ta\n@5\t2\t1\tzsh\tb\n"));
        assertFalse(windows.isSwitchPending("plugin", "@5"));
        assertTrue(windows.get("plugin").getJSONObject(1).getBoolean("active"));
    }

    @Test
    public void helperSnapshotsDoNotInterruptAPluginSwitch() throws Exception {
        windows.report(TERMINAL, report("@1\t1\t1\tzsh\tshell\n@2\t2\t0\tzsh\tshell\n"));
        assertEquals(TmuxWindows.Selection.SWITCH_REQUESTED, windows.select(TERMINAL, "@2"));
        changes = 0;

        assertEquals(JSONObject.NULL, windows.update(TERMINAL, snapshot("@1")));
        assertEquals(JSONObject.NULL, windows.update(TERMINAL, snapshot("@2")));
        assertTrue(windows.isReported(TERMINAL));
        assertTrue(windows.isSwitchPending(TERMINAL, "@2"));
        assertEquals(0, changes);

        windows.report(TERMINAL, report("@1\t1\t0\tzsh\tshell\n@2\t2\t1\tzsh\tshell\n"));
        assertFalse(windows.isSwitchPending(TERMINAL, "@2"));
        assertEquals(1, changes);

        windows.report(TERMINAL, null);
        windows.update(TERMINAL, snapshot("@1"));
        assertFalse(windows.isReported(TERMINAL));
        assertEquals(TmuxWindows.Selection.SWITCH_REQUESTED, windows.select(TERMINAL, "@2"));
        assertEquals("@2", windows.update(TERMINAL, snapshot("@1")));
    }

    @Test
    public void anEmptyOrNullReportClearsTheWindows() throws Exception {
        windows.report("plugin", report("@4\t1\t1\tzsh\ta\n"));
        changes = 0;
        windows.report("plugin", null);
        assertEquals(0, windows.get("plugin").length());
        assertFalse(windows.isReported("plugin"));
        assertEquals(1, changes);
        // The helper's attachment of another terminal is not touched.
        assertEquals(2, windows.get(TERMINAL).length());
    }

    private static String reportV3(String lines) {
        return TmuxWindows.REPORT_PREFIX_V3 + android.util.Base64.encodeToString(
            lines.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
    }

    @Test
    public void version3ReportsCarryTheHostAndActivePane() throws Exception {
        String lines = "H\tbox.example\t%12\t/home/u/my project\n"
            + "@4\t1\t1\tclaude\twaiting\tfix it\tcode\n@5\t2\t0\tzsh\t\t\tsh\n";
        String report = reportV3(lines);
        JSONArray rows = TmuxWindows.parseReport(report);
        assertEquals(2, rows.length());
        assertEquals("waiting", rows.getJSONObject(0).getString("agent"));
        TmuxWindows.PaneContext context = TmuxWindows.parseContext(report);
        assertEquals("box.example", context.host);
        assertEquals("%12", context.paneId);
        assertEquals("/home/u/my project", context.path);

        assertTrue(windows.report("plugin", report));
        assertEquals("%12", windows.getContext("plugin").paneId);
        // The helper's attachments, and terminals without a report, have no context.
        assertNull(windows.getContext(TERMINAL));
        assertNull(windows.getContext("other"));
        // A report without the H line (or an older one) clears the context but keeps the windows.
        assertTrue(windows.report("plugin", reportV3("@4\t1\t1\tclaude\twaiting\tfix it\tcode\n")));
        assertNull(windows.getContext("plugin"));
        assertEquals(1, windows.get("plugin").length());
    }

    @Test
    public void malformedContextLinesGiveNoContext() {
        assertNull(TmuxWindows.parseContext(reportV3("H\tbox\tnot-a-pane\t/x\n@4\t1\t1\tzsh\t\t\tn\n")));
        assertNull(TmuxWindows.parseContext(reportV3("H\t\t%1\t/x\n@4\t1\t1\tzsh\t\t\tn\n")));
        assertNull(TmuxWindows.parseContext(report("@4\t1\t1\tzsh\tn\n")));
        // The windows still parse.
        assertEquals(1, TmuxWindows.parseReport(reportV3("H\tbox\tbad\t/x\n@4\t1\t1\tzsh\t\t\tn\n")).length());
    }

    @Test
    public void version2ReportsCarryTheAgentStateAndPrompt() throws Exception {
        String lines = "@4\t1\t1\tclaude\twaiting\tfix the build\tcode review\n"
            + "@5\t2\t0\tzsh\t\t\tsh\n@6\t3\t0\tcodex\tbogus\tx\tother\n";
        JSONArray rows = TmuxWindows.parseReport(TmuxWindows.REPORT_PREFIX_V2 + android.util.Base64.encodeToString(
            lines.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP));
        assertEquals(3, rows.length());
        assertEquals("1  code review", rows.getJSONObject(0).getString("label"));
        assertEquals("code review", rows.getJSONObject(0).getString("name"));
        assertEquals("waiting", rows.getJSONObject(0).getString("agent"));
        assertEquals("fix the build", rows.getJSONObject(0).getString("agentPrompt"));
        assertFalse(rows.getJSONObject(1).has("agent"));
        assertFalse(rows.getJSONObject(1).has("agentPrompt"));
        // An unknown state is left out, not rejected.
        assertFalse(rows.getJSONObject(2).has("agent"));
        // A version 1 line does not parse as version 2.
        assertNull(TmuxWindows.parseReport(TmuxWindows.REPORT_PREFIX_V2 + android.util.Base64.encodeToString(
            "@4\t1\t1\tzsh\tname\n".getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP)));
    }

    @Test
    public void zellijVersion2ReportsCarryAgentStateAndClearWithV1() throws Exception {
        String lines = "z1\t1\t1\tclaude\tworking\trun tests\treview\n"
            + "z2\t2\t0\tzsh\t\t\tshell\n";
        assertTrue(windows.report("zj", TmuxWindows.ZELLIJ_REPORT_PREFIX_V2 + android.util.Base64.encodeToString(
            lines.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP)));
        assertTrue(windows.isZellij("zj"));
        JSONArray rows = windows.get("zj");
        assertEquals(2, rows.length());
        assertEquals("working", rows.getJSONObject(0).getString("agent"));
        assertEquals("run tests", rows.getJSONObject(0).getString("agentPrompt"));
        assertFalse(rows.getJSONObject(1).has("agent"));
        assertTrue(windows.report("zj", TmuxWindows.ZELLIJ_REPORT_PREFIX));
        assertEquals(0, windows.get("zj").length());
    }

    @Test
    public void reportsOfAnotherVersionOrShapeAreIgnored() {
        assertNull(TmuxWindows.parseReport("tmux-windows;4;" + "QA=="));
        assertNull(TmuxWindows.parseReport("tmux-windows;2;" + "QA=="));
        assertNull(TmuxWindows.parseReport(report("@4\t1\t1\tzsh\n")));
        assertNull(TmuxWindows.parseReport(report("4\t1\t1\tzsh\tname\n")));
        assertFalse(windows.report("plugin", "something else"));
    }

    @Test
    public void choosingAnAlreadyActiveWindowDoesNotRedrawOrQueueACommand() throws Exception {
        assertEquals(TmuxWindows.Selection.ALREADY_ACTIVE, windows.select(TERMINAL, "@1"));
        assertNull(windows.awaitSelection(TOKEN, 20));
        assertEquals(0, changes);
    }

    @Test
    public void unknownWindowsAreNotChosen() {
        assertEquals(TmuxWindows.Selection.UNAVAILABLE, windows.select(TERMINAL, "@9"));
        assertEquals(TmuxWindows.Selection.UNAVAILABLE, windows.select("other", "@1"));
        assertEquals(0, changes);
    }
}
