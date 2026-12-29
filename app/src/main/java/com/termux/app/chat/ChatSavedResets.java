package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * The resets of its usage limits that an account has saved up ({@code resets} of a usage entry), and the words for
 * them, which are those of the web page of tmux-harness. Absent, nothing is known of them, which is not the same as
 * none. See "Saved resets" in tmux-harness' design.
 */
final class ChatSavedResets {
    /** One kind of reset. What the agent does not say is null or empty. */
    static final class Kind {
        @NonNull final String id;
        @Nullable final String title;
        @Nullable final String description;
        final int left;
        @Nullable final String expiresAt;
        @NonNull final List<String> refills;
        @NonNull final List<String> keeps;
        /** False only when the agent says that it cannot be used now. */
        final boolean usable;
        @Nullable final String whyNot;

        private Kind(@NonNull String id, @Nullable String title, @Nullable String description, int left,
                     @Nullable String expiresAt, @NonNull List<String> refills, @NonNull List<String> keeps,
                     boolean usable, @Nullable String whyNot) {
            this.id = id;
            this.title = title;
            this.description = description;
            this.left = left;
            this.expiresAt = expiresAt;
            this.refills = refills;
            this.keeps = keeps;
            this.usable = usable;
            this.whyNot = whyNot;
        }

        @NonNull
        private Kind withLeft(int left) {
            return new Kind(id, title, description, left, expiresAt, refills, keeps, usable, whyNot);
        }

        /** Alike but for their end. */
        private boolean isLike(@NonNull Kind o) {
            return Objects.equals(title, o.title) && Objects.equals(description, o.description)
                && refills.equals(o.refills) && keeps.equals(o.keeps) && usable == o.usable;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Kind)) return false;
            Kind o = (Kind) other;
            return isLike(o) && id.equals(o.id) && left == o.left && Objects.equals(expiresAt, o.expiresAt)
                && Objects.equals(whyNot, o.whyNot);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, left, expiresAt);
        }
    }

    /** A line of the question. */
    static final class Fact {
        @NonNull final String what;
        @NonNull final String value;

        private Fact(@NonNull String what, @NonNull String value) {
            this.what = what;
            this.value = value;
        }
    }

    /** All kinds together. */
    final int available;
    /** The first to end first; may be fewer than there are, or none. */
    @NonNull final List<Kind> list;

    private ChatSavedResets(int available, @NonNull List<Kind> list) {
        this.available = available;
        this.list = list;
    }

    @Nullable
    static ChatSavedResets fromJson(@Nullable JSONObject o) {
        int available = o == null ? -1 : o.optInt("available", -1);
        if (available < 0) return null;
        List<Kind> list = new ArrayList<>();
        JSONArray kinds = o.optJSONArray("list");
        for (int i = 0; kinds != null && i < kinds.length(); i++) {
            JSONObject k = kinds.optJSONObject(i);
            String id = k == null ? null : text(k, "id");
            if (id == null) continue;
            list.add(new Kind(id, text(k, "title"), text(k, "description"), Math.max(0, k.optInt("left", 1)),
                text(k, "expiresAt"), texts(k, "refills"), texts(k, "keeps"), k.optBoolean("usable", true),
                text(k, "whyNot")));
        }
        return new ChatSavedResets(available, Collections.unmodifiableList(list));
    }

    @Nullable
    private static String text(@NonNull JSONObject o, @NonNull String key) {
        String s = o.isNull(key) ? "" : o.optString(key, "").trim();
        return s.isEmpty() ? null : s;
    }

    @NonNull
    private static List<String> texts(@NonNull JSONObject o, @NonNull String key) {
        List<String> found = new ArrayList<>();
        JSONArray a = o.optJSONArray(key);
        for (int i = 0; a != null && i < a.length(); i++) if (!a.isNull(i)) found.add(a.optString(i));
        return found;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ChatSavedResets && available == ((ChatSavedResets) other).available
            && list.equals(((ChatSavedResets) other).list);
    }

    @Override
    public int hashCode() {
        return Objects.hash(available, list);
    }

    /** What there is to choose from: those alike are one, and of them the one that ends first is used first. */
    @NonNull
    List<Kind> kinds() {
        List<Kind> found = new ArrayList<>();
        for (Kind kind : list) {
            int same = 0;
            while (same < found.size() && !found.get(same).isLike(kind)) same++;
            if (same == found.size()) found.add(kind);
            else found.set(same, found.get(same).withLeft(found.get(same).left + kind.left));
        }
        return found;
    }

    /** How many there are, and until when the first of them: {@code 2 saved resets, the first until 5 Jan}. */
    @NonNull
    String summary(@NonNull ZoneId zone, @NonNull Locale locale) {
        String count = available == 1 ? "1 saved reset" : available + " saved resets";
        for (Kind k : list) {
            String day = day(k.expiresAt, zone, locale);
            if (day != null) return count + (available == 1 ? ", until " : ", the first until ") + day;
        }
        return count;
    }

    /** What the question says of {@code kind}: what it refills, what it leaves alone, what is left afterwards. */
    @NonNull
    List<Fact> facts(@Nullable Kind kind, @NonNull ZoneId zone, @NonNull Locale locale) {
        List<Fact> facts = new ArrayList<>();
        String refills = kind == null ? null : !kind.refills.isEmpty() ? String.join(", ", kind.refills)
            : kind.description != null ? kind.description : kind.title;
        facts.add(new Fact("Refills", refills != null ? refills
            : "The usage limits it applies to; the agent does not say which"));
        if (kind != null && !kind.keeps.isEmpty()) facts.add(new Fact("Stays as it is", String.join(", ", kind.keeps)));
        String day = kind == null ? null : day(kind.expiresAt, zone, locale);
        if (day != null) facts.add(new Fact("Usable until", day));
        facts.add(new Fact("Left after it", available > 1 ? String.valueOf(available - 1) : "None"));
        return facts;
    }

    @Nullable
    private static String day(@Nullable String iso, @NonNull ZoneId zone, @NonNull Locale locale) {
        if (iso == null) return null;
        try {
            Instant at = OffsetDateTime.parse(iso).toInstant();
            return DateTimeFormatter.ofPattern("d MMM", locale).format(at.atZone(zone));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** While there is room in the limits, using one would waste most of it; null when there is none, or no numbers. */
    @Nullable
    static String room(@Nullable ChatClient.AgentUsage usage) {
        if (usage == null) return null;
        double most = -1;
        String which = "";
        if (usage.primaryPercent != null) {
            most = usage.primaryPercent;
            which = "5 hours";
        }
        Double week = usage.weeklyPercent != null ? usage.weeklyPercent
            : usage.secondaryPercent != null ? usage.secondaryPercent.doubleValue() : null;
        if (week != null && week > most) {
            most = week;
            which = usage.weeklyPercent != null ? "week" : "second window";
        }
        if (most < 0 || most >= 90) return null;
        return "No limit is reached yet: at most " + Math.round(most) + "% is used (" + which + ").";
    }

    /** What became of it; {@code left} is negative when that is not known. */
    @NonNull
    static String outcome(@NonNull String outcome, @NonNull String agent, int left) {
        switch (outcome) {
            case "nothingToReset":
                return agent + " has no limit to reset now. No reset was used";
            case "noneLeft":
                return agent + " has no saved reset left";
            default:
                return agent + "’s limits were reset" + (left < 0 ? "" : left == 0 ? ". That was the last saved reset"
                    : ", " + left + (left == 1 ? " saved reset left" : " saved resets left"));
        }
    }
}
