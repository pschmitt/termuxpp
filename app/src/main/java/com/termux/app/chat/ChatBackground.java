package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * What is beside the agent, its panels and its background tasks, as the header's one button counts it and as its
 * list orders it. The same as in tmux-harness's web UI ({@code BackgroundButton.svelte}, {@code TaskList.svelte}).
 * Pure, so it is unit tested.
 */
final class ChatBackground {
    private ChatBackground() { }

    /** How long after the last task ended the button stays, when there is no panel. */
    static final long RECENT_MS = 10 * 60_000L;

    /** How a panel does. */
    enum Status {
        RUNNING, DONE, FAILED,
        /** A log whose command ended without a known exit status. */
        ENDED,
        /** A diff, image or file: nothing runs. */
        NONE
    }

    @NonNull
    static Status status(@NonNull ChatModels.Panel p) {
        if (p.isLog()) {
            if (p.running) return Status.RUNNING;
            if (p.exitStatus == null) return Status.ENDED;
            return p.exitStatus == 0 ? Status.DONE : Status.FAILED;
        }
        if (!ChatModels.Panel.PROGRESS.equals(p.kind)) return Status.NONE;
        if (p.progress != null && p.progress.current < 0) return Status.DONE;
        return p.running ? Status.RUNNING : Status.FAILED;
    }

    /** What the header's button shows. */
    static final class Summary {
        /** There is something to open. */
        final boolean shown;
        /** Running tasks and panels. */
        final int running;
        /** A panel has failed. */
        final boolean failed;
        /** The first progress panel that runs; null with none. */
        @Nullable final ChatModels.PanelProgress progress;
        /** When the button goes by itself (Unix ms); 0: not by time. */
        final long goesAt;

        private Summary(boolean shown, int running, boolean failed, @Nullable ChatModels.PanelProgress progress,
                        long goesAt) {
            this.shown = shown;
            this.running = running;
            this.failed = failed;
            this.progress = progress;
            this.goesAt = goesAt;
        }

        /** What a screen reader says. */
        @NonNull
        String description() {
            StringBuilder says = new StringBuilder();
            if (running > 0) says.append(running).append(" running");
            if (progress != null) {
                says.append(says.length() > 0 ? ", " : "").append("step ")
                    .append(Math.min(progress.finishedCount() + 1, progress.steps.size()))
                    .append(" of ").append(progress.steps.size());
            }
            if (failed) says.append(says.length() > 0 ? ", " : "").append("a panel has failed");
            return "Panels and background tasks" + (says.length() > 0 ? ": " + says : "");
        }
    }

    @NonNull
    static Summary summary(@NonNull List<ChatModels.Panel> panels, @NonNull List<ChatModels.Task> tasks, long nowMs) {
        int running = ChatActivityFormat.running(tasks);
        boolean failed = false;
        ChatModels.PanelProgress progress = null;
        for (ChatModels.Panel p : panels) {
            Status s = status(p);
            if (s == Status.RUNNING) running++;
            if (s == Status.FAILED) failed = true;
            if (s == Status.RUNNING && progress == null && p.progress != null && !p.progress.steps.isEmpty()) {
                progress = p.progress;
            }
        }
        long ended = 0;
        for (ChatModels.Task t : tasks) ended = Math.max(ended, t.endedAt);
        boolean recent = ended > 0 && nowMs - ended < RECENT_MS;
        boolean forGood = !panels.isEmpty() || running > 0;
        return new Summary(forGood || recent, running, failed, progress, !forGood && recent ? ended + RECENT_MS : 0);
    }

    /** One row of the list: a panel, a task, or the "Show N finished" line. */
    static final class Entry {
        @Nullable final ChatModels.Panel panel;
        @Nullable final ChatModels.Task task;
        /** The fold line: how many tasks have finished; 0 for the other rows. */
        final int finished;

        private Entry(@Nullable ChatModels.Panel panel, @Nullable ChatModels.Task task, int finished) {
            this.panel = panel;
            this.task = task;
            this.finished = finished;
        }
    }

    /**
     * Running and failed panels, running tasks (the longest first), the other panels, then the finished tasks
     * (the latest first) behind their fold line; {@code unfolded}: they are listed.
     */
    @NonNull
    static List<Entry> entries(@NonNull List<ChatModels.Panel> panels, @NonNull List<ChatModels.Task> tasks,
                               boolean unfolded) {
        List<Entry> out = new ArrayList<>();
        List<Entry> calm = new ArrayList<>();
        for (ChatModels.Panel p : panels) {
            Status s = status(p);
            (s == Status.RUNNING || s == Status.FAILED ? out : calm).add(new Entry(p, null, 0));
        }
        List<ChatModels.Task> over = new ArrayList<>();
        for (ChatModels.Task t : ChatActivityFormat.ordered(tasks)) {
            if (t.isRunning()) out.add(new Entry(null, t, 0));
            else over.add(t);
        }
        out.addAll(calm);
        if (!over.isEmpty()) {
            out.add(new Entry(null, null, over.size()));
            if (unfolded) for (ChatModels.Task t : over) out.add(new Entry(null, t, 0));
        }
        return out;
    }

    /** {@code Running · 1 of 3 · Copy}, {@code Failed · Log}, {@code Diff}. */
    @NonNull
    static String panelDetail(@NonNull ChatModels.Panel p) {
        List<String> parts = new ArrayList<>();
        switch (status(p)) {
            case RUNNING: parts.add("Running"); break;
            case DONE: parts.add("Done"); break;
            case FAILED: parts.add("Failed"); break;
            case ENDED: parts.add("Ended"); break;
            default: break;
        }
        if (ChatModels.Panel.PROGRESS.equals(p.kind)) {
            ChatModels.PanelProgress progress = p.progress;
            if (progress != null) {
                parts.add(progress.finishedCount() + " of " + progress.steps.size());
                if (progress.current >= 0 && progress.current < progress.steps.size()) {
                    String step = progress.steps.get(progress.current).label;
                    if (!step.isEmpty()) parts.add(step);
                }
            }
        } else {
            parts.add(ChatModels.Panel.DIFF.equals(p.kind) ? "Diff" : ChatModels.Panel.IMAGE.equals(p.kind) ? "Image"
                : ChatModels.Panel.FILE.equals(p.kind) ? "File" : "Log");
        }
        return String.join(" · ", parts);
    }

    /** {@code 7}, or {@code work:7} outside the tmux session {@code main}. */
    @NonNull
    static String windowPlace(@NonNull String tmuxSessionName, @NonNull String tmuxSession, int windowIndex) {
        String name = !tmuxSessionName.isEmpty() ? tmuxSessionName : tmuxSession;
        // "$1" is tmux's id of a session, which says nothing
        if (name.isEmpty() || "main".equals(name) || name.startsWith("$")) return String.valueOf(windowIndex);
        return name + ":" + windowIndex;
    }
}
