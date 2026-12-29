package com.termux.app.chat;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;

import java.time.ZoneId;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The sheet behind the header's pace chip: the agent's 5 h and weekly usage as bars, when the week resets, and the
 * pace with where it comes from. It opens with what the app knows and refreshes from the daemon.
 */
final class ChatPaceSheet {
    /** The sheet's views, which {@link #bind} fills from an agent's usage. */
    static final class Content {
        final LinearLayout view;
        private final Context context;
        private final TextView sub;
        private final TextView paceValue;
        private final TextView paceText;
        private final LinearLayout bars;
        final ChatResetSheet.Line resets;
        @Nullable private ChatResetUse.Account account;
        private Runnable onReset = () -> { };
        private final int fg;
        private final int muted;
        private final int good;
        private final int warn;
        private final int bad;

        Content(@NonNull Context context, @NonNull BottomSheetDialog dialog, @NonNull String agentLabel) {
            this(context, ChatModeSheet.frame(context, dialog), "Usage \u00b7 " + agentLabel);
        }

        /** The usage block without frame and title, to sit inside another sheet. */
        @NonNull
        static Content inline(@NonNull Context context) {
            LinearLayout root = new LinearLayout(context);
            root.setOrientation(LinearLayout.VERTICAL);
            return new Content(context, root, null);
        }

        private Content(@NonNull Context context, @NonNull LinearLayout root, @Nullable String titleText) {
            this.context = context;
            fg = ContextCompat.getColor(context, R.color.ui_on_surface);
            muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
            good = ContextCompat.getColor(context, R.color.ui_service_running);
            warn = ContextCompat.getColor(context, R.color.ui_active);
            bad = ContextCompat.getColor(context, R.color.ui_danger);
            view = root;

            if (titleText != null) {
                TextView title = new TextView(context);
                title.setText(titleText);
                title.setTextColor(fg);
                title.setTextSize(16);
                title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
                view.addView(title);
            }
            sub = new TextView(context);
            sub.setTextColor(muted);
            sub.setTextSize(12);
            sub.setPadding(0, 0, 0, dp(10));
            // Empty until there is a note: no gap under the title (or the section label of another sheet)
            sub.setVisibility(View.GONE);
            view.addView(sub);

            LinearLayout paceRow = new LinearLayout(context);
            paceRow.setGravity(Gravity.CENTER_VERTICAL);
            paceValue = new TextView(context);
            paceValue.setTextSize(28);
            paceValue.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            LinearLayout.LayoutParams valueLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            valueLp.setMarginEnd(dp(12));
            paceRow.addView(paceValue, valueLp);
            paceText = new TextView(context);
            paceText.setTextColor(fg);
            paceText.setTextSize(13);
            paceRow.addView(paceText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            view.addView(paceRow);

            bars = new LinearLayout(context);
            bars.setOrientation(LinearLayout.VERTICAL);
            bars.setPadding(0, dp(12), 0, 0);
            view.addView(bars);

            resets = new ChatResetSheet.Line(context, com.google.android.material.color.MaterialColors.getColor(
                context, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary, fg));
            LinearLayout.LayoutParams resetsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            resetsLp.topMargin = dp(8);
            view.addView(resets.view, resetsLp);
        }

        /** Whose usage it is, so that a saved reset can be used from here: {@code onReset} asks. */
        void setAccount(@NonNull ChatResetUse.Account account, @NonNull Runnable onReset) {
            this.account = account;
            this.onReset = onReset;
        }

        /** A line under the title: {@code Updating…}, or why the refresh failed. */
        void setNote(@Nullable String note) {
            sub.setText(note == null ? "" : note);
            sub.setVisibility(note == null || note.isEmpty() ? View.GONE : View.VISIBLE);
        }

        /** Shows {@code usage}; null says the daemon has nothing on this agent. */
        void bind(@Nullable ChatClient.AgentUsage usage) {
            bars.removeAllViews();
            resets.bind(usage == null ? null : usage.resets, account, onReset);
            Double pace = ChatUsagePace.paceOf(usage);
            if (pace != null) {
                ChatUsagePace.Level level = ChatUsagePace.level(pace);
                paceValue.setText(ChatUsagePace.format(pace));
                paceValue.setTextColor(level == ChatUsagePace.Level.BAD ? bad
                    : level == ChatUsagePace.Level.WARN ? warn : good);
                String source = ChatUsagePace.sourceLabel(usage.paceSource);
                paceText.setText(ChatUsagePace.describe(pace) + (source.isEmpty() ? "" : "\n" + source));
                paceValue.setVisibility(View.VISIBLE);
            } else {
                paceValue.setVisibility(View.GONE);
                paceText.setText(usage == null ? "No usage data for this agent."
                    : "No pace yet: the weekly usage or its reset is not known.");
            }
            if (usage == null) return;
            if (usage.primaryPercent != null) {
                String primaryReset = ChatUsagePace.formatResetOrKeep(usage.reset, ZoneId.systemDefault(),
                    Locale.getDefault(), java.time.Instant.now());
                addBar("5 h window", usage.primaryPercent, null, primaryReset != null ? "Resets " + primaryReset : null);
            }
            Double weekly = usage.weeklyPercent;
            String weeklyLabel = "Weekly";
            if (weekly == null && usage.secondaryPercent != null) {
                weekly = usage.secondaryPercent.doubleValue();
                weeklyLabel = "Second window";
            }
            if (weekly != null) {
                String reset = ChatUsagePace.formatReset(usage.weeklyResetAt, ZoneId.systemDefault(), Locale.getDefault());
                // The tick marks how much of the week has passed: the weekly usage, less the pace
                Double elapsed = pace != null && usage.weeklyPercent != null ? usage.weeklyPercent - pace : null;
                addBar(weeklyLabel, weekly, elapsed, reset != null ? "Resets " + reset : null);
            }
        }

        private void addBar(@NonNull String label, double percent, @Nullable Double tick, @Nullable String footer) {
            LinearLayout head = new LinearLayout(context);
            TextView name = new TextView(context);
            name.setText(label);
            name.setTextColor(fg);
            name.setTextSize(13);
            head.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView value = new TextView(context);
            value.setText(Math.round(percent) + "%");
            value.setTextColor(fg);
            value.setTextSize(13);
            value.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            head.addView(value);
            LinearLayout.LayoutParams headLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            headLp.topMargin = dp(10);
            bars.addView(head, headLp);

            int color = percent >= 85 ? bad : percent >= 60 ? warn : good;
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
            barLp.topMargin = dp(5);
            bars.addView(new Bar(context, percent, tick, color, ColorUtils.setAlphaComponent(muted, 48), fg), barLp);

            if (footer != null) {
                TextView foot = new TextView(context);
                foot.setText(footer + (tick != null ? " · tick: share of the week gone" : ""));
                foot.setTextColor(muted);
                foot.setTextSize(11);
                LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                footLp.topMargin = dp(3);
                bars.addView(foot, footLp);
            }
        }

        private int dp(int v) {
            return Math.round(v * context.getResources().getDisplayMetrics().density);
        }
    }

