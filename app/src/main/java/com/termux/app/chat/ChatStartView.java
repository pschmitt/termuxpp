package com.termux.app.chat;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;

import com.termux.R;

import java.util.List;

/** An empty conversation: what it is, and prompts to begin with. A tap puts one in the composer. */
final class ChatStartView extends NestedScrollView {
    interface Listener {
        void onPrompt(@NonNull String prompt);

        /** A long press: the prompt is to go. */
        void onRemove(@NonNull String prompt);
    }

    private final LinearLayout column;
    private final Listener listener;
    @Nullable private String shown;

    ChatStartView(@NonNull Context context, @NonNull Listener listener) {
        super(context);
        this.listener = listener;
        setFillViewport(true);
        column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER);
        column.setPadding(dp(20), dp(24), dp(20), dp(24));
        addView(column, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** Shows the agent, where it works and {@code prompts}; does nothing when that is what it shows. */
    void bind(@NonNull String agent, @NonNull String place, @NonNull List<String> prompts, float fontSizeSp) {
        String key = agent + "\n" + place + "\n" + fontSizeSp + "\n" + TextUtils.join("\u0001", prompts);
        if (key.equals(shown)) return;
        shown = key;
        column.removeAllViews();
        int fg = ContextCompat.getColor(getContext(), R.color.ui_on_surface);
        int muted = ContextCompat.getColor(getContext(), R.color.ui_on_surface_variant);
        TextView title = text("Start with " + agent, fontSizeSp * 1.35f, fg);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        ViewCompat.setAccessibilityHeading(title, true);
        column.addView(title);
        if (!place.isEmpty()) {
            TextView where = text(place, fontSizeSp * 0.85f, muted);
            where.setGravity(Gravity.CENTER);
            where.setMaxLines(2);
            where.setEllipsize(TextUtils.TruncateAt.END);
            column.addView(where, below(4));
        }
        for (int i = 0; i < prompts.size(); i++) {
            String prompt = prompts.get(i);
            TextView row = text(prompt, fontSizeSp * 0.95f, fg);
            row.setMaxLines(2);
            row.setEllipsize(TextUtils.TruncateAt.END);
            row.setMinHeight(dp(48));
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), dp(10), dp(16), dp(10));
            GradientDrawable fill = shape(ColorUtils.setAlphaComponent(muted, 26));
            row.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(
                ColorUtils.setAlphaComponent(muted, 70)), fill, shape(Color.BLACK)));
            row.setOnClickListener(v -> listener.onPrompt(prompt));
            row.setOnLongClickListener(v -> {
                listener.onRemove(prompt);
                return true;
            });
            ViewCompat.replaceAccessibilityAction(row, androidx.core.view.accessibility.AccessibilityNodeInfoCompat
                .AccessibilityActionCompat.ACTION_LONG_CLICK, "Remove", null);
            column.addView(row, below(i == 0 ? 20 : 8));
        }
    }

    private GradientDrawable shape(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(16));
        d.setColor(color);
        return d;
    }

    private TextView text(@NonNull String value, float sizeSp, int color) {
        TextView tv = new TextView(getContext());
        tv.setText(value);
        tv.setTextSize(sizeSp);
        tv.setTextColor(color);
        return tv;
    }

    private LinearLayout.LayoutParams below(int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(top);
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
