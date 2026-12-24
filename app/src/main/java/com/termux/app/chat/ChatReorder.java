package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The reordering of the conversations list, without any view: a list in display order, a row that moved, and the
 * new list plus the request that makes the host do the same.
 *
 * <p>The order of the list is the order of the tmux windows on the host, so a move is a window move
 * ({@code POST /v1/sessions/ID/move}, which accepts a {@code before} or {@code after} session id) and only
 * happens within the conversations of one host and one tmux session: the daemon moves windows nowhere else.
 * Conversations that share a tmux window (several agent panes) move as a block, because the window does.
 */
final class ChatReorder {
    /** What to ask the host: put the window of {@link #sessionId} directly before or after the one of {@link #anchorId}. */
    static final class Move {
        @NonNull final String sessionId;
        @Nullable final String host;
        @NonNull final String anchorId;
        final boolean before;

        Move(@NonNull String sessionId, @Nullable String host, @NonNull String anchorId, boolean before) {
            this.sessionId = sessionId;
            this.host = host;
            this.anchorId = anchorId;
            this.before = before;
        }

        /** The request body: {@code {"before": ID}} or {@code {"after": ID}}. */
        @NonNull
        JSONObject body() throws JSONException {
            return new JSONObject().put(before ? "before" : "after", anchorId);
        }
    }

    /** The list after the move (window indices as the host will have them) and the request to send. */
    static final class Result {
        @NonNull final List<ChatModels.Session> sessions;
        @NonNull final Move move;

        Result(@NonNull List<ChatModels.Session> sessions, @NonNull Move move) {
            this.sessions = sessions;
            this.move = move;
        }
    }

    private ChatReorder() { }

    /**
     * The row at {@code from} was dropped so that it is at {@code to} in the list (the other rows keep their
     * order). Null when nothing changes: the same place, a place outside the row's host, or only among the rows of
     * its own window. Of the rows it passed, the nearest one in its tmux session decides where the window goes.
     */
    @Nullable
    static Result drop(@NonNull List<ChatModels.Session> displayed, int from, int to) {
        int size = displayed.size();
        if (from < 0 || from >= size || to < 0 || to >= size || from == to) return null;
        ChatModels.Session dragged = displayed.get(from);
        for (int i = Math.min(from, to); i <= Math.max(from, to); i++) {
            if (!sameGroup(dragged, displayed.get(i))) return null;
        }
        // The list as it looks after the drop; the rows passed are the neighbours on the side it moved to.
        List<ChatModels.Session> dropped = new ArrayList<>(displayed);
        dropped.remove(from);
        dropped.add(to, dragged);
        if (to > from) {
            for (int i = to - 1; i >= 0; i--) {
                if (movable(dragged, dropped.get(i))) return apply(displayed, from, dropped.get(i), false);
            }
        } else {
            for (int i = to + 1; i < dropped.size(); i++) {
                if (movable(dragged, dropped.get(i))) return apply(displayed, from, dropped.get(i), true);
            }
        }
        return null;
    }

    /**
     * Moves the window of the row at {@code position} past {@code delta} other windows (negative: up) of its host
     * and tmux session, for the "Move up" and "Move down" actions of accessibility services. Null when there are
     * not that many windows in that direction.
     */
    @Nullable
    static Result moveBy(@NonNull List<ChatModels.Session> displayed, int position, int delta) {
        if (position < 0 || position >= displayed.size() || delta == 0) return null;
        ChatModels.Session dragged = displayed.get(position);
        int step = delta > 0 ? 1 : -1;
        int windows = 0;
        ChatModels.Session last = null;
        for (int i = position + step; i >= 0 && i < displayed.size(); i += step) {
            ChatModels.Session s = displayed.get(i);
            if (!sameGroup(dragged, s)) break;
            if (!movable(dragged, s)) continue;
            // The rows of one window are next to each other: count a window once.
            if (last == null || !sameWindow(last, s)) windows++;
            last = s;
            if (windows == Math.abs(delta)) {
                return apply(displayed, position, s, step < 0);
            }
        }
        return null;
    }

