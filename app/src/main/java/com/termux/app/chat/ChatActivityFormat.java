package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Text for the model chip and the activity pill and sheet of Chat View; pure, so it is unit tested. */
final class ChatActivityFormat {
    private ChatActivityFormat() { }

    /** {@code opus-4-7}, {@code sonnet-5}. */
    private static final Pattern FAMILY_FIRST = Pattern.compile("^(opus|sonnet|haiku)-(\\d+)(?:-(\\d{1,2}))?(?:-.*)?$");
    /** {@code 3-5-sonnet}. */
    private static final Pattern VERSION_FIRST = Pattern.compile("^(\\d+)(?:-(\\d{1,2}))?-(opus|sonnet|haiku)(?:-.*)?$");
    private static final Pattern DATE_SUFFIX = Pattern.compile("-\\d{8}$");

    /**
     * A short name for the chip: {@code claude-opus-4-7} is {@code opus 4.7}, {@code claude-sonnet-5-5-20260101}
     * is {@code sonnet 5.5}; other names (for example {@code gpt-5.5}) stay as they are, minus a provider
     * prefix, a {@code [1m]} style suffix and a date.
     */
    @NonNull
    static String shortModel(@NonNull String model) {
        String name = model.trim();
        int slash = name.lastIndexOf('/');
        if (slash >= 0 && slash < name.length() - 1) name = name.substring(slash + 1);
        int bracket = name.indexOf('[');
        if (bracket > 0) name = name.substring(0, bracket);
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.startsWith("claude-")) lower = lower.substring("claude-".length());
        lower = DATE_SUFFIX.matcher(lower).replaceFirst("");
        if (lower.endsWith("-latest")) lower = lower.substring(0, lower.length() - "-latest".length());
        Matcher m = FAMILY_FIRST.matcher(lower);
        if (m.matches()) return family(m.group(1), m.group(2), m.group(3));
        m = VERSION_FIRST.matcher(lower);
        if (m.matches()) return family(m.group(3), m.group(1), m.group(2));
        return lower.isEmpty() ? model.trim() : lower;
    }

    private static String family(String family, String major, @Nullable String minor) {
        return family + " " + major + (minor != null ? "." + minor : "");
    }

    /** {@code 45s}, {@code 12m}, {@code 1h 05m}, {@code 2d 3h}. */
    @NonNull
    static String duration(long ms) {
        long s = Math.max(0, ms) / 1000;
        if (s < 60) return s + "s";
        long m = s / 60;
        if (m < 60) return m + "m";
        long h = m / 60;
        if (h < 24) return h + "h " + String.format(Locale.ROOT, "%02d", m % 60) + "m";
        return (h / 24) + "d " + (h % 24) + "h";
    }

    /** The time a task has run for (so far) or ran. */
    @NonNull
    static String elapsed(@NonNull ChatModels.Task task, long nowMs) {
        if (task.startedAt <= 0) return "";
        long end = task.isRunning() || task.endedAt <= 0 ? nowMs : task.endedAt;
        return duration(end - task.startedAt);
    }

    static int running(@NonNull List<ChatModels.Task> tasks, @NonNull String kind) {
        int n = 0;
        for (ChatModels.Task t : tasks) if (t.isRunning() && t.kind.equals(kind)) n++;
        return n;
    }

    static int running(@NonNull List<ChatModels.Task> tasks) {
        int n = 0;
        for (ChatModels.Task t : tasks) if (t.isRunning()) n++;
        return n;
    }

    /** The running ones first (oldest first), then the finished ones, the latest first. */
    @NonNull
    static List<ChatModels.Task> ordered(@NonNull List<ChatModels.Task> tasks) {
        List<ChatModels.Task> running = new ArrayList<>();
        List<ChatModels.Task> done = new ArrayList<>();
        for (ChatModels.Task t : tasks) (t.isRunning() ? running : done).add(t);
        Collections.sort(running, (a, b) -> Long.compare(a.startedAt, b.startedAt));
        Collections.sort(done, (a, b) -> Long.compare(
            b.endedAt > 0 ? b.endedAt : b.startedAt, a.endedAt > 0 ? a.endedAt : a.startedAt));
        running.addAll(done);
        return running;
    }

    /** The label of a kind in the sheet and the pill's description. */
    @NonNull
    static String kindLabel(@NonNull String kind) {
        switch (kind) {
            case "agent": return "agent";
            case "monitor": return "monitor";
            default: return "shell";
        }
    }

    /** True when {@code current} (as the daemon names the model) is the entry {@code option} offers. */
    static boolean isCurrent(@Nullable String current, @NonNull ChatModels.ModelOption option) {
        return current != null && (current.equalsIgnoreCase(option.id)
            || shortModel(current).equals(shortModel(option.id)));
    }
}
