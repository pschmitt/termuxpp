package com.termux.app.chat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import android.util.LruCache;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.scilab.forge.jlatexmath.TeXIcon;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ru.noties.jlatexmath.JLatexMathAndroid;
import ru.noties.jlatexmath.JLatexMathDrawable;

/**
 * Formulas in an agent's prose: finds the LaTeX in the Markdown and draws it. A formula is drawn once, off the UI
 * thread, and kept; until then, and when the library cannot read it, its source stands there as text. The source
 * is also the text under a drawn formula, so that copying and searching work.
 */
final class ChatMath {
    private ChatMath() { }

    /** A longer "formula" is a text with two dollar signs. */
    static final int MOST_CHARS = 2000;
    private static final int MOST_PER_TEXT = 300;
    private static final int MOST_PIXELS = 6_000_000;
    /** Commands that define others, or reach out of the formula: not from an agent's answer. */
    private static final Pattern REFUSED = Pattern.compile(
        "\\\\(?:(?:re)?new(?:command|environment)|def|gdef|edef|let|includegraphics|input|include|usepackage|"
            + "DeclareMathSizes|loop|write|special|url|href|java\\w*)(?![A-Za-z])");

    /** A drawn formula; {@link #depth} is how far it reaches below the line of the text. */
    static final class Picture {
        @NonNull final Bitmap bitmap;
        final int depth;

        Picture(@NonNull Bitmap bitmap, int depth) {
            this.bitmap = bitmap;
            this.depth = depth;
        }
    }

    interface Callback {
        /** On the UI thread; null when the formula cannot be drawn. */
        void onDrawn(@Nullable Picture picture);
    }

    // ---- finding formulas

    /** Marks a formula while Markdown is parsed: noncharacters, which no text has, around its number. */
    private static final char OPEN = '\uFDD0';
    private static final char CLOSE = '\uFDD1';
    private static final char FIRST = '\uE000';

    /** The Markdown with a mark in place of each formula, and the formulas. */
    static final class Extracted {
        @NonNull final String markdown;
        /** Each formula as it was written, with its delimiters. */
        @NonNull final List<String> sources;

        Extracted(@NonNull String markdown, @NonNull List<String> sources) {
            this.markdown = markdown;
            this.sources = sources;
        }
    }

    /**
     * Takes the inline formulas out of {@code markdown}: {@code \(…\)}, {@code \[…\]}, {@code $$…$$} and
     * {@code $…$}. The last one only where it reads like a formula, because prices, shell variables and regular
     * expressions have dollar signs too. What is in inline code or in a fence stays.
     */
    @NonNull
    static Extracted extract(@NonNull String markdown) {
        List<String> sources = new ArrayList<>();
        if (markdown.indexOf('$') < 0 && !markdown.contains("\\(") && !markdown.contains("\\[")
            || markdown.indexOf(OPEN) >= 0) {
            return new Extracted(markdown, sources);
        }
        StringBuilder out = new StringBuilder(markdown.length());
        int i = 0;
        int n = markdown.length();
        while (i < n) {
            char c = markdown.charAt(i);
            if (c == '`') {
                int run = i;
                while (run < n && markdown.charAt(run) == '`') run++;
                int end = closingRun(markdown, run, run - i);
                int to = end < 0 ? run : end;
                out.append(markdown, i, to);
                i = to;
                continue;
            }
            int end = sources.size() < MOST_PER_TEXT ? formulaEnd(markdown, i) : -1;
            if (end > 0) {
                out.append(OPEN).append((char) (FIRST + sources.size())).append(CLOSE);
                sources.add(markdown.substring(i, end));
                i = end;
                continue;
            }
            out.append(c);
            i++;
            // An escaped character opens nothing
            if (c == '\\' && i < n) out.append(markdown.charAt(i++));
        }
        return new Extracted(sources.isEmpty() ? markdown : out.toString(), sources);
    }

    /** Where the run of exactly {@code length} backticks that closes a code span ends; -1 without one. */
    private static int closingRun(@NonNull String s, int from, int length) {
        int i = from;
        while (i < s.length()) {
            if (s.charAt(i) != '`') {
                i++;
                continue;
            }
            int run = i;
            while (run < s.length() && s.charAt(run) == '`') run++;
            if (run - i == length) return run;
            i = run;
        }
        return -1;
    }