    /** Whether the list can move the window of the row at {@code position} one window up or down. */
    static boolean canMoveBy(@NonNull List<ChatModels.Session> displayed, int position, int delta) {
        return moveBy(displayed, position, delta) != null;
    }

    /** Puts the window of {@code displayed[from]} directly before or after the window of {@code anchor}. */
    @Nullable
    private static Result apply(@NonNull List<ChatModels.Session> displayed, int from,
                                @NonNull ChatModels.Session anchor, boolean before) {
        ChatModels.Session dragged = displayed.get(from);
        List<ChatModels.Session> block = new ArrayList<>();
        List<ChatModels.Session> others = new ArrayList<>();
        for (ChatModels.Session s : displayed) {
            (sameWindow(dragged, s) && s.pinned == dragged.pinned ? block : others).add(s);
        }
        int first = -1;
        int last = -1;
        for (int i = 0; i < others.size(); i++) {
            if (!sameWindow(anchor, others.get(i))) continue;
            if (first < 0) first = i;
            last = i;
        }
        if (first < 0) return null;
        List<ChatModels.Session> moved = new ArrayList<>(others);
        moved.addAll(before ? first : last + 1, block);
        if (sameOrder(displayed, moved)) return null;
        return new Result(reindexed(displayed, moved, dragged),
            new Move(dragged.id, dragged.host, anchor.id, before));
    }

    /**
     * {@code moved} with the window indices the host will have: the windows of the host's tmux session keep the
     * set of indices they had and take them in the new order. (The host swaps the indices of the windows it passes,
     * windows that are not conversations included, so its indices may differ; the order is the same, and the next
     * refresh brings the real ones.)
     */
    @NonNull
    private static List<ChatModels.Session> reindexed(@NonNull List<ChatModels.Session> before,
                                                      @NonNull List<ChatModels.Session> moved,
                                                      @NonNull ChatModels.Session dragged) {
        List<Integer> slots = new ArrayList<>();
        ChatModels.Session previous = null;
        for (ChatModels.Session s : before) {
            if (!movable(dragged, s) && !sameWindow(dragged, s)) continue;
            if (previous == null || !sameWindow(previous, s)) slots.add(s.windowIndex);
            previous = s;
        }
        List<ChatModels.Session> result = new ArrayList<>(moved.size());
        int slot = -1;
        previous = null;
        for (ChatModels.Session s : moved) {
            if (!movable(dragged, s) && !sameWindow(dragged, s)) {
                result.add(s);
                continue;
            }
            if (previous == null || !sameWindow(previous, s)) slot++;
            previous = s;
            int index = slots.get(slot);
            result.add(index == s.windowIndex ? s : s.withWindowIndex(index));
        }
        return result;
    }

    private static boolean sameOrder(@NonNull List<ChatModels.Session> a, @NonNull List<ChatModels.Session> b) {
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).id.equals(b.get(i).id)) return false;
        }
        return true;
    }

    /** {@code other} is a window the daemon can move {@code dragged}'s window next to: other and in its tmux session. */
    private static boolean movable(@NonNull ChatModels.Session dragged, @NonNull ChatModels.Session other) {
        return sameHost(dragged, other) && dragged.tmuxSession.equals(other.tmuxSession)
            && !sameWindow(dragged, other);
    }

    static boolean sameHost(@NonNull ChatModels.Session a, @NonNull ChatModels.Session b) {
        return Objects.equals(a.host == null ? "" : a.host, b.host == null ? "" : b.host);
    }

    /** A row can be moved among the rows of its host, and a pinned one among the pinned ones. */
    static boolean sameGroup(@NonNull ChatModels.Session a, @NonNull ChatModels.Session b) {
        return a.pinned == b.pinned && sameHost(a, b);
    }

    /** The two conversations are panes of one tmux window. */
    static boolean sameWindow(@NonNull ChatModels.Session a, @NonNull ChatModels.Session b) {
        return sameHost(a, b) && a.tmuxSession.equals(b.tmuxSession)
            && (a.windowId.isEmpty() ? a.windowIndex == b.windowIndex && b.windowId.isEmpty()
                : a.windowId.equals(b.windowId));
    }
}
