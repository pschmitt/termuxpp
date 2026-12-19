package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;

import java.util.List;

/**
 * The background-activity button of Chat View: a small floating round button at the bottom-left of the message
 * list, just above the composer, with the activity icon and a count badge (running shells, monitors and
 * agents). It takes no row. Only there while something runs; tapping it opens the activity sheet. The button is
 * 36dp inside a 44dp touch target.
 */
final class ChatActivityChip {
    private final Context context;
    private final FrameLayout root;
    private final ImageView icon;
    private final TextView badge;

    ChatActivityChip(@NonNull Context context, int surface, int muted, int accent, @NonNull Runnable onClick) {
        this.context = context;
        root = new FrameLayout(context);
        root.setVisibility(View.GONE);
        root.setClickable(true);
        root.setFocusable(true);
        root.setOnClickListener(v -> onClick.run());

        icon = new ImageView(context);
        icon.setImageResource(ChatActivitySheet.iconFor("shell"));
        icon.setImageTintList(ColorStateList.valueOf(muted));
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        icon.setPadding(dp(9), dp(9), dp(9), dp(9));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        // A surface tint: a little of the muted colour over the chat background, and a soft shadow
        bg.setColor(ColorUtils.blendARGB(surface, muted, ColorUtils.calculateLuminance(surface) < 0.5 ? 0.16f : 0.08f));
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(0xFF000000);
        icon.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 60)), bg, mask));
        icon.setElevation(dp(3));
        icon.setClipToOutline(false);
        FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER);
        root.addView(icon, iconLp);

        badge = new TextView(context);
        badge.setTextColor(0xFFFFFFFF);
        badge.setTextSize(10f);
        badge.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setIncludeFontPadding(false);
        badge.setMinWidth(dp(16));
        badge.setPadding(dp(4), 0, dp(4), 0);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(dp(8));
        badgeBg.setColor(accent);
        badge.setBackground(badgeBg);
        badge.setElevation(dp(4));
        FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(16), Gravity.TOP | Gravity.END);
        // On the circle's upper right corner
        badgeLp.topMargin = dp(1);
        badgeLp.setMarginEnd(dp(0));
        root.addView(badge, badgeLp);
    }

    @NonNull
    View view() {
        return root;
    }

    boolean isShown() {
        return root.getVisibility() == View.VISIBLE;
    }

    /** The badge: running shells, monitors and agents together. */
    static int count(@NonNull List<ChatModels.Task> tasks) {
        return ChatActivityFormat.running(tasks);
    }

    /** {@code Background activity: 2 commands, 1 agent}. */
    @NonNull
    static String description(@NonNull List<ChatModels.Task> tasks) {
        StringBuilder b = new StringBuilder("Background activity:");
        boolean first = true;
        String[][] kinds = {{"shell", "command"}, {"monitor", "monitor"}, {"agent", "agent"}};
        for (String[] k : kinds) {
            int n = ChatActivityFormat.running(tasks, k[0]);
            if (n == 0) continue;
            b.append(first ? " " : ", ").append(n).append(' ').append(k[1]);
            if (n > 1) b.append('s');
            first = false;
        }
        return b.toString();
    }

    /** Shows the button for the running tasks, or hides it; touched only when something changed. */
    void bind(@NonNull List<ChatModels.Task> tasks) {
        int n = count(tasks);
        if (n == 0) {
            if (root.getVisibility() != View.GONE) root.setVisibility(View.GONE);
            return;
        }
        String text = String.valueOf(n);
        if (!text.contentEquals(badge.getText())) badge.setText(text);
        String desc = description(tasks);
        if (!desc.contentEquals(root.getContentDescription() == null ? "" : root.getContentDescription())) {
            root.setContentDescription(desc);
        }
        if (root.getVisibility() != View.VISIBLE) root.setVisibility(View.VISIBLE);
    }

    private int dp(int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
