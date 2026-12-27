package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What an open conversations sheet follows: the live lists of the session hub, and the one answer of the hosts
 * that do not stream. The sheet opens before that answer is there, so a slow connection does not hold it up.
 * Main thread.
 */
final class ChatConversationsSource implements ChatConversationsSheet.LiveSource {
    private final ChatConversationsSheet.LiveSource hub;
    private final Map<String, List<ChatModels.Session>> answered = new LinkedHashMap<>();
    private boolean loading = true;
    @Nullable private Runnable onChanged;

    ChatConversationsSource(@NonNull ChatConversationsSheet.LiveSource hub) {
        this.hub = hub;
    }

    /** The conversations to open with: the live lists, and for the other hosts what was known last. */
    @NonNull
    static List<ChatModels.Session> initial(@NonNull ChatConversationsSheet.LiveSource hub,
                                            @NonNull List<ChatModels.Session> known) {
        Map<String, List<ChatModels.Session>> live = hub.snapshot();
        Map<String, ChatModels.Session> out = new LinkedHashMap<>();
        for (List<ChatModels.Session> sessions : live.values()) {
            for (ChatModels.Session s : sessions) out.putIfAbsent(ChatConversationsSheet.keyOf(s), s);
        }
        for (ChatModels.Session s : known) {
            if (s.endpointUrl == null || !live.containsKey(s.endpointUrl)) {
                out.putIfAbsent(ChatConversationsSheet.keyOf(s), s);
            }
        }
        return new ArrayList<>(out.values());
    }

    /** The hosts answered. A host that did not is left out: its rows stay as they are. */
    void onAnswer(@NonNull ChatClient.DiscoveryResult result) {
        for (String url : result.connectedHosts.values()) answered.put(url, new ArrayList<>());
        for (ChatModels.Session s : result.sessions) {
            if (s.endpointUrl == null) continue;
            List<ChatModels.Session> list = answered.get(s.endpointUrl);
            if (list == null) answered.put(s.endpointUrl, list = new ArrayList<>());
            list.add(s);
        }
        finish();
    }

    /** No host answered. */
    void onFailed() {
        finish();
    }

    private void finish() {
        loading = false;
        if (onChanged != null) onChanged.run();
    }

    @NonNull
    @Override
    public List<ChatShelf.Item> shelf() {
        return hub.shelf();
    }

    @Override
    public boolean isLoading() {
        return loading;
    }

    @NonNull
    @Override
    public Map<String, List<ChatModels.Session>> snapshot() {
        Map<String, List<ChatModels.Session>> all = new LinkedHashMap<>(answered);
        all.putAll(hub.snapshot());
        return all;
    }

    @NonNull
    @Override
    public Runnable subscribe(@NonNull Runnable changed) {
        onChanged = changed;
        Runnable unsubscribe = hub.subscribe(changed);
        return () -> {
            onChanged = null;
            unsubscribe.run();
        };
    }
}
