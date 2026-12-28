package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * What a gateway told of its hosts. It stays when the connection ends: the gateway then sends only what is new
 * after {@link #at}. A host that is skipped, because SSH reaches it, is known by its name only.
 */
final class ChatGatewayWorld {
    static final class Host {
        /** The gateway's name for it; empty for its own. */
        @NonNull final String name;
        @NonNull final HostSessionList list = new HostSessionList();
        @NonNull String label;
        /** {@code connecting}, {@code live} or {@code lost}. */
        @NonNull String link = "connecting";
        @Nullable String problem;

        Host(@NonNull String name) {
            this.name = name;
            this.label = name;
        }
    }

    /** What a message changed. */
    static final class Changes {
        /** The sessions of a live host. */
        boolean sessions;
        /** Which hosts can be reached. */
        boolean hosts;
        /** The {@code usage} arrays that came, by host. */
        final Map<String, JSONArray> usage = new LinkedHashMap<>();
        /** The hosts whose conversations have other ids now. */
        final Map<String, List<HostSessionList.Replacement>> replaced = new LinkedHashMap<>();
        boolean moves;
    }

    private final Map<String, Host> hosts = new LinkedHashMap<>();
    private Set<String> skipped = new TreeSet<>();
    private String at = "";
    /** Null for a gateway that lets no app move anything. */
    @Nullable private List<ChatMove> moves;

    /** The moves the gateway tells of, oldest first; null when it lets no app move anything. */
    @Nullable
    List<ChatMove> moves() {
        return moves;
    }

    void setMoves(@Nullable List<ChatMove> moves) {
        this.moves = moves;
    }

    /** Applies a {@code news} message. */
    @NonNull
    Changes apply(@NonNull JSONObject news) throws JSONException {
        Changes changes = new Changes();
        at = news.optString("at", at);
        JSONArray all = news.optJSONArray("hosts");
        for (int i = 0; all != null && i < all.length(); i++) {
            JSONObject told = all.optJSONObject(i);
            if (told != null) apply(told, changes);
        }
        if (news.has("moves")) {
            List<ChatMove> told = ChatMove.parse(news.optJSONArray("moves"));
            changes.moves = !told.equals(moves);
            moves = told;
        }
        return changes;
    }

    private void apply(@NonNull JSONObject told, @NonNull Changes changes) throws JSONException {
        String name = told.optString("host", "");
        Host host = hosts.get(name);
        if (host == null) hosts.put(name, host = new Host(name));
        boolean wasLive = isLive(host);
        String label = host.label;
        if (told.has("link")) {
            host.link = told.optString("link", "");
            host.problem = told.isNull("problem") ? null : told.optString("problem", null);
            String now = told.optString("label", "").trim();
            if (!now.isEmpty()) host.label = now;
        }
        // It was on its way before the gateway heard that the host is reached another way
        if (skipped.contains(name)) return;
        boolean full = told.optBoolean("full", false);
        // A change of something we do not have: all of it is on its way
        if (!full && !host.list.isLive()) return;
        boolean changed = full || !label.equals(host.label);
        // The shelf is only told when it changed; a host without one has a daemon that knows no shelf
        JSONArray shelf = told.optJSONArray("shelf");
        if (changed) changed = host.list.apply(new JSONObject().put("type", "snapshot").put("summaries", true)
            .put("host", host.label).put("sessions", full ? new JSONArray() : host.list.raw())
            .putOpt("shelf", full || shelf != null ? shelf : host.list.rawShelf()));
        else if (shelf != null) changed = host.list.apply(new JSONObject().put("type", "shelf.changed").put("shelf", shelf));
        JSONArray sessions = told.optJSONArray("sessions");
        for (int i = 0; sessions != null && i < sessions.length(); i++) {
            JSONObject session = sessions.optJSONObject(i);
            if (session != null) changed |= apply(host.list, session);
        }
        JSONArray gone = told.optJSONArray("gone");
        for (int i = 0; gone != null && i < gone.length(); i++) changed |= remove(host.list, gone.optString(i, ""));
        List<HostSessionList.Replacement> replaced = host.list.takeReplacements();
        if (!replaced.isEmpty()) changes.replaced.put(name, replaced);
        JSONArray usage = told.optJSONArray("usage");
        if (usage != null) changes.usage.put(name, usage);
        boolean live = isLive(host);
        changes.sessions |= changed && live;
        changes.hosts |= live != wasLive;
    }

    private static boolean remove(@NonNull HostSessionList list, @NonNull String pane) throws JSONException {
        return list.apply(new JSONObject().put("type", "session.removed").put("paneId", pane));
    }

    private static boolean apply(@NonNull HostSessionList list, @NonNull JSONObject told) throws JSONException {
        String pane = told.optString("paneId", "");
        JSONObject set = told.optJSONObject("set");
        if (set == null) set = new JSONObject();
        String had = list.idOf(pane);
        boolean changed = false;
        if (had == null || told.optBoolean("new", false)) {
            if (had != null) changed = remove(list, pane);
            set.put("paneId", pane);
            return list.apply(new JSONObject().put("type", "session.added").put("session", set)) || changed;
        }
        JSONArray unset = told.optJSONArray("unset");
        for (int i = 0; unset != null && i < unset.length(); i++) set.put(unset.optString(i), JSONObject.NULL);
        String id = set.isNull("id") ? had : set.optString("id", had);
        if (!id.equals(had)) changed = list.apply(new JSONObject().put("type", "session.replaced")
            .put("old", had).put("new", id).put("paneId", pane));
        return list.apply(new JSONObject().put("type", "session.patched").put("paneId", pane).put("patch", set))
            || changed;
    }

    private boolean isLive(@NonNull Host host) {
        return "live".equals(host.link) && host.list.isLive() && !skipped.contains(host.name);
    }

    /** The hosts whose agents are known and can be reached. */
    @NonNull
    List<Host> live() {
        List<Host> live = new ArrayList<>();
        for (Host host : hosts.values()) if (isLive(host)) live.add(host);
        return live;
    }

    @NonNull
    List<Host> all() {
        return new ArrayList<>(hosts.values());
    }

    @Nullable
    Host get(@NonNull String name) {
        return hosts.get(name);
    }

    @NonNull
    Set<String> skipped() {
        return skipped;
    }

    /** Leaves out the hosts that are {@code reached} another way, by their host names; true if that is news. */
    boolean skip(@NonNull Set<String> reached) {
        Set<String> now = new TreeSet<>();
        for (Host host : hosts.values()) {
            for (String other : reached) {
                if (TerminalFileOpener.sameHost(host.label, other) || TerminalFileOpener.sameHost(host.name, other)) {
                    now.add(host.name);
                }
            }
        }
        if (now.equals(skipped)) return false;
        for (String name : now) {
            Host host = hosts.get(name);
            if (host != null && !skipped.contains(name)) host.list.reset();
        }
        skipped = now;
        return true;
    }

    /** Whether nothing is left to hear from the gateway: every host it has is reached another way. */
    boolean allSkipped() {
        return !hosts.isEmpty() && skipped.size() == hosts.size();
    }

    /** Where to go on; empty when something is missing that only a new start brings. */
    @NonNull
    String since() {
        for (Host host : hosts.values()) {
            if (!skipped.contains(host.name) && !host.list.isLive()) return "";
        }
        return at;
    }
}
