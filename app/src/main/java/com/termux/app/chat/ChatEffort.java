package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.List;

/**
 * The reasoning efforts of a conversation's model and when the agent takes another one. The same rules as in
 * tmux-harness's web UI ({@code lib/controls.ts}).
 */
final class ChatEffort {
    private ChatEffort() { }

    /**
     * The efforts the model takes, the least first; empty when the host names none (or is too old to). The model
     * is found by its id, by the id an alias stands for, by the alias, or (OpenCode, whose sessions may leave it
     * out) without the provider.
     */
    @NonNull
    static List<String> levels(@NonNull List<ChatModels.ModelOption> models, @Nullable String current) {
        if (current == null || current.trim().isEmpty()) return Collections.emptyList();
        String now = unsized(current.trim());
        for (ChatModels.ModelOption m : models) if (unsized(m.id).equals(now)) return m.efforts;
        for (ChatModels.ModelOption m : models) {
            if (m.resolved != null && unsized(m.resolved).equals(now)) return m.efforts;
        }
        List<String> parts = java.util.Arrays.asList(now.split("-"));
        for (ChatModels.ModelOption m : models) {
            String id = unsized(m.id);
            if (id.matches("[a-z]+") && parts.contains(id)) return m.efforts;
        }
        for (ChatModels.ModelOption m : models) {
            if (m.id.substring(m.id.indexOf('/') + 1).equals(now)) return m.efforts;
        }
        return Collections.emptyList();
    }

    /** Without OpenCode's variant and the size of the context window ({@code [1m]}). */
    @NonNull
    private static String unsized(@NonNull String id) {
        int hash = id.indexOf('#');
        return (hash >= 0 ? id.substring(0, hash) : id).replaceFirst("\\[\\w+\\]$", "");
    }

    /** The effort the conversation is at. OpenCode reports none for its {@code default} variant. */
    @Nullable
    static String now(@NonNull ChatModels.Session session) {
        if (session.effort != null && !session.effort.isEmpty()) return session.effort;
        return "opencode".equals(session.agent) ? "default" : null;
    }

    /**
     * Why the agent takes no other effort now, or null. Claude and agy are switched by keys: agy takes them while
     * it works, Claude only between turns.
     */
    @Nullable
    static String busy(@Nullable String agent, @Nullable String state) {
        boolean claude = "claude".equals(agent);
        if (!claude && !"agy".equals(agent)) return null;
        if (claude && "working".equals(state)) return "Claude is working. It switches once it is done.";
        if ("waiting".equals(state) || claude && "error".equals(state)) return "Answer the agent first.";
        return null;
    }

    /** What else a switch does, or null. */
    @Nullable
    static String note(@Nullable String agent) {
        if ("claude".equals(agent)) return "Claude also saves it as the default for new sessions.";
        if ("agy".equals(agent)) return "A running turn goes on with the old one.";
        return null;
    }
}
