package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.json.JSONObject;
import org.junit.Test;

public class ChatActivityTest {
    private static final String TASKS = "[{\"id\":\"t1\",\"kind\":\"shell\",\"label\":\"make test\","
        + "\"status\":\"running\",\"startedAt\":1000},"
        + "{\"id\":\"t2\",\"kind\":\"agent\",\"label\":\"Survey\",\"detail\":\"general-purpose\","
        + "\"status\":\"completed\",\"startedAt\":2000,\"endedAt\":65000,\"transcript\":\"a1b2\"},"
        + "{\"label\":\"no id\"}]";

    private static String session(String extra) {
        return "{\"id\":\"s\",\"agent\":\"claude\",\"tmuxSession\":\"m\",\"windowId\":\"@1\",\"windowIndex\":1,"
            + "\"windowName\":\"w\",\"paneId\":\"%1\",\"cwd\":\"/x\"" + extra + "}";
    }

    @Test
    public void sessionWithoutNewFieldsHasNoModelAndNoTasks() throws Exception {
        ChatModels.Session s = ChatModels.Session.fromJson(new JSONObject(session("")));
        assertNull(s.model);
        assertTrue(s.tasks.isEmpty());
    }

    @Test
    public void sessionParsesModelAndTasks() throws Exception {
        ChatModels.Session s = ChatModels.Session.fromJson(
            new JSONObject(session(",\"model\":\"claude-opus-4-7\",\"tasks\":" + TASKS)));
        assertEquals("claude-opus-4-7", s.model);
        assertEquals(2, s.tasks.size());
        ChatModels.Task shell = s.tasks.get(0);
        assertEquals("shell", shell.kind);
        assertTrue(shell.isRunning());
        assertEquals(0, shell.endedAt);
        assertNull(shell.transcript);
        ChatModels.Task agent = s.tasks.get(1);
        assertEquals("general-purpose", agent.detail);
        assertEquals("a1b2", agent.transcript);
        assertEquals(65000, agent.endedAt);
        // The endpoint tag keeps both
        ChatModels.Session tagged = s.withEndpoint("h", "unix:///x");
        assertEquals("claude-opus-4-7", tagged.model);
        assertEquals(s.tasks, tagged.tasks);
    }

    @Test
    public void hostSessionListNoticesModelAndTaskChanges() throws Exception {
        HostSessionList list = new HostSessionList();
        String snap = "{\"type\":\"snapshot\",\"sessions\":[" + session(",\"model\":\"a\"") + "]}";
        assertTrue(list.apply(snap));
        assertFalse(list.apply(snap));
        assertTrue(list.apply("{\"type\":\"session.updated\",\"session\":" + session(",\"model\":\"b\"") + "}"));
        assertTrue(list.apply("{\"type\":\"session.updated\",\"session\":"
            + session(",\"model\":\"b\",\"tasks\":" + TASKS + "}") + "}"));
        assertFalse(list.apply("{\"type\":\"session.updated\",\"session\":"
            + session(",\"model\":\"b\",\"tasks\":" + TASKS + "}") + "}"));
        assertEquals("b", list.sessions(null).get(0).model);
        assertEquals(2, list.sessions(null).get(0).tasks.size());
    }

    @Test
    public void agentsCarryModels() throws Exception {
        JSONObject body = new JSONObject("{\"agents\":[{\"id\":\"claude\",\"kind\":\"claude\",\"command\":\"claude\","
            + "\"models\":[{\"id\":\"opus\",\"label\":\"Opus\"},{\"id\":\"sonnet\"},{\"label\":\"x\"}]},"
            + "{\"id\":\"codex\",\"kind\":\"codex\",\"command\":\"codex\"}]}");
        List<ChatClient.HostAgent> agents = ChatClient.HostAgent.listFromJson(body);
        assertEquals(2, agents.size());
        assertEquals(2, agents.get(0).models.size());
        assertEquals("Opus", agents.get(0).models.get(0).label);
        assertEquals("sonnet", agents.get(0).models.get(1).label);
        assertTrue(agents.get(1).models.isEmpty());
        assertEquals("claude", ChatClient.agentFor(agents, "claude", "claude").id);
        assertEquals("codex", ChatClient.agentFor(agents, "gem", "codex").id);
        assertNull(ChatClient.agentFor(agents, "x", "agy"));
    }

    @Test
    public void requestBodies() throws Exception {
        assertEquals("opus", ChatClient.modelBody(" opus ").getString("model"));
        JSONObject plain = ChatClient.createBody("claude", null, "~", null, "claude", null);
        assertFalse(plain.has("model"));
        assertEquals("claude", plain.getString("agentId"));
        JSONObject withModel = ChatClient.createBody("codex", null, "~", null, "codex", " gpt-5.5 ");
        assertEquals("gpt-5.5", withModel.getString("model"));
    }

