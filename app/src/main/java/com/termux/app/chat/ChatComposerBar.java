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
 * this class is the look and the states.
 */
final class ChatComposerBar {
    interface Listener {
        void onAttach();
        void onVoice();
        void onSend();
        void onStop();
    }

    /**
     * The rounded surface, top to bottom: the status row (run row with the panels' compact chips, gone without
     * a command, background task or panel), the open panel's drawer (from {@link #attachPanels}), the upload row
     * and the input row.
     */
    final LinearLayout pill;
    /** The row with the attach button, the field, voice and send. */
    final LinearLayout inputRow;
    /**
     * The status row above the input: the command, "Send to background", the panels' compact chips and the
     * activity pill.
     */
    final ChatRunRow runRow;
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
    private int sendState = -1;
    private int sendColor;
    private boolean stopArmed;
    @Nullable private ValueAnimator stopAnim;
    private final Runnable disarmStop = this::disarmStop;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());

    ChatComposerBar(@NonNull Context context, int surface, int fg, int muted, @NonNull Listener listener) {
        this(context, surface, fg, muted, 0xFF5E81AC, listener);
    }

    /** {@code accent}: the Chat View's accent, for the run row's buttons and badge. */
    ChatComposerBar(@NonNull Context context, int surface, int fg, int muted, int accent,
                    @NonNull Listener listener) {
        this.context = context;
        this.listener = listener;
        pill = new LinearLayout(context);
        pill.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setCornerRadius(dp(24));
        // A surface tint: a little of the text colour over the chat background
        pillBg.setColor(ColorUtils.blendARGB(surface, fg, ColorUtils.calculateLuminance(surface) < 0.5 ? 0.07f : 0.05f));
        pill.setBackground(pillBg);
        // The corners clip the run row's tonal fills and ripples to the pill
        pill.setClipToOutline(true);
        runRow = new ChatRunRow(context, surface, fg, muted, accent);
        pill.addView(runRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        uploadRow = new ChatUploadRow(context, surface, fg, muted, accent);
        pill.addView(uploadRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        inputRow = new LinearLayout(context);
        inputRow.setGravity(Gravity.BOTTOM);
        inputRow.setPadding(dp(6), dp(4), dp(4), dp(4));
        pill.addView(inputRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));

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
        inputRow.addView(attachBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        input = new ComposerEditText(context);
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
        inputRow.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        // Images from the keyboard (Gboard clipboard, stickers, GIFs) and a pasted image clipboard item
        ViewCompat.setOnReceiveContentListener(input, IMAGE_MIME_TYPES, (view, payload) -> receiveContent(payload));

        // Voice input stays one tap away while the field is empty; the camera is in the attach sheet
        micBtn = iconButton(R.drawable.ui_ic_mic, muted, "Voice input", 10);
        micBtn.setOnClickListener(v -> listener.onVoice());
        LinearLayout.LayoutParams micLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        micLp.bottomMargin = dp(2);
        inputRow.addView(micBtn, micLp);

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
        inputRow.addView(sendBtn, sendLp);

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
        inputRow.addView(stopConfirm, confirmLp);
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
        uploadRow.setTextSize(sp);
        runRow.setTypography(sp);
    }

    /**
     * Puts the panels' compact chips into the status row (the run row, at the top of the pill) and the open
     * panel's drawer right under it.
     */
    void attachPanels(@NonNull View chipRow, @NonNull View drawer) {
        runRow.attachChips(chipRow);
        ViewGroup.LayoutParams lp = drawer.getLayoutParams();
        int at = pill.indexOfChild(runRow) + 1;
        if (lp instanceof LinearLayout.LayoutParams) pill.addView(drawer, at, lp);
        else pill.addView(drawer, at, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** What the run row's buttons do. */
    void setRunListener(@Nullable ChatRunRow.Listener l) {
        runRow.setListener(l);
    }

    /**
     * What runs, for the row above the input: the foreground command (or its status; null with none), when it
     * started (0 if unknown), whether it can move to the background and how many background tasks run. With
     * nothing running the row is gone.
     */
    void setRunning(@Nullable String command, long sinceMs, boolean canBackground, int backgroundCount) {
        runRow.bind(command, sinceMs, canBackground, backgroundCount);
    }

    /** The upload row: see {@link ChatUploadRow#bind}; a negative {@code sent} hides it. */
    void setUpload(int files, boolean images, long sent, long total) {
        uploadRow.bind(files, images, sent, total);
    }

    /** {@code code}: the text is the command itself (monospace), else the command's title. */
    void setRunning(@Nullable String text, boolean code, long sinceMs, boolean canBackground, int backgroundCount) {
        runRow.bind(text, code, sinceMs, canBackground, backgroundCount);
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
