package com.termux.app.chat;

import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Where the conversation stands when something arrives: at its end, which it follows, or at a place that is
 * being read, which it keeps.
 *
 * <p>With {@code sessions.chat.long-answers-from-start} an answer taller than the list is shown from its first
 * line instead of its last. The list then stays there, whatever the agent does next, until it is back at the end
 * (scrolled there, "Latest", a prompt sent). An answer that was read to its end is not shown from its start
 * again. With the setting off the list follows the end whenever it is there.</p>
 */
final class ChatReadingPlace {
    /** Scrolled up by less than this, the list still follows the end. */
    private static final int NEAR_END_DP = 48;
    private static final int TOP_GAP_DP = 8;

    private final RecyclerView list;
    private final LinearLayoutManager layout;
    private final ChatAdapter adapter;
    private final BooleanSupplier enabled;
    /** Called when the list went to the start of an answer. */
    private final Runnable onMoved;
    private final float density;

    @Nullable private String session;
    /** The list keeps its place instead of following the end. */
    private boolean held;
    /** The start of an answer the list went to by itself and that was not scrolled away from yet; else null. */
    @Nullable private String startShown;
    /** The answer to look at once it is laid out: its start is shown when it does not fit. */
    @Nullable private String candidate;
    private boolean checkPosted;
    /** Conversation to the last row that was read to its end. */
    private final Map<String, String> readTo = new HashMap<>();

