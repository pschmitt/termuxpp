package com.termux.app;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.app.chat.ChatModels;
import com.termux.app.chat.ChatShelf;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * What the list and rail sidebars show: the terminals with their tmux windows (or Zellij tabs), and the agents that
 * the hosts' daemons report, matched to those windows by host and window ID. While the Chat View is shown, the rows
 * are conversations: one per agent, also those that no terminal here is attached to.
 */
final class SidebarModel {
    /** A terminal session of the app. */
    static final class Terminal {
        @NonNull final String handle;
        final int number;
        /** The name the user or a bookmark gave it. */
        @Nullable final String name;
        @Nullable final String title;
        final boolean current;
        /** The host its tmux plugin reported. */
        @Nullable final String host;
        @NonNull final JSONArray windows;
        /** The colour of its bookmark. */
        @Nullable final Integer color;

        Terminal(@NonNull String handle, int number, @Nullable String name, @Nullable String title, boolean current,
                 @Nullable String host, @NonNull JSONArray windows, @Nullable Integer color) {
            this.handle = handle;
            this.number = number;
            this.name = empty(name) ? null : name;
            this.title = empty(title) ? null : title;
            this.current = current;
            this.host = empty(host) ? null : host;
            this.windows = windows;
            this.color = color;
        }
    }

    static final class Row {
        /** Stays the same while the row stands for the same window, conversation or terminal. */
        @NonNull final String id;
        /** The terminal that shows it, or null for an agent that no terminal here is attached to. */
        @Nullable final String terminal;
        /** The tmux window, or null for a terminal without windows. */
        @Nullable final String windowId;
        @Nullable final ChatModels.Session chat;
        @NonNull final String name;
        /** The program or agent, for the icon. */
        @Nullable final String program;
        @Nullable final String state;
        @Nullable final String line;
        final boolean agent;
        final boolean current;

        Row(@NonNull String id, @Nullable String terminal, @Nullable String windowId, @Nullable ChatModels.Session chat,
            @NonNull String name, @Nullable String program, @Nullable String state, @Nullable String line,
            boolean agent, boolean current) {
            this.id = id;
            this.terminal = terminal;
            this.windowId = windowId;
            this.chat = chat;
            this.name = name;
            this.program = program;
            this.state = state;
            this.line = line;
            this.agent = agent;
            this.current = current;
        }

        /** Not while the conversation moves to another host and takes no answers here. */
        boolean needsYou() {
            return "waiting".equals(state) && (chat == null || chat.takesAnswers());
        }

        /** The option that allows what the agent asks for, this once; null when it asks something else. */
        @Nullable
        ChatModels.QuickOption allow() {
            return chat == null || !needsYou() ? null : allowOption(chat);
        }

        /** Changes with the question, so that an answer never goes to another one than the user saw. */
        @NonNull
        String question() {
            return chat == null ? "" : questionOf(chat);
        }
    }

    static final class Group {
        @NonNull final String id;
        @NonNull final String name;
        /** At most two characters for the rail. */
        @NonNull String badge;
        @Nullable final String terminal;
        /** Whether the terminal has windows; one without is a single row. */
        final boolean windows;
        @Nullable final Integer color;
        /** The computer the name stands for, or null. */
        @Nullable String host;
        boolean current;
        @NonNull final List<Row> rows = new ArrayList<>();

        Group(@NonNull String id, @NonNull String name, @NonNull String badge, @Nullable String terminal,
              boolean windows, @Nullable Integer color, boolean current) {
            this.id = id;
            this.name = name;
            this.badge = badge;
            this.terminal = terminal;
            this.windows = windows;
            this.color = color;
            this.current = current;
        }

        boolean needsYou() {
            for (Row row : rows) if (row.needsYou()) return true;
            return false;
        }
    }

    /** Whether the rows are conversations. */
    final boolean chat;
    @NonNull final List<Group> groups = new ArrayList<>();

    /** What is on the hosts' shelves, newest first; only while the rows are conversations. */
    @NonNull List<ChatShelf.Item> shelf = java.util.Collections.emptyList();

    private SidebarModel(boolean chat) {
        this.chat = chat;
    }

