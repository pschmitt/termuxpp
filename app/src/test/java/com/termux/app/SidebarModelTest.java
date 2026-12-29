package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.termux.app.chat.ChatModels;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class SidebarModelTest {
    static ChatModels.Session agent(String host, String window, String agent, String name, String state, String snippet,
                                    ChatModels.ApprovalDialog dialog) {
        ChatModels.Session s = new ChatModels.Session(agent + ":" + host + window, agent, "main", window, 0, name,
            "%" + window.substring(1), "/home/me/" + name, state, null, null, snippet, Collections.emptyList(), host,
            "unix:///tmp/tpp-chatd-" + host + ".sock");
        s.dialog = dialog;
        return s;
    }

    static ChatModels.ApprovalDialog approval() {
        return new ChatModels.ApprovalDialog("Bash command", "Do you want to proceed?",
            Collections.singletonList("git push origin main"), Arrays.asList(
                new ChatModels.ApprovalOption("1", "Yes", true),
                new ChatModels.ApprovalOption("2", "Yes, and don't ask again", false),
                new ChatModels.ApprovalOption("3", "No", false)));
    }

    /** ID, name, program, agent state (or empty), whether it is active. */
    static JSONArray windows(String[]... rows) throws Exception {
        JSONArray out = new JSONArray();
        for (int i = 0; i < rows.length; i++) {
            String[] r = rows[i];
            JSONObject w = new JSONObject().put("id", r[0]).put("label", (i + 1) + "  " + r[1]).put("name", r[1])
                .put("program", r[2]).put("active", i == 0);
            if (!r[3].isEmpty()) w.put("agent", r[3]);
            out.put(w);
        }
        return out;
    }

    static List<SidebarModel.Terminal> terminals() throws Exception {
        return Arrays.asList(
            new SidebarModel.Terminal("t1", 1, "devbox", "tmux", true, "devbox.example.org", windows(
                new String[] {"@1", "chat-panels", "claude", "working"}, new String[] {"@2", "api-server", "codex", "waiting"},
                new String[] {"@3", "docs-site", "opencode", "done"}, new String[] {"@4", "dotfiles", "nvim", ""},
                new String[] {"@5", "zsh", "zsh", ""}), null),
            new SidebarModel.Terminal("t2", 2, null, "tmux", false, "pi", windows(
                new String[] {"@1", "backup-check", "claude", ""}, new String[] {"@2", "logs", "zsh", ""}), null),
            new SidebarModel.Terminal("t3", 3, null, "~/projects", false, null, new JSONArray(), null));
    }

    static List<ChatModels.Session> agents() {
        return Arrays.asList(
            agent("devbox", "@1", "claude", "chat-panels", "working", "Running the tests", null),
            agent("devbox", "@2", "codex", "api-server", "waiting", null, approval()),
            agent("devbox", "@3", "opencode", "docs-site", "done", "Finished, the links are fixed", null),
            agent("pi", "@1", "claude", "backup-check", "idle", "Last night's backup is complete", null),
            agent("nas", "@7", "agy", "photo-import", "working", "Sorting 214 photos", null));
    }

    private static SidebarModel build(boolean chat, ChatModels.Session shown) throws Exception {
        return SidebarModel.build(terminals(), agents(), Collections.emptySet(), chat, shown, "Session %1$d");
    }

    private static List<String> names(SidebarModel.Group group) {
        List<String> names = new ArrayList<>();
        for (SidebarModel.Row row : group.rows) names.add(row.name);
        return names;
    }

    @Test
    public void terminalListsEveryWindowWithItsAgent() throws Exception {
        SidebarModel m = build(false, null);
        assertEquals(3, m.groups.size());
        assertEquals(Arrays.asList("chat-panels", "api-server", "docs-site", "dotfiles", "zsh"), names(m.groups.get(0)));
        SidebarModel.Row first = m.groups.get(0).rows.get(0);
        assertTrue(first.current);
        assertEquals("Running the tests", first.line);
        assertEquals("nvim", m.groups.get(0).rows.get(3).line);
        assertNull("A shell named after itself needs no second line", m.groups.get(0).rows.get(4).line);
        assertEquals("pi", m.groups.get(1).name);
        assertEquals("~/projects", m.groups.get(2).name);
        assertEquals("3", m.groups.get(2).badge);
        assertFalse(m.groups.get(2).windows);
    }

    @Test
    public void chatListsAgentsOfUnattachedHostsToo() throws Exception {
        SidebarModel m = build(true, agents().get(3));
        assertEquals("nas", m.groups.get(3).name);
        assertNull(m.groups.get(3).terminal);
        assertEquals("photo-import", m.groups.get(3).rows.get(0).name);
        assertTrue("The conversation decides which group is current", m.groups.get(1).current);
        assertFalse(m.groups.get(0).current);
        assertTrue(m.groups.get(1).rows.get(0).current);
    }

    @Test
    public void aConversationIsListedOnceForTwoTerminalsOnOneSession() throws Exception {
        List<SidebarModel.Terminal> twice = new ArrayList<>(terminals().subList(0, 1));
        twice.add(new SidebarModel.Terminal("t9", 2, "again", null, false, "devbox",
            windows(new String[] {"@1", "chat-panels", "claude", "working"}), null));
        SidebarModel m = SidebarModel.build(twice, agents(), Collections.emptySet(), true, null, "Session %1$d");
        assertEquals("devbox, and the hosts without a terminal", Arrays.asList("devbox", "pi", "nas"),
            Arrays.asList(m.groups.get(0).name, m.groups.get(1).name, m.groups.get(2).name));
        assertEquals(1, Collections.frequency(names(m.groups.get(0)), "chat-panels"));
        assertEquals(1, SidebarModel.build(twice, agents(), Collections.emptySet(), false, null, "Session %1$d").groups.get(1).rows.size());
    }

    /** Three terminals on one host, two of them from before it restarted. */
    @Test
    public void deadTerminalsAddNoOldConversations() throws Exception {
        JSONArray old = windows(new String[] {"@0", "chat-panels", "claude", "done"},
            new String[] {"@8", "gone", "claude", "working"});
        List<SidebarModel.Terminal> three = Arrays.asList(
            new SidebarModel.Terminal("t1", 1, null, "ssh", false, "devbox.example.org", old, null),
            new SidebarModel.Terminal("t2", 2, null, "ssh", false, "devbox", old, null),
            new SidebarModel.Terminal("t3", 3, null, "ssh", true, "devbox", windows(
                new String[] {"@1", "chat-panels", "claude", "working"}, new String[] {"@5", "zsh", "zsh", ""}), null));
        List<ChatModels.Session> one = agents().subList(0, 1);
        SidebarModel m = SidebarModel.build(three, one, Collections.singleton("devbox"), true, one.get(0), "Session %1$d");
        assertEquals(1, m.groups.size());
        assertEquals(Arrays.asList("chat-panels", "zsh"), names(m.groups.get(0)));
        assertEquals("t3", m.groups.get(0).rows.get(0).terminal);

        m = SidebarModel.build(three, Collections.emptyList(), Collections.singleton("devbox"), true, null, "Session %1$d");
        assertEquals("connected, no agent left", Collections.singletonList("zsh"), names(m.groups.get(0)));

        m = SidebarModel.build(three, Collections.emptyList(), Collections.emptySet(), true, null, "Session %1$d");
        assertEquals("without a daemon tmux is all there is", 1, m.groups.size());
        assertTrue(names(m.groups.get(0)).contains("gone"));
    }

    /** The same daemon through two forwarded sockets. */
    @Test
    public void twoSocketsOfOneHostListAConversationOnce() throws Exception {
        List<ChatModels.Session> both = new ArrayList<>(agents().subList(0, 1));
        both.addAll(agents().subList(0, 1));
        SidebarModel m = SidebarModel.build(Collections.emptyList(), both, Collections.emptySet(), true, null, "Session %1$d");
        assertEquals(1, m.groups.size());
        assertEquals(1, m.groups.get(0).rows.size());
    }

    @Test
    public void aPlainApprovalCanBeAllowedAQuestionCannot() throws Exception {
        SidebarModel.Row row = build(true, null).waiting().get(0);
        assertEquals("Bash command: git push origin main", row.line);
        assertNotNull(row.allow());
        ChatModels.Session question = agent("devbox", "@2", "claude", "api", "waiting", null,
            new ChatModels.ApprovalDialog(null, "Which one?", Collections.emptyList(), Collections.emptyList(), false,
                Collections.singletonList(new ChatModels.DialogQuestion("", "Which one?", false, Arrays.asList(
                    new ChatModels.QuestionOption("1", "Yes", "", false),
                    new ChatModels.QuestionOption("2", "No", "", false))))));
        assertNull(SidebarModel.allowOption(question));
        ChatModels.Session always = agent("devbox", "@2", "claude", "api", "waiting", null, approval());
        assertNotEquals(SidebarModel.questionOf(always), SidebarModel.questionOf(question));
        assertFalse(new ChatModels.QuickOption("Yes, and don't ask again", "respond", "option:2").isOneTimeAllow());
        assertFalse(new ChatModels.QuickOption("No", "respond", "deny").isOneTimeAllow());
    }

    private static SidebarModel.Row row(String name, String state, long since, boolean pinned, Long rank) {
        ChatModels.Session s = agent("devbox", "@" + name, "claude", name, state, null, null);
        s.stateSinceMs = since;
        s.pinned = pinned;
        s.rank = rank;
        return new SidebarModel.Row("c:" + name, null, null, s, name, "claude", state, null, true, false);
    }

    private static String states(SidebarModel.Row... rows) {
        StringBuilder out = new StringBuilder();
        for (SidebarModel.InState in : SidebarModel.byState(Arrays.asList(rows))) {
            out.append(in.state).append(':');
            for (SidebarModel.Row row : in.rows) out.append(' ').append(row.name);
            out.append('\n');
        }
        return out.toString();
    }

    @Test
    public void agentsAreInTheOrderOfTheirStates() {
        assertEquals("waiting: b\nerror: e\nworking: a\ndone: c\nidle: d f g\n", states(row("a", "working", 5, false, null),
            row("b", "waiting", 4, false, null), row("c", "done", 3, false, null), row("d", "idle", 9, false, null),
            row("e", "error", 1, false, null), row("f", null, 8, false, null), row("g", "napping", 7, false, null)));
        assertEquals("", states());
    }

    @Test
    public void whatJoinsThoseThatWorkGoesToTheirEnd() {
        assertEquals("working: old new\ndone: new2 old2\n", states(row("new", "working", 9, false, null),
            row("old", "working", 1, false, null), row("old2", "done", 1, false, null), row("new2", "done", 9, false, null)));
    }

    @Test
    public void pinsAndTheUsersOrderGoBeforeTheTime() {
        assertEquals("working: pin second first none\n", states(row("none", "working", 1, false, null),
            row("first", "working", 2, false, 20L), row("second", "working", 3, false, 10L), row("pin", "working", 9, true, null)));
        assertEquals("One without a place is new there", "done: none second first\n", states(row("first", "done", 9, false, 20L),
            row("second", "done", 3, false, 10L), row("none", "done", 1, false, null)));
    }

    @Test
    public void aWindowInTwoTerminalsIsOneAgent() throws Exception {
        List<SidebarModel.Terminal> twice = new ArrayList<>(terminals().subList(0, 1));
        twice.add(0, new SidebarModel.Terminal("t9", 2, "again", null, false, "devbox",
            windows(new String[] {"@1", "chat-panels", "claude", "working"}), null));
        SidebarModel m = SidebarModel.build(twice, agents(), Collections.emptySet(), false, null, "Session %1$d");
        List<SidebarModel.Row> rows = m.agents(m.groups);
        assertEquals(3, rows.size());
        assertEquals("The current terminal is the one to go to", "t1", rows.get(0).terminal);
    }

    @Test
    public void theUsersOrderComesFromTheDaemon() throws Exception {
        JSONObject o = new JSONObject().put("id", "claude:1").put("agent", "claude").put("rank", 7);
        assertEquals(Long.valueOf(7), ChatModels.Session.fromJson(o).rank);
        o.remove("rank");
        assertNull(ChatModels.Session.fromJson(o).rank);
    }

    @Test
    public void badgesThatLookTheSameGetTheLastLetter() throws Exception {
        List<SidebarModel.Terminal> t = Arrays.asList(
            new SidebarModel.Terminal("a", 1, "node-15", null, true, null, new JSONArray(), null),
            new SidebarModel.Terminal("b", 2, "node-16", null, false, null, new JSONArray(), null),
            new SidebarModel.Terminal("c", 3, "laptop", null, false, null, new JSONArray(), null));
        SidebarModel m = SidebarModel.build(t, Collections.emptyList(), Collections.emptySet(), false, null, "Session %1$d");
        assertEquals("n5", m.groups.get(0).badge);
        assertEquals("n6", m.groups.get(1).badge);
        assertEquals("la", m.groups.get(2).badge);
    }
}
