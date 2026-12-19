package com.termux.app.chat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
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
import org.robolectric.RuntimeEnvironment;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The bottom of a chat as a whole: list with the working row, the floating activity button, strip, composer. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatBottomScreenshotTest {
    @Test public void light() throws Exception { render("light"); }

    @Test
    @Config(qualifiers = "night")
    public void dark() throws Exception { render("dark"); }

    private void render(String mode) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        for (float sp : new float[] {18f, 24f}) {
            Context c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
                R.style.Theme_TermuxApp_DayNight_NoActionBar);
            float d = c.getResources().getDisplayMetrics().density;
            int surface = ContextCompat.getColor(c, R.color.ui_surface);
            int fg = ContextCompat.getColor(c, R.color.ui_on_surface);
            int muted = ContextCompat.getColor(c, R.color.ui_on_surface_variant);
            int accent = 0xFFD97757;

            ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
            adapter.setTypography(null, sp);
            List<ChatModels.Item> items = new ArrayList<>(Arrays.asList(
                new ChatModels.Item("u", ChatModels.Kind.USER, "2026-01-02T03:04:05Z", "Run the tests", null, null,
                    null, null, null, Collections.emptyList()),
                new ChatModels.Item("a", ChatModels.Kind.ASSISTANT, null,
                    "Sure. I will run the whole workspace suite and report what fails.", null, null, null, null,
                    null, Collections.emptyList()),
                new ChatModels.Item("t", ChatModels.Kind.TOOL_CALL, null, "", "Bash", "Bash: cargo test", null, null,
                    "running", Collections.emptyList())));
            adapter.submitList(items);
            adapter.setAgentState("working", false, System.currentTimeMillis() - 42_000);

            FrameLayout listFrame = new FrameLayout(c);
            RecyclerView rv = new RecyclerView(c);
            rv.setLayoutManager(new LinearLayoutManager(c));
            rv.setAdapter(adapter);
            rv.setClipToPadding(false);
            rv.setPadding(0, 0, 0, Math.round(50 * d));
            listFrame.addView(rv, new FrameLayout.LayoutParams(-1, -1));
            ChatActivityChip chip = new ChatActivityChip(c, surface, muted, accent, () -> { });
            List<ChatModels.Task> tasks = new ArrayList<>();
            tasks.add(new ChatModels.Task("a", "shell", "a", null, "running", 1, 0, null));
            tasks.add(new ChatModels.Task("b", "shell", "b", null, "running", 1, 0, null));
            tasks.add(new ChatModels.Task("c", "agent", "c", null, "running", 1, 0, null));
            chip.bind(tasks);
            FrameLayout.LayoutParams chipLp = new FrameLayout.LayoutParams(
                Math.round(44 * d), Math.round(44 * d), Gravity.BOTTOM | Gravity.START);
            chipLp.setMarginStart(Math.round(8 * d));
            chipLp.bottomMargin = Math.round(6 * d);
            listFrame.addView(chip.view(), chipLp);

            LinearLayout col = new LinearLayout(c);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setBackgroundColor(surface);
            col.addView(listFrame, new LinearLayout.LayoutParams(-1, Math.round(300 * d)));
            LinearLayout strip = new LinearLayout(c);
            strip.setPadding(Math.round(12 * d), Math.round(6 * d), Math.round(12 * d), Math.round(2 * d));
            int[] colors = {0xFF4C8BF5, 0xFFE8743B};
            for (int i = 0; i < colors.length; i++) {
                Bitmap b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
                new Canvas(b).drawColor(colors[i]);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Math.round(64 * d), Math.round(64 * d));
                lp.setMarginEnd(Math.round(6 * d));
                strip.addView(ChatStagedThumb.create(c, b, i + 1, () -> { }, () -> { }), lp);
            }
            col.addView(strip, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
            ChatComposerBar bar = new ChatComposerBar(c, surface, fg, muted, new ChatComposerBar.Listener() {
                @Override public void onAttach() { }
                @Override public void onVoice() { }
                @Override public void onSend() { }
                @Override public void onStop() { }
            });
            bar.setTypography(null, sp);
            bar.input.setText("[Image #1] and the rest of the prompt, typed at the desktop");
            bar.update(true, false, accent);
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
                "chat-bottom-" + (int) sp + "sp-" + mode + ".png"))) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
        }
    }
}
