package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.termux.R;

/**
 * The Chat View's prompt pill: attach, the growing text field, voice input while the field is empty and a round
 * send button in the agent's colour (a red stop square while the agent works and there is nothing to send). The
 * controller owns what the buttons do; this class is the look and the states.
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

    private final Context context;
    private final Listener listener;
    private boolean composing;
    private boolean working;
    private int sendState = -1;
    private int sendColor;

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

        input = new EditText(context);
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
            else if (this.working) listener.onStop();
        });
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        sendLp.bottomMargin = dp(2);
        sendLp.setMarginStart(dp(2));
        pill.addView(sendBtn, sendLp);
        update(false, false, 0xFF5E81AC);
    }

    /** The hint names the agent: {@code Message Claude…}; without a label just {@code Message…}. */
    void setAgentLabel(@Nullable String label) {
        String hint = label != null && !label.isEmpty() ? "Message " + label + "…" : "Message…";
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
        int micVisibility = composing ? android.view.View.GONE : android.view.View.VISIBLE;
        if (micBtn.getVisibility() != micVisibility) micBtn.setVisibility(micVisibility);
        boolean showStop = !composing && working;
        boolean enabled = composing || showStop;
        int color = showStop ? 0xFFD9534F : agentColor;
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