    /**
     * @param agents The live sessions of all connected hosts.
     * @param liveHosts The hosts whose daemon is connected, also those without an agent.
     * @param chat Whether the Chat View is shown.
     * @param shown The conversation it shows, or null.
     * @param unnamed The name of a terminal without one, formatted with its number.
     */
    @NonNull
    static SidebarModel build(@NonNull List<Terminal> terminals, @NonNull List<ChatModels.Session> agents,
                              @NonNull Set<String> liveHosts, boolean chat, @Nullable ChatModels.Session shown, @NonNull String unnamed) {
        SidebarModel model = new SidebarModel(chat);
        if (chat) {
            model.addConversations(terminals, agents, liveHosts, shown, unnamed);
            model.separateBadges();
            return model;
        }
        for (Terminal t : terminals) {
            boolean windows = t.windows.length() > 0;
            String own = t.name != null ? t.name : windows ? t.host : null;
            String name = own != null ? own : t.title != null ? t.title : String.format(unnamed, t.number);
            Group group = new Group("t:" + t.handle, name, own != null ? badge(own) : String.valueOf(t.number), t.handle,
                windows, t.color, t.current);
            group.host = windows ? t.host : null;
            if (!windows) {
                group.rows.add(new Row(group.id, t.handle, null, null, name, null, null,
                    t.name != null ? t.title : null, false, t.current));
            }
            for (int i = 0; i < t.windows.length(); i++) {
                JSONObject window = t.windows.optJSONObject(i);
                if (window != null) addWindow(group, t, window, agents);
            }
            model.groups.add(group);
        }
        model.separateBadges();
        return model;
    }

    /**
     * The conversations, one group per host however many terminals are attached to it. A connected daemon knows its
     * host's agents; what a terminal last heard from tmux may be from before its connection broke, so it only counts
     * for hosts without one.
     */
    private void addConversations(List<Terminal> terminals, List<ChatModels.Session> agents, Set<String> liveHosts,
                                  @Nullable ChatModels.Session shown, String unnamed) {
        Set<String> live = new HashSet<>();
        for (String host : liveHosts) live.add(DaemonAgentNotifications.hostKey(host));
        for (ChatModels.Session s : agents) live.add(DaemonAgentNotifications.hostKey(s.host));
        // The current terminal first, then the newest: the one most likely to be connected
        List<Terminal> order = new ArrayList<>();
        for (Terminal t : terminals) if (t.current) order.add(t);
        for (int i = terminals.size() - 1; i >= 0; i--) if (!terminals.get(i).current) order.add(terminals.get(i));

        for (Terminal t : terminals) {
            if (t.windows.length() == 0) {
                String name = t.name != null ? t.name : t.title != null ? t.title : String.format(unnamed, t.number);
                Group group = new Group("t:" + t.handle, name, t.name != null ? badge(name) : String.valueOf(t.number),
                    t.handle, false, t.color, t.current);
                group.rows.add(new Row(group.id, t.handle, null, null, name, null, null,
                    t.name != null ? t.title : null, false, false));
                groups.add(group);
                continue;
            }
            String id = groupId(t);
            if (group(id) != null) continue;
            Terminal best = t;
            for (Terminal other : order) if (groupId(other).equals(id) && other.windows.length() > 0) {
                best = other;
                break;
            }
            String name = best.name != null ? best.name : best.host != null ? best.host
                : best.title != null ? best.title : String.format(unnamed, best.number);
            for (ChatModels.Session s : agents) if (sameHost(best.host, s.host)) name = s.host;
            groups.add(new Group(id, name, badge(name), best.handle, true, best.color, best.current));
        }
        Set<String> listed = new HashSet<>();
        for (ChatModels.Session s : agents) {
            String key = DaemonAgentNotifications.hostKey(s.host);
            // One daemon can be reached through two sockets
            if (!listed.add(key + "\n" + s.id)) continue;
            Group home = group("h:" + key);
            if (home == null) {
                String name = empty(s.host) ? s.agentLabel() : s.host;
                home = new Group("h:" + key, name, badge(name), null, true, null, false);
                groups.add(home);
            }
            String terminal = home.terminal;
            for (int i = order.size() - 1; i >= 0; i--)
                if (sameHost(order.get(i).host, s.host) && hasWindow(order.get(i), s.windowId)) terminal = order.get(i).handle;
            home.rows.add(conversation(s, terminal, shown));
        }
        for (Group g : groups) {
            java.util.Collections.sort(g.rows, (a, b) -> Boolean.compare(
                b.chat != null && b.chat.pinned, a.chat != null && a.chat.pinned));
        }
        Set<String> windows = new HashSet<>();
        for (ChatModels.Session s : agents) windows.add(DaemonAgentNotifications.hostKey(s.host) + "\n" + s.windowId);
        for (Terminal t : order) {
            Group group = t.windows.length() == 0 ? null : group(groupId(t));
            if (group == null) continue;
            boolean known = t.host != null && live.contains(DaemonAgentNotifications.hostKey(t.host));
            for (int i = 0; i < t.windows.length(); i++) {
                JSONObject window = t.windows.optJSONObject(i);
                if (window == null) continue;
                Row row = windowRow(group.id + ":" + window.optString("id"), t, window, false);
                String key = (t.host == null ? t.handle : DaemonAgentNotifications.hostKey(t.host)) + "\n" + row.windowId;
                if (known && row.agent || !windows.add(key)) continue;
                group.rows.add(row);
            }
        }
        // The conversation decides which host is the current one, not the terminal behind the Chat View
        Group showing = null;
        for (Group g : groups) for (Row r : g.rows) if (r.current) showing = g;
        if (showing != null) for (Group g : groups) g.current = g == showing;
    }