    @Test
    public void taskItemsPage() throws Exception {
        JSONObject page = new JSONObject("{\"items\":[{\"id\":\"a-1\",\"kind\":\"assistant\",\"markdown\":\"hi\"},"
            + "{\"kind\":\"bogus\"}],\"nextCursor\":10,\"total\":60}");
        ChatClient.ItemsPage parsed = ChatClient.ItemsPage.fromJson(page);
        assertEquals(1, parsed.items.size());
        assertEquals(Integer.valueOf(10), parsed.nextCursor);
        assertNull(ChatClient.ItemsPage.fromJson(new JSONObject("{\"items\":[]}")).nextCursor);
    }

    @Test
    public void modelsAreShortened() {
        assertEquals("opus 4.7", ChatActivityFormat.shortModel("claude-opus-4-7"));
        assertEquals("sonnet 5.5", ChatActivityFormat.shortModel("claude-sonnet-5-5"));
        assertEquals("haiku 4.5", ChatActivityFormat.shortModel("claude-haiku-4-5-20251001"));
        assertEquals("opus 4", ChatActivityFormat.shortModel("claude-opus-4-20250514"));
        assertEquals("opus 4.7", ChatActivityFormat.shortModel("claude-opus-4-7[1m]"));
        assertEquals("sonnet 3.5", ChatActivityFormat.shortModel("claude-3-5-sonnet-20241022"));
        assertEquals("opus", ChatActivityFormat.shortModel("opus"));
        assertEquals("gpt-5.5", ChatActivityFormat.shortModel("gpt-5.5"));
        assertEquals("gpt-5.5", ChatActivityFormat.shortModel("openai/gpt-5.5"));
        assertEquals("some-model", ChatActivityFormat.shortModel("Some-Model"));
    }

    @Test
    public void durationsAndOrdering() {
        assertEquals("45s", ChatActivityFormat.duration(45_000));
        assertEquals("12m", ChatActivityFormat.duration(12 * 60_000));
        assertEquals("1h 05m", ChatActivityFormat.duration(65 * 60_000));
        assertEquals("2d 3h", ChatActivityFormat.duration((51 * 3600L) * 1000));
        assertEquals("0s", ChatActivityFormat.duration(-5));

        ChatModels.Task run1 = new ChatModels.Task("r1", "shell", "a", null, "running", 5000, 0, null);
        ChatModels.Task run0 = new ChatModels.Task("r0", "agent", "b", null, "running", 1000, 0, null);
        ChatModels.Task doneOld = new ChatModels.Task("d1", "shell", "c", null, "completed", 100, 200, null);
        ChatModels.Task doneNew = new ChatModels.Task("d2", "shell", "d", null, "failed", 100, 900, null);
        List<ChatModels.Task> all = new ArrayList<>(Arrays.asList(doneOld, run1, doneNew, run0));
        List<String> ids = new ArrayList<>();
        for (ChatModels.Task t : ChatActivityFormat.ordered(all)) ids.add(t.id);
        assertEquals(Arrays.asList("r0", "r1", "d2", "d1"), ids);
        assertEquals(2, ChatActivityFormat.running(all));
        assertEquals(1, ChatActivityFormat.running(all, "agent"));
        assertEquals(0, ChatActivityFormat.running(Collections.emptyList()));
        assertEquals("4s", ChatActivityFormat.elapsed(run1, 9000));
        assertEquals("0s", ChatActivityFormat.elapsed(doneNew, 1_000_000));
        assertEquals("", ChatActivityFormat.elapsed(
            new ChatModels.Task("x", "shell", "x", null, "running", 0, 0, null), 5));
    }

    @Test
    public void currentModelMatchesOptionsByShortName() {
        ChatModels.ModelOption opus = new ChatModels.ModelOption("opus", "Opus");
        ChatModels.ModelOption full = new ChatModels.ModelOption("claude-opus-4-7", "Opus 4.7");
        assertTrue(ChatActivityFormat.isCurrent("opus", opus));
        assertTrue(ChatActivityFormat.isCurrent("claude-opus-4-7", full));
        assertFalse(ChatActivityFormat.isCurrent("claude-sonnet-5-5", full));
        assertFalse(ChatActivityFormat.isCurrent(null, opus));
    }

    private static ChatModels.Task task(String id, String kind, String status, long start, long end, String detail,
                                        String transcript) {
        return new ChatModels.Task(id, kind, id, detail, status, start, end, transcript);
    }

