package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;

import java.util.ArrayList;
import java.util.List;

/**
 * The bottom sheet of Claude's permission mode: the list of modes with the current one checked (a pick is sent
 * while the row shows progress; a refusal keeps the sheet open with the reason), and, at the bottom, the note on
 * missing hooks.
 */
final class ChatModeSheet {
    /** Sends the request for {@code mode}; the sheet shows its progress and outcome. */
    interface Requester {
        void request(@NonNull String mode, @NonNull ChatClient.ModeCallback callback);
    }

    private final Context context;
    private final BottomSheetDialog dialog;
    private final int accent;
    private final int fg;
    private final int muted;
    private final int shelf;
    private final int warn;
    private final Requester requester;
    private final TextView sub;
    private final List<Row> rows = new ArrayList<>();
    @Nullable private String current;
    private boolean busy;

    private static final class Row {
        final ChatPermissionMode mode;
        final View view;
        final TextView title;
        final ImageView icon;
        final ImageView check;
        final ProgressBar progress;
        final GradientDrawable bg;

        Row(ChatPermissionMode mode, View view, TextView title, ImageView icon, ImageView check,
            ProgressBar progress, GradientDrawable bg) {
            this.mode = mode;
            this.view = view;
            this.title = title;
            this.icon = icon;
            this.check = check;
            this.progress = progress;
            this.bg = bg;
        }
    }

    private ChatModeSheet(@NonNull Context context, @Nullable String current, int accent, boolean hooksMissing,
                          @NonNull Requester requester) {
        this.context = context;
        this.current = current;
        this.accent = accent;
        this.requester = requester;
        this.dialog = ChatSheets.create(context);
        this.fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        this.muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        this.shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        this.warn = ContextCompat.getColor(context, R.color.ui_active);

        LinearLayout sheet = frame(context, dialog);
        TextView title = new TextView(context);
        title.setText("Permission mode");
        title.setTextColor(fg);
        title.setTextSize(16);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        sheet.addView(title);
        sub = new TextView(context);
        sub.setTextSize(12);
        sub.setPadding(0, 0, 0, dp(context, 10));
        sheet.addView(sub);

        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        for (ChatPermissionMode mode : ChatPermissionMode.values()) {
            Row row = buildRow(mode);
            rows.add(row);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(context, 6);
            list.addView(row.view, lp);
        }
        sheet.addView(list);
        if (hooksMissing) sheet.addView(hooksNote(context, muted, warn));
        showCurrent();
        ChatSheets.show(dialog, sheet, 0.5f, ViewGroup.LayoutParams.WRAP_CONTENT, false);
    }

    static void show(@NonNull Context context, @Nullable String current, int accent, @NonNull Requester requester) {
        show(context, current, accent, false, requester);
    }

    /** {@code hooksMissing}: the agent runs without its hooks, which the sheet says under the modes. */
    static void show(@NonNull Context context, @Nullable String current, int accent, boolean hooksMissing,
                     @NonNull Requester requester) {
        new ChatModeSheet(context, current, accent, hooksMissing, requester);
    }

