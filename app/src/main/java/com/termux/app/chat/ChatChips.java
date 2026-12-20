package com.termux.app.chat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.text.Editable;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.TextWatcher;
import android.text.style.ReplacementSpan;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.termux.R;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Claude Code shows an image in its composer as the text {@code [Image #N]}. This draws such a token as an inline
 * chip (a small thumbnail and "Image N" on a tinted pill) without touching the text: the characters stay exactly
 * {@code [Image #N]} because the send logic compares the composer with the pane's draft. A {@link ChipSpan}
 * replaces the token's characters when drawn, and the chip is atomic: the caret never rests inside it and
 * deleting a part of it deletes all of it.
 *
 * <p>One instance serves many views and keeps the thumbnails it loaded. Spans are only touched when the tokens
 * or their images changed.
 */
final class ChatChips {
    /** Loads the thumbnail of an image (by the daemon's image id). */
    interface Thumbs {
        void load(@NonNull String imageId, @NonNull ChatClient.Callback<Bitmap> callback);
    }

    static final Pattern TOKEN = Pattern.compile("\\[Image #(\\d+)]");
    private static final String TOKEN_OPEN = "[Image #";
    /** The height of a chip, in line heights. */
    static final float HEIGHT = 1.4f;

    private final Context context;
    @Nullable private final Thumbs thumbs;
    private final Map<String, Bitmap> bitmaps = new HashMap<>();
    private final Map<String, Set<View>> loading = new HashMap<>();
    @Nullable private Drawable icon;

    ChatChips(@NonNull Context context, @Nullable Thumbs thumbs) {
        this.context = context;
        this.thumbs = thumbs;
    }

    /** The token of image number {@code n}. */
    @NonNull
    static String marker(int n) {
        return TOKEN_OPEN + n + "]";
    }

    static boolean hasToken(@Nullable CharSequence text) {
        if (text == null || text.length() < TOKEN_OPEN.length() + 2) return false;
        return android.text.TextUtils.indexOf(text, TOKEN_OPEN) >= 0;
    }

    /** One token of the text with the image it resolved to. */
    static final class ChipSpan extends ReplacementSpan {
        @NonNull final String marker;
        final int number;
        @Nullable final String imageId;
        private final ChatChips owner;
        /** Set by the last measure: what a tap is tested against. */
        float width;

        ChipSpan(@NonNull ChatChips owner, @NonNull String marker, int number, @Nullable String imageId) {
            this.owner = owner;
            this.marker = marker;
            this.number = number;
            this.imageId = imageId;
        }

        @Override
        public int getSize(@NonNull Paint paint, CharSequence text, int start, int end,
                           @Nullable Paint.FontMetricsInt fm) {
            Paint.FontMetricsInt own = paint.getFontMetricsInt();
            float lineHeight = own.descent - own.ascent;
            float h = lineHeight * HEIGHT;
            if (fm != null) {
                // The line grows to hold the chip
                int extra = (int) Math.ceil((h - lineHeight) / 2f);
                fm.ascent = own.ascent - extra;
                fm.top = Math.min(own.top, own.ascent - extra);
                fm.descent = own.descent + extra;
                fm.bottom = Math.max(own.bottom, own.descent + extra);
            }
            width = chipWidth(paint, h);
            return Math.round(width);
        }

        private float label(Paint paint) {
            Paint p = new Paint(paint);
            p.setTextSize(paint.getTextSize() * 0.85f);
            return p.measureText("Image " + number);
        }

        private float chipWidth(Paint paint, float h) {
            float margin = h * 0.06f;
            float pad = h * 0.12f;
            float side = h - 2 * pad;
            return margin * 2 + pad + side + pad + label(paint) + pad * 1.6f;
        }

        @Override
        public void draw(@NonNull Canvas canvas, CharSequence text, int start, int end, float x, int top, int y,
                         int bottom, @NonNull Paint paint) {
            Paint.FontMetricsInt own = paint.getFontMetricsInt();
            float lineHeight = own.descent - own.ascent;
            float h = lineHeight * HEIGHT;
            float cy = y + (own.ascent + own.descent) / 2f;
            float margin = h * 0.06f;
            float pad = h * 0.12f;
            float side = h - 2 * pad;
            int color = paint.getColor();
            RectF chip = new RectF(x + margin, cy - h / 2f, x + width - margin, cy + h / 2f);
            Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
            fill.setColor(ColorUtils.setAlphaComponent(color, 0x2E));
            canvas.drawRoundRect(chip, h * 0.32f, h * 0.32f, fill);

            RectF thumb = new RectF(chip.left + pad, cy - side / 2f, chip.left + pad + side, cy + side / 2f);
            float radius = side * 0.24f;
            Bitmap bitmap = imageId != null ? owner.bitmaps.get(imageId) : null;
            if (bitmap != null) {
                drawCropped(canvas, bitmap, thumb, radius);
            } else {
                Paint well = new Paint(Paint.ANTI_ALIAS_FLAG);
                well.setColor(ColorUtils.setAlphaComponent(color, imageId != null ? 0x22 : 0x38));
                canvas.drawRoundRect(thumb, radius, radius, well);
                Drawable icon = owner.icon();
                if (icon != null) {
                    int inset = Math.round(side * 0.16f);
                    icon.setBounds(Math.round(thumb.left) + inset, Math.round(thumb.top) + inset,
                        Math.round(thumb.right) - inset, Math.round(thumb.bottom) - inset);
                    icon.setTint(ColorUtils.setAlphaComponent(color, 0xDD));
                    icon.draw(canvas);
                }
            }

            Paint labelPaint = new Paint(paint);
            labelPaint.setTextSize(paint.getTextSize() * 0.85f);
            labelPaint.setColor(ColorUtils.setAlphaComponent(color, 0xE6));
            Paint.FontMetrics lm = labelPaint.getFontMetrics();
            canvas.drawText("Image " + number, thumb.right + pad,
                cy - (lm.ascent + lm.descent) / 2f, labelPaint);
        }

        private static void drawCropped(Canvas canvas, Bitmap bitmap, RectF dst, float radius) {
            int bw = bitmap.getWidth();
            int bh = bitmap.getHeight();
            int s = Math.min(bw, bh);
            Rect src = new Rect((bw - s) / 2, (bh - s) / 2, (bw - s) / 2 + s, (bh - s) / 2 + s);
            Path clip = new Path();
            clip.addRoundRect(dst, radius, radius, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clip);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            canvas.drawBitmap(bitmap, src, dst, p);
            canvas.restore();
        }
    }

    @Nullable
    private Drawable icon() {
        if (icon == null) {
            Drawable d = context.getDrawable(R.drawable.ui_ic_photo_library);
            if (d != null) icon = d.mutate();
        }
        return icon;
    }

    /**
     * Puts a chip over every {@code [Image #N]} token of {@code text}, resolved by {@code images}
     * (marker to image id). Does nothing, and returns false, when the chips already there are the right ones.
     * {@code host} is redrawn when a thumbnail arrives.
     */
    boolean apply(@NonNull Spannable text, @NonNull Map<String, String> images, @Nullable View host) {
        List<int[]> found = new ArrayList<>();
        List<String> markers = new ArrayList<>();
        if (hasToken(text)) {
            Matcher m = TOKEN.matcher(text);
            while (m.find()) {
                found.add(new int[] {m.start(), m.end(), parseNumber(m.group(1))});
                markers.add(m.group());
            }
        }
        ChipSpan[] existing = text.getSpans(0, text.length(), ChipSpan.class);
        if (existing.length == found.size()) {
            boolean same = true;
            for (ChipSpan span : existing) {
                int idx = indexOfStart(found, text.getSpanStart(span));
                if (idx < 0 || found.get(idx)[1] != text.getSpanEnd(span)
                    || !Objects.equals(span.imageId, images.get(markers.get(idx)))) {
                    same = false;
                    break;
                }
            }
            if (same) return false;
        }
        for (ChipSpan span : existing) text.removeSpan(span);
        for (int i = 0; i < found.size(); i++) {
            int[] f = found.get(i);
            String imageId = images.get(markers.get(i));
            text.setSpan(new ChipSpan(this, markers.get(i), f[2], imageId), f[0], f[1],
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (imageId != null) ensureLoaded(imageId, host);
        }
        if (host != null) host.invalidate();
        return true;
    }

    /** {@code text} with its chips, or {@code text} itself when it has no token. */
    @NonNull
    CharSequence render(@NonNull CharSequence text, @NonNull Map<String, String> images, @Nullable View host) {
        if (!hasToken(text)) return text;
        SpannableString spannable = new SpannableString(text);
        apply(spannable, images, host);
        return spannable;
    }

    private static int parseNumber(String digits) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int indexOfStart(List<int[]> found, int start) {
        for (int i = 0; i < found.size(); i++) {
            if (found.get(i)[0] == start) return i;
        }
        return -1;
    }

    private void ensureLoaded(@NonNull String imageId, @Nullable View host) {
        if (thumbs == null || bitmaps.containsKey(imageId)) return;
        Set<View> waiting = loading.get(imageId);
        if (waiting != null) {
            if (host != null) waiting.add(host);
            return;
        }
        waiting = new HashSet<>();
        if (host != null) waiting.add(host);
        loading.put(imageId, waiting);
        thumbs.load(imageId, new ChatClient.Callback<Bitmap>() {
            @Override
            public void onSuccess(Bitmap result) {
                bitmaps.put(imageId, result);
                Set<View> hosts = loading.remove(imageId);
                if (hosts != null) for (View v : hosts) v.invalidate();
            }

            @Override
            public void onError(@NonNull String message) {
                // Tried again the next time the chip is applied
                loading.remove(imageId);
            }
        });
    }

    /**
     * The thumbnail of {@code imageId}, known already (the phone's own copy of an image it just sent): the chip
     * draws it at once instead of fetching it from the host. Kept small; a chip is a few dozen pixels high.
     */
    boolean knows(@NonNull String imageId) {
        return bitmaps.containsKey(imageId);
    }

    void seed(@NonNull String imageId, @NonNull Bitmap bitmap) {
        int max = 160;
        Bitmap small = bitmap;
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        if (w > max || h > max) {
            float scale = (float) max / Math.max(w, h);
            small = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(w * scale)),
                Math.max(1, Math.round(h * scale)), true);
        }
        bitmaps.put(imageId, small);
    }

    /** The chip under a point of the view (view coordinates), or null. */
    @Nullable
    static ChipSpan chipAt(@NonNull TextView view, float x, float y) {
        CharSequence text = view.getText();
        if (!(text instanceof Spannable) || view.getLayout() == null) return null;
        Spannable sp = (Spannable) text;
        float xx = x - view.getTotalPaddingLeft() + view.getScrollX();
        float yy = y - view.getTotalPaddingTop() + view.getScrollY();
        android.text.Layout layout = view.getLayout();
        int line = layout.getLineForVertical(Math.round(yy));
        for (ChipSpan span : sp.getSpans(0, sp.length(), ChipSpan.class)) {
            int start = sp.getSpanStart(span);
            if (layout.getLineForOffset(start) != line) continue;
            float left = layout.getPrimaryHorizontal(start);
            if (xx >= left && xx <= left + span.width) return span;
        }
        return null;
    }

    /** A tap on a resolved chip of the view calls {@code onTap} with the image id; other touches are left alone. */
    void onTap(@NonNull TextView view, @NonNull Consumer<String> onTap) {
        final float slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
        final float[] down = new float[3];
        view.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = ev.getX();
                    down[1] = ev.getY();
                    down[2] = 1;
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(ev.getX() - down[0]) > slop || Math.abs(ev.getY() - down[1]) > slop) down[2] = 0;
                    return false;
                case MotionEvent.ACTION_UP:
                    if (down[2] == 0) return false;
                    ChipSpan span = chipAt((TextView) v, ev.getX(), ev.getY());
                    if (span == null || span.imageId == null) return false;
                    onTap.accept(span.imageId);
                    return true;
                default:
                    return false;
            }
        });
    }

    /**
     * Deletes the remains of a chip that lost a character: a chip is deleted whole. Returns whether it
     * deleted anything.
     */
    static boolean removeDamaged(@NonNull Editable text) {
        boolean changed = false;
        for (ChipSpan span : text.getSpans(0, text.length(), ChipSpan.class)) {
            int start = text.getSpanStart(span);
            int end = text.getSpanEnd(span);
            if (start < 0) continue;
            if (end - start == span.marker.length() && span.marker.contentEquals(text.subSequence(start, end))) {
                continue;
            }
            text.removeSpan(span);
            text.delete(start, Math.min(end, text.length()));
            changed = true;
        }
        return changed;
    }

    /**
     * The selection {@code [start, end]} moved out of the chips it falls into: a caret inside a chip goes to its
     * nearer edge, a range grows to hold the chips it cuts.
     */
    @NonNull
    static int[] snapSelection(@NonNull Spannable text, int start, int end) {
        int a = Math.min(start, end);
        int b = Math.max(start, end);
        boolean caret = a == b;
        for (ChipSpan span : text.getSpans(0, text.length(), ChipSpan.class)) {
            int s = text.getSpanStart(span);
            int e = text.getSpanEnd(span);
            if (caret) {
                if (a > s && a < e) {
                    int to = (a - s) * 2 < (e - s) ? s : e;
                    a = to;
                    b = to;
                }
            } else {
                if (a > s && a < e) a = s;
                if (b > s && b < e) b = e;
            }
        }
        return start <= end ? new int[] {a, b} : new int[] {b, a};
    }

    /** The composer's side of the chips: keeps them over the tokens as the text and the images change. */
    final class Composer {
        private final EditText input;
        private Map<String, String> images = new HashMap<>();
        private boolean busy;

        private Composer(@NonNull EditText input) {
            this.input = input;
            input.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }

                @Override
                public void afterTextChanged(Editable s) {
                    refresh(s);
                }
            });
        }

        /** The images the daemon resolved the chips of the pane's draft to, by marker. */
        void setImages(@NonNull Map<String, String> next) {
            if (next.equals(images)) return;
            images = new HashMap<>(next);
            refresh(input.getText());
        }

        private void refresh(Editable text) {
            if (busy) return;
            busy = true;
            try {
                removeDamaged(text);
                apply(text, images, input);
            } finally {
                busy = false;
            }
        }
    }

    /**
     * Makes the chips of {@code input}: spans over its tokens, tap on a resolved one calls {@code onTap}. Atomic
     * selection needs {@link #snapSelection} from the view's {@code onSelectionChanged}.
     */
    @NonNull
    Composer attach(@NonNull EditText input, @NonNull Consumer<String> onTap) {
        Composer composer = new Composer(input);
        onTap(input, onTap);
        return composer;
    }
}
