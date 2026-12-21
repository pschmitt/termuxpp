package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.termux.R;

import java.util.List;

/**
 * The top row of the Chat View's composer, inside the same rounded surface and above the input row, separated
 * from it by a 1dp divider. It is there while something runs and gone (no space) otherwise:
 * <ul>
 *   <li>a foreground command: three dots, the command in a monospace font on one line (tapping it opens the
 *   command's entry in the conversation), its elapsed time and, while the daemon says the agent can, a "Send
 *   to background" button;</li>
 *   <li>background tasks (shells, monitors, agents): a pill with the stack icon and an accent count badge that
 *   opens the activity sheet. With no foreground command the row shows just that pill and a muted label.</li>
 * </ul>
 * The elapsed time is the only thing that changes every second: it ticks only while the row is shown, attached
 * and in a visible window, and writes the text only when it changed.
 */
final class ChatRunRow extends LinearLayout {
    interface Listener {
        /** "Send to background": the foreground command moves to the background. */
        void onSendToBackground();

        /** The pill: open the activity sheet. */
        void onOpenActivity();

        /** The running command's text: show its entry in the conversation. */
        void onOpenRunning();
    }

    private final LinearLayout content;
    private final ChatWorkingIndicator.Dots dots;
    private final TextView command;
    private final TextView time;
    private final TextView label;
    private final ImageButton backgroundBtn;
    private final LinearLayout pill;
    private final TextView badge;
    @Nullable private Listener listener;
    private long sinceMs;
    @Nullable private String shownTime;
    private boolean ticking;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            ticking = false;
            refreshTime();
            schedule();
        }
    };

    ChatRunRow(@NonNull Context context, int surface, int fg, int muted, int accent) {
        super(context);
        setOrientation(VERTICAL);
        setVisibility(GONE);

        content = new LinearLayout(context);
        content.setOrientation(HORIZONTAL);
        content.setGravity(Gravity.CENTER_VERTICAL);
        content.setMinimumHeight(dp(48));
        // End and top clear the composer's 24dp corner, so the buttons' fills stay inside the rounded surface
        content.setPadding(dp(14), dp(4), dp(12), dp(2));
        addView(content, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        boolean dark = ColorUtils.calculateLuminance(surface) < 0.5;
        int tonal = ColorUtils.blendARGB(surface, accent, dark ? 0.24f : 0.14f);

        dots = new ChatWorkingIndicator.Dots(context, muted);
        content.addView(dots, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));

        command = new TextView(context);
        command.setTextColor(fg);
        command.setTypeface(Typeface.MONOSPACE);
        command.setSingleLine(true);
        command.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LayoutParams cmdLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cmdLp.setMarginStart(dp(10));
        cmdLp.setMarginEnd(dp(8));
        command.setMinHeight(dp(44));
        command.setGravity(Gravity.CENTER_VERTICAL);
        command.setClickable(true);
        command.setFocusable(true);
        command.setContentDescription(null);
        TypedValue cmdRipple = new TypedValue();
        if (context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, cmdRipple, true)) {
            command.setBackgroundResource(cmdRipple.resourceId);
        }
        command.setOnClickListener(v -> {
            if (listener != null) listener.onOpenRunning();
        });
        content.addView(command, cmdLp);

        label = new TextView(context);
        label.setTextColor(muted);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        // The label opens the activity sheet like the pill: it is the bigger target
        label.setMinHeight(dp(44));
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setClickable(true);
        label.setFocusable(true);
        label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        android.util.TypedValue ripple = new android.util.TypedValue();
        if (context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
            label.setBackgroundResource(ripple.resourceId);
        }
        label.setOnClickListener(v -> {
            if (listener != null) listener.onOpenActivity();
        });
        LayoutParams labelLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        labelLp.setMarginEnd(dp(8));
        content.addView(label, labelLp);

        time = new TextView(context);
        time.setTextColor(muted);
        time.setSingleLine(true);
        LayoutParams timeLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        timeLp.setMarginEnd(dp(4));
        content.addView(time, timeLp);

        // 40dp of button inside a 44dp touch area
        backgroundBtn = new ImageButton(context);
        backgroundBtn.setImageResource(R.drawable.ui_ic_arrow_down);
        backgroundBtn.setImageTintList(ColorStateList.valueOf(accent));
        backgroundBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        backgroundBtn.setPadding(dp(12), dp(12), dp(12), dp(12));
        backgroundBtn.setBackground(tonalBackground(tonal, accent, 12));
        backgroundBtn.setContentDescription("Send to background");
        backgroundBtn.setOnClickListener(v -> {
            if (listener != null) listener.onSendToBackground();
        });
        LayoutParams btnLp = new LayoutParams(dp(44), dp(44));
        btnLp.setMarginStart(dp(4));
        content.addView(backgroundBtn, btnLp);

        pill = new LinearLayout(context);
        pill.setOrientation(HORIZONTAL);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(12), dp(4), dp(10), dp(4));
        pill.setClickable(true);
        pill.setFocusable(true);
        pill.setBackground(tonalBackground(tonal, accent, 100));
        pill.setOnClickListener(v -> {
            if (listener != null) listener.onOpenActivity();
        });
        ImageView stack = new ImageView(context);
        stack.setImageResource(R.drawable.ui_ic_layers);
        stack.setImageTintList(ColorStateList.valueOf(accent));
        stack.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        pill.addView(stack, new LayoutParams(dp(20), dp(20)));
        badge = new TextView(context);
        badge.setTextColor(Color.WHITE);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        badge.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setIncludeFontPadding(false);
        badge.setMinWidth(dp(20));
        badge.setMinHeight(dp(20));
        badge.setPadding(dp(6), dp(2), dp(6), dp(2));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(dp(100));
        badgeBg.setColor(accent);
        badge.setBackground(badgeBg);
        badge.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        LayoutParams badgeLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.setMarginStart(dp(8));
        pill.addView(badge, badgeLp);
        pill.setMinimumHeight(dp(44));
        LayoutParams pillLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.setMarginStart(dp(4));
        content.addView(pill, pillLp);

        View divider = new View(context);
        divider.setBackgroundColor(ColorUtils.setAlphaComponent(fg, dark ? 36 : 28));
        addView(divider, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        setTypography(15f);
        showFlags(false, false, false);
    }

    /** The tonal fill of the row's buttons; the 2dp inset leaves a 44dp touch area around a 40dp button. */
    @NonNull
    private InsetDrawable tonalBackground(int fill, int accent, int radiusDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(radiusDp));
        bg.setColor(fill);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(radiusDp));
        mask.setColor(Color.BLACK);
        return new InsetDrawable(new RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 70)), bg, mask), 0, dp(2), 0, dp(2));
    }

    void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    /** The row's text follows the chat font size ({@code sessions.chat.font-size}, 11 to 28) like the composer. */
    void setTypography(float sizeSp) {
        float sp = Math.max(11f, Math.min(28f, sizeSp));
        command.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * 0.8f);
        time.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * 0.8f);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * 0.875f);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(11f, sp * 0.7f));
        // The time column keeps its width while the digits change: no relayout per second
        time.setMinWidth((int) Math.ceil(time.getPaint().measureText("0:00")));
    }

    /**
     * Shows what runs. {@code commandText}: the foreground command (or its status), null with none;
     * {@code sinceMs}: when it started, 0 if unknown; {@code canBackground}: the daemon says it can move to the
     * background; {@code backgroundCount}: running background tasks.
     */
    void bind(@Nullable String commandText, long sinceMs, boolean canBackground, int backgroundCount) {
        bind(commandText, true, sinceMs, canBackground, backgroundCount);
    }

    /** Like {@link #bind(String, long, boolean, int)}; {@code code}: the text is the command (monospace), else a title. */
    void bind(@Nullable String commandText, boolean code, long sinceMs, boolean canBackground, int backgroundCount) {
        Typeface face = code ? Typeface.MONOSPACE : Typeface.DEFAULT;
        if (command.getTypeface() != face) command.setTypeface(face);
        command.setEllipsize(code ? TextUtils.TruncateAt.MIDDLE : TextUtils.TruncateAt.END);
        boolean foreground = commandText != null;
        boolean background = backgroundCount > 0;
        if (!foreground && !background) {
            if (getVisibility() != GONE) setVisibility(GONE);
            stopTicking();
            return;
        }
        this.sinceMs = sinceMs;
        if (foreground && !commandText.contentEquals(command.getText())) command.setText(commandText);
        if (background) {
            String count = String.valueOf(backgroundCount);
            if (!count.contentEquals(badge.getText())) badge.setText(count);
            String desc = backgroundDescription(backgroundCount);
            if (!desc.contentEquals(pill.getContentDescription() == null ? "" : pill.getContentDescription())) {
                pill.setContentDescription(desc);
            }
            if (!foreground && !desc.contentEquals(label.getText())) label.setText(desc);
        }
        showFlags(foreground, foreground && canBackground, background);
        if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
        if (foreground) {
            refreshTime();
            startTicking();
        } else {
            stopTicking();
        }
    }

    /** {@code 3 running in the background}. */
    @NonNull
    static String backgroundDescription(int count) {
        return count + " running in the background";
    }

    /** The running background tasks: shells, monitors and agents together. */
    static int count(@NonNull List<ChatModels.Task> tasks) {
        return ChatActivityFormat.running(tasks);
    }

    private void showFlags(boolean foreground, boolean canBackground, boolean background) {
        setShown(dots, foreground);
        setShown(command, foreground);
        setShown(time, foreground && sinceMs > 0);
        setShown(label, !foreground && background);
        setShown(backgroundBtn, canBackground);
        setShown(pill, background);
    }

    private static void setShown(@NonNull View v, boolean shown) {
        int visibility = shown ? VISIBLE : GONE;
        if (v.getVisibility() != visibility) v.setVisibility(visibility);
    }

    // ---- State for tests

    /** The foreground command as shown. */
    @NonNull
    String commandText() {
        return command.getText().toString();
    }

    /** The elapsed time as shown ({@code 1:43}), empty while there is none. */
    @NonNull
    String timeText() {
        return time.getVisibility() == VISIBLE ? time.getText().toString() : "";
    }

    boolean showsBackgroundButton() {
        return backgroundBtn.getVisibility() == VISIBLE;
    }

    boolean showsPill() {
        return pill.getVisibility() == VISIBLE;
    }

    @NonNull
    TextView timeView() {
        return time;
    }

    boolean isTicking() {
        return ticking;
    }

    @NonNull
    View backgroundButton() {
        return backgroundBtn;
    }

    @NonNull
    View pill() {
        return pill;
    }

    View label() {
        return label;
    }

    View commandView() {
        return command;
    }

    @NonNull
    String badgeText() {
        return badge.getText().toString();
    }

    @NonNull
    String labelText() {
        return label.getVisibility() == VISIBLE ? label.getText().toString() : "";
    }

    // ---- The once-a-second time

    private void refreshTime() {
        if (sinceMs <= 0) {
            setShown(time, false);
            return;
        }
        setShown(time, command.getVisibility() == VISIBLE);
        String next = ChatWorkingIndicator.elapsed(System.currentTimeMillis() - sinceMs);
        if (next.equals(shownTime)) return;
        shownTime = next;
        time.setText(next);
    }

    private boolean mayTick() {
        return isShown() && isAttachedToWindow() && getWindowVisibility() == VISIBLE
            && command.getVisibility() == VISIBLE && sinceMs > 0;
    }

    private void schedule() {
        if (ticking || !mayTick()) return;
        ticking = true;
        postDelayed(tick, 1000);
    }

    private void startTicking() {
        stopTicking();
        schedule();
    }

    private void stopTicking() {
        removeCallbacks(tick);
        ticking = false;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (command.getVisibility() == VISIBLE) {
            refreshTime();
            startTicking();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopTicking();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE && command.getVisibility() == VISIBLE) {
            refreshTime();
            startTicking();
        } else {
            stopTicking();
        }
    }

    @Override
    protected void onVisibilityChanged(@NonNull View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (visibility != VISIBLE) {
            stopTicking();
        } else if (command.getVisibility() == VISIBLE) {
            startTicking();
        }
    }

    private int dp(int v) {
        return Math.round(v * getContext().getResources().getDisplayMetrics().density);
    }
}
