package com.termux.app.chat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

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
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/** The composer with one resolved and one unresolved [Image #N] chip, and a user bubble with an inline chip. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatChipsScreenshotTest {
    @Test public void light() throws Exception { render("light"); }

    @Test
    @Config(qualifiers = "night")
    public void dark() throws Exception { render("dark"); }

    private static Bitmap photo() {
        Bitmap b = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 160, 90, 0xFF3B82F6, 0xFFF59E0B, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, 160, 90, p);
        p.setShader(null);
        p.setColor(0xFFFFFFFF);
        cv.drawCircle(120, 28, 14, p);
        p.setColor(0xFF14532D);
        cv.drawCircle(40, 100, 50, p);
        return b;
    }

    private void render(String mode) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        Context c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
        float d = c.getResources().getDisplayMetrics().density;
        int surface = ContextCompat.getColor(c, R.color.ui_surface);
        int fg = ContextCompat.getColor(c, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(c, R.color.ui_on_surface_variant);
        int accent = 0xFFD97757;
        ChatChips.Thumbs thumbs = (id, cb) -> cb.onSuccess(photo());

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(surface);
        col.setPadding(0, Math.round(12 * d), 0, 0);

        // A user bubble with an inline chip
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        adapter.setTypography(null, 16f);
        adapter.setChipThumbs(thumbs);
        ChatModels.ImageRef img = new ChatModels.ImageRef("abc", "/v1/images/abc", "image/png", null);
        ChatModels.Item item = new ChatModels.Item("u", ChatModels.Kind.USER, null,
            "What is wrong with [Image #1] and the other one, [Image #2]?", null, null, null, null, null,
            Collections.singletonList(img),
            java.util.Arrays.asList(new ChatModels.ImageChip("[Image #1]", "abc"),
                new ChatModels.ImageChip("[Image #2]", null)));
        adapter.submitList(Collections.singletonList(item));
        FrameLayout parent = new FrameLayout(c);
        ChatAdapter.Holder holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0));
        adapter.onBindViewHolder(holder, 0);
        col.addView(holder.itemView, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        // The composer
        ChatComposerBar bar = new ChatComposerBar(c, surface, fg, muted, new ChatComposerBar.Listener() {
            @Override public void onAttach() { }
            @Override public void onVoice() { }
            @Override public void onSend() { }
            @Override public void onStop() { }
        });
        bar.setTypography(null, 16f);
        ChatChips chips = new ChatChips(c, thumbs);
        ChatChips.Composer composer = chips.attach(bar.input, id -> { });
        Map<String, String> images = new HashMap<>();
        images.put("[Image #1]", "abc");
        bar.input.setText("[Image #1] vs [Image #2], which is right?");
        composer.setImages(images);
        bar.update(true, false, accent);
        LinearLayout wrap = new LinearLayout(c);
        wrap.setPadding(Math.round(12 * d), Math.round(8 * d), Math.round(12 * d), Math.round(14 * d));
        wrap.addView(bar.pill, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(wrap);

        int w = 1080;
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        col.layout(0, 0, w, col.getMeasuredHeight());
        Bitmap bmp = Bitmap.createBitmap(w, col.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
        col.draw(new Canvas(bmp));
        try (FileOutputStream out = new FileOutputStream(new File(dir, "chips-" + mode + ".png"))) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
