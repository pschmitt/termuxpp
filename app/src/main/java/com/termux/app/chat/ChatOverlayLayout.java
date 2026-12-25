package com.termux.app.chat;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * The Chat View's column: header, messages, and below them the cards and the composer. What is below the messages
 * stands on top of them: the messages run on to the bottom edge and show wherever the composer has nothing to draw.
 * The list's padding keeps its end above the composer, and the pills in the messages' frame keep their place.
 */
@SuppressLint("ViewConstructor")
final class ChatOverlayLayout extends LinearLayout {
    @Nullable private FrameLayout messages;
    @Nullable private View list;
    /** Covers all of this layout and takes no room in it. */
    @Nullable private View sheet;
    private int gap;
    private boolean behind = true;
    /** The messages' own share of the height, and how far they run on below it. */
    private int share;
    private int under;

    ChatOverlayLayout(@NonNull Context context) {
        super(context);
        setOrientation(VERTICAL);
    }

    /** {@code messages}: a child of this layout; {@code list}: the scrolling view that fills it, {@code gap} px above its end. */
    void setMessages(@NonNull FrameLayout messages, @NonNull View list, int gap) {
        this.messages = messages;
        this.list = list;
        this.gap = gap;
        messages.setClipToPadding(false);
        list.setPadding(list.getPaddingLeft(), list.getPaddingTop(), list.getPaddingRight(), gap);
    }

    /** Adds a layer over the whole column. */
    void addSheet(@NonNull View sheet) {
        this.sheet = sheet;
        addView(sheet, new LayoutParams(LayoutParams.MATCH_PARENT, 0));
    }

    /** False while something opaque covers all of the room below the messages: nothing is drawn behind it then. */
    void setMessagesBehind(boolean behind) {
        if (this.behind == behind) return;
        this.behind = behind;
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (sheet != null) {
            // Its margin takes back the room its height takes
            LayoutParams lp = (LayoutParams) sheet.getLayoutParams();
            lp.height = Math.max(0, MeasureSpec.getSize(heightMeasureSpec) - getPaddingTop() - getPaddingBottom());
            lp.topMargin = -lp.height;
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        if (messages == null || list == null) return;
        share = messages.getMeasuredHeight();
        int below = 0;
        for (int i = indexOfChild(messages) + 1; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            LayoutParams lp = (LayoutParams) child.getLayoutParams();
            below += child.getMeasuredHeight() + lp.topMargin + lp.bottomMargin;
        }
        under = behind && share > 0 ? Math.max(0, below) : 0;
        if (messages.getPaddingBottom() != under) {
            messages.setPadding(0, 0, 0, under);
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) list.getLayoutParams();
            lp.bottomMargin = -under;
            list.setLayoutParams(lp);
            list.setPadding(list.getPaddingLeft(), list.getPaddingTop(), list.getPaddingRight(), gap + under);
        }
        messages.measure(MeasureSpec.makeMeasureSpec(messages.getMeasuredWidth(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(share + under, MeasureSpec.EXACTLY));
    }

    /** As a plain column, but the messages take only their share of it. */
    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int y = getPaddingTop();
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            if (child == sheet) {
                child.layout(getPaddingLeft(), getPaddingTop(), getPaddingLeft() + child.getMeasuredWidth(),
                    getPaddingTop() + child.getMeasuredHeight());
                continue;
            }
            LayoutParams lp = (LayoutParams) child.getLayoutParams();
            int x = getPaddingLeft() + lp.leftMargin;
            y += lp.topMargin;
            child.layout(x, y, x + child.getMeasuredWidth(), y + child.getMeasuredHeight());
            y += (child == messages ? share : child.getMeasuredHeight()) + lp.bottomMargin;
        }
    }
}
