package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;

/** Matches prompts sent from the Chat View with the user messages that come back from the transcript. */
final class ChatSendTracking {

    private ChatSendTracking() {}

    /** Whether {@code item} is the transcript's record of the prompt {@code sent}. */
    static boolean matches(@NonNull String sent, @NonNull ChatModels.Item item) {
        String prompt = sent.trim();
        if (item.kind == ChatModels.Kind.SHELL) {
            // A `!` prompt comes back as a shell item
            String shell = "!" + (item.text != null ? item.text.trim() : "");
            return shell.equals("!" + prompt.replaceFirst("^!\\s*", ""));
        }
        if (item.kind != ChatModels.Kind.USER || item.text == null) return false;
        return sameText(prompt, item.text);
    }

    /**
     * Whether the agent's record {@code recorded} is the prompt {@code sent}: the same words, or ending with them
     * (pasted paths before them). Uploads, the agent's {@code [Image #N]} markers and how lines are broken do not count:
     * Claude records a pasted image as a marker and may join paragraphs.
     */
    static boolean sameText(@NonNull String sent, @NonNull String recorded) {
        if (isCut(sent)) return norm(recorded).startsWith(norm(sent.substring(0, sent.length() - 1)));
        String a = norm(sent);
        String b = norm(recorded);
        return a.equals(b) || (!a.isEmpty() && b.endsWith(a));
    }

    /** The daemon cuts a queued prompt after this many characters and ends it with an ellipsis. */
    private static final int QUEUE_TEXT_MAX = 4000;

    private static boolean isCut(@NonNull String text) {
        return text.length() > QUEUE_TEXT_MAX && text.endsWith("\u2026");
    }

    /** One or more paths of uploaded images and nothing else. */
    private static final java.util.regex.Pattern IMAGE_PATHS =
        java.util.regex.Pattern.compile("(?i)(\\S+\\.(png|jpe?g|webp|gif)\\s*)+");

    /**
     * Whether {@code queued}, a text of the agent's queue, is the prompt {@code sent} from here. {@code exactly}:
     * the same words; otherwise it may have pasted paths before them, or lack the {@code !} of a shell command.
     */
    static boolean isQueued(@NonNull String sent, @NonNull String queued, boolean exactly) {
        if (isCut(queued)) return norm(sent).startsWith(norm(queued.substring(0, queued.length() - 1)));
        String a = norm(sent);
        String b = norm(queued);
        if (a.equals(b)) return true;
        if (exactly) return false;
        if (a.isEmpty()) return IMAGE_PATHS.matcher(b).matches();
        return b.endsWith(a) || (a.startsWith("!") && b.equals(a.substring(1).trim()));
    }

    @NonNull
    static String norm(@NonNull String s) {
        return ChatUploadPaths.of(s).text.replaceAll("\\[Image #\\d+\\]", " ").replaceAll("\\s+", " ").trim();
    }

    /** Whether one of the last user messages of {@code items} is {@code sent}. */
    static boolean confirmedIn(@NonNull List<ChatModels.Item> items, @NonNull String sent) {
        int seen = 0;
        for (int i = items.size() - 1; i >= 0 && seen < 6; i--) {
            ChatModels.Item item = items.get(i);
            if (item.kind != ChatModels.Kind.USER && item.kind != ChatModels.Kind.SHELL) continue;
            seen++;
            if (matches(sent, item)) return true;
        }
        return false;
    }

    /** The first of {@code pending} that {@code item} confirms, else null. */
    @Nullable
    static String firstMatch(@NonNull List<String> pending, @NonNull ChatModels.Item item) {
        for (String sent : pending) {
            if (matches(sent, item)) return sent;
        }
        return null;
    }

    /** The daemon's refusal of a send in words. */
    @NonNull
    static String errorText(@Nullable String code, @NonNull String message) {
        return "foreign_draft".equals(code)
            ? "the terminal's composer holds other text, so nothing was sent" : message;
    }

    /** What a failed upload's message starts with. The prompt itself was not sent then. */
    static final String UPLOAD_FAILED = "File upload failed: ";

    /** Nothing of a prompt got to its host. */
    static final String NO_CONNECTION = "There is no connection to the host";
    /** It may have. */
    static final String NO_ANSWER = "The host did not answer";

