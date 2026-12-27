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
        assertTrue(t.toString(), t.contains("GPT-5.5"));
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
    public void theEffortRowOpensTheSliderOnlyWithLevels() throws Exception {
        int[] taps = {0};
        boolean[] levels = {true};
        ChatConversationSheet.Labels labels = new ChatConversationSheet.Labels() {
            @Override public void onRename() { }
            @Override public void onPin(boolean pin) { }
            @Override public boolean hasEfforts() { return levels[0]; }
            @Override public void onEffort() { taps[0]++; }
        };
        ChatConversationSheet.Content content = withLabels(session("agy", ",\"effort\":\"xhigh\""), labels);
        assertTrue(ChatPaceSheetTest.texts(content.effortRow, new ArrayList<>()).contains("Extra high"));
        content.effortRow.performClick();
        assertEquals(1, taps[0]);
        levels[0] = false;
        assertTrue(!withLabels(session("agy", ",\"effort\":\"xhigh\""), labels).effortRow.isClickable());
        assertNull(withLabels(session("agy", ""), labels).effortRow);
    }

    @Test
    public void shelvingIsOfferedWhereTheHostHasAShelf() throws Exception {
        boolean[] can = {false};
        int[] shelved = {0};
        ChatConversationSheet.Labels labels = new ChatConversationSheet.Labels() {
            @Override public void onRename() { }
            @Override public void onPin(boolean pin) { }
            @Override public boolean canShelve() { return can[0]; }
            @Override public void onShelve() { shelved[0]++; }
        };
        assertNull(withLabels(session("claude", ""), labels).shelveRow);
        can[0] = true;
        withLabels(session("claude", ""), labels).shelveRow.performClick();
        assertEquals(1, shelved[0]);
    }

    private static ChatConversationSheet.Content withLabels(ChatModels.Session s, ChatConversationSheet.Labels labels) {
        Context c = themed();
        return ChatConversationSheet.build(c, new BottomSheetDialog(c), s, 0xFFD97757, null, () -> { }, () -> { },
            null, null, labels);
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

    private static String artifactsJson(int n) {
        StringBuilder sb = new StringBuilder(",\"artifacts\":[");
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"url\":\"https://claude.ai/artifact/a").append(i).append("\",\"title\":\"Artifact ")
                .append(i).append("\",\"slug\":\"a").append(i).append("\",\"kind\":\"")
                .append(i % 2 == 0 ? "Design" : "Page").append("\",\"updatedAt\":")
                .append(1_000_000L + i * 60_000L).append(",\"created\":").append(i % 2 == 0).append('}');
        }
        return sb.append(']').toString();
    }

    private static List<String> titlesOf(ChatConversationSheet.Content content) {
        List<String> titles = new ArrayList<>();
        for (int i = 1; i < content.artifactsSection.getChildCount(); i++) {
            List<String> t = ChatPaceSheetTest.texts(content.artifactsSection.getChildAt(i), new ArrayList<>());
            titles.add(t.get(0));
        }
        return titles;
    }

    @Test
    public void artifactsSectionIsHiddenWithoutArtifacts() throws Exception {
        ChatConversationSheet.Content content = build(session("claude", ""), null, () -> { }, () -> { });
        assertEquals(View.GONE, content.artifactsSection.getVisibility());
        assertEquals(1, content.artifactsSection.getChildCount());
    }

    @Test
    public void artifactsRenderNewestFirstWithKindAndAge() throws Exception {
        ChatConversationSheet.Content content = build(session("claude", artifactsJson(3)), null, () -> { }, () -> { });
        assertEquals(View.VISIBLE, content.artifactsSection.getVisibility());
        assertEquals(List.of("Artifact 2", "Artifact 1", "Artifact 0"), titlesOf(content));
        List<String> t = ChatPaceSheetTest.texts(content.view, new ArrayList<>());
        assertTrue(t.toString(), t.contains("Artifacts"));
        assertTrue(t.toString(), t.stream().anyMatch(x -> x.startsWith("Design \u00b7 created ")));
        assertTrue(t.toString(), t.stream().anyMatch(x -> x.startsWith("Page \u00b7 updated ")));
    }

    @Test
    public void tappingAnArtifactOpensItsLinkAndLongPressCopiesIt() throws Exception {
        ChatConversationSheet.Content content = build(session("claude", artifactsJson(2)), null, () -> { }, () -> { });
        View newest = content.artifactsSection.getChildAt(1);
        newest.performClick();
        android.content.Intent started = org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication())
            .getNextStartedActivity();
        assertNotNull(started);
        assertEquals(android.content.Intent.ACTION_VIEW, started.getAction());
        assertEquals("https://claude.ai/artifact/a1", started.getData().toString());

        assertTrue(newest.performLongClick());
        android.content.ClipboardManager cm = (android.content.ClipboardManager) RuntimeEnvironment.getApplication()
            .getSystemService(Context.CLIPBOARD_SERVICE);
        assertEquals("https://claude.ai/artifact/a1", cm.getPrimaryClip().getItemAt(0).getText().toString());
        assertEquals("Link copied", org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void moreThanFiveCollapseUntilShowAll() throws Exception {
        ChatConversationSheet.Content content = build(session("claude", artifactsJson(8)), null, () -> { }, () -> { });
        assertEquals(6, content.artifactsSection.getChildCount() - 1);
        List<String> before = titlesOf(content);
        assertEquals("Artifact 7", before.get(0));
        assertEquals("Show all 8", before.get(5));
        content.artifactsSection.getChildAt(6).performClick();
        assertEquals(8, content.artifactsSection.getChildCount() - 1);
        assertEquals("Artifact 0", titlesOf(content).get(7));
    }

    @Test
    public void bindingTheSameListKeepsTheRowsAndANewOneUpdatesThem() throws Exception {
        ChatConversationSheet.Content content = build(session("claude", artifactsJson(2)), null, () -> { }, () -> { });
        View first = content.artifactsSection.getChildAt(1);
        content.bindArtifacts(ChatModels.Session.fromJson(new JSONObject("{\"id\":\"s\"" + artifactsJson(2) + "}"))
            .artifacts);
        assertTrue(first == content.artifactsSection.getChildAt(1));
        content.bindArtifacts(ChatModels.Session.fromJson(new JSONObject("{\"id\":\"s\"" + artifactsJson(3) + "}"))
            .artifacts);
        assertEquals(3, content.artifactsSection.getChildCount() - 1);
        content.bindArtifacts(null);
        assertEquals(View.GONE, content.artifactsSection.getVisibility());
    }

    private static View findDescribed(View v, String description) {
        if (description.contentEquals(v.getContentDescription() == null ? "" : v.getContentDescription())) return v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View f = findDescribed(g.getChildAt(i), description);
                if (f != null) return f;
            }
        }
        return null;
    }

    @Test
    public void closeActionIsThereForEveryAgentAndRunsTheCloseAfterDismissing() throws Exception {
        for (String agent : new String[] {"claude", "codex", "opencode", "agy"}) {
            Context c = themed();
            BottomSheetDialog dialog = new BottomSheetDialog(c);
            dialog.show();
            ChatModels.Session s = session(agent, ",\"model\":\"m\"");
            List<ChatModels.Session> closed = new ArrayList<>();
            ChatConversationSheet.Content content = ChatConversationSheet.build(c, dialog, s, 0xFF5E81AC, null,
                () -> { }, () -> { }, closed::add);
            assertNotNull(agent, content.closeRow);
            assertTrue(agent, ChatPaceSheetTest.texts(content.view, new ArrayList<>()).contains("Close conversation"));
            assertTrue(agent, content.closeRow.getMinimumHeight() >= 52 * c.getResources().getDisplayMetrics().density);
            assertTrue(dialog.isShowing());
            content.closeRow.performClick();
            assertEquals(agent, 1, closed.size());
            assertEquals(s, closed.get(0));
            assertTrue(agent, !dialog.isShowing());
        }
    }

    @Test
    public void noCloseActionWithoutAHandler() throws Exception {
        ChatConversationSheet.Content content = build(session("claude", ""), null, () -> { }, () -> { });
        assertNull(content.closeRow);
        assertNull(findDescribed(content.view, "Close conversation"));
    }

    @Test
    public void aConversationIsNamedAndPinnedFromItsSheet() throws Exception {
        java.util.List<String> events = new java.util.ArrayList<>();
        android.content.Context c = new android.view.ContextThemeWrapper(
            org.robolectric.RuntimeEnvironment.getApplication(), com.termux.R.style.Theme_TermuxApp_DayNight_NoActionBar);
        ChatModels.Session s = ChatModels.Session.fromJson(new org.json.JSONObject(
            "{\"id\":\"s\",\"agent\":\"claude\",\"title\":\"My name\",\"renamed\":true,\"pinned\":true}"));
        assertTrue(s.pinned && s.renamed);
        ChatConversationSheet.Content content = ChatConversationSheet.build(c,
            new com.google.android.material.bottomsheet.BottomSheetDialog(c), s, 0xFF5E81AC, null, () -> { }, () -> { },
            null, null, new ChatConversationSheet.Labels() {
                @Override public void onRename() { events.add("rename"); }
                @Override public void onPin(boolean pin) { events.add("pin " + pin); }
            });
        content.nameRow.performClick();
        content.pinRow.performClick();
        assertEquals(java.util.Arrays.asList("rename", "pin false"), events);
    }
}
