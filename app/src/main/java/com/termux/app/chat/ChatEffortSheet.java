package com.termux.app.chat;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;

import java.util.List;

/**
 * Bottom sheet to switch the reasoning effort of the shown conversation: the levels have an order, so they are a
 * slider, and a button sends the one it stands at. A refusal stays on the sheet, which closes when the agent took
 * the level.
 */
final class ChatEffortSheet {
    /** Asks the daemon; {@code done} gets null, or why it did not work. */
    interface Requester {
        void request(@NonNull String level, @NonNull Done done);
    }

    interface Done {
        void onDone(@Nullable String problem);
    }

    final BottomSheetDialog dialog;
    final Slider slider;
    final TextView name;
    final TextView button;
    /** Why it cannot switch now, or why it did not. */
    final TextView problem;

    private final TextView now;
    private final List<String> levels;
    @Nullable private final String agent;
    private final int muted;
    private final int red;
    @Nullable private String current;
    @Nullable private String held;
    @Nullable private String failed;
    private boolean sending;

    private ChatEffortSheet(@NonNull Context context, @Nullable String agent, @Nullable String current,
                            @NonNull List<String> levels, @Nullable String state, int accent,
                            @NonNull Requester requester) {
        this.agent = agent;
        this.levels = levels;
        this.current = current;
        this.dialog = ChatSheets.create(context);
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        this.muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        boolean dark = ColorUtils.calculateLuminance(surface) < 0.5;
        this.red = ChatStateColors.failed(context);

        LinearLayout sheet = ChatModeSheet.frame(context, dialog);
        TextView title = text(context, "Reasoning effort", 16, fg);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        ViewCompat.setAccessibilityHeading(title, true);
        sheet.addView(title);
        problem = text(context, "", 14, muted);
        problem.setPadding(0, dp(context, 6), 0, 0);
        ViewCompat.setAccessibilityLiveRegion(problem, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE);
        sheet.addView(problem);

        LinearLayout line = new LinearLayout(context);
        line.setGravity(Gravity.BOTTOM);
        line.setPadding(0, dp(context, 12), 0, 0);
        name = text(context, "", 22, fg);
        name.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        line.addView(name);
        now = text(context, "", 13, muted);
        now.setPadding(dp(context, 10), 0, 0, dp(context, 3));
        line.addView(now);
        // The slider says it
        line.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        sheet.addView(line);

        slider = new Slider(context, accent, fg, ColorUtils.setAlphaComponent(muted, dark ? 70 : 60), surface);
        slider.setMax(Math.max(0, levels.size() - 1));
        int at = current == null ? -1 : levels.indexOf(current);
        slider.setProgress(Math.max(0, at));
        slider.setContentDescription("Reasoning effort");
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) bar.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                failed = null;
                bind();
            }

            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        sheet.addView(slider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 48)));

        LinearLayout ends = new LinearLayout(context);
        ends.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        ends.addView(text(context, ChatHeader.effortLabel(levels.get(0)), 12, muted),
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (levels.size() > 1) {
            ends.addView(text(context, ChatHeader.effortLabel(levels.get(levels.size() - 1)), 12, muted));
        }
        sheet.addView(ends);

        button = text(context, "", 15, ColorUtils.calculateLuminance(accent) > 0.4 ? Color.BLACK : Color.WHITE);
        button.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(context, 48));
        button.setPadding(dp(context, 16), dp(context, 8), dp(context, 16), dp(context, 8));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(context, 14));
        bg.setColor(accent);
        button.setBackground(bg);
        ViewCompat.setAccessibilityDelegate(button, new AccessibilityDelegateCompat() {
            @Override
            public void onInitializeAccessibilityNodeInfo(@NonNull View host, @NonNull AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
            }
        });
        button.setOnClickListener(v -> {
            sending = true;
            failed = null;
            bind();
            requester.request(level(), why -> {
                sending = false;
                if (why == null) {
                    dialog.dismiss();
                    return;
                }
                failed = why;
                bind();
            });
        });
        LinearLayout.LayoutParams buttonLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        buttonLp.topMargin = dp(context, 16);
        sheet.addView(button, buttonLp);

        String note = ChatEffort.note(agent);
        if (note != null) {
            TextView t = text(context, note, 13, muted);
            t.setPadding(0, dp(context, 12), 0, 0);
            sheet.addView(t);
        }
        held = ChatEffort.busy(agent, state);
        bind();
        ChatSheets.show(dialog, sheet, 0.5f, ViewGroup.LayoutParams.WRAP_CONTENT, false);
    }

    /** {@code levels} has at least one; {@code state}: the agent's, which may keep it from switching now. */
    @NonNull
    static ChatEffortSheet show(@NonNull Context context, @Nullable String agent, @Nullable String current,
                                @NonNull List<String> levels, @Nullable String state, int accent,
                                @NonNull Requester requester) {
        return new ChatEffortSheet(context, agent, current, levels, state, accent, requester);
    }

    /** The agent's state or effort changed while the sheet is open. */
    void update(@Nullable String current, @Nullable String state) {
        String why = ChatEffort.busy(agent, state);
        if (java.util.Objects.equals(why, held) && java.util.Objects.equals(current, this.current)) return;
        held = why;
        this.current = current;
        bind();
    }

    @NonNull
    private String level() {
        return levels.get(Math.min(slider.getProgress(), levels.size() - 1));
    }

    private void bind() {
        String level = level();
        String label = ChatHeader.effortLabel(level);
        boolean same = level.equals(current);
        name.setText(label);
        now.setText(same ? "now" : "default".equals(level) ? "as the model decides" : "");
        ViewCompat.setStateDescription(slider, same ? label + ", now" : label);
        slider.setEnabled(levels.size() > 1 && !sending);
        String why = failed != null ? failed : held;
        problem.setText(why == null ? "" : why);
        problem.setTextColor(failed != null ? red : muted);
        problem.setVisibility(why == null ? View.GONE : View.VISIBLE);
        button.setText(sending ? "Switching…" : "Switch to " + label.toLowerCase(java.util.Locale.ROOT));
        boolean can = !same && held == null && !sending;
        button.setEnabled(can);
        button.setAlpha(can ? 1f : 0.45f);
    }

    @NonNull
    private static TextView text(@NonNull Context context, @NonNull String text, int sp, int color) {
        TextView t = new TextView(context);
        t.setText(text);
        t.setTextColor(color);
        t.setTextSize(sp);
        return t;
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }

    /** A slider with a stop for each level. */
    @SuppressLint("ViewConstructor")
    static final class Slider extends androidx.appcompat.widget.AppCompatSeekBar {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int accent;
        private final int thumb;
        private final int track;
        private final int surface;
        private final float d;

        Slider(@NonNull Context context, int accent, int thumb, int track, int surface) {
            super(context);
            this.accent = accent;
            this.thumb = thumb;
            this.track = track;
            this.surface = surface;
            d = context.getResources().getDisplayMetrics().density;
            setProgressDrawable(new ColorDrawable(Color.TRANSPARENT));
            setThumb(new ColorDrawable(Color.TRANSPARENT));
            setThumbOffset(0);
            setBackground(null);
            if (Build.VERSION.SDK_INT >= 26) setDefaultFocusHighlightEnabled(false);
            setPadding(Math.round(13 * d), 0, Math.round(13 * d), 0);
        }

        /** Where the stop {@code n} is. */
        float stopX(int n) {
            float share = getMax() == 0 ? 0 : (float) n / getMax();
            if (getLayoutDirection() == LAYOUT_DIRECTION_RTL) share = 1 - share;
            return getPaddingLeft() + share * (getWidth() - getPaddingLeft() - getPaddingRight());
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            float y = getHeight() / 2f;
            float r = 4 * d;
            float at = stopX(getProgress());
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(track);
            canvas.drawRoundRect(0, y - r, getWidth(), y + r, r, r, paint);
            paint.setColor(accent);
            canvas.drawRoundRect(rtl ? at : 0, y - r, rtl ? getWidth() : at, y + r, r, r, paint);
            for (int n = 0; n <= getMax(); n++) {
                paint.setColor(n <= getProgress() ? surface : thumb);
                canvas.drawCircle(stopX(n), y, 1.6f * d, paint);
            }
            paint.setColor(accent);
            canvas.drawCircle(at, y, 13 * d, paint);
            paint.setColor(thumb);
            canvas.drawCircle(at, y, 10 * d, paint);
            if (isFocused()) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2 * d);
                canvas.drawCircle(at, y, 16 * d, paint);
            }
        }
    }
}
