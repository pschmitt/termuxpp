package com.termux.app.chat;

import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Drag to reorder for the rows of the conversations list (a vertical LinearLayout in a NestedScrollView). A long
 * press lifts a row ({@link ChatSwipeRow}); while it is held the row follows the finger within its host's rows, the
 * rows it passes slide aside, the list scrolls when the finger is near an edge and the sheet's own drag is off. On
 * drop the row settles into its place, the list tells its owner ({@link Listener#onMoved}); rows of other hosts
 * do not take part (they are dimmed while a row is lifted, and the row stops at the edge of its host's rows).
 * {@link ChatReorder} decides what a drop means.
 */
final class ChatRowReorder implements ChatSwipeRow.DragListener {
    /** A conversation row and the session it shows, which a move replaces (new window index). */
    static final class Entry {
        @NonNull final ChatSwipeRow row;
        @NonNull final ChatModels.Session[] current;
        int upAction = -1;
        int downAction = -1;
        /** Hidden by the list's search or in a folded part; it is still one of the conversations. */
        boolean filtered;

        Entry(@NonNull ChatSwipeRow row, @NonNull ChatModels.Session[] current) {
            this.row = row;
            this.current = current;
        }

        boolean isOpen() {
            return !row.isClosing() && (filtered || row.getVisibility() == View.VISIBLE);
        }
    }

    interface Listener {
        /**
         * The rows were moved. The list shows the new order already; {@code previous} is the order before, for
         * {@link ChatRowReorder#apply} when the host refuses.
         */
        void onMoved(@NonNull ChatReorder.Result result, @NonNull List<ChatModels.Session> previous);
    }

    private static final float LIFT_SCALE = 1.03f;
    private static final long SETTLE_MS = 160;

    private final LinearLayout list;
    private final NestedScrollView scroll;
    @Nullable private BottomSheetBehavior<?> sheetBehavior;
    private final List<Entry> entries;
    private final Listener listener;
    private final float density;

    // The state of a drag, valid from onLift to the end of onDragEnd.
    @Nullable private Entry lifted;
    private List<Entry> group = Collections.emptyList();
    private int[] tops = new int[0];
    private int[] heights = new int[0];
    private float[] shifts = new float[0];
    private int from;
    private int target;
    private float startRawY;
    private int startScrollY;
    private float lastRawY;
    private boolean atEdge;
    private boolean autoScrolling;
    private final Runnable autoScroll = this::autoScrollStep;
    @Nullable private Runnable onIdle;

    ChatRowReorder(@NonNull LinearLayout list, @NonNull NestedScrollView scroll, @NonNull List<Entry> entries,
                   @NonNull Listener listener) {
        this.list = list;
        this.scroll = scroll;
        this.entries = entries;
        this.listener = listener;
        this.density = list.getResources().getDisplayMetrics().density;
        // The lifted row's shadow and scale reach outside its bounds.
        list.setClipChildren(false);
        scroll.setClipChildren(false);
    }

    private boolean enabled = true;

    /** Off while a search hides some of the rows: a place among the others would mean nothing. */
    void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** Whether a row is lifted (until it has settled). */
    boolean isBusy() {
        return lifted != null;
    }

    /** Called when a drag has settled, so that the owner can apply what it held back meanwhile. */
    void setOnIdle(@Nullable Runnable onIdle) {
        this.onIdle = onIdle;
    }

    /** The bottom sheet's behavior, whose drag is off while a row is lifted; known once the sheet is shown. */
    void setSheetBehavior(@Nullable BottomSheetBehavior<?> behavior) {
        this.sheetBehavior = behavior;
    }

    /** Makes the row of {@code entry} draggable and gives it the accessibility actions. */
    void attach(@NonNull Entry entry) {
        entry.row.setDragListener(this);
        refreshActions();
    }

    // ---- the sessions, in display order

    /** The open rows' sessions in the order the list shows them. */
    @NonNull
    List<ChatModels.Session> openSessions() {
        List<ChatModels.Session> sessions = new ArrayList<>();
        for (Entry e : entries) if (e.isOpen()) sessions.add(e.current[0]);
        return sessions;
    }

    /**
     * Shows {@code order} (sessions of the open rows, matched by id and host): the rows of the sessions it names
     * take the places those rows had, in that order, and each shows its session from {@code order} (a new window
     * index). Sessions it does not know are left alone.
     */
    void apply(@NonNull List<ChatModels.Session> order) {
        List<Entry> chosen = new ArrayList<>();
        for (ChatModels.Session s : order) {
            for (Entry e : entries) {
                if (e.isOpen() && !chosen.contains(e) && e.current[0].id.equals(s.id)
                    && ChatReorder.sameHost(e.current[0], s)) {
                    chosen.add(e);
                    e.current[0] = s;
                    break;
                }
            }
        }
        // The child indices these rows occupy now, ascending; the new order fills them in turn.
        List<Integer> places = new ArrayList<>();
        for (Entry e : chosen) places.add(list.indexOfChild(e.row));
        Collections.sort(places);
        List<Entry> inOrder = new ArrayList<>(chosen);
        for (Entry e : inOrder) list.removeView(e.row);
        for (int i = 0; i < inOrder.size(); i++) list.addView(inOrder.get(i).row, places.get(i));
        Collections.sort(entries, (a, b) -> Integer.compare(list.indexOfChild(a.row), list.indexOfChild(b.row)));
        refreshActions();
    }

    // ---- accessibility: "Move up" and "Move down" where the row can

    private void refreshActions() {
        List<ChatModels.Session> sessions = openSessions();
        int position = 0;
        for (Entry e : entries) {
            if (e.upAction >= 0) ViewCompat.removeAccessibilityAction(e.row, e.upAction);
            if (e.downAction >= 0) ViewCompat.removeAccessibilityAction(e.row, e.downAction);
            e.upAction = e.downAction = -1;
            if (!e.isOpen()) continue;
            if (ChatReorder.canMoveBy(sessions, position, -1)) {
                e.upAction = ViewCompat.addAccessibilityAction(e.row, "Move up", (v, args) -> moveBy(e, -1));
            }
            if (ChatReorder.canMoveBy(sessions, position, 1)) {
                e.downAction = ViewCompat.addAccessibilityAction(e.row, "Move down", (v, args) -> moveBy(e, 1));
            }
            position++;
        }
    }

    /** Called when a row went away or came back, so that the actions follow the rows that are there. */
    void rowsChanged() {
        if (lifted == null) refreshActions();
    }

    private boolean moveBy(@NonNull Entry entry, int delta) {
        if (lifted != null || !entry.isOpen()) return false;
        List<ChatModels.Session> before = openSessions();
        int position = before.indexOf(entry.current[0]);
        ChatReorder.Result result = ChatReorder.moveBy(before, position, delta);
        if (result == null) return false;
        apply(result.sessions);
        entry.row.announceForAccessibility(delta < 0 ? "Moved up" : "Moved down");
        listener.onMoved(result, before);
        return true;
    }

    // ---- the drag

    @Override
    public void onLift(@NonNull ChatSwipeRow row, float rawY) {
        Entry entry = entryOf(row);
        if (!enabled || entry == null || !entry.isOpen()) return;
        lifted = entry;
        // Rows of the same host (and pinned like it), the ones it can move among.
        group = new ArrayList<>();
        for (Entry e : entries) {
            if (e.isOpen() && ChatReorder.sameGroup(e.current[0], entry.current[0])) group.add(e);
        }
        int n = group.size();
        tops = new int[n];
        heights = new int[n];
        shifts = new float[n];
        for (int i = 0; i < n; i++) {
            ChatSwipeRow r = group.get(i).row;
            tops[i] = r.getTop();
            heights[i] = r.getHeight() + bottomMargin(r);
        }
        from = group.indexOf(entry);
        target = from;
        startRawY = lastRawY = rawY;
        startScrollY = scroll.getScrollY();
        atEdge = false;

        if (sheetBehavior != null) sheetBehavior.setDraggable(false);
        scroll.requestDisallowInterceptTouchEvent(true);

        // Above the others, with a shadow and a little bigger; the rows of other hosts step back.
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setTranslationZ(dp(6));
        row.contentView().setElevation(dp(8));
        row.animate().cancel();
        row.animate().scaleX(LIFT_SCALE).scaleY(LIFT_SCALE).setDuration(120).start();
        for (Entry e : entries) {
            if (e != entry && e.isOpen() && !group.contains(e)) e.row.animate().alpha(0.4f).setDuration(120).start();
        }
        startAutoScroll();
    }

    @Override
    public void onDragMove(@NonNull ChatSwipeRow row, float rawY) {
        if (lifted == null || lifted.row != row) return;
        lastRawY = rawY;
        update();
        startAutoScroll();
    }

    /** Places the lifted row under the finger and slides the rows it passes aside. */
    private void update() {
        Entry entry = lifted;
        if (entry == null) return;
        float dy = lastRawY - startRawY + (scroll.getScrollY() - startScrollY);
        float min = tops[0] - tops[from];
        float max = tops[group.size() - 1] + heights[group.size() - 1] - heights[from] - tops[from];
        float clamped = Math.max(min, Math.min(max, dy));
        boolean beyond = clamped != dy;
        if (beyond && !atEdge) {
            // The finger left the rows of this host: they are the only place to drop.
            if (Build.VERSION.SDK_INT >= 30) {
                entry.row.performHapticFeedback(HapticFeedbackConstants.REJECT);
            } else {
                entry.row.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            }
        }
        atEdge = beyond;
        entry.row.setTranslationY(clamped);
        entry.row.contentView().setAlpha(beyond ? 0.75f : 1f);

        float center = tops[from] + heights[from] / 2f + clamped;
        int below = 0;
        for (int i = 0; i < group.size(); i++) {
            if (i == from) continue;
            if (tops[i] + heights[i] / 2f < center) below++;
        }
        // At the end of the rows the centres are level: the end counts as passing them all.
        if (clamped >= max) below = group.size() - 1;
        else if (clamped <= min) below = 0;
        if (below != target) {
            target = below;
            entry.row.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        for (int i = 0; i < group.size(); i++) {
            if (i == from) continue;
            float shift = 0f;
            if (from < i && i <= target) shift = -heights[from];
            else if (target <= i && i < from) shift = heights[from];
            if (shift != shifts[i]) {
                shifts[i] = shift;
                group.get(i).row.animate().translationY(shift).setDuration(140)
                    .setInterpolator(new DecelerateInterpolator()).start();
            }
        }
    }

    @Override
    public void onDragEnd(@NonNull ChatSwipeRow row, boolean cancelled) {
        Entry entry = lifted;
        if (entry == null || entry.row != row) return;
        stopAutoScroll();
        List<ChatModels.Session> before = openSessions();
        int openFrom = before.indexOf(entry.current[0]);
        int to = cancelled ? from : target;
        ChatReorder.Result result = to == from ? null : ChatReorder.drop(before, openFrom, openFrom + (to - from));

        // Settle: into the slot when the drop counts, else back where it was.
        float settle = 0f;
        if (result != null) {
            if (to > from) for (int i = from + 1; i <= to; i++) settle += heights[i];
            else for (int i = to; i < from; i++) settle -= heights[i];
        }
        row.animate().cancel();
        row.animate().translationY(settle).scaleX(1f).scaleY(1f).setDuration(SETTLE_MS)
            .setInterpolator(new DecelerateInterpolator())
            .withEndAction(() -> finishDrag(entry, result, before)).start();
        row.contentView().animate().alpha(1f).setDuration(SETTLE_MS).start();
        for (Entry e : entries) {
            if (e != entry) {
                e.row.animate().alpha(1f).setDuration(SETTLE_MS).start();
                if (result == null) e.row.animate().translationY(0f).setDuration(SETTLE_MS).start();
            }
        }
    }

    private void finishDrag(@NonNull Entry entry, @Nullable ChatReorder.Result result,
                            @NonNull List<ChatModels.Session> before) {
        for (Entry e : entries) {
            e.row.animate().cancel();
            e.row.setTranslationY(0f);
            e.row.setScaleX(1f);
            e.row.setScaleY(1f);
            e.row.setAlpha(1f);
        }
        entry.row.setTranslationZ(0f);
        entry.row.contentView().setElevation(0f);
        entry.row.contentView().setAlpha(1f);
        lifted = null;
        group = Collections.emptyList();
        if (sheetBehavior != null) sheetBehavior.setDraggable(true);
        if (result != null) {
            apply(result.sessions);
            listener.onMoved(result, before);
        } else {
            refreshActions();
        }
        if (onIdle != null) onIdle.run();
    }

    // ---- scrolling while the finger is near the top or bottom of the list

    /** The scroll direction the finger asks for: -1 to 1, 0 away from the edges. */
    private float edgeSpeed() {
        int[] xy = new int[2];
        scroll.getLocationOnScreen(xy);
        float edge = dp(56);
        float top = xy[1];
        float bottom = xy[1] + scroll.getHeight();
        if (lastRawY < top + edge) return -Math.min(1f, (top + edge - lastRawY) / edge);
        if (lastRawY > bottom - edge) return Math.min(1f, (lastRawY - (bottom - edge)) / edge);
        return 0f;
    }

    /** Starts scrolling while the finger is near an edge; the loop ends by itself at the end of the list. */
    private void startAutoScroll() {
        if (autoScrolling || edgeSpeed() == 0f) return;
        autoScrolling = true;
        scroll.postOnAnimation(autoScroll);
    }

    private void stopAutoScroll() {
        autoScrolling = false;
        scroll.removeCallbacks(autoScroll);
    }

    private void autoScrollStep() {
        if (!autoScrolling || lifted == null) return;
        float speed = edgeSpeed();
        int before = scroll.getScrollY();
        if (speed != 0f) scroll.scrollBy(0, (int) Math.signum(speed) * Math.max(1, Math.round(Math.abs(speed) * dp(14))));
        if (speed == 0f || scroll.getScrollY() == before) {
            // Away from the edges or at the end of the list: the next move starts it again if need be.
            autoScrolling = false;
            return;
        }
        update();
        scroll.postOnAnimation(autoScroll);
    }

    // ---- helpers

    @Nullable
    private Entry entryOf(@NonNull ChatSwipeRow row) {
        for (Entry e : entries) if (e.row == row) return e;
        return null;
    }

    private static int bottomMargin(@NonNull View v) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        return lp instanceof ViewGroup.MarginLayoutParams ? ((ViewGroup.MarginLayoutParams) lp).bottomMargin : 0;
    }

    private float dp(float v) {
        return v * density;
    }
}
