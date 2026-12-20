package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;

/**
 * The usage pace of an agent: how far its weekly usage is ahead of a linear burn, in percentage points. The
 * daemon computes it (or takes it from Home Assistant); this class says how it is shown: the text, the colour
 * level and the source line.
 */
final class ChatUsagePace {
    private ChatUsagePace() { }

    /** A pace up to this many points ahead of the week is amber, beyond it red. */
    static final long BAD_ABOVE = 15;

    /** How alarming a pace is, which picks the chip's colour. */
    enum Level { GOOD, WARN, BAD }

    /** The pace as shown, rounded to whole points: {@code +10%}, {@code −4%} (a real minus), {@code 0%}. */
    @NonNull
    static String format(double pace) {
        long r = Math.round(pace);
        if (r == 0) return "0%";
        return (r > 0 ? "+" : "−") + Math.abs(r) + "%";
    }

    /** At or under the line is green (the rounded value decides, so a shown {@code 0%} is never amber). */
    @NonNull
    static Level level(double pace) {
        long r = Math.round(pace);
        if (r <= 0) return Level.GOOD;
        return r <= BAD_ABOVE ? Level.WARN : Level.BAD;
    }

    /** Where the number comes from, for the sheet; empty for no source. */
    @NonNull
    static String sourceLabel(@Nullable String paceSource) {
        if ("homeassistant".equals(paceSource)) return "from Home Assistant";
        if ("builtin".equals(paceSource)) return "estimated";
        return "";
    }

    /** The pace of {@code usage} when it has one; null hides the chip. */
    @Nullable
    static Double paceOf(@Nullable ChatClient.AgentUsage usage) {
        return usage == null || usage.pace == null || usage.paceSource == null ? null : usage.pace;
    }

    /** A short sentence for the sheet: {@code 12% ahead of an even burn}, {@code 6% under an even burn}. */
    @NonNull
    static String describe(double pace) {
        long r = Math.round(pace);
        if (r == 0) return "On an even burn";
        return Math.abs(r) + "% " + (r > 0 ? "ahead of" : "under") + " an even burn";
    }

    /**
     * An ISO 8601 instant (with {@code Z} or an offset) such as {@code 2026-12-23T00:00:00Z} as {@code Wed 23 Dec,
     * 01:00} in {@code zone}, or as the time only ({@code 18:00}) when it is today there; null when it does not parse.
     */
    @Nullable
    static String formatReset(@Nullable String iso, @NonNull ZoneId zone, @NonNull Locale locale) {
        return formatReset(iso, zone, locale, Instant.now());
    }

    @Nullable
    static String formatReset(@Nullable String iso, @NonNull ZoneId zone, @NonNull Locale locale,
                              @NonNull Instant now) {
        if (iso == null || iso.isEmpty()) return null;
        try {
            Instant at;
            try {
                at = Instant.parse(iso);
            } catch (RuntimeException e) {
                at = java.time.OffsetDateTime.parse(iso).toInstant();
            }
            java.time.ZonedDateTime local = at.atZone(zone);
            boolean today = local.toLocalDate().equals(now.atZone(zone).toLocalDate());
            return DateTimeFormatter.ofPattern(today ? "HH:mm" : "EEE d MMM, HH:mm", locale).format(local);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Like {@link #formatReset}, but text that is not an ISO instant (already formatted by the daemon) is kept. */
    @Nullable
    static String formatResetOrKeep(@Nullable String text, @NonNull ZoneId zone, @NonNull Locale locale,
                                    @NonNull Instant now) {
        if (text == null || text.isEmpty()) return null;
        String formatted = formatReset(text, zone, locale, now);
        return formatted != null ? formatted : text;
    }

    /**
     * The usage of a {@code usage.updated} frame by agent id; null for any other frame. A frame that does not
     * parse is no frame.
     */
    @Nullable
    static Map<String, ChatClient.AgentUsage> parseFrame(@NonNull String frame) {
        try {
            JSONObject obj = new JSONObject(frame);
            if (!"usage.updated".equals(obj.optString("type", ""))) return null;
            return ChatClient.AgentUsage.parseList(obj.optJSONArray("usage"));
        } catch (Exception e) {
            return null;
        }
    }
}
