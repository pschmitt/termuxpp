package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.termux.app.chat.ChatModels;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@RunWith(RobolectricTestRunner.class)
public class DaemonAgentNotificationsTest {
    private static final String ENDPOINT = "unix:///tmp/tpp-chatd-box.sock";
    private static final Set<String> ATTENTION = AgentNotifications.statesFor("attention");

    private final List<String> events = new ArrayList<>();
    private final Set<String> onScreen = new HashSet<>();
    private final DaemonAgentNotifications notifications = new DaemonAgentNotifications(
        new DaemonAgentNotifications.Poster() {
            @Override
            public void post(String endpoint, ChatModels.Session session, String state, boolean alert) {
                events.add("post " + session.paneId + " " + state + (alert ? "" : " silently"));
            }

            @Override
            public void cancel(String endpoint, String paneId) {
                events.add("cancel " + paneId);
            }
        });

    private boolean update(Set<String> notify, ChatModels.Session... sessions) {
        return notifications.update(ENDPOINT, Arrays.asList(sessions), notify, s -> onScreen.contains(s.paneId));
    }

    private boolean update(ChatModels.Session... sessions) {
        return update(ATTENTION, sessions);
    }

    /** A session of host "box" in pane PANE, window "@" plus the pane number, in a state. */
    private static ChatModels.Session session(String pane, String state) {
        return new ChatModels.Session("claude:" + pane, "claude", "main", "@" + pane.substring(1), 0, "w" + pane,
            pane, "/", state, null, null, null, Collections.emptyList(), "box", ENDPOINT);
    }

    private static ChatModels.Session asking(String pane, String dialogId) {
        ChatModels.Session s = session(pane, "waiting");
        if (dialogId != null) s.dialog = new ChatModels.ApprovalDialog(dialogId, null, "Proceed?",
            Collections.emptyList(), Collections.emptyList(), false, Collections.emptyList());
        return s;
    }

    @Test
    public void anotherQuestionReplacesTheButtonsOfTheOneBefore() {
        update(session("%1", "working"));
        update(asking("%1", null));
        // The dialog comes after the state: the same event
        update(asking("%1", "a"));
        update(asking("%1", "a"));
        assertEquals(Arrays.asList("post %1 waiting", "post %1 waiting silently"), events);
        events.clear();
        // Answered, then the next one
        update(asking("%1", null));
        update(asking("%1", "b"));
        assertEquals(Collections.singletonList("post %1 waiting"), events);
    }

    @Test
    public void whatTheLiveUpdateAlertedForDoesNotAlertAgain() {
        AgentAlerts alerts = new AgentAlerts();
        assertTrue(alerts.claim("box", "@1", "waiting", null));
        assertFalse(alerts.claim("BOX.example.org", "@1", "waiting", null));
        assertFalse(alerts.claim("box", "@1", "waiting", "a"));
        assertFalse(alerts.claim("box", "@1", "waiting", null));
        assertTrue(alerts.claim("box", "@1", "waiting", "b"));
        assertTrue(alerts.claim("box", "@2", "waiting", "b"));
        alerts.observe("box", "@1", "waiting");
        assertFalse(alerts.claim("box", "@1", "waiting", "b"));
        alerts.observe("box", "@1", "working");
        assertTrue(alerts.claim("box", "@1", "waiting", "b"));
    }

    @Test
    public void coversHostOnlyForHostsWithAgentWindows() {
        assertFalse(notifications.coversHost("box"));
        update(session("%1", "working"));
        assertTrue(notifications.coversHost("box"));
        assertTrue(notifications.coversHost("BOX.example.org"));
        assertFalse(notifications.coversHost("other"));
        assertFalse(notifications.coversHost(null));
        notifications.forget(ENDPOINT);
        assertFalse(notifications.coversHost("box"));
    }

    @Test
    public void theFirstListOnlyRecordsStates() {
        update(session("%1", "waiting"), session("%2", "error"));
        assertEquals(Collections.emptyList(), events);
    }

    @Test
    public void enteringAStateWorthANotificationPostsOnceAndLeavingItCancels() {
        update(session("%1", "working"));
        update(session("%1", "waiting"));
        update(session("%1", "waiting"));
        update(session("%1", "working"));
        update(session("%1", "done"));
        assertEquals(Arrays.asList("post %1 waiting", "cancel %1"), events);
    }

