package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.ContextThemeWrapper;
import android.view.MotionEvent;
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
    private final AtomicInteger openActivity = new AtomicInteger();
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
            @Override public void onOpenActivity() { openActivity.incrementAndGet(); }
            @Override public void onOpenRunning() { openRunning.incrementAndGet(); }
        });
        return bar;
    }

    private static int measuredHeight(View v, int widthPx) {
        v.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        return v.getMeasuredHeight();
    }

    private static List<ChatModels.Task> tasks(int running) {
        List<ChatModels.Task> l = new ArrayList<>();
        for (int i = 0; i < running; i++) {
            l.add(new ChatModels.Task("t" + i, i == 2 ? "agent" : "shell", "t" + i, null, "running", 1, 0, null));
        }
        l.add(new ChatModels.Task("d", "shell", "d", null, "completed", 1, 0, null));
        return l;
    }

    @Test
    public void goneWithoutTakingSpaceWhileNothingRuns() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        int idle = measuredHeight(bar.pill, 1080);
        assertEquals(View.GONE, bar.runRow.getVisibility());
        bar.setRunning(null, 0, false, 0);
        assertEquals(View.GONE, bar.runRow.getVisibility());
        assertEquals(idle, measuredHeight(bar.pill, 1080));

        bar.setRunning("cargo test --workspace", System.currentTimeMillis() - 103_000, false, 0);
        assertEquals(View.VISIBLE, bar.runRow.getVisibility());
        assertTrue(measuredHeight(bar.pill, 1080) >= idle + Math.round(44 * c.getResources().getDisplayMetrics().density));

        bar.setRunning(null, 0, false, 0);
        assertEquals(View.GONE, bar.runRow.getVisibility());
        assertEquals(idle, measuredHeight(bar.pill, 1080));
    }

    @Test
    public void foregroundCommandShowsTimeAndTheBackgroundButtonOnlyWhenTheDaemonSaysSo() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        bar.setRunning("cargo test --workspace", System.currentTimeMillis() - 103_000, false, 0);
        ChatRunRow row = bar.runRow;
        assertEquals("cargo test --workspace", row.commandText());
        assertEquals("1:43", row.timeText());
        assertFalse(row.showsBackgroundButton());
        assertFalse(row.showsPill());
        measuredHeight(bar.pill, 1080);
        bar.pill.layout(0, 0, 1080, bar.pill.getMeasuredHeight());
        assertTrue("time has room: " + row.timeView().getWidth() + " " + row.timeView().getLeft() + " "
            + row.timeView().getVisibility() + " " + row.commandText(), row.timeView().getWidth() > 0);

        bar.setRunning("cargo test --workspace", System.currentTimeMillis() - 103_000, true, 0);
        assertTrue(row.showsBackgroundButton());
        assertEquals("Send to background", row.backgroundButton().getContentDescription().toString());
        float d = c.getResources().getDisplayMetrics().density;
        measuredHeight(bar.pill, 1080);
        assertEquals(Math.round(44 * d), row.backgroundButton().getMeasuredWidth());
        assertTrue(row.backgroundButton().getMeasuredHeight() >= Math.round(44 * d));
        row.backgroundButton().performClick();
        assertEquals(1, toBackground.get());
        assertEquals(0, openActivity.get());

        bar.setRunning("cargo test --workspace", System.currentTimeMillis() - 103_000, false, 0);
        assertFalse(row.showsBackgroundButton());
    }

    @Test
    public void pillShowsTheCountAndOpensTheActivitySheet() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        bar.setRunning("make", System.currentTimeMillis() - 5_000, true, 3);
        ChatRunRow row = bar.runRow;
        assertTrue(row.showsPill());
        assertEquals("3", row.badgeText());
        assertEquals("3 running in the background", row.pill().getContentDescription().toString());
        row.pill().performClick();
        assertEquals(1, openActivity.get());
        assertEquals(0, toBackground.get());
        assertEquals(3, ChatRunRow.count(tasks(3)));
    }

    @Test
    public void onlyBackgroundTasksShowTheLabelAndThePill() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        bar.setRunning(null, 0, false, 1);
        ChatRunRow row = bar.runRow;
        assertEquals(View.VISIBLE, row.getVisibility());
        assertEquals("1 in background", row.labelText());
        assertEquals("", row.timeText());
        assertFalse(row.showsBackgroundButton());
        assertTrue(row.showsPill());
        assertEquals("1", row.badgeText());
        assertEquals("1 running in the background", row.pill().getContentDescription().toString());
        assertFalse(row.isTicking());
        // The label opens the activity sheet too
        int opened = openActivity.get();
        row.label().performClick();
        assertEquals(opened + 1, openActivity.get());

        // A foreground command takes over the label's place
        bar.setRunning("ls", System.currentTimeMillis() - 1_000, false, 1);
        assertEquals("", row.labelText());
        assertEquals("ls", row.commandText());
        // Tapping the command opens its entry in the conversation
        row.commandView().performClick();
        assertEquals(1, openRunning.get());
    }

    @Test
    public void timeTicksOnlyWhileTheRowIsShownAndAttached() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        ChatComposerBar bar = bar(activity);
        bar.setRunning("sleep 60", System.currentTimeMillis() - 2_000, false, 0);
        assertFalse("detached", bar.runRow.isTicking());
        FrameLayout root = new FrameLayout(activity);
        activity.setContentView(root);
        root.addView(bar.pill);
        assertTrue("shown and attached", bar.runRow.isTicking());

        bar.setRunning(null, 0, false, 0);
        assertFalse("hidden", bar.runRow.isTicking());
        bar.setRunning("sleep 60", System.currentTimeMillis() - 2_000, false, 0);
        assertTrue(bar.runRow.isTicking());
        bar.setRunning(null, 0, false, 2);
        assertFalse("only background tasks: nothing counts", bar.runRow.isTicking());
        bar.setRunning("sleep 60", System.currentTimeMillis() - 2_000, false, 2);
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
        bar.setRunning("ls", System.currentTimeMillis() - 1_000, true, 1);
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
        String[] names = {"foreground", "background-only", "idle"};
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
                    bar.setRunning(m.command, m.sinceMs, true, 3);
                } else if (name.equals("background-only")) {
                    bar.setRunning(null, 0, false, 1);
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

    /** The panes the tests' panels were asked to close. */
    private final java.util.List<String> closed = new java.util.ArrayList<>();

    @Test
    public void aLongPressOnTheStepArmsCloseAndATapConfirms() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        p.bind(Collections.singletonList(runningStep("%44", 20)), "a@x");
        bar.setRunListener(new ChatRunRow.Listener() {
            @Override public void onSendToBackground() { }
            @Override public void onOpenActivity() { }
            @Override public void onOpenRunning() { }
            @Override public void onOpenStep(String paneId) { p.onChipTapped(paneId); }
            @Override public boolean onCloseStep(String paneId) { return p.onChipLongPressed(paneId); }
        });
        ChatRunRow row = bar.runRow;
        assertTrue(row.stepView().performLongClick());
        assertEquals(ChatRunRow.CLOSE_STEP_TEXT, row.stepText());
        assertEquals("", row.stepEtaText());
        assertTrue(closed.isEmpty());
        row.stepView().performClick();
        assertEquals(Collections.singletonList("%44"), closed);
    }

    private static boolean touch(View v, int action, float x, float y, long t) {
        MotionEvent e = MotionEvent.obtain(0, t, action, x, y, 0);
        boolean r = v.dispatchTouchEvent(e);
        e.recycle();
        return r;
    }

    /** A drag from the middle of the view by dx, dy, in a few steps, then lifted. */
    private static void drag(View v, float dx, float dy) {
        float x0 = v.getWidth() / 2f;
        float y0 = v.getHeight() / 2f;
        touch(v, MotionEvent.ACTION_DOWN, x0, y0, 0);
        for (int i = 1; i <= 5; i++) {
            touch(v, MotionEvent.ACTION_MOVE, x0 + dx * i / 5f, y0 + dy * i / 5f, i * 300L);
        }
        touch(v, MotionEvent.ACTION_UP, x0 + dx, y0 + dy, 1800);
    }

    private ChatRunRow swipeRow(ChatComposerBar bar, ChatPanels p) {
        bar.setRunListener(new ChatRunRow.Listener() {
            @Override public void onSendToBackground() { }
            @Override public void onOpenActivity() { }
            @Override public void onOpenRunning() { }
            @Override public void onOpenStep(String paneId) { p.onChipTapped(paneId); }
            @Override public boolean onCloseStep(String paneId) { return p.onChipLongPressed(paneId); }
        });
        return bar.runRow;
    }

    @Test
    public void aSwipePastAThirdOfTheStepLineArmsCloseAndATapConfirms() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        p.bind(Collections.singletonList(runningStep("%44", 20)), "a@x");
        ChatRunRow row = swipeRow(bar, p);
        layoutPill(bar, 1080);
        View step = row.stepView();
        assertTrue(step.getWidth() > 0);
        drag(step, -step.getWidth() * 0.5f, 3f);
        assertEquals(ChatRunRow.CLOSE_STEP_TEXT, row.stepText());
        assertTrue(closed.isEmpty());
        // The other way works too, and the tap still confirms
        step.performClick();
        assertEquals(Collections.singletonList("%44"), closed);
    }

    @Test
    public void aSwipeToTheRightArmsToo() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        p.bind(Collections.singletonList(runningStep("%44", 20)), "a@x");
        ChatRunRow row = swipeRow(bar, p);
        layoutPill(bar, 1080);
        View step = row.stepView();
        drag(step, step.getWidth() * 0.5f, -2f);
        assertEquals(ChatRunRow.CLOSE_STEP_TEXT, row.stepText());
    }

    @Test
    public void aShortSwipeSpringsBackAndDoesNothing() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        p.bind(Collections.singletonList(runningStep("%44", 20)), "a@x");
        ChatRunRow row = swipeRow(bar, p);
        layoutPill(bar, 1080);
        View step = row.stepView();
        String before = row.stepText();
        drag(step, step.getWidth() * 0.15f, 0f);
        assertEquals(before, row.stepText());
        assertFalse(p.isArmed("%44"));
        assertTrue(closed.isEmpty());
    }

    @Test
    public void aVerticalDragOnTheStepLineIsLeftToTheScroller() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        p.bind(Collections.singletonList(runningStep("%44", 20)), "a@x");
        ChatRunRow row = swipeRow(bar, p);
        layoutPill(bar, 1080);
        View step = row.stepView();
        float x0 = step.getWidth() / 2f;
        touch(step, MotionEvent.ACTION_DOWN, x0, 10, 0);
        touch(step, MotionEvent.ACTION_MOVE, x0 + 40, 200, 20);
        assertEquals(0f, step.getTranslationX(), 0f);
        touch(step, MotionEvent.ACTION_UP, x0 + 40, 200, 40);
        assertFalse(p.isArmed("%44"));
    }

    @Test
    public void aTapAndALongPressStillWorkWithTheSwipeHandler() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        p.bind(Collections.singletonList(runningStep("%44", 20)), "a@x");
        ChatRunRow row = swipeRow(bar, p);
        layoutPill(bar, 1080);
        View step = row.stepView();
        List<String> opened = new ArrayList<>();
        bar.setRunListener(new ChatRunRow.Listener() {
            @Override public void onSendToBackground() { }
            @Override public void onOpenActivity() { }
            @Override public void onOpenRunning() { }
            @Override public void onOpenStep(String paneId) { opened.add(paneId); }
            @Override public boolean onCloseStep(String paneId) { return p.onChipLongPressed(paneId); }
        });
        assertTrue(step.performLongClick());
        assertEquals(ChatRunRow.CLOSE_STEP_TEXT, row.stepText());
        // A plain tap is not claimed by the swipe: the view keeps it, and the line stays put
        assertTrue(touch(step, MotionEvent.ACTION_DOWN, 10, 10, 0));
        assertTrue(touch(step, MotionEvent.ACTION_UP, 10, 10, 30));
        assertEquals(0f, step.getTranslationX(), 0f);
        assertEquals(1f, step.getAlpha(), 0f);
        step.performClick();
        assertEquals(Collections.singletonList("%44"), opened);
    }

    private ChatPanels panels(Context c, ChatComposerBar bar) {
        ChatPanels p = new ChatPanels(c, ContextCompat.getColor(c, R.color.ui_surface),
            ContextCompat.getColor(c, R.color.ui_on_surface), ContextCompat.getColor(c, R.color.ui_on_surface_variant),
            ACCENT, () -> null);
        p.setCloseActionForTest(closed::add);
        bar.attachPanels(p.chipRow());
        p.setChipRowListener(bar.runRow::refreshVisibility);
        p.setStepListener(sp -> bar.runRow.bindStep(sp == null ? null : sp.paneId, sp == null ? null : sp.progress,
            sp != null && p.isArmed(sp.paneId)));
        return p;
    }

    private static void layoutPill(ChatComposerBar bar, int width) {
        measuredHeight(bar.pill, width);
        bar.pill.layout(0, 0, width, bar.pill.getMeasuredHeight());
    }

    @Test
    public void statusRowIsShownForPanelsAloneAndGoneWithoutAnything() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        int idle = measuredHeight(bar.pill, 1080);
        assertEquals(View.GONE, bar.runRow.getVisibility());

        p.bind(Collections.singletonList(ChatPanelsTest.BUILD), "a@x");
        assertEquals(View.VISIBLE, bar.runRow.getVisibility());
        float d = c.getResources().getDisplayMetrics().density;
        assertEquals(idle + Math.round(44 * d) + Math.max(1, Math.round(d)), measuredHeight(bar.pill, 1080));

        // A command and a background task share the same single row
        bar.setRunning("make", System.currentTimeMillis() - 1_000, true, 2);
        assertEquals(idle + Math.round(44 * d) + Math.max(1, Math.round(d)), measuredHeight(bar.pill, 1080));

        // The command ends: the panels keep the row
        bar.setRunning(null, 0, false, 0);
        assertEquals(View.VISIBLE, bar.runRow.getVisibility());
        p.bind(Collections.emptyList(), "a@x");
        assertEquals(View.GONE, bar.runRow.getVisibility());
        assertEquals(idle, measuredHeight(bar.pill, 1080));
    }

    @Test
    public void pillOrderIsStatusRowThenUploadThenInput() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        assertEquals(0, bar.pill.indexOfChild(bar.runRow));
        assertEquals(1, bar.pill.indexOfChild(bar.uploadRow));
        assertEquals(2, bar.pill.indexOfChild(bar.inputRow));
        // The chips sit in the status row, before the pill
        assertSame(bar.runRow, ((View) p.chipRow().getParent().getParent()).getParent());
    }

    @Test
    public void theRowIsATabAsWideAsWhatItShows() {
        Context c = context();
        float d = c.getResources().getDisplayMetrics().density;
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        p.bind(Collections.singletonList(ChatPanelsTest.BUILD), "a@x");
        layoutPill(bar, 1080);
        int one = bar.tabWidthForTest();
        assertTrue("one chip: " + one, one >= Math.round(44 * d) && one < 540);
        View chip = bar.runRow.findViewWithTag("%31");
        assertTrue(chip.getWidth() > 0);
        p.bind(java.util.Arrays.asList(ChatPanelsTest.BUILD, ChatPanelsTest.DEPLOY), "a@x");
        layoutPill(bar, 1080);
        assertTrue(bar.tabWidthForTest() > one);
        bar.setRunning(new String(new char[2000]).replace('\0', 'x'),
            System.currentTimeMillis() - 1_000, true, 2);
        layoutPill(bar, 1080);
        assertEquals(1080, bar.tabWidthForTest());
        // It is drawn whatever the shape is
        bar.pill.draw(new android.graphics.Canvas(
            android.graphics.Bitmap.createBitmap(1080, bar.pill.getHeight(), android.graphics.Bitmap.Config.ARGB_8888)));
    }

    @Test
    public void withNothingRunningTheRowSaysHowThePanelEnded() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        p.setDoneListener(x -> bar.runRow.bindDone(x, x != null && p.isArmed(x.paneId)));
        p.bind(Collections.singletonList(ChatPanelsTest.BUILD), "a@x");
        assertEquals("", bar.runRow.doneText());
        p.bind(Collections.singletonList(new ChatModels.Panel("%31", "gradle", false, 0)), "a@x");
        assertEquals("\u2713 gradle done", bar.runRow.doneText());
        layoutPill(bar, 1080);
        assertTrue(bar.runRow.doneView().getWidth() > 0);
        // A running command goes first, the background count is in the pill
        bar.setRunning("make", System.currentTimeMillis() - 1_000, true, 0);
        assertEquals("", bar.runRow.doneText());
        bar.setRunning(null, 0, false, 1);
        assertEquals("\u2713 gradle done", bar.runRow.doneText());
        assertEquals("", bar.runRow.labelText());
        p.onChipLongPressed("%31");
        assertEquals(ChatRunRow.CLOSE_STEP_TEXT, bar.runRow.doneText());
        p.bind(Collections.emptyList(), "a@x");
        assertEquals("", bar.runRow.doneText());
        assertEquals("1 in background", bar.runRow.labelText());
    }

    @Test
    public void aSuppressedStatusRowStaysAwayWhateverRuns() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        p.bind(Collections.singletonList(ChatPanelsTest.BUILD), "a@x");
        bar.setDocked(1f, true);
        assertEquals(View.GONE, bar.runRow.getVisibility());
        bar.setRunning("make", System.currentTimeMillis() - 1_000, true, 2);
        assertEquals(View.GONE, bar.runRow.getVisibility());
        bar.setDocked(0f, true);
        assertEquals(View.VISIBLE, bar.runRow.getVisibility());
        assertEquals("make", bar.runRow.commandText());
    }

    @Test
    public void chipsTapAndLongPressWorkInsideTheStatusRow() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        p.bind(Arrays.asList(ChatPanelsTest.BUILD, ChatPanelsTest.DEPLOY), "a@x");
        bar.setRunning("make", System.currentTimeMillis() - 1_000, true, 1);
        layoutPill(bar, 1080);
        View chip = bar.runRow.findViewWithTag("%31");
        assertEquals("Panel gradle tests+build, running", chip.getContentDescription());
        chip.performClick();
        assertEquals("%31", p.openPaneId());
        assertTrue(bar.runRow.findViewWithTag("%31").isSelected());
        layoutPill(bar, 1080);
        // Long press arms Close
        assertTrue(bar.runRow.findViewWithTag("%32").performLongClick());
        assertTrue(p.isStopArmed());
        // The command and the background button are still reachable
        bar.runRow.backgroundButton().performClick();
        assertEquals(1, toBackground.get());
        bar.runRow.commandView().performClick();
        assertEquals(1, openRunning.get());
    }

    @Test
    public void chipsNeverPushTheCommandBelow96dp() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        p.bind(Arrays.asList(ChatPanelsTest.BUILD, ChatPanelsTest.DEPLOY, ChatPanelsTest.FAILED,
            ChatPanelsTest.DIFF, new ChatModels.Panel("%51", "a", true, null),
            new ChatModels.Panel("%52", "b", true, null), new ChatModels.Panel("%53", "c", true, null)), "a@x");
        bar.setRunning("cargo test --workspace", System.currentTimeMillis() - 1_000, true, 3);
        layoutPill(bar, 720);
        float d = c.getResources().getDisplayMetrics().density;
        assertTrue("command width " + bar.runRow.commandView().getWidth(),
            bar.runRow.commandView().getWidth() >= Math.round(96 * d));
        assertTrue(bar.runRow.pill().getRight() <= bar.runRow.getWidth());
    }

    // ---- Design A: the current step of a progress panel

    private static ChatModels.Panel progress(String paneId, String title, int current, long... times) {
        java.util.List<ChatModels.PanelProgress.Step> list = new ArrayList<>();
        String[] labels = {"Fetch", "Build importer", "Evaluate importer", "Test", "Deploy"};
        for (int i = 0; i < labels.length; i++) {
            list.add(new ChatModels.PanelProgress.Step(labels[i], times.length > 2 * i ? times[2 * i] : 0,
                times.length > 2 * i + 1 ? times[2 * i + 1] : 0));
        }
        return new ChatModels.Panel(paneId, title, true, null, "progress", null,
            new ChatModels.PanelProgress(list, current));
    }

    /** Two finished steps of 60 s each, the third started {@code elapsed} s ago: 2 steps still to go. */
    private static ChatModels.Panel runningStep(String paneId, long elapsedSecs) {
        long now = System.currentTimeMillis() / 1000;
        return progress(paneId, "Deploy", 2, now - 200, now - 140, now - 140, now - 80, now - elapsedSecs, 0);
    }

    @Test
    public void stepLabelAndBarShowWhenNoCommandRuns() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        p.bind(Collections.singletonList(runningStep("%44", 20)), "a@x");
        ChatRunRow row = bar.runRow;
        assertEquals(View.VISIBLE, row.getVisibility());
        assertTrue(row.showsStep());
        assertEquals("Evaluate importer", row.stepText());
        assertEquals(2 / 5f, row.stepBarFraction(), 0.001f);
        // avg 60 s: (60 - 20) + 2 * 60 = 160 s
        assertEquals("~3 min left", row.stepEtaText());
        assertEquals("Step 3 of 5, Evaluate importer, about 3 minutes left",
            row.stepView().getContentDescription().toString());
        layoutPill(bar, 1080);
        assertTrue(row.stepView().getWidth() > 0);

        row.stepView().performClick();
        // the tap is routed to the listener with the pane id
        final String[] opened = new String[1];
        bar.setRunListener(new ChatRunRow.Listener() {
            @Override public void onSendToBackground() { }
            @Override public void onOpenActivity() { }
            @Override public void onOpenRunning() { }
            @Override public void onOpenStep(String paneId) { opened[0] = paneId; }
        });
        row.stepView().performClick();
        assertEquals("%44", opened[0]);
    }

    @Test
    public void aRunningCommandWinsOverTheStep() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        p.bind(Collections.singletonList(runningStep("%44", 20)), "a@x");
        bar.setRunning("cargo test", System.currentTimeMillis() - 5_000, false, 0);
        assertFalse(bar.runRow.showsStep());
        assertEquals("cargo test", bar.runRow.commandText());
        assertFalse(bar.runRow.isStepTicking());
        bar.setRunning(null, 0, false, 0);
        assertTrue(bar.runRow.showsStep());
        assertEquals("Evaluate importer", bar.runRow.stepText());
    }

    @Test
    public void nothingWhenTheProgressFinishedOrClosed() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        p.bind(Collections.singletonList(runningStep("%44", 20)), "a@x");
        assertTrue(bar.runRow.showsStep());
        long now = System.currentTimeMillis() / 1000;
        p.bind(Collections.singletonList(progress("%44", "Deploy", -1, now - 50, now - 40, now - 40, now - 30,
            now - 30, now - 20, now - 20, now - 10, now - 10, now - 1)), "a@x");
        assertFalse(bar.runRow.showsStep());
        assertEquals("", bar.runRow.stepText());
        assertFalse(bar.runRow.isStepTicking());
        p.bind(Collections.singletonList(runningStep("%44", 20)), "a@x");
        assertTrue(bar.runRow.showsStep());
        p.bind(Collections.emptyList(), "a@x");
        assertFalse(bar.runRow.showsStep());
        assertEquals(View.GONE, bar.runRow.getVisibility());
        assertFalse(bar.runRow.isStepTicking());
    }

    @Test
    public void timeLeftIsHiddenUnderFiveSeconds() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        // avg 60 s, the running step used 58 s, no step after it: 2 s left
        long now = System.currentTimeMillis() / 1000;
        java.util.List<ChatModels.PanelProgress.Step> list = new ArrayList<>();
        list.add(new ChatModels.PanelProgress.Step("Fetch", now - 120, now - 60));
        list.add(new ChatModels.PanelProgress.Step("Build", now - 58, 0));
        p.bind(Collections.singletonList(new ChatModels.Panel("%44", "Deploy", true, null, "progress", null,
            new ChatModels.PanelProgress(list, 1))), "a@x");
        assertTrue(bar.runRow.showsStep());
        assertEquals("Build", bar.runRow.stepText());
        assertEquals("", bar.runRow.stepEtaText());
        assertEquals("Step 2 of 2, Build", bar.runRow.stepView().getContentDescription().toString());
    }

    @Test
    public void mostRecentlyStartedStepWinsAmongSeveralProgressPanels() {
        Context c = context();
        ChatComposerBar bar = bar(c);
        ChatPanels p = panels(c, bar);
        long now = System.currentTimeMillis() / 1000;
        ChatModels.Panel older = progress("%1", "A", 0, now - 300, 0);
        ChatModels.Panel newer = progress("%2", "B", 1, now - 100, now - 90, now - 90, 0);
        p.bind(Arrays.asList(newer, older), "a@x");
        assertEquals("%2", p.stepPanel().paneId);
        assertEquals("Build importer", bar.runRow.stepText());
    }

    @Test
    public void stepRefreshTimerStopsWhenDetachedOrHidden() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        ChatComposerBar bar = bar(activity);
        ChatPanels p = panels(activity, bar);
        p.bind(Collections.singletonList(runningStep("%44", 20)), "a@x");
        assertFalse("detached", bar.runRow.isStepTicking());
        FrameLayout root = new FrameLayout(activity);
        activity.setContentView(root);
        root.addView(bar.pill);
        assertTrue("shown and attached", bar.runRow.isStepTicking());
        p.bind(Collections.emptyList(), "a@x");
        assertFalse("no step", bar.runRow.isStepTicking());
        p.bind(Collections.singletonList(runningStep("%44", 20)), "a@x");
        assertTrue(bar.runRow.isStepTicking());
        root.removeView(bar.pill);
        assertFalse("detached", bar.runRow.isStepTicking());
    }
}
