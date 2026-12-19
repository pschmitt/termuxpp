package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The closes the "Closed" snackbar can still undo, oldest first. A close while the snackbar shows is pushed
 * here instead of replacing the one before it; undoing takes them all, last close first.
 */
final class ChatUndoStack<T> {
    private static final class Entry<T> {
        final String name;
        @Nullable final T item;

        Entry(@NonNull String name, @Nullable T item) {
            this.name = name;
            this.item = item;
        }
    }

    private final List<Entry<T>> entries = new ArrayList<>();

    /** Records a close. {@code item} is null when the conversation cannot be resumed: it counts, but has no Undo. */
    void push(@NonNull String name, @Nullable T item) {
        entries.add(new Entry<>(name, item));
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    int size() {
        return entries.size();
    }

    /** Whether an Undo has anything to do. */
    boolean hasUndoable() {
        for (Entry<T> e : entries) {
            if (e.item != null) return true;
        }
        return false;
    }

    /** "Closed NAME" for one close, "Closed N conversations" for more. */
    @NonNull
    String message() {
        if (entries.size() == 1) return "Closed " + entries.get(0).name;
        return "Closed " + entries.size() + " conversations";
    }

    /** The undoable items, last close first. */
    @NonNull
    List<T> items() {
        List<T> out = new ArrayList<>();
        for (Entry<T> e : entries) {
            if (e.item != null) out.add(e.item);
        }
        Collections.reverse(out);
        return out;
    }

    /** Takes the undoable items, last close first, and empties the stack. */
    @NonNull
    List<T> undoAll() {
        List<T> out = items();
        entries.clear();
        return out;
    }

    void clear() {
        entries.clear();
    }

    /** The toast for conversations that could not be reopened; {@code firstError} is shown for a single one. */
    @NonNull
    static String failureMessage(@NonNull List<String> names, @Nullable String firstError) {
        if (names.size() == 1) {
            String why = firstError == null || firstError.isEmpty() ? "" : ": " + firstError;
            return "Could not reopen " + names.get(0) + why;
        }
        return "Could not reopen " + String.join(", ", names);
    }
}
