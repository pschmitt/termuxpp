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
        assertEquals("0:00", ChatWorkingIndicator.elapsed(-5));
        assertEquals("0:08", ChatWorkingIndicator.elapsed(8999));
        assertEquals("0:42", ChatWorkingIndicator.elapsed(42_000));
        assertEquals("1:05", ChatWorkingIndicator.elapsed(65_000));
        assertEquals("2:03:09", ChatWorkingIndicator.elapsed(2 * 3600_000L + 3 * 60_000L + 9_000));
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
        ChatWorkingIndicator.Row row = new ChatWorkingIndicator.Row(c, Color.DKGRAY);
        row.bind(new ChatWorkingIndicator.Model("Running Bash · ls", System.currentTimeMillis() - 12_000));
        assertEquals("Agent is working. Running Bash · ls", row.getContentDescription().toString());
    }

    @Test
    public void rowIsAPlainLineOfDotsAndLabelWithoutBackground() {
        Context c = org.robolectric.RuntimeEnvironment.getApplication();
        float d = c.getResources().getDisplayMetrics().density;
        ChatWorkingIndicator.Row row = new ChatWorkingIndicator.Row(c, Color.DKGRAY);
        row.bind(new ChatWorkingIndicator.Model("Running Bash · cargo test", System.currentTimeMillis() - 42_000));
        assertNull(row.getBackground());
        assertEquals(0, row.getPaddingLeft() + row.getPaddingTop() + row.getPaddingRight() + row.getPaddingBottom());
        assertEquals(2, row.getChildCount());
        View dots = row.getChildAt(0);
        assertTrue(dots instanceof ChatWorkingIndicator.Dots);
        android.widget.TextView label = (android.widget.TextView) row.getChildAt(1);
        assertEquals("Running Bash · cargo test · 0:42", label.getText().toString());
        assertEquals("Running Bash · cargo test · 0:42", row.label());
        assertEquals(13f, label.getTextSize() / c.getResources().getDisplayMetrics().scaledDensity, 0.01f);
        assertEquals(Color.DKGRAY, label.getCurrentTextColor());
        assertNull(label.getBackground());
        // Three 6dp dots with a 6dp gap: 30dp wide, 6dp high; the label starts 10dp after them
        dots.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        assertEquals(Math.round(3 * 6 * d + 2 * 6 * d), dots.getMeasuredWidth(), 1);
        assertEquals(Math.round(6 * d), dots.getMeasuredHeight(), 1);
        assertEquals(Math.round(10 * d),
            ((android.widget.LinearLayout.LayoutParams) label.getLayoutParams()).getMarginStart());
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

    /** Renders a chat with the row at its end to PNGs in $TPP_SCREENSHOTS; skipped when unset. */
    @Test
    public void rendersScreenshotsLight() throws Exception {
        render("light");
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "night")
    public void rendersScreenshotsDark() throws Exception {
        render("dark");
    }

    private void render(String mode) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        {
            for (boolean tool : new boolean[] {false, true}) {
                Context c = new androidx.appcompat.view.ContextThemeWrapper(
                    org.robolectric.RuntimeEnvironment.getApplication(),
                    com.termux.R.style.Theme_TermuxApp_DayNight_NoActionBar);
                ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
                List<ChatModels.Item> items = new ArrayList<>(Arrays.asList(
                    new ChatModels.Item("u", ChatModels.Kind.USER, "2026-01-02T03:04:05Z", "Run the tests", null, null,
                        null, null, null, Collections.emptyList()),
                    new ChatModels.Item("a", ChatModels.Kind.ASSISTANT, null,
                        "Sure. I will run the whole workspace suite and report what fails.", null, null, null, null,
                        null, Collections.emptyList())));
                if (tool) items.add(tool("Bash", "Bash: cargo test", "running"));
                adapter.submitList(items);
                adapter.setAgentState("working", false, System.currentTimeMillis() - (tool ? 42_000 : 7_000));
                int w = 1080;
                android.widget.FrameLayout holderParent = new android.widget.FrameLayout(c);
                androidx.recyclerview.widget.RecyclerView rv = new androidx.recyclerview.widget.RecyclerView(c);
                rv.setLayoutManager(new androidx.recyclerview.widget.LinearLayoutManager(c));
                rv.setAdapter(adapter);
                rv.setBackgroundColor(androidx.core.content.ContextCompat.getColor(c, com.termux.R.color.ui_surface));
                holderParent.addView(rv);
                int h = 520;
                holderParent.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
                holderParent.layout(0, 0, w, h);
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                holderParent.draw(new Canvas(bmp));
                try (FileOutputStream out = new FileOutputStream(new File(dir,
                    "working-" + (tool ? "tool-" : "thinking-") + mode + ".png"))) {
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
                }
            }
        }
    }

    @Test
    public void compactingReadsSoAndCountsFromItsStart() {
        List<ChatModels.Item> items = Arrays.asList(user("2026-01-02T03:04:05Z"), assistant());
        ChatWorkingIndicator.Model m = ChatWorkingIndicator.compute("idle", false, items, 0, 0, 5000);
        assertNotNull("a compaction is work, also with no turn running", m);
        assertEquals("Compacting conversation…", m.status);
        assertEquals(5000, m.sinceMs);
        assertEquals("Compacting conversation…",
            ChatWorkingIndicator.compute("working", false, items, 7000, 8000, 5000).status);
        // The approval bar covers a dialog; without a compaction nothing changes
        assertNull(ChatWorkingIndicator.compute("working", true, items, 0, 0, 5000));
        assertNull(ChatWorkingIndicator.compute("idle", false, items, 0, 0, 0));
        assertEquals("Thinking…", ChatWorkingIndicator.compute("working", false, items, 0, 0, 0).status);
    }
}
