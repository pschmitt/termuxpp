package com.termux.app.chat;

import android.content.Context;
import android.text.Layout;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

/**
 * A vertical list of single-line text rows that also scrolls sideways when a row is wider than the list: all rows
 * move together, like the lines of a terminal. A drag keeps to the direction it starts in, so reading down a log
 * does not drift sideways.
 *
 * <p>Only rows that are bound are measured ({@link #fit}): how far the list scrolls grows with the widest row shown
 * so far, and a log of thousands of lines costs nothing for the ones nobody looked at.
 */
class SidewaysList extends RecyclerView {
    private static final int AXIS_NONE = 0;
    private static final int AXIS_SIDEWAYS = 1;
    private static final int AXIS_VERTICAL = 2;

    private final int slop;
    private int offset;
    private int widest;
    private int axis = AXIS_NONE;
    private float downX;
    private float downY;

    SidewaysList(@NonNull Context context) {
        super(context);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setLayoutManager(new Manager(context));
        setItemAnimator(null);
        setOverScrollMode(OVER_SCROLL_NEVER);
    }

    /** Call after a row's text was set: takes its width into account and moves it to the list's position. */
    void fit(@NonNull TextView row) {
        int width = (int) Math.ceil(Layout.getDesiredWidth(row.getText(), row.getPaint()))
            + row.getPaddingLeft() + row.getPaddingRight();
        if (width > widest) widest = width;
        row.scrollTo(offset, 0);
    }

    /** Back to the left edge, for other content. */
    void resetSideways() {
        widest = 0;
        moveTo(0);
    }

    /** How far the rows are scrolled to the left, in px. */
    int sidewaysOffset() {
        return offset;
    }

    private int maxOffset() {
        return Math.max(0, widest - getWidth());
    }

    private void moveTo(int x) {
        offset = x;
        for (int i = 0; i < getChildCount(); i++) getChildAt(i).scrollTo(x, 0);
    }

    @Override public void onChildAttachedToWindow(@NonNull View child) {
        // A row from the cache comes back without being bound again
        child.scrollTo(offset, 0);
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (offset > maxOffset()) moveTo(maxOffset());
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                axis = AXIS_NONE;
                downX = e.getX();
                downY = e.getY();
                break;
            case MotionEvent.ACTION_MOVE:
                if (axis == AXIS_NONE) {
                    float dx = Math.abs(e.getX() - downX);
                    float dy = Math.abs(e.getY() - downY);
                    if (Math.max(dx, dy) > slop) axis = dx > dy && maxOffset() > 0 ? AXIS_SIDEWAYS : AXIS_VERTICAL;
                }
                break;
            default:
                break;
        }
        return super.dispatchTouchEvent(e);
    }

    @Override public void onScrollStateChanged(int state) {
        // Kept through the fling that follows a drag
        if (state == SCROLL_STATE_IDLE) axis = AXIS_NONE;
    }

    private final class Manager extends LinearLayoutManager {
        Manager(Context context) {
            super(context);
        }

        @Override public boolean canScrollHorizontally() {
            return maxOffset() > 0;
        }

        @Override public int scrollHorizontallyBy(int dx, Recycler recycler, State state) {
            if (axis == AXIS_VERTICAL) return 0;
            int to = Math.max(0, Math.min(maxOffset(), offset + dx));
            int moved = to - offset;
            if (moved != 0) moveTo(to);
            return moved;
        }

        @Override public int scrollVerticallyBy(int dy, Recycler recycler, State state) {
            return axis == AXIS_SIDEWAYS ? 0 : super.scrollVerticallyBy(dy, recycler, state);
        }

        @Override public int computeHorizontalScrollOffset(@NonNull State state) {
            return offset;
        }

        @Override public int computeHorizontalScrollExtent(@NonNull State state) {
            return getWidth();
        }

        @Override public int computeHorizontalScrollRange(@NonNull State state) {
            return Math.max(widest, getWidth());
        }
    }
}
