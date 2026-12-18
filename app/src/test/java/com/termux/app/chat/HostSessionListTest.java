package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

public class HostSessionListTest {
    private static String session(String id, String pane, String state) {
        return "{\"id\":\"" + id + "\",\"agent\":\"claude\",\"tmuxSession\":\"main\",\"windowId\":\"@1\","
            + "\"windowIndex\":1,\"windowName\":\"w\",\"paneId\":\"" + pane + "\",\"cwd\":\"/x\","
            + (state == null ? "" : "\"state\":\"" + state + "\",") + "\"transcriptPath\":\"/t\",\"future\":{\"a\":1}}";
    }

    private static String snapshot(String host, String... sessions) {
        return "{\"type\":\"snapshot\",\"host\":\"" + host + "\",\"sessions\":[" + String.join(",", sessions) + "]}";
    }

    @Test
    public void notLiveBeforeSnapshot() {
        HostSessionList list = new HostSessionList();
        assertFalse(list.isLive());
        assertNull(list.host());
        assertTrue(list.sessions("unix:///s").isEmpty());
    }

    @Test
    public void snapshotReplacesSessionsAndTagsHostAndEndpoint() {
        HostSessionList list = new HostSessionList();
        assertTrue(list.apply(snapshot("h1", session("a", "%1", "idle"), session("b", "%2", null))));
        assertTrue(list.isLive());
        assertEquals("h1", list.host());
        List<ChatModels.Session> sessions = list.sessions("unix:///s");
        assertEquals(2, sessions.size());
        assertEquals("h1", sessions.get(0).host);
        assertEquals("unix:///s", sessions.get(0).endpointUrl);
        assertEquals("idle", sessions.get(0).state);
        assertTrue(list.apply(snapshot("h1", session("c", "%3", "working"))));
        assertEquals(1, list.sessions(null).size());
        assertEquals("c", list.sessions(null).get(0).id);
    }

    @Test
    public void identicalSnapshotIsNoChange() {
        HostSessionList list = new HostSessionList();
        list.apply(snapshot("h1", session("a", "%1", "idle")));
        assertFalse(list.apply(snapshot("h1", session("a", "%1", "idle"))));
    }

    @Test
    public void addedAndUpdatedAreUpserts() {
        HostSessionList list = new HostSessionList();
        list.apply(snapshot("h1", session("a", "%1", "idle")));
        assertTrue(list.apply("{\"type\":\"session.added\",\"session\":" + session("b", "%2", "idle") + "}"));
        // A repeat of what the snapshot shows changes nothing.
        assertFalse(list.apply("{\"type\":\"session.added\",\"session\":" + session("a", "%1", "idle") + "}"));
        assertTrue(list.apply("{\"type\":\"session.updated\",\"session\":" + session("a", "%1", "waiting") + "}"));
        List<ChatModels.Session> sessions = list.sessions(null);
        assertEquals(2, sessions.size());
        assertEquals("a", sessions.get(0).id);
        assertEquals("waiting", sessions.get(0).state);
    }

    @Test
    public void removedDropsBySessionIdOrPane() {
        HostSessionList list = new HostSessionList();
        list.apply(snapshot("h1", session("a", "%1", "idle"), session("b", "%2", "idle")));
        assertTrue(list.apply("{\"type\":\"session.removed\",\"id\":\"a\",\"paneId\":\"%1\"}"));
        assertFalse(list.apply("{\"type\":\"session.removed\",\"id\":\"a\",\"paneId\":\"%1\"}"));
        assertTrue(list.apply("{\"type\":\"session.removed\",\"paneId\":\"%2\"}"));
        assertTrue(list.sessions(null).isEmpty());
        assertTrue(list.isLive());
    }

    @Test
    public void toleratesUnknownEventsAndMalformedInput() {
        HostSessionList list = new HostSessionList();
        list.apply(snapshot("h1", session("a", "%1", "idle")));
        assertFalse(list.apply("{\"type\":\"hook\",\"paneId\":\"%1\",\"event\":{}}"));
        assertFalse(list.apply("{\"type\":\"something.new\"}"));
        assertFalse(list.apply("not json"));
        assertFalse(list.apply("{\"type\":\"session.updated\"}"));
        assertFalse(list.apply("{\"type\":\"session.updated\",\"session\":{\"agent\":\"x\"}}"));
        assertEquals(1, list.sessions(null).size());
        // A snapshot skips a session without an ID and keeps the rest.
        list.apply(snapshot("h1", "{\"agent\":\"x\"}", session("z", "%9", null)));
        assertEquals(1, list.sessions(null).size());
        assertEquals("z", list.sessions(null).get(0).id);
    }

    @Test
    public void resetMakesTheListStale() {
        HostSessionList list = new HostSessionList();
        list.apply(snapshot("h1", session("a", "%1", "idle")));
        list.reset();
        assertFalse(list.isLive());
        assertTrue(list.sessions(null).isEmpty());
        assertTrue(list.apply(snapshot("h1", session("a", "%1", "idle"))));
        assertTrue(list.isLive());
    }
}
