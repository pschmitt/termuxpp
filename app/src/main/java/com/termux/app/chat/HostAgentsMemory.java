package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the app remembers of each host daemon's {@code GET /v1/agents} answer. An answer is kept, and so is a 404
 * (an old daemon without the endpoint: an empty list). A failed request (timeout, connection error) is
 * remembered as nothing, so the next look asks again; {@link #failed} says whether to retry right away, once.
 * Main thread.
 */
final class HostAgentsMemory {
    private final Map<String, List<ChatClient.HostAgent>> byUrl = new HashMap<>();
    private final Set<String> retried = new HashSet<>();

    @Nullable
    List<ChatClient.HostAgent> get(@NonNull String url) {
        return byUrl.get(url);
    }

    void loaded(@NonNull String url, @NonNull List<ChatClient.HostAgent> agents) {
        byUrl.put(url, agents);
        retried.remove(url);
    }

    /** The daemon answered 404: it has no agent list, and asking again does not change that. */
    void notFound(@NonNull String url) {
        byUrl.put(url, Collections.emptyList());
    }

    /** The request failed: nothing is remembered. Returns whether the caller should retry once now. */
    boolean failed(@NonNull String url) {
        return retried.add(url);
    }
}
