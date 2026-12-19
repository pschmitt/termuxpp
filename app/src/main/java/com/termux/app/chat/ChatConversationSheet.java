package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;

import java.util.Map;
import java.util.function.Consumer;

/**
 * The one sheet behind the header's avatar and text: the conversation's title and host, its model and (for Claude)
 * permission mode as rows that lead to their pickers, the agent's usage inline and, when the agent runs without
 * its hooks, the note on that. The pickers themselves are the model and mode sheets.
 */
final class ChatConversationSheet {
    private ChatConversationSheet() { }

    /** The views of the sheet, kept for tests. */
    static final class Content {
        final LinearLayout view;
        final View modelRow;
        @Nullable final View modeRow;
        @Nullable final View hooksNote;
        private final LinearLayout usageSection;
        private final ChatPaceSheet.Content usage;

        private Content(LinearLayout view, View modelRow, @Nullable View modeRow, @Nullable View hooksNote,
                        LinearLayout usageSection, ChatPaceSheet.Content usage) {
            this.view = view;
            this.modelRow = modelRow;
            this.modeRow = modeRow;
            this.hooksNote = hooksNote;
            this.usageSection = usageSection;
            this.usage = usage;
        }

        /** Shows {@code agentUsage}; null hides the block (the daemon knows nothing of this agent). */
        void bindUsage(@Nullable ChatClient.AgentUsage agentUsage) {
            usageSection.setVisibility(agentUsage == null ? View.GONE : View.VISIBLE);
            usage.bind(agentUsage);
        }

        void setUsageNote(@Nullable String note) {
            usage.setNote(note);
        }
    }

    /** Builds the content of the sheet for {@code session}; {@code onModel} and {@code onMode} are the row taps. */
    @NonNull
    static Content build(@NonNull Context context, @NonNull BottomSheetDialog dialog,
                         @NonNull ChatModels.Session session, int accent, @Nullable ChatClient.AgentUsage known,
                         @NonNull Runnable onModel, @NonNull Runnable onMode) {
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        int warn = ContextCompat.getColor(context, R.color.ui_active);
        LinearLayout sheet = ChatModeSheet.frame(context, dialog);
        NestedScrollView scroll = new NestedScrollView(context);
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(context);
        title.setText(!session.windowName.isEmpty() ? session.windowName : session.agentLabel());
        title.setTextColor(fg);
        title.setTextSize(18);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        body.addView(title);
        TextView hostLine = new TextView(context);
        StringBuilder host = new StringBuilder();
        if (session.host != null && !session.host.isEmpty()) host.append(session.host).append(" · ");
        host.append(session.agentLabel());
        hostLine.setText(host);
        hostLine.setTextColor(muted);
        hostLine.setTextSize(13);
        hostLine.setSingleLine();
        hostLine.setEllipsize(TextUtils.TruncateAt.END);
        hostLine.setPadding(0, dp(context, 2), 0, dp(context, 12));
        body.addView(hostLine);

        String modelValue = session.model != null && !session.model.isEmpty()
            ? ChatHeader.modelLabel(session.model) : "Not reported";
        View modelRow = row(context, R.drawable.ui_ic_lightbulb, "Model", modelValue, muted, fg, muted, v -> {
            dialog.dismiss();
            onModel.run();
        });
        body.addView(modelRow, rowLp(context));

        ChatPermissionMode mode = ChatPermissionMode.fromId(session.permissionMode);
        View modeRow = null;
        if (mode != null) {
            int tint = mode.warning ? warn : mode == ChatPermissionMode.DEFAULT ? muted : accent;
            modeRow = row(context, mode.icon, "Permission mode", mode.title, tint, fg, muted, v -> {
                dialog.dismiss();
                onMode.run();
            });
            body.addView(modeRow, rowLp(context));
        }

        LinearLayout usageSection = new LinearLayout(context);
        usageSection.setOrientation(LinearLayout.VERTICAL);
        TextView usageTitle = new TextView(context);
        usageTitle.setText("Usage");
        usageTitle.setTextColor(muted);
        usageTitle.setTextSize(12);
        usageTitle.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        usageTitle.setAllCaps(true);
        usageTitle.setLetterSpacing(0.05f);
        usageTitle.setPadding(dp(context, 4), dp(context, 12), 0, dp(context, 6));
        usageSection.addView(usageTitle);
        ChatPaceSheet.Content usage = ChatPaceSheet.Content.inline(context);
        usageSection.addView(usage.view);
        body.addView(usageSection);

        View hooks = null;
        if ("missing".equals(session.hooks)) {
            hooks = ChatModeSheet.hooksNote(context, muted, warn);
            body.addView(hooks);
        }
        Content content = new Content(sheet, modelRow, modeRow, hooks, usageSection, usage);
        content.bindUsage(known);
        return content;
    }