    @Test
    public void theModeSelectsTheStates() {
        Set<String> all = AgentNotifications.statesFor("all");
        update(all, session("%1", "working"));
        update(all, session("%1", "done"));
        Set<String> off = AgentNotifications.statesFor("off");
        update(off, session("%1", "done"), session("%2", "working"));
        update(off, session("%1", "done"), session("%2", "waiting"));
        // Turning notifications off withdraws what is shown and posts nothing new.
        assertEquals(Arrays.asList("post %1 done", "cancel %1"), events);
    }

    @Test
    public void aConversationOnScreenIsNotNotifiedAndOpeningItWithdrawsTheNotification() {
        onScreen.add("%1");
        update(session("%1", "working"), session("%2", "working"));
        update(session("%1", "waiting"), session("%2", "waiting"));
        assertEquals(Collections.singletonList("post %2 waiting"), events);
        onScreen.add("%2");
        update(session("%1", "waiting"), session("%2", "waiting"));
        assertEquals(Arrays.asList("post %2 waiting", "cancel %2"), events);
        // Leaving it again does not notify about the same state twice.
        onScreen.clear();
        update(session("%1", "waiting"), session("%2", "waiting"));
        assertEquals(2, events.size());
    }

    @Test
    public void aSessionThatAppearsAfterTheFirstListNotifiesAndOneThatGoesCancels() {
        update(session("%1", "working"));
        update(session("%1", "working"), session("%2", "waiting"));
        update(session("%1", "working"));
        assertEquals(Arrays.asList("post %2 waiting", "cancel %2"), events);
    }

    @Test
    public void aLostStreamKeepsStatesSoTheGapIsNotSilent() {
        update(session("%1", "working"), session("%2", "waiting"));
        update(session("%1", "working"), session("%2", "waiting"));
        notifications.lost(ENDPOINT);
        update(session("%1", "error"), session("%2", "working"));
        assertEquals(Arrays.asList("post %1 error"), events);
    }

    @Test
    public void forgettingAnEndpointCancelsAndMakesTheNextListAFirstList() {
        update(session("%1", "working"));
        update(session("%1", "waiting"));
        assertTrue(notifications.forget(ENDPOINT));
        assertTrue(notifications.endpoints().isEmpty());
        update(session("%1", "waiting"));
        assertEquals(Arrays.asList("post %1 waiting", "cancel %1"), events);
    }

    @Test
    public void coversTheWindowsOfLiveStreamsByHostAndWindow() {
        assertTrue(update(session("%1", "working"), session("%2", "working")));
        assertTrue(notifications.covers("box", "@1"));
        assertTrue(notifications.covers("box", "@2"));
        assertFalse(notifications.covers("box", "@3"));
        assertFalse(notifications.covers("other", "@1"));
        // The same list again changes nothing for the report source.
        assertFalse(update(session("%1", "waiting"), session("%2", "working")));
        assertTrue(notifications.lost(ENDPOINT));
        assertFalse(notifications.covers("box", "@1"));
    }

    private static ChatModels.Session onHost(String host, String endpoint, String pane, String state) {
        return new ChatModels.Session("claude:" + pane, "claude", "main", "@" + pane.substring(1), 0, "w" + pane,
            pane, "/", state, null, null, null, Collections.emptyList(), host, endpoint);
    }

    @Test
    public void aHostNamedDifferentlyByTheReportIsTheSameHost() {
        update(session("%3", "working"));
        // The tmux plugin reports /etc/hostname and the window ID; the daemon says its own host name.
        assertTrue(notifications.covers("BOX", "@3"));
        assertTrue(notifications.covers("box.example.org", "@3"));
        assertFalse(notifications.covers("boxy", "@3"));
    }

    @Test
    public void aTerminalReportAndTheDaemonOfTheSameWindowNotifyOnce() throws Exception {
        update(session("%3", "working"));
        update(session("%3", "waiting"));
        org.json.JSONArray windows = new org.json.JSONArray().put(new org.json.JSONObject()
            .put("id", "@3").put("name", "w").put("active", false).put("agent", "waiting"));
        java.util.List<String> reports = new ArrayList<>();
        AgentNotifications fromReports = new AgentNotifications(new AgentNotifications.Poster() {
            @Override
            public void post(String terminal, org.json.JSONObject window, String state) {
                reports.add("post " + window.optString("id"));
            }

            @Override
            public void cancel(String terminal, String windowId) {
                reports.add("cancel " + windowId);
            }
        });
        java.util.function.Predicate<String> covered = id -> notifications.covers("Box.example.org", id);
        org.json.JSONArray before = new org.json.JSONArray().put(new org.json.JSONObject()
            .put("id", "@3").put("name", "w").put("active", false).put("agent", "working"));
        fromReports.update("t", before, ATTENTION, false, covered);
        fromReports.update("t", windows, ATTENTION, false, covered);
        assertEquals(Collections.emptyList(), reports);
        assertEquals(Collections.singletonList("post %3 waiting"), events);
    }

