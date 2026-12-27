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
import android.view.MotionEvent;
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

/**
 * The status row: the single row at the top of the Chat View's composer, inside the same rounded surface and
 * above the input row, 44dp high. It is only as wide as what it shows and sits at the right end, a tab on top of
 * the input row's surface ({@link #tabWidth}, drawn by {@link ChatComposerBar}); when that is nearly the whole
 * width it takes all of it, with a 1dp divider below. It is there while a foreground command runs and gone (no
 * space) otherwise: a terminal icon, the command in a monospace font on one line (tapping it opens the command's
 * entry in the conversation) and, while the daemon says the agent can, a "Send to background" button. Nothing
 * here moves or counts: that the agent works, and for how long, is the working row at the end of the
 * conversation ({@link ChatWorkingIndicator.Row}). Background tasks and panels are behind the header's button.
 */
final class ChatRunRow extends LinearLayout {
    /** The left text (command or label) keeps at least this much width next to the chips. */
    static final int MIN_LEFT_DP = 96;

    /** With less than this left over the row takes the whole width. */
    static final int FULL_WITHIN_DP = 48;

    interface Listener {
        /** "Send to background": the foreground command moves to the background. */
        void onSendToBackground();

        /** The running command's text: show its entry in the conversation. */
        void onOpenRunning();
    }

    private final LinearLayout content;
    private final android.graphics.Paint divider = new android.graphics.Paint();
    @Nullable private ChatPanels.Pull pull;
    private boolean hasRun;
    private final ImageView icon;
    private final TextView command;
    private final ImageButton backgroundBtn;
    @Nullable private Listener listener;

    ChatRunRow(@NonNull Context context, int surface, int fg, int muted, int accent) {
        super(context);
        setOrientation(VERTICAL);
        setVisibility(GONE);

        content = new LinearLayout(context) {
            private boolean full;

            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                super.onMeasure(widthSpec, heightSpec);
                // Nearly the whole width: all of it, rather than a notch at the left
                int max = MeasureSpec.getSize(widthSpec);
                if (MeasureSpec.getMode(widthSpec) != MeasureSpec.AT_MOST) return;
                // It stays so while the row grows a little, as it does when a drawer comes out
                full = getMeasuredWidth() > max - dp(full ? FULL_WITHIN_DP + 16 : FULL_WITHIN_DP);
                if (full && getMeasuredWidth() < max) {
                    super.onMeasure(MeasureSpec.makeMeasureSpec(max, MeasureSpec.EXACTLY), heightSpec);
                }
            }
        };
        content.setOrientation(HORIZONTAL);
        content.setGravity(Gravity.CENTER_VERTICAL);
        content.setMinimumHeight(dp(44));
        // The end clears the composer's 24dp corner, so the buttons' fills stay inside the rounded surface
        content.setPadding(dp(14), 0, dp(8), 0);
        LayoutParams contentLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        contentLp.gravity = Gravity.END;
        addView(content, contentLp);

        boolean dark = ColorUtils.calculateLuminance(surface) < 0.5;
        int tonal = ColorUtils.blendARGB(surface, accent, dark ? 0.24f : 0.14f);

        // Static: the working row at the end of the conversation is the one that moves
        icon = new ImageView(context);
        icon.setImageResource(R.drawable.ui_ic_terminal);
        icon.setImageTintList(ColorStateList.valueOf(muted));
        icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        content.addView(icon, new LayoutParams(dp(18), dp(18)));

        command = new TextView(context);
        command.setTextColor(fg);
        command.setTypeface(Typeface.MONOSPACE);
        command.setSingleLine(true);
        command.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LayoutParams cmdLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cmdLp.setMarginStart(dp(10));
        cmdLp.setMarginEnd(dp(8));
        command.setMinHeight(dp(44));
        command.setMinWidth(dp(MIN_LEFT_DP));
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

        divider.setColor(ColorUtils.setAlphaComponent(fg, dark ? 36 : 28));
        setPadding(0, 0, 0, Math.max(1, dp(1)));

        setTypography(15f);
        showFlags(false, false);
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

    /** The swipe up on the row that brings out a panel. */
    void setPull(@Nullable ChatPanels.Pull pull) {
        this.pull = pull;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        return pull != null && pull.onIntercept(e);
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        return pull != null && pull.onTouch(e) || super.onTouchEvent(e);
    }

    /** The width of what the row shows, at its right end; its own width when that fills it. */
    int tabWidth() {
        return content.getWidth();
    }

    @Override
    protected void dispatchDraw(@NonNull android.graphics.Canvas canvas) {
        super.dispatchDraw(canvas);
        if (content.getWidth() >= getWidth()) {
            canvas.drawRect(0, getHeight() - getPaddingBottom(), getWidth(), getHeight(), divider);
        }
    }

    /** The row is shown while a command runs. */
    void refreshVisibility() {
        if (suppressed || !hasRun) {
            if (getVisibility() != GONE) setVisibility(GONE);
            return;
        }
        if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
    }

    /** The open drawer has the panels' tabs in place of this row: it is away until the drawer closes. */
    private boolean suppressed;

    void setSuppressed(boolean suppressed) {
        if (this.suppressed == suppressed) return;
        this.suppressed = suppressed;
        refreshVisibility();
    }

    void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    /** The row's text follows the chat font size ({@code sessions.chat.font-size}, 11 to 28) like the composer. */
    void setTypography(float sizeSp) {
        float sp = Math.max(11f, Math.min(28f, sizeSp));
        command.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * 0.8f);
    }

    /**
     * Shows what runs. {@code commandText}: the foreground command (or its status), null with none;
     * {@code canBackground}: the daemon says it can move to the background.
     */
    void bind(@Nullable String commandText, boolean canBackground) {
        bind(commandText, true, canBackground);
    }

    /** Like {@link #bind(String, boolean)}; {@code code}: the text is the command (monospace), else a title. */
    void bind(@Nullable String commandText, boolean code, boolean canBackground) {
        Typeface face = code ? Typeface.MONOSPACE : Typeface.DEFAULT;
        if (command.getTypeface() != face) command.setTypeface(face);
        command.setEllipsize(code ? TextUtils.TruncateAt.MIDDLE : TextUtils.TruncateAt.END);
        boolean foreground = commandText != null;
        hasRun = foreground;
        if (!foreground) {
            showFlags(false, false);
            refreshVisibility();
            return;
        }
        if (!commandText.contentEquals(command.getText())) {
            command.setText(commandText);
            // Its width is a weight, so a new text alone would keep the old command's width
            command.requestLayout();
        }
        showFlags(true, canBackground);
        if (!suppressed && getVisibility() != VISIBLE) setVisibility(VISIBLE);
    }

    private void showFlags(boolean foreground, boolean canBackground) {
        setShown(icon, foreground);
        setShown(command, foreground);
        setShown(backgroundBtn, canBackground);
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

    boolean showsBackgroundButton() {
        return backgroundBtn.getVisibility() == VISIBLE;
    }

    @NonNull
    View backgroundButton() {
        return backgroundBtn;
    }

    View commandView() {
        return command;
    }

    private int dp(int v) {
        return Math.round(v * getContext().getResources().getDisplayMetrics().density);
    }
}
