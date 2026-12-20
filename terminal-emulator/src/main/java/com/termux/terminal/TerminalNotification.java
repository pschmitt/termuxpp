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
 * {@code notify}). Besides showing one ({@link Kind#SHOW}), OSC 99 can close one ({@link Kind#CLOSE}) and ask
 * which are still shown ({@link Kind#ALIVE}).
 */
public final class TerminalNotification {

    public enum Kind {
        /** Show the notification, replacing a shown one with the same {@link #id}. */
        SHOW,
        /** Close the notification {@link #id}; no other field matters. */
        CLOSE,
        /** Answer which notifications of the terminal are still shown, naming the query by {@link #id}. */
        ALIVE
    }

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
    /** Most bytes of transmitted icon data (a 256x256 PNG is far smaller). */
    static final int MAX_ICON_BYTES = 1024 * 1024;
    /** Most characters of text collected for one field before the rest is dropped. */
    private static final int MAX_COLLECTED = 64 * 1024;

    @NonNull public final Kind kind;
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
    /** The labels of the buttons, at most {@link #MAX_BUTTONS}. */
    @NonNull public final List<String> buttons;
    /** Icon names ({@code n}), to try in order. */
    @NonNull public final List<String> iconNames;
    /** Application icon names ({@code N}), to try in order. */
    @NonNull public final List<String> appIconNames;
    /** Transmitted icon image ({@code p=icon}): PNG, JPEG or GIF, or null. */
    @Nullable public final byte[] iconData;
    /** The {@code g} key: the cache key of the icon data, sent with it or alone to reuse it, or null. */
    @Nullable public final String iconCacheKey;
    /** The sound name ({@code s}): {@code system}, {@code silent}, {@code error}, ..., or null for the default. */
    @Nullable public final String sound;
    /** Notification types ({@code t}), for example {@code email.arrived}. */
    @NonNull public final List<String> types;
    /** Whether activating the notification or a button is reported back to the program ({@code a=report}). */
    public final boolean report;
    /** Whether activating the notification shows its terminal ({@code a=focus}, the default). */
    public final boolean focus;
    /** Whether the program asked to hear when the notification closes ({@code c=1}). */
    public final boolean closeReport;
    /** One of the {@code OCCASION_*} values. */
    @NonNull public final String occasion;

    private TerminalNotification(@NonNull Kind kind, @Nullable String id, @NonNull String title, @NonNull String body,
                                 int urgency, long expireMs, @Nullable String appName, @NonNull List<String> buttons,
                                 @NonNull List<String> iconNames, @NonNull List<String> appIconNames,
                                 @Nullable byte[] iconData, @Nullable String iconCacheKey, @Nullable String sound,
                                 @NonNull List<String> types, boolean report, boolean focus, boolean closeReport,
                                 @NonNull String occasion) {
        this.kind = kind;
        this.id = id;
        this.title = title;
        this.body = body;
        this.urgency = urgency;
        this.expireMs = expireMs;
        this.appName = appName;
        this.buttons = Collections.unmodifiableList(buttons);
        this.iconNames = Collections.unmodifiableList(iconNames);
        this.appIconNames = Collections.unmodifiableList(appIconNames);
        this.iconData = iconData;
        this.iconCacheKey = iconCacheKey;
        this.sound = sound;
        this.types = Collections.unmodifiableList(types);
        this.report = report;
        this.focus = focus;
        this.closeReport = closeReport;
        this.occasion = occasion;
    }

    /** True for a request to close the notification {@link #id}. */
    public boolean isClose() {
        return kind == Kind.CLOSE;
    }

    private static TerminalNotification request(@NonNull Kind kind, @Nullable String id) {
        List<String> none = new ArrayList<>();
        return new TerminalNotification(kind, id, "", "", URGENCY_NORMAL, -1, null, none, none, none, null, null,
            null, none, false, false, false, OCCASION_ALWAYS);
    }

    /** A plain notification with only text, as OSC 9 and OSC 777 send. */
    @NonNull
    static TerminalNotification simple(@NonNull String title, @NonNull String body) {
        List<String> none = new ArrayList<>();
        return new TerminalNotification(Kind.SHOW, null, limit(title, MAX_TITLE), limit(body, MAX_BODY),
            URGENCY_NORMAL, -1, null, none, none, none, null, null, null, none, false, true, false, OCCASION_ALWAYS);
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

    /** Whether {@code value} is an OSC 99 identifier ({@code [a-zA-Z0-9_+.-]}), which is safe to send back. */
    public static boolean isIdentifier(@Nullable String value) {
        return value != null && !value.isEmpty() && value.length() <= 128 && value.matches("[a-zA-Z0-9_+.-]+");
    }

    /**
     * Assembles OSC 99 notifications from their chunks: the metadata, title, body, buttons and icon may come in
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
            return "i=" + (id == null ? "0" : id) + ":p=?;a=focus,report:c=1:N=1:o=always,unfocused,invisible"
                + ":p=title,body,buttons,icon,close,alive,?:s=system,silent,error,warn,warning,info,question"
                + ":u=0,1,2:w=1";
        }

        /**
         * Take the text of an OSC 99 sequence (after {@code 99;}). Returns a completed notification, a close or
         * alive request, or null when more chunks are to come or the sequence shows nothing.
         *
         * @param query Receives the id of a {@code p=?} query ({@code ""} for none), to be answered with
         *              {@link #queryResponse}; may be null.
         */
        @Nullable
        TerminalNotification feed(@NonNull String text, @Nullable String[] query) {
            int semicolon = text.indexOf(';');
            String metadata = semicolon < 0 ? text : text.substring(0, semicolon);
            String payload = semicolon < 0 ? "" : text.substring(semicolon + 1);

            Metadata keys = new Metadata(metadata);
            String id = keys.last("i");
            if (!isIdentifier(id)) id = null;
            String type = keys.last("p");
            if (type == null) type = "title";

            switch (type) {
                case "?":
                    if (query != null) query[0] = id == null ? "" : id;
                    return null;
                case "close":
                    if (id == null) return null;
                    pending.remove(id);
                    return request(Kind.CLOSE, id);
                case "alive":
                    return request(Kind.ALIVE, id);
                case "title":
                case "body":
                case "buttons":
                case "icon":
                    break;
                default:
                    // Future payload types: nothing to show.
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

            boolean encoded = "1".equals(keys.last("e"));
            switch (type) {
                case "title":
                    builder.title.add(payload, encoded);
                    break;
                case "body":
                    builder.body.add(payload, encoded);
                    break;
                case "buttons":
                    builder.buttons.add(payload, encoded);
                    break;
                default:
                    // Icon data is binary, so always base64.
                    if (encoded && builder.icon.length() + payload.length() <= MAX_ICON_BYTES / 3 * 4 + 4)
                        builder.icon.append(payload);
                    break;
            }

            if ("0".equals(keys.last("d"))) {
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

    /** The {@code key=value} pairs of a metadata section; keys may repeat. */
    private static final class Metadata {
        final List<String[]> pairs = new ArrayList<>();

        Metadata(String metadata) {
            for (String pair : metadata.split(":")) {
                int equals = pair.indexOf('=');
                if (equals > 0) pairs.add(new String[] {pair.substring(0, equals), pair.substring(equals + 1)});
            }
        }

        @Nullable
        String last(String key) {
            String value = null;
            for (String[] pair : pairs) if (pair[0].equals(key)) value = pair[1];
            return value;
        }

        List<String> all(String key) {
            List<String> values = new ArrayList<>();
            for (String[] pair : pairs) if (pair[0].equals(key)) values.add(pair[1]);
            return values;
        }
    }

    /**
     * Text collected from chunks. Base64 chunks are collected encoded and decoded together, because a program
     * may split the encoded text anywhere ("chunking after encoding"); padding between chunks is also fine.
     */
    private static final class Text {
        private final StringBuilder text = new StringBuilder();
        private final StringBuilder encoded = new StringBuilder();

        void add(String payload, boolean base64) {
            if (base64) {
                if (encoded.length() + payload.length() <= MAX_COLLECTED * 2) encoded.append(payload);
            } else {
                flush();
                if (text.length() < MAX_COLLECTED) text.append(stripControls(payload));
            }
        }

        private void flush() {
            if (encoded.length() == 0) return;
            byte[] bytes = decodeBase64Bytes(encoded.toString());
            encoded.setLength(0);
            if (bytes != null && text.length() < MAX_COLLECTED)
                text.append(stripControls(new String(bytes, StandardCharsets.UTF_8)));
        }

        String value() {
            flush();
            return text.toString();
        }
    }

    private static final class Builder {
        final String id;
        final Text title = new Text();
        final Text body = new Text();
        final Text buttons = new Text();
        final StringBuilder icon = new StringBuilder();
        final List<String> iconNames = new ArrayList<>();
        final List<String> appIconNames = new ArrayList<>();
        final List<String> types = new ArrayList<>();
        String iconCacheKey;
        String sound;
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
        void apply(Metadata keys) {
            String value;
            if ((value = keys.last("u")) != null) {
                if (value.equals("0")) urgency = URGENCY_LOW;
                else if (value.equals("2")) urgency = URGENCY_CRITICAL;
                else if (value.equals("1")) urgency = URGENCY_NORMAL;
            }
            if ((value = keys.last("w")) != null && value.matches("-?[0-9]{1,10}")) {
                expireMs = Math.max(-1, Long.parseLong(value));
            }
            if ((value = keys.last("f")) != null) {
                String name = decodeBase64(value);
                if (name != null) appName = limit(stripControls(name), MAX_TITLE);
            }
            addNames(iconNames, keys.all("n"));
            addNames(appIconNames, keys.all("N"));
            addNames(types, keys.all("t"));
            if ((value = keys.last("g")) != null && isIdentifier(value)) iconCacheKey = value;
            if ((value = keys.last("s")) != null) {
                String name = decodeBase64(value);
                if (name != null && !name.isEmpty()) sound = limit(stripControls(name), 64);
            }
            if ((value = keys.last("a")) != null) {
                for (String action : value.split(",")) {
                    boolean off = action.startsWith("-");
                    String name = off ? action.substring(1) : action;
                    if (name.equals("report")) report = !off;
                    else if (name.equals("focus")) focus = !off;
                }
            }
            if ((value = keys.last("c")) != null) closeReport = value.equals("1");
            if ((value = keys.last("o")) != null
                && (value.equals(OCCASION_ALWAYS) || value.equals(OCCASION_UNFOCUSED)
                || value.equals(OCCASION_INVISIBLE))) occasion = value;
        }

        private static void addNames(List<String> into, List<String> encoded) {
            for (String value : encoded) {
                String name = decodeBase64(value);
                if (name == null) continue;
                name = stripControls(name).trim();
                if (!name.isEmpty() && into.size() < 8 && !into.contains(name)) into.add(limit(name, 128));
            }
        }

        @Nullable
        TerminalNotification build() {
            String t = limit(title.value(), MAX_TITLE);
            String b = limit(body.value(), MAX_BODY);
            // "If a notification has no title, the body will be used as title"; with neither it is ignored.
            if (t.isEmpty() && b.isEmpty()) return null;
            if (t.isEmpty()) {
                t = limit(b, MAX_TITLE);
                b = "";
            }
            List<String> labels = new ArrayList<>();
            for (String label : buttons.value().split("\u2028")) {
                label = label.trim();
                if (!label.isEmpty() && labels.size() < MAX_BUTTONS) labels.add(limit(label, 64));
            }
            byte[] iconData = icon.length() == 0 ? null : decodeBase64Bytes(icon.toString());
            if (iconData != null && (iconData.length == 0 || iconData.length > MAX_ICON_BYTES)) iconData = null;
            return new TerminalNotification(Kind.SHOW, id, t, b, urgency, expireMs, appName, labels, iconNames,
                appIconNames, iconData, iconCacheKey, sound, types, report, focus, closeReport, occasion);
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

    /** Decode standard base64 into UTF-8 text, or null when it is not valid base64. */
    @Nullable
    static String decodeBase64(@NonNull String text) {
        byte[] bytes = decodeBase64Bytes(text);
        return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * Decode standard base64, with or without padding. Padding may also end each of several concatenated
     * chunks. Returns null when the text is not valid base64.
     */
    @Nullable
    static byte[] decodeBase64Bytes(@NonNull String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(text.length() * 3 / 4 + 1);
        int buffer = 0;
        int bits = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int value;
            if (c >= 'A' && c <= 'Z') value = c - 'A';
            else if (c >= 'a' && c <= 'z') value = c - 'a' + 26;
            else if (c >= '0' && c <= '9') value = c - '0' + 52;
            else if (c == '+') value = 62;
            else if (c == '/') value = 63;
            else if (c == '=') {
                // The end of a chunk: drop the leftover bits.
                buffer = 0;
                bits = 0;
                continue;
            } else return null;
            buffer = ((buffer << 6) | value) & 0xffffff;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((buffer >> bits) & 0xff);
            }
        }
        return out.toByteArray();
    }
}
