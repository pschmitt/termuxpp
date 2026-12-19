package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;


import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class ChatHeaderTest {
    private static final ChatHeader.Listener NONE = new ChatHeader.Listener() {
        @Override public void onMenu() { }
        @Override public void onConversations() { }
        @Override public void onModel() { }
        @Override public void onMode() { }
        @Override public void onPace() { }
        @Override public void onActivity() { }
        @Override public void onTerminal() { }
    };

    private static ChatModels.Session session(String extra) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject("{\"id\":\"s\",\"agent\":\"claude\",\"tmuxSession\":\"m\","
            + "\"windowId\":\"@1\",\"windowIndex\":3,\"windowName\":\"refactor\",\"paneId\":\"%1\",\"cwd\":\"/x\"" + extra + "}"));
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

    @Test
    public void defaultHeaderShowsSubtitleModelAndStateDescription() throws Exception {
        Context c = org.robolectric.RuntimeEnvironment.getApplication();
        ChatHeader h = new ChatHeader(c, false, Color.WHITE, Color.BLUE, NONE);
        h.bind(session(",\"model\":\"claude-opus-4-7\""), "working", false);
        assertNotNull(find(h, "refactor"));
        assertNotNull(find(h, "Window 3"));
        TextView chip = find(h, "pus");
        assertNotNull(chip);
        assertEquals(View.VISIBLE, chip.getVisibility());
        assertTrue(find(h, "refactor").getContentDescription().toString().startsWith("refactor, "));
    }

    @Test
    public void compactHeaderHasNoSubtitleAndKeepsTheWindowPrefix() throws Exception {
        Context c = org.robolectric.RuntimeEnvironment.getApplication();
        ChatHeader h = new ChatHeader(c, true, Color.WHITE, Color.BLUE, NONE);
        h.bind(session(""), null, false);
        assertNotNull(find(h, "3 · refactor"));
        assertEquals(null, find(h, "Window 3"));
    }

    @Test
    public void modeChipShowsLabelAndNeverAHooksBadge() throws Exception {
        Context c = org.robolectric.RuntimeEnvironment.getApplication();
        for (boolean compact : new boolean[] {false, true}) {
            ChatHeader h = new ChatHeader(c, compact, Color.WHITE, Color.BLUE, NONE);
            h.bind(session(",\"permissionMode\":\"acceptEdits\",\"hooks\":\"missing\""), null, false);
            TextView chip = find(h, "Accept edits");
            assertNotNull(chip);
            assertEquals(View.VISIBLE, chip.getVisibility());
            assertEquals("Permission mode: Accept edits", chip.getContentDescription().toString());
            // Hooks missing is said in the mode sheet, not in the header
            assertEquals(null, descendant(h.view(), "Hooks inactive"));

            h.bind(session(",\"permissionMode\":\"plan\",\"hooks\":\"active\""), null, false);
            assertNotNull(find(h, "Plan"));

            // Not a Claude session: neither shows
            h.bind(session(""), null, false);
            assertEquals(View.GONE, descendant(h.view(), "Permission mode").getVisibility());
        }
    }

    @Test
    public void plainModeIsASubtleIconOnlyChip() throws Exception {
        Context c = org.robolectric.RuntimeEnvironment.getApplication();
        ChatHeader h = new ChatHeader(c, false, Color.WHITE, Color.BLUE, NONE);
        h.bind(session(",\"permissionMode\":\"default\""), null, false);
        View chip = descendant(h.view(), "Permission mode: Default");
        assertEquals(View.VISIBLE, chip.getVisibility());
        assertEquals("", ((TextView) chip).getText().toString());
    }

    @Test
    public void paceChipShowsTheSignedPaceAndIsHiddenWithoutOne() throws Exception {
        Context c = org.robolectric.RuntimeEnvironment.getApplication();
        for (boolean compact : new boolean[] {false, true}) {
            ChatHeader h = new ChatHeader(c, compact, Color.WHITE, Color.BLUE, NONE);
            h.bind(session(""), null, false);
            // An older daemon sends no pace: no chip
            assertEquals(View.GONE, descendant(h.view(), "Usage pace").getVisibility());

            h.setPace(12.4);
            TextView chip = (TextView) descendant(h.view(), "Usage pace");
            assertEquals(View.VISIBLE, chip.getVisibility());
            assertEquals("+12%", chip.getText().toString());
            assertEquals("Usage pace +12%", chip.getContentDescription().toString());

            h.setPace(-3.6);
            assertEquals("\u22124%", chip.getText().toString());
            h.setPace(0.2);
            assertEquals("0%", chip.getText().toString());

            // Null again (the agent changed to one without a pace): hidden
            h.setPace(null);
            assertEquals(View.GONE, chip.getVisibility());
        }
    }

    @Test
    public void paceChipOpensThePaceSheet() throws Exception {
        Context c = org.robolectric.RuntimeEnvironment.getApplication();
        boolean[] opened = {false};
        ChatHeader.Listener listener = new ChatHeader.Listener() {
            @Override public void onMenu() { }
            @Override public void onConversations() { }
            @Override public void onModel() { }
            @Override public void onMode() { }
            @Override public void onPace() { opened[0] = true; }
            @Override public void onActivity() { }
            @Override public void onTerminal() { }
        };
        ChatHeader h = new ChatHeader(c, false, Color.WHITE, Color.BLUE, listener);
        h.setPace(5.0);
        descendant(h.view(), "Usage pace").performClick();
        assertTrue(opened[0]);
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
