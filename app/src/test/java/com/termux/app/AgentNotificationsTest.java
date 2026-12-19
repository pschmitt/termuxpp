package com.termux.app;

import static org.junit.Assert.assertEquals;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

@RunWith(RobolectricTestRunner.class)
public class AgentNotificationsTest {
    private static final String TERMINAL = "terminal";
    private static final Set<String> ATTENTION = AgentNotifications.statesFor("attention");

    private final List<String> events = new ArrayList<>();
    private final AgentNotifications notifications = new AgentNotifications(new AgentNotifications.Poster() {
        @Override
        public void post(String terminal, JSONObject window, String state) {
            events.add("post " + window.optString("id") + " " + state);
        }

        @Override
        public void cancel(String terminal, String windowId) {
            events.add("cancel " + windowId);
        }
    });

    /** Windows as "ID:STATE" with an optional "*" for the active one, like "@1:waiting*". */
    private static JSONArray windows(String... specs) throws Exception {
        JSONArray rows = new JSONArray();
        for (String spec : specs) {
            boolean active = spec.endsWith("*");
            String[] parts = (active ? spec.substring(0, spec.length() - 1) : spec).split(":", 2);
            JSONObject row = new JSONObject().put("id", parts[0]).put("name", parts[0]).put("active", active);
            if (!parts[1].isEmpty()) row.put("agent", parts[1]);
            rows.put(row);
        }
        return rows;
    }

    @Test
    public void theFirstReportOnlyRecordsStates() throws Exception {
        notifications.update(TERMINAL, windows("@1:waiting", "@2:error"), ATTENTION, false);
        assertEquals(Collections.emptyList(), events);
    }

    @Test
    public void enteringAStateWorthANotificationPostsOnceAndLeavingItCancels() throws Exception {
        notifications.update(TERMINAL, windows("@1:working*", "@2:"), ATTENTION, false);
        notifications.update(TERMINAL, windows("@1:waiting*", "@2:"), ATTENTION, false);
        notifications.update(TERMINAL, windows("@1:waiting*", "@2:"), ATTENTION, false);
        notifications.update(TERMINAL, windows("@1:working*", "@2:"), ATTENTION, false);
        notifications.update(TERMINAL, windows("@1:done*", "@2:"), ATTENTION, false);
        assertEquals(Arrays.asList("post @1 waiting", "cancel @1"), events);
    }

    @Test
    public void allAlsoNotifiesAFinishedTurnAndOffNothing() throws Exception {
        Set<String> all = AgentNotifications.statesFor("all");
        notifications.update(TERMINAL, windows("@1:working"), all, false);
        notifications.update(TERMINAL, windows("@1:done"), all, false);
        notifications.update("other", windows("@1:working"), AgentNotifications.statesFor("off"), false);
        notifications.update("other", windows("@1:waiting"), AgentNotifications.statesFor("off"), false);
        assertEquals(Collections.singletonList("post @1 done"), events);
    }

    @Test
    public void theWindowOnScreenIsNotNotifiedAndShowingItWithdrawsTheNotification() throws Exception {
        notifications.update(TERMINAL, windows("@1:working*", "@2:working"), ATTENTION, true);
        notifications.update(TERMINAL, windows("@1:waiting*", "@2:waiting"), ATTENTION, true);
        assertEquals(Collections.singletonList("post @2 waiting"), events);
        notifications.update(TERMINAL, windows("@1:waiting", "@2:waiting*"), ATTENTION, true);
        assertEquals(Arrays.asList("post @2 waiting", "cancel @2"), events);
        // Leaving it again does not notify about the same state twice.
        notifications.update(TERMINAL, windows("@1:waiting*", "@2:waiting"), ATTENTION, false);
        assertEquals(2, events.size());
    }

    @Test
    public void closedWindowsAndDetachingCancel() throws Exception {
        notifications.update(TERMINAL, windows("@1:", "@2:", "@3:"), ATTENTION, false);
        notifications.update(TERMINAL, windows("@1:error", "@2:waiting", "@3:"), ATTENTION, false);
        notifications.update(TERMINAL, windows("@2:waiting", "@3:"), ATTENTION, false);
        notifications.update(TERMINAL, new JSONArray(), ATTENTION, false);
        assertEquals(Arrays.asList("post @1 error", "post @2 waiting", "cancel @1", "cancel @2"), events);
        // After detaching, the next report is a first report again.
        notifications.update(TERMINAL, windows("@2:waiting"), ATTENTION, false);
        assertEquals(4, events.size());
    }

    @Test
    public void aWindowTheDaemonCoversNeverPostsAndWithdrawsWhatWasPosted() throws Exception {
        notifications.update(TERMINAL, windows("@1:working", "@2:working"), ATTENTION, false);
        notifications.update(TERMINAL, windows("@1:waiting", "@2:waiting"), ATTENTION, false, id -> id.equals("@1"));
        assertEquals(Collections.singletonList("post @2 waiting"), events);
        // The daemon takes @2 over: what the report posted goes, and the next change is not posted from here.
        notifications.update(TERMINAL, windows("@1:waiting", "@2:waiting"), ATTENTION, false, id -> true);
        notifications.update(TERMINAL, windows("@1:working", "@2:error"), ATTENTION, false, id -> true);
        assertEquals(Arrays.asList("post @2 waiting", "cancel @2"), events);
        // When the daemon lets go again, a report does not repeat what it recorded in the meantime.
        notifications.update(TERMINAL, windows("@1:working", "@2:error"), ATTENTION, false);
        assertEquals(2, events.size());
    }

    @Test
    public void findsTheActiveWindow() throws Exception {
        JSONArray rows = windows("@1:waiting", "@2:waiting*");
        assertEquals(false, AgentNotifications.isActiveWindow(rows, "@1"));
        assertEquals(true, AgentNotifications.isActiveWindow(rows, "@2"));
        assertEquals(false, AgentNotifications.isActiveWindow(rows, "@3"));
    }
}
