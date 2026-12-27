package com.termux.app.chat;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.util.TypedValue;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.termux.R;

/**
 * The header's one button for what is beside the agent: its panels and background tasks. It says how many run,
 * has a red dot when a panel failed and a thin bar of the steps while a progress panel runs; it is gone when there
 * is nothing. It is drawn once per change, and nothing in it moves.
 */
final class ChatBackgroundButton extends View {
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Drawable icon;
    private final float density;
    private final int quiet;
    private final int working;
    private final int failed;
    private final int done;
    private final int track;
    @Nullable private ChatBackground.Summary summary;

    ChatBackgroundButton(@NonNull Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        quiet = ChatStateColors.quiet(context);
        working = ChatStateColors.working(context);
        failed = ChatStateColors.failed(context);
        done = ChatStateColors.done(context);
        track = ColorUtils.setAlphaComponent(quiet, 70);
        icon = ContextCompat.getDrawable(context, R.drawable.ui_ic_layers).mutate();
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f,
            context.getResources().getDisplayMetrics()));
        setClickable(true);
        setFocusable(true);
        setVisibility(GONE);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(12));
        mask.setColor(Color.BLACK);
        setBackground(new InsetDrawable(new RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(quiet, 60)), null, mask), 0, (int) dp(5), 0,
            (int) dp(5)));
        // An inset background would pad the view
        setPadding(0, 0, 0, 0);
    }

    void show(@NonNull ChatBackground.Summary next) {
        boolean wider = summary == null || (summary.running > 0) != (next.running > 0)
            || String.valueOf(summary.running).length() != String.valueOf(next.running).length();
        summary = next;
        int visibility = next.shown ? VISIBLE : GONE;
        if (getVisibility() != visibility) setVisibility(visibility);
        String description = next.description();
        if (!description.contentEquals(getContentDescription() == null ? "" : getContentDescription())) {
            setContentDescription(description);
        }
        if (wider) requestLayout();
        invalidate();
    }

    @Nullable
    ChatBackground.Summary summary() {
        return summary;
    }

    private float contentWidth() {
        float w = dp(22);
        if (summary != null && summary.running > 0) {
            w += dp(5) + text.measureText(String.valueOf(summary.running));
        }
        return w;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension((int) Math.max(dp(48), Math.ceil(contentWidth() + dp(16))), (int) dp(48));
    }

    @Override protected void onDraw(@NonNull Canvas canvas) {
        ChatBackground.Summary s = summary;
        if (s == null) return;
        int ink = s.running > 0 ? working : quiet;
        float left = (getWidth() - contentWidth()) / 2f;
        float middle = getHeight() / 2f - (s.progress != null ? dp(2) : 0);
        int size = (int) dp(22);
        int top = Math.round(middle - size / 2f);
        icon.setBounds(Math.round(left), top, Math.round(left) + size, top + size);
        icon.setTint(ink);
        icon.draw(canvas);
        if (s.running > 0) {
            text.setColor(ink);
            Paint.FontMetrics m = text.getFontMetrics();
            canvas.drawText(String.valueOf(s.running), left + size + dp(5), middle - (m.ascent + m.descent) / 2f,
                text);
        }
        if (s.failed) {
            fill.setColor(failed);
            canvas.drawCircle(left + size, top + dp(1), dp(4.5f), fill);
        }
        ChatModels.PanelProgress p = s.progress;
        if (p == null) return;
        int n = p.steps.size();
        float barLeft = dp(8);
        float gap = dp(n > 12 ? 0.5f : 1.5f);
        float each = (getWidth() - 2 * barLeft - gap * (n - 1)) / n;
        float barTop = getHeight() - dp(10);
        for (int i = 0; i < n; i++) {
            fill.setColor(p.steps.get(i).finished() ? done : i == p.current ? working : track);
            float x = barLeft + i * (each + gap);
            rect.set(x, barTop, x + each, barTop + dp(3));
            canvas.drawRoundRect(rect, dp(2), dp(2), fill);
        }
    }

    private float dp(float v) {
        return v * density;
    }
}
