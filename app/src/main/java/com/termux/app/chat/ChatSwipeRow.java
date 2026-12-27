package com.termux.app.chat;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;

import com.termux.R;

/**
 * A row of the conversations list that is swiped left or right to close it, or held and dragged up and down to
 * reorder it (see {@link DragListener}), the way Material lists dismiss
 * items: the row follows the finger and fades, an error-coloured layer behind it reveals a trash icon and
 * "Close" on the side the row left, past the threshold (or with a fling) the row slides out and the list closes
 * the gap. {@link #restore()} brings it back when closing failed or is undone.
 *
 * <p>Only a mostly horizontal drag is taken over, so the list's vertical scroll and the bottom sheet's drag down
 * keep working; the parents are told not to intercept while a swipe is going on.
 */
final class ChatSwipeRow extends FrameLayout {
    /** Called once the row has been swiped away and starts collapsing. */
    interface OnSwipeClose {
        void onSwipeClose(@NonNull ChatSwipeRow row);
    }

    /**
     * A long press lifts the row; while the finger stays down it reports where the finger is, and the end. The
     * row only reports, the list moves the row and its neighbours.
     */
    interface DragListener {
        /** The row was lifted (after a haptic tick); {@code rawY} is where the finger is, in screen coordinates. */
        void onLift(@NonNull ChatSwipeRow row, float rawY);

        /** The finger moved; {@code rawY} is in screen coordinates. */
        void onDragMove(@NonNull ChatSwipeRow row, float rawY);

        /** The finger went up ({@code cancelled} false) or the gesture was cancelled. */
        void onDragEnd(@NonNull ChatSwipeRow row, boolean cancelled);
    }

    /** The fraction of the width that a slow drag has to pass. */
    static final float DISMISS_FRACTION = 0.35f;

    private final View content;
    private final LinearLayout reveal;
    private final ImageView revealIcon;
    private final TextView revealLabel;
    private final GradientDrawable revealBg;
    private final int touchSlop;
    private final int flingVelocity;
    /** The row's bottom margin in the list, kept while it is collapsed. */
    private int listMargin = -1;

    @Nullable private OnSwipeClose listener;
    @Nullable private DragListener dragListener;
    @Nullable private Runnable onSwipeEnd;
    private final Runnable longPress = this::lift;
    private boolean lifted;
    /** The finger that lifted the row has not moved since. */
    private boolean still;
    private float liftRawX;
    private float liftRawY;
    private float lastRawX;
    @Nullable private Runnable onHeld;
    private float lastRawY;
    @Nullable private VelocityTracker velocity;
    private float downX;
    private float downY;
    private boolean dragging;
    private boolean pastThreshold;
    private boolean closing;
    private int revealSide;

