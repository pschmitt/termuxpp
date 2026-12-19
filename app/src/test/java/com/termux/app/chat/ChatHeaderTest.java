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
        @Override public void onHooks() { }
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
    public void modeChipShowsLabelAndHooksBadgeOnlyWhenMissing() throws Exception {
        Context c = org.robolectric.RuntimeEnvironment.getApplication();
        for (boolean compact : new boolean[] {false, true}) {
            ChatHeader h = new ChatHeader(c, compact, Color.WHITE, Color.BLUE, NONE);
            h.bind(session(",\"permissionMode\":\"acceptEdits\",\"hooks\":\"missing\""), null, false);
            TextView chip = find(h, "Accept edits");
            assertNotNull(chip);
            assertEquals(View.VISIBLE, chip.getVisibility());
            assertEquals("Permission mode: Accept edits", chip.getContentDescription().toString());
            assertEquals(View.VISIBLE, descendant(h.view(), "Hooks inactive").getVisibility());

            h.bind(session(",\"permissionMode\":\"plan\",\"hooks\":\"active\""), null, false);
            assertEquals(View.GONE, descendant(h.view(), "Hooks inactive").getVisibility());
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