    /** Opens the sheet; the usage shown is {@code known} at once and then what {@code fetcher} brings. */
    static void show(@NonNull Context context, @NonNull ChatModels.Session session, int accent,
                     @Nullable ChatClient.AgentUsage known, @NonNull ChatPaceSheet.Fetcher fetcher,
                     @NonNull Consumer<Map<String, ChatClient.AgentUsage>> onFresh,
                     @NonNull Runnable onModel, @NonNull Runnable onMode) {
        BottomSheetDialog dialog = ChatSheets.create(context);
        Content content = build(context, dialog, session, accent, known, onModel, onMode);
        ChatSheets.show(dialog, content.view, 0.5f, ViewGroup.LayoutParams.WRAP_CONTENT, false);
        String agentId = session.agentVariant();
        fetcher.fetch(new ChatClient.Callback<Map<String, ChatClient.AgentUsage>>() {
            @Override
            public void onSuccess(Map<String, ChatClient.AgentUsage> all) {
                onFresh.accept(all);
                if (!dialog.isShowing()) return;
                content.bindUsage(all.get(agentId));
                content.setUsageNote(null);
            }

            @Override
            public void onError(@NonNull String message) {
                // The known numbers stay; a block that has none stays hidden
            }
        });
    }

    @NonNull
    private static LinearLayout.LayoutParams rowLp(@NonNull Context context) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(context, 8);
        return lp;
    }

    /** A tappable row, at least 48dp tall: icon, label over value, chevron. */
    @NonNull
    private static View row(@NonNull Context context, @DrawableRes int icon, @NonNull String label,
                            @NonNull String value, int iconTint, int fg, int muted, @NonNull View.OnClickListener click) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(context, 56));
        row.setPadding(dp(context, 14), dp(context, 8), dp(context, 10), dp(context, 8));
        GradientDrawable fill = new GradientDrawable();
        fill.setCornerRadius(dp(context, 14));
        fill.setColor(ColorUtils.setAlphaComponent(muted, 26));
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(context, 14));
        mask.setColor(Color.BLACK);
        row.setBackground(new LayerDrawable(new android.graphics.drawable.Drawable[] {fill,
            new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 70)), null, mask)}));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(click);
        row.setContentDescription(label + ": " + value);

        ImageView lead = new ImageView(context);
        lead.setImageResource(icon);
        lead.setImageTintList(ColorStateList.valueOf(iconTint));
        LinearLayout.LayoutParams leadLp = new LinearLayout.LayoutParams(dp(context, 22), dp(context, 22));
        leadLp.setMarginEnd(dp(context, 14));
        row.addView(lead, leadLp);

        LinearLayout col = new LinearLayout(context);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(context);
        name.setText(label);
        name.setTextColor(muted);
        name.setTextSize(12);
        col.addView(name);
        TextView val = new TextView(context);
        val.setText(value);
        val.setTextColor(fg);
        val.setTextSize(15);
        val.setSingleLine();
        val.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(val);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        ImageView chevron = new ImageView(context);
        chevron.setImageResource(R.drawable.ui_ic_chevron_end);
        chevron.setImageTintList(ColorStateList.valueOf(muted));
        row.addView(chevron, new LinearLayout.LayoutParams(dp(context, 24), dp(context, 24)));
        return row;
    }

    private static int dp(@NonNull Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
