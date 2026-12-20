package com.termux.app.chat;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

/**
 * A slim rail on the right edge of the Chat View's list: one short tick per prompt of yours, placed by the
 * prompt's place in the conversation, the current one longer, in the accent colour and with a "5 / 7" label.
 * One view for all ticks; their positions are worked out when the prompts or the size change, never per frame.
 * A touch on the rail's strip picks the nearest tick; dragging scrubs.
 */
final class PromptRailView extends View {
    interface Listener {
        /** The rail was touched (re-arms its idle timer). */
        void onRailTouched();

        /** A tick was picked, by a tap or by dragging to it. */
        void onPromptPicked(int index);
    }

    private final float density;
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint currentPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int accent;
    private int[] positions = new int[0];
    private int itemCount;
    private float[] ys = new float[0];
    private int current = -1;
    private int lastPicked = -1;
    @Nullable private Listener listener;

    PromptRailView(@NonNull Context context, int accent, int muted, float chatFontSp) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        this.accent = accent;
        tickPaint.setColor(ColorUtils.setAlphaComponent(muted, 170));
        tickPaint.setStrokeWidth(2 * density);
        tickPaint.setStrokeCap(Paint.Cap.ROUND);
        currentPaint.setColor(accent);
        currentPaint.setStrokeWidth(3 * density);
        currentPaint.setStrokeCap(Paint.Cap.ROUND);
        labelPaint.setColor(accent);
        labelPaint.setFakeBoldText(true);
        labelPaint.setTextAlign(Paint.Align.RIGHT);
        setFontSize(chatFontSp);
        setContentDescription("Your prompts");
    }

    void setFontSize(float chatFontSp) {
        labelPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, chatFontSp * 0.75f,
            getResources().getDisplayMetrics()));
        invalidate();
    }

    void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    /** The prompts' adapter positions (ascending) and the list's item count; recomputes the tick positions. */
    void setPrompts(@NonNull int[] positions, int itemCount) {
        this.positions = positions;
        this.itemCount = itemCount;
        computeYs();
        if (current >= positions.length) current = positions.length - 1;
        invalidate();
    }

    void setCurrent(int index) {
        if (index == current) return;
        current = index;
        invalidate();
    }

    int currentIndex() {
        return current;
    }

    /** Where a tick sits; the touch strip is this wide. */
    float stripWidth() {
        return 44 * density;
    }

    private float top() {
        return 8 * density;
    }

    private float bottom() {
        return Math.max(top(), getHeight() - 8 * density);
    }

    private void computeYs() {
        ys = new float[positions.length];
        for (int i = 0; i < positions.length; i++) {
            ys[i] = ChatNav.tickY(positions[i], itemCount, top(), bottom());
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        computeYs();
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        float right = getWidth() - 8 * density;
        for (int i = 0; i < ys.length; i++) {
            if (i == current) continue;
            canvas.drawLine(right - 10 * density, ys[i], right, ys[i], tickPaint);
        }
        if (current >= 0 && current < ys.length) {
            float y = ys[current];
            float left = right - 22 * density;
            canvas.drawLine(left, y, right, y, currentPaint);
            Paint.FontMetrics fm = labelPaint.getFontMetrics();
            float baseline = y - (fm.ascent + fm.descent) / 2f;
            canvas.drawText(ChatNav.railLabel(current, ys.length), left - 6 * density, baseline, labelPaint);
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (e.getX() < getWidth() - stripWidth() || ys.length == 0) return false;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            lastPicked = -1;
        } else if (ys.length == 0) {
            return false;
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            if (listener != null) listener.onRailTouched();
            int index = ChatNav.nearest(ys, e.getY());
            if (index >= 0 && index != lastPicked) {
                lastPicked = index;
                current = index;
                invalidate();
                if (listener != null) listener.onPromptPicked(index);
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (listener != null) listener.onRailTouched();
        }
        return true;
    }
}
