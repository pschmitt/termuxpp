package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.view.ContextThemeWrapper;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import android.widget.ImageView;

import com.termux.R;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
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

/** The chip row, the drawer, switching, Stop's second tap, the keyboard's cap and what a drawer holds open. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h780dp-xxhdpi")
public class ChatPanelsTest {
    private Context c;
    private ChatPanels panels;
    private LinearLayout host;
    private final List<String> stopped = new ArrayList<>();

    static final ChatModels.Panel BUILD = new ChatModels.Panel("%31", "gradle tests+build", true, null);
    static final ChatModels.Panel DEPLOY = new ChatModels.Panel("%32", "deploy fnuc", false, 0);
    static final ChatModels.Panel FAILED = new ChatModels.Panel("%33", "nix flake check", false, 1);
    static final ChatModels.Panel DIFF = new ChatModels.Panel("%41", "git diff", true, null, "diff", "/s/a.diff", null);

    @org.junit.After
    public void letTheClockRun() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(false);
    }

    @Before
    public void setUp() {
        c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_TermuxApp_DayNight_NoActionBar);
        panels = newPanels(() -> null);
        host = new LinearLayout(c);
        host.setOrientation(LinearLayout.VERTICAL);
        host.addView(panels.chipRow(), new LinearLayout.LayoutParams(-1, -2));
        host.addView(panels.drawerView());
        layout();
    }

    private ChatPanels newPanels(ChatPanels.ClientSource source) {
        ChatPanels p = new ChatPanels(c, ContextCompat.getColor(c, R.color.ui_surface),
            ContextCompat.getColor(c, R.color.ui_on_surface), ContextCompat.getColor(c, R.color.ui_on_surface_variant),
            source);
        p.setCloseActionForTest(stopped::add);
        return p;
    }

    private void layout() {
        host.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST));
        host.layout(0, 0, 1080, host.getMeasuredHeight());
    }

    private LinearLayout chips() {
        LinearLayout row = (LinearLayout) panels.chipRow();
        android.widget.HorizontalScrollView scroller = (android.widget.HorizontalScrollView) row.getChildAt(0);
        return (LinearLayout) scroller.getChildAt(0);
    }

    private View chip(String paneId) {
        return chips().findViewWithTag(paneId);
    }

    private static ChatClient deadClient() {
        return new ChatClient("http://127.0.0.1:1", null);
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
    public void noPanelsNoChipRowAndNoSpace() {
        panels.bind(Collections.emptyList(), "a@x");
        layout();
        assertEquals(View.GONE, panels.chipRow().getVisibility());
        assertEquals(View.GONE, panels.drawerView().getVisibility());
        assertEquals(0, host.getMeasuredHeight());
        assertFalse(panels.hasChips());
    }

    @Test
    public void oneChipPerPanelInPanelOrderAndAtLeast44dpHigh() {
        panels.bind(Arrays.asList(DEPLOY, BUILD), "a@x");
        layout();
        assertEquals(View.VISIBLE, panels.chipRow().getVisibility());
        assertEquals(2, chips().getChildCount());
        assertEquals("%32", chips().getChildAt(0).getTag());
        assertEquals("%31", chips().getChildAt(1).getTag());
        float d = c.getResources().getDisplayMetrics().density;
        assertTrue(chip("%31").getMeasuredHeight() >= Math.round(44 * d));
        // Nothing is open yet: no drawer
        assertNull(panels.openPaneId());
        assertEquals(View.GONE, panels.drawerView().getVisibility());
    }

    @Test
    public void aChipHasNoNameAndItsDescriptionNamesTheState() {
        panels.bind(Arrays.asList(BUILD, DEPLOY, FAILED), "a@x");
        assertEquals("Panel gradle tests+build, running", chip("%31").getContentDescription());
        assertEquals("Panel deploy fnuc, exit 0", chip("%32").getContentDescription());
        assertEquals("Panel nix flake check, exit 1", chip("%33").getContentDescription());
        // Compact: no text at all on an icon chip, and the touch target is at least 44dp wide
        layout();
        assertEquals("", allText(chip("%31")));
        float d = c.getResources().getDisplayMetrics().density;
        assertTrue(chip("%31").getMeasuredWidth() >= Math.round(44 * d));
        panels.bind(Collections.singletonList(DIFF), "a@x");
        layout();
        assertEquals("", allText(chip("%41")));
        assertTrue(chip("%41").getMeasuredWidth() >= Math.round(44 * d));
    }

    @Test
    public void theChipRowListenerHearsWhenTheRowAppearsAndGoes() {
        int[] calls = {0};
        panels.setChipRowListener(() -> calls[0]++);
        panels.bind(Collections.singletonList(BUILD), "a@x");
        assertEquals(1, calls[0]);
        panels.bind(Arrays.asList(BUILD, DEPLOY), "a@x");
        assertEquals("no change of visibility", 1, calls[0]);
        panels.bind(Collections.emptyList(), "a@x");
        assertEquals(2, calls[0]);
    }

    @Test
    public void aLogChipHasAStatusDotAmberGreenRed() {
        panels.bind(Arrays.asList(BUILD, DEPLOY, FAILED), "a@x");
        assertEquals(0xFFE0A43A, dotColor(chip("%31")));
        assertEquals(0xFF2E7D3A, dotColor(chip("%32")));
        assertEquals(0xFFE5534B, dotColor(chip("%33")));
        // A diff chip has no dot
        panels.bind(Collections.singletonList(DIFF), "a@x");
        assertEquals(0, dotColor(chip("%41")));
    }

    /** What ViewRootImpl does when the activity's window is shown or hidden (the app stops or starts). */
    private static void setWindowVisibility(View view, int visibility) {
        try {
            java.lang.reflect.Field info = View.class.getDeclaredField("mAttachInfo");
            info.setAccessible(true);
            Object attach = info.get(view);
            java.lang.reflect.Field vis = attach.getClass().getDeclaredField("mWindowVisibility");
            vis.setAccessible(true);
            vis.setInt(attach, visibility);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        view.dispatchWindowVisibilityChanged(visibility);
    }

    private static boolean dotPulsing(View chip) {
        ViewGroup body = (ViewGroup) ((ViewGroup) chip).getChildAt(0);
        View last = body.getChildAt(body.getChildCount() - 1);
        try {
            java.lang.reflect.Method m = last.getClass().getDeclaredMethod("isPulsing");
            m.setAccessible(true);
            return (Boolean) m.invoke(last);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void aRunningChipsDotPulsesOnlyWhileItsWindowIsVisible() {
        android.app.Activity activity = org.robolectric.Robolectric.buildActivity(android.app.Activity.class)
            .setup().visible().get();
        panels.bind(Arrays.asList(BUILD, DEPLOY), "a@x");
        // Not attached to a window: no animator
        assertFalse(dotPulsing(chip("%31")));
        activity.setContentView(host);
        layout();
        assertTrue("running, attached, shown and visible", dotPulsing(chip("%31")));
        assertFalse("a finished command never pulses", dotPulsing(chip("%32")));

        // The app goes to the background: the window is not visible
        setWindowVisibility(host, View.GONE);
        assertFalse(dotPulsing(chip("%31")));
        setWindowVisibility(host, View.VISIBLE);
        assertTrue(dotPulsing(chip("%31")));

        // Hidden by an ancestor
        panels.chipRow().setVisibility(View.GONE);
        assertFalse(dotPulsing(chip("%31")));
        panels.chipRow().setVisibility(View.VISIBLE);
        assertTrue(dotPulsing(chip("%31")));
    }

    private static int dotColor(View chip) {
        ViewGroup body = (ViewGroup) ((ViewGroup) chip).getChildAt(0);
        View last = body.getChildAt(body.getChildCount() - 1);
        if (last instanceof ImageView || last instanceof TextView) return 0;
        try {
            java.lang.reflect.Method m = last.getClass().getDeclaredMethod("color");
            m.setAccessible(true);
            return (Integer) m.invoke(last);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void aFinishedLogKeepsItsExitStatusChip() {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        panels.bind(Collections.singletonList(new ChatModels.Panel("%31", "gradle tests+build", false, 1)), "a@x");
        assertEquals("Panel gradle tests+build, exit 1", chip("%31").getContentDescription());
        assertEquals(0xFFE5534B, dotColor(chip("%31")));
    }

    @Test
    public void everyKindHasItsChipAndAProgressChipShowsItsCountInsteadOfAnIcon() {
        ChatModels.Panel image = new ChatModels.Panel("%42", "shot.png", true, null, "image", "/s/shot.png", null);
        ChatModels.Panel file = new ChatModels.Panel("%43", "A.java", true, null, "file", "/s/A.java:12", null);
        ChatModels.Panel prog = new ChatModels.Panel("%44", "Deploy", true, null, "progress", null,
            steps(3, 100, 110, 110, 125, 125, 140, 140, 0));
        panels.bind(Arrays.asList(BUILD, DIFF, image, file, prog), "a@x");
        assertEquals(5, chips().getChildCount());
        assertEquals("Panel git diff, diff", chip("%41").getContentDescription());
        assertEquals("Panel shot.png, image", chip("%42").getContentDescription());
        assertEquals("Panel A.java, file", chip("%43").getContentDescription());
        assertEquals("Progress Deploy, step 3 of 4", chip("%44").getContentDescription());
        ViewGroup progBody = (ViewGroup) ((ViewGroup) chip("%44")).getChildAt(0);
        assertEquals("3/4", ((TextView) progBody.getChildAt(0)).getText().toString());
        assertFalse(allText(chip("%44")).contains("%"));
        assertTrue(progBody.getChildAt(0) instanceof TextView);
        // The others lead with an icon
        assertTrue(((ViewGroup) ((ViewGroup) chip("%41")).getChildAt(0)).getChildAt(0) instanceof ImageView);
        assertTrue(chip("%41").isClickable());
    }

    @Test
    public void aTapOpensTheDrawerAndTheOpenChipIsSelected() {
        panels.bind(Arrays.asList(DEPLOY, BUILD), "a@x");
        chip("%31").performClick();
        layout();
        assertEquals("%31", panels.openPaneId());
        assertEquals(View.VISIBLE, panels.drawerView().getVisibility());
        assertTrue(chip("%31").isSelected());
        assertFalse(chip("%32").isSelected());
        // Its tab in the drawer's row has the name, the other one is an icon
        assertTrue(panels.tabForTest("%31").isSelected());
        assertEquals("gradle tests+build", allText(panels.tabForTest("%31")).trim());
        assertEquals("", allText(panels.tabForTest("%32")));
        assertTrue(panels.drawerHeightPx() > 0);
    }

    @Test
    public void tappingTheOpenChipAgainClosesIt() {
        panels.bind(Arrays.asList(DEPLOY, BUILD), "a@x");
        chip("%31").performClick();
        chip("%31").performClick();
        assertNull(panels.openPaneId());
        assertEquals(View.GONE, panels.drawerView().getVisibility());
        assertFalse(chip("%31").isSelected());
    }

    @Test
    public void tappingTheOpenTabClosesTheDrawerAndAnotherTabSwitches() {
        panels.bind(Arrays.asList(DEPLOY, BUILD), "a@x");
        chip("%32").performClick();
        panels.tabForTest("%31").performClick();
        assertEquals("%31", panels.openPaneId());
        panels.tabForTest("%31").performClick();
        assertNull(panels.openPaneId());
        assertEquals(View.GONE, panels.drawerView().getVisibility());
    }

    @Test
    public void aTabIsClosedLikeAChip() {
        panels.bind(Arrays.asList(DIFF, DEPLOY), "a@x");
        panels.open("%41");
        panels.tabForTest("%32").performLongClick();
        assertEquals("Remove panel deploy fnuc, tap again to confirm", panels.tabForTest("%32").getContentDescription());
        panels.tabForTest("%32").performClick();
        assertEquals(Collections.singletonList("%32"), stopped);
        settle();
        assertNull(panels.tabForTest("%32"));
        assertEquals("the open one stays", "%41", panels.openPaneId());
    }

    @Test
    public void onlyOnePanelIsOpenAndAChipSwitchesTheBody() {
        ChatModels.Panel prog = new ChatModels.Panel("%44", "Deploy", true, null, "progress", null,
            steps(2, 100, 110, 110, 125, 125, 0));
        panels.bind(Arrays.asList(BUILD, prog), "a@x");
        chip("%31").performClick();
        assertEquals("%31", panels.openPaneId());
        chip("%44").performClick();
        assertEquals("%44", panels.openPaneId());
        assertTrue(chip("%44").isSelected());
        assertFalse(chip("%31").isSelected());
        String text = allText(panels.drawerView());
        assertTrue(text, text.contains("Step 3 of 4 \u00b7 test"));
        chip("%31").performClick();
        assertEquals("%31", panels.openPaneId());
        assertFalse(allText(panels.drawerView()).contains("Step 3 of 4"));
    }

    @Test
    public void aPanelThatLeavesTheSessionClosesItsDrawer() {
        panels.bind(Arrays.asList(DEPLOY, BUILD), "a@x");
        panels.open("%31");
        panels.bind(Collections.singletonList(DEPLOY), "a@x");
        assertNull(panels.openPaneId());
        assertEquals(View.GONE, panels.drawerView().getVisibility());
        assertEquals(1, chips().getChildCount());
        panels.bind(Collections.emptyList(), "a@x");
        assertEquals(0, chips().getChildCount());
        assertEquals(View.GONE, panels.chipRow().getVisibility());
    }

    @Test
    public void anotherConversationClearsTheChipsAndClosesTheDrawer() {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        panels.open("%31");
        panels.bind(Collections.emptyList(), "b@x");
        layout();
        assertNull(panels.openPaneId());
        assertEquals(0, chips().getChildCount());
        assertEquals(View.GONE, panels.chipRow().getVisibility());
        assertEquals(View.GONE, panels.drawerView().getVisibility());
        // And a conversation that has panels rebinds its own
        panels.bind(Arrays.asList(DEPLOY, FAILED), "c@x");
        assertEquals(2, chips().getChildCount());
        assertNull(panels.openPaneId());
    }

    @Test
    public void onlyAnOpenLogDrawerHoldsAStream() {
        ChatClient client = deadClient();
        panels = newPanels(() -> client);
        panels.bind(Arrays.asList(BUILD, DIFF, DEPLOY), "a@x");
        // Chips alone hold nothing
        assertFalse(panels.hasStream());
        panels.open("%31");
        assertTrue(panels.hasStream());
        // Another panel's drawer: the log's stream is closed, a diff holds none
        panels.open("%41");
        assertFalse(panels.hasStream());
        panels.open("%31");
        assertTrue(panels.hasStream());
        panels.close();
        assertFalse(panels.hasStream());
        // A drawer that is open but whose chat is hidden holds none either
        panels.open("%31");
        panels.setHostVisible(false);
        assertFalse(panels.hasStream());
        assertEquals("%31", panels.openPaneId());
        panels.setHostVisible(true);
        assertTrue(panels.hasStream());
        // Leaving the conversation closes it
        panels.bind(Collections.emptyList(), "b@x");
        assertFalse(panels.hasStream());
    }

    @Test
    public void streamLinesFillTheDrawerAndStayAtTheBottom() throws Exception {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        panels.open("%31");
        panels.onStreamMessage(snapshot(80, true, null));
        layout();
        LinearLayoutManager lm = (LinearLayoutManager) panels.linesForTest().getLayoutManager();
        assertEquals(80, panels.shownLines());
        assertEquals(79, lm.findLastVisibleItemPosition());

        // More lines: the view follows, and only visible rows are bound
        JSONObject up = new JSONObject();
        up.put("type", "update");
        up.put("count", 90);
        up.put("changes", new JSONArray().put(new JSONArray().put(89).put("\u001b[32mlast\u001b[0m")));
        panels.onStreamMessage(up.toString());
        layout();
        assertEquals(89, lm.findLastVisibleItemPosition());
        assertTrue(panels.linesForTest().getChildCount() < 40);
    }

    @Test
    public void theDrawerBarShowsTheExitStatusFromTheStream() throws Exception {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        panels.open("%31");
        panels.onStreamMessage(snapshot(3, true, null));
        assertNull(textWith(panels.drawerView(), "exit"));
        panels.onStreamMessage("{\"type\":\"status\",\"running\":false,\"exitStatus\":7}");
        assertNotNull(textWith(panels.drawerView(), "exit 7"));
    }

    @Test
    public void aProgressDrawerNeedsNoStreamAndFollowsTheSession() {
        ChatModels.Panel prog = new ChatModels.Panel("%44", "deploy", true, null, "progress", null,
            steps(2, 100, 110, 110, 125, 125, 0));
        panels.bind(Collections.singletonList(prog), "a@x");
        panels.open("%44");
        assertFalse(panels.hasStream());
        String text = allText(panels.drawerView());
        assertTrue(text, text.contains("2/4"));
        assertTrue(text, text.contains("Step 3 of 4 \u00b7 test"));
        assertFalse(text, text.contains("%"));
        panels.bind(Collections.singletonList(new ChatModels.Panel("%44", "deploy", true, null, "progress", null,
            steps(3, 100, 110, 110, 125, 125, 140, 140, 0))), "a@x");
        text = allText(panels.drawerView());
        assertTrue(text, text.contains("3/4"));
        assertTrue(text, text.contains("Step 4 of 4 \u00b7 deploy"));
        assertEquals("3/4", ((TextView) ((ViewGroup) ((ViewGroup) chip("%44")).getChildAt(0)).getChildAt(0))
            .getText().toString());
    }

    @Test
    public void aLongPressArmsCloseAndTheSecondTapClosesThePane() {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        assertTrue(chip("%31").performLongClick());
        assertTrue(panels.isStopArmed());
        assertTrue(stopped.isEmpty());
        assertEquals("Remove panel gradle tests+build, tap again to confirm", chip("%31").getContentDescription());
        chip("%31").performClick();
        assertEquals(Collections.singletonList("%31"), stopped);
        assertFalse(panels.isStopArmed());
        // It did not open the drawer
        assertNull(panels.openPaneId());
    }

    @Test
    public void aRunningLogIsStoppedOnTheSecondTapAndKeepsItsOutput() throws Exception {
        List<String> interrupted = new ArrayList<>();
        panels.setStopActionForTest(interrupted::add);
        panels.bind(Collections.singletonList(BUILD), "a@x");
        panels.open("%31");
        panels.onStreamMessage(snapshot(3, true, null));
        View end = panels.endForTest();
        assertEquals("Stop the command", end.getContentDescription());
        end.performClick();
        assertEquals("Stop the command, tap again to confirm", end.getContentDescription());
        assertTrue(interrupted.isEmpty());
        end.performClick();
        assertEquals(Collections.singletonList("%31"), interrupted);
        assertTrue("the pane stays", stopped.isEmpty());

        panels.onStreamMessage("{\"type\":\"status\",\"running\":false,\"exitStatus\":130}");
        assertEquals("%31", panels.openPaneId());
        assertEquals("Remove the panel", end.getContentDescription());
        assertFalse("a tap meant for Stop does not remove", end.isEnabled());
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(ChatPanels.END_TURNED_MS + 100,
            TimeUnit.MILLISECONDS);
        assertTrue(end.isEnabled());
        end.performClick();
        assertEquals(Collections.singletonList("%31"), stopped);
        settle();
        assertNull(panels.openPaneId());
    }

    @Test
    public void anArmedStopIsForgottenAfterAWhileAndWithAnotherPanel() {
        List<String> interrupted = new ArrayList<>();
        panels.setStopActionForTest(interrupted::add);
        panels.bind(Arrays.asList(BUILD, DIFF), "a@x");
        panels.open("%31");
        View end = panels.endForTest();
        end.performClick();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(ChatPanels.STOP_CONFIRM_MS + 100,
            TimeUnit.MILLISECONDS);
        assertEquals("Stop the command", end.getContentDescription());
        end.performClick();
        panels.open("%41");
        assertEquals("Remove the panel", end.getContentDescription());
        assertTrue("another panel's Remove works at once", end.isEnabled());
        panels.open("%31");
        assertEquals("Stop the command", end.getContentDescription());
        assertTrue(interrupted.isEmpty());
    }

    @Test
    public void theXOnlyHidesThePanel() {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        panels.open("%31");
        findByDescription(panels.drawerView(), "Hide the panel").performClick();
        settle();
        assertNull(panels.openPaneId());
        assertTrue(stopped.isEmpty());
        assertNotNull(chip("%31"));
    }

    @Test
    public void stopDisarmsAfterThreeSeconds() {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        chip("%31").performLongClick();
        assertTrue(panels.isStopArmed());
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(ChatPanels.STOP_CONFIRM_MS + 100,
            TimeUnit.MILLISECONDS);
        assertFalse(panels.isStopArmed());
        assertEquals("Panel gradle tests+build, running", chip("%31").getContentDescription());
        chip("%31").performClick();
        assertTrue(stopped.isEmpty());
        assertEquals("%31", panels.openPaneId());
    }

    @Test
    public void anyPanelCanBeClosedAndAnOpenDrawerGoesWithIt() {
        panels.bind(Arrays.asList(DIFF, DEPLOY), "a@x");
        chip("%41").performClick();
        assertEquals("%41", panels.openPaneId());
        assertTrue(chip("%41").performLongClick());
        assertTrue(panels.isStopArmed());
        chip("%41").performClick();
        // The daemon is told at once; the chip and the drawer animate away
        assertEquals(Collections.singletonList("%41"), stopped);
        settle();
        assertNull(panels.openPaneId());
        assertNull(chip("%41"));
        assertTrue(chip("%32").performLongClick());
    }

    @Test
    public void aClosedChipStaysOutUntilTheDaemonDropsItAndComesBackWhenTheCloseFails() {
        panels.bind(Arrays.asList(DIFF, DEPLOY), "a@x");
        chip("%41").performLongClick();
        chip("%41").performClick();
        settle();
        // An update that still lists the pane does not bring the chip back
        panels.bind(Arrays.asList(DIFF, DEPLOY), "a@x");
        assertNull(chip("%41"));
        assertNotNull(chip("%32"));
        // A refused close does
        panels.closeFailed("%41");
        assertNotNull(chip("%41"));
    }

    @Test
    public void closingTheLastChipFoldsTheRowAway() {
        panels.bind(Collections.singletonList(DIFF), "a@x");
        chip("%41").performLongClick();
        chip("%41").performClick();
        settle();
        assertEquals(View.GONE, panels.chipRow().getVisibility());
        panels.bind(Collections.emptyList(), "a@x");
        assertEquals(View.GONE, panels.chipRow().getVisibility());
    }

    private static void settle() {
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
    }

    @Test
    public void theDrawerHasADefaultHeightAndIsCappedByTheOverlay() {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        float d = c.getResources().getDisplayMetrics().density;
        panels.setOverlayHeightPx(Math.round(780 * d));
        panels.open("%31");
        assertEquals(Math.round(250 * d), panels.drawerHeightPx());
        // The keyboard halves the overlay: the drawer shrinks, the input row stays on screen
        panels.setOverlayHeightPx(Math.round(380 * d));
        int shrunk = panels.drawerHeightPx();
        assertTrue(shrunk > 0 && shrunk <= Math.round(380 * d - 180 * d) && shrunk < Math.round(250 * d));
        assertTrue(shrunk >= Math.round(72 * d));
        assertEquals(View.VISIBLE, panels.drawerView().getVisibility());
        // The keyboard leaves hardly any room: hidden, but the panel stays open and selected
        panels.setOverlayHeightPx(Math.round(240 * d));
        assertEquals(View.GONE, panels.drawerView().getVisibility());
        assertEquals("%31", panels.openPaneId());
        assertTrue(chip("%31").isSelected());
        // The keyboard goes: back to the default
        panels.setOverlayHeightPx(Math.round(780 * d));
        assertEquals(View.VISIBLE, panels.drawerView().getVisibility());
        assertEquals(Math.round(250 * d), panels.drawerHeightPx());
    }

    @Test
    public void theHandleResizesWithinTheLimits() {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        float d = c.getResources().getDisplayMetrics().density;
        panels.setOverlayHeightPx(Math.round(780 * d));
        panels.open("%31");
        layout();
        View bar = panels.barForTest();
        // The row is at the top edge, which follows the finger: down is smaller, up is taller
        assertTrue(topIn(bar, panels.drawerView()) < Math.round(4 * d));
        drag(bar, 150 * d);
        assertEquals("%31", panels.openPaneId());
        assertEquals(Math.round(120 * d), panels.drawerHeightPx());
        layout();
        drag(bar, -4000f);
        assertEquals(Math.round(600 * d), panels.drawerHeightPx());
    }

    private static int topIn(View v, View ancestor) {
        int y = 0;
        for (View x = v; x != ancestor; x = (View) x.getParent()) y += x.getTop();
        return y;
    }

    @Test
    public void maximizeFillsTheChatAndRestoreGoesBack() {
        panels.bind(Arrays.asList(BUILD, DEPLOY), "a@x");
        float d = c.getResources().getDisplayMetrics().density;
        panels.setOverlayHeightPx(Math.round(780 * d));
        panels.open("%31");
        layout();
        View button = findByDescription(panels.drawerView(), "Maximize the panel");
        assertTrue(button.getWidth() >= Math.round(44 * d) && button.getHeight() >= Math.round(44 * d));
        button.performClick();
        assertEquals(Math.round(640 * d), panels.drawerHeightPx());
        assertEquals("Restore the panel's size", button.getContentDescription());
        // The keyboard still shrinks it, and another panel keeps it maximized
        panels.setOverlayHeightPx(Math.round(400 * d));
        assertEquals(Math.round(260 * d), panels.drawerHeightPx());
        panels.setOverlayHeightPx(Math.round(780 * d));
        panels.open("%32");
        assertEquals(Math.round(640 * d), panels.drawerHeightPx());
        button.performClick();
        assertEquals(Math.round(250 * d), panels.drawerHeightPx());
        // Closing forgets it
        button.performClick();
        panels.close();
        panels.open("%31");
        assertEquals(Math.round(250 * d), panels.drawerHeightPx());
        // Dragging a maximized drawer sets its height
        button.performClick();
        layout();
        drag(panels.barForTest(), 180 * d);
        int slop = android.view.ViewConfiguration.get(c).getScaledTouchSlop();
        assertEquals(Math.round(460 * d) + slop, panels.drawerHeightPx(), 2);
        assertEquals("Maximize the panel", button.getContentDescription());
    }

    /** A slow drag by {@code dy} px that stands still before the finger lifts. */
    private void drag(View handle, float dy) {
        send(handle, 0, dy, 600);
    }

    /** A quick swipe by ({@code dx}, {@code dy}) px. */
    private void swipe(View handle, float dx, float dy) {
        send(handle, dx, dy, 0);
    }

    private void send(View handle, float dx, float dy, long rest) {
        long t = android.os.SystemClock.uptimeMillis();
        float x = 60f;
        float y = 30f;
        at(handle, t, 0, MotionEvent.ACTION_DOWN, x, y);
        for (int i = 1; i <= 5; i++) at(handle, t, i * 16L, MotionEvent.ACTION_MOVE, x + dx * i / 5, y + dy * i / 5);
        if (rest > 0) {
            at(handle, t, 80 + rest, MotionEvent.ACTION_MOVE, x + dx, y + dy);
            at(handle, t, 100 + rest, MotionEvent.ACTION_MOVE, x + dx, y + dy);
        }
        at(handle, t, 101 + rest, MotionEvent.ACTION_UP, x + dx, y + dy);
    }

    private static void at(View v, long down, long after, int action, float x, float y) {
        MotionEvent e = MotionEvent.obtain(down, down + after, action, x, y, 0);
        v.dispatchTouchEvent(e);
        e.recycle();
    }

    // ---- The layouts, in the chat

    private ChatHeader header;
    private ChatComposerBar composerBar;
    private LinearLayout composer;
    private ChatOverlayLayout chat;
    private FrameLayout messages;
    private ChatPanelPlace place;

    /** The chat around {@link #panels}: header, messages, composer. */
    private void chat(ChatPanels.Layout layout) {
        host.removeAllViews();
        int surface = ContextCompat.getColor(c, R.color.ui_surface);
        chat = new ChatOverlayLayout(c);
        header = new ChatHeader(c, surface, 0xFF5E81AC, new ChatHeader.Listener() {
            @Override public void onMenu() { }
            @Override public void onDetails() { }
            @Override public void onTerminal() { }
        });
        chat.addView(header.view(), new LinearLayout.LayoutParams(-1, -2));
        messages = new FrameLayout(c);
        chat.addView(messages, new LinearLayout.LayoutParams(-1, 0, 1f));
        composerBar = new ChatComposerBar(c, surface, ContextCompat.getColor(c, R.color.ui_on_surface),
            ContextCompat.getColor(c, R.color.ui_on_surface_variant), new ChatComposerBar.Listener() {
                @Override public void onAttach() { }
                @Override public void onVoice() { }
                @Override public void onSend() { }
                @Override public void onStop() { }
            });
        composer = new LinearLayout(c);
        composer.addView(composerBar.pill, new LinearLayout.LayoutParams(-1, -2));
        chat.addView(composer, new LinearLayout.LayoutParams(-1, -2));
        panels.setChipRowListener(composerBar.runRow::refreshVisibility);
        place = new ChatPanelPlace(chat, header, messages, composer, composerBar, panels);
        place.setLayout(layout);
        panels.bind(Arrays.asList(DEPLOY, BUILD), "a@x");
        layoutChat();
    }

    private void layoutChat() {
        float d = c.getResources().getDisplayMetrics().density;
        int h = Math.round(780 * d);
        panels.setOverlayHeightPx(h);
        for (int i = 0; i < 2; i++) {
            chat.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
            chat.layout(0, 0, 1080, h);
        }
    }

    @Test
    public void inEveryLayoutTheDrawerRunsEdgeToEdgeAndASwipeToItsEdgeClosesIt() throws Exception {
        for (ChatPanels.Layout l : ChatPanels.Layout.values()) {
            // It lies over the chat: see the tests of the sheet
            if (l == ChatPanels.Layout.SHEET) continue;
            setUp();
            chat(l);
            assertEquals(l.name(), View.VISIBLE, composerBar.runRow.getVisibility());
            panels.open("%31");
            panels.onStreamMessage(snapshot(80, true, null));
            layoutChat();
            View drawer = panels.drawerView();
            assertEquals(l.name(), 1080, drawer.getWidth());
            boolean top = l == ChatPanels.Layout.TOP;
            assertEquals(l.name(), top ? header.view().getBottom() : messages.getBottom(), drawer.getTop());
            if (!top) {
                int bottom = l == ChatPanels.Layout.READING ? chat.getHeight() : composer.getTop();
                assertEquals(l.name(), bottom, drawer.getBottom());
            }
            // Nothing runs over the edge of the screen, also maximized
            panels.maximizeForTest();
            layoutChat();
            assertTrue(l.name(), messages.getHeight() >= 0 && composer.getBottom() <= chat.getHeight());
            assertEquals(l.name(), top ? View.VISIBLE : View.GONE, composerBar.runRow.getVisibility());

            float d = c.getResources().getDisplayMetrics().density;
            View handle = top ? findByDescription(drawer, "Resize the panel") : panels.barForTest();
            swipe(handle, 0, (top ? -90 : 90) * d);
            settle();
            assertNull(l.name(), panels.openPaneId());
            assertEquals(l.name(), View.GONE, drawer.getVisibility());
            assertEquals(l.name(), View.VISIBLE, composerBar.runRow.getVisibility());
            assertEquals(l.name(), View.VISIBLE, composer.getVisibility());
            // The swipe is no resize: the next one opens at the height it had
            panels.open("%31");
            assertEquals(l.name(), Math.round(250 * d), panels.drawerHeightPx());
        }
    }

    @Test
    public void aSwipeAwayFromTheEdgeOrATapWithAWobbleDoesNotClose() throws Exception {
        chat(ChatPanels.Layout.TABS);
        panels.open("%31");
        layoutChat();
        swipe(panels.barForTest(), 0, -200f);
        settle();
        assertEquals("%31", panels.openPaneId());
        swipe(panels.barForTest(), 0, 6f);
        settle();
        // Where the finger was is the first tab, of the other panel
        assertNotNull(panels.openPaneId());
    }

    // ---- The bottom sheet

    private static final int SHEET_HALF_DP = 429;
    private static final int SHEET_FULL_DP = 724;

    @Test
    public void theSheetLiesOverTheChatWhichStaysAsItIs() throws Exception {
        assertEquals(ChatPanels.Layout.SHEET, ChatPanels.Layout.of("nonsense"));
        chat(ChatPanels.Layout.SHEET);
        float d = c.getResources().getDisplayMetrics().density;
        View layer = (View) panels.drawerView().getParent();
        assertEquals(View.GONE, layer.getVisibility());
        int composerTop = composer.getTop();
        int messagesHeight = messages.getHeight();
        composerBar.input.requestFocus();

        panels.open("%31");
        panels.onStreamMessage(snapshot(80, true, null));
        layoutChat();
        assertEquals(View.VISIBLE, layer.getVisibility());
        assertEquals(0, layer.getTop());
        assertEquals(chat.getHeight(), layer.getHeight());
        assertEquals(1080, panels.drawerView().getWidth());
        assertEquals(chat.getHeight(), panels.drawerView().getBottom());
        assertEquals(Math.round(SHEET_HALF_DP * d), panels.drawerHeightPx(), 1f);
        assertEquals(composerTop, composer.getTop());
        assertEquals(messagesHeight, messages.getHeight());
        assertEquals(View.VISIBLE, composerBar.runRow.getVisibility());
        assertFalse(composerBar.input.hasFocus());
        // Swiped away, not pressed away: only Stop is a button
        assertEquals(View.GONE, findByDescription(panels.drawerView(), "Maximize the panel").getVisibility());
        assertEquals(View.GONE, findByDescription(panels.drawerView(), "Hide the panel").getVisibility());
        assertNotNull(findByDescription(panels.drawerView(), "Stop the command"));

        // Its tabs switch, the open one stays
        panels.tabForTest("%31").performClick();
        assertEquals("%31", panels.openPaneId());
        panels.tabForTest("%32").performClick();
        assertEquals("%32", panels.openPaneId());

        // A tap beside it
        findByDescription(layer, "Hide the panel").performClick();
        settle();
        assertNull(panels.openPaneId());
        assertEquals(View.GONE, layer.getVisibility());
        assertFalse(panels.hideSheet());
    }

    @Test
    public void theSheetGoesToFullHeightAndBackAndAway() {
        float d = onScreen(ChatPanels.Layout.SHEET);
        int half = Math.round(SHEET_HALF_DP * d);
        int full = Math.round(SHEET_FULL_DP * d);
        panels.open("%31");
        after(700);
        assertEquals(half, panels.drawerHeightPx(), 1f);

        slowly(panels.barForTest(), -200 * d);
        assertTrue(panels.maximizedForTest());
        assertEquals(full, panels.drawerHeightPx(), 1f);
        slowly(panels.barForTest(), 200 * d);
        assertFalse(panels.maximizedForTest());
        assertEquals(half, panels.drawerHeightPx(), 1f);
        // A short one springs back
        slowly(panels.barForTest(), 60 * d);
        assertEquals("%31", panels.openPaneId());
        assertEquals(half, panels.drawerHeightPx(), 1f);
        slowly(panels.barForTest(), 260 * d);
        assertNull(panels.openPaneId());

        // The next one opens at half height
        panels.open("%32");
        after(700);
        assertEquals(half, panels.drawerHeightPx(), 1f);
        swipe(panels.barForTest(), 0, 90 * d);
        after(700);
        assertNull(panels.openPaneId());

        panels.open("%31");
        after(700);
        assertTrue("Back, or a question behind it", panels.hideSheet());
        assertFalse("already on its way", panels.hideSheet());
        after(700);
        assertNull(panels.openPaneId());
    }

    @Test
    public void aSwipeUpOnTheStatusRowPullsTheSheetOut() {
        float d = onScreen(ChatPanels.Layout.SHEET);
        swipe(composerBar.runRow, 0, -90 * d);
        after(700);
        assertEquals("%31", panels.openPaneId());
        assertEquals(SHEET_HALF_DP * d, panels.drawerHeightPx(), 1f);
    }

    /** A drag that stands still before it lifts. */
    private void slowly(View v, float dy) {
        send(v, 0, dy, 700);
        after(700);
    }

    // ---- Motion

    /** The chat on the screen: here the drawer slides. */
    private float onScreen(ChatPanels.Layout l) {
        chat(l);
        Activity a = Robolectric.buildActivity(Activity.class).setup().get();
        a.setContentView(chat, new ViewGroup.LayoutParams(1080, -1));
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue(chat.isAttachedToWindow());
        // Frame by frame with the clock, not all at once
        org.robolectric.shadows.ShadowChoreographer.setPaused(true);
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
        layoutChat();
        return c.getResources().getDisplayMetrics().density;
    }

    private void after(long ms) {
        for (long t = 0; t < ms; t += 16) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16));
        }
        layoutChat();
    }

    @Test
    public void aTapSlidesTheDrawerOutAndAwayAndEverythingAroundItFollows() {
        float d = onScreen(ChatPanels.Layout.TABS);
        int full = Math.round(250 * d);
        chip("%31").performClick();
        after(60);
        int early = panels.drawerHeightPx();
        assertTrue("on its way: " + early, early > 0 && early < full);
        assertEquals("the status row is still there", View.VISIBLE, composerBar.runRow.getVisibility());
        assertTrue(composerBar.runRow.getAlpha() < 1f);
        assertEquals(panels.drawerView().getBottom(), composer.getTop());
        after(600);
        assertEquals(full, panels.drawerHeightPx());
        assertEquals(View.GONE, composerBar.runRow.getVisibility());

        panels.tabForTest("%31").performClick();
        after(60);
        int late = panels.drawerHeightPx();
        assertTrue("on its way: " + late, late > 0 && late < full);
        assertEquals(View.VISIBLE, composerBar.runRow.getVisibility());
        after(600);
        assertNull(panels.openPaneId());
        assertEquals(1f, composerBar.runRow.getAlpha(), 0f);
        assertEquals(0, composerBar.runRow.getTop());
    }

    @Test
    public void aTapOnThePanelThatIsClosingBringsItBack() {
        float d = onScreen(ChatPanels.Layout.TABS);
        panels.open("%31");
        after(600);
        panels.close();
        after(60);
        panels.onChipTapped("%31");
        after(600);
        assertEquals("%31", panels.openPaneId());
        assertEquals(Math.round(250 * d), panels.drawerHeightPx());
    }

    /** A quick swipe up anywhere on the row: the last panel in it comes out. */
    private void swipeUpOpens(ChatPanels.Layout l) {
        float d = onScreen(l);
        swipe(composerBar.runRow, 0, -90 * d);
        after(700);
        assertEquals("%31", panels.openPaneId());
        assertEquals(Math.round(250 * d), panels.drawerHeightPx());
        panels.close();
        after(700);
        assertNull(panels.openPaneId());
        assertEquals(View.VISIBLE, composer.getVisibility());
        // The one that was open last comes back
        panels.open("%32");
        after(700);
        panels.close();
        after(700);
        swipe(composerBar.runRow, 0, -90 * d);
        after(700);
        assertEquals("%32", panels.openPaneId());
    }

    @Test
    public void aSwipeUpOnTheStatusRowOpensThePanelWithTabs() {
        swipeUpOpens(ChatPanels.Layout.TABS);
    }

    @Test
    public void aSwipeUpOnTheStatusRowOpensThePanelWithThePill() {
        swipeUpOpens(ChatPanels.Layout.FLOATING);
    }

    @Test
    public void aSwipeUpOnTheStatusRowOpensThePanelForReading() {
        swipeUpOpens(ChatPanels.Layout.READING);
    }

    @Test
    public void aSwipeUpOnTheStatusRowOpensThePanelAtTheTop() {
        swipeUpOpens(ChatPanels.Layout.TOP);
    }

    @Test
    public void theDrawerFollowsTheFingerAndAShortPullGoesBack() {
        float d = onScreen(ChatPanels.Layout.TABS);
        View row = composerBar.runRow;
        long t = android.os.SystemClock.uptimeMillis();
        at(row, t, 0, MotionEvent.ACTION_DOWN, 60, 30);
        at(row, t, 20, MotionEvent.ACTION_MOVE, 60, 30 - 20 * d);
        at(row, t, 40, MotionEvent.ACTION_MOVE, 60, 30 - 80 * d);
        int slop = android.view.ViewConfiguration.get(c).getScaledTouchSlop();
        assertEquals(80 * d - slop, panels.drawerHeightPx(), 2f);
        at(row, t, 700, MotionEvent.ACTION_MOVE, 60, 30 - 60 * d);
        at(row, t, 740, MotionEvent.ACTION_MOVE, 60, 30 - 60 * d);
        assertEquals(60 * d - slop, panels.drawerHeightPx(), 2f);
        at(row, t, 760, MotionEvent.ACTION_UP, 60, 30 - 60 * d);
        after(700);
        assertNull(panels.openPaneId());
    }

    @Test
    public void atTheTopASwipeDownOnTheHeaderPullsThePanelOut() {
        float d = onScreen(ChatPanels.Layout.TOP);
        swipe(((ViewGroup) header.view()).getChildAt(0), 0, 90 * d);
        after(700);
        assertEquals("%31", panels.openPaneId());
    }

    @Test
    public void whileReadingTheInputSlidesAwayAndBack() {
        onScreen(ChatPanels.Layout.READING);
        panels.open("%31");
        after(60);
        assertEquals(View.VISIBLE, composer.getVisibility());
        after(700);
        assertEquals(View.GONE, composer.getVisibility());
        findByDescription(panels.drawerView(), "Write a message").performClick();
        after(60);
        assertTrue(composer.getBottom() > chat.getHeight());
        after(700);
        assertEquals(View.VISIBLE, composer.getVisibility());
        assertEquals(chat.getHeight(), composer.getBottom());
    }

    @Test
    public void theLastPanelToFinishIsTheDoneOne() {
        ChatModels.Panel deployRuns = new ChatModels.Panel("%32", DEPLOY.title, true, null);
        ChatModels.Panel failed = new ChatModels.Panel("%33", "nix flake check", false, 1);
        panels.bind(Arrays.asList(deployRuns, BUILD), "a@x");
        assertNull(panels.donePanel());
        panels.bind(Arrays.asList(deployRuns, BUILD, failed), "a@x");
        assertEquals("nix flake check failed (exit 1)", ChatPanels.doneText(panels.donePanel()));
        panels.bind(Arrays.asList(DEPLOY, BUILD, failed), "a@x");
        assertEquals("deploy fnuc done", ChatPanels.doneText(panels.donePanel()));
    }

    @Test
    public void theOpenPanelsTabIsScrolledIntoView() {
        chat(ChatPanels.Layout.READING);
        List<ChatModels.Panel> many = new ArrayList<>();
        for (int i = 0; i < 9; i++) many.add(new ChatModels.Panel("%5" + i, "panel " + i, true, null));
        panels.bind(many, "a@x");
        panels.open("%58");
        layoutChat();
        settle();
        View tab = panels.tabForTest("%58");
        View scroller = (View) tab.getParent().getParent();
        assertTrue(scroller.getScrollX() > 0);
        assertTrue(tab.getRight() <= scroller.getScrollX() + scroller.getWidth());
    }

    @Test
    public void theFloatingPillSwitchesPanelsWithASidewaysSwipe() {
        chat(ChatPanels.Layout.FLOATING);
        panels.open("%32");
        layoutChat();
        assertTrue(allText(panels.barForTest()).contains("deploy fnuc"));
        swipe(panels.barForTest(), -300f, 0);
        assertEquals("%31", panels.openPaneId());
        assertTrue(allText(panels.barForTest()).contains("gradle tests+build"));
        swipe(panels.barForTest(), 300f, 0);
        assertEquals("%32", panels.openPaneId());
    }

    @Test
    public void whileReadingTheInputIsFoldedAwayUntilItIsNeeded() {
        chat(ChatPanels.Layout.READING);
        assertEquals(View.VISIBLE, composer.getVisibility());
        panels.open("%31");
        assertEquals(View.GONE, composer.getVisibility());
        View write = findByDescription(panels.drawerView(), "Write a message");
        write.performClick();
        assertEquals(View.VISIBLE, composer.getVisibility());
        assertEquals("%31", panels.openPaneId());
        write.performClick();
        assertEquals(View.GONE, composer.getVisibility());
        // A draft brings it back and keeps it
        place.setComposing(true);
        assertEquals(View.VISIBLE, composer.getVisibility());
        write.performClick();
        assertEquals(View.VISIBLE, composer.getVisibility());
        // Sent: folded again
        place.setComposing(false);
        place.fold();
        assertEquals(View.GONE, composer.getVisibility());
        panels.close();
        assertEquals(View.VISIBLE, composer.getVisibility());
    }

    @Test
    public void whileReadingADrawerWithoutRoomGivesTheInputBack() {
        chat(ChatPanels.Layout.READING);
        panels.open("%31");
        assertEquals(View.GONE, composer.getVisibility());
        float d = c.getResources().getDisplayMetrics().density;
        panels.setOverlayHeightPx(Math.round(130 * d));
        assertEquals(View.GONE, panels.drawerView().getVisibility());
        assertEquals(View.VISIBLE, composer.getVisibility());
        assertEquals(View.VISIBLE, composerBar.runRow.getVisibility());
        panels.setOverlayHeightPx(Math.round(780 * d));
        assertEquals(View.VISIBLE, panels.drawerView().getVisibility());
        assertEquals(View.GONE, composer.getVisibility());
    }

    @Test
    public void atTheTopTheChatsHeaderNamesThePanelAndHasItsMaximizeButton() {
        chat(ChatPanels.Layout.TOP);
        panels.open("%32");
        assertTrue(allText(header.view()), allText(header.view()).contains("deploy fnuc  exit 0"));
        View maximize = findByDescription(header.view(), "Maximize the panel");
        assertNotNull(maximize);
        assertNotNull(findByDescription(header.view(), "Remove the panel"));
        assertNotNull(findByDescription(header.view(), "Hide the panel"));
        int before = panels.drawerHeightPx();
        maximize.performClick();
        assertTrue(panels.drawerHeightPx() > before);
        panels.close();
        assertFalse(allText(header.view()).contains("deploy fnuc"));
        assertNull(findByDescription(header.view(), "Restore the panel's size"));
        assertNull(findByDescription(header.view(), "Maximize the panel"));
    }

    @Test
    public void anotherLayoutKeepsThePanelOpen() throws Exception {
        chat(ChatPanels.Layout.TOP);
        panels.open("%31");
        panels.onStreamMessage(snapshot(80, true, null));
        for (ChatPanels.Layout l : new ChatPanels.Layout[] {ChatPanels.Layout.READING, ChatPanels.Layout.FLOATING,
            ChatPanels.Layout.TOP, ChatPanels.Layout.SHEET, ChatPanels.Layout.TABS}) {
            place.setLayout(l);
            layoutChat();
            assertEquals(l.name(), "%31", panels.openPaneId());
            assertEquals(l.name(), 80, panels.shownLines());
            assertTrue(l.name(), allText(chat).contains("gradle tests+build"));
            assertNotNull(l.name(), findByDescription(chat, "Maximize the panel"));
            assertNotNull(l.name(), findByDescription(chat, "Stop the command"));
            assertNotNull(l.name(), findByDescription(chat, "Hide the panel"));
        }
    }

    @Test
    public void theComposerPutsTheChipsInTheStatusRow() {
        ChatComposerBar bar = new ChatComposerBar(c, ContextCompat.getColor(c, R.color.ui_surface),
            ContextCompat.getColor(c, R.color.ui_on_surface), ContextCompat.getColor(c, R.color.ui_on_surface_variant),
            new ChatComposerBar.Listener() {
                @Override public void onAttach() { }
                @Override public void onVoice() { }
                @Override public void onSend() { }
                @Override public void onStop() { }
            });
        ChatPanels p = newPanels(() -> null);
        bar.attachPanels(p.chipRow());
        assertSame(bar.runRow, bar.pill.getChildAt(0));
        assertSame(bar.uploadRow, bar.pill.getChildAt(1));
        assertSame(bar.inputRow, bar.pill.getChildAt(2));
        assertSame(bar.runRow, ((View) p.chipRow().getParent().getParent()).getParent());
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

    private void touch(View v, int action, float y, long t) {
        MotionEvent e = MotionEvent.obtain(0, t, action, 100f, y, 0);
        v.dispatchTouchEvent(e);
        e.recycle();
    }

    /** A finger drag on the drawer's body: up by dy px, in steps, then lifted. */
    private void dragUp(float dy) {
        View body = panels.revealHostForTest();
        float y0 = body.getHeight() * 0.8f;
        touch(body, MotionEvent.ACTION_DOWN, y0, 0);
        for (int i = 1; i <= 5; i++) touch(body, MotionEvent.ACTION_MOVE, y0 - dy * i / 5f, i * 20L);
        touch(body, MotionEvent.ACTION_UP, y0 - dy, 120);
    }

    private void openLogAtItsEnd() throws Exception {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        panels.open("%31");
        panels.onStreamMessage(snapshot(80, true, null));
        layout();
        assertFalse(panels.linesForTest().canScrollVertically(1));
    }

    @Test
    public void draggingUpAtTheEndOfTheLogRevealsClosePanelAndTappingItCloses() throws Exception {
        openLogAtItsEnd();
        View btn = panels.revealButtonForTest();
        assertEquals(View.INVISIBLE, btn.getVisibility());
        float d = c.getResources().getDisplayMetrics().density;
        dragUp(120 * d);
        assertTrue(panels.revealShownForTest());
        assertTrue(panels.revealHeldForTest());
        assertEquals(View.VISIBLE, btn.getVisibility());
        assertTrue(btn.getHeight() >= Math.round(48 * d) || btn.getLayoutParams().height >= Math.round(48 * d));
        assertTrue(stopped.isEmpty());
        btn.performClick();
        assertEquals(Collections.singletonList("%31"), stopped);
    }

    @Test
    public void aShortDragAtTheEndSlidesTheButtonBack() throws Exception {
        openLogAtItsEnd();
        float d = c.getResources().getDisplayMetrics().density;
        dragUp(20 * d);
        assertFalse(panels.revealHeldForTest());
        org.robolectric.shadows.ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS);
        assertFalse(panels.revealShownForTest());
        assertTrue(stopped.isEmpty());
    }

    @Test
    public void theRevealedButtonHidesAgainAfterFourSeconds() throws Exception {
        openLogAtItsEnd();
        float d = c.getResources().getDisplayMetrics().density;
        dragUp(120 * d);
        assertTrue(panels.revealHeldForTest());
        org.robolectric.shadows.ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS);
        assertFalse(panels.revealHeldForTest());
        assertFalse(panels.revealShownForTest());
    }

    @Test
    public void draggingWhileTheLogCanStillScrollDownRevealsNothing() throws Exception {
        openLogAtItsEnd();
        panels.linesForTest().scrollToPosition(0);
        layout();
        assertTrue(panels.linesForTest().canScrollVertically(1));
        float d = c.getResources().getDisplayMetrics().density;
        dragUp(150 * d);
        assertFalse(panels.revealShownForTest());
        assertEquals(View.INVISIBLE, panels.revealButtonForTest().getVisibility());
    }

    @Test
    public void closePanelIsAlsoAnAccessibilityActionOfTheDrawer() throws Exception {
        openLogAtItsEnd();
        androidx.core.view.accessibility.AccessibilityNodeInfoCompat info =
            androidx.core.view.accessibility.AccessibilityNodeInfoCompat.obtain();
        androidx.core.view.ViewCompat.onInitializeAccessibilityNodeInfo(panels.drawerView(), info);
        boolean has = false;
        for (androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat a
            : info.getActionList()) {
            if ("Remove panel".contentEquals(a.getLabel())) has = true;
        }
        assertTrue(has);
    }

    /** Drags a finger over the drawer's body by ({@code dx}, {@code dy}) px. */
    private void drag(float dx, float dy) {
        View body = panels.revealHostForTest();
        float x0 = dx < 0 ? body.getWidth() * 0.9f : body.getWidth() * 0.1f;
        float y0 = body.getHeight() * 0.6f;
        for (int i = 0; i <= 6; i++) {
            int action = i == 0 ? MotionEvent.ACTION_DOWN : i == 6 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
            float part = Math.min(i, 5) / 5f;
            // Slowly, so that no fling follows
            MotionEvent e = MotionEvent.obtain(0, i * 400L, action, x0 + dx * part, y0 + dy * part, 0);
            body.dispatchTouchEvent(e);
            e.recycle();
        }
    }

    private static String wideSnapshot(int n, int chars) throws Exception {
        JSONArray lines = new JSONArray();
        for (int i = 0; i < n; i++) lines.put(i % 2 == 0 ? "short" : String.join("", Collections.nCopies(chars, "x")));
        return new JSONObject().put("type", "snapshot").put("lines", lines).put("running", true).toString();
    }

    private void openWideLog() throws Exception {
        panels.bind(Collections.singletonList(BUILD), "a@x");
        panels.open("%31");
        panels.onStreamMessage(wideSnapshot(80, 200));
        layout();
    }

    private void assertRowsAt(int offset) {
        SidewaysList list = panels.linesForTest();
        assertTrue(list.getChildCount() > 3);
        for (int i = 0; i < list.getChildCount(); i++) assertEquals(offset, list.getChildAt(i).getScrollX());
    }

    @Test
    public void aLogWithLongLinesScrollsSidewaysAllRowsTogether() throws Exception {
        openWideLog();
        SidewaysList list = panels.linesForTest();
        assertTrue(list.canScrollHorizontally(1));
        assertFalse(list.canScrollHorizontally(-1));
        int top = list.computeVerticalScrollOffset();
        // Drifting up on the way neither scrolls the log nor reveals Remove panel
        drag(-500, -150);
        int at = list.sidewaysOffset();
        assertTrue("moved " + at, at > 300);
        assertRowsAt(at);
        assertEquals(top, list.computeVerticalScrollOffset());
        assertFalse(panels.revealShownForTest());

        // New output keeps the place, and the log still follows its end
        panels.onStreamMessage("{\"type\":\"update\",\"count\":82,\"changes\":[[80,\"a\"],[81,\"b\"]]}");
        layout();
        assertRowsAt(at);
        assertFalse(list.canScrollVertically(1));

        // Rows that come into view are at the same place, and the end of the longest line can be reached
        list.scrollToPosition(0);
        layout();
        assertRowsAt(at);
        list.scrollBy(100000, 0);
        assertFalse(list.canScrollHorizontally(1));
        TextView wide = (TextView) list.getChildAt(1);
        float textEnd = wide.getPaddingLeft() + wide.getPaint().measureText(wide.getText().toString());
        assertTrue(textEnd - list.sidewaysOffset() <= list.getWidth() - wide.getPaddingRight() + 1);

        // Another opening starts at the left
        panels.close();
        openWideLog();
        assertRowsAt(0);
    }

    @Test
    public void aVerticalDragDoesNotDriftSideways() throws Exception {
        openWideLog();
        drag(150, 400);
        assertEquals(0, panels.linesForTest().sidewaysOffset());
        assertTrue(panels.linesForTest().canScrollVertically(1));
        drag(-150, -300);
        assertEquals(0, panels.linesForTest().sidewaysOffset());
    }

    @Test
    public void aLogThatFitsDoesNotScrollSideways() throws Exception {
        openLogAtItsEnd();
        assertFalse(panels.linesForTest().canScrollHorizontally(1));
        drag(-500, 0);
        assertEquals(0, panels.linesForTest().sidewaysOffset());
    }

    @Test
    public void theLogUsesThePanelFontAndSize() throws Exception {
        openWideLog();
        SidewaysList list = panels.linesForTest();
        TextView row = (TextView) list.getChildAt(0);
        assertEquals(android.graphics.Typeface.MONOSPACE, row.getTypeface());
        int height = row.getHeight();
        panels.setCodeFont(android.graphics.Typeface.SERIF, 18f);
        layout();
        row = (TextView) list.getChildAt(0);
        assertEquals(android.graphics.Typeface.SERIF, row.getTypeface());
        assertEquals(18f * c.getResources().getDisplayMetrics().scaledDensity, row.getTextSize(), 0.5f);
        assertTrue(row.getHeight() > height);
        assertFalse("still at the end of the log", list.canScrollVertically(1));
        // The same again changes nothing: the rows stay
        panels.setCodeFont(android.graphics.Typeface.SERIF, 18f);
        layout();
        assertSame(row, list.getChildAt(0));
    }

    @Test
    public void aDiffScrollsSidewaysToo() {
        ChatPanelBodies.DiffView diff = new ChatPanelBodies.DiffView(c, true, 0xFF101010, 0xFFFFFFFF, 0xFF888888);
        diff.setDiff(ChatDiff.parse("diff --git a/a b/a\n--- a/a\n+++ b/a\n@@ -1 +1 @@\n-x\n+"
            + String.join("", Collections.nCopies(300, "y")) + "\n"));
        diff.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        diff.layout(0, 0, 1000, 800);
        assertTrue(diff.canScrollHorizontally(1));
        diff.scrollBy(200, 0);
        for (int i = 0; i < diff.getChildCount(); i++) assertEquals(200, diff.getChildAt(i).getScrollX());
    }
}
