package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.animation.ValueAnimator;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.termux.R;

/**
 * The Chat View's prompt pill: attach, the growing text field, voice input while the field is empty and a round
 * send button in the agent's colour (a red stop square while the agent works and there is nothing to send). The
 * stop needs a confirmation: the first tap widens the square into a red "Stop" pill, a second tap within
 * {@link #STOP_CONFIRM_MS} stops the agent, otherwise it shrinks back. The controller owns what the buttons do;
 * this class is the look and the states.
 */
final class ChatComposerBar {
    interface Listener {
        void onAttach();
        void onVoice();
        void onSend();
        void onStop();
    }

    final LinearLayout pill;
    final EditText input;
    final ImageButton attachBtn;
    final ImageButton micBtn;
    final ImageButton sendBtn;
    /** The widened stop button that asks for the second tap. */
    final TextView stopConfirm;

    static final long STOP_CONFIRM_MS = 3000;

    private final Context context;
    private final Listener listener;
    private boolean composing;
    private boolean working;
    private int sendState = -1;
    private int sendColor;
    private boolean stopArmed;
    @Nullable private ValueAnimator stopAnim;
    private final Runnable disarmStop = this::disarmStop;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());

    ChatComposerBar(@NonNull Context context, int surface, int fg, int muted, @NonNull Listener listener) {
        this.context = context;
        this.listener = listener;
        pill = new LinearLayout(context);
        pill.setGravity(Gravity.BOTTOM);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setCornerRadius(dp(24));
        // A surface tint: a little of the text colour over the chat background
        pillBg.setColor(ColorUtils.blendARGB(surface, fg, ColorUtils.calculateLuminance(surface) < 0.5 ? 0.07f : 0.05f));
        pill.setBackground(pillBg);
        pill.setPadding(dp(6), dp(4), dp(4), dp(4));

        attachBtn = iconButton(R.drawable.ui_ic_add, muted, "Attach", 12);
        attachBtn.setOnClickListener(v -> listener.onAttach());
        pill.addView(attachBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        input = new EditText(context) {
            @Override
            protected void onSelectionChanged(int selStart, int selEnd) {
                super.onSelectionChanged(selStart, selEnd);
                // An [Image #N] chip is atomic: the caret does not rest inside it
                CharSequence t = getText();
                if (t instanceof android.text.Spannable && ChatChips.hasToken(t)) {
                    int[] a = ChatChips.snapSelection((android.text.Spannable) t, selStart, selEnd);
                    if (a[0] != selStart || a[1] != selEnd) setSelection(a[0], a[1]);
                }
            }
        };
        input.setHint("Message…");
        input.setHintTextColor(muted);
        input.setTextColor(fg);
        input.setTextSize(15);
        input.setMaxLines(5);
        input.setBackground(null);
        input.setMinHeight(dp(44));
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setPadding(dp(2), dp(10), dp(6), dp(10));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        pill.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        // Voice input stays one tap away while the field is empty; the camera is in the attach sheet
        micBtn = iconButton(R.drawable.ui_ic_mic, muted, "Voice input", 10);
        micBtn.setOnClickListener(v -> listener.onVoice());
        LinearLayout.LayoutParams micLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        micLp.bottomMargin = dp(2);
        pill.addView(micBtn, micLp);

        sendBtn = new ImageButton(context);
        sendBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        sendBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
        sendBtn.setOnClickListener(v -> {
            if (this.composing) listener.onSend();
            else if (this.working) armStop();
        });
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        sendLp.bottomMargin = dp(2);
        sendLp.setMarginStart(dp(2));
        pill.addView(sendBtn, sendLp);

        stopConfirm = new TextView(context);
        stopConfirm.setText("Stop");
        stopConfirm.setTextColor(Color.WHITE);
        stopConfirm.setTextSize(15);
        stopConfirm.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        stopConfirm.setGravity(Gravity.CENTER);
        stopConfirm.setSingleLine(true);
        stopConfirm.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ui_ic_stop, 0, 0, 0);
        stopConfirm.setCompoundDrawableTintList(ColorStateList.valueOf(Color.WHITE));
        stopConfirm.setCompoundDrawablePadding(dp(6));
        stopConfirm.setPadding(dp(12), 0, dp(14), 0);
        GradientDrawable confirmBg = new GradientDrawable();
        confirmBg.setCornerRadius(dp(20));
        confirmBg.setColor(STOP_COLOR);
        stopConfirm.setBackground(confirmBg);
        stopConfirm.setContentDescription("Tap again to stop the agent");
        stopConfirm.setClickable(true);
        stopConfirm.setOnClickListener(v -> {
            disarmStop();
            if (this.working && !this.composing) listener.onStop();
        });
        stopConfirm.setVisibility(View.GONE);
        LinearLayout.LayoutParams confirmLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        confirmLp.bottomMargin = dp(2);
        confirmLp.setMarginStart(dp(2));
        pill.addView(stopConfirm, confirmLp);
        update(false, false, 0xFF5E81AC);
    }

    /**
     * The field and its hint follow the chat font size ({@code sessions.chat.font-size}, 11 to 28) and font like
     * the messages do. The field grows with the text (up to five lines); the buttons stay at the bottom.
     */
    void setTypography(@Nullable android.graphics.Typeface typeface, float sizeSp) {
        float sp = Math.max(11f, Math.min(28f, sizeSp));
        input.setTextSize(sp);
        if (typeface != null) input.setTypeface(typeface);
    }

    /** A question card is open: the field answers it, and says so. */
    private boolean questionOpen;

    /** The header of the question the field answers when a card holds several, else null. */
    @Nullable private String questionTarget;

    void setQuestionOpen(boolean open) {
        questionOpen = open;
    }

    void setQuestionTarget(@Nullable String header) {
        questionTarget = header;
    }

    /** The hint names the agent: {@code Message Claude…}; without a label just {@code Message…}. */
    void setAgentLabel(@Nullable String label) {
        String hint = questionOpen && questionTarget != null ? "Answer “" + questionTarget + "”…"
            : questionOpen ? "Or type another answer…"
            : label != null && !label.isEmpty() ? "Message " + label + "…" : "Message…";
        CharSequence shown = input.getHint();
        if (shown == null || !hint.contentEquals(shown)) input.setHint(hint);
    }

    /**
     * Applies the states. {@code composing}: there is text or an attachment to send. Redone only when something
     * changed: this runs with every keystroke and header update.
     */
    void update(boolean composing, boolean working, int agentColor) {
        this.composing = composing;
        this.working = working;
        int micVisibility = composing || stopArmed ? View.GONE : View.VISIBLE;
        if (micBtn.getVisibility() != micVisibility) micBtn.setVisibility(micVisibility);
        boolean showStop = !composing && working;
        boolean enabled = composing || showStop;
        if (!showStop && stopArmed) disarmStop();
        int color = showStop ? STOP_COLOR : agentColor;
        int state = (showStop ? 1 : 0) | (enabled ? 2 : 0);
        if (state == sendState && color == sendColor) return;
        sendState = state;
        sendColor = color;
        sendBtn.setImageResource(showStop ? R.drawable.ui_ic_stop : R.drawable.ui_ic_arrow_up);
        sendBtn.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        sendBtn.setContentDescription(showStop ? "Stop agent" : "Send message");
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(color);
        sendBtn.setBackground(bg);
        sendBtn.setEnabled(enabled);
        // Still visible when there is nothing to send
        sendBtn.setAlpha(enabled ? 1f : 0.4f);
    }

    private static final int STOP_COLOR = 0xFFD9534F;

    /** First tap on the stop square: widen it into the "Stop" pill and wait for the second tap. */
    void armStop() {
        if (stopArmed) return;
        stopArmed = true;
        micBtn.setVisibility(View.GONE);
        sendBtn.setVisibility(View.GONE);
        stopConfirm.setVisibility(View.VISIBLE);
        int from = dp(40);
        int to = dp(104);
        animateConfirmWidth(from, to);
        handler.removeCallbacks(disarmStop);
        handler.postDelayed(disarmStop, STOP_CONFIRM_MS);
    }

    /** Back to the square: after the timeout, after the stop, or when there is nothing to stop any more. */
    void disarmStop() {
        if (!stopArmed) return;
        stopArmed = false;
        handler.removeCallbacks(disarmStop);
        if (stopAnim != null) stopAnim.cancel();
        stopConfirm.setVisibility(View.GONE);
        stopConfirm.getLayoutParams().width = dp(40);
        sendBtn.setVisibility(View.VISIBLE);
        micBtn.setVisibility(composing ? View.GONE : View.VISIBLE);
    }

    boolean isStopArmed() {
        return stopArmed;
    }

    private void animateConfirmWidth(int from, int to) {
        if (stopAnim != null) stopAnim.cancel();
        ViewGroup.LayoutParams lp = stopConfirm.getLayoutParams();
        // ValueAnimator honours the system's animator scale: with animations off it jumps to the end.
        stopAnim = ValueAnimator.ofInt(from, to);
        stopAnim.setDuration(160);
        stopAnim.addUpdateListener(a -> {
            lp.width = (int) a.getAnimatedValue();
            stopConfirm.setLayoutParams(lp);
        });
        stopAnim.start();
    }

    @NonNull
    private ImageButton iconButton(int drawable, int tint, @NonNull String description, int paddingDp) {
        ImageButton b = new ImageButton(context);
        b.setImageResource(drawable);
        b.setImageTintList(ColorStateList.valueOf(tint));
        b.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        b.setPadding(dp(paddingDp), dp(paddingDp), dp(paddingDp), dp(paddingDp));
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.BLACK);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(tint, 60)), null, mask));
        b.setContentDescription(description);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
