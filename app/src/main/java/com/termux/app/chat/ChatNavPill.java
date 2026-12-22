package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

/**
 * A labelled pill of the Chat View: an arrow, a bold label and either a muted counter ("Your prompt . 5 of 7")
 * or an accent badge ("Latest" 3). The pill itself is 36dp tall; the button around it is 44dp, so it is easy to
 * hit. Text follows the chat font size like the rest of the chat's chrome.
 */
final class ChatNavPill extends FrameLayout {
    private final float density;
    private final TextView label;
    private final TextView counter;
    private final TextView badge;
    private final String baseDescription;
    private final int badgeText;
    private String shownCounter = "";
    private int shownBadge;

    ChatNavPill(@NonNull Context context, @DrawableRes int icon, @NonNull String labelText,
                @NonNull String description, float chatFontSp, int fill, int outline, int fg, int muted,
                int accent) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        baseDescription = description;
        badgeText = ColorUtils.calculateLuminance(accent) > 0.5 ? Color.BLACK : Color.WHITE;
        setMinimumHeight(dp(44));
        setClipChildren(false);
        setClipToPadding(false);
        setClickable(true);
        setFocusable(true);
        setContentDescription(description);

        LinearLayout pill = new LinearLayout(context);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setMinimumHeight(dp(36));
        pill.setPadding(dp(10), 0, dp(14), 0);
        pill.setElevation(dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(ColorUtils.setAlphaComponent(fill, 230));
        bg.setStroke(dp(1), outline);
        pill.setBackground(bg);
        pill.setClickable(false);

        ImageView arrow = new ImageView(context);
        arrow.setImageResource(icon);
        arrow.setImageTintList(ColorStateList.valueOf(accent));
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        pill.addView(arrow, new LinearLayout.LayoutParams(dp(18), dp(18)));

        label = new TextView(context);
        label.setText(labelText);
        label.setTextColor(fg);
        label.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        label.setSingleLine(true);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
            WRAP, WRAP);
        labelLp.setMarginStart(dp(6));
        pill.addView(label, labelLp);

        counter = new TextView(context);
        counter.setTextColor(muted);
        counter.setSingleLine(true);
        counter.setVisibility(View.GONE);
        pill.addView(counter, new LinearLayout.LayoutParams(WRAP, WRAP));

        badge = new TextView(context);
        badge.setTextColor(badgeText);
        badge.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setMaxLines(1);
        badge.setMinWidth(dp(20));
        badge.setPadding(dp(5), 0, dp(5), 0);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(dp(10));
        badgeBg.setColor(accent);
        badge.setBackground(badgeBg);
        badge.setVisibility(View.GONE);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(WRAP, dp(20));
        badgeLp.setMarginStart(dp(8));
        pill.addView(badge, badgeLp);

        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(WRAP, WRAP,
            Gravity.CENTER);
        addView(pill, pillLp);
        setFontSize(chatFontSp);
    }

    private static final int WRAP = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

    private int dp(int v) {
        return Math.round(v * density);
    }

    /** The chat's prose size in sp; the pill's text is 0.875 of it, like the other chrome. */
    void setFontSize(float chatFontSp) {
        float sp = chatFontSp * 0.875f;
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        counter.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * 0.85f);
    }

    /** The muted " . 5 of 7" after the label; null removes it. */
    void setCounter(@Nullable String text) {
        String next = text == null ? "" : text;
        // Called for every step of a scroll: the same text again would lay the pill out again
        if (next.equals(shownCounter)) return;
        shownCounter = next;
        counter.setText(next.isEmpty() ? "" : " · " + next);
        counter.setVisibility(next.isEmpty() ? View.GONE : View.VISIBLE);
        describe();
    }

    /** The accent badge with the number of new items; hidden at 0. */
    void setBadge(int count) {
        int next = Math.max(0, count);
        if (next == shownBadge) return;
        shownBadge = next;
        badge.setText(next > 99 ? "99+" : String.valueOf(next));
        badge.setVisibility(next == 0 ? View.GONE : View.VISIBLE);
        describe();
    }

    private void describe() {
        String text = baseDescription;
        if (!shownCounter.isEmpty()) text += ", " + shownCounter;
        if (shownBadge > 0) text += ", " + (shownBadge > 99 ? "more than 99" : shownBadge) + " new";
        setContentDescription(text);
    }

    String counterText() {
        return counter.getVisibility() == View.VISIBLE ? counter.getText().toString() : "";
    }

    String badgeText() {
        return badge.getVisibility() == View.VISIBLE ? badge.getText().toString() : "";
    }
}
