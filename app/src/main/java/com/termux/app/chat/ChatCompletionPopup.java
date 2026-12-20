package com.termux.app.chat;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import java.util.List;

/**
 * The suggestion list above the composer: at most {@link #MAX_ROWS} rows, scrollable, in the pill's style. It is a
 * non-focusable {@link PopupWindow}, so the keyboard and the caret stay in the field and the chat behind it is not
 * laid out again whatever the list does; it re-anchors itself above the pill when the keyboard moves it.
 */
final class ChatCompletionPopup {
    static final int MAX_ROWS = 6;

    interface Listener {
        void onFile(@NonNull ChatCompletion.FileEntry file);
        void onCommand(@NonNull ChatCompletion.CommandEntry command);
    }

    private final Context context;
    private final int fg;
    private final int muted;
    private final Listener listener;
    private final ScrollView scroll;
    private final LinearLayout column;
    @Nullable private PopupWindow window;
    private int rows;
    private int rowHeight;

    ChatCompletionPopup(@NonNull Context context, int surface, int fg, int muted, @NonNull Listener listener) {
        this.context = context;
        this.fg = fg;
        this.muted = muted;
        this.listener = listener;
        column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.addView(column, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(ColorUtils.blendARGB(surface, fg, ColorUtils.calculateLuminance(surface) < 0.5 ? 0.12f : 0.04f));
        bg.setStroke(Math.max(1, dp(1) / 2), ColorUtils.setAlphaComponent(fg, 40));
        scroll.setBackground(bg);
        scroll.setPadding(0, dp(4), 0, dp(4));
        scroll.setClipToPadding(true);
    }

    /** The list itself: what a screenshot draws. */
    @NonNull
    View contentView() {
        return scroll;
    }

    int rowCount() {
        return rows;
    }

    /** The height the list takes with its rows: at most {@link #MAX_ROWS} of them, then it scrolls. */
    int contentHeight() {
        return Math.min(rows, MAX_ROWS) * rowHeight + dp(8);
    }

    boolean isShowing() {
        return window != null && window.isShowing();
    }

    void setFiles(@NonNull List<ChatCompletion.FileEntry> files) {
        column.removeAllViews();
        rows = files.size();
        rowHeight = dp(40);
        for (ChatCompletion.FileEntry f : files) column.addView(fileRow(f));
        scroll.scrollTo(0, 0);
    }

    void setCommands(@NonNull List<ChatCompletion.CommandEntry> commands, int accent) {
        column.removeAllViews();
        rows = commands.size();
        rowHeight = dp(52);
        for (ChatCompletion.CommandEntry c : commands) column.addView(commandRow(c, accent));
        scroll.scrollTo(0, 0);
    }

    /** Shows the list above {@code anchor} (the pill), or moves and resizes it when it is showing. */
    void show(@NonNull View anchor) {
        int height = contentHeight();
        int width = Math.max(anchor.getWidth(), dp(200));
        int yoff = -(anchor.getHeight() + height + dp(6));
        ViewGroup.LayoutParams lp = scroll.getLayoutParams();
        if (lp != null && lp.height != height) {
            lp.height = height;
            scroll.setLayoutParams(lp);
        }
        if (window == null) {
            window = new PopupWindow(scroll, width, height, false);
            window.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
            window.setTouchable(true);
            window.setOutsideTouchable(false);
            window.setBackgroundDrawable(new ColorDrawable(0));
            window.setClippingEnabled(true);
        }
        if (window.isShowing()) {
            window.update(anchor, 0, yoff, width, height);
        } else {
            window.setWidth(width);
            window.setHeight(height);
            window.showAsDropDown(anchor, 0, yoff, Gravity.START);
        }
    }

    void dismiss() {
        if (window != null && window.isShowing()) window.dismiss();
        // The same view cannot be in two windows: a dismissed popup lets go of it
        window = null;
    }

    private View fileRow(@NonNull ChatCompletion.FileEntry file) {
        String path = file.path;
        String trimmed = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        int slash = trimmed.lastIndexOf('/');
        String parent = slash >= 0 ? trimmed.substring(0, slash + 1) : "";
        String name = trimmed.substring(slash + 1) + (file.dir ? "/" : "");
        SpannableStringBuilder text = new SpannableStringBuilder();
        text.append(parent);
        text.setSpan(new ForegroundColorSpan(muted), 0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int from = text.length();
        text.append(name);
        text.setSpan(new ForegroundColorSpan(fg), from, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView row = new TextView(context);
        row.setText(text);
        row.setTextSize(14);
        row.setSingleLine(true);
        // The name is what matters: a long directory is cut at its start
        row.setEllipsize(TextUtils.TruncateAt.START);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), 0, dp(14), 0);
        if (file.dir) {
            row.setCompoundDrawablePadding(dp(8));
            row.setTypeface(Typeface.DEFAULT_BOLD);
        }
        row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowHeight));
        row.setBackground(rowBackground());
        row.setOnClickListener(v -> listener.onFile(file));
        return row;
    }

    private View commandRow(@NonNull ChatCompletion.CommandEntry command, int accent) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), 0, dp(14), 0);
        row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowHeight));
        row.setBackground(rowBackground());

        LinearLayout top = new LinearLayout(context);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = new TextView(context);
        name.setText("/" + command.name);
        name.setTextColor(fg);
        name.setTextSize(14);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView badge = new TextView(context);
        badge.setText(badgeLabel(command.kind));
        badge.setTextSize(10);
        badge.setTextColor(ColorUtils.blendARGB(accent, fg, 0.35f));
        badge.setSingleLine(true);
        badge.setPadding(dp(7), dp(1), dp(7), dp(1));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(dp(8));
        badgeBg.setColor(ColorUtils.setAlphaComponent(accent, 44));
        badge.setBackground(badgeBg);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.setMarginStart(dp(8));
        top.addView(badge, badgeLp);
        row.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));

        if (!command.description.isEmpty()) {
            TextView description = new TextView(context);
            description.setText(command.description);
            description.setTextColor(muted);
            description.setTextSize(12);
            description.setSingleLine(true);
            description.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(description, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        row.setOnClickListener(v -> listener.onCommand(command));
        return row;
    }

    @NonNull
    static String badgeLabel(@NonNull String kind) {
        switch (kind) {
            case "skill": return "skill";
            case "builtin": return "built-in";
            default: return "command";
        }
    }

    private android.graphics.drawable.Drawable rowBackground() {
        android.util.TypedValue tv = new android.util.TypedValue();
        if (context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) {
            return androidx.core.content.ContextCompat.getDrawable(context, tv.resourceId);
        }
        return null;
    }

    private int dp(int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
