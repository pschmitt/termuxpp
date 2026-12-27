package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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

import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.termux.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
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
import java.util.concurrent.atomic.AtomicInteger;

/** The composer's run row: when it shows, what it says, what its buttons do, how it looks. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatRunRowTest {
    private static final int ACCENT = 0xFFD97757;

    private final AtomicInteger toBackground = new AtomicInteger();
    private final AtomicInteger openRunning = new AtomicInteger();

    private static Context context() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    private ChatComposerBar bar(Context c) {
        int surface = ContextCompat.getColor(c, R.color.ui_surface);
        int fg = ContextCompat.getColor(c, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(c, R.color.ui_on_surface_variant);
        ChatComposerBar bar = new ChatComposerBar(c, surface, fg, muted, ACCENT, new ChatComposerBar.Listener() {
            @Override public void onAttach() { }
            @Override public void onVoice() { }
            @Override public void onSend() { }
            @Override public void onStop() { }
        });
        bar.setRunListener(new ChatRunRow.Listener() {
            @Override public void onSendToBackground() { toBackground.incrementAndGet(); }
            @Override public void onOpenRunning() { openRunning.incrementAndGet(); }
        });
        return bar;
    }

    private static int measuredHeight(View v, int widthPx) {
        v.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        return v.getMeasuredHeight();
    }

    @Test
    public void goneWithoutTakingSpaceWhileNothingRuns() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        int idle = measuredHeight(bar.pill, 1080);
        assertEquals(View.GONE, bar.runRow.getVisibility());
        bar.setRunning(null, false);
        assertEquals(View.GONE, bar.runRow.getVisibility());
        assertEquals(idle, measuredHeight(bar.pill, 1080));

        bar.setRunning("cargo test --workspace", false);
        assertEquals(View.VISIBLE, bar.runRow.getVisibility());
        assertTrue(measuredHeight(bar.pill, 1080) >= idle + Math.round(44 * c.getResources().getDisplayMetrics().density));

        bar.setRunning(null, false);
        assertEquals(View.GONE, bar.runRow.getVisibility());
        assertEquals(idle, measuredHeight(bar.pill, 1080));
    }

    @Test
    public void foregroundCommandShowsTheBackgroundButtonOnlyWhenTheDaemonSaysSo() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        bar.setRunning("cargo test --workspace", false);
        ChatRunRow row = bar.runRow;
        assertEquals("cargo test --workspace", row.commandText());
        assertFalse(row.showsBackgroundButton());

        bar.setRunning("cargo test --workspace", true);
        assertTrue(row.showsBackgroundButton());
        assertEquals("Send to background", row.backgroundButton().getContentDescription().toString());
        float d = c.getResources().getDisplayMetrics().density;
        measuredHeight(bar.pill, 1080);
        assertEquals(Math.round(44 * d), row.backgroundButton().getMeasuredWidth());
        assertTrue(row.backgroundButton().getMeasuredHeight() >= Math.round(44 * d));
        row.backgroundButton().performClick();
        assertEquals(1, toBackground.get());

        bar.setRunning("cargo test --workspace", false);
        assertFalse(row.showsBackgroundButton());
    }

    @Test
    public void tappingTheCommandOpensItsEntry() {
        ChatComposerBar bar = bar(context());
        bar.setRunning("ls", false);
        bar.runRow.commandView().performClick();
        assertEquals(1, openRunning.get());
    }

    @Test
    public void theWorkingRowStaysWhileTheComposerShowsTheCommand() {
        Context c = context();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        AtomicInteger changes = new AtomicInteger();
        adapter.setRunListener(changes::incrementAndGet);
        adapter.submitList(conversation());
        int rows = adapter.getItemCount();
        adapter.setAgentState("working", false, System.currentTimeMillis() - 42_000);
        assertEquals("cargo test --workspace", adapter.workingModel().command);
        // One indicator that moves, at the end of the list, whatever the composer shows
        assertTrue(adapter.showsWorkingRow());
        assertEquals(rows + 1, adapter.getItemCount());
        int n = changes.get();
        adapter.setCanBackground(true);
        assertTrue(adapter.canBackground());
        assertEquals(n + 1, changes.get());
        adapter.setCanBackground(true);
        assertEquals(n + 1, changes.get());
        adapter.setQueueSize(2);
        assertEquals(rows + 1, adapter.getItemCount());

        adapter.setAgentState("idle", false);
        assertEquals(null, adapter.workingModel());
        assertFalse(adapter.showsWorkingRow());
    }

    /** A background command's notice that wraps: its dot stands on the first line, at any font size. */
    @Test
    public void aTaskNoticesDotIsOnTheFirstLine() throws Exception {
        Context c = context();
        float d = c.getResources().getDisplayMetrics().density;
        for (String status : new String[] {"ok", "failed", "stopped"}) {
            for (float sp : new float[] {12f, 16f, 28f}) {
                ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
                adapter.setTypography(null, sp);
                adapter.submitList(new ArrayList<>(Collections.singletonList(notice(status))));
                FrameLayout parent = new FrameLayout(c);
                ChatAdapter.Holder holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0));
                adapter.onBindViewHolder(holder, 0);
                View item = holder.itemView;
                int narrow = Math.round(220 * d);
                measuredHeight(item, narrow);
                item.layout(0, 0, narrow, item.getMeasuredHeight());
                ViewGroup line = (ViewGroup) ((ViewGroup) item).getChildAt(0);
                View dot = line.getChildAt(0);
                android.widget.TextView text = (android.widget.TextView) line.getChildAt(1);
                android.text.Layout layout = text.getLayout();
                assertTrue("wraps", layout.getLineCount() > 2);
                float middle = text.getTop() + text.getTotalPaddingTop()
                    + (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f;
                assertEquals(status + " at " + sp, middle, dot.getTop() + dot.getHeight() / 2f, 2 * d);
            }
        }
    }

    private static ChatModels.Item notice(String status) {
        return new ChatModels.Item("n-" + status, ChatModels.Kind.SYSTEM, null,
            "Background command \"cargo build --release --workspace --all-features 2>&1 | tee /tmp/build.log\" "
                + "completed (exit code 0)", null, null, null, null, status, Collections.emptyList());
    }

    @Test
    public void theComposerShowsTheCommandsTitle() {
        ChatWorkingIndicator.Model m = new ChatWorkingIndicator.Model(
            "Running Bash · Commit, bump, deploy, verify", 0, "cd ~/x && git commit -m y");
        assertEquals("Commit, bump, deploy, verify", ChatWorkingIndicator.runningTitle(m));
        assertEquals(null, ChatWorkingIndicator.runningTitle(new ChatWorkingIndicator.Model("Running Bash", 0)));
        assertEquals(null, ChatWorkingIndicator.runningTitle(new ChatWorkingIndicator.Model("Thinking…", 0)));
        // Thinking stays in the list, even with a stale "can background"
        assertFalse(ChatWorkingIndicator.inComposer(new ChatWorkingIndicator.Model("Thinking…", 0), true));
        assertTrue(ChatWorkingIndicator.inComposer(m, false));
    }

    @Test
    public void textFollowsTheChatFontSize() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        bar.setRunning("ls", true);
        int small = measuredHeight(bar.runRow, 1080);
        bar.setTypography(null, 28f);
        int large = measuredHeight(bar.runRow, 1080);
        assertTrue(large >= small);
        assertEquals("ls", bar.runRow.commandText());
    }

    private static List<ChatModels.Item> conversation() {
        return new ArrayList<>(Arrays.asList(
            new ChatModels.Item("u", ChatModels.Kind.USER, "2026-01-02T03:04:05Z", "Run the tests", null, null,
                null, null, null, Collections.emptyList()),
            new ChatModels.Item("a", ChatModels.Kind.ASSISTANT, null,
                "Sure. I will run the whole workspace suite and report what fails.", null, null, null, null,
                null, Collections.emptyList()),
            new ChatModels.Item("t", ChatModels.Kind.TOOL_CALL, null, "", "Bash", "Bash: cargo test",
                "{\"command\": \"cargo test --workspace\"}", null, "running", Collections.emptyList())));
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-xxhdpi")
    public void rendersScreenshotsLight() throws Exception {
        render("light");
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-night-xxhdpi")
    public void rendersScreenshotsDark() throws Exception {
        render("dark");
    }

    /** Made-up conversation to PNGs in $TPP_SCREENSHOTS; skipped when unset. */
    private void render(String mode) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        String[] names = {"foreground", "idle"};
        for (float sp : new float[] {16f, 22f}) {
            for (String name : names) {
                Context c = context();
                float d = c.getResources().getDisplayMetrics().density;
                int surface = ContextCompat.getColor(c, R.color.ui_surface);
                ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
                adapter.setTypography(null, sp);
                List<ChatModels.Item> shown = conversation();
                shown.add(notice("ok"));
                adapter.submitList(shown);
                if (!name.equals("idle")) {
                    adapter.setAgentState("working", false, System.currentTimeMillis() - 103_000);
                    adapter.setCanBackground(true);
                }
                RecyclerView rv = new RecyclerView(c);
                rv.setLayoutManager(new LinearLayoutManager(c));
                rv.setAdapter(adapter);
                ChatComposerBar bar = bar(c);
                bar.setTypography(null, sp);
                bar.update(false, name.equals("foreground"), ACCENT);
                if (name.equals("foreground")) {
                    ChatWorkingIndicator.Model m = adapter.workingModel();
                    bar.setRunning(m.command, true);
                }
                LinearLayout col = new LinearLayout(c);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setBackgroundColor(surface);
                col.addView(rv, new LinearLayout.LayoutParams(-1, Math.round((sp > 16f ? 560 : 420) * d)));
                LinearLayout composer = new LinearLayout(c);
                composer.setPadding(Math.round(12 * d), Math.round(8 * d), Math.round(12 * d), Math.round(14 * d));
                composer.addView(bar.pill, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
                col.addView(composer);
                int w = Math.round(360 * d);
                col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                col.layout(0, 0, w, col.getMeasuredHeight());
                Bitmap bmp = Bitmap.createBitmap(w, col.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
                col.draw(new Canvas(bmp));
                try (FileOutputStream out = new FileOutputStream(new File(dir,
                    "composer-run-" + name + "-" + (int) sp + "sp-" + mode + ".png"))) {
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
                }
            }
        }
    }

    private static void layoutPill(ChatComposerBar bar, int width) {
        measuredHeight(bar.pill, width);
        bar.pill.layout(0, 0, width, bar.pill.getMeasuredHeight());
    }

    @Test
    public void pillOrderIsStatusRowThenUploadThenInput() {
        ChatComposerBar bar = bar(context());
        assertEquals(0, bar.pill.indexOfChild(bar.runRow));
        assertEquals(1, bar.pill.indexOfChild(bar.uploadRow));
        assertEquals(2, bar.pill.indexOfChild(bar.inputRow));
    }

    @Test
    public void theRowIsATabAsWideAsWhatItShows() {
        ChatComposerBar bar = bar(context());
        bar.setRunning("ls", true);
        layoutPill(bar, 1080);
        int one = bar.tabWidthForTest();
        assertTrue("a short command: " + one, one > 0 && one < 1080);
        bar.setRunning(new String(new char[2000]).replace('\0', 'x'), true);
        layoutPill(bar, 1080);
        assertEquals("content " + bar.runRow.tabWidth() + " row " + bar.runRow.getWidth(), 1080, bar.tabWidthForTest());
        // It is drawn whatever the shape is
        bar.pill.draw(new android.graphics.Canvas(
            android.graphics.Bitmap.createBitmap(1080, bar.pill.getHeight(), android.graphics.Bitmap.Config.ARGB_8888)));
    }

    @Test
    public void aSuppressedStatusRowStaysAwayWhateverRuns() {
        ChatComposerBar bar = bar(context());
        bar.setRunning("ls", true);
        bar.setDocked(1f, true);
        assertEquals(View.GONE, bar.runRow.getVisibility());
        bar.setRunning("make", true);
        assertEquals(View.GONE, bar.runRow.getVisibility());
        bar.setDocked(0f, true);
        assertEquals(View.VISIBLE, bar.runRow.getVisibility());
        assertEquals("make", bar.runRow.commandText());
    }
}
