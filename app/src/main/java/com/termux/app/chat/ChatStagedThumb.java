package com.termux.app.chat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;

/**
 * A thumbnail of an image staged for the next prompt, in the strip above the composer. Tapping the picture
 * previews it full screen; the small round badge in the corner removes it. They are separate views, so a tap
 * on the badge never reaches the picture.
 */
final class ChatStagedThumb {
    private ChatStagedThumb() { }

    /** The picture inside the wrapper returned by {@link #create}. */
    static ImageView picture(@NonNull FrameLayout thumb) {
        return (ImageView) thumb.getChildAt(0);
    }

    /** The remove badge inside the wrapper returned by {@link #create}. */
    static View removeBadge(@NonNull FrameLayout thumb) {
        return thumb.getChildAt(1);
    }

    /**
     * @param number 1-based position among the staged images, for the accessibility label
     */
    @NonNull
    static FrameLayout create(@NonNull Context context, @NonNull Bitmap bitmap, int number,
                              @NonNull Runnable onPreview, @NonNull Runnable onRemove) {
        FrameLayout wrap = new FrameLayout(context);
        ImageView iv = new ImageView(context);
        iv.setImageBitmap(bitmap);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setClipToOutline(true);
        GradientDrawable frame = new GradientDrawable();
        frame.setCornerRadius(dp(context, 10));
        iv.setBackground(frame);
        iv.setContentDescription("Preview image " + number);
        iv.setOnClickListener(v -> onPreview.run());
        wrap.addView(iv, new FrameLayout.LayoutParams(dp(context, 56), dp(context, 56),
            Gravity.BOTTOM | Gravity.START));

        TextView badge = new TextView(context);
        badge.setText("×");
        badge.setTextColor(0xFFFFFFFF);
        badge.setTextSize(13);
        badge.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setIncludeFontPadding(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xDD181820);
        bg.setStroke(dp(context, 1), 0x88FFFFFF);
        badge.setBackground(bg);
        badge.setContentDescription("Remove image " + number);
        badge.setOnClickListener(v -> onRemove.run());
        wrap.addView(badge, new FrameLayout.LayoutParams(dp(context, 20), dp(context, 20),
            Gravity.TOP | Gravity.END));
        return wrap;
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