    private static String groupId(Terminal t) {
        String key = DaemonAgentNotifications.hostKey(t.host);
        return key.isEmpty() ? "t:" + t.handle : "h:" + key;
    }

    private static boolean hasWindow(Terminal t, String windowId) {
        for (int i = 0; i < t.windows.length(); i++) {
            JSONObject window = t.windows.optJSONObject(i);
            if (window != null && windowId.equals(window.optString("id"))) return true;
        }
        return false;
    }

    private static void addWindow(Group group, Terminal t, JSONObject window, List<ChatModels.Session> agents) {
        String windowId = window.optString("id");
        ChatModels.Session s = null;
        if (t.host != null) for (ChatModels.Session other : agents)
            if (windowId.equals(other.windowId) && sameHost(t.host, other.host)
                && (s == null || urgency(other.state) > urgency(s.state))) s = other;
        String rowId = group.id + ":" + windowId;
        boolean current = t.current && window.optBoolean("active");
        group.rows.add(s == null ? windowRow(rowId, t, window, current)
            : new Row(rowId, t.handle, windowId, s, windowName(window), s.agent, s.state, lineOf(s), true, current));
    }

    private static String windowName(JSONObject window) {
        String label = window.optString("label");
        String[] parts = label.split("  ", 2);
        return window.optString("name", parts.length == 2 ? parts[1] : label);
    }

    /** A window as tmux reported it. */
    private static Row windowRow(String rowId, Terminal t, JSONObject window, boolean current) {
        String name = windowName(window);
        String program = window.optString("program", null);
        String state = window.optString("agent", null);
        String line = state != null ? AgentNotificationContent.strip(window.optString("agentPrompt", null))
            : program != null && !program.equals(name) ? program : null;
        return new Row(rowId, t.handle, window.optString("id"), null, name, program, state, line, state != null, current);
    }

    private static Row conversation(ChatModels.Session s, @Nullable String terminal, @Nullable ChatModels.Session shown) {
        boolean current = shown != null && shown.id.equals(s.id) && Objects.equals(shown.host, s.host);
        return new Row("c:" + s.host + ":" + s.id, terminal, s.windowId.isEmpty() ? null : s.windowId, s,
            s.displayName(), s.agent, s.state, snippetOf(s), true, current);
    }

    private void separateBadges() {
        for (Group g : groups) {
            boolean twice = false;
            for (Group other : groups) if (other != g && badge(other.name).equals(g.badge)) twice = true;
            if (!twice || g.name.length() < 3) continue;
            char last = 0;
            for (int i = g.name.length() - 1; i > 0 && last == 0; i--)
                if (Character.isLetterOrDigit(g.name.charAt(i))) last = g.name.charAt(i);
            if (last != 0) g.badge = g.badge.substring(0, 1) + last;
        }
    }

    /** The same model with the hosts' shelves; a host with nothing but a shelf gets a group, for the rail. */
    @NonNull
    SidebarModel withShelf(@NonNull List<ChatShelf.Item> items) {
        if (!chat) return this;
        shelf = items;
        for (ChatShelf.Item item : items) {
            String id = shelfGroup(item);
            if (group(id) != null) continue;
            String name = empty(item.host) ? item.agent : item.host;
            groups.add(new Group(id, name, badge(name), null, true, null, false));
        }
        separateBadges();
        return this;
    }

    /** The ID of the group of the item's host. */
    @NonNull
    static String shelfGroup(@NonNull ChatShelf.Item item) {
        return "h:" + DaemonAgentNotifications.hostKey(item.host);
    }

    /** The states of an agent as the list groups them, what needs the user first (as in tmux-harness's web UI). */
    static final String[] STATES = {"waiting", "error", "working", "done", "idle"};

    /** The agents in one state. */
    static final class InState {
        @NonNull final String state;
        @NonNull final List<Row> rows = new ArrayList<>();

        InState(@NonNull String state) {
            this.state = state;
        }
    }

