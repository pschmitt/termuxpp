package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.termux.R;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class ChatHeaderTest {
    private static final ChatHeader.Listener NONE = new ChatHeader.Listener() {
        @Override public void onMenu() { }
        @Override public void onDetails() { }
        @Override public void onTerminal() { }
    };

    private static Context themed() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    private static ChatModels.Session session(String extra) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject("{\"id\":\"s\",\"agent\":\"claude\",\"tmuxSession\":\"m\","
            + "\"windowId\":\"@1\",\"windowIndex\":3,\"windowName\":\"refactor\",\"paneId\":\"%1\",\"cwd\":\"/x\""
            + extra + "}"));
    }

    private static ChatModels.Session hosted(String extra) throws Exception {
        return session(extra).withEndpoint("devbox", "http://devbox");
    }

    private static List<TextView> texts(View v, List<TextView> out) {
        if (v instanceof TextView) out.add((TextView) v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) texts(g.getChildAt(i), out);
        }
        return out;
    }

    private static TextView find(ChatHeader h, String contains) {
        for (TextView t : texts(h.view(), new ArrayList<>())) {
            if (t.getText().toString().contains(contains)) return t;
        }
        return null;
    }

    /** The second line as it reads, the parts one space apart; null while it is hidden. */
    private static String metaText(ChatHeader h) {
        return h.meta().getVisibility() == View.VISIBLE ? h.meta().shownText() : null;
    }

    private static void layout(ChatHeader h, int widthDp) {
        float d = h.view().getResources().getDisplayMetrics().density;
        h.view().measure(View.MeasureSpec.makeMeasureSpec(Math.round(widthDp * d), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST));
        h.view().layout(0, 0, h.view().getMeasuredWidth(), h.view().getMeasuredHeight());
    }

    @Test
    public void secondLineIsComputerAndWindowThenTheExtras() throws Exception {
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, NONE);
        h.bind(hosted(",\"model\":\"claude-opus-4-7\",\"effort\":\"xhigh\",\"tmuxSessionName\":\"main\""), "idle");
        h.setPace(12.0);
        assertEquals("devbox 3 Opus 4.7 Extra high +12% pace", metaText(h));
        assertNotNull(find(h, "refactor"));
    }

    @Test
    public void theTmuxSessionIsNamedOnlyWhenItIsNotMain() throws Exception {
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, NONE);
        h.bind(hosted(",\"tmuxSessionName\":\"work\""), "idle");
        assertEquals("devbox work:3", metaText(h));
        h.bind(hosted(",\"tmuxSessionName\":\"main\""), "idle");
        assertEquals("devbox 3", metaText(h));
        h.bind(session(",\"tmuxSessionName\":\"main\""), "idle");
        assertEquals("3", metaText(h));
    }

    @Test
    public void whatDoesNotFitLeavesTheLineAndThePaceStaysLongest() throws Exception {
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, NONE);
        h.bind(hosted(",\"model\":\"claude-opus-4-7\",\"effort\":\"high\""), "idle");
        h.setPace(12.0);
        layout(h, 900);
        assertEquals("devbox m:3 Opus 4.7 High +12% pace", metaText(h));
        layout(h, 240);
        assertTrue(metaText(h), metaText(h).startsWith("devbox m:3"));
        assertFalse(metaText(h), metaText(h).contains("High"));
    }

    @Test
    public void theLessImportantPartsGoFirst() {
        int[] widths = {0, 0, 50, 40, 60};
        boolean[] all = ChatHeaderMeta.fit(widths, new int[] {4, 2, 3}, 180, 10);
        assertTrue(all[2] && all[3] && all[4]);
        boolean[] some = ChatHeaderMeta.fit(widths, new int[] {4, 2, 3}, 130, 10);
        assertTrue(some[4] && some[2]);
        assertFalse(some[3]);
        boolean[] none = ChatHeaderMeta.fit(widths, new int[] {4, 2, 3}, 60, 10);
        assertFalse(none[4] || none[2] || none[3]);
    }

    @Test
    public void paceIsColouredByItsLevel() throws Exception {
        Context c = themed();
        int good = ContextCompat.getColor(c, R.color.ui_service_running);
        int warn = ChatStateColors.working(c);
        int bad = ContextCompat.getColor(c, R.color.ui_danger);
        ChatHeader h = new ChatHeader(c, Color.WHITE, Color.BLUE, NONE);
        h.bind(hosted(",\"model\":\"claude-opus-4-7\""), "idle");
        double[] paces = {-5, 0.4, 8, 15, 15.6, 40};
        int[] colors = {good, good, warn, warn, bad, bad};
        for (int i = 0; i < paces.length; i++) {
            h.setPace(paces[i]);
            assertEquals("pace " + paces[i], colors[i], h.meta().paceView().getCurrentTextColor());
        }
    }

    @Test
    public void statusReplacesTheSecondLineUntilCleared() throws Exception {
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, NONE);
        h.bind(hosted(",\"model\":\"claude-opus-4-7\""), "idle");
        h.setStatus("Reconnecting…");
        assertEquals("Reconnecting…", metaText(h));
        h.setStatus(null);
        assertEquals("devbox m:3 Opus 4.7", metaText(h));
    }

    @Test
    public void theStateIsABadgeOnTheLogoAndAnimatesOnlyOnScreen() throws Exception {
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, NONE);
        h.bind(hosted(""), "working");
        assertEquals(View.VISIBLE, h.stateIcon().getVisibility());
        assertFalse("not attached", h.stateIcon().isAnimating());
        View badge = (View) h.stateIcon().getParent();
        ViewGroup mark = (ViewGroup) badge.getParent();
        assertEquals(1, mark.indexOfChild(badge));
        layout(h, 400);
        View logo = mark.getChildAt(0);
        assertTrue(badge.getLeft() < logo.getRight() && badge.getRight() > logo.getRight());
        assertTrue(badge.getTop() < logo.getBottom() && badge.getBottom() > logo.getBottom());
        // None for an idle agent, but TalkBack says it
        h.bind(hosted(""), "idle");
        assertEquals(View.GONE, badge.getVisibility());
        assertEquals(View.GONE, h.stateIcon().getVisibility());
        assertTrue(descendant(h.view(), "refactor, " + h.view().getContext().getString(
            com.termux.app.terminal.TmuxAgentStateIcon.forState("idle").label)) != null);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().visible().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        FrameLayout root = new FrameLayout(activity);
        activity.setContentView(root);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        ChatHeader shown = new ChatHeader(activity, Color.WHITE, Color.BLUE, NONE);
        root.addView(shown.view());
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        // Robolectric leaves the window's visibility at gone
        ChatPanelsTest.setWindowVisibility(shown.view(), View.VISIBLE);
        shown.bind(hosted(""), "working");
        assertTrue(shown.stateIcon().isAnimating());
        shown.bind(hosted(""), "done");
        assertFalse(shown.stateIcon().isAnimating());
        shown.bind(hosted(""), "waiting");
        assertTrue(shown.stateIcon().isAnimating());
        shown.view().setVisibility(View.GONE);
        assertFalse(shown.stateIcon().isAnimating());
        shown.view().setVisibility(View.VISIBLE);
        assertTrue(shown.stateIcon().isAnimating());
        root.removeView(shown.view());
        assertFalse(shown.stateIcon().isAnimating());
        h.bind(hosted(""), null);
        assertEquals(View.GONE, h.stateIcon().getVisibility());
    }

    @Test
    public void aLongNameLeavesRoomForTheStateAndTheButtons() throws Exception {
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, NONE);
        h.bind(hosted(",\"tasks\":[{\"id\":\"t\",\"kind\":\"shell\",\"title\":\"x\",\"status\":\"running\"}]"), "working");
        h.setBackground(java.util.Collections.emptyList(), java.util.Collections.singletonList(
            new ChatModels.Task("t", "shell", "x", null, "running", 1, 0, null)));
        TextView title = find(h, "refactor");
        title.setText("A very long conversation name that cannot possibly fit on a narrow phone");
        layout(h, 320);
        float d = h.view().getResources().getDisplayMetrics().density;
        assertTrue(h.stateIcon().getWidth() > 0);
        assertTrue(h.stateIcon().getRight() <= ((View) h.stateIcon().getParent()).getWidth());
        View terminal = descendant(h.view(), "Show terminal");
        assertEquals(Math.round(48 * d), terminal.getWidth());
        assertTrue(terminal.getRight() <= h.view().getWidth());
        assertTrue(h.backgroundButton().getWidth() >= Math.round(48 * d));
    }

    @Test
    public void theButtonShowsOnlyWithSomethingInTheBackground() throws Exception {
        int[] taps = {0};
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, new ChatHeader.Listener() {
            @Override public void onMenu() { }
            @Override public void onDetails() { }
            @Override public void onTerminal() { }
            @Override public void onBackground() { taps[0]++; }
        });
        assertEquals(View.GONE, h.backgroundButton().getVisibility());
        h.setBackground(java.util.Collections.singletonList(ChatPanelsTest.BUILD), java.util.Collections.emptyList());
        assertEquals(View.VISIBLE, h.backgroundButton().getVisibility());
        assertEquals("Panels and background tasks: 1 running", h.backgroundButton().getContentDescription().toString());
        h.backgroundButton().performClick();
        assertEquals(1, taps[0]);
        // With a panel's own buttons in the header it gives way
        View action = new View(themed());
        h.setPanel(new android.text.SpannableString("gradle"), action);
        assertEquals(View.GONE, h.backgroundButton().getVisibility());
        h.setPanel(null, null);
        assertEquals(View.VISIBLE, h.backgroundButton().getVisibility());
        h.setBackground(java.util.Collections.emptyList(), java.util.Collections.emptyList());
        assertEquals(View.GONE, h.backgroundButton().getVisibility());
    }

    @Test
    public void theConversationsButtonCountsTheOthersThatWait() {
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, NONE);
        h.setAsking(2);
        assertNotNull(descendant(h.view(), "Conversations: 2 need you"));
        h.setAsking(1);
        assertNotNull(descendant(h.view(), "Conversations: 1 needs you"));
        h.setAsking(0);
        assertEquals("Conversations", descendant(h.view(), "Conversations").getContentDescription().toString());
    }

    @Test
    public void thereAreNoChipsInTheHeader() throws Exception {
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, NONE);
        h.bind(hosted(",\"model\":\"claude-opus-4-7\",\"permissionMode\":\"acceptEdits\",\"hooks\":\"missing\""),
            "working");
        h.setPace(12.0);
        for (String d : new String[] {"Model", "Permission mode", "Usage pace"}) {
            assertNull(d, descendant(h.view(), d));
        }
        assertNull(find(h, "Accept edits"));
        assertNull(descendant(h.view(), "Hooks inactive"));
    }

    @Test
    public void titleAndStateAreDescribedOnTheTapTarget() throws Exception {
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, NONE);
        h.bind(hosted(""), "working");
        View area = descendant(h.view(), "refactor, ");
        assertNotNull(area);
        assertTrue(area.isClickable());
    }

    @Test
    public void tappingTheAreaOpensTheConversationSheet() throws Exception {
        int[] taps = {0, 0, 0};
        ChatHeader.Listener listener = new ChatHeader.Listener() {
            @Override public void onMenu() { taps[1]++; }
            @Override public void onDetails() { taps[0]++; }
            @Override public void onTerminal() { taps[2]++; }
        };
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, listener);
        h.bind(hosted(""), "idle");
        descendant(h.view(), "refactor").performClick();
        assertEquals(1, taps[0]);
        descendant(h.view(), "Conversations").performClick();
        descendant(h.view(), "Show terminal").performClick();
        assertEquals(1, taps[1]);
        assertEquals(1, taps[2]);
        assertEquals(1, taps[0]);
    }

    @Test
    public void modelIdsAreReadable() {
        assertEquals("Opus 4.7", ChatHeader.modelLabel("claude-opus-4-7"));
        assertEquals("Opus 5.6", ChatHeader.modelLabel("claude-opus-5-6"));
        assertEquals("Opus 5.5", ChatHeader.modelLabel("claude-opus-5-5-20260101"));
        assertEquals("Opus 5.6 (1M)", ChatHeader.modelLabel("claude-opus-5-6[1m]"));
        assertEquals("Sonnet 5", ChatHeader.modelLabel("claude-sonnet-5"));
        assertEquals("3.5 Sonnet", ChatHeader.modelLabel("claude-3-5-sonnet-20241022"));
        assertEquals("Opus", ChatHeader.modelLabel("opus"));
        assertEquals("Gemini 4 Neon", ChatHeader.modelLabel("gemini-4-neon"));
        assertEquals("Some Max", ChatHeader.modelLabel("some-max", "high"));
        assertEquals("Gemini 4 Neon", ChatHeader.modelLabel("gemini-4-neon-medium", "medium"));
        assertEquals("Gemini 4 Neon Medium", ChatHeader.modelLabel("gemini-4-neon-medium", "high"));
        assertEquals("GPT-6.3 Astra", ChatHeader.modelLabel("gpt-6.3-astra"));
        assertEquals("GPT-5.5", ChatHeader.modelLabel("openai/gpt-5.5"));
        assertEquals("Some Model", ChatHeader.modelLabel("provider/some-model#high"));
        assertEquals("Qwen3.8 27B", ChatHeader.modelLabel("qwen3.8-27b"));
    }

    @Test
    public void effortsAreReadable() {
        assertEquals("Low", ChatHeader.effortLabel("low"));
        assertEquals("Medium", ChatHeader.effortLabel("medium"));
        assertEquals("High", ChatHeader.effortLabel("high"));
        assertEquals("Extra high", ChatHeader.effortLabel("xhigh"));
    }

    @Test
    public void rowIs56dpWithAHairlineUnderIt() {
        Context c = themed();
        ChatHeader h = new ChatHeader(c, Color.WHITE, Color.BLUE, NONE);
        h.view().measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST));
        float density = c.getResources().getDisplayMetrics().density;
        ViewGroup root = (ViewGroup) h.view();
        assertEquals(Math.round(56 * density), root.getChildAt(0).getMeasuredHeight());
        assertTrue(root.getChildAt(1).getMeasuredHeight() >= 1);
        assertFalse(root.getChildAt(1).getMeasuredHeight() > Math.round(2 * density));
    }

    private static View descendant(View v, String descriptionStart) {
        CharSequence d = v.getContentDescription();
        if (d != null && d.toString().startsWith(descriptionStart)) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = descendant(g.getChildAt(i), descriptionStart);
                if (r != null) return r;
            }
        }
        return null;
    }
}
