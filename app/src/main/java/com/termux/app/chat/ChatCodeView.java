package com.termux.app.chat;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Layout;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.widget.LinearLayout;
import android.widget.OverScroller;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;
import androidx.core.text.PrecomputedTextCompat;
import androidx.core.widget.TextViewCompat;

/**
 * Code with a line number gutter. The code is one selectable {@link TextView} that holds exactly the file's
 * text, so selecting and copying across lines gives the file's text; the gutter is a separate view that
 * paints the numbers of the visible lines from the code's layout, so it can neither be selected nor copied
 * and stays aligned with wrapped lines.
 *
 * <p>The code view has the size of the viewport and scrolls itself, instead of sitting as tall as the file
 * in a ScrollView: a hardware accelerated view records its whole display list on every invalidate, and with
 * a file-sized TextView that meant every line with every span each time a selection handle moved. Now only
 * the lines in the window are drawn. Lines do not wrap by default and scroll sideways; the gutter stays in
 * place and follows the vertical scroll.
 */
final class ChatCodeView extends LinearLayout {
    private final CodeText code;
    private final Gutter gutter;
    private boolean wrap;
    private int[] lineStarts = new int[] {0};
    private String[] numbers = new String[1];
    private int targetStart;
    private int targetEnd;
    private final Paint numberPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tintPaint = new Paint();
    private int gutterBg;

    /** Number of gutter lines painted so far, for tests: it must follow the window, not the file. */
    int gutterLinesDrawn;

    ChatCodeView(@NonNull Context context) {
        super(context);
        float density = context.getResources().getDisplayMetrics().density;
        setOrientation(HORIZONTAL);
        // A baseline aligned row measures its weighted child twice: the whole text laid out two times
        setBaselineAligned(false);

        code = new CodeText(context);
        code.setTypeface(Typeface.MONOSPACE);
        code.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        code.setLineSpacing(0f, 1.28f);
        // Cheap layout: no hyphenation, no optimal line breaking
        code.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
        code.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        code.setHorizontallyScrolling(true);
        code.setTextIsSelectable(true);
        code.setVerticalScrollBarEnabled(true);
        code.setHorizontalScrollBarEnabled(false);
        code.setPadding(Math.round(10 * density), Math.round(10 * density), Math.round(16 * density),
            Math.round(24 * density));

        numberPaint.setTypeface(Typeface.MONOSPACE);
        numberPaint.setTextSize(code.getTextSize());
        numberPaint.setTextAlign(Paint.Align.RIGHT);
        gutter = new Gutter(context);

        code.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> gutter.invalidate());