    @Test
    public void aHostReachedThroughTwoSocketsNotifiesOnce() {
        String other = "unix:///tmp/tpp-chatd-box.fqdn.sock";
        notifications.update(ENDPOINT, Collections.singletonList(onHost("box", ENDPOINT, "%1", "working")),
            ATTENTION, s -> false);
        notifications.update(other, Collections.singletonList(onHost("box.example.org", other, "%1", "working")),
            ATTENTION, s -> false);
        notifications.update(ENDPOINT, Collections.singletonList(onHost("box", ENDPOINT, "%1", "waiting")),
            ATTENTION, s -> false);
        notifications.update(other, Collections.singletonList(onHost("box.example.org", other, "%1", "waiting")),
            ATTENTION, s -> false);
        assertEquals(Collections.singletonList("post %1 waiting"), events);
    }

    @Test
    public void theLiveUpdateIsTheNotificationItShowsAndReleasesItWhenItMovesOn() {
        Set<String> live = new HashSet<>();
        java.util.function.Predicate<ChatModels.Session> liveOwned = s -> live.contains(s.paneId);
        notifications.update(ENDPOINT, Collections.singletonList(session("%1", "working")), ATTENTION, s -> false,
            liveOwned);
        live.add("%1");
        notifications.update(ENDPOINT, Collections.singletonList(session("%1", "waiting")), ATTENTION, s -> false,
            liveOwned);
        assertEquals(Collections.emptyList(), events);
        // The Live Update shows another window now: the conversation still waits, so it is notified.
        live.clear();
        notifications.update(ENDPOINT, Collections.singletonList(session("%1", "waiting")), ATTENTION, s -> false,
            liveOwned);
        assertEquals(Collections.singletonList("post %1 waiting"), events);
        // What is up here stays here, so that its pop-up is not cut short; the Live Update leaves it out.
        live.add("%1");
        notifications.update(ENDPOINT, Collections.singletonList(session("%1", "waiting")), ATTENTION, s -> false,
            liveOwned);
        assertEquals(Collections.singletonList("post %1 waiting"), events);
        assertTrue(notifications.shows("BOX.example.org", "@1", "waiting"));
        assertFalse(notifications.shows("box", "@1", "working"));
        assertFalse(notifications.shows("box", "@2", "waiting"));
        assertFalse(notifications.shows(null, "@1", "waiting"));
        notifications.update(ENDPOINT, Collections.singletonList(session("%1", "working")), ATTENTION, s -> false,
            liveOwned);
        assertEquals(Arrays.asList("post %1 waiting", "cancel %1"), events);
        assertFalse(notifications.shows("box", "@1", "waiting"));
    }

    private boolean updateAt(String endpoint, ChatModels.Session... sessions) {
        return notifications.update(endpoint, Arrays.asList(sessions), ATTENTION, s -> onScreen.contains(s.paneId));
    }

    @Test
    public void aHostThatChangesToTheGatewayKeepsItsNotificationsAndMissesNothing() {
        update(session("%1", "working"), session("%2", "working"), session("%3", "working"));
        update(session("%1", "waiting"), session("%2", "working"), session("%3", "working"));
        assertEquals(Collections.singletonList("post %1 waiting"), events);
        events.clear();
        // SSH is gone, and with it its socket; meanwhile %2 asks something
        notifications.lost(ENDPOINT);
        updateAt("gateway://box", session("%1", "waiting"), session("%2", "waiting"), session("%3", "working"));
        assertEquals(Arrays.asList("cancel %1", "post %1 waiting silently", "post %2 waiting"), events);
        assertEquals(Collections.singleton("gateway://box"), notifications.endpoints());
        events.clear();
        // And back, after the gateway stopped telling of the host
        notifications.forget("gateway://box");
        events.clear();
        update(session("%1", "working"), session("%2", "waiting"), session("%3", "waiting"));
        assertEquals(Arrays.asList("post %2 waiting silently", "post %3 waiting"), events);
    }

    @Test
    public void nothingIsTakenOverOnceNotificationsWereOff() {
        update(session("%1", "working"));
        notifications.forgetAll();
        updateAt("gateway://box", session("%1", "waiting"));
        assertTrue(events.isEmpty());
    }
}
