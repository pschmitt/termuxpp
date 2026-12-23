package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** The recorded conversations of a host ({@code /v1/history} of its daemon), also the ones that no longer run. */
final class ChatRecorded {
    static final class Entry {
        /** The configured agent, such as {@code claude-work}. */
        @NonNull final String agent;
        @NonNull final String kind;
        @NonNull final String id;
        @NonNull final String title;
        @NonNull final String cwd;
        final long updatedAtMs;
        /** It is open in a tmux window. */
        final boolean open;
        /** Its folder is gone, so the agent cannot start in it. */
        final boolean missing;
        /** It was recorded on another machine. */
        final boolean remote;
        /** The part of a message that contains what was searched; null when title or folder match. */
        @Nullable final Message match;

        Entry(@NonNull JSONObject o) {
            agent = o.optString("agent", "");
            kind = o.optString("kind", agent);
            id = o.optString("id", "");
            title = o.optString("title", "");
            cwd = o.optString("cwd", "");
            updatedAtMs = Math.round(o.optDouble("updatedAt", 0) * 1000);
            open = !o.isNull("session") && !o.optString("session", "").isEmpty();
            missing = o.optBoolean("missing", false);
            remote = o.optBoolean("remote", false);
            JSONObject found = o.optJSONObject("match");
            match = found == null ? null : new Message(found);
        }
    }

    static final class Message {
        final boolean user;
        @NonNull final String text;

        Message(@NonNull JSONObject o) {
            user = "user".equals(o.optString("role"));
            text = o.optString("text", "");
        }
    }

    static final class Page {
        final List<Entry> entries = new ArrayList<>();
        /** Where the next page starts; null at the end. */
        @Nullable final Double next;

        Page(@NonNull JSONObject o) {
            JSONArray items = o.optJSONArray("items");
            for (int i = 0; items != null && i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item != null) entries.add(new Entry(item));
            }
            double at = o.optDouble("next", Double.NaN);
            next = Double.isNaN(at) ? null : at;
        }
    }

    /** What to list; without anything set, all. */
    static final class Query {
        @NonNull String text = "";
        /** Also look into the messages, which takes longer. */
        boolean messages;
        @Nullable String agent;
        @Nullable String cwd;
        @Nullable Double before;
    }

    /** The answer to opening a conversation. */
    interface Opened extends ChatClient.Callback<ChatModels.Session> {
        /** Another program has it open; opening it twice needs {@code force}. */
        void onOpenElsewhere();
    }

    @NonNull
    static List<Message> messages(@NonNull JSONObject o) {
        List<Message> list = new ArrayList<>();
        JSONArray items = o.optJSONArray("messages");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item != null) list.add(new Message(item));
        }
        return list;
    }

    private ChatRecorded() { }
}
