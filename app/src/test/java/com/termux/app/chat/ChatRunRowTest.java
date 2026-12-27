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
        bar.setRunning(null, 0, false);
        assertEquals(View.GONE, bar.runRow.getVisibility());
        assertEquals(idle, measuredHeight(bar.pill, 1080));

        bar.setRunning("cargo test --workspace", System.currentTimeMillis() - 103_000, false);
        assertEquals(View.VISIBLE, bar.runRow.getVisibility());
        assertTrue(measuredHeight(bar.pill, 1080) >= idle + Math.round(44 * c.getResources().getDisplayMetrics().density));

        bar.setRunning(null, 0, false);
        assertEquals(View.GONE, bar.runRow.getVisibility());
        assertEquals(idle, measuredHeight(bar.pill, 1080));
    }

    @Test
    public void foregroundCommandShowsTimeAndTheBackgroundButtonOnlyWhenTheDaemonSaysSo() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        bar.setRunning("cargo test --workspace", System.currentTimeMillis() - 103_000, false);
        ChatRunRow row = bar.runRow;
        assertEquals("cargo test --workspace", row.commandText());
        assertEquals("1:43", row.timeText());
        assertFalse(row.showsBackgroundButton());
        measuredHeight(bar.pill, 1080);
        bar.pill.layout(0, 0, 1080, bar.pill.getMeasuredHeight());
        assertTrue("time has room: " + row.timeView().getWidth() + " " + row.timeView().getLeft() + " "
            + row.timeView().getVisibility() + " " + row.commandText(), row.timeView().getWidth() > 0);

        bar.setRunning("cargo test --workspace", System.currentTimeMillis() - 103_000, true);
        assertTrue(row.showsBackgroundButton());
        assertEquals("Send to background", row.backgroundButton().getContentDescription().toString());
        float d = c.getResources().getDisplayMetrics().density;
        measuredHeight(bar.pill, 1080);
        assertEquals(Math.round(44 * d), row.backgroundButton().getMeasuredWidth());
        assertTrue(row.backgroundButton().getMeasuredHeight() >= Math.round(44 * d));
        row.backgroundButton().performClick();
        assertEquals(1, toBackground.get());

        bar.setRunning("cargo test --workspace", System.currentTimeMillis() - 103_000, false);
        assertFalse(row.showsBackgroundButton());
    }

    @Test
    public void tappingTheCommandOpensItsEntry() {
        ChatComposerBar bar = bar(context());
        bar.setRunning("ls", System.currentTimeMillis() - 1_000, false);
        bar.runRow.commandView().performClick();
        assertEquals(1, openRunning.get());
    }

    @Test
    public void timeTicksOnlyWhileTheRowIsShownAndAttached() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        ChatComposerBar bar = bar(activity);
        bar.setRunning("sleep 60", System.currentTimeMillis() - 2_000, false);
        assertFalse("detached", bar.runRow.isTicking());
        FrameLayout root = new FrameLayout(activity);
        activity.setContentView(root);
        root.addView(bar.pill);
        assertTrue("shown and attached", bar.runRow.isTicking());

        bar.setRunning(null, 0, false);
        assertFalse("hidden", bar.runRow.isTicking());
        bar.setRunning("sleep 60", System.currentTimeMillis() - 2_000, false);
        assertTrue(bar.runRow.isTicking());
        root.removeView(bar.pill);
        assertFalse("detached", bar.runRow.isTicking());
    }

    @Test
    public void aRunningCommandShowsInTheComposerOnly() {
        Context c = context();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        AtomicInteger changes = new AtomicInteger();
        adapter.setRunListener(changes::incrementAndGet);
        adapter.submitList(conversation());
        int rows = adapter.getItemCount();
        adapter.setAgentState("working", false, System.currentTimeMillis() - 42_000);
        assertEquals("cargo test --workspace", adapter.workingModel().command);
        // The composer's run row shows the command: no working row in the list too
        assertFalse(adapter.showsWorkingRow());
        assertEquals(rows, adapter.getItemCount());
        int n = changes.get();
        adapter.setCanBackground(true);
        assertTrue(adapter.canBackground());
        assertEquals(n + 1, changes.get());
        adapter.setCanBackground(true);
        assertEquals(n + 1, changes.get());
        assertEquals(rows, adapter.getItemCount());

        // Queued prompts bring it back for its queue note
        adapter.setQueueSize(2);
        assertTrue(adapter.showsWorkingRow());
        assertEquals(rows + 1, adapter.getItemCount());
        adapter.setQueueSize(0);
        assertEquals(rows, adapter.getItemCount());

        adapter.setAgentState("idle", false);
        assertEquals(null, adapter.workingModel());
        assertFalse(adapter.showsWorkingRow());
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
        bar.setRunning("ls", System.currentTimeMillis() - 1_000, true);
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
    public void rendersScreenshotsLight() throws Exception {
        render("light");
    }

    @Test
    @Config(qualifiers = "night")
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
                adapter.submitList(conversation());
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
                    bar.setRunning(m.command, m.sinceMs, true);
                }
                LinearLayout col = new LinearLayout(c);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setBackgroundColor(surface);
                col.addView(rv, new LinearLayout.LayoutParams(-1, Math.round((sp > 16f ? 300 : 230) * d)));
                LinearLayout composer = new LinearLayout(c);
                composer.setPadding(Math.round(12 * d), Math.round(8 * d), Math.round(12 * d), Math.round(14 * d));
                composer.addView(bar.pill, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
                col.addView(composer);
                int w = 1080;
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
        bar.setRunning("ls", System.currentTimeMillis() - 1_000, true);
        layoutPill(bar, 1080);
        int one = bar.tabWidthForTest();
        assertTrue("a short command: " + one, one > 0 && one < 1080);
        bar.setRunning(new String(new char[2000]).replace('\0', 'x'), System.currentTimeMillis() - 1_000, true);
        layoutPill(bar, 1080);
        assertEquals("content " + bar.runRow.tabWidth() + " row " + bar.runRow.getWidth(), 1080, bar.tabWidthForTest());
        // It is drawn whatever the shape is
        bar.pill.draw(new android.graphics.Canvas(
            android.graphics.Bitmap.createBitmap(1080, bar.pill.getHeight(), android.graphics.Bitmap.Config.ARGB_8888)));
    }

    @Test
    public void aSuppressedStatusRowStaysAwayWhateverRuns() {
        ChatComposerBar bar = bar(context());
        bar.setRunning("ls", System.currentTimeMillis() - 1_000, true);
        bar.setDocked(1f, true);
        assertEquals(View.GONE, bar.runRow.getVisibility());
        bar.setRunning("make", System.currentTimeMillis() - 1_000, true);
        assertEquals(View.GONE, bar.runRow.getVisibility());
        bar.setDocked(0f, true);
        assertEquals(View.VISIBLE, bar.runRow.getVisibility());
        assertEquals("make", bar.runRow.commandText());
    }
}
