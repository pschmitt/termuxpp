package com.termux.app;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.app.chat.ChatModels;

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

        boolean needsYou() {
            return "waiting".equals(state);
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

    private SidebarModel(boolean chat) {
        this.chat = chat;
    }

    /**
     * @param agents The live sessions of all connected hosts.
     * @param chat Whether the Chat View is shown.
     * @param shown The conversation it shows, or null.
     * @param unnamed The name of a terminal without one, formatted with its number.
     */
    @NonNull
    static SidebarModel build(@NonNull List<Terminal> terminals, @NonNull List<ChatModels.Session> agents,
                              boolean chat, @Nullable ChatModels.Session shown, @NonNull String unnamed) {
        SidebarModel model = new SidebarModel(chat);
        Set<ChatModels.Session> used = new HashSet<>();
        for (Terminal t : terminals) {
            boolean windows = t.windows.length() > 0;
            String own = t.name != null ? t.name : windows ? t.host : null;
            String name = own != null ? own : t.title != null ? t.title : String.format(unnamed, t.number);
            Group group = new Group("t:" + t.handle, name, own != null ? badge(own) : String.valueOf(t.number), t.handle,
                windows, t.color, t.current);
            if (!windows) {
                group.rows.add(new Row(group.id, t.handle, null, null, name, null, null,
                    t.name != null ? t.title : null, false, t.current && !chat));
            }
            for (int i = 0; i < t.windows.length(); i++) {
                JSONObject window = t.windows.optJSONObject(i);
                if (window != null) addWindow(group, t, window, agents, chat, shown, used);
            }
            model.groups.add(group);
        }
        if (chat) {
            for (ChatModels.Session s : agents) if (!used.contains(s)) model.addUnattached(s, terminals, shown);
            // The conversation decides which terminal is the current one, not the terminal behind the Chat View.
            Group showing = null;
            for (Group g : model.groups) for (Row r : g.rows) if (r.current) showing = g;
            if (showing != null) for (Group g : model.groups) g.current = g == showing;
        }
        model.separateBadges();
        return model;
    }

    private static void addWindow(Group group, Terminal t, JSONObject window, List<ChatModels.Session> agents,
                                  boolean chat, @Nullable ChatModels.Session shown, Set<ChatModels.Session> used) {
        String windowId = window.optString("id");
        String label = window.optString("label");
        String[] parts = label.split("  ", 2);
        String name = window.optString("name", parts.length == 2 ? parts[1] : label);
        List<ChatModels.Session> here = new ArrayList<>();
        boolean elsewhere = false;
        if (t.host != null) for (ChatModels.Session s : agents) {
            if (!windowId.equals(s.windowId) || !sameHost(t.host, s.host)) continue;
            // Two terminals can show the same tmux session; a conversation is listed once.
            if (chat && !used.add(s)) elsewhere = true;
            else here.add(s);
        }
        String rowId = group.id + ":" + windowId;
        if (chat && !here.isEmpty()) {
            for (ChatModels.Session s : here) group.rows.add(conversation(s, t.handle, shown));
            return;
        }
        if (elsewhere) return;
        boolean current = !chat && t.current && window.optBoolean("active");
        if (!here.isEmpty()) {
            ChatModels.Session s = here.get(0);
            for (ChatModels.Session other : here) if (urgency(other.state) > urgency(s.state)) s = other;
            group.rows.add(new Row(rowId, t.handle, windowId, s, name, s.agent, s.state, lineOf(s), true, current));
            return;
        }
        String program = window.optString("program", null);
        String state = window.optString("agent", null);
        String line = state != null ? AgentNotificationContent.strip(window.optString("agentPrompt", null))
            : program != null && !program.equals(name) ? program : null;
        group.rows.add(new Row(rowId, t.handle, windowId, null, name, program, state, line, state != null, current));
    }

    private void addUnattached(ChatModels.Session s, List<Terminal> terminals, @Nullable ChatModels.Session shown) {
        String key = DaemonAgentNotifications.hostKey(s.host);
        Group home = null;
        for (int i = 0; home == null && i < terminals.size(); i++)
            if (sameHost(terminals.get(i).host, s.host)) home = groups.get(i);
        for (Group g : groups) if (home == null && g.id.equals("h:" + key)) home = g;
        if (home == null) {
            String name = empty(s.host) ? s.agentLabel() : s.host;
            home = new Group("h:" + key, name, badge(name), null, true, null, false);
            groups.add(home);
        }
        home.rows.add(conversation(s, home.terminal, shown));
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
    private static String snippetOf(ChatModels.Session s) {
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
