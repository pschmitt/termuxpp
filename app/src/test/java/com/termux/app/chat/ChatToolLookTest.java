package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.termux.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The steps between two messages: words, icons, grouping and looks (made-up data). */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatToolLookTest {

    private static ChatModels.Item item(String id, ChatModels.Kind kind, String text, String name, String summary,
                                        String input, String output, String status) {
        return new ChatModels.Item(id, kind, null, text, name, summary, input, output, status, Collections.emptyList());
    }

    private static ChatModels.Item call(String id, String name, String summary, String status) {
        return item(id, ChatModels.Kind.TOOL_CALL, "", name, summary, null, null, status);
    }

    private static ChatModels.Item thought(String id, String text) {
        return item(id, ChatModels.Kind.THINKING, text, null, null, null, null, null);
    }

    private static ChatModels.Item edit(String id, String path, String status) {
        return item(id, ChatModels.Kind.DIFF, "@@ -1 +1 @@\n-old\n+new", path, null, null, null, status);
    }

    private static void assertStep(int icon, String name, String detail, ChatModels.Item item) {
        ChatToolLook.Step step = ChatToolLook.step(item);
        assertEquals(icon, step.icon);
        assertEquals(name, step.name);
        assertEquals(detail, step.detail);
    }

    @Test
    public void everyKindHasItsIconAndWords() {
        assertStep(R.drawable.ui_ic_tool_brain, "Thinking", "First the clock. Then", thought("a", "First the clock.\n\nThen"));
        assertStep(R.drawable.ui_ic_tool_pencil, "Edit", "/src/login.rs", edit("b", "/src/login.rs", "ok"));
        assertStep(R.drawable.ui_ic_tool_terminal, "Bash", "cargo test", call("c", "Bash", "Bash: cargo test", "ok"));
        assertStep(R.drawable.ui_ic_tool_terminal, "exec_command", "ls", call("d", "exec_command", "exec_command: ls", "ok"));
        assertStep(R.drawable.ui_ic_tool_terminal, "run_command", "ls", call("e", "default_api:run_command", "run_command: ls", "ok"));
        assertStep(R.drawable.ui_ic_tool_wrench, "Read", "a.txt", call("f", "Read", "Read: a.txt", "ok"));
        assertStep(R.drawable.ui_ic_tool_wrench, "search/web", "rust", call("g", "mcp__plugin_hm_search__web", "search/web: rust", "ok"));
        assertStep(R.drawable.ui_ic_tool_wrench, "tool", "", call("h", null, null, "ok"));
    }

    @Test
    public void theNameIsNotSaidTwice() {
        assertEquals("cargo test", ChatToolLook.brief("Bash", "Bash: cargo test"));
        assertEquals("", ChatToolLook.brief("TodoWrite", "TodoWrite"));
        assertEquals("note: keep", ChatToolLook.brief("Bash", "note: keep"));
        assertEquals("Read file.txt", ChatToolLook.brief("view", "Read file.txt"));
    }

    @Test
    public void aCommandIsShownAsSuchAndLosesNothing() {
        ChatToolLook.Command c = ChatToolLook.command("Bash", "{\"command\":\"cargo test\",\"timeout\":5000}");
        assertEquals("cargo test", c.text);
        assertEquals("timeout: 5000", c.rest);
        assertEquals("ls -a", ChatToolLook.command("exec_command", "{\"cmd\":[\"bash\",\"-lc\",\"ls -a\"]}").text);
        assertEquals("git status", ChatToolLook.command("shell", "{\"command\":[\"git\",\"status\"]}").text);
        // Cut short, or another tool: as it came
        assertEquals("{\"command\":\"car", ChatToolLook.command("Bash", "{\"command\":\"car").text);
        assertEquals("{\"command\":\"x\"}", ChatToolLook.command("Read", "{\"command\":\"x\"}").text);
    }

    @Test
    public void thePillCounts() {
        assertEquals("Thinking", ChatToolLook.summary(Arrays.asList(thought("a", "x"), thought("b", "y"))));
        assertEquals("1 tool call, 1 edit", ChatToolLook.summary(Arrays.asList(thought("a", "x"),
            call("b", "Bash", "ls", "ok"), edit("c", "f", "ok"))));
        List<ChatModels.Item> items = Arrays.asList(call("a", "Bash", "ls", "error"), call("b", "Read", "f", "running"),
            edit("c", "f", "ok"), edit("d", "g", "error"));
        assertEquals("2 tool calls, 2 edits, 2 failed", ChatToolLook.summary(items));
        assertEquals("b", ChatToolLook.running(items).id);
        assertNull(ChatToolLook.running(items.subList(2, 4)));
    }

    private static Context themed() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    private static LinearLayout bind(ChatAdapter adapter, Context c, int position) {
        ChatAdapter.Holder holder = adapter.onCreateViewHolder(new FrameLayout(c), adapter.getItemViewType(position));
        adapter.onBindViewHolder(holder, position);
        return holder.container;
    }

    private static View described(View v, String start) {
        CharSequence d = v.getContentDescription();
        if (d != null && d.toString().startsWith(start)) return v;
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
            View found = described(((ViewGroup) v).getChildAt(i), start);
            if (found != null) return found;
        }
        return null;
    }

    private static String text(View v) {
        StringBuilder all = new StringBuilder();
        if (v instanceof TextView) all.append(((TextView) v).getText()).append('\n');
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++)
            all.append(text(((ViewGroup) v).getChildAt(i)));
        return all.toString();
    }

    private static List<ChatModels.Item> work() {
        return new ArrayList<>(Arrays.asList(
            thought("t1", "The login test compares local time with UTC, so it only fails where the zone differs."),
            item("c1", ChatModels.Kind.TOOL_CALL, "", "Bash", "Bash: cargo test login",
                "{\"command\":\"cargo test login\",\"description\":\"Run the login tests\"}",
                "running 1 test\ntest login ... ok", "ok"),
            call("c2", "mcp__plugin_hm_search__web", "search/web: rust chrono utc", "ok"),
            edit("d1", "/home/me/project/crates/server/src/session/login.rs", "ok"),
            item("c3", ChatModels.Kind.TOOL_CALL, "", "Write", "Write: notes.md", null, "Couldn't write file", "error"),
            call("c4", "Bash", "Bash: cargo clippy --all-targets --workspace", "running")));
    }

    @Test
    public void aTapOpensThePillAndThenAStep() {
        Context c = themed();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        adapter.submitList(work());
        LinearLayout row = bind(adapter, c, 0);
        View pill = described(row, "4 tool calls, 1 edit, 1 failed, running cargo clippy");
        assertTrue(text(row), pill != null && pill.getMinimumHeight() > 0);
        assertNull(described(row, "Thinking"));
        pill.performClick();
        row = bind(adapter, c, 0);
        assertTrue(described(row, "Thinking, The login test") != null);
        assertTrue(described(row, "Write, notes.md, failed") != null);
        assertTrue(text(row), text(row).contains("\u23bf  Couldn't write file"));
        described(row, "Bash, cargo test login").performClick();
        row = bind(adapter, c, 0);
        assertTrue(text(row), text(row).contains("description: Run the login tests"));
        assertTrue(text(row), text(row).contains("test login ... ok"));
    }

    @Test
    public void anEmptyThoughtIsNoStep() {
        Context c = themed();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        adapter.submitList(new ArrayList<>(Arrays.asList(thought("t", " "), call("c", "Bash", "Bash: ls", "ok"))));
        assertEquals(1, adapter.getItemCount());
        assertTrue(described(bind(adapter, c, 0), "Bash, ls") != null);
        adapter.submitList(new ArrayList<>(Collections.singletonList(thought("t", ""))));
        assertEquals(0, adapter.getItemCount());
    }

    @Test
    @Config(qualifiers = "xhdpi")
    public void light() throws Exception { render("light"); }

    @Test
    @Config(qualifiers = "night-xhdpi")
    public void dark() throws Exception { render("dark"); }

    private void render(String mode) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        for (float sp : new float[] {16f, 24f}) {
            Context c = themed();
            LinearLayout col = new LinearLayout(c);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setBackgroundColor(ContextCompat.getColor(c, R.color.ui_surface));
            for (int open = 0; open < 2; open++) {
                ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
                adapter.setTypography(null, sp);
                List<ChatModels.Item> items = new ArrayList<>();
                items.add(item("a0", ChatModels.Kind.ASSISTANT, "I will look at the test first.", null, null, null, null, null));
                items.addAll(work());
                items.add(item("a1", ChatModels.Kind.ASSISTANT, "It compares **local time** with UTC.", null, null, null, null, null));
                items.add(call("s", "Read", "Read: Cargo.toml", "ok"));
                adapter.submitList(items);
                if (open == 1) {
                    described(bind(adapter, c, 1), "4 tool calls").performClick();
                    described(bind(adapter, c, 1), "Bash, cargo test").performClick();
                    described(bind(adapter, c, 1), "Edit").performClick();
                }
                for (int i = 0; i < 4; i++) col.addView(bind(adapter, c, i));
            }
            int w = Math.round(390 * c.getResources().getDisplayMetrics().density);
            col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            col.layout(0, 0, w, col.getMeasuredHeight());
            Bitmap bmp = Bitmap.createBitmap(w, col.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
            col.draw(new Canvas(bmp));
            try (FileOutputStream out = new FileOutputStream(new File(dir, "chat-tools-" + (int) sp + "sp-" + mode + ".png"))) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
        }
    }
}
