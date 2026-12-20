package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.termux.R;

import java.util.List;

/**
 * The notice above the composer: an agent error, a menu open in the terminal, a prompt that may not have
 * arrived. A rounded card with an icon, a title and the details in readable type, its actions as real buttons
 * and a close button in the corner (it replaced a strip of 12 sp text with small pills).
 */
final class ChatNoticeCard {

    enum Kind { ERROR, WARNING, INFO }

    /** A button of the card; the primary one is filled in the notice's colour. */
    static final class Action {
        final String label;
        final boolean primary;
        final Runnable run;

        Action(@NonNull String label, boolean primary, @NonNull Runnable run) {
            this.label = label;
            this.primary = primary;
            this.run = run;
        }
    }

    static final int ERROR_COLOR = 0xFFE5636B;
    static final int WARNING_COLOR = 0xFFF0B24A;

    final LinearLayout root;
    final ImageView icon;
    final TextView title;
    final TextView body;
    final ImageButton close;
    final LinearLayout actions;

    private final Context context;
    private final int surface;
    private final int fg;
    private final int accent;
    private float fontSizeSp = 16f;
    @Nullable private Runnable onClose;

    ChatNoticeCard(@NonNull Context context, int surface, int fg, int accent) {
        this.context = context;
        this.surface = surface;
        this.fg = fg;
        this.accent = accent;
        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(6), dp(12));
        root.setVisibility(View.GONE);