    /** A rounded bar with a fill and an optional tick. */
    private static final class Bar extends View {
        private final double percent;
        @Nullable private final Double tick;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int fill;
        private final int track;
        private final int tickColor;
        private final RectF rect = new RectF();

        Bar(Context context, double percent, @Nullable Double tick, int fill, int track, int tickColor) {
            super(context);
            this.percent = Math.max(0, Math.min(100, percent));
            this.tick = tick == null ? null : Math.max(0, Math.min(100, tick));
            this.fill = fill;
            this.track = track;
            this.tickColor = tickColor;
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float r = h / 2f;
            paint.setColor(track);
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, r, r, paint);
            if (percent > 0) {
                paint.setColor(fill);
                rect.set(0, 0, Math.max(h, (float) (w * percent / 100.0)), h);
                canvas.drawRoundRect(rect, r, r, paint);
            }
            if (tick != null) {
                float x = (float) (w * tick / 100.0);
                float half = Math.max(1f, getResources().getDisplayMetrics().density);
                paint.setColor(tickColor);
                rect.set(Math.max(0, x - half), -h * 0.2f, Math.min(w, x + half), h * 1.2f);
                canvas.drawRect(rect, paint);
            }
        }
    }

    private ChatPaceSheet() { }

    /** Asks the daemon for the usage of all agents ({@link ChatClient#fetchUsage}). */
    interface Fetcher {
        void fetch(@NonNull ChatClient.Callback<Map<String, ChatClient.AgentUsage>> callback);
    }

    /**
     * Opens the sheet for {@code agentId}: {@code known} is shown at once and {@code fetcher} asks the daemon for
     * fresh numbers, which {@code onFresh} also gets (the header keeps its chip current with them).
     */
    static void show(@NonNull Context context, @NonNull Fetcher fetcher, @NonNull String agentId,
                     @NonNull String agentLabel, @Nullable ChatClient.AgentUsage known,
                     @NonNull Consumer<Map<String, ChatClient.AgentUsage>> onFresh) {
        BottomSheetDialog dialog = ChatSheets.create(context);
        Content content = new Content(context, dialog, agentLabel);
        content.bind(known);
        content.setNote("Updating…");
        ChatSheets.show(dialog, content.view, 0.5f, ViewGroup.LayoutParams.WRAP_CONTENT, false);
        fetcher.fetch(new ChatClient.Callback<Map<String, ChatClient.AgentUsage>>() {
            @Override
            public void onSuccess(Map<String, ChatClient.AgentUsage> usage) {
                onFresh.accept(usage);
                if (!dialog.isShowing()) return;
                content.bind(usage.get(agentId));
                content.setNote(null);
            }

            @Override
            public void onError(@NonNull String message) {
                if (dialog.isShowing()) content.setNote("Could not refresh: " + message);
            }
        });
    }
}
