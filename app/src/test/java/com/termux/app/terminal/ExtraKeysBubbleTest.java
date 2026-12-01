package com.termux.app.terminal;

import android.app.Activity;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowLooper;

import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class ExtraKeysBubbleTest {

    private FrameLayout parent;
    private View view;
    private ExtraKeysBubble bubble;
    private float placeX = 1f;
    private float placeY = 1f;
    private int restores;
    private long downTime;

    @Before
    public void setUp() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        parent = new FrameLayout(activity);
        view = new View(activity);
        view.setVisibility(View.GONE);
        parent.addView(view, new FrameLayout.LayoutParams(100, 100));
        activity.setContentView(parent);
        parent.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY));
        parent.layout(0, 0, 1000, 2000);
        bubble = new ExtraKeysBubble(view, new ExtraKeysBubble.Place() {
            @Override public float getX() { return placeX; }
            @Override public float getY() { return placeY; }
            @Override public void set(float x, float y) { placeX = x; placeY = y; }
        }, () -> restores++);
    }

    private void touch(int action, float x, float y) {
        long now = SystemClock.uptimeMillis();
        if (action == MotionEvent.ACTION_DOWN) downTime = now;
        MotionEvent event = MotionEvent.obtain(downTime, now, action, x, y, 0);
        try {
            view.dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    @Test
    public void startsAtTheBottomRightAndShowsOnlyWhenAsked() {
        assertEquals(View.GONE, view.getVisibility());
        bubble.setVisible(true);
        assertEquals(View.VISIBLE, view.getVisibility());
        // The free space is the parent without the bubble and a 12 px inset on each side.
        assertEquals(1000 - 100 - 12, view.getX(), 1f);
        assertEquals(2000 - 100 - 12, view.getY(), 1f);
        bubble.setVisible(false);
        assertEquals(View.GONE, view.getVisibility());
    }

    @Test
    public void aTapRestoresTheExtraKeys() {
        bubble.setVisible(true);
        touch(MotionEvent.ACTION_DOWN, 50, 50);
        touch(MotionEvent.ACTION_UP, 50, 50);
        assertEquals(1, restores);
    }

    @Test
    public void draggingMovesItAndItSettlesOnTheNearerEdge() {
        bubble.setVisible(true);
        float startX = view.getX();
        float startY = view.getY();
        touch(MotionEvent.ACTION_DOWN, 50, 50);
        touch(MotionEvent.ACTION_MOVE, 50 - 700, 50 - 800);
        assertTrue(view.getX() < startX);
        assertTrue(view.getY() < startY);
        touch(MotionEvent.ACTION_UP, 50 - 700, 50 - 800);
        assertEquals("a drag is not a tap", 0, restores);
        ShadowLooper.idleMainLooper(400, TimeUnit.MILLISECONDS);
        // Dragged to the left of the middle: it settles at the left edge and keeps its height.
        assertEquals(0f, placeX, 0f);
        assertEquals(12f, view.getX(), 1f);
        assertTrue(placeY > 0f && placeY < 1f);
    }

    @Test
    public void staysInsideTheWindow() {
        bubble.setVisible(true);
        touch(MotionEvent.ACTION_DOWN, 50, 50);
        touch(MotionEvent.ACTION_MOVE, 5000, 9000);
        assertEquals(1000 - 100 - 12, view.getX(), 1f);
        assertEquals(2000 - 100 - 12, view.getY(), 1f);
        touch(MotionEvent.ACTION_MOVE, -5000, -9000);
        assertEquals(12f, view.getX(), 1f);
        assertEquals(12f, view.getY(), 1f);
        touch(MotionEvent.ACTION_UP, -5000, -9000);
        assertFalse(restores > 0);
    }

    @Test
    public void keepsItsPlaceWhenTheWindowShrinks() {
        placeX = 1f;
        placeY = 1f;
        bubble.setVisible(true);
        parent.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY));
        parent.layout(0, 0, 1000, 1200);
        assertEquals(1200 - 100 - 12, view.getY(), 1f);
    }
}
