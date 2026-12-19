package com.termux.app.chat;

import android.graphics.Color;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.text.PrecomputedTextCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The text of a file preview: syntax highlighting runs from the daemon, the line a link points at, and the
 * spans that put both on the text. The code text itself is always exactly the file's text; line numbers are
 * drawn separately by {@link ChatCodeView}.
 */
final class ChatCode {
    static final int FLAG_BOLD = 1;
    static final int FLAG_ITALIC = 2;
    static final int FLAG_UNDERLINE = 4;

    /** A run without a colour of its own uses the theme's foreground. */
    static final int NO_COLOR = 0;

    private ChatCode() { }

    /** A styled piece of one line. {@code color} is {@link #NO_COLOR} or an opaque ARGB value. */
    static final class Run {
        @NonNull final String text;
        final int color;
        final int flags;

        Run(@NonNull String text, int color, int flags) {
            this.text = text;
            this.color = color;
            this.flags = flags;
        }
    }

    /** The {@code highlight} object of a file preview. */
    static final class Highlight {
        @NonNull final String language;
        final int background;
        final int foreground;
        /** One array of runs per line of {@code content.split("\n", -1)}. */
        @NonNull final Run[][] lines;

        Highlight(@NonNull String language, int background, int foreground, @NonNull Run[][] lines) {
            this.language = language;
            this.background = background;
            this.foreground = foreground;
            this.lines = lines;
        }

        /** Parses the daemon's JSON; null when it is not usable. */
        @Nullable
        static Highlight parse(@Nullable JSONObject obj) {
            if (obj == null) return null;
            try {
                JSONArray jl = obj.getJSONArray("lines");
                Run[][] lines = new Run[jl.length()][];
                for (int i = 0; i < lines.length; i++) {
                    JSONArray jr = jl.getJSONArray(i);
                    Run[] runs = new Run[jr.length()];
                    for (int j = 0; j < runs.length; j++) {
                        JSONArray r = jr.getJSONArray(j);
                        int color = r.length() > 1 && !r.isNull(1) ? parseColor(r.getString(1)) : NO_COLOR;
                        int flags = r.length() > 2 ? r.getInt(2) : 0;
                        runs[j] = new Run(r.getString(0), color, flags);
                    }
                    lines[i] = runs;
                }
                int fg = parseColor(obj.getString("foreground"));
                int bg = parseColor(obj.getString("background"));
                if (fg == NO_COLOR || bg == NO_COLOR) return null;
                return new Highlight(obj.optString("language", ""), bg, fg, lines);
            } catch (Exception e) {
                return null;
            }
        }
    }

    /** {@code #rrggbb} as opaque ARGB, or {@link #NO_COLOR}. */
    static int parseColor(@Nullable String hex) {
        if (hex == null || hex.length() != 7 || hex.charAt(0) != '#') return NO_COLOR;
        try {
            return Color.parseColor(hex);
        } catch (IllegalArgumentException e) {
            return NO_COLOR;
        }
    }

    private static final Pattern FRAGMENT = Pattern.compile("#L(\\d+)(?:-L?(\\d+))?$");
    private static final Pattern SUFFIX = Pattern.compile(":(\\d+)(?:-(\\d+))?(?::\\d+)?$");

    /**
     * The lines a link points at: {@code path:N}, {@code path:N-M}, {@code path:N:COL}, {@code path#LN} and
     * {@code path#LN-LM}. Returns {@code {start, end}} (1-based, {@code start <= end}) or {@code {0, 0}}.
     */
    @NonNull
    static int[] parseTarget(@NonNull String raw) {
        String s = raw.trim();
        Matcher m = FRAGMENT.matcher(s);
        if (!m.find()) m = SUFFIX.matcher(s);
        if (!m.find(0)) return new int[] {0, 0};
        try {
            int start = Integer.parseInt(m.group(1));
            int end = m.group(2) != null ? Integer.parseInt(m.group(2)) : start;
            if (start < 1) return new int[] {0, 0};
            return new int[] {start, Math.max(start, end)};
        } catch (NumberFormatException e) {
            return new int[] {0, 0};
        }
    }

