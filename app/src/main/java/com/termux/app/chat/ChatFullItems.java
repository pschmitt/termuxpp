package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The whole of the items that the conversation holds only as previews ({@link ChatModels.Item#shortened}): fetched
 * once a row is opened, kept for the last few. Main thread.
 */
final class ChatFullItems {

    interface Loader {
        void load(@NonNull ChatModels.Item preview, @NonNull ChatClient.Callback<ChatModels.Item> callback);
    }

    private static final int KEPT = 30;

    private static final class Full {
        final ChatModels.Item preview;
        final ChatModels.Item item;

        Full(ChatModels.Item preview, ChatModels.Item item) {
            this.preview = preview;
            this.item = item;
        }
    }

    private final Loader loader;
    /** Called with the id of an item that was loaded or could not be. */
    private final java.util.function.Consumer<String> changed;
    private final LinkedHashMap<String, Full> loaded = new LinkedHashMap<String, Full>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Full> eldest) {
            return size() > KEPT;
        }
    };
    private final Map<String, ChatModels.Item> loading = new LinkedHashMap<>();
    private final Map<String, ChatModels.Item> failed = new LinkedHashMap<>();

    ChatFullItems(@NonNull Loader loader, @NonNull java.util.function.Consumer<String> changed) {
        this.loader = loader;
        this.changed = changed;
    }

    /** The whole item if it is here, else null; an item that is not a preview is itself. */
    @Nullable
    ChatModels.Item get(@NonNull ChatModels.Item item) {
        if (!item.shortened) return item;
        Full full = loaded.get(item.id);
        // Ids are counted per transcript, and a running tool's item changes: the preview must be the same
        return full != null && same(full.preview, item) ? full.item : null;
    }

    boolean hasFailed(@NonNull ChatModels.Item item) {
        ChatModels.Item before = failed.get(item.id);
        return before != null && same(before, item);
    }

    /** Fetches the whole of {@code item} unless it is here, on its way, or failed before. */
    void want(@NonNull ChatModels.Item item) {
        if (hasFailed(item) || get(item) != null) return;
        ChatModels.Item under = loading.get(item.id);
        if (under != null && same(under, item)) return;
        loading.put(item.id, item);
        loader.load(item, new ChatClient.Callback<ChatModels.Item>() {
            @Override
            public void onSuccess(ChatModels.Item result) {
                if (loading.get(item.id) != item) return;
                loading.remove(item.id);
                loaded.put(item.id, new Full(item, result));
                changed.accept(item.id);
            }

            @Override
            public void onError(@NonNull String message) {
                if (loading.get(item.id) != item) return;
                loading.remove(item.id);
                failed.put(item.id, item);
                changed.accept(item.id);
            }
        });
    }

    void retry(@NonNull ChatModels.Item item) {
        failed.remove(item.id);
        want(item);
    }

    private static boolean same(@NonNull ChatModels.Item a, @NonNull ChatModels.Item b) {
        return a.contentEquals(b) && Objects.equals(a.input, b.input) && Objects.equals(a.timestamp, b.timestamp);
    }
}
