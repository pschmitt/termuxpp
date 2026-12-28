package com.termux.app.chat;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.animation.ValueAnimator;
import android.net.Uri;
import android.os.Build;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ContentInfoCompat;
import androidx.core.view.OnReceiveContentViewBehavior;
import androidx.core.view.ViewCompat;
import androidx.core.view.inputmethod.EditorInfoCompat;
import androidx.core.view.inputmethod.InputConnectionCompat;

import com.termux.R;

import java.util.ArrayList;
import java.util.List;

/**
 * The Chat View's prompt pill: attach, the growing text field, voice input while the field is empty and a round
 * send button in the agent's colour (a red stop square while the agent works and there is nothing to send). The
 * stop needs a confirmation: the first tap widens the square into a red "Stop" pill, a second tap within
 * {@link #STOP_CONFIRM_MS} stops the agent, otherwise it shrinks back. The controller owns what the buttons do;
 * this class is the look and the states. The buttons stand beside the field ({@link Layout#COMPACT}) or in a row of
 * their own below it, with the model, the effort and the permission mode ({@link Layout#TRADITIONAL}).
 */
final class ChatComposerBar {
    interface Listener {
        void onAttach();
        /** The attach button was held. */
        default void onNewConversation() { }
        void onVoice();
        void onSend();
        void onStop();
        /** The model's name was tapped. */
        default void onModel() { }

        /** The reasoning effort in the row of the traditional layout. */
        default void onEffort() { }
    }

    /** How the buttons and the field are arranged ({@code sessions.chat.composer.layout}). */
    enum Layout {
        TRADITIONAL, COMPACT;

        @NonNull
        static Layout of(@Nullable String name) {
            return "compact".equalsIgnoreCase(name) ? COMPACT : TRADITIONAL;
        }
    }

    /** The rounded surface, top to bottom: the upload row (while files upload), the input row and the action row. */
    final LinearLayout pill;
    final int pillColor;
    /** The row with the field and, in the compact layout, the attach button, voice and send around it. */
    final LinearLayout inputRow;
    /** The traditional layout's row below the field: attach, what is known of the agent, voice and send. */
    final LinearLayout actionRow;
    final ChatComposerInfo info;
    /** Under the drawer, above the input, while large attachments upload. */
    final ChatUploadRow uploadRow;
    final EditText input;
    final ImageButton attachBtn;
    final ImageButton micBtn;
    final ImageButton sendBtn;
    /** The widened stop button that asks for the second tap. */
    final TextView stopConfirm;

    static final long STOP_CONFIRM_MS = 3000;

    /** The rich content the field accepts; anything else (video, files) is not advertised to keyboards. */
    static final String[] IMAGE_MIME_TYPES = {"image/*"};

    /** An image the user pasted or the keyboard inserted: a content Uri and its MIME type. */
    static final class PastedImage {
        final Uri uri;
        final String mimeType;

        PastedImage(@NonNull Uri uri, @NonNull String mimeType) {
            this.uri = uri;
            this.mimeType = mimeType;
        }
    }

    /** Runs whenever the caret or selection of the field moves. */
    void setSelectionListener(@Nullable Runnable listener) {
        ((ComposerEditText) input).selectionListener = listener;
    }

    interface ImagesPastedListener {
        void onImagesPasted(@NonNull List<PastedImage> images);
    }

    @Nullable private ImagesPastedListener imagesPastedListener;

    /** The controller stages pasted images as attachments, like picked photos. */
    void setImagesPastedListener(@Nullable ImagesPastedListener l) {
        imagesPastedListener = l;
    }

