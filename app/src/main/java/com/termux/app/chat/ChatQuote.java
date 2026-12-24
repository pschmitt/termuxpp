package com.termux.app.chat;

import androidx.annotation.NonNull;

/** Quoting a message, or a part of it, in the composer: Markdown's {@code > } in front of every line. */
final class ChatQuote {
    /** A longer text is cut: the agent has its own message, the quote only says which part is meant. */
    static final int MOST_CHARS = 1200;

    private ChatQuote() { }

    /** {@code text} as a quote, without the empty lines around it; empty for a blank text. */
    @NonNull
    static String quote(@NonNull String text) {
        String body = text.replace("\r\n", "\n").replaceAll("^(?:[ \t]*\n)+", "").replaceAll("\\s+$", "");
        if (body.isEmpty()) return "";
        if (body.length() > MOST_CHARS) {
            int end = body.lastIndexOf('\n', MOST_CHARS);
            if (end < MOST_CHARS / 2) end = body.lastIndexOf(' ', MOST_CHARS);
            if (end < MOST_CHARS / 2) end = MOST_CHARS;
            if (Character.isHighSurrogate(body.charAt(end - 1))) end--;
            body = body.substring(0, end).replaceAll("\\s+$", "") + "\n…";
        }
        StringBuilder out = new StringBuilder();
        for (String line : body.split("\n", -1)) {
            if (out.length() > 0) out.append('\n');
            out.append(line.isEmpty() ? ">" : "> " + line);
        }
        return out.toString();
    }

    /** The composer's text with the quote of {@code text} after what is there, and an empty line to type on. */
    @NonNull
    static String into(@NonNull String draft, @NonNull String text) {
        String quoted = quote(text);
        if (quoted.isEmpty()) return draft;
        String before = draft.replaceAll("\\s+$", "");
        return (before.isEmpty() ? "" : before + "\n\n") + quoted + "\n\n";
    }
}
