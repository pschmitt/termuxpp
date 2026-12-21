package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.view.ContextThemeWrapper;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.termux.R;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Floating buttons, docking, the long-press menu and Stop's second tap. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h780dp-xxhdpi")
public class ChatPanelsTest {
    private Context c;
    private ChatPanels panels;
    private FrameLayout host;
    private final List<String> stopped = new ArrayList<>();

    static final ChatModels.Panel BUILD = new ChatModels.Panel("%31", "gradle tests+build", true, null);
    static final ChatModels.Panel DEPLOY = new ChatModels.Panel("%32", "deploy fnuc", false, 0);

    @Before
    public void setUp() {
        c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_TermuxApp_DayNight_NoActionBar);
        panels = new ChatPanels(c, ContextCompat.getColor(c, R.color.ui_surface),
            ContextCompat.getColor(c, R.color.ui_on_surface), ContextCompat.getColor(c, R.color.ui_on_surface_variant),
            () -> null);
        panels.setStopActionForTest(stopped::add);
        host = new FrameLayout(c);
        host.addView(panels.floatingLayer(), new FrameLayout.LayoutParams(-1, -1));
        layout();
    }

    private void layout() {
        host.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY));
        host.layout(0, 0, 1080, 1600);
    }

    private LinearLayout column() {
        ViewGroup layer = (ViewGroup) panels.floatingLayer();
        return (LinearLayout) layer.getChildAt(1);
    }

    private View button(String paneId) {
        return host.findViewWithTag(paneId);
    }

    private static String snapshot(int n, boolean running, Integer exit) throws Exception {
        JSONArray lines = new JSONArray();
        for (int i = 0; i < n; i++) lines.put("line " + i);
        JSONObject o = new JSONObject();
        o.put("type", "snapshot");
        o.put("lines", lines);
        o.put("running", running);
        o.put("exitStatus", exit == null ? JSONObject.NULL : exit);
        return o.toString();
    }

    @Test
    public void aNewPanelAppearsFloatingNewestOnTop() {
        panels.bind(Arrays.asList(DEPLOY, BUILD), "a@x");
        layout();
        assertEquals(2, column().getChildCount());
        assertTrue(panels.hasFloating());
        assertNull(panels.dockedPaneId());
        // Newest (the last the host lists) on top; bare buttons, no title labels
        LinearLayout top = (LinearLayout) column().getChildAt(0);
        LinearLayout bottom = (LinearLayout) column().getChildAt(1);
        assertEquals(1, top.getChildCount());
        assertEquals(1, bottom.getChildCount());
        assertEquals("%31", top.getChildAt(0).getTag());
        assertNotNull(button("%31"));
        assertEquals("Panel gradle tests+build, running", button("%31").getContentDescription());
        assertEquals("Panel deploy fnuc, exit 0", button("%32").getContentDescription());
    }

    @Test
    public void anotherConversationWithoutPanelsClearsTheButtons() {
        panels.bind(Arrays.asList(DEPLOY, BUILD), "a@x");
        layout();
        assertEquals(2, column().getChildCount());
        panels.bind(Collections.emptyList(), "b@x");
        layout();
        assertEquals(0, column().getChildCount());
        assertFalse(panels.hasFloating());
    }

    @Test
    public void noPanelsNoButtons() {
        panels.bind(Collections.emptyList(), "a@x");
        assertEquals(0, column().getChildCount());
        assertFalse(panels.hasFloating());
    }

    @Test
    public void aTapDocksAndTheChevronFloatsAgain() throws Exception {
        panels.bind(Arrays.asList(DEPLOY, BUILD), "a@x");
        button("%31").performClick();
        assertEquals("%31", panels.dockedPaneId());
        assertEquals(View.VISIBLE, panels.dockView().getVisibility());
        // The docked one leaves the floating column
        assertNull(button("%31"));
        assertEquals(1, column().getChildCount());
        // Without a client there is no stream to open
        assertFalse(panels.hasStream());

        View chevron = findByDescription(panels.dockView(), "Float the panel");
        assertNotNull(chevron);
        chevron.performClick();
        assertNull(panels.dockedPaneId());
        assertEquals(View.GONE, panels.dockView().getVisibility());
        assertNotNull(button("%31"));
    }

    private static View findByDescription(View v, String d) {
        if (d.contentEquals(v.getContentDescription() == null ? "" : v.getContentDescription())) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View f = findByDescription(g.getChildAt(i), d);
                if (f != null) return f;
            }
        }
        return null;
    }

    @Test
    public void aPanelThatLeavesTheSessionDisappears() {
        panels.bind(Arrays.asList(DEPLOY, BUILD), "a@x");
        panels.dock("%31");
        panels.bind(Collections.singletonList(DEPLOY), "a@x");
        assertNull(panels.dockedPaneId());
        assertEquals(View.GONE, panels.dockView().getVisibility());
        assertEquals(1, column().getChildCount());
        panels.bind(Collections.emptyList(), "a@x");
        assertEquals(0, column().getChildCount());
    }

    @Test
    public void aFinishedPanelKeepsItsStatus() {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        panels.bind(Collections.singletonList(new ChatModels.Panel("%31", "gradle tests+build", false, 1)), "a@x");
        assertEquals("Panel gradle tests+build, exit 1", button("%31").getContentDescription());
    }

    @Test
    public void anotherConversationClosesTheDock() {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        panels.dock("%31");
        panels.bind(Collections.singletonList(BUILD), "b@x");
        assertNull(panels.dockedPaneId());
        assertNotNull(button("%31"));
    }

    @Test
    public void hidingTheChatClosesTheStreamState() {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        panels.dock("%31");
        panels.setHostVisible(false);
        assertFalse(panels.hasStream());
        // Still docked: it opens again when the chat is back
        assertEquals("%31", panels.dockedPaneId());
        panels.setHostVisible(true);
    }

    @Test
    public void longPressOpensTheMenuWithOpenAndStop() {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        assertTrue(button("%31").performLongClick());
        assertTrue(panels.isMenuOpen());
        ViewGroup card = (ViewGroup) ((ViewGroup) panels.floatingLayer()).getChildAt(2);
        // Header, Open, Stop; nothing else
        assertEquals(3, card.getChildCount());
        assertEquals("Open", ((TextView) card.getChildAt(1)).getText().toString());
        assertEquals("Stop", ((TextView) card.getChildAt(2)).getText().toString());
        card.getChildAt(1).performClick();
        assertFalse(panels.isMenuOpen());
        assertEquals("%31", panels.dockedPaneId());
    }

    @Test
    public void aFinishedPanelsMenuHasNoStop() {
        panels.bind(Collections.singletonList(DEPLOY), "a@x");
        button("%32").performLongClick();
        ViewGroup card = (ViewGroup) ((ViewGroup) panels.floatingLayer()).getChildAt(2);
        assertEquals(2, card.getChildCount());
    }

    @Test
    public void stopNeedsASecondTap() {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        button("%31").performLongClick();
        ViewGroup card = (ViewGroup) ((ViewGroup) panels.floatingLayer()).getChildAt(2);
        card.getChildAt(2).performClick();
        assertTrue(panels.isStopArmed());
        assertTrue(stopped.isEmpty());
        card = (ViewGroup) ((ViewGroup) panels.floatingLayer()).getChildAt(2);
        assertEquals("Stop \u00b7 tap again to confirm", ((TextView) card.getChildAt(2)).getText().toString());
        card.getChildAt(2).performClick();
        assertEquals(Collections.singletonList("%31"), stopped);
        assertFalse(panels.isMenuOpen());
        assertFalse(panels.isStopArmed());
    }

    @Test
    public void stopDisarmsAfterThreeSeconds() {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        button("%31").performLongClick();
        panels.onStopTapped();
        assertTrue(panels.isStopArmed());
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(ChatPanels.STOP_CONFIRM_MS + 100,
            TimeUnit.MILLISECONDS);
        assertFalse(panels.isStopArmed());
        assertTrue(panels.isMenuOpen());
        panels.onStopTapped();
        assertTrue(stopped.isEmpty());
    }

    @Test
    public void theScrimClosesTheMenu() {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        button("%31").performLongClick();
        ((ViewGroup) panels.floatingLayer()).getChildAt(0).performClick();
        assertFalse(panels.isMenuOpen());
    }

    @Test
    public void streamLinesFillTheDockAndStayAtTheBottom() throws Exception {
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.addView(panels.dockView());
        panels.bind(Collections.singletonList(BUILD), "a@x");
        panels.dock("%31");
        panels.onStreamMessage(snapshot(80, true, null));
        measureDock(root);
        LinearLayoutManager lm = (LinearLayoutManager) panels.linesForTest().getLayoutManager();
        assertEquals(80, panels.shownLines());
        assertEquals(79, lm.findLastVisibleItemPosition());

        // More lines: the view follows, and only visible rows are bound
        JSONObject up = new JSONObject();
        up.put("type", "update");
        up.put("count", 90);
        up.put("changes", new JSONArray().put(new JSONArray().put(89).put("\u001b[32mlast\u001b[0m")));
        panels.onStreamMessage(up.toString());
        measureDock(root);
        assertEquals(89, lm.findLastVisibleItemPosition());
        assertTrue(panels.linesForTest().getChildCount() < 40);
    }

    @Test
    public void theDockTitleShowsTheExitStatusFromTheStream() throws Exception {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        panels.dock("%31");
        panels.onStreamMessage(snapshot(3, true, null));
        assertNull(textWith(panels.dockView(), "exit"));
        panels.onStreamMessage("{\"type\":\"status\",\"running\":false,\"exitStatus\":7}");
        assertNotNull(textWith(panels.dockView(), "exit 7"));
    }

    private static TextView textWith(View v, String s) {
        if (v instanceof TextView && v.getVisibility() == View.VISIBLE && ((TextView) v).getText().toString().equals(s)) {
            return (TextView) v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                TextView f = textWith(g.getChildAt(i), s);
                if (f != null) return f;
            }
        }
        return null;
    }

    private static void measureDock(LinearLayout root) {
        root.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST));
        root.layout(0, 0, 1080, root.getMeasuredHeight());
    }

    private static ChatModels.PanelProgress steps(int current, long... times) {
        // times: start, end pairs per step; 0 = none
        java.util.List<ChatModels.PanelProgress.Step> list = new ArrayList<>();
        String[] labels = {"fetch", "build", "test", "deploy"};
        for (int i = 0; i < labels.length; i++) {
            list.add(new ChatModels.PanelProgress.Step(labels[i], times.length > 2 * i ? times[2 * i] : 0,
                times.length > 2 * i + 1 ? times[2 * i + 1] : 0));
        }
        return new ChatModels.PanelProgress(list, current);
    }

    @Test
    public void everyKindHasItsOwnButton() {
        ChatModels.Panel diff = new ChatModels.Panel("%41", "git diff", true, null, "diff", "/s/a.diff", null);
        ChatModels.Panel image = new ChatModels.Panel("%42", "shot.png", true, null, "image", "/s/shot.png", null);
        ChatModels.Panel file = new ChatModels.Panel("%43", "A.java", true, null, "file", "/s/A.java:12", null);
        ChatModels.Panel prog = new ChatModels.Panel("%44", "deploy", true, null, "progress", null,
            steps(2, 100, 110, 110, 125, 125, 0));
        panels.bind(Arrays.asList(BUILD, diff, image, file, prog), "a@x");
        layout();
        assertEquals(5, column().getChildCount());
        assertEquals("Panel git diff, diff", button("%41").getContentDescription());
        assertEquals("Panel shot.png, image", button("%42").getContentDescription());
        assertEquals("Panel A.java, file", button("%43").getContentDescription());
        assertEquals("Panel deploy, 2 of 4 steps", button("%44").getContentDescription());
        // The progress button is a ring with the finished steps, no percentage; no status dot on the others
        ViewGroup progRoot = (ViewGroup) button("%44");
        ChatPanelBodies.ProgressRing ring = (ChatPanelBodies.ProgressRing) progRoot.getChildAt(0);
        assertEquals("2/4", ring.label());
        assertEquals(0.5f, ring.fraction(), 0.001f);
        assertEquals(1, ((ViewGroup) button("%41")).getChildCount());
        assertEquals(2, ((ViewGroup) button("%31")).getChildCount());
    }

    @Test
    public void aProgressPanelDocksWithoutAStreamAndShowsTheSteps() {
        ChatModels.Panel prog = new ChatModels.Panel("%44", "deploy", true, null, "progress", null,
            steps(2, 100, 110, 110, 125, 125, 0));
        panels.bind(Collections.singletonList(prog), "a@x");
        panels.dock("%44");
        assertFalse(panels.hasStream());
        String text = allText(panels.dockView());
        assertTrue(text, text.contains("deploy"));
        assertTrue(text, text.contains("2/4"));
        assertTrue(text, text.contains("Step 3 of 4 \u00b7 test"));
        assertTrue(text, text.contains("fetch"));
        assertFalse(text, text.contains("%"));
        // The next step starts: the same panel, new state
        panels.bind(Collections.singletonList(new ChatModels.Panel("%44", "deploy", true, null, "progress", null,
            steps(3, 100, 110, 110, 125, 125, 140, 140, 0))), "a@x");
        text = allText(panels.dockView());
        assertTrue(text, text.contains("3/4"));
        assertTrue(text, text.contains("Step 4 of 4 \u00b7 deploy"));
    }

    @Test
    public void onlyARunningLogCanBeStopped() {
        panels.bind(Collections.singletonList(new ChatModels.Panel("%41", "git diff", true, null, "diff", "/s/a",
            null)), "a@x");
        assertTrue(button("%41").performLongClick());
        assertNull(findByDescriptionOrText(panels.floatingLayer(), "Stop"));
    }

    private static String allText(View v) {
        StringBuilder sb = new StringBuilder();
        collect(v, sb);
        return sb.toString();
    }

    private static void collect(View v, StringBuilder sb) {
        if (v instanceof TextView) sb.append(((TextView) v).getText()).append('\n');
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), sb);
        }
    }

    private static View findByDescriptionOrText(View v, String text) {
        if (v instanceof TextView && ((TextView) v).getText().toString().startsWith(text)) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View f = findByDescriptionOrText(g.getChildAt(i), text);
                if (f != null) return f;
            }
        }
        return null;
    }
}
