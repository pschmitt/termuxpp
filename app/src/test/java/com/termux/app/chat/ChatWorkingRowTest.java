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

/** The working row with a running command: what it says, what its buttons do, how it fits, how it looks. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatWorkingRowTest {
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
        return bar;
    }

    private static int measuredHeight(View v, int widthPx) {
        v.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        return v.getMeasuredHeight();
    }

    private final ChatWorkingIndicator.RunListener listener = new ChatWorkingIndicator.RunListener() {
        @Override public void onSendToBackground() { toBackground.incrementAndGet(); }
        @Override public void onOpenRunning() { openRunning.incrementAndGet(); }
    };

    private static ChatWorkingIndicator.Row row(float sp, long seconds, String command) {
        Context c = context();
        ChatWorkingIndicator.Row row = new ChatWorkingIndicator.Row(c, 0xFF777777, sp);
        row.bind(new ChatWorkingIndicator.Model(command == null ? "Thinking…" : "Running Bash",
            System.currentTimeMillis() - seconds * 1000, command));
        return row;
    }

    private static void lay(View row, int width) {
        measuredHeight(row, width);
        row.layout(0, 0, width, row.getMeasuredHeight());
    }

    @Test
    public void theButtonIsThereOnlyWhileTheCommandCanMove() {
        ChatWorkingIndicator.Row row = row(16f, 5, "cargo test");
        row.setRun(false, ACCENT, listener);
        assertEquals(null, row.backgroundButton());
        assertEquals("cargo test", row.commandView().getText().toString());
        row.commandView().performClick();
        assertEquals(1, openRunning.get());
        row.setRun(true, ACCENT, listener);
        assertEquals("Background", row.backgroundButton().getText().toString());
        row.backgroundButton().performClick();
        assertEquals(1, toBackground.get());
        row.setRun(false, ACCENT, listener);
        assertEquals(View.GONE, row.backgroundButton().getVisibility());
        // No command, no button, whatever the daemon still says
        ChatWorkingIndicator.Row thinking = row(16f, 5, null);
        thinking.setRun(true, ACCENT, listener);
        assertEquals(2, thinking.getChildCount());
    }

    /** At any width and font size the button is whole and inside the row, and nothing lies over anything else. */
    @Test
    public void theButtonNeverShrinks() {
        float d = context().getResources().getDisplayMetrics().density;
        for (float sp : new float[] {11f, 16f, 22f, 28f}) {
            for (int dp : new int[] {250, 324, 375, 800}) {
                for (int queue : new int[] {0, 2}) {
                    String at = sp + " sp, " + dp + " dp, " + queue;
                    ChatWorkingIndicator.Row row = row(sp, 103, "cargo test --workspace --all-features -- --nocapture");
                    row.setRun(true, ACCENT, listener);
                    row.setQueueSize(queue);
                    int width = Math.round(dp * d);
                    lay(row, width);
                    android.widget.TextView button = row.backgroundButton();
                    assertEquals(at, 0, button.getLayout().getEllipsisCount(0));
                    assertTrue(at, button.getHeight() >= Math.round(44 * d));
                    assertTrue(at, button.getRight() <= width && button.getBottom() <= row.getHeight());
                    for (int i = 0; i < row.getChildCount(); i++) {
                        View a = row.getChildAt(i);
                        for (int j = i + 1; j < row.getChildCount(); j++) {
                            View b = row.getChildAt(j);
                            assertFalse(at + ": " + i + " and " + j, a.getWidth() > 0 && b.getWidth() > 0
                                && a.getLeft() < b.getRight() && b.getLeft() < a.getRight()
                                && a.getTop() < b.getBottom() && b.getTop() < a.getBottom());
                        }
                    }
                    if (dp == 800) assertTrue(at, row.commandView().getWidth() > 0);
                }
            }
        }
    }

    /** The time and the queue are whole; the command's name is what gets cut or goes. */
    @Test
    public void theTimeIsNeverCut() {
        float d = context().getResources().getDisplayMetrics().density;
        // 360dp and a narrower screen, less the margins of the row
        for (int dp : new int[] {324, 250}) {
            for (float sp : new float[] {16f, 22f, 28f}) {
                for (long seconds : new long[] {5, 103, 3599, 40_000}) {
                    for (boolean can : new boolean[] {true, false}) {
                        String at = sp + " sp, " + dp + " dp, " + seconds + " s, " + can;
                        ChatWorkingIndicator.Row row = row(sp, seconds, "cargo test --workspace --all-features");
                        row.setRun(can, ACCENT, listener);
                        row.setQueueSize(2);
                        int width = Math.round(dp * d);
                        lay(row, width);
                        android.widget.TextView time = (android.widget.TextView) row.getChildAt(1);
                        assertEquals(at, row.label(), time.getText().toString());
                        assertEquals(at, null, time.getEllipsize());
                        if (dp == 324 && seconds == 103) assertEquals(at, 1, time.getLineCount());
                        android.widget.TextView queued = null;
                        for (int i = 0; i < row.getChildCount(); i++) {
                            View v = row.getChildAt(i);
                            assertTrue(at, v.getRight() <= width && v.getBottom() <= row.getHeight());
                            if (v instanceof android.widget.TextView
                                && "2 queued".contentEquals(((android.widget.TextView) v).getText())) {
                                queued = (android.widget.TextView) v;
                            }
                        }
                        assertEquals(at, 0, queued.getLayout().getEllipsisCount(0));
                        assertTrue(at, queued.getWidth() > 0);
                        if (dp == 324 && sp >= 22f && seconds == 103) {
                            assertTrue(at, queued.getTop() >= time.getBottom());
                            assertEquals(at, time.getLeft(), queued.getLeft());
                        }
                        if (can) {
                            assertEquals(at, 0, row.backgroundButton().getLayout().getEllipsisCount(0));
                            assertTrue(at, row.backgroundButton().getTop() >= queued.getTop()
                                || row.backgroundButton().getLeft() >= queued.getRight());
                        }
                    }
                }
            }
        }
    }

    /** The conversation's end stays where it is when the row gets its button. */
    @Test
    public void theListStaysAtItsEndWhenTheButtonComes() {
        Context c = context();
        float d = c.getResources().getDisplayMetrics().density;
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        List<ChatModels.Item> items = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            items.add(new ChatModels.Item("a" + i, ChatModels.Kind.USER, "2026-01-02T03:04:05Z", "Message " + i, null,
                null, null, null, null, Collections.emptyList()));
        }
        items.add(conversation().get(2));
        adapter.submitList(items);
        adapter.setAgentState("working", false, System.currentTimeMillis() - 42_000);
        assertEquals("cargo test --workspace", adapter.workingModel().command);
        RecyclerView rv = new RecyclerView(c);
        LinearLayoutManager lm = new LinearLayoutManager(c);
        lm.setStackFromEnd(true);
        rv.setLayoutManager(lm);
        rv.setAdapter(adapter);
        int h = Math.round(500 * d);
        for (int i = 0; i < 2; i++) {
            rv.measure(View.MeasureSpec.makeMeasureSpec(Math.round(360 * d), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
            rv.layout(0, 0, rv.getMeasuredWidth(), h);
            View last = lm.findViewByPosition(adapter.getItemCount() - 1);
            assertEquals(h, last.getBottom());
            if (i == 0) adapter.setCanBackground(true);
            else assertTrue(last.getHeight() >= Math.round(44 * d));
        }
        adapter.setAgentState("idle", false);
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
    public void theRowNamesTheCommandByItsTitle() {
        ChatWorkingIndicator.Model m = new ChatWorkingIndicator.Model(
            "Running Bash · Commit, bump, deploy, verify", 0, "cd ~/x && git commit -m y");
        assertEquals("Commit, bump, deploy, verify", ChatWorkingIndicator.runningTitle(m));
        assertEquals(null, ChatWorkingIndicator.runningTitle(new ChatWorkingIndicator.Model("Running Bash", 0)));
        assertEquals(null, ChatWorkingIndicator.runningTitle(new ChatWorkingIndicator.Model("Thinking…", 0)));
        assertEquals("Commit, bump, deploy, verify", ChatWorkingIndicator.running(m, false));
        assertEquals("ls", ChatWorkingIndicator.running(new ChatWorkingIndicator.Model("Running Bash", 0, "ls"), false));
        // Nothing runs, even with a stale "can background"
        assertEquals(null, ChatWorkingIndicator.running(new ChatWorkingIndicator.Model("Thinking…", 0), true));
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
        String[] names = {"foreground", "queued", "long", "titled", "idle"};
        for (float sp : new float[] {14f, 16f, 22f, 28f}) {
            for (String name : names) {
                Context c = context();
                float d = c.getResources().getDisplayMetrics().density;
                int surface = ContextCompat.getColor(c, R.color.ui_surface);
                ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
                adapter.setTypography(null, sp);
                List<ChatModels.Item> shown = conversation();
                if (name.equals("titled")) {
                    shown.set(shown.size() - 1, new ChatModels.Item("t", ChatModels.Kind.TOOL_CALL, null, "", "Bash",
                        "Bash: Run the tests and the debug build", "{\"command\": \"make\"}", null, "running",
                        Collections.emptyList()));
                }
                shown.add(0, notice("ok"));
                adapter.submitList(shown);
                if (!name.equals("idle")) {
                    adapter.setAgentState("working", false,
                        System.currentTimeMillis() - (name.equals("long") ? 3_599_000 : 103_000));
                    adapter.setCanBackground(!name.equals("titled"));
                    if (name.equals("queued") || name.equals("long")) adapter.setQueueSize(2);
                }
                RecyclerView rv = new RecyclerView(c);
                rv.setLayoutManager(new LinearLayoutManager(c));
                rv.setAdapter(adapter);
                ChatComposerBar bar = bar(c);
                bar.setTypography(null, sp);
                bar.setLayout(ChatComposerBar.Layout.TRADITIONAL);
                bar.update(false, !name.equals("idle"), ACCENT);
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


}