    /** The end of the formula that begins at {@code i}, or -1 when none does. */
    private static int formulaEnd(@NonNull String s, int i) {
        if (s.startsWith("\\(", i)) return closedBy(s, i, 2, "\\)");
        if (s.startsWith("\\[", i)) return closedBy(s, i, 2, "\\]");
        if (s.charAt(i) != '$') return -1;
        if (s.startsWith("$$", i)) return closedBy(s, i, 2, "$$");
        if (i > 0 && (Character.isLetterOrDigit(s.charAt(i - 1)) || s.charAt(i - 1) == '$')) return -1;
        if (i + 1 >= s.length() || Character.isWhitespace(s.charAt(i + 1))) return -1;
        for (int end = i + 1; end < s.length() && end - i <= MOST_CHARS; end++) {
            char c = s.charAt(end);
            if (c == '\n' || c == '`') return -1;
            if (c == '\\') {
                end++;
                continue;
            }
            if (c != '$') continue;
            boolean closes = !Character.isWhitespace(s.charAt(end - 1))
                && (end + 1 >= s.length() || !Character.isLetterOrDigit(s.charAt(end + 1)) && s.charAt(end + 1) != '$');
            return closes && looksLikeMath(s.substring(i + 1, end)) ? end + 1 : -1;
        }
        return -1;
    }

    private static int closedBy(@NonNull String s, int start, int skip, @NonNull String close) {
        int end = s.indexOf(close, start + skip);
        if (end < 0 || end - start > MOST_CHARS) return -1;
        String body = s.substring(start + skip, end);
        // A formula does not go over an empty line, and has something in it
        if (body.trim().isEmpty() || body.contains("\n\n") || body.indexOf('`') >= 0) return -1;
        if (s.charAt(start) == '\\' && onlyWords(body)) return -1;
        return end + close.length();
    }

    private static final Pattern WORDS = Pattern.compile("[A-Za-z .,;:!?'\n-]*[A-Za-z]{3}[A-Za-z .,;:!?'\n-]*");

    /** Text in escaped brackets, such as {@code \[WIP\]}. */
    static boolean onlyWords(@NonNull String body) {
        return WORDS.matcher(body).matches();
    }

    private static final Pattern SHORT_NAME = Pattern.compile("[A-Za-z]'?|-?[0-9]+(?:[.,][0-9]+)?");
    private static final Pattern VARIABLE = Pattern.compile("[A-Z][A-Z0-9_]{2,}.*|\\{.*|[A-Za-z_]{4,}/.*");

    /** Whether the text between two dollar signs is a formula: a variable, a number, or something with an operator. */
    static boolean looksLikeMath(@NonNull String body) {
        String t = body.trim();
        if (SHORT_NAME.matcher(t).matches()) return true;
        // $HOME/bin:$, ${x}…
        if (VARIABLE.matcher(t).matches()) return false;
        for (int i = 0; i < t.length(); i++) {
            if ("\\^_=<>+*|≤≥≠≈∈".indexOf(t.charAt(i)) >= 0) return true;
        }
        return t.matches("[A-Za-z]\\(.{1,40}\\)|[A-Za-z0-9]{1,3}\\s?[-/]\\s?[A-Za-z0-9]{1,3}|[0-9]*[a-z]");
    }

    /** The LaTeX of a formula as it was written: without its delimiters. */
    @NonNull
    static String body(@NonNull String source) {
        String s = source.trim();
        String[][] marks = {{"$$", "$$"}, {"\\[", "\\]"}, {"\\(", "\\)"}, {"$", "$"}};
        for (String[] m : marks) {
            if (s.length() >= m[0].length() + m[1].length() && s.startsWith(m[0]) && s.endsWith(m[1])) {
                return s.substring(m[0].length(), s.length() - m[1].length()).trim();
            }
        }
        return s;
    }

    // ---- formulas in a text

    /** Where a formula is in a text, until and after it is drawn. */
    private static final class Place {
        @NonNull final String source;

        Place(@NonNull String source) {
            this.source = source;
        }
    }