    /**
     * Hands the image items of {@code payload} to the listener and returns the rest (text) for the field's default
     * insertion, or null when nothing is left. Only hands off: copying is the listener's, off the main thread.
     */
    @Nullable
    ContentInfoCompat receiveContent(@NonNull ContentInfoCompat payload) {
        ClipData clip = payload.getClip();
        ClipDescription desc = clip.getDescription();
        int count = clip.getItemCount();
        boolean perItemTypes = desc.getMimeTypeCount() == count;
        List<PastedImage> images = new ArrayList<>();
        ClipData rest = null;
        for (int i = 0; i < count; i++) {
            ClipData.Item item = clip.getItemAt(i);
            String mime = imageMime(desc, i, perItemTypes);
            if (item.getUri() != null && mime != null) {
                images.add(new PastedImage(item.getUri(), mime));
            } else if (rest == null) {
                rest = new ClipData(desc.getLabel(), new String[] {ClipDescription.MIMETYPE_TEXT_PLAIN}, item);
            } else {
                rest.addItem(item);
            }
        }
        if (!images.isEmpty() && imagesPastedListener != null) imagesPastedListener.onImagesPasted(images);
        if (images.isEmpty()) return payload;
        if (rest == null) return null;
        return new ContentInfoCompat.Builder(payload).setClip(rest).build();
    }

    @Nullable
    private static String imageMime(ClipDescription desc, int index, boolean perItemTypes) {
        if (perItemTypes) {
            String m = desc.getMimeType(index);
            return m.startsWith("image/") ? m : null;
        }
        for (int i = 0; i < desc.getMimeTypeCount(); i++) {
            if (desc.getMimeType(i).startsWith("image/")) return desc.getMimeType(i);
        }
        return null;
    }

    /**
     * The prompt field. An [Image #N] chip is atomic (the caret does not rest inside it). Below API 31 the
     * platform EditText knows nothing of rich content, so the keyboard's content hint and Paste go through
     * AndroidX, which is what the platform does itself from API 31.
     */
    private static final class ComposerEditText extends EditText implements OnReceiveContentViewBehavior {
        ComposerEditText(Context context) {
            super(context);
        }

        @Override
        protected void onSelectionChanged(int selStart, int selEnd) {
            super.onSelectionChanged(selStart, selEnd);
            CharSequence t = getText();
            if (t instanceof android.text.Spannable && ChatChips.hasToken(t)) {
                int[] a = ChatChips.snapSelection((android.text.Spannable) t, selStart, selEnd);
                if (a[0] != selStart || a[1] != selEnd) setSelection(a[0], a[1]);
            }
            if (selectionListener != null) selectionListener.run();
        }

        /** Told when the caret moves (the completion follows the word under it). */
        @Nullable Runnable selectionListener;

        @Override
        public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
            InputConnection ic = super.onCreateInputConnection(outAttrs);
            if (ic != null && Build.VERSION.SDK_INT < 31) {
                String[] types = ViewCompat.getOnReceiveContentMimeTypes(this);
                if (types != null) {
                    EditorInfoCompat.setContentMimeTypes(outAttrs, types);
                    ic = InputConnectionCompat.createWrapper(this, ic, outAttrs);
                }
            }
            return ic;
        }

        @Override
        public boolean onTextContextMenuItem(int id) {
            if (Build.VERSION.SDK_INT < 31
                && (id == android.R.id.paste || id == android.R.id.pasteAsPlainText)
                && ViewCompat.getOnReceiveContentMimeTypes(this) != null) {
                ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
                ClipData clip = cm != null ? cm.getPrimaryClip() : null;
                if (clip != null && clip.getItemCount() > 0) {
                    ViewCompat.performReceiveContent(this, new ContentInfoCompat.Builder(clip,
                        ContentInfoCompat.SOURCE_CLIPBOARD).build());
                }
                return true;
            }
            return super.onTextContextMenuItem(id);
        }

