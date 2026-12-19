package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatStagedThumbTest {
    private static Bitmap bitmap(int color) {
        Bitmap b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(b);
        canvas.drawColor(color);
        return b;
    }

    private static byte[] png(int color) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap(color).compress(Bitmap.CompressFormat.PNG, 100, out);
        return out.toByteArray();
    }

    @Test
    public void tappingThePictureOpensThePreviewAndTheBadgeOnlyRemoves() {
        Context c = org.robolectric.RuntimeEnvironment.getApplication();
        AtomicInteger previews = new AtomicInteger();
        AtomicInteger removals = new AtomicInteger();
        FrameLayout thumb = ChatStagedThumb.create(c, bitmap(Color.RED), 2,
            previews::incrementAndGet, removals::incrementAndGet);
        assertEquals("Preview image 2", ChatStagedThumb.picture(thumb).getContentDescription().toString());
        assertTrue(ChatStagedThumb.picture(thumb).isClickable());
        ChatStagedThumb.picture(thumb).performClick();
        assertEquals(1, previews.get());
        assertEquals(0, removals.get());
        ChatStagedThumb.removeBadge(thumb).performClick();
        assertEquals(1, previews.get());
        assertEquals(1, removals.get());
    }

    @Test
    public void theBadgeDoesNotCoverTheWholePicture() {
        Context c = org.robolectric.RuntimeEnvironment.getApplication();
        FrameLayout thumb = ChatStagedThumb.create(c, bitmap(Color.RED), 1, () -> { }, () -> { });
        thumb.measure(View.MeasureSpec.makeMeasureSpec(Math.round(64 * c.getResources().getDisplayMetrics().density),
            View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(Math.round(64
            * c.getResources().getDisplayMetrics().density), View.MeasureSpec.EXACTLY));
        View badge = ChatStagedThumb.removeBadge(thumb);
        View picture = ChatStagedThumb.picture(thumb);
        assertTrue(badge.getLayoutParams().width <= picture.getLayoutParams().width / 2);
    }

    @Test
    public void thePreviewShowsTheLocalImageInTheFullScreenViewer() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(com.termux.R.style.Theme_TermuxApp_DayNight_NoActionBar);
        List<byte[]> images = new ArrayList<>();
        images.add(png(Color.RED));
        images.add(png(Color.BLUE));
        FrameLayout thumb = ChatStagedThumb.create(activity, bitmap(Color.BLUE), 2,
            () -> ChatImageViewerDialog.showLocal(activity, images, 1), () -> { });
        ChatStagedThumb.picture(thumb).performClick();
        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        ZoomImageView zoom = findZoom(dialog.getWindow().getDecorView());
        assertNotNull("viewer has the zoomable image", zoom);
        assertNotNull(zoom.getDrawable());
        android.widget.TextView counter = findText(dialog.getWindow().getDecorView(), "2 of 2");
        assertNotNull("the second image is the one shown", counter);
    }

    private static ZoomImageView findZoom(View v) {
        if (v instanceof ZoomImageView) return (ZoomImageView) v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                ZoomImageView z = findZoom(g.getChildAt(i));
                if (z != null) return z;
            }
        }
        return null;
    }

    private static android.widget.TextView findText(View v, String text) {
        if (v instanceof android.widget.TextView && text.contentEquals(((android.widget.TextView) v).getText())) {
            return (android.widget.TextView) v;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.widget.TextView t = findText(g.getChildAt(i), text);
                if (t != null) return t;
            }
        }
        return null;
    }

    /** Renders the strip above the composer to $TPP_SCREENSHOTS; skipped when unset. */
    @Test
    public void rendersStripLight() throws Exception {
        renderStrip("light");
    }

    @Test
    @Config(qualifiers = "night")
    public void rendersStripDark() throws Exception {
        renderStrip("dark");
    }

    private void renderStrip(String mode) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        Context c = new ContextThemeWrapper(org.robolectric.RuntimeEnvironment.getApplication(),
            com.termux.R.style.Theme_TermuxApp_DayNight_NoActionBar);
        float d = c.getResources().getDisplayMetrics().density;
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(androidx.core.content.ContextCompat.getColor(c, com.termux.R.color.ui_surface));
        LinearLayout row = new LinearLayout(c);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPadding(Math.round(12 * d), Math.round(6 * d), Math.round(12 * d), Math.round(2 * d));
        int[] colors = {0xFF4C8BF5, 0xFFE8743B, 0xFF3BA776};
        for (int i = 0; i < colors.length; i++) {
            FrameLayout t = ChatStagedThumb.create(c, bitmap(colors[i]), i + 1, () -> { }, () -> { });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Math.round(64 * d), Math.round(64 * d));
            lp.setMarginEnd(Math.round(6 * d));
            row.addView(t, lp);
        }
        col.addView(row);
        ChatComposerBar bar = new ChatComposerBar(c,
            androidx.core.content.ContextCompat.getColor(c, com.termux.R.color.ui_surface),
            androidx.core.content.ContextCompat.getColor(c, com.termux.R.color.ui_on_surface),
            androidx.core.content.ContextCompat.getColor(c, com.termux.R.color.ui_on_surface_variant),
            new ChatComposerBar.Listener() {
                @Override public void onAttach() { }
                @Override public void onVoice() { }
                @Override public void onSend() { }
                @Override public void onStop() { }
            });
        bar.update(true, false, 0xFFD97757);
        LinearLayout composer = new LinearLayout(c);
        composer.setPadding(Math.round(12 * d), Math.round(8 * d), Math.round(12 * d), Math.round(14 * d));
        composer.addView(bar.pill, new LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(composer);
        int w = 1080;
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        col.layout(0, 0, w, col.getMeasuredHeight());
        Bitmap bmp = Bitmap.createBitmap(w, col.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
        col.draw(new Canvas(bmp));
        try (FileOutputStream out = new FileOutputStream(new File(dir, "attachment-strip-" + mode + ".png"))) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
