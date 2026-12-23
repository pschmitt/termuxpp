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
    public void patchesOnlyTheChangedFields() {
        HostSessionList list = new HostSessionList();
        list.apply(snapshot("h1", session("a", "%1", "idle"), session("b", "%2", "idle")));
        assertTrue(list.apply("{\"type\":\"session.patched\",\"id\":\"a\",\"paneId\":\"%1\","
            + "\"patch\":{\"state\":\"waiting\",\"prompt\":\"Allow?\",\"title\":\"Topic\"}}"));
        ChatModels.Session a = list.sessions(null).get(0);
        assertEquals("waiting", a.state);
        assertEquals("Allow?", a.prompt);
        assertEquals("Topic", a.title);
        assertEquals("/x", a.cwd);
        assertTrue(list.apply("{\"type\":\"session.patched\",\"id\":\"a\",\"paneId\":\"%1\","
            + "\"patch\":{\"state\":\"working\",\"prompt\":null}}"));
        a = list.sessions(null).get(0);
        assertNull(a.prompt);
        assertEquals("the earlier patch stays", "Topic", a.title);
        assertEquals("idle", list.sessions(null).get(1).state);
        assertFalse("an unknown pane", list.apply(
            "{\"type\":\"session.patched\",\"id\":\"z\",\"paneId\":\"%9\",\"patch\":{\"state\":\"idle\"}}"));
    }

    @Test
    public void aPatchCanChangeTheId() {
        HostSessionList list = new HostSessionList();
        list.apply(snapshot("h1", session("pane-1", "%1", "idle")));
        String patch = "{\"type\":\"session.patched\",\"id\":\"new\",\"paneId\":\"%1\",\"patch\":{\"id\":\"new\"}}";
        assertTrue(list.apply(patch));
        assertEquals(1, list.sessions(null).size());
        assertEquals("new", list.sessions(null).get(0).id);

        // The way the daemon sends it: session.replaced first
        list.apply(snapshot("h1", session("pane-1", "%1", "idle")));
        list.apply("{\"type\":\"session.replaced\",\"old\":\"pane-1\",\"new\":\"new\",\"paneId\":\"%1\"}");
        list.apply(patch);
        assertEquals(1, list.sessions(null).size());
        assertEquals("new", list.sessions(null).get(0).id);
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

    private static String summarized(String id, String title, String snippet, String options) {
        return "{\"id\":\"" + id + "\",\"agent\":\"claude\",\"tmuxSession\":\"main\",\"windowId\":\"@1\","
            + "\"windowIndex\":1,\"windowName\":\"w\",\"paneId\":\"%1\",\"cwd\":\"/x\",\"state\":\"waiting\","
            + "\"title\":\"" + title + "\",\"lastSnippet\":\"" + snippet + "\",\"options\":" + options + "}";
    }

    private static String summarySnapshot(boolean summaries, String... sessions) {
        return "{\"type\":\"snapshot\",\"host\":\"h1\"," + (summaries ? "\"summaries\":true," : "")
            + "\"sessions\":[" + String.join(",", sessions) + "]}";
    }

    private static final String APPROVE_DENY = "[{\"label\":\"Approve\",\"action\":\"respond\",\"value\":\"approve\"},"
        + "{\"label\":\"Deny\",\"action\":\"respond\",\"value\":\"deny\"}]";

    @Test
    public void summariesComeFromTheStream() {
        HostSessionList list = new HostSessionList();
        assertTrue(list.apply(summarySnapshot(true, summarized("a", "Fix it", "Done.", APPROVE_DENY))));
        ChatModels.Session s = list.sessions("unix:///s").get(0);
        assertEquals("Fix it", s.title);
        assertEquals("Done.", s.lastSnippet);
        assertEquals(2, s.options.size());
        assertEquals("approve", s.options.get(0).value);
        assertEquals("respond", s.options.get(1).action);
        assertTrue(list.hasSummaries());
    }

    @Test
    public void snippetAndOptionChangesAreUpdates() {
        HostSessionList list = new HostSessionList();
        list.apply(summarySnapshot(true, summarized("a", "Fix it", "Working", "[]")));
        String same = "{\"type\":\"session.updated\",\"session\":" + summarized("a", "Fix it", "Working", "[]") + "}";
        assertFalse(list.apply(same));
        assertTrue(list.apply("{\"type\":\"session.updated\",\"session\":"
            + summarized("a", "Fix it", "Done.", "[]") + "}"));
        assertTrue(list.apply("{\"type\":\"session.updated\",\"session\":"
            + summarized("a", "Fix it", "Done.", APPROVE_DENY) + "}"));
        assertFalse(list.apply("{\"type\":\"session.updated\",\"session\":"
            + summarized("a", "Fix it", "Done.", APPROVE_DENY) + "}"));
        assertEquals("Done.", list.sessions(null).get(0).lastSnippet);
        // The same summary in a snapshot is no change either.
        assertFalse(list.apply(summarySnapshot(true, summarized("a", "Fix it", "Done.", APPROVE_DENY))));
        assertTrue(list.apply(summarySnapshot(true, summarized("a", "Fix it", "Done!", APPROVE_DENY))));
    }

    @Test
    public void servesSummaryCallersOnlyFromDaemonsThatSendThem() {
        HostSessionList list = new HostSessionList();
        // Not live: nobody is served.
        assertNull(list.sessionsFor("unix:///s", false));
        assertNull(list.sessionsFor("unix:///s", true));

        // An older daemon's stream: live, but without summaries (the caller falls back to polling).
        list.apply(summarySnapshot(false, summarized("a", "", "", "[]")));
        assertTrue(list.isLive());
        assertFalse(list.hasSummaries());
        assertEquals(1, list.sessionsFor("unix:///s", false).size());
        assertNull(list.sessionsFor("unix:///s", true));

        // A daemon that sends them serves both kinds of caller.
        list.apply(summarySnapshot(true, summarized("a", "Fix it", "Done.", "[]")));
        assertEquals("Fix it", list.sessionsFor("unix:///s", true).get(0).title);
        assertEquals(1, list.sessionsFor("unix:///s", false).size());

        // A reconnect to an older daemon forgets the promise.
        list.reset();
        assertFalse(list.hasSummaries());
        list.apply(summarySnapshot(false, summarized("a", "", "", "[]")));
        assertNull(list.sessionsFor("unix:///s", true));
    }

    @Test
    public void replacedMovesTheSessionToTheNewIdAndReportsIt() {
        HostSessionList list = new HostSessionList();
        list.apply(snapshot("h1", session("guess", "%1", "working"), session("b", "%2", "idle")));
        assertTrue(list.apply("{\"type\":\"session.replaced\",\"old\":\"guess\",\"new\":\"exact\",\"paneId\":\"%1\"}"));
        List<ChatModels.Session> sessions = list.sessions(null);
        assertEquals(2, sessions.size());
        assertEquals("exact", sessions.get(1).id);
        assertEquals("%1", sessions.get(1).paneId);
        List<HostSessionList.Replacement> taken = list.takeReplacements();
        assertEquals(1, taken.size());
        assertEquals("guess", taken.get(0).oldId);
        assertEquals("exact", taken.get(0).newId);
        assertEquals("%1", taken.get(0).paneId);
        assertTrue(list.takeReplacements().isEmpty());
    }

    @Test
    public void replacedWithoutBothIdsIsIgnored() {
        HostSessionList list = new HostSessionList();
        list.apply(snapshot("h1", session("a", "%1", "idle")));
        assertFalse(list.apply("{\"type\":\"session.replaced\",\"old\":\"a\"}"));
        assertFalse(list.apply("{\"type\":\"session.replaced\",\"old\":\"a\",\"new\":\"a\"}"));
        assertEquals("a", list.sessions(null).get(0).id);
        assertTrue(list.takeReplacements().isEmpty());
    }
}