        addView(gutter, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
        addView(code, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
    }

    /** Another font and size (sp) than the default monospace; call it before {@link #textParams}. */
    void setCodeFont(@NonNull Typeface face, float sizeSp) {
        code.setTypeface(face);
        code.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        numberPaint.setTypeface(face);
        numberPaint.setTextSize(code.getTextSize());
        gutter.requestLayout();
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

    /** The text metrics {@link ChatCode.Built#precompute} must measure with. Read on the main thread. */
    @NonNull
    PrecomputedTextCompat.Params textParams() {
        return TextViewCompat.getTextMetricsParams(code);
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
        this.numbers = new String[lineStarts.length];
        this.targetStart = targetStart;
        this.targetEnd = Math.max(targetStart, targetEnd);
        tintPaint.setColor(tint);
        setBackgroundColor(background);
        code.setTextColor(foreground);
        code.setHighlightColor(ColorUtils.setAlphaComponent(foreground, 60));
        gutterBg = ColorUtils.blendARGB(background, foreground, 0.06f);
        numberPaint.setColor(ColorUtils.setAlphaComponent(foreground, 130));
        boolean set = false;
        if (built.precomputed != null) {
            try {
                TextViewCompat.setPrecomputedText(code, built.precomputed);
                set = true;
            } catch (IllegalArgumentException e) {
                // other metrics than the TextView has now
            }
        }
        if (!set) code.setText(built.text);
        gutter.requestLayout();
        gutter.invalidate();
        if (targetStart > 0) scrollToLine(targetStart);
    }

    void setWrap(boolean wrap) {
        if (this.wrap == wrap) return;
        this.wrap = wrap;
        Layout layout = code.getLayout();
        int top = layout == null ? 0 : layout.getLineStart(layout.getLineForVertical(code.getScrollY()));
        code.setHorizontallyScrolling(!wrap);
        code.scrollTo(0, code.getScrollY());
        // Keep the line at the top at the top: the lines re-wrap
        code.scrollToOffset(top, 0);
    }

    /** Scrolls so that the 1-based {@code line} is near the top, with two lines of context above. */
    void scrollToLine(int line) {
        if (line < 1 || line > lineStarts.length) return;
        code.scrollToOffset(lineStarts[line - 1], 2);
    }

    /** The code. It has the viewport's size and scrolls itself. */
    private final class CodeText extends TextView {
        private final OverScroller scroller;
        private final GestureDetector detector;
        private final Runnable flingStep = this::flingStep;
        private boolean selecting;
        private int pendingOffset = -1;
        private int pendingContext;
        private Layout tintLayout;
        private int tintTop;
        private int tintBottom;

        CodeText(Context context) {
            super(context);
            scroller = new OverScroller(context);
            detector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public void onLongPress(@NonNull MotionEvent e) {
                    // From here on the finger moves a selection, it does not scroll
                    selecting = true;
                }

                @Override
                public boolean onFling(MotionEvent e1, @NonNull MotionEvent e2, float vx, float vy) {
                    if (selecting) return false;
                    startFling(vx, vy);
                    return true;
                }
            });
        }

        /** Scrolls so that the visual line of {@code offset} is {@code context} lines below the top. */
        void scrollToOffset(int offset, int context) {
            pendingOffset = offset;
            pendingContext = context;
            requestLayout();
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            Layout layout = getLayout();
            if (pendingOffset >= 0 && layout != null && getHeight() > 0) {
                int offset = Math.min(pendingOffset, layout.getText().length());
                int visual = layout.getLineForOffset(offset);
                int y = layout.getLineTop(Math.max(0, visual - pendingContext)) + getTotalPaddingTop();
                pendingOffset = -1;
                scrollTo(wrap ? 0 : getScrollX(), Math.min(Math.max(0, y), maxScrollY()));
            }
        }

        private int maxScrollY() {
            Layout layout = getLayout();
            if (layout == null) return 0;
            return Math.max(0, layout.getHeight() + getTotalPaddingTop() + getTotalPaddingBottom()
                - getHeight());
        }

        private int maxScrollX() {
            Layout layout = getLayout();
            if (layout == null || wrap) return 0;
            float widest = 0;
            for (int i = 0; i < layout.getLineCount(); i++) widest = Math.max(widest, layout.getLineWidth(i));
            return Math.max(0, (int) Math.ceil(widest) + getTotalPaddingLeft() + getTotalPaddingRight()
                - getWidth());
        }

        private void startFling(float vx, float vy) {
            scroller.fling(getScrollX(), getScrollY(), (int) -vx, (int) -vy, 0, maxScrollX(), 0,
                maxScrollY());
            postOnAnimation(flingStep);
        }

        private void flingStep() {
            if (scroller.computeScrollOffset()) {
                scrollTo(scroller.getCurrX(), scroller.getCurrY());
                postOnAnimation(flingStep);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                scroller.abortAnimation();
                selecting = false;
                // The code scrolls itself, the sheet must not take the drag; it still drags by its header
                ViewParent parent = getParent();
                if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
            }
            boolean handled = super.onTouchEvent(ev);
            detector.onTouchEvent(ev);
            return handled;
        }

        @Override
        protected void onScrollChanged(int l, int t, int oldl, int oldt) {
            super.onScrollChanged(l, t, oldl, oldt);
            if (t != oldt) gutter.invalidate();
        }

        @Override
        protected void onDetachedFromWindow() {
            removeCallbacks(flingStep);
            scroller.abortAnimation();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            Layout layout = getLayout();
            if (targetStart > 0 && layout != null && targetStart <= lineStarts.length) {
                if (layout != tintLayout) {
                    int last = Math.min(targetEnd, lineStarts.length);
                    int first = layout.getLineForOffset(lineStarts[targetStart - 1]);
                    int end = last < lineStarts.length ? layout.getLineForOffset(lineStarts[last]) - 1
                        : layout.getLineCount() - 1;
                    tintTop = getTotalPaddingTop() + layout.getLineTop(first);
                    tintBottom = getTotalPaddingTop() + layout.getLineBottom(Math.max(first, end));
                    tintLayout = layout;
                }
                // Behind the text, and not part of it: changing it never lays the text out again
                canvas.drawRect(getScrollX(), tintTop, getScrollX() + getWidth(), tintBottom, tintPaint);
            }
            super.onDraw(canvas);
        }
    }

    /** Paints the numbers of the visible lines from the code's layout and scroll position. */
    private final class Gutter extends View {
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
            if (layout == null || layout.getLineCount() == 0) return;
            int scrollY = code.getScrollY();
            int pad = code.getTotalPaddingTop();
            // Only the window: the file may have thousands of lines
            int first = layout.getLineForVertical(Math.max(0, scrollY - pad));
            int last = Math.min(layout.getLineCount() - 1,
                layout.getLineForVertical(Math.max(0, scrollY - pad + getHeight())));
            for (int v = first; v <= last; v++) {
                int start = layout.getLineStart(v);
                int logical = logicalLine(start);
                int y0 = pad + layout.getLineTop(v) - scrollY;
                int y1 = pad + layout.getLineBottom(v) - scrollY;
                if (targetStart > 0 && logical + 1 >= targetStart && logical + 1 <= targetEnd) {
                    canvas.drawRect(0, y0, getWidth(), y1, tintPaint);
                }
                if (lineStarts[logical] == start) {
                    canvas.drawText(number(logical), getWidth() - padEnd,
                        pad + layout.getLineBaseline(v) - scrollY, numberPaint);
                }
                gutterLinesDrawn++;
            }
        }

        private String number(int logical) {
            String s = numbers[logical];
            if (s == null) numbers[logical] = s = String.valueOf(logical + 1);
            return s;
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
