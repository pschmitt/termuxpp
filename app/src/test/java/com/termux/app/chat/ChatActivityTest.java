package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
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
        assertEquals(0, ChatActivityFormat.running(Collections.emptyList()));
        assertEquals("4s", ChatActivityFormat.elapsed(run1, 9000));
        assertEquals("0s", ChatActivityFormat.elapsed(doneNew, 1_000_000));
        assertEquals("", ChatActivityFormat.elapsed(
            new ChatModels.Task("x", "shell", "x", null, "running", 0, 0, null), 5));
    }

    private static ChatModels.ModelOption model(String id, String resolved) {
        return new ChatModels.ModelOption(id, id, resolved, Collections.emptyList());
    }

    @Test
    public void exactlyOneModelIsCurrent() {
        ChatModels.ModelOption opus = model("opus", "claude-opus-5-6");
        ChatModels.ModelOption wide = model("opus[1m]", "claude-opus-5-6[1m]");
        ChatModels.ModelOption older = model("claude-opus-5-5", null);
        java.util.List<ChatModels.ModelOption> list = Arrays.asList(opus, wide, older);
        assertSame(older, ChatEffort.current(list, "claude-opus-5-5"));
        assertSame(opus, ChatEffort.current(list, "claude-opus-5-6"));
        assertSame(wide, ChatEffort.current(list, "claude-opus-5-6[1m]"));
        assertSame(older, ChatEffort.current(list, "claude-opus-5-5[1m]"));
        assertSame(opus, ChatEffort.current(list, "opus"));
        // An alias that says what it stands for is not taken for another version
        assertNull(ChatEffort.current(list, "claude-opus-4-7"));
        assertNull(ChatEffort.current(list, null));
        // One that does not say is
        ChatModels.ModelOption vague = model("sonnet", null);
        assertSame(vague, ChatEffort.current(Arrays.asList(opus, vague), "claude-sonnet-5-6"));
        ChatModels.ModelOption hosted = model("anthropic/claude-haiku-5-5", null);
        assertSame(hosted, ChatEffort.current(Arrays.asList(opus, hosted), "claude-haiku-5-5"));
    }

    private static ChatModels.Task task(String id, String kind, String status, long start, long end, String detail,
                                        String transcript) {
        return new ChatModels.Task(id, kind, id, detail, status, start, end, transcript);
    }

    @Test
    public void stateLines() {
        long now = 1_000_000;
        assertEquals("Running · 2m", ChatActivityFormat.stateLine(
            task("a", "shell", "running", now - 133_000, 0, null, null), now));
        assertEquals("Done · 41s", ChatActivityFormat.stateLine(
            task("a", "shell", "completed", 1000, 42_000, null, null), now));
        assertEquals("Failed · exit 1 · 4s", ChatActivityFormat.stateLine(
            task("a", "shell", "failed", 1000, 5000, "exit 1", null), now));
        assertEquals("Stopped · 3s", ChatActivityFormat.stateLine(
            task("a", "shell", "killed", 1000, 4000, null, null), now));
        assertEquals("Running", ChatActivityFormat.stateLine(
            task("a", "shell", "running", 0, 0, null, null), now));
        assertEquals("Done · 9s · Explore", ChatActivityFormat.stateLine(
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
