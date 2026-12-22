package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The part of a conversation that was loaded: always its end, and as much before it as was read. Older pages go
 * in front, items of the stream at the end, and a page loaded again (a reload, a reconnect) is merged into what is
 * there instead of replacing it.
 */
final class ChatHistory {
    private final List<ChatModels.Item> items = new ArrayList<>();
    /** Position of the first loaded item in the conversation; 0: loaded from its start. */
    private int start;
    /** Index of the first item of the newest page: a prompt just sent is looked for from there. */
    private int fresh;

    /** The loaded items, oldest first. */
    @NonNull
    List<ChatModels.Item> items() {
        return new ArrayList<>(items);
    }

    /** The items of the newest page and what came after it. */
    @NonNull
    List<ChatModels.Item> freshItems() {
        return new ArrayList<>(items.subList(fresh, items.size()));
    }

    int freshFrom() {
        return fresh;
    }

    boolean isEmpty() {
        return items.isEmpty();
    }

    /** Whether the conversation has items before the loaded ones. */
    boolean hasOlder() {
        return start > 0 && !items.isEmpty();
    }

    /** The cursor of the page before the loaded items. */
    int cursor() {
        return start;
    }

    @Nullable
    String firstId() {
        return items.isEmpty() ? null : items.get(0).id;
    }

    /**
     * Merges the conversation's newest page. Returns false, and changes nothing, when items are missing between the
     * loaded ones and the page: the page has to be extended ({@link #joined}) or the loaded items given up
     * ({@link #startOver}).
     */
    boolean mergeNewest(@NonNull List<ChatModels.Item> page, @Nullable Integer nextCursor) {
        int pageStart = nextCursor != null ? nextCursor : 0;
        // The page is the whole conversation, or reaches back at least as far as what is loaded
        if (items.isEmpty() || page.isEmpty() || pageStart == 0 || indexOf(page, items.get(0)) >= 0) {
            startOver(page, nextCursor);
            return true;
        }
        int at = indexOf(items, page.get(0));
        if (at < 0) return false;
        if (pageStart < at) {
            // Fewer items before the page than are loaded: another transcript
            startOver(page, nextCursor);
            return true;
        }
        items.subList(at, items.size()).clear();
        items.addAll(page);
        start = pageStart - at;
        fresh = at;
        return true;
    }

    /** Only {@code page} is loaded from here on. */
    void startOver(@NonNull List<ChatModels.Item> page, @Nullable Integer nextCursor) {
        items.clear();
        items.addAll(page);
        start = nextCursor != null ? nextCursor : 0;
        fresh = 0;
    }

    /**
     * Puts the page before the loaded items in front of them. {@code beforeId} is the first item when the page was
     * asked for; returns false when it is another one by now, the page is dropped then.
     */
    boolean addOlder(@NonNull String beforeId, @NonNull List<ChatModels.Item> page, @Nullable Integer nextCursor) {
        if (!beforeId.equals(firstId())) return false;
        items.addAll(0, page);
        fresh += page.size();
        start = page.isEmpty() || nextCursor == null ? 0 : nextCursor;
        return true;
    }

    /** An item of the stream: new at the end, or more of one that is there. */
    void upsert(@NonNull ChatModels.Item item) {
        for (int i = items.size() - 1; i >= 0; i--) {
            if (items.get(i).id.equals(item.id)) {
                items.set(i, item);
                return;
            }
        }
        items.add(item);
    }

    /** Lets go of the oldest items of a conversation that is not shown; they can be loaded again. */
    void trim(int most) {
        int drop = items.size() - most;
        if (drop <= 0) return;
        items.subList(0, drop).clear();
        start += drop;
        fresh = Math.max(0, fresh - drop);
    }

    /** {@code older} and the page after it as one page. */
    @NonNull
    static List<ChatModels.Item> joined(@NonNull List<ChatModels.Item> older, @NonNull List<ChatModels.Item> page) {
        List<ChatModels.Item> all = new ArrayList<>(older);
        all.addAll(page);
        return all;
    }

    /** Ids are counted per transcript, so a rewritten one can have the same id for another item: compare the time. */
    private static int indexOf(@NonNull List<ChatModels.Item> in, @NonNull ChatModels.Item item) {
        for (int i = in.size() - 1; i >= 0; i--) {
            ChatModels.Item other = in.get(i);
            if (other.id.equals(item.id) && other.kind == item.kind
                && Objects.equals(other.timestamp, item.timestamp)) return i;
        }
        return -1;
    }
}