        LinearLayout top = new LinearLayout(context);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.TOP);

        icon = new ImageView(context);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(22), dp(22));
        iconLp.topMargin = dp(1);
        iconLp.setMarginEnd(dp(12));
        top.addView(icon, iconLp);

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        title = new TextView(context);
        title.setTextColor(fg);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(title);
        body = new TextView(context);
        body.setTextColor(ColorUtils.setAlphaComponent(fg, 0xCC));
        body.setMaxLines(4);
        body.setEllipsize(TextUtils.TruncateAt.END);
        body.setLineSpacing(0f, 1.15f);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyLp.topMargin = dp(2);
        texts.addView(body, bodyLp);
        top.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        close = new ImageButton(context);
        close.setImageResource(R.drawable.ui_ic_close);
        close.setImageTintList(ColorStateList.valueOf(ColorUtils.setAlphaComponent(fg, 0xB0)));
        close.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        close.setPadding(dp(10), dp(10), dp(10), dp(10));
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.BLACK);
        close.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(fg, 50)),
            null, mask));
        close.setContentDescription("Dismiss");
        close.setOnClickListener(v -> {
            root.setVisibility(View.GONE);
            if (onClose != null) onClose.run();
        });
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        closeLp.topMargin = -dp(8);
        top.addView(close, closeLp);
        root.addView(top);

        actions = new LinearLayout(context);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionsLp.topMargin = dp(10);
        actionsLp.setMarginStart(dp(34));
        root.addView(actions, actionsLp);
        applySizes();
    }

    /** Follows the chat's font size, like the messages. */
    void setFontSize(float sp) {
        fontSizeSp = sp;
        applySizes();
    }

    private void applySizes() {
        title.setTextSize(Math.max(15f, fontSizeSp * 0.95f));
        body.setTextSize(Math.max(14f, fontSizeSp * 0.85f));
        for (int i = 0; i < actions.getChildCount(); i++) {
            View child = actions.getChildAt(i);
            if (child instanceof TextView) ((TextView) child).setTextSize(Math.max(14f, fontSizeSp * 0.85f));
        }
    }

    void show(@NonNull Kind kind, @NonNull String titleText, @Nullable String bodyText,
              @NonNull List<Action> buttons, @Nullable Runnable onClose) {
        this.onClose = onClose;
        int tone = kind == Kind.ERROR ? ERROR_COLOR : kind == Kind.WARNING ? WARNING_COLOR : accent;
        boolean dark = ColorUtils.calculateLuminance(surface) < 0.5;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(ColorUtils.blendARGB(surface, tone, dark ? 0.16f : 0.12f));
        bg.setStroke(dp(1), ColorUtils.setAlphaComponent(tone, dark ? 0x55 : 0x66));
        root.setBackground(bg);

        icon.setImageResource(iconFor(kind));
        icon.setImageTintList(ColorStateList.valueOf(tone));
        title.setText(titleText);
        boolean hasBody = bodyText != null && !bodyText.trim().isEmpty();
        body.setText(hasBody ? bodyText.trim() : "");
        body.setVisibility(hasBody ? View.VISIBLE : View.GONE);

        actions.removeAllViews();
        for (Action a : buttons) actions.addView(button(a, tone, dark));
        actions.setVisibility(buttons.isEmpty() ? View.GONE : View.VISIBLE);
        applySizes();
        root.setVisibility(View.VISIBLE);
    }

    void hide() {
        root.setVisibility(View.GONE);
    }

    @DrawableRes
    private static int iconFor(@NonNull Kind kind) {
        switch (kind) {
            case ERROR:
            case WARNING:
                return R.drawable.ui_ic_warning;
            default:
                return R.drawable.ui_ic_info;
        }
    }

    @NonNull
    private TextView button(@NonNull Action a, int tone, boolean dark) {
        TextView b = new TextView(context);
        b.setText(a.label);
        b.setGravity(Gravity.CENTER);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setPadding(dp(18), 0, dp(18), 0);
        b.setMinWidth(dp(64));
        int fill = a.primary ? tone : ColorUtils.blendARGB(surface, fg, dark ? 0.12f : 0.08f);
        int text = a.primary
            ? (ColorUtils.calculateLuminance(tone) > 0.45 ? 0xFF1B1B1F : Color.WHITE)
            : fg;
        b.setTextColor(text);
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(20));
        shape.setColor(fill);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(20));
        mask.setColor(Color.BLACK);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(text, 50)),
            shape, mask));
        b.setClickable(true);
        b.setFocusable(true);
        b.setOnClickListener(v -> a.run.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        lp.setMarginEnd(dp(8));
        b.setLayoutParams(lp);
        return b;
    }

    /**
     * Splits an agent's error line into a short title and the details: ":: API Error: Connection lost" becomes
     * "API error" and "Connection lost". Leading markers the terminal draws (":: ", "⎿ ", "● ") go.
     */
    @NonNull
    static String[] titleAndBody(@NonNull String message, @NonNull String fallbackTitle) {
        String m = message.trim().replaceFirst("^[:⎿●•·>\\-\\s]+", "").trim();
        int colon = m.indexOf(':');
        if (colon > 0 && colon <= 32 && colon < m.length() - 1) {
            String head = m.substring(0, colon).trim();
            String rest = m.substring(colon + 1).trim();
            if (!head.isEmpty() && !rest.isEmpty() && head.split("\\s+").length <= 4) {
                return new String[]{sentenceCase(head), rest};
            }
        }
        return new String[]{fallbackTitle, m};
    }

    /**
     * An error the agent retries on its own ("Retry due · attempt 8 · Provider request failed with HTTP 504 …",
     * "Retrying in 12s · attempt 3/10", "Reconnecting... 2/5"): a warning titled "Retrying · attempt 8" with
     * the cause as details, or null when {@code message} is no such line.
     */
    @Nullable
    static String[] retryTitleAndBody(@NonNull String message) {
        String m = message.trim().replaceFirst("^[:⎿●•·>\\-\\s]+", "").trim();
        String lower = m.toLowerCase(java.util.Locale.ROOT);
        boolean retry = lower.startsWith("retry") || lower.startsWith("reconnecting")
            || lower.contains("· retrying") || lower.contains("- retrying")
            || (lower.contains("attempt ") && lower.contains("retr"));
        if (!retry) return null;
        String attempt = null;
        StringBuilder rest = new StringBuilder();
        for (String part : m.split("\\s+·\\s+")) {
            String p = part.trim();
            String pl = p.toLowerCase(java.util.Locale.ROOT);
            if (attempt == null && pl.startsWith("attempt ")) {
                attempt = p;
            } else if (pl.startsWith("retry due") || pl.equals("retrying") || pl.startsWith("retrying in")) {
                if (pl.startsWith("retrying in")) {
                    if (rest.length() > 0) rest.append(" · ");
                    rest.append(p);
                }
            } else {
                if (rest.length() > 0) rest.append(" · ");
                rest.append(p);
            }
        }
        String title = attempt != null ? "Retrying · " + attempt : "Retrying";
        return new String[]{title, rest.length() > 0 ? rest.toString() : m};
    }

    /** "API Error" → "API error": acronyms stay, other words after the first go lower case. */
    @NonNull
    static String sentenceCase(@NonNull String s) {
        String[] words = s.split(" ");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            boolean acronym = w.length() > 1 && w.equals(w.toUpperCase(java.util.Locale.ROOT));
            if (i > 0) {
                sb.append(' ');
                sb.append(acronym ? w : w.toLowerCase(java.util.Locale.ROOT));
            } else {
                sb.append(w);
            }
        }
        return sb.toString();
    }

    private int dp(int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
