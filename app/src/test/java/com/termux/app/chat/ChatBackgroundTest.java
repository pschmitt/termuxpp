package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** What the header's button counts and shows, the order of its list and the window of the header's second line. */
public class ChatBackgroundTest {
    private static final long NOW = 100_000_000L;
    private static final ChatModels.Panel RUNNING = new ChatModels.Panel("%1", "build", true, null);
    private static final ChatModels.Panel FAILED = new ChatModels.Panel("%2", "check", false, 1);
    private static final ChatModels.Panel DONE = new ChatModels.Panel("%3", "deploy", false, 0);
    private static final ChatModels.Panel DIFF = new ChatModels.Panel("%4", "git diff", true, null, "diff",
        "/s/a.diff", null);

    private static ChatModels.Panel progress(int current, boolean running) {
        return new ChatModels.Panel("%5", "Deploy", running, null, "progress", null, new ChatModels.PanelProgress(
            Arrays.asList(new ChatModels.PanelProgress.Step("Copy", 1, current < 0 ? 2 : 0),
                new ChatModels.PanelProgress.Step("Verify", 0, 0)), current));
    }

    private static ChatModels.Task task(String id, String status, long startedAt, long endedAt) {
        return new ChatModels.Task(id, "shell", id, null, status, startedAt, endedAt, null);
    }

    private static List<String> names(List<ChatBackground.Entry> entries) {
        List<String> out = new ArrayList<>();
        for (ChatBackground.Entry e : entries) {
            out.add(e.panel != null ? e.panel.paneId : e.task != null ? e.task.id : "fold " + e.finished);
        }
        return out;
    }

    @Test
    public void nothingShowsNothing() {
        ChatBackground.Summary s = ChatBackground.summary(Collections.emptyList(), Collections.emptyList(), NOW);
        assertFalse(s.shown);
        assertEquals(0, s.running);
        assertNull(s.progress);
    }

    @Test
    public void runningPanelsAndTasksAreCountedTogetherAndAFailedPanelIsMarked() {
        ChatBackground.Summary s = ChatBackground.summary(Arrays.asList(RUNNING, FAILED, DONE, DIFF),
            Arrays.asList(task("a", "running", 1, 0), task("b", "failed", 1, 2)), NOW);
        assertTrue(s.shown);
        assertEquals(2, s.running);
        assertTrue(s.failed);
        assertNull(s.progress);
        assertEquals("Panels and background tasks: 2 running, a panel has failed", s.description());
        assertFalse(ChatBackground.summary(Collections.singletonList(DONE), Collections.emptyList(), NOW).failed);
    }

    @Test
    public void aRunningProgressPanelHasItsBar() {
        ChatBackground.Summary s = ChatBackground.summary(Collections.singletonList(progress(0, true)),
            Collections.emptyList(), NOW);
        assertEquals(0, s.progress.current);
        assertEquals("Panels and background tasks: 1 running, step 1 of 2", s.description());
        assertNull(ChatBackground.summary(Collections.singletonList(progress(-1, true)),
            Collections.emptyList(), NOW).progress);
        assertEquals(ChatBackground.Status.FAILED, ChatBackground.status(progress(0, false)));
    }

    @Test
    public void finishedTasksKeepTheButtonForTenMinutes() {
        List<ChatModels.Task> recent = Collections.singletonList(task("a", "completed", 1, NOW - 60_000));
        ChatBackground.Summary s = ChatBackground.summary(Collections.emptyList(), recent, NOW);
        assertTrue(s.shown);
        assertEquals(NOW - 60_000 + ChatBackground.RECENT_MS, s.goesAt);
        assertFalse(ChatBackground.summary(Collections.emptyList(), recent, s.goesAt + 1).shown);
    }

    @Test
    public void theListHasWhatIsUrgentFirstAndTheFinishedTasksFolded() {
        List<ChatModels.Panel> panels = Arrays.asList(DIFF, FAILED, DONE, RUNNING);
        List<ChatModels.Task> tasks = Arrays.asList(task("new", "running", 500, 0), task("old", "running", 100, 0),
            task("first", "completed", 1, 10), task("last", "failed", 1, 20));
        assertEquals(Arrays.asList("%2", "%1", "old", "new", "%4", "%3", "fold 2"),
            names(ChatBackground.entries(panels, tasks, false)));
        assertEquals(Arrays.asList("%2", "%1", "old", "new", "%4", "%3", "fold 2", "last", "first"),
            names(ChatBackground.entries(panels, tasks, true)));
    }

    @Test
    public void aPanelsLineSaysItsStateAndKind() {
        assertEquals("Running · Log", ChatBackground.panelDetail(RUNNING));
        assertEquals("Failed · Log", ChatBackground.panelDetail(FAILED));
        assertEquals("Diff", ChatBackground.panelDetail(DIFF));
        assertEquals("Running · 0 of 2 · Copy", ChatBackground.panelDetail(progress(0, true)));
    }

    @Test
    public void theTmuxSessionIsNamedOnlyWhenItIsNotMain() {
        assertEquals("7", ChatBackground.windowPlace("main", "$0", 7));
        assertEquals("work:7", ChatBackground.windowPlace("work", "$1", 7));
        assertEquals("7", ChatBackground.windowPlace("", "$1", 7));
        assertEquals("dev:7", ChatBackground.windowPlace("", "dev", 7));
    }
}
