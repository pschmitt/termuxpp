package com.termux.terminal;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A desktop notification that a program in the terminal asked for, with OSC 99 (kitty's desktop notification
 * protocol, https://sw.kovidgoyal.net/kitty/desktop-notifications/), OSC 9 (iTerm2) or OSC 777 (rxvt-unicode's
 * {@code notify}). Also a request to close an earlier OSC 99 notification ({@link #close}).
 */
public final class TerminalNotification {

    public static final int URGENCY_LOW = 0;
    public static final int URGENCY_NORMAL = 1;
    public static final int URGENCY_CRITICAL = 2;

    public static final String OCCASION_ALWAYS = "always";
    public static final String OCCASION_UNFOCUSED = "unfocused";
    public static final String OCCASION_INVISIBLE = "invisible";

    /** Most characters kept of a title, and of a body. */
    static final int MAX_TITLE = 256;
    static final int MAX_BODY = 4096;
    /** Most buttons kept, as many as an Android notification shows. */
    static final int MAX_BUTTONS = 3;

    /** The OSC 99 {@code i} key, or null for an unidentified notification, which never replaces another. */
    @Nullable public final String id;
    @NonNull public final String title;
    @NonNull public final String body;
    /** One of the {@code URGENCY_*} values. */
    public final int urgency;
    /** Milliseconds after which the notification closes, 0 for never, -1 for the platform's default. */
    public final long expireMs;
    /** The OSC 99 {@code f} key: the name of the application that sent it, or null. */
    @Nullable public final String appName;
    @NonNull public final List<String> buttons;
    /** Whether activating the notification or a button is reported back to the program ({@code a=report}). */
    public final boolean report;
    /** Whether activating the notification shows its terminal ({@code a=focus}, the default). */
    public final boolean focus;
    /** Whether the program asked to hear when the notification closes ({@code c=1}). */
    public final boolean closeReport;
    /** One of the {@code OCCASION_*} values. */
    @NonNull public final String occasion;
    /** True for a request to close the notification {@link #id}: then no other field matters. */
    public final boolean close;

    TerminalNotification(@Nullable String id, @NonNull String title, @NonNull String body, int urgency,
                         long expireMs, @Nullable String appName, @NonNull List<String> buttons, boolean report,
                         boolean focus, boolean closeReport, @NonNull String occasion, boolean close) {
        this.id = id;
        this.title = title;
        this.body = body;
        this.urgency = urgency;
        this.expireMs = expireMs;
        this.appName = appName;
        this.buttons = Collections.unmodifiableList(buttons);
        this.report = report;
        this.focus = focus;
        this.closeReport = closeReport;
        this.occasion = occasion;
        this.close = close;
    }

    /** A plain notification with only text, as OSC 9 and OSC 777 send. */
    @NonNull
    static TerminalNotification simple(@NonNull String title, @NonNull String body) {
        return new TerminalNotification(null, limit(title, MAX_TITLE), limit(body, MAX_BODY), URGENCY_NORMAL, -1,
            null, new ArrayList<>(), false, true, false, OCCASION_ALWAYS, false);
    }

    /**
     * The notification of an OSC 9 sequence's text, or null when it is one of ConEmu's numeric sub-commands
     * ({@code 9;4;...} progress and the like), which are not notifications.
     */
    @Nullable
    static TerminalNotification fromOsc9(@NonNull String text) {
        int semicolon = text.indexOf(';');
        if (semicolon > 0) {
            String first = text.substring(0, semicolon);
            if (first.matches("[0-9]{1,2}")) {
                int command = Integer.parseInt(first);
                if (command >= 1 && command <= 12) return null;
            }
        }
        String clean = stripControls(text);
        if (clean.isEmpty()) return null;
        return simple(clean, "");
    }

    /** The notification of an OSC 777 sequence's text ({@code notify;TITLE;BODY}), or null for anything else. */
    @Nullable
    static TerminalNotification fromOsc777(@NonNull String text) {
        if (!text.startsWith("notify;")) return null;
        String rest = text.substring("notify;".length());
        int semicolon = rest.indexOf(';');
        String title = stripControls(semicolon < 0 ? rest : rest.substring(0, semicolon));
        String body = semicolon < 0 ? "" : stripControls(rest.substring(semicolon + 1));
        if (title.isEmpty() && body.isEmpty()) return null;
        return simple(title.isEmpty() ? body : title, title.isEmpty() ? "" : body);
    }

    /**
     * Assembles OSC 99 notifications from their chunks: the metadata and title, buttons and body may come in
     * separate sequences with {@code d=0} until the last. One per terminal.
     */
    static final class Assembler {
        /** Most notifications being assembled at once; the oldest is dropped beyond it. */
        static final int MAX_PENDING = 16;
        /** The key of the unidentified notification being assembled, which an id cannot collide with. */
        private static final String UNIDENTIFIED = ":";

        private final Map<String, Builder> pending = new LinkedHashMap<>();

        /** The answer to an OSC 99 {@code p=?} query, without the OSC framing: what this terminal supports. */
        static String queryResponse(@Nullable String id) {
            return "i=" + (id == null ? "0" : id) + ":p=?;a=focus,report:c=1:o=always,unfocused,invisible"
                + ":p=title,body,buttons,close,?:u=0,1,2:w=1";
        }

        /**
         * Take the text of an OSC 99 sequence (after {@code 99;}). Returns a completed notification or close
         * request, or null when more chunks are to come or the sequence is not one that shows anything.
         *
         * @param query Receives the id of a {@code p=?} query ({@code ""} for none), to be answered with
         *              {@link #queryResponse}; may be null.
         */
        @Nullable
        TerminalNotification feed(@NonNull String text, @Nullable String[] query) {
            int semicolon = text.indexOf(';');
            String metadata = semicolon < 0 ? text : text.substring(0, semicolon);
            String payload = semicolon < 0 ? "" : text.substring(semicolon + 1);

            Map<String, String> keys = new LinkedHashMap<>();
            for (String pair : metadata.split(":")) {
                int equals = pair.indexOf('=');
                if (equals > 0) keys.put(pair.substring(0, equals), pair.substring(equals + 1));
            }
            String id = keys.get("i");
            if (id != null && (id.isEmpty() || !id.matches("[a-zA-Z0-9_+.-]+") || id.length() > 128)) id = null;
            String type = keys.containsKey("p") ? keys.get("p") : "title";

            switch (type) {
                case "?":
                    if (query != null) query[0] = id == null ? "" : id;
                    return null;
                case "close":
                    if (id == null) return null;
                    pending.remove(id);
                    return new TerminalNotification(id, "", "", URGENCY_NORMAL, -1, null, new ArrayList<>(),
                        false, false, false, OCCASION_ALWAYS, true);
                case "title":
                case "body":
                case "buttons":
                    break;
                default:
                    // alive, icon and future payload types: nothing to show.
                    return null;
            }

            String key = id == null ? UNIDENTIFIED : id;
            Builder builder = pending.remove(key);
            if (builder == null) {
                builder = new Builder(id);
                while (pending.size() >= MAX_PENDING) {
                    Iterator<String> oldest = pending.keySet().iterator();
                    oldest.next();
                    oldest.remove();
                }
            }
            builder.apply(keys);

            String content = "1".equals(keys.get("e")) ? decodeBase64(payload) : payload;
            if (content == null) content = "";
            content = stripControls(content);
            switch (type) {
                case "title":
                    builder.title.append(content);
                    break;
                case "body":
                    builder.body.append(content);
                    break;
                default:
                    for (String button : content.split("\u2028")) {
                        if (!button.isEmpty() && builder.buttons.size() < MAX_BUTTONS) builder.buttons.add(button);
                    }
                    break;
            }

            if ("0".equals(keys.get("d"))) {
                pending.put(key, builder);
                return null;
            }
            return builder.build();
        }

        /** Forget the notifications being assembled, on a terminal reset. */
        void reset() {
            pending.clear();
        }
    }

    private static final class Builder {
        final String id;
        final StringBuilder title = new StringBuilder();
        final StringBuilder body = new StringBuilder();
        final List<String> buttons = new ArrayList<>();
        int urgency = URGENCY_NORMAL;
        long expireMs = -1;
        String appName;
        boolean report;
        boolean focus = true;
        boolean closeReport;
        String occasion = OCCASION_ALWAYS;

        Builder(String id) {
            this.id = id;
        }

        /** Take the metadata keys of a chunk: later chunks may add to or change those of earlier ones. */
        void apply(Map<String, String> keys) {
            String value;
            if ((value = keys.get("u")) != null) {
                if (value.equals("0")) urgency = URGENCY_LOW;
                else if (value.equals("2")) urgency = URGENCY_CRITICAL;
                else if (value.equals("1")) urgency = URGENCY_NORMAL;
            }
            if ((value = keys.get("w")) != null && value.matches("-?[0-9]{1,10}")) {
                expireMs = Math.max(-1, Long.parseLong(value));
            }
            if ((value = keys.get("f")) != null) {
                String name = decodeBase64(value);
                if (name != null) appName = limit(stripControls(name), MAX_TITLE);
            }
            if ((value = keys.get("a")) != null) {
                for (String action : value.split(",")) {
                    boolean off = action.startsWith("-");
                    String name = off ? action.substring(1) : action;
                    if (name.equals("report")) report = !off;
                    else if (name.equals("focus")) focus = !off;
                }
            }
            if ((value = keys.get("c")) != null) closeReport = value.equals("1");
            if ((value = keys.get("o")) != null
                && (value.equals(OCCASION_ALWAYS) || value.equals(OCCASION_UNFOCUSED)
                || value.equals(OCCASION_INVISIBLE))) occasion = value;
        }

        @Nullable
        TerminalNotification build() {
            String t = limit(title.toString(), MAX_TITLE);
            String b = limit(body.toString(), MAX_BODY);
            // "If a notification has no title, the body will be used as title"; with neither it is ignored.
            if (t.isEmpty() && b.isEmpty()) return null;
            if (t.isEmpty()) {
                t = limit(b, MAX_TITLE);
                b = "";
            }
            return new TerminalNotification(id, t, b, urgency, expireMs, appName, buttons, report, focus,
                closeReport, occasion, false);
        }
    }

    /** Drop C0 and C1 control characters except tab and newline. */
    @NonNull
    static String stripControls(@NonNull String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c < 0x20 && c != '\n' && c != '\t') || c == 0x7f || (c >= 0x80 && c < 0xa0)) continue;
            out.append(c);
        }
        return out.toString();
    }

    @NonNull
    private static String limit(@NonNull String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 1) + "\u2026";
    }

    /** Decode standard base64 (padding optional) into UTF-8 text, or null when it is not valid base64. */
    @Nullable
    static String decodeBase64(@NonNull String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(text.length() * 3 / 4);
        int buffer = 0;
        int bits = 0;
        int i = 0;
        for (; i < text.length(); i++) {
            char c = text.charAt(i);
            int value;
            if (c >= 'A' && c <= 'Z') value = c - 'A';
            else if (c >= 'a' && c <= 'z') value = c - 'a' + 26;
            else if (c >= '0' && c <= '9') value = c - '0' + 52;
            else if (c == '+') value = 62;
            else if (c == '/') value = 63;
            else if (c == '=') break;
            else return null;
            buffer = (buffer << 6) | value;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((buffer >> bits) & 0xff);
            }
        }
        for (; i < text.length(); i++) {
            if (text.charAt(i) != '=') return null;
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
