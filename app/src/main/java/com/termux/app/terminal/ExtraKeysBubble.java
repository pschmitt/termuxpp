package com.termux.app.terminal;

import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;

import androidx.annotation.NonNull;

/**
 * The floating button that holds the minimized extra keys, like the bubbles of Android's apps. A tap restores
 * the extra keys; dragging moves it, and it settles on the nearer side edge. Its position is kept as a
 * fraction of the free space, so it stays where it was when the window changes size.
 */
public final class ExtraKeysBubble {

    /** Where the bubble's place is kept. */
    public interface Place {
        float getX();
        float getY();
        void set(float x, float y);
    }

    private final View bubble;
    private final Place preferences;
    private final Runnable onRestore;
    private final float slop;
    private final float inset;

    private float downRawX;
    private float downRawY;
    private float startX;
    private float startY;
    private boolean dragging;
    private boolean shown;

    public ExtraKeysBubble(@NonNull View bubble, @NonNull Place preferences,
                           @NonNull Runnable onRestore) {
        this.bubble = bubble;
        this.preferences = preferences;
        this.onRestore = onRestore;
        slop = ViewConfiguration.get(bubble.getContext()).getScaledTouchSlop();
        inset = 12 * bubble.getResources().getDisplayMetrics().density;
        bubble.setOnTouchListener(this::onTouch);
        bubble.setOnClickListener(v -> onRestore.run());
        // Keep the place when the window changes, like for the keyboard or a rotation.
        bubble.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (shown) applyPosition();
        });
        View parent = parent();
        if (parent != null) {
            parent.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (shown && (r - l != or - ol || b - t != ob - ot)) applyPosition();
            });
        }
    }

    private View parent() {
        return bubble.getParent() instanceof View ? (View) bubble.getParent() : null;
    }

    /** Show or hide the bubble. */
    public void setVisible(boolean visible) {
        if (visible == shown) return;
        shown = visible;
        bubble.animate().cancel();
        if (!visible) {
            bubble.setVisibility(View.GONE);
            return;
        }
        applyPosition();
        bubble.setVisibility(View.VISIBLE);
        bubble.setAlpha(0f);
        bubble.setScaleX(0.6f);
        bubble.setScaleY(0.6f);
        bubble.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(140)
            .setInterpolator(new DecelerateInterpolator()).start();
    }

    public boolean isVisible() {
        return shown;
    }

    /** Where the bubble sits for a fraction of the free space, from the top left of its parent. */
    float[] positionFor(float fractionX, float fractionY) {
        View parent = parent();
        if (parent == null) return new float[] {0f, 0f};
        float freeX = Math.max(0f, parent.getWidth() - sizeOf(bubble.getWidth(), true) - 2 * inset);
        float freeY = Math.max(0f, parent.getHeight() - sizeOf(bubble.getHeight(), false) - 2 * inset);
        return new float[] {inset + fractionX * freeX, inset + fractionY * freeY};
    }

    /** The bubble's size, from its layout parameters while it is hidden and so not measured yet. */
    private float sizeOf(int measured, boolean width) {
        if (measured > 0) return measured;
        ViewGroup.LayoutParams params = bubble.getLayoutParams();
        int declared = params == null ? 0 : width ? params.width : params.height;
        return Math.max(0, declared);
    }

    private void applyPosition() {
        float[] position = positionFor(preferences.getX(), preferences.getY());
        bubble.setX(position[0]);
        bubble.setY(position[1]);
    }

    private boolean onTouch(View view, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                startX = view.getX();
                startY = view.getY();
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = event.getRawX() - downRawX;
                float dy = event.getRawY() - downRawY;
                if (!dragging && Math.hypot(dx, dy) > slop) {
                    dragging = true;
                    if (view.getParent() != null) view.getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (dragging) move(startX + dx, startY + dy);
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (dragging) {
                    settle();
                } else {
                    view.performClick();
                }
                dragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (dragging) settle();
                dragging = false;
                return true;
            default:
                return true;
        }
    }

    private void move(float x, float y) {
        float[] low = positionFor(0f, 0f);
        float[] high = positionFor(1f, 1f);
        bubble.setX(Math.max(low[0], Math.min(high[0], x)));
        bubble.setY(Math.max(low[1], Math.min(high[1], y)));
    }

    /** Let go of the bubble: it settles on the nearer side edge, and the place is kept. */
    private void settle() {
        float[] low = positionFor(0f, 0f);
        float[] high = positionFor(1f, 1f);
        float freeX = high[0] - low[0];
        float freeY = high[1] - low[1];
        float fractionX = freeX <= 0 ? 1f : (bubble.getX() - low[0]) / freeX >= 0.5f ? 1f : 0f;
        float fractionY = freeY <= 0 ? 1f : Math.max(0f, Math.min(1f, (bubble.getY() - low[1]) / freeY));
        preferences.set(fractionX, fractionY);
        float[] target = positionFor(fractionX, fractionY);
        bubble.animate().x(target[0]).y(target[1]).setDuration(160)
            .setInterpolator(new DecelerateInterpolator()).start();
    }
}
