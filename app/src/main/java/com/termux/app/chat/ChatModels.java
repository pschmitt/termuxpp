package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Immutable models for TermuxPP Chat View, matching {@code tpp-chatd}'s {@code /v1/} JSON API. */
public final class ChatModels {
    private ChatModels() { }

    public static final class QuickOption {
        @NonNull public final String label;
        @NonNull public final String action;
        @NonNull public final String value;

        public QuickOption(@NonNull String label, @NonNull String action, @NonNull String value) {
            this.label = label;
            this.action = action;
            this.value = value;
        }

        @NonNull
        public static List<QuickOption> listFromJson(@Nullable JSONArray arr) {
            if (arr == null || arr.length() == 0) return Collections.emptyList();
            List<QuickOption> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String label = o.optString("label");
                String action = o.optString("action", "send");
                String value = o.optString("value");
                if (label.isEmpty() || value.isEmpty()) continue;
                list.add(new QuickOption(label, action, value));
            }
            return list;
        }
    }

    /** One numbered option of an approval {@link ApprovalDialog}; answered with the response action {@code option:KEY}. */
    public static final class ApprovalOption {
        @NonNull public final String key;
        @NonNull public final String label;
        public final boolean selected;

        public ApprovalOption(@NonNull String key, @NonNull String label, boolean selected) {
            this.key = key;
            this.label = label;
            this.selected = selected;
        }

        /** A "No, ..." option. */
        public boolean isNegative() {
            return label.regionMatches(true, 0, "no", 0, 2)
                && (label.length() == 2 || !Character.isLetterOrDigit(label.charAt(2)));
        }
    }

    /**
     * The approval or choice dialog the daemon read from the agent's pane ({@code dialog} of the state frame):
     * its question, the command or diff it is about and its numbered options.
     */
    public static final class ApprovalDialog {
        @Nullable public final String title;
        @NonNull public final String question;
        @NonNull public final List<String> detail;
        @NonNull public final List<ApprovalOption> options;

        public ApprovalDialog(@Nullable String title, @NonNull String question, @NonNull List<String> detail,
                      @NonNull List<ApprovalOption> options) {
            this.title = title;
            this.question = question;
            this.detail = detail;
            this.options = options;
        }

        /** The dialog of a state frame, or null when there is none or it is malformed. */
        @Nullable
        public static ApprovalDialog fromJson(@Nullable JSONObject obj) {
            if (obj == null) return null;
            String question = optNonEmpty(obj, "question");
            JSONArray opts = obj.optJSONArray("options");
            if (question == null || opts == null) return null;
            List<ApprovalOption> options = new ArrayList<>(opts.length());
            for (int i = 0; i < opts.length(); i++) {
                JSONObject o = opts.optJSONObject(i);
                if (o == null) continue;
                String key = o.optString("key");
                String label = o.optString("label");
                if (key.isEmpty() || label.isEmpty()) continue;
                options.add(new ApprovalOption(key, label, o.optBoolean("selected", false)));
            }
            if (options.isEmpty()) return null;
            List<String> detail = new ArrayList<>();
            JSONArray lines = obj.optJSONArray("detail");
            if (lines != null) {
                for (int i = 0; i < lines.length(); i++) detail.add(lines.optString(i, ""));
            }
            return new ApprovalDialog(optNonEmpty(obj, "title"), question, detail, options);
        }
    }

    public static final class Session {
        @NonNull public final String id;
        @NonNull public final String agent;
        @NonNull public final String tmuxSession;
        @NonNull public final String windowId;
        public final int windowIndex;
        @NonNull public final String windowName;
        @NonNull public final String paneId;
        @NonNull public final String cwd;
        @Nullable public final String state;
        @Nullable public final String prompt;
        @Nullable public final String title;
        @Nullable public final String lastSnippet;
        @NonNull public final List<QuickOption> options;
        @Nullable public final String host;
        @Nullable public final String endpointUrl;

        public Session(@NonNull String id, @NonNull String agent, @NonNull String tmuxSession,
                       @NonNull String windowId, int windowIndex, @NonNull String windowName,
                       @NonNull String paneId, @NonNull String cwd,
                       @Nullable String state, @Nullable String prompt) {
            this(id, agent, tmuxSession, windowId, windowIndex, windowName, paneId, cwd, state, prompt,
                null, null, Collections.emptyList(), null, null);
        }

        public Session(@NonNull String id, @NonNull String agent, @NonNull String tmuxSession,
                       @NonNull String windowId, int windowIndex, @NonNull String windowName,
                       @NonNull String paneId, @NonNull String cwd,
                       @Nullable String state, @Nullable String prompt,
                       @Nullable String title, @Nullable String lastSnippet,
                       @NonNull List<QuickOption> options) {
            this(id, agent, tmuxSession, windowId, windowIndex, windowName, paneId, cwd, state, prompt,
                title, lastSnippet, options, null, null);
        }

        public Session(@NonNull String id, @NonNull String agent, @NonNull String tmuxSession,
                       @NonNull String windowId, int windowIndex, @NonNull String windowName,
                       @NonNull String paneId, @NonNull String cwd,
                       @Nullable String state, @Nullable String prompt,
                       @Nullable String title, @Nullable String lastSnippet,
                       @NonNull List<QuickOption> options,
                       @Nullable String host, @Nullable String endpointUrl) {
            this.id = id;
            this.agent = agent;
            this.tmuxSession = tmuxSession;
            this.windowId = windowId;
            this.windowIndex = windowIndex;
            this.windowName = windowName;
            this.paneId = paneId;
            this.cwd = cwd;
            this.state = state;
            this.prompt = prompt;
            this.title = title;
            this.lastSnippet = lastSnippet;
            this.options = options;
            this.host = host;
            this.endpointUrl = endpointUrl;
        }

        @NonNull
        public Session withEndpoint(@Nullable String host, @Nullable String endpointUrl) {
            return new Session(id, agent, tmuxSession, windowId, windowIndex, windowName, paneId, cwd,
                state, prompt, title, lastSnippet, options, host, endpointUrl);
        }

        @NonNull
        public static Session fromJson(@NonNull JSONObject obj) throws JSONException {
            return new Session(
                obj.getString("id"),
                obj.optString("agent", "claude"),
                obj.optString("tmuxSession", ""),
                obj.optString("windowId", ""),
                obj.optInt("windowIndex", 0),
                obj.optString("windowName", ""),
                obj.optString("paneId", ""),
                obj.optString("cwd", ""),
                optNonEmpty(obj, "state"),
                optNonEmpty(obj, "prompt"),
                optNonEmpty(obj, "title"),
                optNonEmpty(obj, "lastSnippet"),
                QuickOption.listFromJson(obj.optJSONArray("options"))
            );
        }
    }

    public static final class ImageRef {
        @NonNull public final String id;
        @NonNull public final String url;
        @NonNull public final String mimeType;
        @Nullable public final String alt;

        public ImageRef(@NonNull String id, @NonNull String url, @NonNull String mimeType, @Nullable String alt) {
            this.id = id;
            this.url = url;
            this.mimeType = mimeType;
            this.alt = alt;
        }

        @NonNull
        public static List<ImageRef> listFromJson(@Nullable JSONArray arr) {
            if (arr == null || arr.length() == 0) return Collections.emptyList();
            List<ImageRef> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id");
                String url = o.optString("url");
                if (id.isEmpty() || url.isEmpty()) continue;
                list.add(new ImageRef(id, url, o.optString("mimeType", "image/png"), optNonEmpty(o, "alt")));
            }
            return list;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof ImageRef)) return false;
            ImageRef other = (ImageRef) o;
            return id.equals(other.id) && url.equals(other.url);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, url);
        }
    }

    public enum Kind { USER, ASSISTANT, THINKING, TOOL_CALL, DIFF, SYSTEM, SHELL }

    public static final class Item {
        @NonNull public final String id;
        @NonNull public final Kind kind;
        @Nullable public final String timestamp;
        @NonNull public final String text;
        @Nullable public final String name;
        @Nullable public final String summary;
        @Nullable public final String input;
        @Nullable public final String output;
        @Nullable public final String status;
        @NonNull public final List<ImageRef> images;

        public Item(@NonNull String id, @NonNull Kind kind, @Nullable String timestamp, @NonNull String text,
                    @Nullable String name, @Nullable String summary, @Nullable String input,
                    @Nullable String output, @Nullable String status, @NonNull List<ImageRef> images) {
            this.id = id;
            this.kind = kind;
            this.timestamp = timestamp;
            this.text = text;
            this.name = name;
            this.summary = summary;
            this.input = input;
            this.output = output;
            this.status = status;
            this.images = images;
        }

        @Nullable
        public static Item fromJson(@NonNull JSONObject obj) {
            String id = obj.optString("id");
            String kindStr = obj.optString("kind");
            if (id.isEmpty() || kindStr.isEmpty()) return null;
            String ts = optNonEmpty(obj, "timestamp");
            List<ImageRef> images = ImageRef.listFromJson(obj.optJSONArray("images"));
            switch (kindStr) {
                case "user":
                    return new Item(id, Kind.USER, ts, obj.optString("text", ""),
                        null, null, null, null, null, images);
                case "assistant":
                    return new Item(id, Kind.ASSISTANT, ts, obj.optString("markdown", ""),
                        null, null, null, null, null, images);
                case "thinking":
                    return new Item(id, Kind.THINKING, ts, obj.optString("text", ""),
                        null, null, null, null, null, Collections.emptyList());
                case "tool_call":
                    return new Item(id, Kind.TOOL_CALL, ts, "",
                        obj.optString("name", "tool"),
                        obj.optString("summary", obj.optString("name", "tool")),
                        optNonEmpty(obj, "input"),
                        optNonEmpty(obj, "output"),
                        obj.optString("status", "running"),
                        images);
                case "diff":
                    return new Item(id, Kind.DIFF, ts, obj.optString("diff", ""),
                        obj.optString("path", "file"),
                        obj.optString("path", "file"),
                        null, null,
                        obj.optString("status", "ok"),
                        Collections.emptyList());
                case "shell":
                    // A `!` command the user ran: text is the command
                    return new Item(id, Kind.SHELL, ts, obj.optString("command", ""),
                        null, null, null,
                        optNonEmpty(obj, "output"),
                        obj.optString("status", "running"),
                        Collections.emptyList());
                case "system":
                    return new Item(id, Kind.SYSTEM, ts, obj.optString("text", ""),
                        null, null, null, null, null, Collections.emptyList());
                default:
                    return null;
            }
        }

        public boolean contentEquals(@NonNull Item other) {
            return id.equals(other.id)
                && kind == other.kind
                && text.equals(other.text)
                && Objects.equals(summary, other.summary)
                && Objects.equals(output, other.output)
                && Objects.equals(status, other.status)
                && images.equals(other.images);
        }
    }

    public static final class PendingAttachment {
        @NonNull public final String label;
        @Nullable public final String mimeType;
        @Nullable public final String imageUrl;

        public PendingAttachment(@NonNull String label, @Nullable String mimeType, @Nullable String imageUrl) {
            this.label = label;
            this.mimeType = mimeType;
            this.imageUrl = imageUrl;
        }

        @NonNull
        public static List<PendingAttachment> listFromJson(@Nullable JSONArray arr) {
            if (arr == null || arr.length() == 0) return Collections.emptyList();
            List<PendingAttachment> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String label = o.optString("label", "");
                if (label.isEmpty()) continue;
                list.add(new PendingAttachment(label, optNonEmpty(o, "mimeType"), optNonEmpty(o, "imageUrl")));
            }
            return list;
        }
    }

    public static final class MessagesPage {
        @NonNull public final Session session;
        @NonNull public final List<Item> items;
        @Nullable public final Integer nextCursor;
        public final long byteOffset;
        @Nullable public final String pendingPrompt;
        @NonNull public final List<PendingAttachment> pendingAttachments;

        public MessagesPage(@NonNull Session session, @NonNull List<Item> items,
                            @Nullable Integer nextCursor, long byteOffset,
                            @Nullable String pendingPrompt,
                            @NonNull List<PendingAttachment> pendingAttachments) {
            this.session = session;
            this.items = items;
            this.nextCursor = nextCursor;
            this.byteOffset = byteOffset;
            this.pendingPrompt = pendingPrompt;
            this.pendingAttachments = pendingAttachments;
        }
    }

    @Nullable
    private static String optNonEmpty(@NonNull JSONObject obj, @NonNull String key) {
        if (obj.isNull(key)) return null;
        String value = obj.optString(key, "");
        return value.isEmpty() ? null : value;
    }
}
