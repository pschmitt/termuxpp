package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * How far the move of a conversation to another host is, as its daemon tells it with the conversation ({@code moving}),
 * and the words for it, which are those of tmux-harness's web page. {@link ChatMove} is the same move as the web
 * gateway tells of it, which starts and cancels it.
 */
public final class ChatMoving {
    static final String WAITING = "waiting";
    static final String COPYING = "copying";
    static final String CLONING = "cloning";
    static final String STARTING = "starting";
    static final String ASKING = "asking";
    static final String CLOSING = "closing";

    /** The other host, as the one that moves the conversation calls it. */
    @NonNull public final String to;
    @NonNull final String phase;
    /** Copied so far, uncompressed. */
    final long bytes;
    /** Of these; 0 while unknown. */
    final long total;
    /** Bytes a second; 0 while unknown. */
    final long rate;
    /** The conversation's ID on the other host, once it is there. */
    @Nullable final String arrived;

    ChatMoving(@NonNull String to, @NonNull String phase, long bytes, long total, long rate, @Nullable String arrived) {
        this.to = to;
        this.phase = phase;
        this.bytes = bytes;
        this.total = total;
        this.rate = rate;
        this.arrived = arrived;
    }

    /** Null when the conversation does not move. */
    @Nullable
    static ChatMoving fromJson(@Nullable JSONObject o) {
        if (o == null) return null;
        String to = o.isNull("to") ? "" : o.optString("to", "").trim();
        String arrived = o.isNull("arrived") ? "" : o.optString("arrived", "");
        return new ChatMoving(to.isEmpty() ? "another host" : to, o.optString("phase", ""),
            Math.max(0, o.optLong("bytes", 0)), Math.max(0, o.optLong("total", 0)),
            Math.max(0, Math.round(o.optDouble("rate", 0))), arrived.isEmpty() ? null : arrived);
    }

    /** Whether what the agent asks can be answered here, and the agent stopped. */
    boolean takesAnswers() {
        return WAITING.equals(phase);
    }

    /** Whether the agent on the other host asks something, which is to be answered there. */
    boolean asks() {
        return ASKING.equals(phase);
    }

    /** Whether nothing goes on until somebody else is done. */
    boolean isHeld() {
        return takesAnswers() || asks();
    }

    /** Of the copy; -1 in the other steps and while it is not known how much there is. */
    int percent() {
        return COPYING.equals(phase) && total > 0 ? (int) Math.min(100, bytes * 100.0 / total) : -1;
    }

    @NonNull
    static String size(long bytes) {
        String[] units = {"bytes", "KB", "MB", "GB", "TB"};
        double left = bytes;
        int n = 0;
        while (left >= 1000 && n < units.length - 1) {
            left /= 1024;
            n++;
        }
        return (left < 10 && n > 0 ? String.format(Locale.ROOT, "%.1f", left) : String.valueOf(Math.round(left)))
            + " " + units[n];
    }

    /** How long the rest of the copy takes, about; null when that is not known. */
    @Nullable
    String left() {
        if (!COPYING.equals(phase) || total <= 0 || rate <= 0 || bytes >= total) return null;
        double seconds = (total - bytes) / (double) rate;
        if (seconds < 60) return Math.max(1, Math.round(seconds)) + " s left";
        long minutes = Math.round(seconds / 60);
        return minutes < 60 ? minutes + " min left" : minutes / 60 + " h " + minutes % 60 + " min left";
    }

    @NonNull
    String step() {
        switch (phase) {
            case WAITING: return "Waiting for the agent to finish its turn";
            case COPYING: return "Copying";
            case CLONING: return "Cloning the project on " + to;
            case STARTING: return "Starting on " + to;
            case ASKING: return "Waiting for your answer on " + to;
            case CLOSING: return "Closing the old one";
            // A step that this version does not know
            default: return "Moving to " + to;
        }
    }

    @NonNull
    private String withPercent(@NonNull String text) {
        return percent() < 0 ? text : text + ", " + percent() + "%";
    }

    @NonNull
    String stepAndPercent() {
        return withPercent(step());
    }

    /** The line of a row. */
    @NonNull
    public String line() {
        return withPercent(COPYING.equals(phase) ? "Moving to " + to : step());
    }

    /** The numbers of the copy; empty in the other steps. */
    @NonNull
    String details() {
        if (!COPYING.equals(phase) || bytes <= 0) return "";
        List<String> parts = new ArrayList<>();
        parts.add(total > 0 ? size(bytes) + " of " + size(total) : size(bytes));
        if (rate > 0) parts.add(size(rate) + "/s");
        if (left() != null) parts.add(left());
        return String.join(", ", parts);
    }

    /** What can still be done with the conversation here; {@code hasWindow}: it is open, not shelved or only recorded. */
    @NonNull
    String rule(boolean hasWindow) {
        return !hasWindow ? "It cannot be opened here meanwhile." : rule();
    }

    @NonNull
    String rule() {
        return takesAnswers() ? "It takes no new prompts. What it asks can still be answered."
            : "Read-only here until it runs on " + to + ".";
    }

    /** What stands in the empty composer. */
    @NonNull
    String hint() {
        return (takesAnswers() ? "No new prompts: moving to " : "Read-only: moving to ") + to;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof ChatMoving)) return false;
        ChatMoving o = (ChatMoving) other;
        return to.equals(o.to) && phase.equals(o.phase) && bytes == o.bytes && total == o.total && rate == o.rate
            && Objects.equals(arrived, o.arrived);
    }

    @Override
    public int hashCode() {
        return Objects.hash(to, phase, bytes, total, rate, arrived);
    }
}
