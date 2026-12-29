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

    private static void assertStep(int icon, String title, String detail, ChatModels.Item item) {
        ChatToolLook.Step step = ChatToolLook.step(item);
        assertEquals(icon, ChatToolLook.sort(item).icon);
        assertEquals(title, step.title);
        assertEquals(detail, step.detail);
    }

    private static ChatModels.Item bash(String id, String summary, String input) {
        return item(id, ChatModels.Kind.TOOL_CALL, "", "Bash", "Bash: " + summary, input, null, "ok");
    }

    @Test
    public void everyKindHasItsIconAndWords() {
        assertStep(R.drawable.ui_ic_tool_brain, "Thinking", "First the clock. Then", thought("a", "First the clock.\n\nThen"));
        assertStep(R.drawable.ui_ic_tool_pencil, "Edited login.rs", "/src", edit("b", "/src/login.rs", "ok"));
        assertStep(R.drawable.ui_ic_tool_pencil, "Edited a.ts", "~/app", edit("b", "/home/me/app/a.ts", "ok"));
        assertStep(R.drawable.ui_ic_tool_terminal, "Ls", "", call("d", "exec_command", "exec_command: ls", "ok"));
        assertStep(R.drawable.ui_ic_tool_wrench, "Read a.txt", "~/app", call("f", "Read", "Read: /home/me/app/a.txt", "ok"));
        assertStep(R.drawable.ui_ic_tool_wrench, "Rust", "Search: web", call("g", "mcp__plugin_hm_search__web", "search/web: rust", "ok"));
        assertStep(R.drawable.ui_ic_tool_wrench, "Start work", "Concord", call("g", "mcp__plugin_hm_concord__start_work", "hm/concord/start_work", "ok"));
        assertStep(R.drawable.ui_ic_tool_wrench, "tool", "", call("h", null, null, "ok"));
    }

    @Test
    public void aCommandHasItsPurposeFirst() {
        assertStep(R.drawable.ui_ic_tool_terminal, "Check the retries", "tail -n 5 log",
            bash("a", "Check the retries", "{\"command\":\"tail -n 5 log\\npwd\",\"description\":\"Check the retries\"}"));
        // The stream cuts long inputs
        assertStep(R.drawable.ui_ic_tool_terminal, "Check", "echo \"a && b", bash("b", "Check", "{\"command\": \"echo \\\"a && b"));
        ChatToolLook.Step bare = ChatToolLook.step(bash("c", "tail -n 5", "{\"command\":\"tail -n 5 log\"}"));
        assertEquals("tail -n 5 log", bare.title);
        assertTrue(bare.code);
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
    public void theLineSumsUp() {
        assertEquals("Thought", ChatToolLook.summary(Arrays.asList(thought("a", "x"), thought("b", "y"))).text);
        List<ChatModels.Item> items = Arrays.asList(thought("t", "x"), call("a", "Bash", "ls", "error"), call("b", "Bash", "ls", "running"),
            call("r", "Read", "f", "ok"), edit("c", "/f", "ok").withLines(30, 4), edit("d", "/f", "ok").withLines(7, 0),
            edit("e", "/g", "error").withLines(99, 99), call("m", "mcp__plugin_hm_concord__start_work", "", "ok"));
        ChatToolLook.Summary sum = ChatToolLook.summary(items);
        assertEquals("Ran 2 commands, read a file, edited 2 files, used Concord", sum.text);
        assertEquals(ChatToolLook.Sort.EDIT, sum.sort);
        assertEquals(2, sum.failed);
        assertEquals(37, sum.added);
        assertEquals(4, sum.removed);
        assertEquals("b", ChatToolLook.running(items).id);
        assertNull(ChatToolLook.running(items.subList(3, 6)));
        assertEquals("Check the retries", ChatToolLook.summary(Arrays.asList(thought("t", "x"),
            bash("a", "check the retries", "{\"command\":\"tail log\"}"))).text);
        assertEquals("Ran a command", ChatToolLook.summary(Collections.singletonList(
            bash("a", "tail log", "{\"command\":\"tail log\"}"))).text);
    }

    @Test
    public void aDiffKeepsItsLineCounts() throws Exception {
        ChatModels.Item item = ChatModels.Item.fromJson(new org.json.JSONObject(
            "{\"kind\":\"diff\",\"id\":\"d\",\"path\":\"/a\",\"diff\":\"+x\",\"status\":\"ok\",\"diffTruncated\":true,\"added\":12,\"removed\":3}"));
        assertEquals(12, item.added);
        assertEquals(3, item.removed);
        assertTrue(item.shortened);
    }

    private static Context themed() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    private static LinearLayout bind(ChatAdapter adapter, Context c, int position) {
        ChatAdapter.Holder holder = adapter.onCreateViewHolder(new FrameLayout(c), adapter.getItemViewType(position));
        adapter.onBindViewHolder(holder, position);
        return holder.container;
    }

    private static ChatModels.Item withImages(String id, String name, String input, String... urls) {
        List<ChatModels.ImageRef> images = new ArrayList<>();
        for (String url : urls) images.add(new ChatModels.ImageRef(url, url, "image/png", null));
        return new ChatModels.Item(id, ChatModels.Kind.TOOL_CALL, null, "", name,
            "Bash".equals(name) ? "Bash: ls shots" : name, input, "seen", "ok", images);
    }

    private static List<ChatModels.Item> pictureSteps() {
        return new ArrayList<>(Arrays.asList(
            withImages("p1", "Bash", "{\"command\":\"ls shots\"}", "/a", "/named"),
            withImages("p2", "Read", "{\"file_path\":\"/tmp/a.png\"}", "/a"),
            withImages("p3", "mcp__browser__browser_take_screenshot", "{}", "/b", "/a"),
            withImages("p4", "AskUserQuestion", "{}", "/asked"),
            withImages("p5", "Grep", "{}", "/found"),
            // Cut short, as the daemon sends a long input
            withImages("p6", "SendUserFile", "{\"files\":[\"/tmp/c.png\"],\"caption\":\"The \\\"new\\\" page, before and", "/c")));
    }

    @Test
    public void imagesTheAgentLookedAtOrSentStandBelowTheSteps() {
        List<ChatToolLook.Pictures> rows = ChatToolLook.pictures(pictureSteps());
        assertEquals(2, rows.size());
        assertEquals("", rows.get(0).caption);
        assertEquals(2, rows.get(0).images.size());
        assertEquals("/a", rows.get(0).images.get(0).url);
        assertEquals("/b", rows.get(0).images.get(1).url);
        assertEquals("The \"new\" page, before and", rows.get(1).caption);
        assertEquals("/c", rows.get(1).images.get(0).url);
        assertTrue(ChatToolLook.pictures(work(false)).isEmpty());
    }

    private static ChatAdapter withPictures(Context c, List<String> opened) {
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> opened.add(urls.get(i)), p -> { });
        ChatClient client = new ChatClient("http://127.0.0.1:1", null);
        int[] colors = {0xFF4E79A7, 0xFFF28E2B, 0xFF59A14F, 0xFFB07AA1, 0xFF9C755F, 0xFFE15759};
        String[] urls = {"/a", "/b", "/c", "/named", "/asked", "/found"};
        for (int i = 0; i < urls.length; i++) {
            Bitmap b = Bitmap.createBitmap(360, 240, Bitmap.Config.ARGB_8888);
            b.eraseColor(colors[i]);
            client.seedBitmap(urls[i], 720, b);
        }
        adapter.setClient(client);
        return adapter;
    }

    private static void images(View v, List<View> out) {
        if ("Image".contentEquals(v.getContentDescription() == null ? "" : v.getContentDescription())) out.add(v);
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++)
            images(((ViewGroup) v).getChildAt(i), out);
    }

    private static List<View> images(View v) {
        List<View> out = new ArrayList<>();
        images(v, out);
        return out;
    }

    @Test
    public void picturesShowOnceWithoutOpeningAStep() {
        Context c = themed();
        List<String> opened = new ArrayList<>();
        ChatAdapter adapter = withPictures(c, opened);
        adapter.submitList(pictureSteps());
        LinearLayout row = bind(adapter, c, 0);
        assertEquals(3, images(row).size());
        assertTrue(text(row), text(row).contains("The \"new\" page, before and"));
        images(row).get(2).performClick();
        assertEquals(Collections.singletonList("/c"), opened);

        // The opened steps do not show them again; what a command only names is in its own step
        described(row, ChatToolLook.summary(pictureSteps()).text).performClick();
        row = bind(adapter, c, 0);
        assertEquals(3, images(row).size());
        described(row, ChatToolLook.step(pictureSteps().get(0)).title).performClick();
        row = bind(adapter, c, 0);
        assertEquals(5, images(row).size());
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

    private static List<ChatModels.Item> work(boolean running) {
        return new ArrayList<>(Arrays.asList(
            thought("t1", "The login test compares local time with UTC, so it only fails where the zone differs."),
            item("c1", ChatModels.Kind.TOOL_CALL, "", "Bash", "Bash: Run the login tests",
                "{\"command\":\"cargo test login\",\"description\":\"Run the login tests\"}",
                "running 1 test\ntest login ... ok", "ok"),
            call("c2", "mcp__plugin_hm_search__web", "search/web: rust chrono utc", "ok"),
            edit("d1", "/home/me/project/crates/server/src/session/login.rs", "ok").withLines(37, 4),
            item("c3", ChatModels.Kind.TOOL_CALL, "", "Write", "Write: notes.md", null, "Couldn't write file", "error"),
            call("c4", "Bash", "Bash: cargo clippy --all-targets --workspace", running ? "running" : "ok")));
    }

    @Test
    public void aTapOpensTheLineAndThenAStep() {
        Context c = themed();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        adapter.submitList(work(true));
        assertTrue(described(bind(adapter, c, 0), "Running: Cargo clippy") != null);
        adapter.submitList(work(false));
        LinearLayout row = bind(adapter, c, 0);
        View over = described(row, "Ran 2 commands, used Search, edited 2 files, 1 failed, 37 lines added, 4 removed");
        assertTrue(text(row), over != null && over.getMinimumHeight() > 0);
        assertNull(described(row, "Thinking"));
        over.performClick();
        row = bind(adapter, c, 0);
        assertTrue(described(row, "Thinking, The login test") != null);
        assertTrue(described(row, "Wrote notes.md, failed") != null);
        assertTrue(text(row), text(row).contains("\u23bf  Couldn't write file"));
        described(row, "Run the login tests, cargo test login").performClick();
        row = bind(adapter, c, 0);
        assertTrue(text(row), text(row).contains("cargo test login"));
        assertTrue("said once", !text(row).contains("description:"));
        assertTrue(text(row), text(row).contains("test login ... ok"));
    }

    @Test
    public void anEmptyThoughtIsNoStep() {
        Context c = themed();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        adapter.submitList(new ArrayList<>(Arrays.asList(thought("t", " "), call("c", "Bash", "Bash: ls", "ok"))));
        assertEquals(1, adapter.getItemCount());
        assertTrue(described(bind(adapter, c, 0), "Ls") != null);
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
            ChatAdapter pictures = withPictures(c, new ArrayList<>());
            pictures.setTypography(null, sp);
            pictures.submitList(pictureSteps());
            col.addView(bind(pictures, c, 0));
            for (int open = 0; open < 2; open++) {
                ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
                adapter.setTypography(null, sp);
                List<ChatModels.Item> items = new ArrayList<>();
                items.add(item("a0", ChatModels.Kind.ASSISTANT, "I will look at the test first.", null, null, null, null, null));
                items.addAll(work(false));
                items.add(item("a1", ChatModels.Kind.ASSISTANT, "It compares **local time** with UTC.", null, null, null, null, null));
                items.add(call("s", "Read", "Read: Cargo.toml", "ok"));
                adapter.submitList(items);
                if (open == 1) {
                    described(bind(adapter, c, 1), "Ran 2").performClick();
                    described(bind(adapter, c, 1), "Run the login").performClick();
                    described(bind(adapter, c, 1), "Edited login").performClick();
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
