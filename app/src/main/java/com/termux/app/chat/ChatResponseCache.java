package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The last answers of the daemons that carry an {@code ETag}, in memory. A repeated request names the tag it has
 * ({@code If-None-Match}), and an unchanged answer comes back as an empty {@code 304} instead of being sent again.
 * Bounded by the size of the bodies; the least recently used go first. Safe from any thread.
 */
final class ChatResponseCache {

    static final class Entry {
        @NonNull final String etag;
        @NonNull final byte[] body;

        Entry(@NonNull String etag, @NonNull byte[] body) {
            this.etag = etag;
            this.body = body;
        }
    }

    static final ChatResponseCache SHARED = new ChatResponseCache(4 * 1024 * 1024);

    private final int maxBytes;
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private int bytes;

    ChatResponseCache(int maxBytes) {
        this.maxBytes = maxBytes;
    }

    @Nullable
    synchronized Entry get(@NonNull String key) {
        return entries.get(key);
    }

    /** Keeps an answer; without a tag, or too large to be worth it, an older one of the key is dropped. */
    synchronized void put(@NonNull String key, @Nullable String etag, @NonNull byte[] body) {
        Entry old = entries.remove(key);
        if (old != null) bytes -= old.body.length;
        if (etag == null || etag.isEmpty() || body.length > maxBytes / 4) return;
        entries.put(key, new Entry(etag, body));
        bytes += body.length;
        Iterator<Map.Entry<String, Entry>> it = entries.entrySet().iterator();
        while (bytes > maxBytes && it.hasNext()) {
            bytes -= it.next().getValue().body.length;
            it.remove();
        }
    }
}