    @Test
    public void sectionsGroupByKindAndSort() {
        List<ChatModels.Task> all = Arrays.asList(
            task("sh-old", "shell", "completed", 100, 200, null, null),
            task("sh-run2", "shell", "running", 500, 0, null, null),
            task("ag-done", "agent", "completed", 100, 300, "Explore", "t1"),
            task("sh-run1", "shell", "running", 400, 0, null, null),
            task("sh-fail", "shell", "failed", 100, 900, "exit 2", null),
            task("mon", "monitor", "completed", 100, 150, null, null),
            task("odd", "bogus", "killed", 100, 120, null, null));
        List<ChatActivityFormat.Section> sections = ChatActivityFormat.sections(all);
        assertEquals(3, sections.size());
        assertEquals("agent", sections.get(0).kind);
        assertEquals("shell", sections.get(1).kind);
        assertEquals("monitor", sections.get(2).kind);
        ChatActivityFormat.Section shells = sections.get(1);
        assertEquals("sh-run1", shells.running.get(0).id);
        assertEquals("sh-run2", shells.running.get(1).id);
        assertEquals("sh-fail", shells.finished.get(0).id);
        assertEquals("sh-old", shells.finished.get(1).id);
        assertEquals("odd", shells.finished.get(2).id);
        assertEquals(5, shells.count());
        assertEquals(3, shells.finished.size());
        assertTrue(shells.hasFinished());
        assertEquals("Subagents", ChatActivityFormat.sectionTitle("agent"));
        assertEquals("Background commands", ChatActivityFormat.sectionTitle("shell"));
        assertEquals("Monitors", ChatActivityFormat.sectionTitle("monitor"));
    }

    @Test
    public void emptySectionsAreLeftOut() {
        assertTrue(ChatActivityFormat.sections(Collections.emptyList()).isEmpty());
        List<ChatActivityFormat.Section> only = ChatActivityFormat.sections(Arrays.asList(
            task("m", "monitor", "running", 1, 0, null, null)));
        assertEquals(1, only.size());
        assertFalse(only.get(0).hasFinished());
    }

    @Test
    public void summaryAndLabels() {
        assertEquals("", ChatActivityFormat.summary(Collections.emptyList()));
        assertEquals("1 running", ChatActivityFormat.summary(Arrays.asList(
            task("a", "shell", "running", 1, 0, null, null))));
        assertEquals("2 finished", ChatActivityFormat.summary(Arrays.asList(
            task("a", "shell", "failed", 1, 2, null, null), task("b", "agent", "killed", 1, 2, null, null))));
        assertEquals("2 running · 5 finished", ChatActivityFormat.summary(Arrays.asList(
            task("a", "shell", "running", 1, 0, null, null), task("b", "agent", "running", 1, 0, null, null),
            task("c", "shell", "completed", 1, 2, null, null), task("d", "shell", "completed", 1, 2, null, null),
            task("e", "shell", "completed", 1, 2, null, null), task("f", "shell", "completed", 1, 2, null, null),
            task("g", "shell", "failed", 1, 2, null, null))));
        assertEquals("Show 3 finished", ChatActivityFormat.showFinishedLabel(3, false));
        assertEquals("Hide 3 finished", ChatActivityFormat.showFinishedLabel(3, true));
    }

    @Test
    public void stateLines() {
        long now = 1_000_000;
        assertEquals("running · 2m", ChatActivityFormat.stateLine(
            task("a", "shell", "running", now - 133_000, 0, null, null), now));
        assertEquals("done · 41s", ChatActivityFormat.stateLine(
            task("a", "shell", "completed", 1000, 42_000, null, null), now));
        assertEquals("failed · exit 1 · 4s", ChatActivityFormat.stateLine(
            task("a", "shell", "failed", 1000, 5000, "exit 1", null), now));
        assertEquals("killed · 3s", ChatActivityFormat.stateLine(
            task("a", "shell", "killed", 1000, 4000, null, null), now));
        assertEquals("running", ChatActivityFormat.stateLine(
            task("a", "shell", "running", 0, 0, null, null), now));
        assertEquals("done · 9s · Explore", ChatActivityFormat.stateLine(
            task("a", "agent", "completed", 1000, 10_000, "Explore", "t"), now));
        assertEquals("exit 137", ChatActivityFormat.exitInfo("exited with code 137"));
        assertEquals("exit -1", ChatActivityFormat.exitInfo("Exit code: -1"));
        assertNull(ChatActivityFormat.exitInfo("general-purpose"));
        assertNull(ChatActivityFormat.exitInfo(null));
    }

    @Test
    public void clickability() {
        assertTrue(ChatActivityFormat.opensTranscript(task("a", "agent", "running", 1, 0, null, "t")));
        assertFalse(ChatActivityFormat.opensTranscript(task("a", "agent", "running", 1, 0, null, null)));
        assertFalse(ChatActivityFormat.opensTranscript(task("a", "shell", "running", 1, 0, null, null)));
        assertTrue(ChatActivityFormat.copyable(task("a", "shell", "running", 1, 0, null, null)));
        assertTrue(ChatActivityFormat.copyable(task("a", "monitor", "running", 1, 0, null, null)));
        assertFalse(ChatActivityFormat.copyable(task("a", "agent", "running", 1, 0, null, "t")));
    }
}