        /** The default for what the listener leaves (text), below API 31: insert it at the caret. */
        @Nullable
        @Override
        public ContentInfoCompat onReceiveContent(@NonNull ContentInfoCompat payload) {
            ClipData clip = payload.getClip();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < clip.getItemCount(); i++) sb.append(clip.getItemAt(i).coerceToText(getContext()));
            if (sb.length() > 0) {
                int a = Math.max(0, Math.min(getSelectionStart(), getSelectionEnd()));
                int b = Math.max(0, Math.max(getSelectionStart(), getSelectionEnd()));
                getText().replace(a, b, sb);
            }
            return null;
        }
    }

    private final Context context;
    private final Listener listener;
    private boolean composing;
    private boolean working;
    /** What the empty field says; not null while it takes nothing. */
    @Nullable private String locked;
    private int sendState = -1;
    private final SendStopIcon sendIcon;
    private final GradientDrawable sendBg = new GradientDrawable();
    /** The colour the button has now, which differs from {@link #sendColor} while it changes. */
    private int sendShownColor;
    @Nullable android.animation.ValueAnimator sendAnim;
    private int sendColor;
    private boolean stopArmed;
    @Nullable private ValueAnimator stopAnim;
    private final Runnable disarmStop = this::disarmStop;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());

    ChatComposerBar(@NonNull Context context, int surface, int fg, int muted, @NonNull Listener listener) {
        this(context, surface, fg, muted, 0xFF5E81AC, listener);
    }

    /** {@code accent}: the Chat View's accent, for the upload row. */
    ChatComposerBar(@NonNull Context context, int surface, int fg, int muted, int accent,
                    @NonNull Listener listener) {
        this.context = context;
        this.listener = listener;
        pill = new LinearLayout(context);
        pill.setOrientation(LinearLayout.VERTICAL);
        // A surface tint: a little of the text colour over the chat background
        pillColor = ColorUtils.blendARGB(surface, fg, ColorUtils.calculateLuminance(surface) < 0.5 ? 0.07f : 0.05f);
        shape.setColor(pillColor);
        shape.setCornerRadius(dp(24));
        pill.setBackground(shape);
        uploadRow = new ChatUploadRow(context, surface, fg, muted, accent);
        pill.addView(uploadRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        inputRow = new LinearLayout(context);
        inputRow.setGravity(Gravity.BOTTOM);
        inputRow.setPadding(dp(6), dp(4), dp(4), dp(4));
        pill.addView(inputRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));

        actionRow = new LinearLayout(context);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        actionRow.setPadding(dp(4), 0, dp(4), dp(2));
        actionRow.setVisibility(View.GONE);
        pill.addView(actionRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        info = new ChatComposerInfo(context, fg, muted);
        info.model.setOnClickListener(v -> listener.onModel());
        info.effort.setOnClickListener(v -> listener.onEffort());
        info.effort.setClickable(false);

        attachBtn = iconButton(R.drawable.ui_ic_add, fg, "Attach", 13);
        // A filled round chip, so the "+" reads as a button and not as text
        GradientDrawable attachChip = new GradientDrawable();
        attachChip.setShape(GradientDrawable.OVAL);
        attachChip.setColor(ColorUtils.blendARGB(surface, fg, ColorUtils.calculateLuminance(surface) < 0.5 ? 0.16f : 0.12f));
        GradientDrawable attachMask = new GradientDrawable();
        attachMask.setShape(GradientDrawable.OVAL);
        attachMask.setColor(Color.BLACK);
        attachBtn.setBackground(new android.graphics.drawable.InsetDrawable(new RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(fg, 60)), attachChip, attachMask), dp(4)));
        attachBtn.setOnClickListener(v -> listener.onAttach());
        attachBtn.setOnLongClickListener(v -> {
            // The finger still rests here while the sheet opens and the composer moves with the keyboard: the rest
            // of this touch is no swipe
            v.getParent().requestDisallowInterceptTouchEvent(true);
            listener.onNewConversation();
            return true;
        });
        ViewCompat.replaceAccessibilityAction(attachBtn,
            androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
            context.getString(com.termux.R.string.ui_sidebar_new_conversation), null);

        input = new ComposerEditText(context);
        input.setHint("Message…");
        input.setHintTextColor(muted);
        input.setTextColor(fg);
        input.setTextSize(15);
        input.setMaxLines(5);
        input.setBackground(null);
        input.setMinHeight(dp(44));
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        // Images from the keyboard (Gboard clipboard, stickers, GIFs) and a pasted image clipboard item
        ViewCompat.setOnReceiveContentListener(input, IMAGE_MIME_TYPES, (view, payload) -> receiveContent(payload));

        // Voice input stays one tap away while the field is empty; the camera is in the attach sheet
        micBtn = iconButton(R.drawable.ui_ic_mic, muted, "Voice input", 10);
        micBtn.setOnClickListener(v -> listener.onVoice());

        sendBtn = new ImageButton(context);
        sendBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        sendIcon = new SendStopIcon(context);
        sendBtn.setImageDrawable(sendIcon);
        sendBg.setShape(GradientDrawable.OVAL);
        sendBtn.setOnClickListener(v -> {
            if (this.composing) listener.onSend();
            else if (this.working) armStop();
        });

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
        inputRow.addView(input);
        arrange(Layout.COMPACT);
        update(false, false, 0xFF5E81AC);
    }

    @Nullable private Layout layout;

    @NonNull
    Layout layout() {
        return layout == null ? Layout.COMPACT : layout;
    }

    void setLayout(@NonNull Layout next) {
        if (next == layout) return;
        // Its width belongs to the row it is in
        disarmStop();
        arrange(next);
    }

    /** Puts the buttons where {@code next} has them. The field stays in its row, and so keeps the focus. */
    private void arrange(@NonNull Layout next) {
        layout = next;
        boolean below = next == Layout.TRADITIONAL;
        for (int i = inputRow.getChildCount() - 1; i >= 0; i--) {
            if (inputRow.getChildAt(i) != input) inputRow.removeViewAt(i);
        }
        actionRow.removeAllViews();
        actionRow.setVisibility(below ? View.VISIBLE : View.GONE);
        inputRow.setPadding(dp(below ? 14 : 6), dp(4), dp(below ? 12 : 4), dp(below ? 0 : 4));
        input.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        input.setPadding(dp(2), dp(10), dp(6), dp(below ? 6 : 10));
        // Below the field everything is 48dp to the finger, and looks as large as beside it
        int inset = below ? 4 : 0;
        micBtn.setPadding(dp(10 + inset), dp(10 + inset), dp(10 + inset), dp(10 + inset));
        sendBtn.setBackground(below ? new android.graphics.drawable.InsetDrawable(sendBg, dp(inset)) : sendBg);
        sendBtn.setPadding(dp(10 + inset), dp(10 + inset), dp(10 + inset), dp(10 + inset));
        if (below) {
            actionRow.addView(attachBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));
            actionRow.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            actionRow.addView(micBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));
            actionRow.addView(sendBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));
            LinearLayout.LayoutParams confirm = new LinearLayout.LayoutParams(dp(40), dp(40));
            confirm.setMargins(dp(4), dp(4), dp(4), dp(4));
            actionRow.addView(stopConfirm, confirm);
        } else {
            inputRow.addView(attachBtn, 0, new LinearLayout.LayoutParams(dp(44), dp(44)));
            inputRow.addView(micBtn, beside(0));
            inputRow.addView(sendBtn, beside(2));
            inputRow.addView(stopConfirm, beside(2));
        }
    }

    @NonNull
    private LinearLayout.LayoutParams beside(int start) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(40), dp(40));
        lp.bottomMargin = dp(2);
        lp.setMarginStart(dp(start));
        return lp;
    }

    void bindAgent(@NonNull ChatModels.Session session) {
        bindAgent(session, false);
    }

    /**
     * What the traditional layout's row says of the agent; the compact one leaves that to the header.
     * {@code levels}: the model has reasoning efforts to choose from.
     */
    void bindAgent(@NonNull ChatModels.Session session, boolean levels) {
        String effort = levels ? ChatEffort.now(session) : session.effort;
        info.bind(session.model != null && !session.model.isEmpty()
                ? ChatHeader.modelLabel(session.model, session.effort) : null,
            effort != null && !effort.isEmpty() ? ChatHeader.effortLabel(effort) : levels ? "Effort" : null, levels);
    }

    /**
     * The field and its hint follow the chat font size ({@code sessions.chat.font-size}, 11 to 28) and font like
     * the messages do. The field grows with the text (up to five lines); the buttons stay at the bottom.
     */
    void setTypography(@Nullable android.graphics.Typeface typeface, float sizeSp) {
        float sp = Math.max(11f, Math.min(28f, sizeSp));
        input.setTextSize(sp);
        if (typeface != null) input.setTypeface(typeface);
        uploadRow.setTextSize(sp);
        info.setTextSize(sp);
    }

    /** 0: a pill of its own; 1: a panel's drawer stands on the composer from edge to edge. */
    private float dock;
    private final GradientDrawable shape = new GradientDrawable();

    /** How far a panel's drawer is out above the composer: on the way the pill's corners flatten. */
    void setDocked(float fraction) {
        dock = fraction;
        shape.setCornerRadius(dp(24) * (1f - fraction));
    }

    /** Whether the surface is at this point of the pill. */
    boolean covers(float x, float y) {
        return dock > 0f || x >= 0 && y >= 0 && x < pill.getWidth() && y < pill.getHeight();
    }

    /** The upload row: see {@link ChatUploadRow#bind}; a negative {@code sent} hides it. */
    void setUpload(int files, boolean images, long sent, long total) {
        uploadRow.bind(files, images, sent, total);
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
        agentLabel = label;
        applyHint();
    }

    @Nullable private String agentLabel;

    private void applyHint() {
        String label = agentLabel;
        String hint = locked != null ? locked : questionOpen && questionTarget != null ? "Answer “" + questionTarget + "”…"
            : questionOpen ? "Or type another answer…"
            : label != null && !label.isEmpty() ? "Message " + label + "…" : "Message…";
        CharSequence shown = input.getHint();
        if (shown == null || !hint.contentEquals(shown)) input.setHint(hint);
    }

    /** Takes no text and no files while {@code hint} is not null, and says why; what is written stays. */
    void setLocked(@Nullable String hint) {
        if (java.util.Objects.equals(hint, locked)) return;
        locked = hint;
        boolean open = hint == null;
        input.setEnabled(open);
        input.setAlpha(open ? 1f : 0.6f);
        applyHint();
        for (View button : new View[] {attachBtn, micBtn}) {
            button.setEnabled(open);
            button.setAlpha(open ? 1f : 0.4f);
        }
    }

    boolean isLocked() {
        return locked != null;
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
        // What a tap does and what a screen reader says change at once, only the look takes its time
        sendBtn.setContentDescription(showStop ? "Stop agent" : "Send message");
        sendBtn.setEnabled(enabled);
        // Still visible when there is nothing to send
        showSendLook(showStop ? 1f : 0f, color, enabled ? 1f : 0.4f);
    }

    /** Turns the arrow into the square or back, from wherever a change that is still running has got to. */
    private void showSendLook(float icon, int color, float alpha) {
        if (sendAnim != null) sendAnim.cancel();
        sendAnim = null;
        float fromIcon = sendIcon.progress();
        int fromColor = sendShownColor;
        float fromAlpha = sendBtn.getAlpha();
        if (!sendBtn.isShown() || !sendBtn.isAttachedToWindow() || !ChatWorkingIndicator.animationsEnabled()) {
            setSendLook(icon, color, alpha);
            return;
        }
        sendAnim = android.animation.ValueAnimator.ofFloat(0f, 1f);
        sendAnim.setDuration(SEND_ANIM_MS);
        sendAnim.setInterpolator(new android.view.animation.DecelerateInterpolator());
        sendAnim.addUpdateListener(a -> {
            float f = a.getAnimatedFraction();
            setSendLook(fromIcon + (icon - fromIcon) * f,
                f >= 1f ? color : androidx.core.graphics.ColorUtils.blendARGB(fromColor, color, f),
                fromAlpha + (alpha - fromAlpha) * f);
        });
        sendAnim.start();
    }

    private void setSendLook(float icon, int color, float alpha) {
        sendIcon.setProgress(icon);
        sendShownColor = color;
        sendBg.setColor(color);
        sendBtn.setAlpha(alpha);
    }

    private static final int SEND_ANIM_MS = 220;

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
