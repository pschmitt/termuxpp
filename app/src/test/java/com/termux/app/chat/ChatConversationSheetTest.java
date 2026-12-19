package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.ContextThemeWrapper;
import android.view.View;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class ChatConversationSheetTest {
    private static Context themed() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    static ChatModels.Session session(String agent, String extra) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject("{\"id\":\"s\",\"agent\":\"" + agent
            + "\",\"tmuxSession\":\"m\",\"windowId\":\"@1\",\"windowIndex\":3,\"windowName\":\"refactor\","
            + "\"paneId\":\"%1\",\"cwd\":\"/x\"" + extra + "}")).withEndpoint("fnuc", "http://fnuc");
    }

    private static ChatClient.AgentUsage usage() throws Exception {
        return ChatPaceSheetTest.usage("{\"agentId\":\"claude\",\"primaryPercent\":38,\"reset\":\"7:53 PM\","
            + "\"secondaryPercent\":61,\"weeklyPercent\":61,\"weeklyResetAt\":\"2026-12-23T00:00:00Z\","
            + "\"pace\":12,\"paceSource\":\"homeassistant\"}");
    }

    private static ChatConversationSheet.Content build(ChatModels.Session s, ChatClient.AgentUsage u,
                                                       Runnable onModel, Runnable onMode) {
        Context c = themed();
        return ChatConversationSheet.build(c, new BottomSheetDialog(c), s, 0xFF5E81AC, u, onModel, onMode);
    }

    @Test
    public void claudeSheetHasTitleHostModelModeUsageAndHooksNote() throws Exception {
        ChatConversationSheet.Content content = build(session("claude",
            ",\"model\":\"claude-opus-4-7\",\"permissionMode\":\"acceptEdits\",\"hooks\":\"missing\""),
            usage(), () -> { }, () -> { });
        List<String> t = ChatPaceSheetTest.texts(content.view, new ArrayList<>());
        assertTrue(t.toString(), t.contains("refactor"));
        assertTrue(t.toString(), t.contains("fnuc · claude"));
        assertTrue(t.toString(), t.contains("Model"));
        assertTrue(t.toString(), t.contains("Opus 4.7"));
        assertTrue(t.toString(), t.contains("Permission mode"));
        assertTrue(t.toString(), t.contains("Accept edits"));
        assertTrue(t.toString(), t.contains("Usage"));
        assertTrue(t.toString(), t.contains("5 h window"));
        assertTrue(t.toString(), t.contains("Weekly"));
        assertTrue(t.toString(), t.contains("+12%"));
        assertTrue(t.toString(), t.contains(ChatModeSheet.HOOKS_NOTE));
        assertNotNull(content.modeRow);
        assertNotNull(content.hooksNote);
    }

    @Test
    public void otherAgentsHaveNoModeRowNorHooksNote() throws Exception {
        ChatConversationSheet.Content content = build(session("codex", ",\"model\":\"gpt-5.5\""),
            null, () -> { }, () -> { });
        List<String> t = ChatPaceSheetTest.texts(content.view, new ArrayList<>());
        assertNull(content.modeRow);
        assertNull(content.hooksNote);
        assertTrue(t.toString(), t.contains("gpt-5.5"));
        assertTrue(t.toString(), !t.contains("Permission mode"));
        assertTrue(t.toString(), !t.contains("5 h window"));
    }

    @Test
    public void hooksNoteOnlyWhenHooksAreMissing() throws Exception {
        ChatConversationSheet.Content content = build(session("claude",
            ",\"permissionMode\":\"plan\",\"hooks\":\"active\""), null, () -> { }, () -> { });
        assertNull(content.hooksNote);
        assertNotNull(content.modeRow);
    }

    @Test
    public void rowsAreRealButtonsAndRunTheirAction() throws Exception {
        int[] taps = {0, 0};
        ChatConversationSheet.Content content = build(session("claude",
            ",\"model\":\"claude-opus-4-7\",\"permissionMode\":\"plan\""), null,
            () -> taps[0]++, () -> taps[1]++);
        float density = themed().getResources().getDisplayMetrics().density;
        for (View row : new View[] {content.modelRow, content.modeRow}) {
            assertTrue(row.isClickable());
            assertTrue(row.isFocusable());
            assertTrue(row.getMinimumHeight() >= Math.round(48 * density));
            assertTrue(row.getContentDescription().length() > 0);
        }
        content.modelRow.performClick();
        content.modeRow.performClick();
        assertEquals(1, taps[0]);
        assertEquals(1, taps[1]);
    }

    @Test
    public void freshUsageShowsTheHiddenBlock() throws Exception {
        ChatConversationSheet.Content content = build(session("claude", ",\"permissionMode\":\"plan\""),
            null, () -> { }, () -> { });
        List<String> before = ChatPaceSheetTest.texts(content.view, new ArrayList<>());
        assertTrue(before.toString(), !before.contains("5 h window"));
        content.bindUsage(usage());
        List<String> after = ChatPaceSheetTest.texts(content.view, new ArrayList<>());
        assertTrue(after.toString(), after.contains("5 h window"));
    }
}