    /** Puts the sources of {@code formulas} back in place of their marks. */
    @NonNull
    static Spanned restore(@NonNull Spanned parsed, @NonNull List<String> formulas) {
        if (formulas.isEmpty()) return parsed;
        SpannableStringBuilder sb = new SpannableStringBuilder(parsed);
        for (int i = sb.length() - 3; i >= 0; i--) {
            if (sb.charAt(i) != OPEN || sb.charAt(i + 2) != CLOSE) continue;
            int index = sb.charAt(i + 1) - FIRST;
            if (index < 0 || index >= formulas.size()) continue;
            String source = formulas.get(index);
            // A line break would end the span's paragraph
            String shown = source.replace('\n', ' ');
            sb.replace(i, i + 3, shown);
            sb.setSpan(new Place(source), i, i + shown.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sb;
    }

    /** Draws the formulas {@link #restore} left in {@code view}'s text: at once when they are known, else later. */
    static void draw(@NonNull TextView view, int color) {
        if (!(view.getText() instanceof Spannable)) return;
        Spannable text = (Spannable) view.getText();
        int widest = Math.max(1, view.getResources().getDisplayMetrics().widthPixels
            - Math.round(48 * view.getResources().getDisplayMetrics().density));
        for (Place place : text.getSpans(0, text.length(), Place.class)) {
            render(view.getContext(), body(place.source), false, view.getTextSize(), color, picture -> {
                // The view may show another text by now
                if (picture == null || !(view.getText() instanceof Spannable)) return;
                Spannable now = (Spannable) view.getText();
                int start = now.getSpanStart(place);
                int end = now.getSpanEnd(place);
                if (start < 0 || end <= start) return;
                now.setSpan(new PictureSpan(picture, widest), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            });
        }
    }

    /** A formula in a line of text, on its baseline; one that is wider than the screen is drawn smaller. */
    static final class PictureSpan extends ReplacementSpan {
        private final Picture picture;
        private final float scale;
        private final Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF at = new RectF();

        PictureSpan(@NonNull Picture picture, int widest) {
            this.picture = picture;
            this.scale = Math.min(1f, widest / (float) picture.bitmap.getWidth());
        }

        @Override
        public int getSize(@NonNull Paint paint, CharSequence text, int start, int end,
                           @Nullable Paint.FontMetricsInt fm) {
            if (fm != null) {
                int below = Math.round(picture.depth * scale);
                int above = Math.round(picture.bitmap.getHeight() * scale) - below;
                fm.ascent = Math.min(fm.ascent, -above);
                fm.top = Math.min(fm.top, -above);
                fm.descent = Math.max(fm.descent, below);
                fm.bottom = Math.max(fm.bottom, below);
            }
            return Math.round(picture.bitmap.getWidth() * scale);
        }

        @Override
        public void draw(@NonNull Canvas canvas, CharSequence text, int start, int end, float x, int top, int y,
                         int bottom, @NonNull Paint paint) {
            float height = picture.bitmap.getHeight() * scale;
            float under = y + picture.depth * scale;
            at.set(x, under - height, x + picture.bitmap.getWidth() * scale, under);
            canvas.drawBitmap(picture.bitmap, null, at, smooth);
        }
    }

    // ---- drawing

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(null, r, "chat-math", 1 << 20);
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY + 1);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** What cannot be drawn is remembered as well: a long conversation is bound many times. */
    private static final Object FAILED = new Object();
    private static final LruCache<String, Object> CACHE = new LruCache<String, Object>(6 * 1024) {
        @Override
        protected int sizeOf(@NonNull String key, @NonNull Object value) {
            return value instanceof Picture ? 1 + ((Picture) value).bitmap.getByteCount() / 1024 : 1;
        }
    };
    /** Who waits for a formula that is being drawn. UI thread only. */
    private static final Map<String, List<Callback>> WAITING = new HashMap<>();

    /** Draws {@code latex}; {@code callback} runs before this returns when it was drawn before. UI thread. */
    static void render(@NonNull Context context, @NonNull String latex, boolean display, float textSizePx, int color,
                       @NonNull Callback callback) {
        String key = (display ? "D" : "I") + Math.round(textSizePx) + ":" + color + ":" + latex;
        Object known = CACHE.get(key);
        if (known != null) {
            callback.onDrawn(known instanceof Picture ? (Picture) known : null);
            return;
        }
        List<Callback> waiting = WAITING.get(key);
        if (waiting != null) {
            waiting.add(callback);
            return;
        }
        waiting = new ArrayList<>();
        waiting.add(callback);
        WAITING.put(key, waiting);
        Context app = context.getApplicationContext();
        WORKER.execute(() -> {
            Picture picture = drawNow(app, latex, display, textSizePx, color);
            CACHE.put(key, picture != null ? picture : FAILED);
            MAIN.post(() -> {
                List<Callback> all = WAITING.remove(key);
                if (all != null) for (Callback c : all) c.onDrawn(picture);
            });
        });
    }

    /** The formula as a picture, or null when it cannot be drawn. Slow. */
    @Nullable
    static synchronized Picture drawNow(@NonNull Context context, @NonNull String latex, boolean display,
                                        float textSizePx, int color) {
        Matcher refused = REFUSED.matcher(latex);
        if (latex.isEmpty() || latex.length() > MOST_CHARS || refused.find()) return null;
        try {
            JLatexMathAndroid.init(context);
            JLatexMathDrawable drawable = JLatexMathDrawable.builder(display ? latex : "\\textstyle{" + latex + "}")
                .textSize(textSizePx).color(color).build();
            TeXIcon icon = drawable.icon();
            int width = drawable.getIntrinsicWidth();
            int height = drawable.getIntrinsicHeight();
            if (width <= 0 || height <= 0 || (long) width * height > MOST_PIXELS) return null;
            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            drawable.setBounds(0, 0, width, height);
            drawable.draw(new Canvas(bitmap));
            return new Picture(bitmap, Math.max(0, Math.min(height, icon.getIconDepth())));
        } catch (Exception | StackOverflowError | OutOfMemoryError | LinkageError e) {
            // Not LaTeX that the library knows, or a class or method that this Android lacks: the source stays
            return null;
        }
    }
}