    ChatSwipeRow(@NonNull Context context, @NonNull View content, float cornerRadius, int dangerColor,
                 int onDangerColor) {
        super(context);
        this.content = content;
        ViewConfiguration vc = ViewConfiguration.get(context);
        touchSlop = vc.getScaledTouchSlop();
        flingVelocity = Math.max(vc.getScaledMinimumFlingVelocity() * 10, Math.round(500 * context.getResources()
            .getDisplayMetrics().density));

        revealBg = new GradientDrawable();
        revealBg.setCornerRadius(cornerRadius);
        revealBg.setColor(dangerColor);
        reveal = new LinearLayout(context);
        reveal.setGravity(Gravity.CENTER_VERTICAL);
        reveal.setBackground(revealBg);
        reveal.setVisibility(INVISIBLE);
        reveal.setPadding(dp(context, 20), 0, dp(context, 20), 0);

        revealIcon = new ImageView(context);
        revealIcon.setImageResource(R.drawable.ui_ic_delete);
        revealIcon.setImageTintList(ColorStateList.valueOf(onDangerColor));
        revealLabel = new TextView(context);
        revealLabel.setText("Close");
        revealLabel.setTextColor(onDangerColor);
        revealLabel.setTextSize(13.5f);
        revealLabel.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        setRevealSide(1);

        addView(reveal, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        addView(content, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ViewCompat.addAccessibilityAction(this, "Close conversation", (v, args) -> {
            if (closing) return false;
            animateOut(1);
            return true;
        });
    }

    void setOnSwipeClose(@Nullable OnSwipeClose listener) {
        this.listener = listener;
    }

    /** Called when the row was held and let go where it was, without reordering it. */
    void setOnHeld(@Nullable Runnable listener) {
        this.onHeld = listener;
    }

    /** Closes the row the way a swipe does. */
    void close() {
        if (!closing) animateOut(1);
    }

    boolean isClosing() {
        return closing;
    }

    /** Whether a finger is swiping the row or has lifted it; the list does not change under it. */
    boolean isBusy() {
        return dragging || lifted;
    }

    /** Called when a swipe ends (the row went out or sprang back): the list may apply what it held back. */
    void setOnSwipeEnd(@Nullable Runnable listener) {
        this.onSwipeEnd = listener;
    }

    /**
     * Closes the row without telling the swipe listener (its conversation is gone already): it fades and
     * collapses the way a swiped row does.
     */
    void dismiss() {
        if (closing) return;
        closing = true;
        removeCallbacks(longPress);
        content.animate().cancel();
        content.animate().alpha(0f).setDuration(170).withEndAction(() -> collapse(false)).start();
    }

    /** Enables lifting the row with a long press; null turns it off. */
    void setDragListener(@Nullable DragListener listener) {
        this.dragListener = listener;
    }

    /** The content view (the card): what the list lifts and shades while the row is dragged. */
    @NonNull
    View contentView() {
        return content;
    }

    boolean isLifted() {
        return lifted;
    }

    private void lift() {
        if (dragListener == null || closing || dragging || lifted) return;
        lifted = true;
        still = true;
        liftRawX = lastRawX;
        liftRawY = lastRawY;
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        content.setPressed(false);
        content.cancelPendingInputEvents();
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        dragListener.onLift(this, lastRawY);
    }

    /** The events of a lifted row: moves and the end are the list's, never a tap or a swipe. */
    private boolean handleLifted(@NonNull MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(ev.getRawX() - liftRawX) > touchSlop || Math.abs(ev.getRawY() - liftRawY) > touchSlop) {
                    still = false;
                }
                if (dragListener != null) dragListener.onDragMove(this, ev.getRawY());
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                lifted = false;
                if (dragListener != null) {
                    dragListener.onDragEnd(this, ev.getActionMasked() == MotionEvent.ACTION_CANCEL);
                }
                if (still && ev.getActionMasked() == MotionEvent.ACTION_UP && onHeld != null) onHeld.run();
                break;
            default:
                break;
        }
        return true;
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(longPress);
        super.onDetachedFromWindow();
    }