    @NonNull
    private Row buildRow(@NonNull ChatPermissionMode mode) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(context, 12));
        row.setBackground(bg);
        row.setContentDescription(mode.title + ". " + mode.description);

        ImageView icon = new ImageView(context);
        icon.setImageResource(mode.icon);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(context, 20), dp(context, 20));
        iconLp.setMarginEnd(dp(context, 12));
        row.addView(icon, iconLp);

        LinearLayout col = new LinearLayout(context);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(context);
        title.setText(mode.title);
        title.setTextSize(14);
        col.addView(title);
        TextView desc = new TextView(context);
        desc.setText(mode.description);
        desc.setTextColor(muted);
        desc.setTextSize(12);
        col.addView(desc);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        // The end slot: the check of the current mode, or the progress of the request
        ImageView check = new ImageView(context);
        check.setImageResource(R.drawable.ui_ic_check_circle);
        check.setImageTintList(ColorStateList.valueOf(accent));
        check.setContentDescription("Current");
        LinearLayout.LayoutParams endLp = new LinearLayout.LayoutParams(dp(context, 22), dp(context, 22));
        endLp.setMarginStart(dp(context, 8));
        row.addView(check, endLp);
        ProgressBar progress = new ProgressBar(context);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        row.addView(progress, new LinearLayout.LayoutParams(dp(context, 22), dp(context, 22)));

        Row r = new Row(mode, row, title, icon, check, progress, bg);
        row.setOnClickListener(v -> pick(r));
        return r;
    }

    private void pick(@NonNull Row row) {
        if (busy) return;
        if (row.mode.id.equals(current)) {
            dialog.dismiss();
            return;
        }
        busy = true;
        showCurrent();
        row.check.setVisibility(View.GONE);
        row.progress.setVisibility(View.VISIBLE);
        sub.setTextColor(muted);
        sub.setText("Switching to " + row.mode.title + "…");
        requester.request(row.mode.id, new ChatClient.ModeCallback() {
            @Override
            public void onSwitched(@NonNull String mode) {
                busy = false;
                current = mode;
                dialog.dismiss();
            }

            @Override
            public void onRefused(@NonNull String message, @Nullable String reachedMode) {
                busy = false;
                if (reachedMode != null) current = reachedMode;
                showCurrent();
                sub.setTextColor(ContextCompat.getColor(context, R.color.ui_danger));
                sub.setText(message);
            }
        });
    }

    /** Colors and checks the rows for {@link #current}, the line under the title says where the agent is. */
    private void showCurrent() {
        for (Row r : rows) {
            boolean active = r.mode.id.equals(current);
            int tint = r.mode.warning ? warn : accent;
            r.title.setTextColor(active ? (r.mode.warning ? fg : accent) : fg);
            r.title.setTypeface(Typeface.SANS_SERIF, active ? Typeface.BOLD : Typeface.NORMAL);
            r.icon.setImageTintList(ColorStateList.valueOf(r.mode.warning ? warn : active ? accent : muted));
            r.bg.setColor(ColorUtils.setAlphaComponent(active || r.mode.warning ? tint : shelf,
                active ? 34 : r.mode.warning ? 22 : 200));
            r.check.setImageTintList(ColorStateList.valueOf(tint));
            r.check.setVisibility(active ? View.VISIBLE : View.GONE);
            r.progress.setVisibility(View.GONE);
        }
        sub.setTextColor(muted);
        ChatPermissionMode now = ChatPermissionMode.fromId(current);
        sub.setText(now != null ? "Now: " + now.title
            : current != null ? "Now: " + current : "Only while the agent is idle.");
    }

    static final String HOOKS_NOTE =
        "Hooks inactive \u2014 status read from the screen. Restart the agent to activate them.";

    /** The line under the modes when the agent runs without its hooks: a small warning icon and the note. */
    @NonNull
    private static View hooksNote(@NonNull Context context, int muted, int warn) {
        LinearLayout line = new LinearLayout(context);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(context, 4), dp(context, 8), dp(context, 4), 0);
        ImageView icon = new ImageView(context);
        icon.setImageResource(R.drawable.ui_ic_warning);
        icon.setImageTintList(ColorStateList.valueOf(warn));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(context, 16), dp(context, 16));
        iconLp.setMarginEnd(dp(context, 8));
        line.addView(icon, iconLp);
        TextView text = new TextView(context);
        text.setText(HOOKS_NOTE);
        text.setTextColor(muted);
        text.setTextSize(12);
        line.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return line;
    }

    /** The sheet frame shared by the chat sheets: rounded surface, grab handle. */
    @NonNull
    static LinearLayout frame(@NonNull Context context, @NonNull BottomSheetDialog dialog) {
        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        LinearLayout sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        float r = dp(context, 22);
        bg.setCornerRadii(new float[] {r, r, r, r, 0f, 0f, 0f, 0f});
        bg.setColor(surface);
        bg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 28));
        sheet.setBackground(bg);
        sheet.setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 22));
        View handle = new View(context);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(dp(context, 2));
        handleBg.setColor(ColorUtils.setAlphaComponent(muted, 95));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(context, 36), dp(context, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(context, 14);
        sheet.addView(handle, handleLp);
        return sheet;
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
