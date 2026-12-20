package com.termux.app.chat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

import androidx.appcompat.view.ContextThemeWrapper;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.color.MaterialColors;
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
import java.util.List;

/** The two pills and the prompt rail over a made-up conversation, light and dark. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatNavScreenshotTest {
    private static final String[] ASKS = {
        "Add a dark mode toggle to the settings screen",
        "The toggle does not survive a restart, can you check why?",
        "Write a test for the persistence bug",
        "Rename the preference key and migrate old values",
        "Update the docs for the new setting",
        "Can you also add the toggle to the quick settings tile?",
        "Run the whole suite once more and summarise",
    };

    private static List<ChatModels.Item> conversation() {
        List<ChatModels.Item> items = new ArrayList<>();
        for (int i = 0; i < ASKS.length; i++) {
            items.add(item("u" + i, ChatModels.Kind.USER, ASKS[i]));
            items.add(item("a" + i, ChatModels.Kind.ASSISTANT,
                "Done. I changed the settings code and the related tests, and the build is green."));
        }
        return items;
    }

    private static ChatModels.Item item(String id, ChatModels.Kind kind, String text) {
        return new ChatModels.Item(id, kind, null, text, null, null, null, null, null,
            java.util.Collections.emptyList());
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
            Context c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
                R.style.Theme_TermuxApp_DayNight_NoActionBar);
            float d = c.getResources().getDisplayMetrics().density;
            ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
            adapter.setTypography(null, sp);
            adapter.submitList(conversation());
            int w = 1080;
            int h = 1200;
            FrameLayout frame = new FrameLayout(c);
            RecyclerView rv = new RecyclerView(c);
            LinearLayoutManager lm = new LinearLayoutManager(c);
            rv.setLayoutManager(lm);
            rv.setAdapter(adapter);
            rv.setBackgroundColor(ContextCompat.getColor(c, R.color.ui_surface));
            frame.addView(rv);
            int shelf = ContextCompat.getColor(c, R.color.ui_session_shelf);
            int fg = ContextCompat.getColor(c, R.color.ui_on_surface);
            int muted = ContextCompat.getColor(c, R.color.ui_on_surface_variant);
            int outline = ContextCompat.getColor(c, R.color.ui_divider);
            int accent = MaterialColors.getColor(frame, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary,
                0xFF6750A4);

            ChatNavPill prompt = new ChatNavPill(c, R.drawable.ui_ic_arrow_up, "Your prompt",
                "Jump to your previous prompt", sp, shelf, outline, fg, muted, accent);
            prompt.setCounter(ChatNav.counter(4, 7));
            frame.addView(prompt, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
            ((FrameLayout.LayoutParams) prompt.getLayoutParams()).topMargin = Math.round(6 * d);

            ChatNavPill latest = new ChatNavPill(c, R.drawable.ui_ic_arrow_down, "Latest",
                "Scroll to the latest message", sp, shelf, outline, fg, muted, accent);
            latest.setBadge(3);
            FrameLayout.LayoutParams latestLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            latestLp.bottomMargin = Math.round(6 * d);
            frame.addView(latest, latestLp);

            PromptRailView rail = new PromptRailView(c, accent, muted, sp);
            rail.setPrompts(adapter.userPositions(), adapter.getItemCount());
            rail.setCurrent(4);
            FrameLayout.LayoutParams railLp = new FrameLayout.LayoutParams(Math.round(96 * d),
                FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END);
            railLp.topMargin = Math.round(52 * d);
            railLp.bottomMargin = Math.round(56 * d);
            frame.addView(rail, railLp);

            frame.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
            frame.layout(0, 0, w, h);
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            frame.draw(new Canvas(bmp));
            try (FileOutputStream out = new FileOutputStream(new File(dir,
                "nav-pills-rail-" + (int) sp + "sp-" + mode + ".png"))) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
        }
    }
}
