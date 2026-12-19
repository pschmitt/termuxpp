package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Picture;
import android.graphics.Typeface;
import android.text.Layout;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewParent;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.widget.NestedScrollView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/**
 * Guards of the code view's performance design: it scrolls itself at viewport size, and the gutter paints
 * the window, not the file. The timings are Robolectric's, not a device's: use them to compare, not as
 * absolute numbers.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "night")
public class ChatCodeViewTest {
    private static final int W = 1080;
    private static final int H = 1600;

    private static String source(int lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines; i++) {
            if (i > 0) sb.append('\n');
            sb.append("    public static final String VALUE_").append(i).append(" = \"value ").append(i)
                .append("\"; // comment on line ").append(i);
        }
        return sb.toString();
    }

    private static Context context() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            com.termux.R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    private static void layout(View v, int w, int h) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, w, h);
    }

    private static ChatCodeView view(String content, int target) {
        ChatCodeView view = new ChatCodeView(context());
        ChatCode.Built built = ChatCode.build(content, null);
        built.precompute(view.textParams());
        view.setCode(built, 0xFFFFFFFF, 0xFF101010, 0x557AA2F7, target, target);
        layout(view, W, H);
        return view;
    }

    @Test
    public void theCodeScrollsItselfAtViewportSize() {
        ChatCodeView view = view(source(3000), 0);
        TextView code = view.codeView();
        assertEquals(H, code.getHeight());
        assertTrue(code.getLayout().getHeight() > 10 * H);
        for (ViewParent p = code.getParent(); p != null; p = p.getParent()) {
            assertFalse(p.getClass().getName(), p instanceof ScrollView
                || p instanceof HorizontalScrollView || p instanceof NestedScrollView);
        }
        assertTrue(code.isTextSelectable());
        assertEquals(Layout.BREAK_STRATEGY_SIMPLE, code.getBreakStrategy());
        assertEquals(Layout.HYPHENATION_FREQUENCY_NONE, code.getHyphenationFrequency());
        assertNotNull(view.textParams());
        assertTrue(view.codeText() instanceof android.text.Spannable);
    }

    @Test
    public void theGutterPaintsOnlyTheVisibleLines() {
        ChatCodeView view = view(source(3000), 0);
        TextView code = view.codeView();
        Bitmap bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(bmp));
        int lineHeight = code.getLineHeight();
        int visible = H / lineHeight + 3;
        assertTrue("drew " + view.gutterLinesDrawn, view.gutterLinesDrawn > 0);
        assertTrue("drew " + view.gutterLinesDrawn, view.gutterLinesDrawn <= visible);

        // after scrolling far down it is still a window
        view.gutterLinesDrawn = 0;
        code.scrollTo(0, 2000 * lineHeight);
        view.draw(new Canvas(bmp));
        assertTrue("drew " + view.gutterLinesDrawn, view.gutterLinesDrawn > 0);
        assertTrue("drew " + view.gutterLinesDrawn, view.gutterLinesDrawn <= visible);
    }

    @Test
    public void theTargetLineIsTwoLinesBelowTheTop() {
        ChatCodeView view = view(source(3000), 1500);
        TextView code = view.codeView();
        // the scroll is applied on layout
        layout(view, W, H);
        Layout l = code.getLayout();
        int top = l.getLineForVertical(code.getScrollY() - code.getTotalPaddingTop() + 1);
        assertEquals(1500 - 1 - 2, top);
        assertEquals(0, code.getText().toString().indexOf("    public static final String VALUE_0"));
    }

    @Test
    public void wrapKeepsTheTopLine() {
        ChatCodeView view = view(source(3000), 1500);
        layout(view, 500, H);
        Layout l = view.codeView().getLayout();
        int before = l.getLineStart(l.getLineForVertical(view.codeView().getScrollY()));
        view.setWrap(true);
        layout(view, 500, H);
        l = view.codeView().getLayout();
        int after = l.getLineStart(l.getLineForVertical(view.codeView().getScrollY()));
        assertTrue(l.getLineCount() > 3000);
        assertTrue("top moved from " + before + " to " + after, Math.abs(before - after) < 200);
    }

    /** Time of building text, measuring, laying out and recording one frame of the old and the new design. */
    @Test
    public void timingsOldAgainstNew() {
        String content = source(3000);
        Context context = context();
        float density = context.getResources().getDisplayMetrics().density;

        // Old design: the TextView is as tall as the file; the frame records all of it
        ChatCode.Built oldBuilt = ChatCode.build(content, null);
        long t0 = System.nanoTime();
        TextView old = new TextView(context);
        old.setTypeface(Typeface.MONOSPACE);
        old.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        old.setLineSpacing(0f, 1.28f);
        old.setTextIsSelectable(true);
        old.setPadding((int) (10 * density), (int) (10 * density), (int) (16 * density), (int) (24 * density));
        old.setText(oldBuilt.text);
        old.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        old.layout(0, 0, W, old.getMeasuredHeight());
        long oldUi = System.nanoTime() - t0;
        int oldHeight = old.getMeasuredHeight();
        long oldRecord = record(old, W, oldHeight);

        // New design: precomputed off the UI thread, viewport-sized
        t0 = System.nanoTime();
        ChatCodeView probe = new ChatCodeView(context);
        ChatCode.Built built = ChatCode.build(content, null);
        built.precompute(probe.textParams());
        long newOffUi = System.nanoTime() - t0;
        t0 = System.nanoTime();
        probe.setCode(built, 0xFFFFFFFF, 0xFF101010, 0x557AA2F7, 1500, 1500);
        long newSet = System.nanoTime() - t0;
        layout(probe, W, H);
        long newUi = System.nanoTime() - t0;
        // same, without PrecomputedText, on a fresh view
        ChatCodeView plain = new ChatCodeView(context);
        ChatCode.Built plainBuilt = ChatCode.build(content, null);
        t0 = System.nanoTime();
        plain.setCode(plainBuilt, 0xFFFFFFFF, 0xFF101010, 0x557AA2F7, 1500, 1500);
        layout(plain, W, H);
        long plainUi = System.nanoTime() - t0;
        long newRecord = record(probe.codeView(), probe.codeView().getWidth(), H);

        System.out.println("TIMING lines=3000 oldHeight=" + oldHeight + " newHeight=" + H);
        System.out.println("TIMING ui-thread build+measure+layout: old=" + oldUi / 1_000_000 + "ms new="
            + newUi / 1_000_000 + "ms (setCode " + newSet / 1_000_000
            + "ms; without precompute " + plainUi / 1_000_000 + "ms) (new off-UI precompute=" + newOffUi / 1_000_000 + "ms)");
        System.out.println("TIMING one frame recorded: old=" + oldRecord / 1000 + "us new="
            + newRecord / 1000 + "us");
        assertTrue(newRecord > 0 && oldRecord > 0);
    }

    /** Records the view like a hardware frame does: into a Picture of the whole view, not a clipped bitmap. */
    private static long record(View v, int w, int h) {
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 5; i++) {
            long t = System.nanoTime();
            Picture picture = new Picture();
            Canvas c = picture.beginRecording(w, h);
            v.draw(c);
            picture.endRecording();
            best = Math.min(best, System.nanoTime() - t);
        }
        return best;
    }
}
