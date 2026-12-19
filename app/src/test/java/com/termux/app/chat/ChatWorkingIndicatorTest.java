package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.View;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatWorkingIndicatorTest {
    private static ChatModels.Item user(String ts) {
        return new ChatModels.Item("u" + ts, ChatModels.Kind.USER, ts, "do it", null, null, null, null, null,
            Collections.emptyList());
    }

    private static ChatModels.Item assistant() {
        return new ChatModels.Item("a", ChatModels.Kind.ASSISTANT, null, "ok", null, null, null, null, null,
            Collections.emptyList());
    }

    private static ChatModels.Item tool(String name, String summary, String status) {
        return new ChatModels.Item("t" + summary, ChatModels.Kind.TOOL_CALL, null, "", name, summary, null, null,
            status, Collections.emptyList());
    }

    @Test
    public void onlyAWorkingAgentWithoutDialogHasARow() {
        List<ChatModels.Item> items = Arrays.asList(user("2026-01-02T03:04:05Z"), assistant());
        assertNotNull(ChatWorkingIndicator.compute("working", false, items));
        assertNull(ChatWorkingIndicator.compute("working", true, items));
        assertNull(ChatWorkingIndicator.compute("waiting", false, items));
        assertNull(ChatWorkingIndicator.compute("idle", false, items));
        assertNull(ChatWorkingIndicator.compute(null, false, items));
    }

    @Test
    public void thinkingWithoutARunningTool() {
        List<ChatModels.Item> items = Arrays.asList(user("2026-01-02T03:04:05Z"),
            tool("Bash", "Bash: ls", "ok"));
        assertEquals("Thinking…", ChatWorkingIndicator.compute("working", false, items).status);
        assertEquals("Thinking…",
            ChatWorkingIndicator.compute("working", false, Collections.emptyList()).status);
    }

    @Test
    public void runningToolNamesTheToolAndItsSummary() {
        List<ChatModels.Item> items = Arrays.asList(user("2026-01-02T03:04:05Z"),
            tool("Bash", "Bash: cargo test  --all", "running"));
        assertEquals("Running Bash · cargo test --all",
            ChatWorkingIndicator.compute("working", false, items).status);
        items = Arrays.asList(user("2026-01-02T03:04:05Z"), tool("Read", "Read", "running"));
        assertEquals("Running Read", ChatWorkingIndicator.compute("working", false, items).status);
        items = Arrays.asList(user("2026-01-02T03:04:05Z"), tool("Read", "Read foo.txt", "running"));
        assertEquals("Running Read foo.txt", ChatWorkingIndicator.compute("working", false, items).status);
    }

    @Test
    public void aRunningToolOfAnEarlierTurnIsIgnored() {
        List<ChatModels.Item> items = Arrays.asList(tool("Bash", "Bash: sleep 9", "running"),
            user("2026-01-02T03:04:05Z"), assistant());
        assertEquals("Thinking…", ChatWorkingIndicator.compute("working", false, items).status);
    }

    @Test
    public void mcpToolsUseTheShortName() {
        List<ChatModels.Item> items = Arrays.asList(user("2026-01-02T03:04:05Z"),
            tool("mcp__plugin_hm_tmux__capture-pane", "mcp__plugin_hm_tmux__capture-pane: %1", "running"));
        assertEquals("Running tmux/capture-pane · %1",
            ChatWorkingIndicator.compute("working", false, items).status);
    }

    @Test
    public void turnStartIsTheLastPromptsTimestamp() {
        List<ChatModels.Item> items = Arrays.asList(user("2026-01-02T03:04:05Z"), assistant(),
            user("2026-01-02T03:10:00.250Z"));
        assertEquals(ChatWorkingIndicator.parseTimestamp("2026-01-02T03:10:00.250Z"),
            ChatWorkingIndicator.compute("working", false, items).sinceMs);
        assertEquals(0, ChatWorkingIndicator.compute("working", false, Arrays.asList(user(null))).sinceMs);
    }

    @Test
    public void parsesTimestamps() {
        assertEquals(1767323045000L, ChatWorkingIndicator.parseTimestamp("2026-01-02T03:04:05Z"));
        assertEquals(1767323045123L, ChatWorkingIndicator.parseTimestamp("2026-01-02T03:04:05.123456789Z"));
        assertEquals(1767323045000L, ChatWorkingIndicator.parseTimestamp("2026-01-02T05:04:05+02:00"));
        assertEquals(1767323045123L, ChatWorkingIndicator.parseTimestamp("1767323045123"));
        assertEquals(1767323045000L, ChatWorkingIndicator.parseTimestamp("1767323045"));
        assertEquals(0, ChatWorkingIndicator.parseTimestamp("yesterday"));
        assertEquals(0, ChatWorkingIndicator.parseTimestamp(null));
    }

    @Test
    public void formatsElapsedTime() {
        assertEquals("0s", ChatWorkingIndicator.elapsed(-5));
        assertEquals("8s", ChatWorkingIndicator.elapsed(8999));
        assertEquals("1m 05s", ChatWorkingIndicator.elapsed(65_000));
        assertEquals("2h 03m", ChatWorkingIndicator.elapsed(2 * 3600_000L + 3 * 60_000L + 9_000));
    }

    @Test
    public void dotsPulseOneAfterTheOther() {
        // At any time the dots are in different stages, and each one rests part of the cycle
        assertTrue(ChatWorkingIndicator.dotWave(0, 0.15f) > ChatWorkingIndicator.dotWave(1, 0.15f));
        assertTrue(ChatWorkingIndicator.dotWave(1, 0.5f) > ChatWorkingIndicator.dotWave(0, 0.5f));
        assertEquals(0f, ChatWorkingIndicator.dotWave(0, 0.8f), 0f);
        for (float p = 0; p < 1; p += 0.05f) {
            float w = ChatWorkingIndicator.dotWave(2, p);
            assertTrue(w >= 0f && w <= 1f);
        }
    }

    @Test
    public void rowDescribesItselfToAccessibility() {
        Context c = org.robolectric.RuntimeEnvironment.getApplication();
        ChatWorkingIndicator.Row row = new ChatWorkingIndicator.Row(c, Color.GRAY, Color.DKGRAY);
        row.bind(new ChatWorkingIndicator.Model("Running Bash · ls", System.currentTimeMillis() - 12_000));
        assertEquals("Agent is working. Running Bash · ls", row.getContentDescription().toString());
    }

    @Test
    public void adapterShowsTheRowAtTheEndOnlyWhileWorking() {
        Context c = org.robolectric.RuntimeEnvironment.getApplication();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        List<ChatModels.Item> items = new ArrayList<>(Arrays.asList(user("2026-01-02T03:04:05Z"), assistant()));
        adapter.submitList(items);
        assertEquals(2, adapter.getItemCount());
        adapter.setAgentState("working", false);
        assertEquals(3, adapter.getItemCount());
        assertTrue(adapter.showsWorkingRow());
        adapter.upsert(tool("Bash", "Bash: ls", "running"));
        assertEquals(4, adapter.getItemCount());
        adapter.setAgentState("working", true);
        assertEquals(3, adapter.getItemCount());
        adapter.setAgentState("idle", false);
        assertEquals(3, adapter.getItemCount());
        assertEquals(false, adapter.showsWorkingRow());
    }

    /** Renders the row to PNGs in $TPP_SCREENSHOTS (light and dark); skipped when unset. */
    @Test
    public void rendersScreenshots() throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        Context c = org.robolectric.RuntimeEnvironment.getApplication();
        new File(dir).mkdirs();
        for (boolean dark : new boolean[] {false, true}) {
            int bg = dark ? 0xFF141218 : 0xFFFEF7FF;
            int pill = dark ? 0xFF2B2930 : 0xFFECE6F0;
            int muted = dark ? 0xFFCAC4D0 : 0xFF49454F;
            android.widget.LinearLayout col = new android.widget.LinearLayout(c);
            col.setOrientation(android.widget.LinearLayout.VERTICAL);
            col.setBackgroundColor(bg);
            col.setPadding(48, 24, 48, 24);
            String[] statuses = {"Thinking…", "Running Bash · cargo test --workspace"};
            for (String status : statuses) {
                ChatWorkingIndicator.Row row = new ChatWorkingIndicator.Row(c, pill, muted);
                row.bind(new ChatWorkingIndicator.Model(status, System.currentTimeMillis() - 73_000));
                android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.topMargin = 24;
                col.addView(row, lp);
            }
            col.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            col.layout(0, 0, col.getMeasuredWidth(), col.getMeasuredHeight());
            Bitmap bmp = Bitmap.createBitmap(col.getMeasuredWidth(), col.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
            col.draw(new Canvas(bmp));
            try (FileOutputStream out = new FileOutputStream(new File(dir, "working-" + (dark ? "dark" : "light") + ".png"))) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
        }
    }
}
