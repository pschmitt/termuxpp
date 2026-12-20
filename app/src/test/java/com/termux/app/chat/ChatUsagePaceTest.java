package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.json.JSONArray;
import org.junit.Test;

import java.time.ZoneId;
import java.util.Locale;
import java.util.Map;

public class ChatUsagePaceTest {
    @Test
    public void formatsTheSignedPaceInWholePoints() {
        assertEquals("+10%", ChatUsagePace.format(10));
        assertEquals("+12%", ChatUsagePace.format(12.4));
        assertEquals("+13%", ChatUsagePace.format(12.5));
        assertEquals("−4%", ChatUsagePace.format(-4));
        assertEquals("−4%", ChatUsagePace.format(-3.6));
        assertEquals("0%", ChatUsagePace.format(0.3));
        assertEquals("0%", ChatUsagePace.format(-0.4));
    }

    @Test
    public void levelsFollowTheThresholds() {
        assertEquals(ChatUsagePace.Level.GOOD, ChatUsagePace.level(-30));
        assertEquals(ChatUsagePace.Level.GOOD, ChatUsagePace.level(0));
        // What shows as 0% is never amber
        assertEquals(ChatUsagePace.Level.GOOD, ChatUsagePace.level(0.4));
        assertEquals(ChatUsagePace.Level.WARN, ChatUsagePace.level(1));
        assertEquals(ChatUsagePace.Level.WARN, ChatUsagePace.level(12));
        assertEquals(ChatUsagePace.Level.WARN, ChatUsagePace.level(15));
        assertEquals(ChatUsagePace.Level.WARN, ChatUsagePace.level(15.4));
        assertEquals(ChatUsagePace.Level.BAD, ChatUsagePace.level(15.5));
        assertEquals(ChatUsagePace.Level.BAD, ChatUsagePace.level(22));
    }

    @Test
    public void sourceAndDescription() {
        assertEquals("from Home Assistant", ChatUsagePace.sourceLabel("homeassistant"));
        assertEquals("estimated", ChatUsagePace.sourceLabel("builtin"));
        assertEquals("", ChatUsagePace.sourceLabel(null));
        assertEquals("", ChatUsagePace.sourceLabel("other"));
        assertEquals("12% ahead of an even burn", ChatUsagePace.describe(12));
        assertEquals("6% under an even burn", ChatUsagePace.describe(-6));
        assertEquals("On an even burn", ChatUsagePace.describe(0.2));
    }

    @Test
    public void formatsTheResetInTheZone() {
        java.time.Instant now = java.time.Instant.parse("2026-12-20T10:00:00Z");
        assertEquals("Wed 23 Dec, 01:00", ChatUsagePace.formatReset(
            "2026-12-23T00:00:00Z", ZoneId.of("Europe/Berlin"), Locale.ENGLISH, now));
        assertNull(ChatUsagePace.formatReset(null, ZoneId.of("UTC"), Locale.ENGLISH));
        assertNull(ChatUsagePace.formatReset("soon", ZoneId.of("UTC"), Locale.ENGLISH));
    }

