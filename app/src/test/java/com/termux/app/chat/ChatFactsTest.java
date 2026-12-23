package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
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
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;

/**
 * The facts every agent's session carries the same way: queue size, usage limit, model and effort, context share
 * and cost, background tasks. Parsing is tolerant (absent means unknown); the screenshots use made-up data.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
public class ChatFactsTest {
    private static final ChatHeader.Listener NONE = new ChatHeader.Listener() {
        @Override public void onMenu() { }
        @Override public void onDetails() { }
        @Override public void onTerminal() { }
    };

    private static Context themed() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    private static ChatModels.Session session(String agent, String extra) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject("{\"id\":\"s\",\"agent\":\"" + agent
            + "\",\"tmuxSession\":\"m\",\"windowId\":\"@1\",\"windowIndex\":3,\"windowName\":\"refactor\","
            + "\"paneId\":\"%1\",\"cwd\":\"/x\"" + extra + "}")).withEndpoint("fnuc", "http://fnuc");
    }

    private static final String FACTS = ",\"model\":\"gpt-5.5\",\"effort\":\"high\",\"queueSize\":2,"
        + "\"permissionMode\":\"acceptEdits\","
        + "\"tokens\":{\"total\":183000,\"context\":71000,\"window\":258000,\"contextPercent\":28,\"cost\":1.234},"
        + "\"limitHit\":{\"since\":1766240000,\"resetsAt\":1766250000},"
        + "\"tasks\":[{\"id\":\"p1\",\"kind\":\"shell\",\"label\":\"npm run dev\",\"status\":\"running\","
        + "\"startedAt\":1766240000000}]";

    @Test
    public void sessionParsesTheFactsAndToleratesTheirAbsence() throws Exception {
        ChatModels.Session s = session("codex", FACTS);
        assertEquals("high", s.effort);
        assertEquals(2, s.queueSize);
        assertEquals(28, s.tokens.contextPercent);
        assertEquals(1.234, s.tokens.cost, 1e-9);
        assertEquals(1766250000_000L, s.limitHit.resetsAtMs);
        assertEquals(1, s.tasks.size());
        // The copies keep them
        assertEquals(2, s.withWindowIndex(4).queueSize);
        assertEquals(s.limitHit, s.withId("t").limitHit);

        ChatModels.Session bare = session("opencode", "");
        assertNull(bare.effort);
        assertEquals(0, bare.queueSize);
        assertNull(bare.limitHit);
        assertNull(bare.tokens);
        // Malformed or empty pieces are unknown, not errors
        ChatModels.Session odd = session("claude", ",\"tokens\":{},\"limitHit\":{},\"queueSize\":-3");
        assertNull(odd.tokens);
        assertEquals(0, odd.queueSize);
        assertEquals(0, odd.limitHit.resetsAtMs);
        // A cost alone, or a share alone, is still shown
        assertEquals("$0.50", ChatConversationSheet.contextSummary(
            ChatModels.Tokens.fromJson(new JSONObject("{\"cost\":0.5}"))));
        assertEquals("12% used", ChatConversationSheet.contextSummary(
            ChatModels.Tokens.fromJson(new JSONObject("{\"contextPercent\":12}"))));
        assertNull(ChatConversationSheet.contextSummary(null));
        assertEquals("102k tokens", ChatConversationSheet.contextSummary(
            ChatModels.Tokens.fromJson(new JSONObject("{\"context\":102345}"))));
        assertEquals("40% used", ChatConversationSheet.contextSummary(
            ChatModels.Tokens.fromJson(new JSONObject("{\"contextPercent\":40,\"context\":80000}"))));
        assertEquals("1.2M", ChatConversationSheet.compactTokens(1_234_567));
        assertEquals("9.5k", ChatConversationSheet.compactTokens(9_500));
        assertEquals("2k", ChatConversationSheet.compactTokens(2_000));
    }

    @Test
    public void theLimitCardNamesTheResetTime() {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        long now = 1766240000_000L;
        assertEquals("Usage limit reached \u00b7 resets 15:13",
            ChatLimit.title(new ChatModels.LimitHit(now, now + 3_600_000, null, null), now, utc));
        String today = ChatLimit.title(new ChatModels.LimitHit(now, now + 600_000, null, null), now, utc);
        assertTrue(today, today.matches("Usage limit reached \u00b7 resets \\d\\d:\\d\\d"));
        String later = ChatLimit.title(new ChatModels.LimitHit(now, now + 3 * 86_400_000L, null, null), now, utc);
        assertTrue(later, later.matches("Usage limit reached \u00b7 resets \\p{L}+ \\d\\d:\\d\\d"));
        assertEquals("Usage limit reached", ChatLimit.title(new ChatModels.LimitHit(now, 0, null, null), now, utc));
        assertNull(ChatLimit.body(new ChatModels.LimitHit(now, 0, null, null)));
        assertEquals("The agent will not resume by itself.",
            ChatLimit.body(new ChatModels.LimitHit(now, 0, null, "stale")));
        assertEquals("Weekly limit", ChatLimit.body(new ChatModels.LimitHit(now, 0, "Weekly limit", "stale")));
    }

    @Test
    public void besideTheComposersRunRowTheRowOnlyShowsTheQueue() {
        Context c = themed();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        adapter.submitList(new ArrayList<>(java.util.Arrays.asList(
            new ChatModels.Item("u", ChatModels.Kind.USER, "2026-01-02T03:04:05Z", "Run the tests", null, null,
                null, null, null, Collections.emptyList()),
            new ChatModels.Item("t", ChatModels.Kind.TOOL_CALL, "2026-01-02T03:04:06Z", "", "Bash",
                "Bash: cargo test", "{\"command\":\"cargo test\"}", null, "running", Collections.emptyList()))));
        adapter.setAgentState("working", false, System.currentTimeMillis() - 5_000);
        assertEquals(false, adapter.showsWorkingRow());
        adapter.setQueueSize(2);
        ViewGroup row = bindLast(adapter, c);
        ChatWorkingIndicator.Row indicator = (ChatWorkingIndicator.Row) row.getChildAt(0);
        assertEquals("2 queued", indicator.queuedNote());
        assertEquals("2 queued", indicator.getContentDescription());
        for (int i = 0; i < 2; i++)
            assertEquals("the command is in the composer", android.view.View.GONE,
                indicator.getChildAt(i).getVisibility());
    }

    @Test
    public void theWorkingRowShowsTheQueue() {
        Context c = themed();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        adapter.submitList(new ArrayList<>(Collections.singletonList(
            new ChatModels.Item("u", ChatModels.Kind.USER, "2026-01-02T03:04:05Z", "Run the tests", null, null,
                null, null, null, Collections.emptyList()))));
        adapter.setAgentState("working", false, System.currentTimeMillis() - 5_000);
        adapter.setQueueSize(2);
        ViewGroup row = bindLast(adapter, c);
        ChatWorkingIndicator.Row indicator = (ChatWorkingIndicator.Row) row.getChildAt(0);
        assertEquals("\u00b7 2 queued", indicator.queuedNote());
        // A change reaches the row that is shown, without rebinding it
        adapter.setQueueSize(0);
        assertEquals("", indicator.queuedNote());
        adapter.setQueueSize(1);
        assertEquals("\u00b7 1 queued", indicator.queuedNote());
    }

    private static ViewGroup bindLast(ChatAdapter adapter, Context c) {
        FrameLayout parent = new FrameLayout(c);
        ChatAdapter.Holder holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(adapter.getItemCount() - 1));
        adapter.onBindViewHolder(holder, adapter.getItemCount() - 1);
        return (ViewGroup) holder.itemView;
    }

    @Test
    public void modelAndEffortShareTheMetaLine() throws Exception {
        ChatHeader h = new ChatHeader(themed(), 0xFFFFFFFF, 0xFF0000FF, NONE);
        h.bind(session("codex", FACTS), "idle");
        List<TextView> all = texts(h.view(), new ArrayList<>());
        assertEquals("fnuc \u00b7 gpt-5.5 \u00b7 high", all.get(1).getText().toString());
    }

    @Test
    public void theSheetShowsContextShareAndCostForAnyAgent() throws Exception {
        for (String agent : new String[] {"claude", "codex", "opencode"}) {
            Context c = themed();
            ChatConversationSheet.Content content = ChatConversationSheet.build(c, new BottomSheetDialog(c),
                session(agent, FACTS), 0xFF5E81AC, null, () -> { }, () -> { });
            List<String> t = ChatPaceSheetTest.texts(content.view, new ArrayList<>());
            assertTrue(agent + t, t.contains("Context"));
            assertTrue(agent + t, t.contains("28% used \u00b7 $1.23"));
        }
        Context c = themed();
        List<String> none = ChatPaceSheetTest.texts(ChatConversationSheet.build(c, new BottomSheetDialog(c),
            session("agy", ""), 0xFF5E81AC, null, () -> { }, () -> { }).view, new ArrayList<>());
        assertFalse(none.toString(), none.contains("Context"));
    }

    @Test
    public void backgroundTasksOfCodexAndOpenCodeLandInTheShellSection() throws Exception {
        for (String agent : new String[] {"codex", "opencode"}) {
            List<ChatActivityFormat.Section> sections = ChatActivityFormat.sections(session(agent, FACTS).tasks);
            assertEquals(1, sections.size());
            assertEquals("shell", sections.get(0).kind);
            assertEquals("npm run dev", sections.get(0).running.get(0).label);
        }
    }

    // -- screenshots ------------------------------------------------------------------------------------------

    private static List<TextView> texts(View v, List<TextView> out) {
        if (v instanceof TextView) out.add((TextView) v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) texts(g.getChildAt(i), out);
        }
        return out;
    }

    private static File dir() {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return null;
        File d = new File(dir);
        d.mkdirs();
        return d;
    }

    private static void save(View v, int w, int h, File dir, String name) throws Exception {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            h > 0 ? View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
                : View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int height = h > 0 ? h : v.getMeasuredHeight();
        v.layout(0, 0, w, height);
        Bitmap bmp = Bitmap.createBitmap(w, height, Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(bmp));
        try (FileOutputStream out = new FileOutputStream(new File(dir, name))) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    /** The conversation end for one agent: working row with its queue note, then the limit card. */
    private void renderConversation(String mode, String agent, String model) throws Exception {
        File dir = dir();
        if (dir == null) return;
        Context c = themed();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        adapter.submitList(new ArrayList<>(Arrays.asList(
            new ChatModels.Item("u", ChatModels.Kind.USER, "2026-01-02T03:04:05Z", "Run the tests and fix what fails",
                null, null, null, null, null, Collections.emptyList()),
            new ChatModels.Item("a", ChatModels.Kind.ASSISTANT, null,
                "Running the whole suite first, then I will look at the failures one by one.", null, null, null,
                null, null, Collections.emptyList()))));
        adapter.setAgentState("working", false, System.currentTimeMillis() - 73_000);
        adapter.setQueueSize(2);

        int surface = ContextCompat.getColor(c, R.color.ui_surface);
        int fg = ContextCompat.getColor(c, R.color.ui_on_surface);
        LinearLayout column = new LinearLayout(c);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setBackgroundColor(surface);
        RecyclerView rv = new RecyclerView(c);
        rv.setLayoutManager(new LinearLayoutManager(c));
        rv.setAdapter(adapter);
        column.addView(rv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 520));

        ChatNoticeCard card = new ChatNoticeCard(c, surface, fg, 0xFF8A7CFF);
        card.setFontSize(16f);
        long now = System.currentTimeMillis();
        ChatModels.LimitHit limit = new ChatModels.LimitHit(now - 60_000, now + 2 * 3_600_000 + 17 * 60_000L,
            null, null);
        card.show(ChatNoticeCard.Kind.WARNING, ChatLimit.title(limit, now, TimeZone.getDefault()),
            ChatLimit.body(limit), new ArrayList<>(), null);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(36, 12, 36, 36);
        column.addView(card.root, lp);
        assertNotNull(card.title.getText());
        save(column, 1080, 0, dir, "facts-conversation-" + agent + "-" + mode + ".png");
    }

    private void renderSheets(String mode) throws Exception {
        File dir = dir();
        if (dir == null) return;
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        for (String agent : new String[] {"claude", "codex", "opencode"}) {
            ChatModels.Session s = session(agent, FACTS);
            ChatConversationSheet.show(activity, s, 0xFF5E81AC, null, cb -> { }, all -> { }, () -> { }, () -> { });
            snapshotDialog(activity, dir, "facts-info-" + agent + "-" + mode + ".png");
        }
        ChatActivitySheet.show(activity, new ChatClient("http://127.0.0.1:1", null), "s",
            session("codex", FACTS).tasks, 0xFF5E81AC);
        snapshotDialog(activity, dir, "facts-activity-codex-" + mode + ".png");
    }

    private static void snapshotDialog(Activity activity, File dir, String name) throws Exception {
        BottomSheetDialog dialog = (BottomSheetDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        View decor = dialog.getWindow().getDecorView();
        save(decor, activity.getResources().getDisplayMetrics().widthPixels,
            activity.getResources().getDisplayMetrics().heightPixels, dir, name);
    }

    private void renderHeader(String mode) throws Exception {
        File dir = dir();
        if (dir == null) return;
        Context c = themed();
        LinearLayout column = new LinearLayout(c);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setBackgroundColor(ContextCompat.getColor(c, R.color.ui_surface));
        for (String agent : new String[] {"claude", "codex", "opencode"}) {
            ChatHeader h = new ChatHeader(c, ContextCompat.getColor(c, R.color.ui_surface), 0xFF5E81AC, NONE);
            h.bind(session(agent, FACTS), "working");
            column.addView(h.view());
        }
        save(column, 1080, 0, dir, "facts-header-" + mode + ".png");
    }

    @Test
    public void rendersScreenshotsLight() throws Exception {
        renderConversation("light", "codex", "gpt-5.5");
        renderHeader("light");
        renderSheets("light");
    }

    @Test
    @Config(qualifiers = "night")
    public void rendersScreenshotsDark() throws Exception {
        renderConversation("dark", "codex", "gpt-5.5");
        renderHeader("dark");
        renderSheets("dark");
    }
}
