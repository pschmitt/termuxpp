package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowLooper;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
public class ZoomImageViewTest {
    private final AtomicInteger taps = new AtomicInteger();
    private final AtomicInteger flings = new AtomicInteger();
    private ZoomImageView view;

    @Before
    public void setUp() {
        Context c = RuntimeEnvironment.getApplication();
        view = new ZoomImageView(c);
        view.setListener(new ZoomImageView.Listener() {
            @Override public void onSingleTap() { taps.incrementAndGet(); }
            @Override public void onFling(float dx) { flings.incrementAndGet(); }
        });
        view.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 1000, 2000);
        show(1000, 1000);
    }

    @Test
    public void aDoubleTapZoomsInAtTheTapAndASecondOneBackOut() {
        float[] before = point(700, 1100);
        doubleTap(700, 1100);
        assertEquals(2.5f, scale(), 0.01f);
        float[] after = point(700, 1100);
        assertEquals(before[0], after[0], 1f);
        assertEquals(before[1], after[1], 1f);
        assertEquals("it is no single tap", 0, taps.get());

        doubleTap(300, 300);
        assertFalse(view.isZoomed());
        assertEquals("whole and centred", 500f, value(Matrix.MTRANS_Y), 0.5f);
        assertEquals(0f, value(Matrix.MTRANS_X), 0.5f);
        assertEquals(0, taps.get());
    }

    @Test
    public void aSingleTapStaysOne() {
        tap(500, 500);
        idle();
        assertEquals(1, taps.get());
        assertFalse(view.isZoomed());
    }

    @Test
    public void aSwipePagesOnlyAtTheFittedSize() {
        swipe(800, 200);
        assertEquals(1, flings.get());
        doubleTap(500, 1000);
        float x = value(Matrix.MTRANS_X);
        swipe(800, 400);
        assertEquals("zoomed it pans", 1, flings.get());
        assertTrue(value(Matrix.MTRANS_X) < x);
    }

    @Test
    public void aLargePictureGoesToItsRealSizeAndASmallOneToTwoAndAHalfTimes() {
        assertEquals(2.5f, ZoomImageView.doubleTapZoom(1f), 0f);
        assertEquals(2.5f, ZoomImageView.doubleTapZoom(5f), 0f);
        assertEquals(4f, ZoomImageView.doubleTapZoom(0.25f), 0f);
        assertEquals(8f, ZoomImageView.maxZoom(1f), 0f);
        assertEquals(10f, ZoomImageView.maxZoom(0.1f), 0.01f);
        show(4000, 1000);
        assertEquals(0.25f, scale(), 0.001f);
        doubleTap(500, 1000);
        assertEquals(1f, scale(), 0.001f);
    }

    @Test
    public void onlyAZoomedPictureScrolls() {
        assertFalse(view.canScrollVertically(1));
        assertFalse(view.canScrollHorizontally(-1));
        doubleTap(500, 1000);
        assertTrue(view.canScrollVertically(1));
        assertTrue(view.canScrollVertically(-1));
        assertTrue(view.canScrollHorizontally(-1));
        doubleTap(500, 1000);
        assertFalse(view.canScrollVertically(1));
    }

    @Test
    public void theEdgesStayAtTheEdges() {
        // Beside the picture, above it on the left
        doubleTap(0, 100);
        assertEquals(2.5f, scale(), 0.01f);
        assertEquals(0f, value(Matrix.MTRANS_X), 0.5f);
        assertEquals(0f, value(Matrix.MTRANS_Y), 0.5f);
    }

    @Test
    public void draggingTheSecondTapZoomsAndIsNoDoubleTap() {
        tap(500, 1000);
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS);
        long down = SystemClock.uptimeMillis();
        send(down, MotionEvent.ACTION_DOWN, 500, 1000);
        for (int i = 1; i <= 10; i++) {
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS);
            send(down, MotionEvent.ACTION_MOVE, 500, 1000 + 20 * i);
        }
        float dragged = scale();
        assertTrue("" + dragged, dragged > 1.01f);
        send(down, MotionEvent.ACTION_UP, 500, 1200);
        idle();
        assertEquals(dragged, scale(), 0.001f);
        assertEquals(0, taps.get());
    }

    @Test
    public void anotherPictureWhileItZoomsIsShownWhole() {
        tap(500, 1000);
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS);
        tap(500, 1000);
        ShadowLooper.idleMainLooper(60, TimeUnit.MILLISECONDS);
        show(500, 500);
        idle();
        assertFalse(view.isZoomed());
        assertEquals(2f, scale(), 0.001f);
    }

    private void show(int width, int height) {
        view.setImageBitmap(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888));
    }

    private float value(int which) {
        float[] v = new float[9];
        view.getImageMatrix().getValues(v);
        return v[which];
    }

    private float scale() {
        return value(Matrix.MSCALE_X);
    }

    /** The point of the picture at that place of the view. */
    private float[] point(float x, float y) {
        return new float[] {(x - value(Matrix.MTRANS_X)) / scale(), (y - value(Matrix.MTRANS_Y)) / scale()};
    }

    private void doubleTap(float x, float y) {
        tap(x, y);
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS);
        tap(x, y);
        idle();
    }

    private void tap(float x, float y) {
        long down = SystemClock.uptimeMillis();
        send(down, MotionEvent.ACTION_DOWN, x, y);
        ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS);
        send(down, MotionEvent.ACTION_UP, x, y);
    }

    private void swipe(float from, float to) {
        long down = SystemClock.uptimeMillis();
        send(down, MotionEvent.ACTION_DOWN, from, 1000);
        for (int i = 1; i <= 8; i++) {
            ShadowLooper.idleMainLooper(12, TimeUnit.MILLISECONDS);
            send(down, MotionEvent.ACTION_MOVE, from + (to - from) * i / 8, 1000);
        }
        ShadowLooper.idleMainLooper(4, TimeUnit.MILLISECONDS);
        send(down, MotionEvent.ACTION_UP, to, 1000);
        idle();
    }

    private void send(long down, int action, float x, float y) {
        MotionEvent e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
        view.dispatchTouchEvent(e);
        e.recycle();
    }

    /** Until a tap is certain and an animation is over. */
    private static void idle() {
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS);
    }
}
