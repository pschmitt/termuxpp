package com.termux.app.chat;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import java.util.Locale;

/**
 * The composer's upload row, on top of the run row while large attachments go to the host: "Uploading 2 images
 * · 4.1 MB of 12 MB" and a thin bar. Small uploads never show it (see {@link #SHOW_FROM_BYTES}); it is gone, and takes
 * no space, otherwise. It changes only when the shown percentage or text does.
 */
final class ChatUploadRow extends LinearLayout {
    /** Uploads below this many bytes in all finish before a row would be worth drawing. */
    static final long SHOW_FROM_BYTES = 512 * 1024;

    private final TextView label;
    private final ProgressBar bar;
    @Nullable private String shownText;
    private int shownPercent = -1;

    ChatUploadRow(@NonNull Context context, int surface, int fg, int muted, int accent) {
        super(context);
        setOrientation(VERTICAL);
        setPadding(dp(14), dp(8), dp(14), dp(8));
        label = new TextView(context);
        label.setTextColor(fg);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        addView(label, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bar = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        GradientDrawable track = new GradientDrawable();
        track.setCornerRadius(dp(2));
        track.setColor(ColorUtils.setAlphaComponent(muted, 60));
        GradientDrawable fill = new GradientDrawable();
        fill.setCornerRadius(dp(2));
        fill.setColor(accent);
        android.graphics.drawable.LayerDrawable layers = new android.graphics.drawable.LayerDrawable(
            new android.graphics.drawable.Drawable[]{track,
                new android.graphics.drawable.ClipDrawable(fill, android.view.Gravity.START,
                    android.graphics.drawable.ClipDrawable.HORIZONTAL)});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        bar.setProgressDrawable(layers);
        LayoutParams barLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
        barLp.topMargin = dp(6);
        addView(bar, barLp);
        setVisibility(GONE);
    }

    void setTextSize(float sp) {
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * 0.875f);
    }

    /**
     * {@code files} uploads of {@code total} bytes, {@code sent} of them sent; {@code total} below
     * {@link #SHOW_FROM_BYTES} or a negative {@code sent} hides the row.
     */
    void bind(int files, boolean images, long sent, long total) {
        if (sent < 0 || total < SHOW_FROM_BYTES) {
            shownText = null;
            shownPercent = -1;
            if (getVisibility() != GONE) setVisibility(GONE);
            return;
        }
        String text = text(files, images, sent, total);
        int percent = (int) Math.min(100, sent * 100 / Math.max(1, total));
        if (!text.equals(shownText)) {
            shownText = text;
            label.setText(text);
        }
        if (percent != shownPercent) {
            shownPercent = percent;
            bar.setProgress(percent);
        }
        if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
    }

    /** "Uploading 2 images · 4.1 of 12 MB" ("file" when not all are images). */
    static String text(int files, boolean images, long sent, long total) {
        String noun = images ? "image" : "file";
        String what = files + " " + noun + (files == 1 ? "" : "s");
        return "Uploading " + what + " \u00b7 " + size(sent, total) + " of " + size(total, total);
    }

    /** In the unit of {@code scale}: KB below 1 MB, else MB, one decimal below 10. */
    static String size(long bytes, long scale) {
        if (scale < 1024 * 1024) return Math.max(0, bytes / 1024) + " KB";
        double mb = bytes / (1024.0 * 1024.0);
        return mb < 10 ? String.format(Locale.US, "%.1f MB", mb) : Math.round(mb) + " MB";
    }

    String labelText() {
        return label.getText().toString();
    }

    int progress() {
        return bar.getProgress();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
