package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class ChatSessionResolverTest {
    private static ChatModels.Session session(String id, String host, String pane) {
        return new ChatModels.Session(id, "claude", "main", "@1", 1, "w", pane, "/x", "idle", null, null, null,
            Collections.emptyList(), host, "unix:///s");
    }

    @Test
    public void replacedBodyNamesTheNewId() {
        assertEquals("exact-1", ChatSessionResolver.replacedBy("{\"error\":\"replaced\",\"replacedBy\":\"exact-1\"}"));
        assertNull(ChatSessionResolver.replacedBy("{\"error\":\"not found\"}"));
        assertNull(ChatSessionResolver.replacedBy("{\"error\":\"replaced\"}"));
        assertNull(ChatSessionResolver.replacedBy("session not found"));
        assertNull(ChatSessionResolver.replacedBy(""));
        assertNull(ChatSessionResolver.replacedBy(null));
    }

    @Test
    public void notFoundReasonOfAStreamHandshake() {
        assertTrue(ChatSessionResolver.isNotFoundReason("WebSocket upgrade rejected: HTTP/1.1 404 Not Found"));
        assertTrue(ChatSessionResolver.isNotFoundReason("HTTP 404"));
        assertFalse(ChatSessionResolver.isNotFoundReason("Connection closed"));
        assertFalse(ChatSessionResolver.isNotFoundReason(null));
    }

    @Test
    public void paneFallbackFindsTheOtherSessionOfTheSamePaneAndHost() {
        ChatModels.Session stale = session("guess", "h1", "%3");
        ChatModels.Session exact = session("exact", "h1.lan", "%3");
        List<ChatModels.Session> all = Arrays.asList(
            session("guess", "h1", "%3"), session("other", "h1", "%4"), session("same-pane-other-host", "h2", "%3"),
            exact);
        assertSame(exact, ChatSessionResolver.findByPane(all, stale));
    }

    @Test
    public void paneFallbackFindsNothingWhenGone() {
        ChatModels.Session stale = session("guess", "h1", "%3");
        assertNull(ChatSessionResolver.findByPane(Arrays.asList(session("a", "h1", "%4"), stale), stale));
        assertNull(ChatSessionResolver.findByPane(new ArrayList<>(), stale));
        assertNull(ChatSessionResolver.findByPane(Arrays.asList(session("a", "h1", "")), session("b", "h1", "")));
    }

    @Test
    public void containsMatchesIdAndHost() {
        List<ChatModels.Session> all = Arrays.asList(session("a", "h1", "%1"));
        assertTrue(ChatSessionResolver.contains(all, session("a", "h1", "%1")));
        assertFalse(ChatSessionResolver.contains(all, session("a", "h2", "%1")));
        assertFalse(ChatSessionResolver.contains(all, session("b", "h1", "%1")));
    }

    @Test
    public void workingElapsedPrefersTheDaemonsStateSince() {
        assertEquals(5000, ChatSessionResolver.workingSinceMs(5000, 9000, 9500));
    }

    @Test
    public void workingElapsedElseTheLaterOfLastPromptAndWhenSeen() {
        assertEquals(9500, ChatSessionResolver.workingSinceMs(0, 9000, 9500));
        assertEquals(9000, ChatSessionResolver.workingSinceMs(0, 9000, 0));
        assertEquals(9500, ChatSessionResolver.workingSinceMs(0, 0, 9500));
    }

    @Test
    public void indicatorCountsFromSinceNotFromAnOldPrompt() {
        ChatModels.Item old = new ChatModels.Item("u", ChatModels.Kind.USER, "2026-01-01T00:00:00Z", "hi", null,
            null, null, null, null, Collections.emptyList());
        List<ChatModels.Item> items = Collections.singletonList(old);
        long oldMs = ChatWorkingIndicator.parseTimestamp("2026-01-01T00:00:00Z");
        assertEquals(oldMs, ChatWorkingIndicator.compute("working", false, items).sinceMs);
        assertEquals(7000, ChatWorkingIndicator.compute("working", false, items, 7000, 8000).sinceMs);
        assertEquals(oldMs + 5000, ChatWorkingIndicator.compute("working", false, items, 0, oldMs + 5000).sinceMs);
        assertEquals(oldMs, ChatWorkingIndicator.compute("working", false, items, 0, 8000).sinceMs);
        assertNull(ChatWorkingIndicator.compute("idle", false, items, 7000, 8000));
    }

    @Test
    public void sessionJsonSinceIsSecondsOrMillis() throws Exception {
        assertEquals(1766063000000L, ChatModels.Session.sinceMs(new JSONObject("{\"since\":1766063000}")));
        assertEquals(1766063000123L, ChatModels.Session.sinceMs(new JSONObject("{\"since\":1766063000123}")));
        assertEquals(0, ChatModels.Session.sinceMs(new JSONObject("{}")));
        ChatModels.Session s = ChatModels.Session.fromJson(new JSONObject("{\"id\":\"a\",\"since\":1766063000}"));
        assertEquals(1766063000000L, s.stateSinceMs);
        assertEquals(1766063000000L, s.withId("b").stateSinceMs);
        assertEquals("b", s.withId("b").id);
    }

    private static ChatModels.Session inWindow(String id, String host, String window, String pane) {
        return new ChatModels.Session(id, "claude", "main", window, 1, "w", pane, "/x", "idle", null, null, null,
            Collections.emptyList(), host, "unix:///s");
    }

    @Test
    public void windowPickTakesTheConversationOfThatWindowOnThatHost() {
        ChatModels.Session want = inWindow("b", "h1", "@2", "%5");
        List<ChatModels.Session> all = Arrays.asList(
            inWindow("a", "h1", "@1", "%1"), inWindow("c", "h2", "@2", "%9"), want);
        assertSame(want, ChatSessionResolver.pickForWindow(all, "@2", "h1", null));
        assertSame(want, ChatSessionResolver.pickForWindow(all, "@2", "h1.lan", null));
    }

    @Test
    public void windowPickPrefersTheActivePaneElseTheFirst() {
        ChatModels.Session first = inWindow("a", "h1", "@2", "%5");
        ChatModels.Session active = inWindow("b", "h1", "@2", "%6");
        List<ChatModels.Session> all = Arrays.asList(first, active);
        assertSame(active, ChatSessionResolver.pickForWindow(all, "@2", "h1", "%6"));
        assertSame(first, ChatSessionResolver.pickForWindow(all, "@2", "h1", null));
        assertSame(first, ChatSessionResolver.pickForWindow(all, "@2", "h1", "%99"));
    }

    @Test
    public void windowPickIsNullWithoutAConversationSoTheCurrentOneStays() {
        List<ChatModels.Session> all = Arrays.asList(inWindow("a", "h1", "@1", "%1"));
        assertNull(ChatSessionResolver.pickForWindow(all, "@7", "h1", null));
        assertNull(ChatSessionResolver.pickForWindow(all, "@1", "h2", null));
        assertNull(ChatSessionResolver.pickForWindow(all, null, "h1", null));
        assertSame(all.get(0), ChatSessionResolver.pickForWindow(all, "@1", null, null));
    }

    @Test
    public void aConversationMovesAlongWhenItsHostIsReachedAnotherWay() {
        ChatModels.Session ssh = session("a", "h1", "%3");
        ChatModels.Session web = session("a", "h1.lan", "%3").withEndpoint("h1.lan", "gateway://h1");
        ChatModels.Session other = session("a", "h2", "%3").withEndpoint("h2", "gateway://h2");
        ChatModels.Session now = ChatSessionResolver.reachedAnew(Arrays.asList(other, web), ssh);
        assertEquals("gateway://h1 h1", now.endpointUrl + " " + now.host);
        assertEquals("unix:///s", ChatSessionResolver.reachedAnew(Arrays.asList(other, ssh), web).endpointUrl);
        assertNull(ChatSessionResolver.reachedAnew(Arrays.asList(web, ssh), ssh));
        assertNull(ChatSessionResolver.reachedAnew(Collections.singletonList(other), ssh));
    }
}
