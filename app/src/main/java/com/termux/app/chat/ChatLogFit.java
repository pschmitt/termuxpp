package com.termux.app.chat;

import android.graphics.Paint;
import android.graphics.Typeface;

import androidx.annotation.NonNull;

/**
 * How the lines of a log panel are set. They are as wide as the pane, so wrapping them again tears tables and trees
 * apart: rather a smaller size, down to a readable one. Wider ones wrap at the full size, but what is drawn with
 * lines keeps its rows and scrolls sideways. The same rule as {@code setting()} in tmux-harness's web page.
 *
 * <p>The widest line so far counts, so that the size does not change with every line.
 */
final class ChatLogFit {
    /** The smallest text a log is shrunk to, in sp. */
    static final float LEAST_SP = 9f;

    /** What the lines are measured at; their width goes with the size. */
    private static final float MEASURED_AT = 100f;

    static final class Setting {
        /** The text size, in the unit of what was asked for. */
        final float size;
        final boolean wrap;

        Setting(float size, boolean wrap) {
            this.size = size;
            this.wrap = wrap;
        }

        boolean same(@NonNull Setting other) {
            return size == other.size && wrap == other.wrap;
        }
    }

    private final Paint paint = new Paint();
    private float cell;
    private boolean mono;
    private float widest;
    private boolean drawn;

    ChatLogFit() {
        // As the rows are drawn: without them the width does not go with the size
        paint.setFlags(Paint.ANTI_ALIAS_FLAG | Paint.LINEAR_TEXT_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        paint.setTextSize(MEASURED_AT);
        setFace(Typeface.MONOSPACE);
    }

    /** Another font: every line has to be measured again. */
    void setFace(@NonNull Typeface face) {
        paint.setTypeface(face);
        cell = paint.measureText("0") / MEASURED_AT;
        mono = paint.measureText("i") == paint.measureText("W");
        reset();
    }

    /** Another log. */
    void reset() {
        widest = 0;
        drawn = false;
    }

    /** Takes a line of the log into account, escapes and all. */
    void measure(@NonNull String raw) {
        boolean plain = mono;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch >= 0x2500 && ch <= 0x257f) drawn = true;
            if (ch > 0x7e || ch == '\t') plain = false;
        }
        // Nearly every line is shorter than the widest, also with its escapes
        if (plain && raw.length() * cell <= widest) return;
        String text = ChatAnsi.strip(raw);
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) <= ' ') end--;
        // Signs of another font are not always as wide as a cell
        float width = plain ? end * cell : paint.measureText(text, 0, end) / MEASURED_AT;
        if (width > widest) widest = width;
    }

    /** For lines that have {@code room}, at {@code size} if they fit, and at least at {@code least}. */
    @NonNull
    Setting setting(float room, float size, float least) {
        return setting(widest, drawn, room, size, Math.min(size, least));
    }

    /** {@code width}: of the widest line at size 1. */
    @NonNull
    static Setting setting(float width, boolean drawn, float room, float size, float least) {
        // (Twentieths, so that a hair more or less changes nothing)
        float fits = width > 0 ? Math.min(size, (float) Math.floor(room / width * 20) / 20) : size;
        if (fits >= least) return new Setting(fits, false);
        return drawn ? new Setting(least, false) : new Setting(size, true);
    }
}
