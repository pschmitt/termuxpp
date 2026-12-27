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
        /** The permission mode's icon was tapped. */
        default void onMode() { }
    }

    /** How the buttons and the field are arranged ({@code sessions.chat.composer.layout}). */
    enum Layout {
        TRADITIONAL, COMPACT;

        @NonNull
        static Layout of(@Nullable String name) {
            return "compact".equalsIgnoreCase(name) ? COMPACT : TRADITIONAL;
        }
    }

    /**
     * The rounded surface, top to bottom: the status row (run row, gone without a command), the upload row
     * and the input row.
     */
    final LinearLayout pill;
    final int pillColor;
    /** The row with the field and, in the compact layout, the attach button, voice and send around it. */
    final LinearLayout inputRow;
    /** The traditional layout's row below the field: attach, what is known of the agent, voice and send. */
    final LinearLayout actionRow;
    final ChatComposerInfo info;
    /**
     * The status row above the input: the command and "Send to background".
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

    /** {@code accent}: the Chat View's accent, for the run row's buttons and badge. */
    ChatComposerBar(@NonNull Context context, int surface, int fg, int muted, int accent,
                    @NonNull Listener listener) {
        this.context = context;
        this.listener = listener;
        pill = new LinearLayout(context);
        pill.setOrientation(LinearLayout.VERTICAL);
        // A surface tint: a little of the text colour over the chat background
        pillColor = ColorUtils.blendARGB(surface, fg, ColorUtils.calculateLuminance(surface) < 0.5 ? 0.07f : 0.05f);
        runRow = new ChatRunRow(context, surface, fg, muted, accent);
        shape = new Shape(pillColor);
        pill.setBackground(shape);
        runRow.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> tabChanged());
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

        actionRow = new LinearLayout(context);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        actionRow.setPadding(dp(4), 0, dp(4), dp(2));
        actionRow.setVisibility(View.GONE);
        pill.addView(actionRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        info = new ChatComposerInfo(context, fg, muted, accent,
            androidx.core.content.ContextCompat.getColor(context, R.color.ui_active));
        info.model.setOnClickListener(v -> listener.onModel());
        info.mode.setOnClickListener(v -> listener.onMode());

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

    /** What the traditional layout's row says of the agent; the compact one leaves that to the header. */
    void bindAgent(@NonNull ChatModels.Session session) {
        info.bind(session.model != null && !session.model.isEmpty()
                ? ChatHeader.modelLabel(session.model, session.effort) : null,
            session.effort != null && !session.effort.isEmpty() ? ChatHeader.effortLabel(session.effort) : null,
            // Only Claude has a mode to switch, as in the conversation's sheet
            ChatPermissionMode.fromId(session.permissionMode), "claude".equals(session.agent));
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
        info.setTextSize(sp);
    }

    /** 0: a pill of its own; 1: a panel's drawer stands on the composer from edge to edge. */
    private float dock;

    /**
     * How far a panel's drawer is out above the composer. On the way the pill's corners flatten and the status row
     * sinks behind the pill's top edge; {@code settled} and fully out, the row is away (the drawer has the
     * panels' tabs).
     */
    void setDocked(float fraction, boolean settled) {
        dock = fraction;
        runRow.setSuppressed(fraction >= 1f && settled);
        int rowH = runRow.getHeight() > 0 ? runRow.getHeight() : dp(45);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) runRow.getLayoutParams();
        int top = -Math.round(rowH * fraction);
        if (lp.topMargin != top) {
            lp.topMargin = top;
            runRow.setLayoutParams(lp);
        }
        runRow.setAlpha(1f - Math.min(1f, fraction * 1.6f));
        shape.invalidateSelf();
    }

    private final Shape shape;
    /** The status row's width as drawn: it glides to a new one. */
    private float tabW;
    @Nullable private ValueAnimator tabAnim;
    private int tabTarget;
    private int rowW;

    private void tabChanged() {
        shape.invalidateSelf();
        int to = runRow.tabWidth();
        if (to == tabTarget && tabAnim != null && rowW == runRow.getWidth()) return;
        // Only for new content: with the pill itself (a drawer comes or goes, the screen turns) it goes along
        boolean glide = tabTarget > 0 && to != tabTarget && rowW == runRow.getWidth() && dock == 0f
            && runRow.isShown() && runRow.isAttachedToWindow();
        rowW = runRow.getWidth();
        tabTarget = to;
        if (tabAnim != null) tabAnim.cancel();
        tabAnim = null;
        if (!glide) {
            setTabWidth(to);
            return;
        }
        ValueAnimator a = ValueAnimator.ofFloat(tabW, to);
        a.setDuration(180);
        a.setInterpolator(new android.view.animation.DecelerateInterpolator());
        a.addUpdateListener(x -> setTabWidth((float) x.getAnimatedValue()));
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                if (tabAnim == animation) tabAnim = null;
            }
        });
        tabAnim = a;
        // The first frame still has the old width
        setTabWidth(tabW);
        a.start();
    }

    private void setTabWidth(float w) {
        tabW = w;
        // Growing: what the tab does not reach yet stays hidden
        int w0 = runRow.getWidth();
        runRow.setClipBounds(w < tabTarget ? new android.graphics.Rect(w0 - Math.round(w), 0, w0, runRow.getHeight())
            : null);
        shape.invalidateSelf();
    }

    /** Whether the surface is drawn at this point of the pill: not beside the status row's tab, nor outside. */
    boolean covers(float x, float y) {
        if (dock > 0f) return true;
        if (x < 0 || y < 0 || x >= pill.getWidth() || y >= pill.getHeight()) return false;
        return runRow.getVisibility() != View.VISIBLE || y >= runRow.getBottom() || x >= pill.getWidth() - tabW;
    }

    /** How wide the status row's tab is drawn, 0 without the row. */
    int tabWidthForTest() {
        return runRow.getVisibility() == View.VISIBLE ? Math.round(tabW) : 0;
    }

    /**
     * The composer's surface: a rounded rectangle around the input, and on its right end a tab around what the
     * status row shows, which runs into it with a small curve. A tab over the whole width makes it one rectangle.
     */
    private final class Shape extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path path = new android.graphics.Path();
        private final android.graphics.RectF arc = new android.graphics.RectF();

        Shape(int color) {
            paint.setColor(color);
        }

        private void corner(float left, float top, float r, float from, float sweep) {
            arc.set(left, top, left + 2 * r, top + 2 * r);
            path.arcTo(arc, from, sweep);
        }

        @Override public void draw(@NonNull android.graphics.Canvas canvas) {
            float w = getBounds().width();
            float h = getBounds().height();
            // The input's top edge: the tab is above it
            float top = runRow.getVisibility() == View.VISIBLE ? Math.max(0, runRow.getBottom()) : 0;
            float r = Math.min(dp(24) * (1f - dock), (h - top) / 2f);
            if (top <= 0) {
                arc.set(0, 0, w, h);
                canvas.drawRoundRect(arc, r, r, paint);
                return;
            }
            float left = Math.max(0, w - tabW);
            float tab = Math.min(r, top / 2f);
            float shoulder = Math.min(r, left);
            float curve = Math.min(Math.min(dp(14), top / 2f), left - shoulder);
            path.rewind();
            path.moveTo(0, top + shoulder);
            corner(0, top, shoulder, 180, 90);
            path.lineTo(left - curve, top);
            corner(left - 2 * curve, top - 2 * curve, curve, 90, -90);
            path.lineTo(left, tab);
            corner(left, 0, tab, 180, 90);
            path.lineTo(w - tab, 0);
            corner(w - 2 * tab, 0, tab, 270, 90);
            path.lineTo(w, h - r);
            corner(w - 2 * r, h - 2 * r, r, 0, 90);
            path.lineTo(r, h);
            corner(0, h - 2 * r, r, 90, 90);
            path.close();
            canvas.drawPath(path, paint);
        }

        @Override public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override public void setColorFilter(@Nullable android.graphics.ColorFilter filter) {
            paint.setColorFilter(filter);
        }

        @Override public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    /** What the run row's buttons do. */
    void setRunListener(@Nullable ChatRunRow.Listener l) {
        runRow.setListener(l);
    }

    /**
     * What runs, for the row above the input: the foreground command (or its status; null with none), when it
     * started (0 if unknown) and whether it can move to the background. With nothing running the row is gone.
     */
    void setRunning(@Nullable String command, boolean canBackground) {
        runRow.bind(command, canBackground);
    }

    /** The upload row: see {@link ChatUploadRow#bind}; a negative {@code sent} hides it. */
    void setUpload(int files, boolean images, long sent, long total) {
        uploadRow.bind(files, images, sent, total);
    }

    /** {@code code}: the text is the command itself (monospace), else the command's title. */
    void setRunning(@Nullable String text, boolean code, boolean canBackground) {
        runRow.bind(text, code, canBackground);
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
