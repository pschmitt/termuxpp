package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.termux.R;
import com.termux.app.HostLooks;

/**
 * The header's quiet second line: the computer and the window, as in tmux-harness's web UI, then what only the app
 * has there: the model, the reasoning effort and the usage pace. Those three are shown only as far as they fit whole
 * (the pace goes last); a connection status or an open panel's name takes the place of the whole line.
 */
final class ChatHeaderMeta extends ViewGroup {
    private final TextView host;
    private final TextView window;
    private final TextView model;
    private final TextView effort;
    private final TextView pace;
    private final TextView message;
    private final int gap;
    private final int muted;
    private final boolean[] placed = new boolean[6];

    ChatHeaderMeta(@NonNull Context context, int muted) {
        super(context);
        gap = dp(10);
        this.muted = muted;
        host = part(context, muted, 0);
        window = part(context, muted, R.drawable.ui_ic_terminal);
        window.setTypeface(Typeface.MONOSPACE);
        model = part(context, muted, 0);
        effort = part(context, muted, 0);
        pace = part(context, muted, 0);
        pace.setTypeface(Typeface.DEFAULT_BOLD);
        message = part(context, muted, 0);
    }

    @NonNull
    private TextView part(@NonNull Context context, int muted, int icon) {
        TextView t = new TextView(context);
        t.setTextColor(muted);
        t.setTextSize(13f);
        t.setSingleLine();
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        if (icon != 0) {
            Drawable d = ContextCompat.getDrawable(context, icon).mutate();
            d.setTintList(ColorStateList.valueOf(muted));
            d.setBounds(0, 0, dp(14), dp(14));
            t.setCompoundDrawablesRelative(d, null, null, null);
            t.setCompoundDrawablePadding(dp(4));
        }
        t.setVisibility(GONE);
        addView(t);
        return t;
    }

    private static void set(@NonNull TextView t, @Nullable CharSequence text) {
        CharSequence next = text == null ? "" : text;
        if (!next.toString().contentEquals(t.getText()) || next instanceof android.text.Spanned) t.setText(next);
        int visibility = next.length() == 0 ? GONE : VISIBLE;
        if (t.getVisibility() != visibility) t.setVisibility(visibility);
    }

    /** {@code window}: {@code 7} or {@code work:7}. */
    void setPlace(@Nullable String computer, @Nullable String place) {
        set(host, computer);
        HostLooks.before(host, computer, muted, 14);
        set(window, place);
        window.setContentDescription(place == null ? null : "Window " + place);
        refresh();
    }

    void setExtras(@Nullable String modelName, @Nullable String effortName, @Nullable String paceText,
                   int paceColor) {
        set(model, modelName);
        set(effort, effortName);
        set(pace, paceText);
        pace.setTextColor(paceColor);
        refresh();
    }

    @Nullable private CharSequence status;

    /** Shown in place of all the rest; null brings the rest back. */
    void setMessage(@Nullable CharSequence text) {
        status = text;
        set(message, text);
        refresh();
    }

    private void refresh() {
        boolean any = false;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child == message) continue;
            boolean has = ((TextView) child).getText().length() > 0;
            int visibility = has && status == null ? VISIBLE : GONE;
            if (child.getVisibility() != visibility) child.setVisibility(visibility);
            any |= has;
        }
        int visibility = any || status != null ? VISIBLE : GONE;
        if (getVisibility() != visibility) setVisibility(visibility);
        requestLayout();
    }

    /** The line as it reads, for the tests: the parts that are on it, one space between them. */
    @NonNull
    String shownText() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < getChildCount(); i++) {
            TextView t = (TextView) getChildAt(i);
            if (t.getVisibility() != VISIBLE || (getWidth() > 0 && !placed[i])) continue;
            if (b.length() > 0) b.append(' ');
            b.append(t.getText());
        }
        return b.toString();
    }

    @NonNull
    TextView paceView() {
        return pace;
    }

    /**
     * Which of the optional parts fit: {@code widths} in the order of the line (0: not there), {@code order} the
     * indices by importance, {@code room} what is left, {@code gap} before each. A part that does not fit leaves
     * out the less important ones, too.
     */
    @NonNull
    static boolean[] fit(@NonNull int[] widths, @NonNull int[] order, int room, int gap) {
        boolean[] out = new boolean[widths.length];
        for (int i : order) {
            if (widths[i] == 0) continue;
            if (widths[i] + gap > room) break;
            room -= widths[i] + gap;
            out[i] = true;
        }
        return out;
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) width = Integer.MAX_VALUE / 2;
        int free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        int height = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            placed[i] = false;
            if (child.getVisibility() == GONE) continue;
            child.measure(free, free);
            height = Math.max(height, child.getMeasuredHeight());
        }
        if (status != null) {
            limit(message, width);
            placed[5] = true;
        } else {
            boolean hasHost = host.getVisibility() != GONE;
            boolean hasWindow = window.getVisibility() != GONE;
            // The window number stays readable: a long computer name gives way, down to two fifths of the line
            int hostRoom = hasWindow ? Math.max(width * 2 / 5, width - window.getMeasuredWidth() - gap) : width;
            int used = 0;
            if (hasHost) {
                limit(host, hostRoom);
                placed[0] = true;
                used = host.getMeasuredWidth();
            }
            if (hasWindow) {
                limit(window, Math.max(0, width - used - (hasHost ? gap : 0)));
                placed[1] = true;
                used += window.getMeasuredWidth() + (hasHost ? gap : 0);
            }
            int[] widths = new int[5];
            for (int i = 2; i < 5; i++) {
                View child = getChildAt(i);
                widths[i] = child.getVisibility() == GONE ? 0 : child.getMeasuredWidth();
            }
            // With nothing before it, the first part needs no gap
            boolean[] fits = fit(widths, new int[] {4, 2, 3}, width - used + (used == 0 ? gap : 0), gap);
            for (int i = 2; i < 5; i++) placed[i] = fits[i];
        }
        setMeasuredDimension(resolveSize(Math.min(width, MeasureSpec.getSize(widthSpec)), widthSpec), height);
    }

    private static void limit(@NonNull View v, int max) {
        if (v.getMeasuredWidth() <= max) return;
        v.measure(MeasureSpec.makeMeasureSpec(Math.max(0, max), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(v.getMeasuredHeight(), MeasureSpec.EXACTLY));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int x = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE || !placed[i]) {
                child.layout(0, 0, 0, 0);
                continue;
            }
            if (x > 0) x += gap;
            int w = child.getMeasuredWidth();
            int top = (b - t - child.getMeasuredHeight()) / 2;
            int left = rtl ? r - l - x - w : x;
            child.layout(left, top, left + w, top + child.getMeasuredHeight());
            x += w;
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