    @Test
    public void resetIsTimeOnlyTodayAndWithDateOtherwise() {
        ZoneId berlin = ZoneId.of("Europe/Berlin");
        java.time.Instant now = java.time.Instant.parse("2026-12-20T10:00:00Z");
        // ISO with Z, today in Berlin (19:00 local)
        assertEquals("19:00", ChatUsagePace.formatReset("2026-12-20T18:00:00Z", berlin, Locale.ENGLISH, now));
        // ISO with an offset, converted to the zone (Berlin is +01:00 in winter)
        assertEquals("14:00", ChatUsagePace.formatReset("2026-12-20T14:00:00+01:00", berlin, Locale.ENGLISH, now));
        assertEquals("13:00", ChatUsagePace.formatReset("2026-12-20T14:00:00+02:00", berlin, Locale.ENGLISH, now));
        // Another day
        assertEquals("Fri 25 Dec, 14:00",
            ChatUsagePace.formatReset("2026-12-25T13:00:00Z", berlin, Locale.ENGLISH, now));
        // The local day decides, not the UTC one: 23:30Z is already tomorrow in Berlin
        assertEquals("Mon 21 Dec, 00:30",
            ChatUsagePace.formatReset("2026-12-20T23:30:00Z", berlin, Locale.ENGLISH, now));
        // Text the daemon already formatted stays as it is
        assertEquals("7:53 PM", ChatUsagePace.formatResetOrKeep("7:53 PM", berlin, Locale.ENGLISH, now));
        assertEquals("Fri 25 Dec, 14:00",
            ChatUsagePace.formatResetOrKeep("Fri 25 Dec, 14:00", berlin, Locale.ENGLISH, now));
        assertEquals("19:00", ChatUsagePace.formatResetOrKeep("2026-12-20T18:00:00Z", berlin, Locale.ENGLISH, now));
        assertNull(ChatUsagePace.formatResetOrKeep("", berlin, Locale.ENGLISH, now));
    }

    private static Map<String, ChatClient.AgentUsage> list(String json) throws Exception {
        return ChatClient.AgentUsage.parseList(new JSONArray(json));
    }

    @Test
    public void parsesThePaceFields() throws Exception {
        Map<String, ChatClient.AgentUsage> m = list("[{\"agentId\":\"claude-work\",\"primaryPercent\":12,"
            + "\"secondaryPercent\":61,\"reset\":\"7:53 PM\",\"weeklyPercent\":61.5,"
            + "\"weeklyResetAt\":\"2026-12-23T00:00:00Z\",\"pace\":10.5,\"paceSource\":\"homeassistant\"}]");
        ChatClient.AgentUsage u = m.get("claude-work");
        assertNotNull(u);
        assertEquals(Integer.valueOf(12), u.primaryPercent);
        assertEquals(61.5, u.weeklyPercent, 0.0);
        assertEquals("2026-12-23T00:00:00Z", u.weeklyResetAt);
        assertEquals(10.5, u.pace, 0.0);
        assertEquals("homeassistant", u.paceSource);
        assertEquals(10.5, ChatUsagePace.paceOf(u), 0.0);
    }

    @Test
    public void olderDaemonsAndNullPaceGiveNoPace() throws Exception {
        // An older daemon: none of the new fields
        ChatClient.AgentUsage old = list("[{\"agentId\":\"codex\",\"primaryPercent\":100,\"secondaryPercent\":52}]")
            .get("codex");
        assertNull(old.pace);
        assertNull(old.weeklyPercent);
        assertNull(ChatUsagePace.paceOf(old));
        // The new daemon says null
        ChatClient.AgentUsage none = list("[{\"agentId\":\"agy\",\"pace\":null,\"paceSource\":null,"
            + "\"weeklyPercent\":null}]").get("agy");
        assertNull(ChatUsagePace.paceOf(none));
        // A pace without a source is not trusted
        assertNull(list("[{\"agentId\":\"x\",\"pace\":4}]").get("x").pace);
        assertNull(ChatUsagePace.paceOf(null));
        // Entries without an id are dropped
        assertEquals(0, list("[{\"pace\":4,\"paceSource\":\"builtin\"}]").size());
    }

    @Test
    public void parsesUsageUpdatedFramesOnly() {
        Map<String, ChatClient.AgentUsage> m = ChatUsagePace.parseFrame("{\"type\":\"usage.updated\",\"usage\":["
            + "{\"agentId\":\"claude\",\"pace\":-6,\"paceSource\":\"builtin\"}]}");
        assertNotNull(m);
        assertEquals(-6.0, m.get("claude").pace, 0.0);
        assertNull(ChatUsagePace.parseFrame("{\"type\":\"session.updated\",\"usage\":[]}"));
        assertNull(ChatUsagePace.parseFrame("not json"));
        // A session whose text mentions the event is not one
        assertNull(ChatUsagePace.parseFrame("{\"type\":\"session.updated\",\"session\":{\"title\":\"usage.updated\"}}"));
    }
}
