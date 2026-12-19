package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

public class ChatPermissionModeTest {
    private static ChatModels.Session session(String extra) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject("{\"id\":\"s\",\"agent\":\"claude\"" + extra + "}"));
    }

    @Test
    public void sessionCarriesModeAndHooks() throws Exception {
        ChatModels.Session s = session(",\"permissionMode\":\"acceptEdits\",\"hooks\":\"missing\"");
        assertEquals("acceptEdits", s.permissionMode);
        assertEquals("missing", s.hooks);
        ChatModels.Session tagged = s.withEndpoint("h", "u").withId("t").withWindowIndex(4);
        assertEquals("acceptEdits", tagged.permissionMode);
        assertEquals("missing", tagged.hooks);
    }

    @Test
    public void absentForOtherAgents() throws Exception {
        ChatModels.Session s = session("");
        assertNull(s.permissionMode);
        assertNull(s.hooks);
        assertNull(session(",\"permissionMode\":\"\"").permissionMode);
    }

    @Test
    public void sessionListSeesModeChanges() throws Exception {
        HostSessionList list = new HostSessionList();
        String base = "\"id\":\"s\",\"agent\":\"claude\",\"tmuxSession\":\"m\",\"windowId\":\"@1\",\"paneId\":\"%1\",\"cwd\":\"/\"";
        assertTrue(list.apply("{\"type\":\"snapshot\",\"sessions\":[{" + base + ",\"permissionMode\":\"default\"}]}"));
        assertTrue(list.apply("{\"type\":\"session.updated\",\"session\":{" + base + ",\"permissionMode\":\"plan\"}}"));
        assertFalse(list.apply("{\"type\":\"session.updated\",\"session\":{" + base + ",\"permissionMode\":\"plan\"}}"));
        assertTrue(list.apply("{\"type\":\"session.updated\",\"session\":{" + base
            + ",\"permissionMode\":\"plan\",\"hooks\":\"missing\"}}"));
        assertEquals("plan", list.sessions(null).get(0).permissionMode);
        assertEquals("missing", list.sessions(null).get(0).hooks);
    }

    @Test
    public void labelsMapEveryDaemonMode() {
        assertEquals("Default", ChatPermissionMode.fromId("default").chipLabel);
        assertEquals("Accept edits", ChatPermissionMode.fromId("acceptEdits").chipLabel);
        assertEquals("Plan", ChatPermissionMode.fromId("plan").chipLabel);
        assertEquals("Auto", ChatPermissionMode.fromId("auto").chipLabel);
        assertEquals("Bypass", ChatPermissionMode.fromId("bypassPermissions").chipLabel);
        assertFalse(ChatPermissionMode.BYPASS.warning);
        assertFalse(ChatPermissionMode.AUTO.warning);
        assertEquals(5, ChatPermissionMode.values().length);
    }

    @Test
    public void unknownModesStayUnknown() {
        assertNull(ChatPermissionMode.fromId("dontAsk"));
        assertNull(ChatPermissionMode.fromId(null));
        assertEquals("dontAsk", ChatPermissionMode.labelFor("dontAsk"));
        assertEquals("", ChatPermissionMode.labelFor(null));
    }

    @Test
    public void requestAndSuccessBodies() throws Exception {
        assertEquals("plan", ChatPermissionMode.body("plan").getString("mode"));
        assertEquals("auto", ChatPermissionMode.reachedMode("{\"mode\":\"auto\"}"));
        assertNull(ChatPermissionMode.reachedMode(""));
        assertNull(ChatPermissionMode.reachedMode("ok"));
    }

    @Test
    public void busyRefusalSaysSo() {
        ChatPermissionMode.Refusal r = ChatPermissionMode.refusal(409, "");
        assertEquals("Agent is busy — try when it's idle", r.message);
        assertNull(r.reachedMode);
    }

    @Test
    public void refusalUsesTheDaemonsReasonAndReachedMode() {
        ChatPermissionMode.Refusal r = ChatPermissionMode.refusal(409,
            "{\"error\":\"could not reach auto\",\"mode\":\"acceptEdits\"}");
        assertEquals("could not reach auto. Now in Accept edits", r.message);
        assertEquals("acceptEdits", r.reachedMode);
        assertEquals("a dialog is open", ChatPermissionMode.refusal(409, "{\"error\":\"a dialog is open\"}").message);
        assertEquals("plain reason", ChatPermissionMode.refusal(409, "plain reason").message);
    }

    @Test
    public void otherStatuses() {
        assertEquals("This agent does not support permission modes", ChatPermissionMode.refusal(501, "").message);
        assertEquals("The conversation is gone", ChatPermissionMode.refusal(404, "").message);
        assertEquals("unknown mode x", ChatPermissionMode.refusal(400, "{\"error\":\"unknown mode x\"}").message);
        assertEquals("HTTP 500", ChatPermissionMode.refusal(500, "").message);
    }
}