    /** Which side the reveal layer shows its content: {@code 1} for a row dragged right, {@code -1} for left. */
    private void setRevealSide(int side) {
        if (side == revealSide) return;
        revealSide = side;
        reveal.setGravity((side > 0 ? Gravity.START : Gravity.END) | Gravity.CENTER_VERTICAL);
        // The label sits on the inner side of the icon, which stays at the screen edge.
        reveal.removeAllViews();
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(getContext(), 20), dp(getContext(), 20));
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (side > 0) {
            labelLp.setMarginStart(dp(getContext(), 8));
            reveal.addView(revealIcon, iconLp);
            reveal.addView(revealLabel, labelLp);
        } else {
            labelLp.setMarginEnd(dp(getContext(), 8));
            reveal.addView(revealLabel, labelLp);
            reveal.addView(revealIcon, iconLp);
        }
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (closing) return true;
        lastRawX = ev.getRawX();
        lastRawY = ev.getRawY();
        if (lifted) return handleLifted(ev);
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                dragging = false;
                removeCallbacks(longPress);
                if (dragListener != null) postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                break;
            case MotionEvent.ACTION_MOVE: {
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop) removeCallbacks(longPress);
                if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    startDrag(ev);
                    return true;
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                break;
            default:
                break;
        }
        return false;
    }

    private void startDrag(MotionEvent ev) {
        removeCallbacks(longPress);
        dragging = true;
        pastThreshold = false;
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        // Start the translation where the slop was passed, so the row does not jump.
        downX = ev.getX();
        resetVelocity();
        velocity = VelocityTracker.obtain();
        velocity.addMovement(ev);
        content.cancelPendingInputEvents();
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (closing) return true;
        lastRawX = ev.getRawX();
        lastRawY = ev.getRawY();
        if (lifted) return handleLifted(ev);
        if (ev.getActionMasked() == MotionEvent.ACTION_UP || ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            removeCallbacks(longPress);
        }
        if (!dragging) {
            // Not ours yet (a tap on the padding, say): take a clear horizontal move, let the rest go.
            if (ev.getActionMasked() == MotionEvent.ACTION_MOVE) {
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.5f) startDrag(ev);
            }
            return ev.getActionMasked() == MotionEvent.ACTION_DOWN;
        }
        if (velocity != null) velocity.addMovement(ev);
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                drag(ev.getX() - downX);
                return true;
            case MotionEvent.ACTION_UP: {
                float dx = ev.getX() - downX;
                float vx = 0f;
                if (velocity != null) {
                    velocity.computeCurrentVelocity(1000);
                    vx = velocity.getXVelocity();
                }
                resetVelocity();
                dragging = false;
                int width = Math.max(1, getWidth());
                boolean far = Math.abs(dx) > width * DISMISS_FRACTION;
                boolean fling = Math.abs(vx) > flingVelocity && Math.signum(vx) == Math.signum(dx)
                    && Math.abs(dx) > touchSlop * 2;
                if (far || fling) {
                    animateOut(dx >= 0 ? 1 : -1);
                } else {
                    springBack();
                }
                if (onSwipeEnd != null) onSwipeEnd.run();
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                resetVelocity();
                dragging = false;
                springBack();
                if (onSwipeEnd != null) onSwipeEnd.run();
                return true;
            default:
                return true;
        }
    }

    private void resetVelocity() {
        if (velocity != null) {
            velocity.recycle();
            velocity = null;
        }
    }

    private void drag(float dx) {
        int width = Math.max(1, getWidth());
        float progress = Math.min(1f, Math.abs(dx) / (width * DISMISS_FRACTION));
        content.setTranslationX(dx);
        content.setAlpha(1f - 0.55f * Math.min(1f, Math.abs(dx) / width * 1.6f));
        if (dx != 0f) {
            setRevealSide(dx > 0 ? 1 : -1);
            reveal.setVisibility(VISIBLE);
        }
        revealBg.setAlpha(Math.round(90 + 165 * progress));
        boolean past = progress >= 1f;
        if (past != pastThreshold) {
            pastThreshold = past;
            performHapticFeedback(past ? HapticFeedbackConstants.CLOCK_TICK : HapticFeedbackConstants.KEYBOARD_TAP);
            float scale = past ? 1.25f : 1f;
            revealIcon.animate().scaleX(scale).scaleY(scale).setDuration(120)
                .setInterpolator(new OvershootInterpolator()).start();
        }
    }

    private void springBack() {
        content.animate().cancel();
        content.animate().translationX(0f).alpha(1f).setDuration(200)
            .setInterpolator(new DecelerateInterpolator())
            .withEndAction(() -> {
                reveal.setVisibility(INVISIBLE);
                revealIcon.setScaleX(1f);
                revealIcon.setScaleY(1f);
                pastThreshold = false;
            }).start();
    }

    /** Slides the row out to {@code side} and then collapses the gap; the listener is told at the start. */
    private void animateOut(int side) {
        closing = true;
        setRevealSide(side);
        reveal.setVisibility(VISIBLE);
        revealBg.setAlpha(255);
        int width = Math.max(1, getWidth());
        content.animate().cancel();
        content.animate().translationX(side * width).alpha(0f).setDuration(170)
            .setInterpolator(new AccelerateInterpolator(1.2f))
            .withEndAction(() -> collapse(true)).start();
    }

    private void collapse(boolean notify) {
        int from = getHeight();
        ViewGroup.LayoutParams lp = getLayoutParams();
        scaleMargin(lp, 1f);
        if (notify && listener != null) listener.onSwipeClose(this);
        ValueAnimator anim = ValueAnimator.ofFloat(1f, 0f);
        anim.setDuration(190);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            lp.height = Math.max(0, Math.round(from * f));
            scaleMargin(lp, f);
            reveal.setAlpha(f);
            setLayoutParams(lp);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                setVisibility(GONE);
            }
        });
        anim.start();
    }

    /** Brings a row that was swiped away back: it expands and slides in from where it left. */
    void restore() {
        if (!closing) return;
        ViewGroup.LayoutParams lp = getLayoutParams();
        int side = content.getTranslationX() >= 0 ? 1 : -1;
        int width = Math.max(1, getWidth());
        setVisibility(VISIBLE);
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int to = getMeasuredHeight();
        content.setTranslationX(side * width * 0.6f);
        content.setAlpha(0f);
        reveal.setVisibility(INVISIBLE);
        reveal.setAlpha(1f);
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(220);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            lp.height = Math.round(to * f);
            scaleMargin(lp, f);
            setLayoutParams(lp);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                scaleMargin(lp, 1f);
                setLayoutParams(lp);
                closing = false;
                pastThreshold = false;
                revealIcon.setScaleX(1f);
                revealIcon.setScaleY(1f);
                content.animate().translationX(0f).alpha(1f).setDuration(180)
                    .setInterpolator(new DecelerateInterpolator()).start();
            }
        });
        anim.start();
    }

    private void scaleMargin(@NonNull ViewGroup.LayoutParams lp, float f) {
        if (!(lp instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) lp;
        if (listMargin < 0) listMargin = m.bottomMargin;
        m.bottomMargin = Math.round(listMargin * f);
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
