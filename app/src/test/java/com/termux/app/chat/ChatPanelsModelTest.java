package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Panels on the wire: the session's {@code panels}, ANSI colours, and the stream's three message types. */
@RunWith(RobolectricTestRunner.class)
public class ChatPanelsModelTest {
    private static ChatModels.Session session(String extra) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject("{\"id\":\"a\",\"agent\":\"claude\"" + extra + "}"));
    }

    @Test
    public void sessionWithoutPanelsHasNone() throws Exception {
        assertTrue(session("").panels.isEmpty());
    }

    @Test
    public void sessionPanelsAreParsed() throws Exception {
        ChatModels.Session s = session(",\"panels\":[{\"paneId\":\"%31\",\"title\":\"gradle tests+build\","
            + "\"running\":true,\"exitStatus\":null},{\"paneId\":\"%32\",\"title\":\"deploy\",\"running\":false,"
            + "\"exitStatus\":2},{\"title\":\"no pane\"}]}");
        assertEquals(2, s.panels.size());
        ChatModels.Panel a = s.panels.get(0);
        assertEquals("%31", a.paneId);
        assertEquals("gradle tests+build", a.title);
        assertTrue(a.running);
        assertNull(a.exitStatus);
        ChatModels.Panel b = s.panels.get(1);
        assertFalse(b.running);
        assertEquals(Integer.valueOf(2), b.exitStatus);
        assertEquals(a, ChatModels.Panel.fromJson(new JSONObject(
            "{\"paneId\":\"%31\",\"title\":\"gradle tests+build\",\"running\":true}")));
    }

    @Test
    public void panelsSurviveACopyOfTheSession() throws Exception {
        ChatModels.Session s = session(",\"panels\":[{\"paneId\":\"%1\",\"title\":\"t\",\"running\":true}]");
        assertEquals(1, s.withWindowIndex(3).panels.size());
        assertEquals(1, s.withId("b").panels.size());
    }

    @Test
    public void panelPathEncodesThePaneId() {
        assertEquals("/v1/panels/%2531/stream", ChatClient.panelPath("%31", "stream"));
        assertEquals("/v1/panels/%2531/stop", ChatClient.panelPath("%31", "stop"));
    }

    private static int colorAt(SpannableStringBuilder b, int pos) {
        ForegroundColorSpan[] spans = b.getSpans(pos, pos + 1, ForegroundColorSpan.class);
        return spans.length == 0 ? 0 : spans[0].getForegroundColor();
    }

    @Test
    public void ansiSixteenColoursAndReset() {
        SpannableStringBuilder b = ChatAnsi.render("a\u001b[31mred\u001b[0m b", true, 0xFFFFFFFF);
        assertEquals("ared b", b.toString());
        assertEquals(0, colorAt(b, 0));
        assertEquals(ChatAnsi.ansi16(1, true), colorAt(b, 1));
        assertEquals(ChatAnsi.ansi16(1, true), colorAt(b, 3));
        assertEquals(0, colorAt(b, 4));
    }

    @Test
    public void ansiBrightBoldAndDefaultForeground() {
        SpannableStringBuilder b = ChatAnsi.render("\u001b[1;92mok\u001b[22;39m x", false, 0xFF000000);
        assertEquals("ok x", b.toString());
        assertEquals(ChatAnsi.ansi16(10, false), colorAt(b, 0));
        StyleSpan[] bold = b.getSpans(0, 1, StyleSpan.class);
        assertEquals(1, bold.length);
        assertEquals(Typeface.BOLD, bold[0].getStyle());
        assertEquals(0, b.getSpans(3, 4, StyleSpan.class).length);
        assertEquals(0, colorAt(b, 3));
    }

    @Test
    public void ansi256AndTruecolor() {
        SpannableStringBuilder b = ChatAnsi.render("\u001b[38;5;196mA\u001b[38;2;10;20;30mB", true, 0);
        assertEquals(0xFFFF0000, colorAt(b, 0));
        assertEquals(0xFF0A141E, colorAt(b, 1));
        assertEquals(0xFFEEEEEE, ChatAnsi.ansi256(255, true));
        assertEquals(0xFF5FAFD7 | 0, ChatAnsi.ansi256(74, true));
    }

    @Test
    public void otherEscapesAndControlsAreDropped() {
        String raw = "\u001b[2K\u001b[1A\u001b[48;5;20mbg\u001b[0m\u001b]0;title\u0007 t\u001b]8;;http://x\u001b\\ab\r\tc";
        assertEquals("bg tab  c", ChatAnsi.strip(raw));
        // A background colour is ignored, and so are its arguments
        assertEquals(0, colorAt(ChatAnsi.render("\u001b[48;5;196mx", true, 0), 0));
    }

    private static final String SNAP = "{\"type\":\"snapshot\",\"lines\":[\"one\",\"two\",\"\",\"\"],"
        + "\"running\":true,\"exitStatus\":null}";

    @Test
    public void snapshotReplacesEverythingAndHidesTrailingBlankRows() {
        ChatPanelContent c = new ChatPanelContent();
        assertFalse(c.hasSnapshot());
        ChatPanelContent.Change ch = c.apply(SNAP);
        assertNotNull(ch);
        assertTrue(ch.all);
        assertTrue(c.hasSnapshot());
        assertEquals(4, c.size());
        assertEquals(2, c.visibleCount());
        assertTrue(c.isRunning());
        assertNull(c.exitStatus());
    }

    @Test
    public void updateResizesAndReplacesTheNamedLines() {
        ChatPanelContent c = new ChatPanelContent();
        c.apply(SNAP);
        ChatPanelContent.Change ch = c.apply("{\"type\":\"update\",\"count\":6,\"changes\":"
            + "[[2,\"three\"],[5,\"\\u001b[32msix\\u001b[0m\"],[9,\"out of range\"]]}");
        assertNotNull(ch);
        assertFalse(ch.all);
        assertEquals(2, ch.lines.length);
        assertEquals(6, c.size());
        assertEquals("three", c.line(2));
        assertEquals("", c.line(3));
        assertEquals(6, c.visibleCount());
        c.apply("{\"type\":\"update\",\"count\":2,\"changes\":[[0,\"uno\"]]}");
        assertEquals(2, c.size());
        assertEquals("uno", c.line(0));
        assertEquals("two", c.line(1));
    }

    @Test
    public void statusSetsRunningAndExit() {
        ChatPanelContent c = new ChatPanelContent();
        c.apply(SNAP);
        ChatPanelContent.Change ch = c.apply("{\"type\":\"status\",\"running\":false,\"exitStatus\":3}");
        assertNotNull(ch);
        assertTrue(ch.status);
        assertFalse(c.isRunning());
        assertEquals(Integer.valueOf(3), c.exitStatus());
        // The same status again changes nothing
        ChatPanelContent.Change again = c.apply("{\"type\":\"status\",\"running\":false,\"exitStatus\":3}");
        assertNotNull(again);
        assertFalse(again.status);
    }

    @Test
    public void unknownOrBrokenMessagesAreIgnored() {
        ChatPanelContent c = new ChatPanelContent();
        c.apply(SNAP);
        assertNull(c.apply("{\"type\":\"hello\"}"));
        assertNull(c.apply("not json"));
        assertEquals(4, c.size());
    }

    @Test
    public void panelKindsSourceAndProgressAreParsed() throws Exception {
        ChatModels.Session s = session(",\"panels\":[{\"paneId\":\"%1\",\"title\":\"a\",\"running\":true,"
            + "\"exitStatus\":null,\"kind\":\"log\"},{\"paneId\":\"%2\",\"title\":\"d\",\"running\":true,"
            + "\"kind\":\"diff\",\"src\":\"/s/1.diff\"},{\"paneId\":\"%3\",\"title\":\"p\",\"running\":true,"
            + "\"kind\":\"progress\",\"progress\":{\"steps\":[{\"label\":\"a\",\"startedAt\":10,\"endedAt\":20},"
            + "{\"label\":\"b\",\"startedAt\":20,\"endedAt\":null},{\"label\":\"c\",\"startedAt\":null,"
            + "\"endedAt\":null}],\"current\":1}},{\"paneId\":\"%4\",\"title\":\"x\",\"kind\":\"future\"}]");
        assertEquals("log", s.panels.get(0).kind);
        assertTrue(s.panels.get(0).isLog());
        assertEquals("diff", s.panels.get(1).kind);
        assertEquals("/s/1.diff", s.panels.get(1).src);
        assertNull(s.panels.get(1).progress);
        ChatModels.PanelProgress p = s.panels.get(2).progress;
        assertEquals(3, p.steps.size());
        assertEquals(1, p.current);
        assertEquals(1, p.finishedCount());
        assertEquals(1f / 3f, p.fraction(), 0.001f);
        // An unknown kind is a log; an older daemon sends none
        assertEquals("log", s.panels.get(3).kind);
        assertEquals("log", ChatModels.Panel.fromJson(new JSONObject("{\"paneId\":\"%5\"}")).kind);
        assertFalse(s.panels.get(1).equals(new ChatModels.Panel("%2", "d", true, null)));
    }

    @Test
    public void timeLeftComesFromTheFinishedSteps() {
        java.util.List<ChatModels.PanelProgress.Step> steps = new java.util.ArrayList<>();
        steps.add(new ChatModels.PanelProgress.Step("a", 100, 110));
        steps.add(new ChatModels.PanelProgress.Step("b", 110, 0));
        steps.add(new ChatModels.PanelProgress.Step("c", 0, 0));
        steps.add(new ChatModels.PanelProgress.Step("d", 0, 0));
        ChatModels.PanelProgress p = new ChatModels.PanelProgress(steps, 1);
        // 10 s average: 6 s left of the running one, then two more steps
        assertEquals(26, p.etaSeconds(114));
        // Slower than average: only the steps after it
        assertEquals(20, p.etaSeconds(200));
        // No finished step yet, or all done: no estimate
        assertEquals(-1, new ChatModels.PanelProgress(steps.subList(1, 4), 0).etaSeconds(114));
        assertEquals(-1, new ChatModels.PanelProgress(steps, -1).etaSeconds(114));
        assertEquals("2m 05s", ChatPanelBodies.duration(125));
        assertEquals("9s", ChatPanelBodies.duration(9));
    }
}
