package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;

/** Matches prompts sent from the Chat View with the user messages that come back from the transcript. */
final class ChatSendTracking {

    private ChatSendTracking() {}

    /** Whether {@code item} is the transcript's record of the prompt {@code sent}. */
    static boolean matches(@NonNull String sent, @NonNull ChatModels.Item item) {
        String prompt = sent.trim();
        if (item.kind == ChatModels.Kind.SHELL) {
            // A `!` prompt comes back as a shell item
            String shell = "!" + (item.text != null ? item.text.trim() : "");
            return shell.equals("!" + prompt.replaceFirst("^!\\s*", ""));
        }
        if (item.kind != ChatModels.Kind.USER || item.text == null) return false;
        return sameText(prompt, item.text);
    }

    /**
     * Whether the agent's record {@code recorded} is the prompt {@code sent}: the same words, or ending with them
     * (pasted paths before them). The agent's {@code [Image #N]} markers and how lines are broken do not count:
     * Claude records a pasted image as a marker and may join paragraphs.
     */
    static boolean sameText(@NonNull String sent, @NonNull String recorded) {
        String a = norm(sent);
        String b = norm(recorded);
        return a.equals(b) || (!a.isEmpty() && b.endsWith(a));
    }

    @NonNull
    static String norm(@NonNull String s) {
        return s.replaceAll("\\[Image #\\d+\\]", " ").replaceAll("\\s+", " ").trim();
    }

    /** Whether one of the last user messages of {@code items} is {@code sent}. */
    static boolean confirmedIn(@NonNull List<ChatModels.Item> items, @NonNull String sent) {
        int seen = 0;
        for (int i = items.size() - 1; i >= 0 && seen < 6; i--) {
            ChatModels.Item item = items.get(i);
            if (item.kind != ChatModels.Kind.USER && item.kind != ChatModels.Kind.SHELL) continue;
            seen++;
            if (matches(sent, item)) return true;
        }
        return false;
    }

    /** The first of {@code pending} that {@code item} confirms, else null. */
    @Nullable
    static String firstMatch(@NonNull List<String> pending, @NonNull ChatModels.Item item) {
        for (String sent : pending) {
            if (matches(sent, item)) return sent;
        }
        return null;
    }
}
