package com.termux.app.chat;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The prompts that went out and that the daemon has not answered yet, by the id each was sent with. When the connection
 * was lost in between, {@link #ask} finds out what became of them, so that none is lost and none is typed twice.
 * On the main thread only.
 */
final class ChatUnansweredSends<T> {
    /** How often to look again after a prompt that the daemon is still typing. */
    static final long AGAIN_MS = 1500L;

    interface Host<T> {
        /** The daemon typed it; {@code outcome} says how far it got. */
        void onSent(@NonNull T send, @NonNull ChatClient.SendOutcome outcome);

        /** The daemon could not send it. */
        void onRefused(@NonNull T send, @NonNull ChatClient.SendOutcome outcome);

        /** It never reached the daemon: sending it again, with the same id, is safe. */
        void onNeverCame(@NonNull T send);

        /** A daemon that knows no ids: only the transcript can tell. */
        default void onUnknown(@NonNull T send) { }
    }

    private static final class Entry<T> {
        String sessionId;
        final T send;

        Entry(String sessionId, T send) {
            this.sessionId = sessionId;
            this.send = send;
        }
    }

    private final Host<T> host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, Entry<T>> sends = new LinkedHashMap<>();

    ChatUnansweredSends(@NonNull Host<T> host) {
        this.host = host;
    }

    void add(@NonNull String operationId, @NonNull String sessionId, @NonNull T send) {
        sends.put(operationId, new Entry<>(sessionId, send));
    }

    /** The daemon answered, or the user took the prompt back. Null when it is not (or no longer) in here. */
    @Nullable
    T remove(@Nullable String operationId) {
        Entry<T> entry = operationId != null ? sends.remove(operationId) : null;
        return entry != null ? entry.send : null;
    }

    /** The prompts of {@code sessionId}. */
    @NonNull
    List<T> of(@NonNull String sessionId) {
        List<T> found = new ArrayList<>();
        for (Entry<T> e : sends.values()) if (e.sessionId.equals(sessionId)) found.add(e.send);
        return found;
    }

    /** The daemon gave the conversation another id. */
    void move(@NonNull String oldId, @NonNull String newId) {
        for (Entry<T> e : sends.values()) if (e.sessionId.equals(oldId)) e.sessionId = newId;
    }

    boolean contains(@NonNull String operationId) {
        return sends.containsKey(operationId);
    }

    /** Asks for each prompt of {@code sessionId}: call it when the conversation's stream is there again. */
    void ask(@NonNull ChatClient client, @NonNull String sessionId) {
        List<String> ids = new ArrayList<>();
        for (Map.Entry<String, Entry<T>> e : sends.entrySet()) {
            if (e.getValue().sessionId.equals(sessionId)) ids.add(e.getKey());
        }
        for (String id : ids) askFor(client, id);
    }

    private void askFor(@NonNull ChatClient client, @NonNull String id) {
        Entry<T> asked = sends.get(id);
        if (asked == null) return;
        client.fetchSendOutcome(id, new ChatClient.Callback<ChatClient.SendOutcome>() {
            @Override
            public void onSuccess(ChatClient.SendOutcome outcome) {
                // Answered, taken back or sent again meanwhile
                if (sends.get(id) != asked) return;
                if (outcome.state == ChatClient.SendOutcome.State.RUNNING) {
                    handler.postDelayed(() -> {
                        if (sends.get(id) == asked) askFor(client, id);
                    }, AGAIN_MS);
                    return;
                }
                sends.remove(id);
                switch (outcome.state) {
                    case SENT: host.onSent(asked.send, outcome); break;
                    case FAILED: host.onRefused(asked.send, outcome); break;
                    case NEVER_CAME: host.onNeverCame(asked.send); break;
                    default: host.onUnknown(asked.send);
                }
            }

            @Override
            public void onError(@NonNull String message) {
                // No connection again: the next stream asks
            }
        });
    }
}
