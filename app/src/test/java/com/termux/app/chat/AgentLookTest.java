package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

/** The agent variant, label and colour that the daemon sends with sessions, and its {@code /v1/agents}. */
public class AgentLookTest {
    private static final String BASE = "\"id\":\"s1\",\"agent\":\"claude\",\"tmuxSession\":\"m\",\"windowId\":\"@1\","
        + "\"windowIndex\":1,\"windowName\":\"w\",\"paneId\":\"%1\",\"cwd\":\"/x\"";

    private static ChatModels.Session session(String extra) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject("{" + BASE + (extra.isEmpty() ? "" : "," + extra) + "}"));
    }

    @Test
    public void sessionsOfOlderDaemonsHaveNoLook() throws Exception {
        ChatModels.Session s = session("");
        assertNull(s.look);
        assertEquals("claude", s.agentLabel());
        assertEquals("claude", s.agentVariant());
        assertNull(s.agentColor());
    }

    @Test
    public void sessionsCarryTheDaemonsLook() throws Exception {
        ChatModels.Session s = session(
            "\"agentId\":\"claude-work\",\"label\":\"Claude Work\",\"icon\":\"X\",\"color\":\"#af87ff\"");
        assertEquals("Claude Work", s.agentLabel());
        assertEquals("claude-work", s.agentVariant());
        assertEquals("X", s.look.icon);
        assertEquals(Integer.valueOf(0xFFAF87FF), s.agentColor());
        // the kind is still the transcript parser's
        assertEquals("claude", s.agent);
    }

    @Test
    public void partialLooksFallBackPerField() throws Exception {
        ChatModels.Session s = session("\"agentId\":\"codex\"");
        assertEquals("codex", s.agentVariant());
        assertEquals("claude", s.agentLabel());
        assertNull(s.agentColor());
        // a malformed colour is ignored, the rest stays
        ChatModels.Session bad = session("\"label\":\"L\",\"color\":\"purple\"");
        assertEquals("L", bad.agentLabel());
        assertNull(bad.agentColor());
    }

    @Test
    public void theLookSurvivesRetaggingTheEndpoint() throws Exception {
        ChatModels.Session s = session("\"label\":\"L\"").withEndpoint("h", "unix:///s");
        assertEquals("L", s.agentLabel());
        assertEquals("h", s.host);
    }

    @Test
    public void colours() {
        assertEquals(Integer.valueOf(0xFF010203), ChatModels.AgentLook.parseColor("#010203"));
        assertEquals(Integer.valueOf(0x80010203), ChatModels.AgentLook.parseColor("#80010203"));
        assertNull(ChatModels.AgentLook.parseColor("010203"));
        assertNull(ChatModels.AgentLook.parseColor("#01020"));
        assertNull(ChatModels.AgentLook.parseColor("#zzzzzz"));
        assertNull(ChatModels.AgentLook.parseColor(null));
    }

    @Test
    public void streamFramesUpdateTheLook() {
        HostSessionList list = new HostSessionList();
        String plain = "{" + BASE + "}";
        assertTrue(list.apply("{\"type\":\"snapshot\",\"host\":\"h\",\"sessions\":[" + plain + "]}"));
        assertNull(list.sessions("u").get(0).look);
        String tagged = "{" + BASE + ",\"agentId\":\"claude-work\",\"label\":\"Work\",\"color\":\"#af87ff\"}";
        assertTrue("a changed look is a change",
            list.apply("{\"type\":\"session.updated\",\"session\":" + tagged + "}"));
        assertEquals("Work", list.sessions("u").get(0).agentLabel());
        assertFalse(list.apply("{\"type\":\"session.updated\",\"session\":" + tagged + "}"));
    }

    @Test
    public void parsesTheHostsAgents() throws Exception {
        JSONObject body = new JSONObject("{\"agents\":["
            + "{\"id\":\"claude\",\"kind\":\"claude\",\"label\":\"Claude\",\"color\":\"#f5a582\",\"command\":\"claude\"},"
            + "{\"id\":\"team\",\"kind\":\"Codex\",\"command\":\"codex-team\",\"icon\":\"T\"},"
            + "{\"id\":\"nocommand\",\"kind\":\"claude\"},"
            + "{\"kind\":\"claude\",\"command\":\"x\"}]}");
        List<ChatClient.HostAgent> agents = ChatClient.HostAgent.listFromJson(body);
        assertEquals(2, agents.size());
        assertEquals(Integer.valueOf(0xFFF5A582), agents.get(0).color);
        assertEquals("team", agents.get(1).id);
        assertEquals("codex", agents.get(1).kind);
        assertEquals("team", agents.get(1).label);
        assertEquals("T", agents.get(1).icon);
        assertNull(agents.get(1).color);
        assertTrue(ChatClient.HostAgent.listFromJson(new JSONObject("{}")).isEmpty());
        assertTrue(ChatClient.HostAgent.listFromJson(null).isEmpty());
    }

    private static List<ChatClient.HostAgent> hostAgents() throws Exception {
        return ChatClient.HostAgent.listFromJson(new JSONObject("{\"agents\":["
            + "{\"id\":\"claude\",\"kind\":\"claude\",\"label\":\"Claude\",\"command\":\"claude\"},"
            + "{\"id\":\"claude-work\",\"kind\":\"claude\",\"label\":\"Work (host)\",\"color\":\"#af87ff\","
            + "\"command\":\"claude-w\"},"
            + "{\"id\":\"team\",\"kind\":\"codex\",\"label\":\"Team\",\"command\":\"codex-team\"}]}"));
    }

    @Test
    public void withoutAHostTheBuiltInAgentsAreOffered() {
        List<ChatNewSessionSheet.AgentOption> agents = ChatNewSessionSheet.resolveAgents(null, null);
        assertEquals(4, agents.size());
        assertEquals("claude", agents.get(0).id);
        assertEquals(agents.size(), ChatNewSessionSheet.resolveAgents(null, java.util.Collections.emptyList()).size());
    }

    @Test
    public void theHostsAgentsReplaceTheBuiltInOnesAndTheSettingWins() throws Exception {
        List<ChatNewSessionSheet.AgentOption> agents = ChatNewSessionSheet.resolveAgents(null, hostAgents());
        assertEquals(3, agents.size());
        assertEquals("claude-work", agents.get(1).id);
        assertEquals("Work (host)", agents.get(1).label);
        assertEquals("claude-w", agents.get(1).command);
        assertEquals(Integer.valueOf(0xFFAF87FF), agents.get(1).color);
        assertEquals("codex", agents.get(2).kind);
        assertEquals("codex-team", agents.get(2).command);

        String setting = "[{\"id\":\"claude-work\",\"label\":\"Mine\",\"command\":\"my-claude\"},"
            + "{\"id\":\"claude\",\"enabled\":false},{\"id\":\"local-only\",\"kind\":\"codex\",\"command\":\"lo\"}]";
        agents = ChatNewSessionSheet.resolveAgents(setting, hostAgents());
        assertEquals(3, agents.size());
        assertEquals("claude-work", agents.get(0).id);
        assertEquals("Mine", agents.get(0).label);
        assertEquals("my-claude", agents.get(0).command);
        // fields the setting leaves out come from the host
        assertEquals("claude", agents.get(0).kind);
        assertEquals(Integer.valueOf(0xFFAF87FF), agents.get(0).color);
        assertEquals("team", agents.get(1).id);
        assertEquals("local-only", agents.get(2).id);
    }
}
