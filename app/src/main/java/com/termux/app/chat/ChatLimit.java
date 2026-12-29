package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/**
 * The text of the amber usage-limit card ({@code limitHit} of a session): "Usage limit reached · resets 14:30".
 * Pure, so it is unit tested; the card itself is a {@link ChatNoticeCard}.
 */
final class ChatLimit {
    private ChatLimit() { }

    /** The card's title: when the window resets, as a time of day, with the weekday when it is not today. */
    @NonNull
    static String title(@NonNull ChatModels.LimitHit limit, long nowMs, @NonNull TimeZone zone) {
        if (limit.resetsAtMs <= 0) return "Usage limit reached";
        Calendar now = Calendar.getInstance(zone, Locale.ROOT);
        now.setTimeInMillis(nowMs);
        Calendar reset = Calendar.getInstance(zone, Locale.ROOT);
        reset.setTimeInMillis(limit.resetsAtMs);
        boolean today = now.get(Calendar.YEAR) == reset.get(Calendar.YEAR)
            && now.get(Calendar.DAY_OF_YEAR) == reset.get(Calendar.DAY_OF_YEAR);
        SimpleDateFormat fmt = new SimpleDateFormat(today ? "HH:mm" : "EEE HH:mm", Locale.getDefault());
        fmt.setTimeZone(zone);
        return "Usage limit reached · resets " + fmt.format(reset.getTime());
    }

    /** Whether the agent waits for the user after the limit, which only the card above the composer says. */
    static boolean needsUser(@NonNull ChatModels.LimitHit limit) {
        return "stale".equals(limit.autoResume) || "disabled".equals(limit.autoResume);
    }

    /** What can be done about a limit. */
    enum Way {
        /** The account has a saved reset. */
        RESET,
        /** Whether the last use of one worked is not known. */
        OPEN,
        /** The agent tells of saved resets only in its terminal. */
        TERMINAL
    }

    /** Null when nothing can be done but wait, or nothing is known of saved resets. */
    @Nullable
    static Way way(@NonNull String agent, @Nullable ChatSavedResets resets, boolean open) {
        if (open) return Way.OPEN;
        if (resets != null && resets.available > 0) return Way.RESET;
        return "claude".equals(agent) && resets == null ? Way.TERMINAL : null;
    }

    /** Like {@link #body(ChatModels.LimitHit)}; for the terminal also what to do there. */
    @Nullable
    static String body(@NonNull ChatModels.LimitHit limit, @Nullable Way way) {
        String body = body(limit);
        if (way != Way.TERMINAL) return body;
        String there = "Claude tells of saved resets only in its terminal: type /limit-reset there.";
        return body == null ? there : body + "\n" + there;
    }

    /** The details: the agent's own words, or that it will not resume by itself; null when it said nothing more. */
    @Nullable
    static String body(@NonNull ChatModels.LimitHit limit) {
        if (limit.detail != null && !limit.detail.isEmpty()) return limit.detail;
        if (needsUser(limit)) {
            return "The agent will not resume by itself.";
        }
        return null;
    }
}
