package com.termux.app.chat;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;

import androidx.annotation.NonNull;

/**
 * Turns a line with ANSI SGR escapes into coloured spans: 16, 256 and truecolor foregrounds and bold. Background,
 * underline, reverse and every other escape sequence are dropped, so none of them reaches the text.
 */
final class ChatAnsi {
    private ChatAnsi() { }

    private static final int[] DARK = {
        0xFF6B7280, 0xFFF7768E, 0xFF9ECE6A, 0xFFE0AF68, 0xFF7AA2F7, 0xFFBB9AF7, 0xFF7DCFFF, 0xFFC0CAF5,
        0xFF9AA5B8, 0xFFFF8FA3, 0xFFB5E08A, 0xFFF0C987, 0xFF9DBBFF, 0xFFD0B3FF, 0xFFA0DEFF, 0xFFFFFFFF};
    private static final int[] LIGHT = {
        0xFF3B3F4A, 0xFFC4262E, 0xFF2E7D32, 0xFF8A5A00, 0xFF1F5FBF, 0xFF7B3FB4, 0xFF0E7490, 0xFF6B6B78,
        0xFF5A5F6C, 0xFFD8434B, 0xFF3F8F43, 0xFFA06A00, 0xFF3A78D6, 0xFF9455CE, 0xFF1D8CAA, 0xFF1A1A22};

    /** The 16 colours, for a dark or a light chat surface. */
    static int ansi16(int index, boolean dark) {
        return (dark ? DARK : LIGHT)[index & 15];
    }

    /** The colour of xterm's 256-colour index. */
    static int ansi256(int n, boolean dark) {
        if (n < 16) return ansi16(n, dark);
        if (n >= 232) {
            int v = 8 + (n - 232) * 10;
            return 0xFF000000 | (v << 16) | (v << 8) | v;
        }
        int c = n - 16;
        int r = c / 36, g = (c / 6) % 6, b = c % 6;
        return 0xFF000000 | (level(r) << 16) | (level(g) << 8) | level(b);
    }

    private static int level(int v) {
        return v == 0 ? 0 : 55 + 40 * v;
    }

    /** The plain text of {@code raw}: escapes and control characters gone, tabs expanded. */
    @NonNull
    static String strip(@NonNull String raw) {
        return render(raw, true, 0).toString();
    }

    /** {@code raw} as spans: {@link ForegroundColorSpan} per coloured run and a bold {@link StyleSpan}. */
    @NonNull
    static SpannableStringBuilder render(@NonNull String raw, boolean dark, int defaultFg) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        int fg = 0;
        boolean bold = false;
        int runStart = 0;
        int n = raw.length();
        int i = 0;
        while (i < n) {
            char ch = raw.charAt(i);
            if (ch == 0x1b) {
                int[] state = {fg, bold ? 1 : 0};
                int next = escape(raw, i, dark, state);
                if (state[0] != fg || (state[1] == 1) != bold) {
                    close(out, runStart, fg, bold);
                    runStart = out.length();
                    fg = state[0];
                    bold = state[1] == 1;
                }
                i = next;
            } else if (ch == '\t') {
                do { out.append(' '); } while (out.length() % 8 != 0);
                i++;
            } else if (ch < 0x20 || ch == 0x7f) {
                i++;
            } else {
                out.append(ch);
                i++;
            }
        }
        close(out, runStart, fg, bold);
        return out;
    }

    private static void close(SpannableStringBuilder out, int start, int fg, boolean bold) {
        int end = out.length();
        if (end <= start) return;
        if (fg != 0) out.setSpan(new ForegroundColorSpan(fg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (bold) out.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** Handles the escape at {@code i}; updates {@code state} ({fg, bold}) for SGR; returns the next index. */
    private static int escape(String s, int i, boolean dark, int[] state) {
        int n = s.length();
        if (i + 1 >= n) return n;
        char kind = s.charAt(i + 1);
        if (kind == '[') {
            int j = i + 2;
            while (j < n) {
                char c = s.charAt(j);
                if (c >= 0x40 && c <= 0x7e) break;
                j++;
            }
            if (j >= n) return n;
            if (s.charAt(j) == 'm') sgr(s.substring(i + 2, j), dark, state);
            return j + 1;
        }
        if (kind == ']') {
            int j = i + 2;
            while (j < n) {
                char c = s.charAt(j);
                if (c == 0x07) return j + 1;
                if (c == 0x1b && j + 1 < n && s.charAt(j + 1) == '\\') return j + 2;
                j++;
            }
            return n;
        }
        return i + 2;
    }

    private static void sgr(String params, boolean dark, int[] state) {
        String[] parts = params.isEmpty() ? new String[] {"0"} : params.split("[;:]", -1);
        for (int k = 0; k < parts.length; k++) {
            int p = parse(parts[k]);
            if (p == 0) {
                state[0] = 0;
                state[1] = 0;
            } else if (p == 1) {
                state[1] = 1;
            } else if (p == 22) {
                state[1] = 0;
            } else if (p >= 30 && p <= 37) {
                state[0] = ansi16(p - 30, dark);
            } else if (p >= 90 && p <= 97) {
                state[0] = ansi16(p - 90 + 8, dark);
            } else if (p == 39) {
                state[0] = 0;
            } else if (p == 38) {
                int mode = k + 1 < parts.length ? parse(parts[k + 1]) : -1;
                if (mode == 5 && k + 2 < parts.length) {
                    state[0] = ansi256(clamp(parse(parts[k + 2])), dark);
                    k += 2;
                } else if (mode == 2 && k + 4 < parts.length) {
                    state[0] = 0xFF000000 | (clamp(parse(parts[k + 2])) << 16) | (clamp(parse(parts[k + 3])) << 8)
                        | clamp(parse(parts[k + 4]));
                    k += 4;
                } else {
                    return;
                }
            } else if (p == 48 || p == 58) {
                // A background or underline colour: skip its arguments
                int mode = k + 1 < parts.length ? parse(parts[k + 1]) : -1;
                k += mode == 5 ? 2 : mode == 2 ? 4 : 0;
            }
        }
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(255, v));
    }

    private static int parse(String s) {
        if (s.isEmpty()) return 0;
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
