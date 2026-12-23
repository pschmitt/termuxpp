package com.termux.app.chat;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * An image that fits the view and zooms: pinch to zoom around the fingers,
 * double tap to zoom in at the tap (or back out), drag to pan while zoomed.
 * Single taps and horizontal flings at the fitted size go to the
 * {@link Listener}, so the viewer can toggle its chrome and page.
 */
final class ZoomImageView extends ImageView {

    interface Listener {
        void onSingleTap();

        /** A horizontal fling while the image is not zoomed; dx &lt; 0 swipes left. */
        void onFling(float dx);
    }

    /** Most zoom, relative to the fitted size; real size when that is larger. */
    private static final float MAX_ZOOM = 8f;
    /** Zoom a double tap goes to, relative to the fitted size; real size when that is larger. */
    private static final float DOUBLE_TAP_ZOOM = 2.5f;

    private final Matrix matrix = new Matrix();
    private final float[] values = new float[9];
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;
    @Nullable private Listener listener;
    @Nullable private ValueAnimator animator;
    /** Scale of the fitted image; zoom is measured against it. */
    private float fitScale = 1f;
    /** The second tap of a double tap turned into a zoom by dragging. */
    private boolean scaled;

    ZoomImageView(@NonNull Context context) {
        super(context);
        setScaleType(ScaleType.MATRIX);
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(@NonNull ScaleGestureDetector d) {
                scaled = true;
                cancelAnimation();
                return true;
            }

            @Override
            public boolean onScale(@NonNull ScaleGestureDetector d) {
                float zoom = zoom();
                float factor = d.getScaleFactor();
                float target = Math.max(1f, Math.min(maxZoom(fitScale), zoom * factor));
                factor = target / zoom;
                matrix.postScale(factor, factor, d.getFocusX(), d.getFocusY());
                clampAndApply();
                return true;
            }
        });
        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(@NonNull MotionEvent e) {
                cancelAnimation();
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                if (listener != null) listener.onSingleTap();
                return true;
            }

            @Override
            public boolean onDoubleTap(@NonNull MotionEvent e) {
                scaled = false;
                return true;
            }

            /**
             * Zooms when the second tap ends: {@link #onDown} follows {@link #onDoubleTap} for the
             * same touch and would cancel an animation started there.
             */
            @Override
            public boolean onDoubleTapEvent(@NonNull MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_UP && !scaled) {
                    animateZoom(isZoomed() ? 1f : doubleTapZoom(fitScale), e.getX(), e.getY());
                }
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, @NonNull MotionEvent e2, float dx, float dy) {
                if (!isZoomed() || scaleDetector.isInProgress()) return false;
                matrix.postTranslate(-dx, -dy);
                clampAndApply();
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, @NonNull MotionEvent e2, float vx, float vy) {
                if (e1 == null || isZoomed() || listener == null) return false;
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                if (Math.abs(dx) > 48 * getResources().getDisplayMetrics().density
                    && Math.abs(dx) > Math.abs(dy)) {
                    listener.onFling(dx);
                    return true;
                }
                return false;
            }
        });
    }

    void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    boolean isZoomed() {
        return zoom() > 1.01f;
    }

    @Override
    public void setImageDrawable(@Nullable Drawable drawable) {
        super.setImageDrawable(drawable);
        fit();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        fit();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);
        // While zoomed the image keeps the gesture from parents.
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(isZoomed());
        return true;
    }

    /** So that a parent leaves a drag to the image while there is more of it that way. */
    @Override
    public boolean canScrollVertically(int direction) {
        Drawable d = getDrawable();
        if (d == null) return false;
        float[] at = position();
        float end = at[2] + d.getIntrinsicHeight() * at[0];
        return direction < 0 ? at[2] < -0.5f : end > getHeight() + 0.5f;
    }

    @Override
    public boolean canScrollHorizontally(int direction) {
        Drawable d = getDrawable();
        if (d == null) return false;
        float[] at = position();
        float end = at[1] + d.getIntrinsicWidth() * at[0];
        return direction < 0 ? at[1] < -0.5f : end > getWidth() + 0.5f;
    }

    /** Fits the image into the view, centred. */
    private void fit() {
        cancelAnimation();
        Drawable d = getDrawable();
        int vw = getWidth();
        int vh = getHeight();
        if (d == null || vw == 0 || vh == 0 || d.getIntrinsicWidth() <= 0 || d.getIntrinsicHeight() <= 0) {
            matrix.reset();
            setImageMatrix(matrix);
            return;
        }
        float dw = d.getIntrinsicWidth();
        float dh = d.getIntrinsicHeight();
        fitScale = Math.min(vw / dw, vh / dh);
        matrix.setScale(fitScale, fitScale);
        matrix.postTranslate((vw - dw * fitScale) / 2f, (vh - dh * fitScale) / 2f);
        setImageMatrix(matrix);
    }

    /** The zoom of a double tap for an image that is fitted at that scale. */
    static float doubleTapZoom(float fitScale) {
        return Math.max(DOUBLE_TAP_ZOOM, 1f / fitScale);
    }

    static float maxZoom(float fitScale) {
        return Math.max(MAX_ZOOM, 1f / fitScale);
    }

    private float zoom() {
        matrix.getValues(values);
        return fitScale == 0 ? 1f : values[Matrix.MSCALE_X] / fitScale;
    }

    /** Keeps the image on screen: centred where smaller than the view, edge to edge where larger. */
    private void clampAndApply() {
        Drawable d = getDrawable();
        if (d == null) return;
        RectF r = new RectF(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        matrix.mapRect(r);
        float vw = getWidth();
        float vh = getHeight();
        float dx = 0;
        float dy = 0;
        if (r.width() <= vw) dx = (vw - r.width()) / 2f - r.left;
        else if (r.left > 0) dx = -r.left;
        else if (r.right < vw) dx = vw - r.right;
        if (r.height() <= vh) dy = (vh - r.height()) / 2f - r.top;
        else if (r.top > 0) dy = -r.top;
        else if (r.bottom < vh) dy = vh - r.bottom;
        matrix.postTranslate(dx, dy);
        setImageMatrix(matrix);
    }

    /** Goes to that zoom around a point of the view, which stays in place as far as the edges allow. */
    private void animateZoom(float target, float fx, float fy) {
        if (getDrawable() == null || fitScale <= 0) return;
        cancelAnimation();
        float[] from = position();
        float factor = target / zoom();
        matrix.postScale(factor, factor, fx, fy);
        clampAndApply();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ValueAnimator.areAnimatorsEnabled()) return;
        float[] to = position();
        place(from, to, 0f);
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(220);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(a -> place(from, to, (float) a.getAnimatedValue()));
        animator.start();
    }

    /** Scale, left and top of the image. */
    private float[] position() {
        matrix.getValues(values);
        return new float[] {values[Matrix.MSCALE_X], values[Matrix.MTRANS_X], values[Matrix.MTRANS_Y]};
    }

    private void place(float[] from, float[] to, float at) {
        float scale = from[0] + (to[0] - from[0]) * at;
        matrix.setScale(scale, scale);
        matrix.postTranslate(from[1] + (to[1] - from[1]) * at, from[2] + (to[2] - from[2]) * at);
        setImageMatrix(matrix);
    }

    private void cancelAnimation() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }
}
