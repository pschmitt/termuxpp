package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.appcompat.view.ContextThemeWrapper;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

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
import java.util.concurrent.atomic.AtomicInteger;

/** The "Run in background" button under the working row: when it shows, what a tap does, how it looks. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatBackgroundButtonTest {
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

    private static Context context() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    /** The views of the working row's holder (the last row). */
    private static ViewGroup bindWorking(ChatAdapter adapter, Context c) {
        FrameLayout parent = new FrameLayout(c);
        ChatAdapter.Holder holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(adapter.getItemCount() - 1));
        adapter.onBindViewHolder(holder, adapter.getItemCount() - 1);
        return (ViewGroup) holder.itemView;
    }

    @Test
    public void buttonShowsOnlyWhileTheRowWorksAndTheDaemonSaysSo() {
        Context c = context();
        AtomicInteger taps = new AtomicInteger();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        adapter.setBackgroundAction(taps::incrementAndGet);
        adapter.submitList(conversation());

        // Not working: no row, so no button, whatever the daemon says
        adapter.setCanBackground(true);
        assertFalse(adapter.showsBackgroundButton());
        adapter.setCanBackground(false);

        adapter.setAgentState("working", false, System.currentTimeMillis() - 42_000);
        assertFalse(adapter.showsBackgroundButton());
        ViewGroup row = bindWorking(adapter, c);
        assertEquals(1, row.getChildCount());

        int before = adapter.getItemCount();
        adapter.setCanBackground(true);
        assertEquals("the button is part of the working row", before, adapter.getItemCount());
        assertTrue(adapter.showsBackgroundButton());
        row = bindWorking(adapter, c);
        assertEquals(2, row.getChildCount());
        ViewGroup button = (ViewGroup) row.getChildAt(1);
        assertEquals("Run in background: cargo test --workspace", button.getContentDescription().toString());
        assertEquals("cargo test --workspace", ((TextView) button.getChildAt(1)).getText().toString());
        assertEquals("Background", ((TextView) button.getChildAt(2)).getText().toString());
        assertTrue(button.isClickable());
        assertTrue("a readable touch target", button.getMinimumHeight() >= 44 * c.getResources().getDisplayMetrics().density - 1);
        button.performClick();
        assertEquals(1, taps.get());

        // The hint went from the screen: the button goes
        adapter.setCanBackground(false);
        assertFalse(adapter.showsBackgroundButton());
        assertEquals(1, bindWorking(adapter, c).getChildCount());

        // The row going away takes the button along
        adapter.setCanBackground(true);
        adapter.setAgentState("idle", false);
        assertFalse(adapter.showsBackgroundButton());
    }

    @Test
    public void buttonFollowsTheChatFontSize() {
        Context c = context();
        float density = c.getResources().getDisplayMetrics().scaledDensity;
        TextView small = (TextView) ChatWorkingIndicator.backgroundButton(c, 16f, "ls", () -> { }).getChildAt(2);
        TextView large = (TextView) ChatWorkingIndicator.backgroundButton(c, 24f, "ls", () -> { }).getChildAt(2);
        assertEquals(14f, small.getTextSize() / density, 0.01f);
        assertEquals(21f, large.getTextSize() / density, 0.01f);
        assertNotNull(((View) small.getParent()).getBackground());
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
        for (float sp : new float[] {16f, 22f}) {
            Context c = context();
            ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
            adapter.setTypography(null, sp);
            adapter.setBackgroundAction(() -> { });
            adapter.submitList(conversation());
            adapter.setAgentState("working", false, System.currentTimeMillis() - 42_000);
            adapter.setCanBackground(true);
            int w = 1080;
            int h = sp > 16f ? 720 : 560;
            FrameLayout frame = new FrameLayout(c);
            RecyclerView rv = new RecyclerView(c);
            rv.setLayoutManager(new LinearLayoutManager(c));
            rv.setAdapter(adapter);
            rv.setBackgroundColor(ContextCompat.getColor(c, R.color.ui_surface));
            frame.addView(rv);
            frame.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
            frame.layout(0, 0, w, h);
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            frame.draw(new Canvas(bmp));
            try (FileOutputStream out = new FileOutputStream(new File(dir,
                "background-button-" + (int) sp + "sp-" + mode + ".png"))) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
        }
    }
}
