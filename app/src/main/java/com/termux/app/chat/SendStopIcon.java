package com.termux.app.chat;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.termux.R;

/** The composer's button icon: the send arrow at 0, the stop square at 1; between them the arrow leaves upwards. */
final class SendStopIcon extends Drawable {
    private final Drawable arrow;
    private final Drawable square;
    private float progress;

    SendStopIcon(@NonNull Context context) {
        arrow = icon(context, R.drawable.ui_ic_arrow_up);
        square = icon(context, R.drawable.ui_ic_stop);
    }

    private static Drawable icon(Context context, int id) {
        Drawable drawable = ContextCompat.getDrawable(context, id).mutate();
        drawable.setTint(Color.WHITE);
        return drawable;
    }

    float progress() {
        return progress;
    }

    void setProgress(float value) {
        if (value == progress) return;
        progress = value;
        invalidateSelf();
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        float sent = Math.min(1f, progress / 0.6f);
        float stop = Math.max(0f, (progress - 0.35f) / 0.65f);
        draw(canvas, arrow, 1f - sent, -sent * getBounds().height() * 0.35f);
        draw(canvas, square, stop, 0f);
    }

    private void draw(Canvas canvas, Drawable icon, float shown, float dy) {
        if (shown <= 0f) return;
        float scale = 0.4f + 0.6f * shown;
        int save = canvas.save();
        canvas.translate(0f, dy);
        canvas.scale(scale, scale, getBounds().exactCenterX(), getBounds().exactCenterY());
        icon.setBounds(getBounds());
        icon.setAlpha(Math.round(255 * shown));
        icon.draw(canvas);
        canvas.restoreToCount(save);
    }

    @Override
    public int getIntrinsicWidth() {
        return arrow.getIntrinsicWidth();
    }

    @Override
    public int getIntrinsicHeight() {
        return arrow.getIntrinsicHeight();
    }

    /** The button fades as a whole. */
    @Override
    public void setAlpha(int alpha) { }

    @Override
    public void setColorFilter(@Nullable ColorFilter filter) { }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