    /**
     * The rows by state, without the empty ones. Pinned ones first, then in the user's own order. A row that joins
     * those that wait or work goes to their end, so that none above it moves; the others have the newest first.
     */
    @NonNull
    static List<InState> byState(@NonNull List<Row> rows) {
        List<InState> out = new ArrayList<>();
        for (String state : STATES) {
            InState in = new InState(state);
            for (Row row : rows) if (state.equals(stateOf(row))) in.rows.add(row);
            if (in.rows.isEmpty()) continue;
            boolean newestLast = "waiting".equals(state) || "working".equals(state);
            in.rows.sort((a, b) -> {
                int c = Boolean.compare(b.chat != null && b.chat.pinned, a.chat != null && a.chat.pinned);
                if (c == 0) c = byRank(rank(a), rank(b), newestLast);
                if (c == 0) c = newestLast ? Long.compare(since(a), since(b)) : Long.compare(since(b), since(a));
                return c != 0 ? c : a.id.compareTo(b.id);
            });
            out.add(in);
        }
        return out;
    }

    /** What the list does not know is idle. */
    private static String stateOf(Row row) {
        for (String state : STATES) if (state.equals(row.state)) return state;
        return "idle";
    }

    /** One without a place in the user's order comes last where the newest does, else first. */
    private static int byRank(@Nullable Long a, @Nullable Long b, boolean newestLast) {
        if (a != null && b != null) return Long.compare(a, b);
        if (a == null && b == null) return 0;
        return (a == null) == newestLast ? 1 : -1;
    }

    @Nullable
    private static Long rank(Row row) {
        return row.chat == null ? null : row.chat.rank;
    }

    static long since(@NonNull Row row) {
        return row.chat == null ? 0 : row.chat.stateSinceMs;
    }

    /** The agents of {@code from}, each once: two terminals can show the same window, and then the current one counts. */
    @NonNull
    List<Row> agents(@NonNull List<Group> from) {
        java.util.Map<String, Row> rows = new java.util.LinkedHashMap<>();
        for (int pass = 0; pass < 2; pass++) for (Group g : from) {
            if (g.current != (pass == 0)) continue;
            String host = DaemonAgentNotifications.hostKey(g.host);
            for (Row row : g.rows) if (row.agent)
                rows.putIfAbsent(chat ? row.id : (host.isEmpty() ? g.id : host) + "\n" + row.windowId, row);
        }
        return new ArrayList<>(rows.values());
    }

    /** The agents that wait for the user, over all terminals. */
    @NonNull
    List<Row> waiting() {
        List<Row> rows = new ArrayList<>();
        for (Group g : groups) for (Row r : g.rows) if (r.needsYou()) rows.add(r);
        return rows;
    }

    @Nullable
    Group group(@Nullable String id) {
        for (Group g : groups) if (g.id.equals(id)) return g;
        return null;
    }

    /** The group of the shown conversation or terminal, else the first. */
    @Nullable
    Group currentGroup() {
        for (Group g : groups) if (g.current) return g;
        return groups.isEmpty() ? null : groups.get(0);
    }

    @Nullable
    static ChatModels.QuickOption allowOption(@NonNull ChatModels.Session session) {
        AgentNotificationContent content = AgentNotificationContent.of(session, "waiting", null);
        if (content.kind != AgentNotificationContent.Kind.APPROVAL || content.options.isEmpty()) return null;
        ChatModels.QuickOption first = content.options.get(0);
        return first.isOneTimeAllow() ? first : null;
    }

    @NonNull
    static String questionOf(@NonNull ChatModels.Session s) {
        return s.id + "\n" + s.state + "\n" + s.stateSinceMs + "\n" + s.prompt + "\n"
            + (s.dialog == null ? "" : s.dialog.signature());
    }

    /** The line below a tmux window's name: what its agent says, else the topic. */
    @Nullable
    private static String lineOf(ChatModels.Session s) {
        String snippet = snippetOf(s);
        return snippet != null ? snippet : AgentNotificationContent.strip(s.title);
    }

    /** The line below a conversation's name, which is the topic already. */
    @Nullable
    static String snippetOf(ChatModels.Session s) {
        if ("waiting".equals(s.state)) return AgentNotificationContent.of(s, "waiting", null).text;
        return AgentNotificationContent.strip(s.lastSnippet);
    }

    private static int urgency(@Nullable String state) {
        if (state == null) return 0;
        switch (state) {
            case "waiting": return 4;
            case "error": return 3;
            case "working": return 2;
            case "done": return 1;
            default: return 0;
        }
    }

    static boolean sameHost(@Nullable String a, @Nullable String b) {
        String key = DaemonAgentNotifications.hostKey(a);
        return !key.isEmpty() && key.equals(DaemonAgentNotifications.hostKey(b));
    }

    /** The first two letters or digits of a name. */
    @NonNull
    static String badge(@NonNull String name) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < name.length() && out.length() < 2; i++)
            if (Character.isLetterOrDigit(name.charAt(i))) out.append(name.charAt(i));
        return out.length() > 0 ? out.toString() : "~";
    }

    private static boolean empty(@Nullable String text) {
        return text == null || text.trim().isEmpty();
    }
}
