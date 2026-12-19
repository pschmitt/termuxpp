package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Color;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.termux.R;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class ChatHeaderTest {
    private static final ChatHeader.Listener NONE = new ChatHeader.Listener() {
        @Override public void onMenu() { }
        @Override public void onDetails() { }
        @Override public void onActivity() { }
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
        return session(extra).withEndpoint("fnuc", "http://fnuc");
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

    /** The meta line: the TextView right after the title; null while it is hidden. */
    private static TextView meta(ChatHeader h) {
        TextView t = texts(h.view(), new ArrayList<>()).get(1);
        return t.getVisibility() == View.VISIBLE ? t : null;
    }

    private static String metaText(ChatHeader h) {
        TextView m = meta(h);
        return m == null ? null : m.getText().toString();
    }

    @Test
    public void metaLineJoinsHostModelAndPace() throws Exception {
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, NONE);
        h.bind(hosted(",\"model\":\"claude-opus-4-7\""), "idle");
        h.setPace(12.0);
        assertEquals("fnuc · Opus 4.7 · +12% pace", metaText(h));
        assertNotNull(find(h, "refactor"));
    }

    @Test
    public void missingPartsLeaveTheirSeparatorsOut() throws Exception {
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, NONE);
        h.bind(hosted(""), "idle");
        h.setPace(12.0);
        assertEquals("fnuc · +12% pace", metaText(h));

        h.setPace(null);
        h.bind(hosted(",\"model\":\"claude-opus-4-7\""), "idle");
        assertEquals("fnuc · Opus 4.7", metaText(h));

        // Without a host: model and pace only
        h.bind(session(",\"model\":\"claude-opus-4-7\""), "idle");
        h.setPace(-3.6);
        assertEquals("Opus 4.7 · −4% pace", metaText(h));
    }

    @Test
    public void onlyAHostIsAMetaLineWithoutSeparators() throws Exception {
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, NONE);
        h.bind(hosted(""), "idle");
        TextView host = find(h, "fnuc");
        assertNotNull(host);
        assertEquals("fnuc", host.getText().toString());
        // Nothing known at all: no meta line
        h.bind(session(""), "idle");
        assertNull(meta(h));
    }

    @Test
    public void paceIsColouredByItsLevelAndSemibold() throws Exception {
        Context c = themed();
        int good = ContextCompat.getColor(c, R.color.ui_service_running);
        int warn = ContextCompat.getColor(c, R.color.ui_active);
        int bad = ContextCompat.getColor(c, R.color.ui_danger);
        ChatHeader h = new ChatHeader(c, Color.WHITE, Color.BLUE, NONE);
        h.bind(hosted(",\"model\":\"claude-opus-4-7\""), "idle");
        double[] paces = {-5, 0.4, 8, 15, 15.6, 40};
        int[] colors = {good, good, warn, warn, bad, bad};
        for (int i = 0; i < paces.length; i++) {
            h.setPace(paces[i]);
            TextView m = meta(h);
            Spanned text = (Spanned) m.getText();
            // The span covers the pace; the host and the model keep the muted colour
            ForegroundColorSpan[] spans = text.getSpans(0, text.length(), ForegroundColorSpan.class);
            assertEquals(1, spans.length);
            assertEquals("pace " + paces[i], colors[i], spans[0].getForegroundColor());
            assertTrue(text.getSpanStart(spans[0]) > text.toString().indexOf("Opus"));
        }
    }

    @Test
    public void metaLineIsKeptWhenNothingChanged() throws Exception {
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, NONE);
        h.bind(hosted(",\"model\":\"claude-opus-4-7\""), "idle");
        h.setPace(12.0);
        CharSequence first = meta(h).getText();
        // The header updates with every session event: equal values do not rebuild the line
        h.setPace(12.2);
        h.bindActivity(hosted(",\"model\":\"claude-opus-4-7\""));
        assertSame(first, meta(h).getText());
        h.setPace(13.0);
        assertEquals("fnuc · Opus 4.7 · +13% pace", metaText(h));
    }

    @Test
    public void statusReplacesTheMetaLineUntilCleared() throws Exception {
        ChatHeader h = new ChatHeader(themed(), Color.WHITE, Color.BLUE, NONE);
        h.bind(hosted(",\"model\":\"claude-opus-4-7\""), "idle");
        h.setStatus("Reconnecting…");
        assertNotNull(find(h, "Reconnecting"));
        assertNull(find(h, "Opus 4.7"));
        h.setStatus(null);
        assertNotNull(find(h, "Opus 4.7"));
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
            @Override public void onActivity() { }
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
    public void modelLabelsStartWithACapitalForClaudeFamilies() {
        assertEquals("Opus 4.7", ChatHeader.modelLabel("claude-opus-4-7"));
        assertEquals("Sonnet 5.5", ChatHeader.modelLabel("claude-sonnet-5-5-20260101"));
        assertEquals("gpt-5.5", ChatHeader.modelLabel("gpt-5.5"));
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
