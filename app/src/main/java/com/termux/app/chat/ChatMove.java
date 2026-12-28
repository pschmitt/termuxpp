package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * A conversation's move to another host as the web gateway has it, which carries it out ({@code docs/app-api.md} of
 * tmux-harness, "Moves"). It knows more than the conversation's daemon ({@link ChatMoving}): why one failed, and the
 * moves of recorded conversations. Hosts are named as the gateway names them, its own with the empty name.
 */
final class ChatMove {
    static final String DONE = "done";
    static final String FAILED = "failed";
    static final String CANCELLED = "cancelled";

    final long id;
    @NonNull final String from;
    @NonNull final String to;
    /** The conversation's ID at {@link #from}. */
    @NonNull final String session;
    @NonNull final String title;
    @NonNull final String phase;
    /** What the conversation is called at {@link #to}, once it is there. */
    @Nullable final String arrived;
    /** Why it failed, or what the agent over there asks. */
    @NonNull final String message;
    /** The last lines of an agent that ended over there. */
    @NonNull final List<String> said;
    /** It is not opened there. */
    final boolean kept;
    private final long bytes;
    private final long total;
    private final long rate;

    private ChatMove(@NonNull JSONObject o) {
        id = o.optLong("id");
        from = text(o, "from");
        to = text(o, "to");
        session = text(o, "session");
        title = text(o, "title");
        phase = text(o, "phase");
        String there = text(o, "arrived");
        arrived = there.isEmpty() ? null : there;
        message = text(o, "message");
        kept = o.optBoolean("kept", false);
        List<String> lines = new ArrayList<>();
        JSONArray all = o.optJSONArray("said");
        for (int i = 0; all != null && i < all.length(); i++) lines.add(all.optString(i, ""));
        said = Collections.unmodifiableList(lines);
        JSONObject copied = o.optJSONObject("copied");
        bytes = copied == null ? 0 : Math.max(0, copied.optLong("bytes", 0));
        total = copied == null ? 0 : Math.max(0, copied.optLong("total", 0));
        rate = copied == null ? 0 : Math.max(0, Math.round(copied.optDouble("rate", 0)));
    }

    @NonNull
    private static String text(@NonNull JSONObject o, @NonNull String key) {
        return o.isNull(key) ? "" : o.optString(key, "");
    }

    @NonNull
    static ChatMove fromJson(@NonNull JSONObject o) {
        return new ChatMove(o);
    }

    @NonNull
    static List<ChatMove> parse(@Nullable JSONArray moves) {
        List<ChatMove> all = new ArrayList<>();
        for (int i = 0; moves != null && i < moves.length(); i++) {
            JSONObject o = moves.optJSONObject(i);
            if (o != null) all.add(new ChatMove(o));
        }
        return all;
    }

    boolean isOver() {
        return DONE.equals(phase) || FAILED.equals(phase) || CANCELLED.equals(phase);
    }

    boolean hasFailed() {
        return FAILED.equals(phase);
    }

    /** Until the old one closes. */
    boolean canBeCancelled() {
        return !isOver() && !ChatMoving.CLOSING.equals(phase);
    }

    boolean isOf(@NonNull String host, @NonNull String conversation) {
        return from.equals(host) && session.equals(conversation);
    }

    /** How far it is, for a conversation whose daemon does not tell; {@code place}: what the other host is called. */
    @Nullable
    ChatMoving progress(@NonNull String place) {
        return isOver() ? null : new ChatMoving(place, phase, bytes, total, rate, arrived);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof ChatMove)) return false;
        ChatMove o = (ChatMove) other;
        return id == o.id && phase.equals(o.phase) && bytes == o.bytes && total == o.total && rate == o.rate
            && Objects.equals(arrived, o.arrived) && message.equals(o.message) && said.equals(o.said) && kept == o.kept;
    }

    @Override
    public int hashCode() {
        return Long.hashCode(id);
    }

    /** Something the user has to know before a move. */
    static final class Note {
        @NonNull final String code;
        @NonNull final String text;
        @NonNull final List<String> items;

        Note(@NonNull JSONObject o) {
            code = ChatMove.text(o, "code");
            text = ChatMove.text(o, "text");
            List<String> all = new ArrayList<>();
            JSONArray given = o.optJSONArray("items");
            for (int i = 0; given != null && i < given.length(); i++) all.add(given.optString(i, ""));
            items = Collections.unmodifiableList(all);
        }
    }

    /** What a move would mean. */
    static final class Plan {
        /** The agent is at work or waits for an answer: it finishes that first. */
        final boolean busy;
        /** The project is cloned over there first. */
        final boolean clones;
        /** Whether the project's git state goes along or stays; null when there is nothing to choose. */
        @Nullable final Boolean brings;
        @NonNull final List<Note> notes;

        Plan(@NonNull JSONObject o) {
            busy = !ChatMove.text(o, "busy").isEmpty();
            clones = !ChatMove.text(o, "clone").isEmpty();
            String tree = ChatMove.text(o, "tree");
            brings = tree.equals("goes") ? Boolean.TRUE : tree.equals("stays") ? Boolean.FALSE : null;
            List<Note> all = new ArrayList<>();
            JSONArray given = o.optJSONArray("notes");
            for (int i = 0; given != null && i < given.length(); i++) {
                JSONObject note = given.optJSONObject(i);
                if (note != null) all.add(new Note(note));
            }
            notes = Collections.unmodifiableList(all);
        }

        @NonNull
        JSONArray codes() {
            JSONArray codes = new JSONArray();
            for (Note note : notes) codes.put(note.code);
            return codes;
        }
    }

    /** A conversation that can be moved. */
    static final class Subject {
        enum Kind { OPEN, SHELVED, RECORDED }

        @NonNull final Kind kind;
        @Nullable final String host;
        @Nullable final String endpoint;
        /** The ID its session has, or had. */
        @NonNull final String id;
        @NonNull final String title;

        Subject(@NonNull Kind kind, @Nullable String host, @Nullable String endpoint, @NonNull String id,
                @NonNull String title) {
            this.kind = kind;
            this.host = host;
            this.endpoint = endpoint;
            this.id = id;
            this.title = title;
        }

        @NonNull
        static Subject of(@NonNull ChatModels.Session s) {
            return new Subject(Kind.OPEN, s.host, s.endpointUrl, s.id, s.displayName());
        }

        @NonNull
        static Subject of(@NonNull ChatShelf.Item item) {
            return new Subject(Kind.SHELVED, item.host, item.endpointUrl, item.id, item.title);
        }

        boolean hasWindow() {
            return kind == Kind.OPEN;
        }
    }

    /** A host to move to. */
    static final class Place {
        @NonNull final String name;
        @NonNull final String label;
        final boolean connected;

        Place(@NonNull String name, @NonNull String label, boolean connected) {
            this.name = name;
            this.label = label;
            this.connected = connected;
        }
    }
}
