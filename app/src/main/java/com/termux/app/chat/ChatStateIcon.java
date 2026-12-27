package com.termux.app.chat;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.Keyframe;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.content.Context;
import android.content.res.ColorStateList;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.app.terminal.TmuxAgentStateIcon;

import java.util.Objects;

/**
 * The state of the agent after the conversation's name, with the symbols and the motion of tmux-harness's web UI:
 * the hourglass of a working agent turns over every five seconds, the bell of a waiting one rings every four.
 * In between nothing animates: the next move is one delayed message, and there is none while the icon is not on
 * the screen or the system's animations are off.
 */
final class ChatStateIcon extends ImageView {
    static final long TURN_EVERY_MS = 5000;
    static final long TURN_MS = 900;
    static final long RING_EVERY_MS = 4000;
    static final long RING_MS = 960;

    @Nullable private String state;
    @Nullable private Animator motion;
    private boolean scheduled;
    private final Runnable move = this::move;

    ChatStateIcon(@NonNull Context context) {
        super(context);
        setScaleType(ScaleType.FIT_CENTER);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setVisibility(GONE);
    }

    /** Shows {@code next}; null or an unknown state shows nothing. */
    void setState(@Nullable String next) {
        if (Objects.equals(next, state)) return;
        state = next;
        stop();
        TmuxAgentStateIcon icon = TmuxAgentStateIcon.forState(next);
        if (icon == null) {
            setVisibility(GONE);
            return;
        }
        setImageResource(icon.drawable);
        setImageTintList(ColorStateList.valueOf(ChatStateColors.of(getContext(), next)));
        setVisibility(VISIBLE);
        update();
    }

    @Nullable
    String state() {
        return state;
    }

    /** A move waits or runs (for the tests). */
    boolean isAnimating() {
        return scheduled || motion != null;
    }

    private long every() {
        return "working".equals(state) ? TURN_EVERY_MS : "waiting".equals(state) ? RING_EVERY_MS : 0;
    }

    private void update() {
        boolean want = every() > 0 && isAttachedToWindow() && isShown() && getWindowVisibility() == VISIBLE
            && ChatWorkingIndicator.animationsEnabled();
        if (!want) {
            stop();
        } else if (!scheduled && motion == null) {
            scheduled = true;
            postDelayed(move, every() - ("working".equals(state) ? TURN_MS : RING_MS));
        }
    }

    private void move() {
        scheduled = false;
        ObjectAnimator a;
        if ("working".equals(state)) {
            setPivotX(getWidth() / 2f);
            setPivotY(getHeight() / 2f);
            // Upside down the hourglass looks the same, so it goes back unseen
            a = ObjectAnimator.ofFloat(this, View.ROTATION, 0f, 180f);
            a.setInterpolator(new AccelerateDecelerateInterpolator());
            a.setDuration(TURN_MS);
        } else {
            setPivotX(getWidth() / 2f);
            setPivotY(getHeight() * 0.1f);
            a = ObjectAnimator.ofPropertyValuesHolder(this, PropertyValuesHolder.ofKeyframe(View.ROTATION,
                Keyframe.ofFloat(0f, 0f), Keyframe.ofFloat(1f / 6, 16f), Keyframe.ofFloat(2f / 6, -16f),
                Keyframe.ofFloat(3f / 6, 16f), Keyframe.ofFloat(4f / 6, -16f), Keyframe.ofFloat(1f, 0f)));
            a.setDuration(RING_MS);
        }
        a.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (motion != animation) return;
                motion = null;
                setRotation(0f);
                update();
            }
        });
        motion = a;
        a.start();
    }

    private void stop() {
        if (scheduled) removeCallbacks(move);
        scheduled = false;
        Animator a = motion;
        motion = null;
        if (a != null) a.cancel();
        setRotation(0f);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        update();
    }

    @Override protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        update();
    }

    @Override public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        if (isVisible) update();
        else stop();
    }
}
