package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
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

/** A compaction in Chat View: the working row's text while it runs, the divider when it is done. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatCompactionTest {
    private static ChatModels.Item item(String id, ChatModels.Kind kind, String text, String status) {
        return new ChatModels.Item(id, kind, null, text, null, null, null, null, status, Collections.emptyList());
    }

    private static List<ChatModels.Item> conversation() {
        return new ArrayList<>(Arrays.asList(
            item("u", ChatModels.Kind.USER, "Refactor the parser", null),
            item("a", ChatModels.Kind.ASSISTANT, "Done with the first half. Now the tests.", null),
            item("s", ChatModels.Kind.SYSTEM, "Conversation compacted \u00b7 auto \u00b7 168k tokens",
                ChatModels.COMPACTED),
            item("a2", ChatModels.Kind.ASSISTANT, "Continuing with the tests where I left off.", null),
            item("n", ChatModels.Kind.SYSTEM, "Background command \"make\" completed (exit code 0)", "ok")));
    }

    private static Context context() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    private static ViewGroup bind(ChatAdapter adapter, Context c, int position) {
        FrameLayout parent = new FrameLayout(c);
        ChatAdapter.Holder holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(position));
        adapter.onBindViewHolder(holder, position);
        return (ViewGroup) holder.itemView;
    }

    @Test
    public void theWorkingRowReadsCompactingWhileTheDaemonSaysSo() {
        Context c = context();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        adapter.submitList(conversation());
        adapter.setAgentState("idle", false);
        assertEquals(false, adapter.showsWorkingRow());
        adapter.setCompacting(true);
        assertTrue("a compaction is a row, also when idle", adapter.showsWorkingRow());
        adapter.setCompacting(false);
        assertEquals(false, adapter.showsWorkingRow());
        adapter.setAgentState("working", false, System.currentTimeMillis() - 5000);
        assertTrue(adapter.showsWorkingRow());
    }

    @Test
    public void aCompactionIsADividerAndATaskNoticeIsNot() {
        Context c = context();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        adapter.submitList(conversation());
        ViewGroup divider = bind(adapter, c, 2);
        ViewGroup row = (ViewGroup) divider.getChildAt(0);
        assertEquals("rule, text, rule", 3, row.getChildCount());
        assertEquals("Conversation compacted \u00b7 auto \u00b7 168k tokens",
            ((TextView) row.getChildAt(1)).getText().toString());
        ViewGroup notice = (ViewGroup) bind(adapter, c, 4).getChildAt(0);
        assertEquals("dot and summary", 2, notice.getChildCount());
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
        for (boolean compacting : new boolean[] {false, true}) {
            Context c = context();
            ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
            adapter.setTypography(null, 16f);
            List<ChatModels.Item> items = conversation();
            if (compacting) items = items.subList(0, 2);
            adapter.submitList(items);
            if (compacting) {
                adapter.setAgentState("working", false, System.currentTimeMillis() - 380_000);
                adapter.setCompacting(true, System.currentTimeMillis() - 380_000);
            }
            int w = 1080;
            int h = compacting ? 420 : 560;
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
                (compacting ? "compacting-row-" : "compacted-divider-") + mode + ".png"))) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
        }
    }
}
