package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Text for the model chip and the list of panels and tasks of Chat View; pure, so it is unit tested. */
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

    @NonNull
    static String showFinishedLabel(int count, boolean expanded) {
        return (expanded ? "Hide " : "Show ") + count + " finished";
    }

    private static final Pattern EXIT = Pattern.compile("(?i)\\bexit(?:ed)?(?:\\s+with)?(?:\\s+code)?\\s*[:=]?\\s*(-?\\d+)");

    /** {@code exit 1} when {@code detail} reports an exit code, else null. */
    @Nullable
    static String exitInfo(@Nullable String detail) {
        if (detail == null) return null;
        Matcher m = EXIT.matcher(detail);
        return m.find() ? "exit " + m.group(1) : null;
    }

    /** What a status is called to the user: {@code Done} for {@code completed}. */
    @NonNull
    static String stateWord(@NonNull String status) {
        switch (status) {
            case "completed": return "Done";
            case "killed": return "Stopped";
            case "failed": return "Failed";
            case "running": return "Running";
            default: return status;
        }
    }

    /**
     * The secondary line of a row: {@code Running · 2m 13s}, {@code Done · 41s}, {@code Failed · exit 1 · 4s};
     * a subagent also names its type (the task's detail).
     */
    @NonNull
    static String stateLine(@NonNull ChatModels.Task task, long nowMs) {
        StringBuilder sb = new StringBuilder(stateWord(task.status));
        String exit = "failed".equals(task.status) ? exitInfo(task.detail) : null;
        if (exit != null) sb.append(" · ").append(exit);
        String time = elapsed(task, nowMs);
        if (!time.isEmpty()) sb.append(" · ").append(time);
        if ("agent".equals(task.kind) && task.detail != null && !task.detail.isEmpty()) {
            sb.append(" · ").append(task.detail);
        }
        return sb.toString();
    }

    /** True when a tap on the row opens something: a subagent's read-only transcript. */
    static boolean opensTranscript(@NonNull ChatModels.Task task) {
        return task.transcript != null;
    }

    /** True for commands and monitors, whose row copies the command on a long press. */
    static boolean copyable(@NonNull ChatModels.Task task) {
        return !"agent".equals(task.kind);
    }

    /** The label of a kind. */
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