    ChatReadingPlace(@NonNull RecyclerView list, @NonNull LinearLayoutManager layout, @NonNull ChatAdapter adapter,
                     @NonNull BooleanSupplier enabled, @NonNull Runnable onMoved) {
        this.list = list;
        this.layout = layout;
        this.adapter = adapter;
        this.enabled = enabled;
        this.onMoved = onMoved;
        density = list.getResources().getDisplayMetrics().density;
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int state) {
                if (state == RecyclerView.SCROLL_STATE_DRAGGING) startShown = null;
            }

            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (dy < 0 && rv.getScrollState() != RecyclerView.SCROLL_STATE_IDLE && !held
                    && enabled.getAsBoolean() && awayFromEnd()) {
                    held = true;
                }
            }
        });
        // The keyboard or a bar below took some of the height: the list keeps its end in place, which would push
        // the first lines out
        list.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t != ob - ot && held && startShown != null) {
                candidate = startShown;
                checkBeforeDraw();
            }
        });
    }

    /** Whether the list is to go on to what arrives at the end. */
    boolean follows() {
        if (held && enabled.getAsBoolean()) return false;
        return adapter.getItemCount() == 0
            || layout.findLastVisibleItemPosition() >= adapter.getItemCount() - 2;
    }

    /** The list shows the start of an answer, and was not scrolled since. */
    boolean showsStart() {
        return held && startShown != null;
    }

    /** To the end, and on with it: a prompt was sent. */
    void toEnd() {
        release();
        scrollToEnd();
    }

    /** The place is given up; the caller scrolls. */
    void release() {
        held = false;
        startShown = null;
        candidate = null;
    }

    /** The list was sent to a place on purpose (one of your prompts): it stays there. */
    void hold() {
        held = true;
        startShown = null;
        candidate = null;
    }

    /** To be called when the list may have reached its end: from there on it follows. */
    void update() {
        // A change that is not laid out yet says nothing about where the list is
        if (!held || list.isLayoutRequested() || list.canScrollVertically(1)) return;
        release();
        String last = adapter.lastRowId();
        if (session != null && last != null) readTo.put(session, last);
    }

    /** {@code change} puts {@code item} into the adapter: appended, or more text of one that is there. */
    void onItem(@NonNull ChatModels.Item item, @NonNull Runnable change) {
        boolean follow = follows();
        Place place = held && !follow ? place() : null;
        change.run();
        if (!follow) {
            restore(place);
            return;
        }
        scrollToEnd();
        if (item.kind == ChatModels.Kind.ASSISTANT) lookAtAnswer();
        else if (item.kind == ChatModels.Kind.USER || item.kind == ChatModels.Kind.SHELL) candidate = null;
    }

    /** {@code change} updates the queued prompts at the end and says whether the list changed. */
    void onQueue(@NonNull java.util.function.BooleanSupplier change) {
        boolean follow = follows();
        Place place = held && !follow ? place() : null;
        if (!change.getAsBoolean()) return;
        if (follow) scrollToEnd();
        else restore(place);
    }

    /** {@code change} replaces the adapter's items by those of {@code sessionId}: opened, or loaded again. */
    void onReload(@NonNull String sessionId, @NonNull Runnable change) {
        boolean same = sessionId.equals(session);
        Place place = same && held && enabled.getAsBoolean() ? place() : null;
        session = sessionId;
        change.run();
        if (restore(place)) return;
        toEnd();
        lookAtAnswer();
    }

    /**
     * {@code change} puts older messages in front of the ones shown: what is on the screen stays there. Counted
     * from the end, since the first row may become part of a longer one. Returns how many rows were added.
     */
    int onOlder(@NonNull Runnable change) {
        int count = adapter.getItemCount();
        int first = layout.findFirstVisibleItemPosition();
        View row = first >= 0 ? layout.findViewByPosition(first) : null;
        // Without the note above the first message, which is not above this one any more
        int bottom = row != null ? row.getBottom() : 0;
        int top = row != null
            ? row.getTop() - ((ViewGroup.MarginLayoutParams) row.getLayoutParams()).topMargin - list.getPaddingTop()
            : 0;
        change.run();
        int added = adapter.getItemCount() - count;
        if (row == null) return added;
        // The first row got the older tool calls too: keep the row below it, which did not change
        View next = layout.findViewByPosition(first + 1);
        if (first == 0 && next != null) {
            layout.scrollToPositionWithOffset(1 + added,
                bottom + (next.getTop() - bottom) - ((ViewGroup.MarginLayoutParams) next.getLayoutParams()).topMargin
                    - list.getPaddingTop());
        } else {
            layout.scrollToPositionWithOffset(first + added, top);
        }
        return added;
    }

    private void scrollToEnd() {
        if (adapter.getItemCount() > 0) list.scrollToPosition(adapter.getItemCount() - 1);
    }

    private void lookAtAnswer() {
        if (!enabled.getAsBoolean()) return;
        candidate = adapter.answerStart(session != null ? readTo.get(session) : null);
        if (candidate != null) checkBeforeDraw();
    }

    /** Between layout and drawing: the end of the answer is never seen first. */
    private void checkBeforeDraw() {
        if (checkPosted) return;
        checkPosted = true;
        list.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                // Not laid out while the Chat View is hidden
                if (list.isLayoutRequested() || list.getHeight() == 0) return true;
                list.getViewTreeObserver().removeOnPreDrawListener(this);
                checkPosted = false;
                return !showStart();
            }
        });
    }

    /** Goes to the start of the answer when it is cut off. Returns whether the list has to be laid out again. */
    private boolean showStart() {
        String id = candidate;
        candidate = null;
        if (id == null || !enabled.getAsBoolean() || (held && !id.equals(startShown))
            || list.getScrollState() == RecyclerView.SCROLL_STATE_DRAGGING) return false;
        int position = adapter.positionOfRow(id);
        if (position < 0) return false;
        View row = layout.findViewByPosition(position);
        if (row != null && top(row) >= 0) return false;
        boolean moved = !held;
        held = true;
        startShown = id;
        layout.scrollToPositionWithOffset(position, dp(TOP_GAP_DP));
        if (moved) onMoved.run();
        return true;
    }

    /** The first row shown and where its top is. */
    private static final class Place {
        final String row;
        final int top;

        Place(@NonNull String row, int top) {
            this.row = row;
            this.top = top;
        }
    }

    @Nullable
    private Place place() {
        int first = layout.findFirstVisibleItemPosition();
        View row = first >= 0 ? layout.findViewByPosition(first) : null;
        String id = row != null ? adapter.rowId(first) : null;
        return id != null ? new Place(id, top(row)) : null;
    }

    /** The list keeps its end in place when a row grows; what is being read has to stay instead. */
    private boolean restore(@Nullable Place place) {
        int position = place != null ? adapter.positionOfRow(place.row) : -1;
        if (position < 0) return false;
        layout.scrollToPositionWithOffset(position, place.top);
        return true;
    }

    private int top(@NonNull View row) {
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) row.getLayoutParams();
        return layout.getDecoratedTop(row) - lp.topMargin - list.getPaddingTop();
    }

    private boolean awayFromEnd() {
        int last = layout.findLastVisibleItemPosition();
        if (last < adapter.getItemCount() - 1) return true;
        View row = layout.findViewByPosition(last);
        return row != null && layout.getDecoratedBottom(row) - (list.getHeight() - list.getPaddingBottom())
            > dp(NEAR_END_DP);
    }

    private int dp(int v) {
        return Math.round(v * density);
    }
}