    /** The span-decorated code text and where each of its lines starts. */
    static final class Built {
        @NonNull final SpannableStringBuilder text;
        /** Offset of each line, as in {@code content.split("\n", -1)}. */
        @NonNull final int[] lineStarts;
        /** The text measured off the main thread by {@link #precompute}, or null. */
        @Nullable PrecomputedTextCompat precomputed;

        Built(@NonNull SpannableStringBuilder text, @NonNull int[] lineStarts) {
            this.text = text;
            this.lineStarts = lineStarts;
        }

        /**
         * Measures the text now, on the calling (background) thread, so that setting it on the TextView
         * does not have to. {@code params} come from {@link ChatCodeView#textParams()}; text that cannot
         * be precomputed is left to the TextView.
         */
        void precompute(@NonNull PrecomputedTextCompat.Params params) {
            try {
                precomputed = PrecomputedTextCompat.create(text, params);
            } catch (RuntimeException e) {
                precomputed = null;
            }
        }
    }

    /**
     * Builds the code text. Meant for a background thread: a large file takes a while. The text equals
     * {@code content} exactly; {@code highlight} is dropped when its lines do not reproduce {@code content}.
     * Adjacent runs of one style become one span, and the theme's foreground gets no span at all. The lines a
     * link points at are not part of the text: {@link ChatCodeView} draws that tint, so that changing it never
     * touches the layout.
     */
    @NonNull
    static Built build(@NonNull String content, @Nullable Highlight highlight) {
        int[] starts = lineStarts(content);
        SpannableStringBuilder sb = new SpannableStringBuilder();
        if (highlight != null && highlight.lines.length == starts.length) {
            for (int i = 0; i < highlight.lines.length; i++) {
                if (i > 0) sb.append('\n');
                int spanFrom = -1;
                int spanColor = NO_COLOR;
                int spanFlags = 0;
                for (Run run : highlight.lines[i]) {
                    if (run.text.isEmpty()) continue;
                    int from = sb.length();
                    sb.append(run.text);
                    int color = run.color == highlight.foreground ? NO_COLOR : run.color;
                    if (spanFrom >= 0 && color == spanColor && run.flags == spanFlags) continue;
                    if (spanFrom >= 0) style(sb, spanFrom, from, spanColor, spanFlags);
                    spanFrom = from;
                    spanColor = color;
                    spanFlags = run.flags;
                }
                if (spanFrom >= 0) style(sb, spanFrom, sb.length(), spanColor, spanFlags);
            }
            if (!sb.toString().equals(content)) {
                sb = new SpannableStringBuilder(content);
            }
        } else {
            sb.append(content);
        }
        return new Built(sb, starts);
    }

    private static void style(SpannableStringBuilder sb, int from, int to, int color, int flags) {
        if (to <= from) return;
        if (color != NO_COLOR) {
            sb.setSpan(new ForegroundColorSpan(color), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        boolean bold = (flags & FLAG_BOLD) != 0;
        boolean italic = (flags & FLAG_ITALIC) != 0;
        if (bold || italic) {
            int style = bold && italic ? Typeface.BOLD_ITALIC : bold ? Typeface.BOLD : Typeface.ITALIC;
            sb.setSpan(new StyleSpan(style), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if ((flags & FLAG_UNDERLINE) != 0) {
            sb.setSpan(new UnderlineSpan(), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    /** The offset of every line of {@code content.split("\n", -1)}. */
    @NonNull
    static int[] lineStarts(@NonNull String content) {
        int n = 1;
        for (int i = 0; i < content.length(); i++) if (content.charAt(i) == '\n') n++;
        int[] starts = new int[n];
        int k = 1;
        for (int i = 0; i < content.length(); i++) {
            if (content.charAt(i) == '\n') starts[k++] = i + 1;
        }
        return starts;
    }
}