    /**
     * What a prompt's or upload's refusal over HTTP means, in the words that {@link #neverLeft} and
     * {@link #mayHaveArrived} know. Between the phone and the daemon there may be a gateway and a proxy: their 5xx
     * says nothing about whether the daemon has the prompt, unless the gateway names the reason.
     */
    @NonNull
    static String httpError(int status, @NonNull String body, @NonNull String otherwise) {
        String code = "";
        String message = "";
        boolean risk = false;
        try {
            org.json.JSONObject answer = new org.json.JSONObject(body);
            code = answer.optString("code", "");
            message = answer.optString("message", "");
            risk = answer.optBoolean("duplicateRisk", false);
        } catch (org.json.JSONException ignored) {
            // Plain text, or a proxy's page
        }
        // The second: one of two gateways that has not heard yet whether the app is paired, so it passed nothing on
        if ("host_unreachable".equals(code) || "not_known_yet".equals(code)) return NO_CONNECTION;
        if (risk || "daemon_unreachable".equals(code)) return NO_ANSWER;
        if (!message.isEmpty()) return errorText(code, message);
        return status >= 502 && status <= 504 ? NO_ANSWER : otherwise;
    }

    /** The socket's read or write timeout: Android words it as the bare errno (EAGAIN). */
    private static boolean timedOut(@NonNull String message) {
        String m = message.toLowerCase(java.util.Locale.ROOT);
        return m.equals("try again") || m.contains("timed out") || m.equals("timeout");
    }

    /** A lost connection in words; the socket's own ("Try again", "Connection refused") say nothing to a person. */
    @NonNull
    static String reasonOf(@NonNull String message) {
        boolean upload = message.startsWith(UPLOAD_FAILED);
        String m = upload ? message.substring(UPLOAD_FAILED.length()) : message;
        String what;
        if (timedOut(m)) {
            what = "the connection to the host timed out";
        } else if (noConnection(m)) {
            what = "there is no connection to the host";
        } else if (brokeOff(m)) {
            what = "the connection to the host broke off";
        } else {
            return message;
        }
        return upload ? UPLOAD_FAILED + what : what;
    }

    private static boolean noConnection(@NonNull String message) {
        String m = message.toLowerCase(java.util.Locale.ROOT);
        return m.contains("connection refused") || m.contains("no such file or directory")
            || m.contains("no connection to the host") || m.contains("not connected to the gateway")
            // The platform's words for a host that is not reached over the network
            || m.contains("failed to connect") || m.contains("unable to resolve host")
            || m.contains("network is unreachable") || m.contains("no route to host");
    }

    private static boolean brokeOff(@NonNull String message) {
        String m = message.toLowerCase(java.util.Locale.ROOT);
        return m.contains("broken pipe") || m.contains("connection reset") || m.contains("invalid http response")
            // Closed before the first line of an answer, by the unix socket's client and by the platform's
            || m.contains("the host did not answer") || m.contains("unexpected end of") || m.contains("socket closed")
            || m.contains("connection abort");
    }

    /** Whether the prompt may be with the agent all the same: it went out, and no answer came. */
    static boolean mayHaveArrived(@NonNull String message) {
        return !message.startsWith(UPLOAD_FAILED) && (timedOut(message) || brokeOff(message));
    }

    /**
     * Whether only the connection was missing and the prompt certainly never left the phone: it goes out by itself
     * when the connection is back. An upload comes before its prompt, so any loss of the connection there counts.
     */
    static boolean neverLeft(@NonNull String message) {
        if (!message.startsWith(UPLOAD_FAILED)) return noConnection(message);
        String m = message.substring(UPLOAD_FAILED.length());
        return noConnection(m) || timedOut(m) || brokeOff(m);
    }

    /** How long a prompt waits for the connection; later the conversation may be about something else. */
    static final long WAIT_MAX_MS = 10 * 60_000L;

    /** When to look for the connection again after {@code tries} tries without one. */
    static long waitDelayMs(int tries) {
        return Math.min(30_000L, 3_000L << Math.min(Math.max(0, tries), 4));
    }
}
