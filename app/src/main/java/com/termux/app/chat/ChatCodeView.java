package com.termux.app.chat;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.text.Layout;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;
import androidx.core.widget.NestedScrollView;

/**
 * Code with a line number gutter. The code is one selectable {@link TextView} that holds exactly the file's
 * text, so selecting and copying across lines gives the file's text; the gutter is a separate view that
 * paints the numbers from the code's layout, so it can neither be selected nor copied and stays aligned with
 * wrapped lines. Lines do not wrap by default and scroll sideways; the gutter stays in place.
 */
final class ChatCodeView extends NestedScrollView {
    private final TextView code;
    private final Gutter gutter;
    private final HorizontalScrollView hScroll;
    private boolean wrap;
    private int[] lineStarts = new int[] {0};
    private int targetStart;
    private int targetEnd;
    private int targetBg;
    private final Paint numberPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tintPaint = new Paint();
    private int gutterBg;

    ChatCodeView(@NonNull Context context) {
        super(context);
        float density = context.getResources().getDisplayMetrics().density;
        setFillViewport(true);

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);

        code = new TextView(context);
        code.setTypeface(Typeface.MONOSPACE);
        code.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        code.setLineSpacing(0f, 1.28f);
        code.setTextIsSelectable(true);
        code.setPadding(Math.round(10 * density), Math.round(10 * density), Math.round(16 * density),
            Math.round(24 * density));

        numberPaint.setTypeface(Typeface.MONOSPACE);
        numberPaint.setTextSize(code.getTextSize());
        numberPaint.setTextAlign(Paint.Align.RIGHT);
        gutter = new Gutter(context);

        hScroll = new HorizontalScrollView(context);
        hScroll.setFillViewport(true);
        hScroll.setHorizontalScrollBarEnabled(false);
        hScroll.addView(code, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        hScroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol) applyWrap();
        });
        code.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> gutter.invalidate());

        row.addView(gutter, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.MATCH_PARENT));
        row.addView(hScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addView(row, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** The code text: exactly the file's text, without line numbers. */
    @NonNull
    CharSequence codeText() {
        return code.getText();
    }

    /** The view that holds the code, for tests. */
    @NonNull
    TextView codeView() {
        return code;
    }

    boolean isWrapping() {
        return wrap;
    }

    /**
     * Shows built code.
     *
     * @param background the code area's colour; the gutter is a shade of it
     * @param tint the colour of the targeted lines, also used behind their numbers
     */
    void setCode(@NonNull ChatCode.Built built, int foreground, int background, int tint, int targetStart,
                 int targetEnd) {
        this.lineStarts = built.lineStarts;
        this.targetStart = targetStart;
        this.targetEnd = Math.max(targetStart, targetEnd);
        this.targetBg = tint;
        setBackgroundColor(background);
        code.setTextColor(foreground);
        code.setHighlightColor(ColorUtils.setAlphaComponent(foreground, 60));
        gutterBg = ColorUtils.blendARGB(background, foreground, 0.06f);
        numberPaint.setColor(ColorUtils.setAlphaComponent(foreground, 130));
        code.setText(built.text);
        gutter.requestLayout();
        gutter.invalidate();
        if (targetStart > 0) scrollToLine(targetStart);
    }

    void setWrap(boolean wrap) {
        this.wrap = wrap;
        applyWrap();
    }

    private void applyWrap() {
        int viewport = hScroll.getWidth();
        if (wrap) {
            if (viewport > 0) code.setWidth(viewport);
        } else {
            code.setMaxWidth(Integer.MAX_VALUE);
            code.setMinWidth(viewport);
        }
        code.requestLayout();
    }

    /** Scrolls so that the 1-based {@code line} is near the top, with two lines of context above. */
    void scrollToLine(int line) {
        post(() -> {
            Layout layout = code.getLayout();
            if (layout == null || line < 1 || line > lineStarts.length) return;
            int visual = layout.getLineForOffset(lineStarts[line - 1]);
            int contextTop = layout.getLineTop(Math.max(0, visual - 2));
            scrollTo(0, contextTop + code.getTotalPaddingTop());
        });
    }

    /** Paints the line numbers from the code's layout. */
    private final class Gutter extends View {
        private final Rect clip = new Rect();
        private final int padStart;
        private final int padEnd;

        Gutter(Context context) {
            super(context);
            float density = context.getResources().getDisplayMetrics().density;
            padStart = Math.round(8 * density);
            padEnd = Math.round(8 * density);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int digits = Math.max(2, String.valueOf(lineStarts.length).length());
            int w = padStart + padEnd + (int) Math.ceil(numberPaint.measureText("0") * digits);
            setMeasuredDimension(w, MeasureSpec.getSize(heightSpec));
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            Layout layout = code.getLayout();
            canvas.drawColor(gutterBg);
            if (layout == null) return;
            if (!canvas.getClipBounds(clip)) return;
            int top = code.getTotalPaddingTop();
            int first = layout.getLineForVertical(Math.max(0, clip.top - top));
            int last = layout.getLineForVertical(Math.max(0, clip.bottom - top));
            for (int v = first; v <= last && v < layout.getLineCount(); v++) {
                int start = layout.getLineStart(v);
                int logical = logicalLine(start);
                int y0 = top + layout.getLineTop(v);
                int y1 = top + layout.getLineBottom(v);
                if (targetStart > 0 && logical + 1 >= targetStart && logical + 1 <= targetEnd) {
                    tintPaint.setColor(targetBg);
                    canvas.drawRect(0, y0, getWidth(), y1, tintPaint);
                }
                if (lineStarts[logical] == start) {
                    canvas.drawText(String.valueOf(logical + 1), getWidth() - padEnd,
                        top + layout.getLineBaseline(v), numberPaint);
                }
            }
        }

        /** The index of the logical line that holds {@code offset}. */
        private int logicalLine(int offset) {
            int lo = 0;
            int hi = lineStarts.length - 1;
            while (lo < hi) {
                int mid = (lo + hi + 1) >>> 1;
                if (lineStarts[mid] <= offset) lo = mid; else hi = mid - 1;
            }
            return lo;
        }
    }
}
