package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The agent sessions of one host, kept up to date from the frames of the daemon's {@code /v1/events} stream:
 * {@code snapshot} (all sessions, on connect and after the daemon dropped events), {@code session.added} and
 * {@code session.updated} (upserts), {@code session.patched} (only the changed fields of a pane's session),
 * {@code session.removed}, {@code shelf.changed} (the whole shelf, which a snapshot has as {@code shelf}). Other frames and unknown fields are ignored.
 * The list is not live before the first snapshot and after {@link #reset()}. Sessions carry the daemon's
 * {@code title}, {@code lastSnippet} and {@code options}; a snapshot with {@code "summaries": true} promises that
 * they are current.
 */
final class HostSessionList {
    private final Map<String, ChatModels.Session> sessions = new LinkedHashMap<>();
    /** The sessions as they came, by pane: what a {@code session.patched} applies to. */
    private final Map<String, JSONObject> raw = new LinkedHashMap<>();
    @Nullable private String host;
    private boolean live;
    private boolean summaries;
    /** What is on the host's shelf, newest first, or null when its daemon has none (an older one). */
    @Nullable private JSONArray rawShelf;
    @Nullable private List<ChatShelf.Item> shelf;
    private final List<Replacement> replacements = new ArrayList<>();

    /** A {@code session.replaced} frame: the session of {@code paneId} is {@code newId} now, not {@code oldId}. */
    static final class Replacement {
        @NonNull final String oldId;
        @NonNull final String newId;
        @NonNull final String paneId;

        Replacement(@NonNull String oldId, @NonNull String newId, @NonNull String paneId) {
            this.oldId = oldId;
            this.newId = newId;
            this.paneId = paneId;
        }
    }

    /** The replacements applied since the last call, oldest first. */
    @NonNull
    synchronized List<Replacement> takeReplacements() {
        List<Replacement> out = new ArrayList<>(replacements);
        replacements.clear();
        return out;
    }

    /** Applies one text frame; true if the list or the host changed. */
    boolean apply(@NonNull String frame) {
        JSONObject obj;
        try {
            obj = new JSONObject(frame);
        } catch (Exception e) {
            return false;
        }
        return apply(obj);
    }

    /** The sessions as they came, for another snapshot. */
    @NonNull
    synchronized JSONArray raw() {
        return new JSONArray(raw.values());
    }

    /** The id of the session in a pane, or null. */
    @Nullable
    synchronized String idOf(@NonNull String paneId) {
        JSONObject session = raw.get(paneId);
        return session == null ? null : session.optString("id", "");
    }

    /** Applies one frame, which the list keeps; true if the list or the host changed. */
    synchronized boolean apply(@NonNull JSONObject obj) {
        switch (obj.optString("type", "")) {
            case "snapshot": {
                Map<String, ChatModels.Session> fresh = new LinkedHashMap<>();
                JSONArray arr = obj.optJSONArray("sessions");
                raw.clear();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        ChatModels.Session s = parse(arr.optJSONObject(i));
                        if (s != null) {
                            fresh.put(s.id, s);
                            raw.put(s.paneId, arr.optJSONObject(i));
                        }
                    }
                }
                boolean shelved = setShelf(obj.optJSONArray("shelf"));
                String newHost = obj.optString("host", "").trim();
                if (newHost.isEmpty()) newHost = null;
                boolean changed = !live || shelved || !sameSessions(fresh) || !java.util.Objects.equals(host, newHost);
                sessions.clear();
                sessions.putAll(fresh);
                host = newHost;
                live = true;
                // Daemons that keep titles, snippets and quick options current say so; older ones send none.
                summaries = obj.optBoolean("summaries", false);
                return changed;
            }
            case "shelf.changed": {
                JSONArray now = obj.optJSONArray("shelf");
                return now != null && live && setShelf(now);
            }
            case "session.added":
            case "session.updated": {
                ChatModels.Session s = parse(obj.optJSONObject("session"));
                if (s == null) return false;
                raw.put(s.paneId, obj.optJSONObject("session"));
                ChatModels.Session old = sessions.put(s.id, s);
                return old == null || !same(old, s);
            }
            case "session.patched": {
                // By pane: the patch may change the id
                JSONObject whole = raw.get(obj.optString("paneId", ""));
                JSONObject patch = obj.optJSONObject("patch");
                if (whole == null || patch == null) return false;
                String oldId = whole.optString("id", "");
                try {
                    ChatDeltas.patch(whole, patch);
                } catch (org.json.JSONException e) {
                    return false;
                }
                ChatModels.Session s = parse(whole);
                if (s == null) return false;
                boolean moved = !oldId.equals(s.id) && sessions.remove(oldId) != null;
                ChatModels.Session old = sessions.put(s.id, s);
                return moved || old == null || !same(old, s);
            }
            case "session.replaced": {
                // The pane's session got another id: move it at once, the new one's frame fills in the details.
                String oldId = obj.optString("old", "");
                String newId = obj.optString("new", "");
                if (oldId.isEmpty() || newId.isEmpty() || oldId.equals(newId)) return false;
                String paneId = obj.optString("paneId", "");
                ChatModels.Session old = sessions.remove(oldId);
                if (old != null && !sessions.containsKey(newId)) sessions.put(newId, old.withId(newId));
                if (paneId.isEmpty() && old != null) paneId = old.paneId;
                replacements.add(new Replacement(oldId, newId, paneId));
                return true;
            }
            case "session.removed": {
                String id = obj.optString("id", "");
                String paneId = obj.optString("paneId", "");
                raw.remove(paneId);
                if (!id.isEmpty()) return sessions.remove(id) != null;
                if (paneId.isEmpty()) return false;
                return sessions.values().removeIf(s -> paneId.equals(s.paneId));
            }
            default:
                return false;
        }
    }

    private boolean setShelf(@Nullable JSONArray now) {
        List<ChatShelf.Item> items = now == null ? null : ChatShelf.parse(now);
        boolean changed = !java.util.Objects.equals(items, shelf);
        rawShelf = now;
        shelf = items;
        return changed;
    }

    /** The shelf as it came, for another snapshot; null when the daemon has none. */
    @Nullable
    synchronized JSONArray rawShelf() {
        return rawShelf;
    }

    /** What is on the shelf, newest first; null while the list is not live and for a daemon without a shelf. */
    @Nullable
    synchronized List<ChatShelf.Item> shelf(@Nullable String endpointUrl) {
        if (!live || shelf == null) return null;
        List<ChatShelf.Item> list = new ArrayList<>(shelf.size());
        for (ChatShelf.Item item : shelf) list.add(item.withEndpoint(host, endpointUrl));
        return list;
    }

    /** The stream ended: the list is stale. */
    synchronized void reset() {
        sessions.clear();
        raw.clear();
        setShelf(null);
        live = false;
        summaries = false;
    }

    synchronized boolean isLive() {
        return live;
    }

    /** Whether the sessions of this stream carry {@code title}, {@code lastSnippet} and {@code options}. */
    synchronized boolean hasSummaries() {
        return live && summaries;
    }

    /** Whether a conversation of the host is on its way to another one. */
    synchronized boolean isMoving() {
        for (ChatModels.Session s : sessions.values()) if (s.moving != null) return true;
        if (shelf != null) for (ChatShelf.Item item : shelf) if (item.moving != null) return true;
        return false;
    }

    @Nullable
    synchronized String host() {
        return host;
    }

    /**
     * The sessions like {@link #sessions(String)}, or null when this stream cannot serve the caller: it is not
     * live, or {@code needSummaries} and its daemon sends no summaries (the caller then asks {@code /v1/sessions}).
     */
    @Nullable
    synchronized List<ChatModels.Session> sessionsFor(@Nullable String endpointUrl, boolean needSummaries) {
        if (!live || (needSummaries && !summaries)) return null;
        return sessions(endpointUrl);
    }

    /** The sessions, tagged with the host and the endpoint they come from. */
    @NonNull
    synchronized List<ChatModels.Session> sessions(@Nullable String endpointUrl) {
        List<ChatModels.Session> list = new ArrayList<>(sessions.size());
        for (ChatModels.Session s : sessions.values()) list.add(s.withEndpoint(host, endpointUrl));
        return list;
    }

    @Nullable
    private static ChatModels.Session parse(@Nullable JSONObject obj) {
        if (obj == null) return null;
        try {
            return ChatModels.Session.fromJson(obj);
        } catch (Exception e) {
            return null;
        }
    }

    private boolean sameSessions(Map<String, ChatModels.Session> other) {
        if (other.size() != sessions.size()) return false;
        for (Map.Entry<String, ChatModels.Session> e : other.entrySet()) {
            ChatModels.Session mine = sessions.get(e.getKey());
            if (mine == null || !same(mine, e.getValue())) return false;
        }
        return true;
    }

    private static boolean same(ChatModels.Session a, ChatModels.Session b) {
        return a.agent.equals(b.agent) && a.tmuxSession.equals(b.tmuxSession) && a.windowId.equals(b.windowId)
            && a.windowIndex == b.windowIndex && a.windowName.equals(b.windowName) && a.paneId.equals(b.paneId)
            && a.cwd.equals(b.cwd) && java.util.Objects.equals(a.state, b.state)
            && java.util.Objects.equals(a.prompt, b.prompt) && java.util.Objects.equals(a.title, b.title)
            && java.util.Objects.equals(a.lastSnippet, b.lastSnippet) && a.options.equals(b.options)
            && java.util.Objects.equals(a.look, b.look) && java.util.Objects.equals(a.model, b.model)
            && java.util.Objects.equals(a.permissionMode, b.permissionMode)
            && java.util.Objects.equals(a.hooks, b.hooks) && java.util.Objects.equals(a.moving, b.moving)
            && a.tasks.equals(b.tasks) && a.artifacts.equals(b.artifacts) && a.panels.equals(b.panels) && a.stateSinceMs == b.stateSinceMs
            && a.pinned == b.pinned && java.util.Objects.equals(a.rank, b.rank) && sameDialog(a.dialog, b.dialog);
    }

    private static boolean sameDialog(ChatModels.ApprovalDialog a, ChatModels.ApprovalDialog b) {
        return a == null ? b == null : b != null && a.signature().equals(b.signature());
    }
}
