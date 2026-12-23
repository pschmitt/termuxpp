package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDialog;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.widget.NestedScrollView;
import androidx.coordinatorlayout.widget.CoordinatorLayout;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.snackbar.Snackbar;
import com.termux.R;
import com.termux.app.terminal.TmuxAgentStateIcon;
import com.termux.app.terminal.TmuxProgramIcon;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Dedicated bottom sheet for switching between live AI conversations (including multiple
 * agent panes in the same tmux window) and returning to the terminal view.
 */
public final class ChatConversationsSheet {
    public static final class TermuxSessionEntry {
        @NonNull public final String handle;
        public final int number;
        @NonNull public final String title;
        public final boolean active;

        public TermuxSessionEntry(@NonNull String handle, int number, @NonNull String title, boolean active) {
            this.handle = handle;
            this.number = number;
            this.title = title;
            this.active = active;
        }
    }

    interface Listener {
        void onSelect(@NonNull ChatModels.Session session);
        void onNewSession();
        void onSelectTermuxSession(@NonNull String handle);
        void onSwitchSession();
        void onReturnToTerminal();
        /** Back in the list. Returns whether it did more than close the list, which happens either way. */
        default boolean onBack() { return false; }

        /**
         * A row was swiped away: close the conversation. Answer on the main thread with
         * {@link CloseCallback#onClosed} or, when it failed, {@link CloseCallback#onFailed} (the row comes back).
         */
        void onCloseSession(@NonNull ChatModels.Session session, @NonNull CloseCallback callback);

        /**
         * Rows were reordered (the sheet shows the new order already): ask the host to move the tmux window the
         * same way. Answer on the main thread with {@link MoveCallback#onMoved} or {@link MoveCallback#onFailed},
         * after which the sheet puts the rows back.
         */
        void onMoveSession(@NonNull ChatReorder.Result move, @NonNull MoveCallback callback);

        /** The closes the snackbar can still undo. The stack lives on the host, so that it outlives the sheet. */
        @NonNull
        ChatUndoStack<UndoItem> undoStack();

        /** Undo: reopen the conversations, in the given order. The implementation reports failures itself. */
        void onUndoAll(@NonNull List<UndoItem> items);

        /** The sheet went away, or a close finished after it did, with closes pending: show the snackbar there. */
        void onUndoHandoff();

        /**
         * Where the sheet follows the conversations while it is open; null when there is no live source, and the
         * rows stay as they were fetched.
         */
        @Nullable
        default LiveSource liveSource() {
            return null;
        }
    }

    /** The live host lists (the session hub), as far as the sheet needs them. */
    interface LiveSource {
        /** The live sessions per endpoint, of the endpoints whose stream is live now. Main thread. */
        @NonNull
        Map<String, List<ChatModels.Session>> snapshot();

        /** Calls {@code onChanged} (main thread) whenever the lists changed; the result stops it. */
        @NonNull
        Runnable subscribe(@NonNull Runnable onChanged);

        /** Hosts are still being asked: an empty list says so. {@code onChanged} runs when that ends. */
        default boolean isLoading() {
            return false;
        }
    }

    /** A row of the list: its views and the session it shows. */
    private static final class Row {
        ChatRowReorder.Entry entry;
        ChatSwipeRow swipe;
        LinearLayout.LayoutParams lp;
        RowViews views;
        ChatModels.Session[] current;
        boolean shared;
        /** Undone a moment ago: the row is on its way back, and counts as there. */
        boolean undoing;
    }

    private interface RowMaker {
        Row make(@NonNull ChatModels.Session session, boolean sharedWindow);
    }

    @NonNull
    static String keyOf(@NonNull ChatModels.Session s) {
        return (s.host != null ? s.host : "") + "\0" + s.id;
    }

    @NonNull
    private static String endpointOf(@NonNull ChatModels.Session s) {
        return s.endpointUrl != null ? s.endpointUrl : "";
    }

    /** The row that shows the session: an open one, or one that is being brought back by an undo. */
    @Nullable
    private static Row findLive(@NonNull List<Row> rows, @NonNull String key) {
        for (Row row : rows) {
            if ((row.entry.isOpen() || row.undoing) && keyOf(row.current[0]).equals(key)) return row;
        }
        return null;
    }

    /** Whether two versions of a session look the same in a row. */
    static boolean rowSame(@NonNull ChatModels.Session a, @NonNull ChatModels.Session b) {
        return a.agent.equals(b.agent) && a.windowName.equals(b.windowName) && a.windowIndex == b.windowIndex
            && a.paneId.equals(b.paneId) && a.cwd.equals(b.cwd) && Objects.equals(a.state, b.state)
            && Objects.equals(a.model, b.model) && Objects.equals(a.look, b.look)
            && Objects.equals("waiting".equals(a.state) ? a.prompt : null, "waiting".equals(b.state) ? b.prompt : null);
    }

    /** A closed conversation the snackbar can reopen. {@code callback} is null once the sheet is gone. */
    static final class UndoItem {
        final ChatModels.Session session;
        final ChatClient.CloseResult closed;
        @Nullable ResumeCallback callback;

        UndoItem(@NonNull ChatModels.Session session, @NonNull ChatClient.CloseResult closed,
                 @Nullable ResumeCallback callback) {
            this.session = session;
            this.closed = closed;
            this.callback = callback;
        }
    }

    interface CloseCallback {
        void onClosed(@NonNull ChatClient.CloseResult result);

        /** It could not be closed; the row comes back. The listener tells the user why. */
        void onFailed(@NonNull String message);
    }

    interface MoveCallback {
        void onMoved();

        /** The host did not move the window; the rows go back. The listener tells the user why. */
        void onFailed(@NonNull String message);
    }

    interface ResumeCallback {
        void onResumed(@NonNull ChatModels.Session session);

        void onFailed(@NonNull String message);
    }

    private static final String NONE = "No active AI conversations found";
    private static final String LOADING = "Looking for conversations…";

    private ChatConversationsSheet() { }

    /** @return the open sheet */
    @NonNull
    static AppCompatDialog show(@NonNull Context context,
                     @NonNull View themeAnchor,
                     @NonNull List<ChatModels.Session> rawSessions,
                     @Nullable String activeSessionId,
                     @Nullable String activeHost,
                     boolean mergeTermuxSessions,
                     @NonNull List<TermuxSessionEntry> termuxSessions,
                     @Nullable Integer customAccent,
                     @NonNull String presentationStyle,
                     @NonNull Listener listener) {
        String style = presentationStyle.trim().toLowerCase();
        boolean isSidebarLeft = "sidebar-left".equals(style);
        boolean isSidebarRight = "sidebar".equals(style) || "sidebar-right".equals(style);
        boolean isSidebar = isSidebarLeft || isSidebarRight;
        boolean isDialog = "dialog".equals(style);

        // Only the bottom presentation is a sheet that is dragged down to close; the sidebars and the centred
        // dialog stay plain dialogs.
        // Sidebar and dialog styles have no CoordinatorLayout of their own: the sheet goes into one, for the snackbar.
        CoordinatorLayout[] ownCoordinator = {null};
        AppCompatDialog dialog;
        if (isSidebar || isDialog) {
            dialog = new AppCompatDialog(context);
            dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE);
        } else {
            dialog = ChatSheets.create(context);
        }

        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        int shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        int accent = customAccent != null
            ? customAccent
            : MaterialColors.getColor(themeAnchor, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary);

        LinearLayout sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sheetBg = new GradientDrawable();
        float r = dp(context, 22);
        if (isDialog) {
            sheetBg.setCornerRadius(r);
        } else if (isSidebarLeft) {
            sheetBg.setCornerRadii(new float[] {0f, 0f, r, r, r, r, 0f, 0f});
        } else if (isSidebarRight) {
            sheetBg.setCornerRadii(new float[] {r, r, 0f, 0f, 0f, 0f, r, r});
        } else {
            sheetBg.setCornerRadii(new float[] {r, r, r, r, 0f, 0f, 0f, 0f});
        }
        sheetBg.setColor(surface);
        sheetBg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 28));
        sheet.setBackground(sheetBg);
        sheet.setPadding(
            dp(context, 16),
            isSidebar ? dp(context, 22) : dp(context, isDialog ? 16 : 10),
            dp(context, 16),
            dp(context, 18)
        );

        // Top drag handle pill (bottom sheet only)
        if (!isSidebar && !isDialog) {
            View handle = new View(context);
            GradientDrawable handleBg = new GradientDrawable();
            handleBg.setCornerRadius(dp(context, 2));
            handleBg.setColor(ColorUtils.setAlphaComponent(muted, 95));
            handle.setBackground(handleBg);
            LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(context, 36), dp(context, 4));
            handleLp.gravity = Gravity.CENTER_HORIZONTAL;
            handleLp.bottomMargin = dp(context, 12);
            sheet.addView(handle, handleLp);
        }

        // Header row: "Conversations" + count badge on left, "Terminal" pill on right
        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(context, 2), 0, dp(context, 2), dp(context, 12));

        TextView title = new TextView(context);
        title.setText("Conversations");
        title.setTextColor(fg);
        title.setTextSize(16);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        header.addView(title);

        TextView count = new TextView(context);
        {
            count.setText(String.valueOf(rawSessions.size()));
            count.setTextColor(muted);
            count.setTextSize(11);
            count.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            count.setPadding(dp(context, 7), dp(context, 2), dp(context, 7), dp(context, 2));
            GradientDrawable countBg = new GradientDrawable();
            countBg.setCornerRadius(dp(context, 10));
            countBg.setColor(shelf);
            count.setBackground(countBg);
            LinearLayout.LayoutParams countLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            countLp.setMarginStart(dp(context, 8));
            header.addView(count, countLp);
            if (rawSessions.isEmpty()) count.setVisibility(View.GONE);
        }

        View spacer = new View(context);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1));

        LinearLayout newPill = buildHeaderPill(context, shelf, fg, muted,
            R.drawable.ui_ic_add, "New");
        newPill.setOnClickListener(v -> {
            dialog.dismiss();
            listener.onNewSession();
        });
        LinearLayout.LayoutParams newLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        newLp.setMarginEnd(dp(context, 8));
        header.addView(newPill, newLp);

        if (!mergeTermuxSessions) {
            LinearLayout sessionsPill = buildHeaderPill(context, shelf, fg, muted,
                R.drawable.ui_ic_action_switch, "Sessions");
            sessionsPill.setOnClickListener(v -> {
                dialog.dismiss();
                listener.onSwitchSession();
            });
            LinearLayout.LayoutParams sessionsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sessionsLp.setMarginEnd(dp(context, 8));
            header.addView(sessionsPill, sessionsLp);
        }

        LinearLayout termPill = buildHeaderPill(context, shelf, fg, muted,
            R.drawable.ui_ic_terminal, "Terminal");
        termPill.setOnClickListener(v -> {
            dialog.dismiss();
            listener.onReturnToTerminal();
        });
        header.addView(termPill);
        sheet.addView(header, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Sort sessions by host (alphabetical, with active host first), then tmux window index, then pane id
        List<ChatModels.Session> sessions = sorted(rawSessions, activeHost);

        Map<String, Integer> perWindowCount = new HashMap<>();
        for (ChatModels.Session s : sessions) {
            String winKey = (s.host != null ? s.host : "") + "\0" + s.windowIndex;
            Integer prev = perWindowCount.get(winKey);
            perWindowCount.put(winKey, prev == null ? 1 : prev + 1);
        }

        int screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        int screenHeight = context.getResources().getDisplayMetrics().heightPixels;
        // The list is as tall as its rows up to this; a closed row shrinks it again.
        int maxListHeight = isSidebar ? 0 : (int) (screenHeight * (isDialog ? 0.58f : 0.62f));
        NestedScrollView scroll = new NestedScrollView(context) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                if (maxListHeight > 0) {
                    int size = MeasureSpec.getSize(heightSpec);
                    int cap = MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED
                        ? maxListHeight : Math.min(size, maxListHeight);
                    heightSpec = MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST);
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);

        TextView empty = new TextView(context);
        LiveSource source = listener.liveSource();
        empty.setText(source != null && source.isLoading() ? LOADING : NONE);
        empty.setTextColor(muted);
        empty.setTextSize(13);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(context, 16), dp(context, 24), dp(context, 16), dp(context, 24));
        empty.setVisibility(sessions.isEmpty() ? View.VISIBLE : View.GONE);
        list.addView(empty, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // Rows still open: swiping one away counts it down, undoing a close or a failed close counts it up.
        int[] open = {sessions.size()};
        Runnable refreshOpen = () -> {
            count.setText(String.valueOf(open[0]));
            count.setVisibility(open[0] > 0 ? View.VISIBLE : View.GONE);
            if (open[0] == 0 && empty.getVisibility() != View.VISIBLE) {
                empty.setAlpha(0f);
                empty.setVisibility(View.VISIBLE);
                empty.animate().alpha(1f).setDuration(200).start();
            } else if (open[0] > 0) {
                empty.setVisibility(View.GONE);
            }
        };
        // The snackbar of the last close, while it shows, and whether this sheet is still open.
        Snackbar[] undoBar = {null};
        boolean[] sheetOpen = {true};
        Runnable[] unsubscribeLive = {null};
        ChatUndoStack<UndoItem> undoStack = listener.undoStack();
        dialog.setOnKeyListener((d, key, event) -> {
            if (key != android.view.KeyEvent.KEYCODE_BACK || event.getAction() != android.view.KeyEvent.ACTION_UP
                || event.isCanceled() || !listener.onBack()) return false;
            d.dismiss();
            return true;
        });
        dialog.setOnDismissListener(d -> {
            sheetOpen[0] = false;
            if (unsubscribeLive[0] != null) {
                unsubscribeLive[0].run();
                unsubscribeLive[0] = null;
            }
            undoBar[0] = null;
            if (undoStack.isEmpty()) return;
            // The rows are gone: a reopened conversation has no row to come back to.
            for (UndoItem item : undoStack.items()) item.callback = null;
            listener.onUndoHandoff();
        });
        int danger = ContextCompat.getColor(context, R.color.ui_danger);
        // Long press and drag reorders the rows of a host (the order of its tmux windows); the sheet's own drag
        // is switched off by the reorder while a row is lifted.
        List<ChatRowReorder.Entry> entries = new ArrayList<>();
        ChatRowReorder[] reorderRef = {null};
        ChatRowReorder reorder = new ChatRowReorder(list, scroll, entries, (result, previous) ->
            listener.onMoveSession(result, new MoveCallback() {
                @Override
                public void onMoved() {
                }

                @Override
                public void onFailed(@NonNull String message) {
                    if (sheetOpen[0] && reorderRef[0] != null) reorderRef[0].apply(previous);
                }
            }));
        reorderRef[0] = reorder;
        // The sessions as the list last knew them, by host and id, and the sessions whose swipe-close is pending:
        // a stale update must not bring their rows back.
        Map<String, ChatModels.Session> seen = new LinkedHashMap<>();
        for (ChatModels.Session s : rawSessions) seen.putIfAbsent(keyOf(s), s);
        Set<String> suppressed = new HashSet<>();
        List<Row> rows = new ArrayList<>();
        Runnable[] liveApply = {null};
        RowMaker makeRow = (s, shared) -> {
            boolean sameHost = activeHost == null || activeHost.isEmpty()
                || activeHost.equals(s.host);
            boolean active = s.id.equals(activeSessionId) && sameHost;
            ChatModels.Session[] current = {s};
            Row row = new Row();
            row.shared = shared;
            row.current = current;
            row.views = buildSessionRow(context, s, active, shared, fg, muted, shelf, accent, v -> {
                dialog.dismiss();
                listener.onSelect(current[0]);
            });
            ChatSwipeRow swipe = new ChatSwipeRow(context, row.views.card, dp(context, 14), danger, Color.WHITE);
            row.swipe = swipe;
            row.lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            row.lp.bottomMargin = dp(context, 7);
            row.entry = new ChatRowReorder.Entry(swipe, current, () -> row.views.setTag(current[0], row.shared));
            entries.add(row.entry);
            reorder.attach(row.entry);
            swipe.setOnSwipeEnd(() -> {
                if (liveApply[0] != null) liveApply[0].run();
            });
            swipe.setOnSwipeClose(swiped -> {
                ChatModels.Session closing = current[0];
                String closingKey = keyOf(closing);
                suppressed.add(closingKey);
                String name = rowTitle(closing);
                open[0]--;
                refreshOpen.run();
                reorder.rowsChanged();
                listener.onCloseSession(closing, new CloseCallback() {
                    @Override
                    public void onClosed(@NonNull ChatClient.CloseResult result) {
                        ResumeCallback restore = new ResumeCallback() {
                            @Override
                            public void onResumed(@NonNull ChatModels.Session resumed) {
                                current[0] = resumed;
                                suppressed.remove(closingKey);
                                suppressed.remove(keyOf(resumed));
                                if (!sheetOpen[0]) return;
                                row.undoing = true;
                                open[0]++;
                                refreshOpen.run();
                                swipe.restore();
                                swipe.postDelayed(() -> {
                                    row.undoing = false;
                                    reorder.rowsChanged();
                                }, 300);
                            }

                            @Override
                            public void onFailed(@NonNull String message) {
                                // The listener tells the user why.
                            }
                        };
                        undoStack.push(name, result.resumable
                            ? new UndoItem(closing, result, sheetOpen[0] ? restore : null) : null);
                        if (!sheetOpen[0]) {
                            // Closed on a host while the sheet went away: the snackbar moves to the overlay.
                            listener.onUndoHandoff();
                            return;
                        }
                        CoordinatorLayout host = coordinatorOf(dialog, ownCoordinator[0]);
                        if (host == null) return;
                        undoBar[0] = ChatUndoSnackbar.show(host, undoStack,
                            () -> listener.onUndoAll(undoStack.undoAll()), fg, accent, shelf);
                    }

                    @Override
                    public void onFailed(@NonNull String message) {
                        suppressed.remove(closingKey);
                        if (sheetOpen[0]) {
                            open[0]++;
                            refreshOpen.run();
                            swipe.restore();
                            swipe.postDelayed(reorder::rowsChanged, 300);
                        }
                    }
                });
            });
            return row;
        };
        for (ChatModels.Session s : sessions) {
            String winKey = (s.host != null ? s.host : "") + "\0" + s.windowIndex;
            Row row = makeRow.make(s, perWindowCount.getOrDefault(winKey, 0) > 1);
            rows.add(row);
            list.addView(row.swipe, row.lp);
        }
        // Host headers, when the rows span several hosts; they follow the rows as these come and go.
        List<TextView> headers = new ArrayList<>();
        String[] headerSig = {null};
        Runnable syncHeaders = () -> {
            List<Row> openRows = new ArrayList<>();
            for (ChatRowReorder.Entry e : entries) {
                for (Row row : rows) if (row.entry == e && e.isOpen()) openRows.add(row);
            }
            java.util.LinkedHashSet<String> hostSet = new java.util.LinkedHashSet<>();
            for (Row row : openRows) {
                String h = row.current[0].host;
                if (h != null && !h.isEmpty()) hostSet.add(h);
            }
            StringBuilder sig = new StringBuilder();
            List<Row> firsts = new ArrayList<>();
            List<String> labels = new ArrayList<>();
            if (hostSet.size() > 1) {
                String last = null;
                for (Row row : openRows) {
                    String h = row.current[0].host;
                    String label = h != null && !h.isEmpty() ? h : "local";
                    if (!label.equals(last)) {
                        firsts.add(row);
                        labels.add(label);
                        sig.append(keyOf(row.current[0])).append('>').append(label).append('\n');
                        last = label;
                    }
                }
            }
            if (sig.toString().equals(headerSig[0])) return;
            headerSig[0] = sig.toString();
            for (TextView h : headers) list.removeView(h);
            headers.clear();
            for (int i = 0; i < firsts.size(); i++) {
                TextView hostHeader = new TextView(context);
                hostHeader.setText(labels.get(i));
                hostHeader.setTextColor(muted);
                hostHeader.setTextSize(11.5f);
                hostHeader.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
                hostHeader.setPadding(dp(context, 4), i == 0 ? dp(context, 2) : dp(context, 10),
                    dp(context, 4), dp(context, 6));
                list.addView(hostHeader, list.indexOfChild(firsts.get(i).swipe), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                headers.add(hostHeader);
            }
        };
        syncHeaders.run();

        // Follow the live host lists while the sheet is open (see Listener#liveSource): no timer, one pass per
        // change, and it touches only the rows whose session changed.
        if (source != null) {
            Set<String> managed = new HashSet<>(source.snapshot().keySet());
            boolean[] dirty = {false};
            liveApply[0] = () -> {
                if (!dirty[0] || !sheetOpen[0]) return;
                // A lifted or swiped row stays where it is; the pass runs when the gesture ends.
                if (reorder.isBusy()) return;
                for (Row row : rows) if (row.swipe.isBusy()) return;
                dirty[0] = false;
                empty.setText(source.isLoading() ? LOADING : NONE);
                Map<String, List<ChatModels.Session>> snapshot = source.snapshot();
                managed.addAll(snapshot.keySet());
                Map<String, ChatModels.Session> now = new LinkedHashMap<>();
                for (List<ChatModels.Session> l : snapshot.values()) {
                    for (ChatModels.Session s : l) now.putIfAbsent(keyOf(s), s);
                }
                // Rows of hosts that do not stream (polled once) stay as they are.
                for (Map.Entry<String, ChatModels.Session> e : seen.entrySet()) {
                    if (!managed.contains(endpointOf(e.getValue()))) now.putIfAbsent(e.getKey(), e.getValue());
                }
                boolean changed = false;
                for (Map.Entry<String, ChatModels.Session> e : seen.entrySet()) {
                    if (now.containsKey(e.getKey())) continue;
                    Row row = findLive(rows, e.getKey());
                    if (row == null) continue;
                    row.swipe.dismiss();
                    open[0]--;
                    changed = true;
                }
                for (Map.Entry<String, ChatModels.Session> e : now.entrySet()) {
                    ChatModels.Session fresh = e.getValue();
                    ChatModels.Session old = seen.get(e.getKey());
                    if (old != null && rowSame(old, fresh)) continue;
                    Row row = findLive(rows, e.getKey());
                    if (row != null) {
                        if (!rowSame(row.current[0], fresh)) {
                            row.current[0] = fresh;
                            row.views.bind(fresh, row.shared);
                            changed = true;
                        }
                        continue;
                    }
                    if (suppressed.contains(e.getKey())) continue;
                    // A new row, in the place the order of the list gives it.
                    List<Row> openRows = new ArrayList<>();
                    List<ChatModels.Session> openSessions = new ArrayList<>();
                    for (ChatRowReorder.Entry en : entries) {
                        for (Row candidate : rows) {
                            if (candidate.entry == en && en.isOpen()) {
                                openRows.add(candidate);
                                openSessions.add(candidate.current[0]);
                            }
                        }
                    }
                    openSessions.add(fresh);
                    int at = sorted(openSessions, activeHost).indexOf(fresh);
                    Row added = makeRow.make(fresh, false);
                    rows.add(added);
                    int index;
                    if (at < openRows.size()) index = list.indexOfChild(openRows.get(at).swipe);
                    else if (!openRows.isEmpty()) index = list.indexOfChild(openRows.get(openRows.size() - 1).swipe) + 1;
                    else index = 1;
                    list.addView(added.swipe, index, added.lp);
                    added.swipe.setAlpha(0f);
                    added.swipe.animate().alpha(1f).setDuration(180).start();
                    open[0]++;
                    changed = true;
                }
                seen.clear();
                seen.putAll(now);
                if (!changed) return;
                Collections.sort(entries, (x, y) -> Integer.compare(list.indexOfChild(x.row), list.indexOfChild(y.row)));
                // A window index changed on the host: the rows follow the order of the list.
                List<ChatModels.Session> shown = reorder.openSessions();
                List<ChatModels.Session> wanted = sorted(shown, activeHost);
                if (!shown.equals(wanted)) reorder.apply(wanted);
                Map<String, Integer> perWindow = new HashMap<>();
                for (ChatModels.Session s : reorder.openSessions()) {
                    perWindow.merge((s.host != null ? s.host : "") + "\0" + s.windowIndex, 1, Integer::sum);
                }
                for (Row row : rows) {
                    if (!row.entry.isOpen()) continue;
                    ChatModels.Session s = row.current[0];
                    boolean shared = perWindow.getOrDefault((s.host != null ? s.host : "") + "\0" + s.windowIndex, 0) > 1;
                    if (shared != row.shared) {
                        row.shared = shared;
                        row.views.setTag(s, shared);
                    }
                }
                syncHeaders.run();
                refreshOpen.run();
                reorder.rowsChanged();
            };
            Runnable unsubscribe = source.subscribe(() -> {
                dirty[0] = true;
                liveApply[0].run();
            });
            unsubscribeLive[0] = unsubscribe;
            reorder.setOnIdle(liveApply[0]);
        }

        if (mergeTermuxSessions && !termuxSessions.isEmpty()) {
            TextView sectionLabel = new TextView(context);
            sectionLabel.setText("TermuxPP sessions");
            sectionLabel.setTextColor(muted);
            sectionLabel.setTextSize(11.5f);
            sectionLabel.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            sectionLabel.setPadding(dp(context, 4), dp(context, 10), dp(context, 4), dp(context, 6));
            list.addView(sectionLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            for (TermuxSessionEntry entry : termuxSessions) {
                list.addView(buildTermuxSessionRow(context, entry, fg, muted, shelf, accent, v -> {
                    dialog.dismiss();
                    listener.onSelectTermuxSession(entry.handle);
                }));
            }
        }

        scroll.addView(list, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (isSidebar) {
            sheet.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            sheet.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        if (!isSidebar && !isDialog) {
            ChatSheets.show((BottomSheetDialog) dialog, sheet, 0.55f, ViewGroup.LayoutParams.WRAP_CONTENT, false);
            reorder.setSheetBehavior(((BottomSheetDialog) dialog).getBehavior());
            return dialog;
        }
        CoordinatorLayout coordinator = new CoordinatorLayout(context);
        coordinator.addView(sheet, new CoordinatorLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            isSidebar ? ViewGroup.LayoutParams.MATCH_PARENT : ViewGroup.LayoutParams.WRAP_CONTENT));
        ownCoordinator[0] = coordinator;
        dialog.setContentView(coordinator);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            if (isSidebar) {
                window.setGravity(isSidebarLeft ? Gravity.START : Gravity.END);
                int w = Math.min((int) (screenWidth * 0.84f), dp(context, 340));
                window.setLayout(w, ViewGroup.LayoutParams.MATCH_PARENT);
            } else if (isDialog) {
                window.setGravity(Gravity.CENTER);
                int w = Math.min((int) (screenWidth * 0.92f), dp(context, 420));
                window.setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT);
            }
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.dimAmount = 0.55f;
            window.setAttributes(lp);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        dialog.show();
        return dialog;
    }

    /**
     * The sessions in the order of the list: by host (alphabetical, the active host first if there is one), then
     * tmux window index, then pane id. Without an active host the order does not depend on the shown conversation,
     * which is what cycling through the conversations needs.
     */
    @NonNull
    static List<ChatModels.Session> sorted(@NonNull List<ChatModels.Session> rawSessions, @Nullable String activeHost) {
        List<ChatModels.Session> sessions = new ArrayList<>(rawSessions);
        Collections.sort(sessions, Comparator
            .comparing((ChatModels.Session s) -> {
                String h = s.host != null ? s.host : "";
                if (activeHost != null && activeHost.equals(h)) return "";
                return h;
            })
            .thenComparingInt((ChatModels.Session s) -> s.windowIndex)
            .thenComparing(s -> s.paneId));
        return sessions;
    }

    /** The views of a session row, and the way to show another version of its session in them. */
    private static final class RowViews {
        private final Context context;
        private final int fg;
        private final int muted;
        private final int shelf;
        private final int accent;
        private final boolean active;
        final LinearLayout card;
        private final GradientDrawable avatarBg;
        private final ImageView logo;
        private final TextView nameView;
        private final TextView subView;
        private final TextView promptView;
        private final TextView tag;
        private final FrameLayout statusSlot;
        @Nullable private String boundState;
        private boolean stateBound;

        RowViews(Context context, boolean active, int fg, int muted, int shelf, int accent) {
            this.context = context;
            this.active = active;
            this.fg = fg;
            this.muted = muted;
            this.shelf = shelf;
            this.accent = accent;
            card = new LinearLayout(context);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10));

            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(context, 14));
            if (active) {
                bg.setColor(ColorUtils.setAlphaComponent(accent, 30));
                bg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(accent, 120));
            } else {
                bg.setColor(ColorUtils.setAlphaComponent(shelf, 195));
            }
            card.setBackground(bg);

            // Circular agent logo badge
            FrameLayout avatar = new FrameLayout(context);
            avatarBg = new GradientDrawable();
            avatarBg.setShape(GradientDrawable.OVAL);
            avatar.setBackground(avatarBg);
            logo = new ImageView(context);
            avatar.addView(logo, new FrameLayout.LayoutParams(dp(context, 18), dp(context, 18), Gravity.CENTER));
            LinearLayout.LayoutParams avatarLp = new LinearLayout.LayoutParams(dp(context, 34), dp(context, 34));
            avatarLp.setMarginEnd(dp(context, 11));
            card.addView(avatar, avatarLp);

            // Center column: title, subtitle, optional waiting prompt
            LinearLayout info = new LinearLayout(context);
            info.setOrientation(LinearLayout.VERTICAL);

            nameView = new TextView(context);
            nameView.setTextColor(fg);
            nameView.setTextSize(14);
            nameView.setTypeface(Typeface.SANS_SERIF, active ? Typeface.BOLD : Typeface.NORMAL);
            nameView.setSingleLine();
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(nameView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            subView = new TextView(context);
            subView.setTextColor(muted);
            subView.setTextSize(11.5f);
            subView.setSingleLine();
            subView.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(subView);

            promptView = new TextView(context);
            promptView.setTextColor(0xFFEBCB8B);
            promptView.setTextSize(11.5f);
            promptView.setSingleLine();
            promptView.setEllipsize(TextUtils.TruncateAt.END);
            promptView.setPadding(0, dp(context, 2), 0, 0);
            promptView.setVisibility(View.GONE);
            info.addView(promptView);

            card.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            // Aligned right metadata: window/pane pill + fixed-width status slot
            tag = new TextView(context);
            tag.setTextColor(muted);
            tag.setTextSize(10.5f);
            tag.setTypeface(Typeface.MONOSPACE);
            tag.setPadding(dp(context, 6), dp(context, 2), dp(context, 6), dp(context, 2));
            GradientDrawable tagBg = new GradientDrawable();
            tagBg.setCornerRadius(dp(context, 6));
            tagBg.setColor(ColorUtils.setAlphaComponent(muted, 24));
            tag.setBackground(tagBg);
            LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tagLp.setMarginStart(dp(context, 8));
            card.addView(tag, tagLp);

            statusSlot = new FrameLayout(context);
            LinearLayout.LayoutParams slotLp = new LinearLayout.LayoutParams(dp(context, 22), dp(context, 22));
            slotLp.setMarginStart(dp(context, 8));
            card.addView(statusSlot, slotLp);
        }

        void setTag(@NonNull ChatModels.Session s, boolean sharedWindow) {
            String text = tagText(s, sharedWindow);
            if (!text.contentEquals(tag.getText())) tag.setText(text);
        }

        /** Shows the session; views whose text or icon did not change are left alone. */
        void bind(@NonNull ChatModels.Session s, boolean sharedWindow) {
            TmuxProgramIcon programIcon = TmuxProgramIcon.forCommand(s.agent);
            int iconTint = s.agentColor() != null ? s.agentColor()
                : programIcon != null ? TmuxProgramIcon.tint(programIcon, fg, shelf) : fg;
            avatarBg.setColor(ColorUtils.setAlphaComponent(iconTint, 30));
            logo.setImageResource(programIcon != null ? programIcon.drawable : R.drawable.ui_ic_program_agent);
            logo.setImageTintList(ColorStateList.valueOf(iconTint));

            setText(nameView, rowTitle(s));
            String project = basename(s.cwd);
            String sub = project.isEmpty() ? s.agentLabel() : s.agentLabel() + " · " + project;
            if (s.model != null) sub += " · " + ChatActivityFormat.shortModel(s.model);
            setText(subView, sub);

            boolean waiting = "waiting".equals(s.state) && s.prompt != null && !s.prompt.isEmpty();
            if (waiting) setText(promptView, s.prompt);
            promptView.setVisibility(waiting ? View.VISIBLE : View.GONE);

            setTag(s, sharedWindow);

            if (!stateBound || !Objects.equals(boundState, s.state)) {
                stateBound = true;
                boundState = s.state;
                statusSlot.removeAllViews();
                TmuxAgentStateIcon stateIcon = TmuxAgentStateIcon.forState(s.state);
                if (stateIcon == null) stateIcon = TmuxAgentStateIcon.forState("idle");
                if (stateIcon != null) {
                    ImageView badge = new ImageView(context);
                    badge.setImageResource(stateIcon.drawable);
                    badge.setImageTintList(ColorStateList.valueOf(TmuxAgentStateIcon.tint(stateIcon, fg, shelf)));
                    statusSlot.addView(badge, new FrameLayout.LayoutParams(
                        dp(context, 16), dp(context, 16), Gravity.CENTER));
                } else if (active) {
                    View dot = new View(context);
                    GradientDrawable circle = new GradientDrawable();
                    circle.setShape(GradientDrawable.OVAL);
                    circle.setColor(accent);
                    dot.setBackground(circle);
                    statusSlot.addView(dot, new FrameLayout.LayoutParams(
                        dp(context, 7), dp(context, 7), Gravity.CENTER));
                }
            }
        }

        private static void setText(@NonNull TextView view, @NonNull CharSequence text) {
            if (!text.toString().contentEquals(view.getText())) view.setText(text);
        }
    }

    private static RowViews buildSessionRow(Context context,
                                            ChatModels.Session s,
                                            boolean active,
                                            boolean sharedWindow,
                                            int fg,
                                            int muted,
                                            int shelf,
                                            int accent,
                                            View.OnClickListener onClick) {
        RowViews views = new RowViews(context, active, fg, muted, shelf, accent);
        views.bind(s, sharedWindow);
        views.card.setOnClickListener(onClick);
        return views;
    }

    /** The window pill of a row: the tmux window index, and the pane when the window holds several conversations. */
    @NonNull
    static String tagText(@NonNull ChatModels.Session s, boolean sharedWindow) {
        return sharedWindow && !s.paneId.isEmpty()
            ? "#" + s.windowIndex + " · " + s.paneId
            : "#" + s.windowIndex;
    }

    /** What a row calls its conversation: the tmux window's name, else the agent. */
    @NonNull
    static String rowTitle(@NonNull ChatModels.Session s) {
        return !s.windowName.isEmpty() ? s.windowName : s.agentLabel();
    }

    /**
     * The CoordinatorLayout the snackbar goes into: the root of a BottomSheetDialog, else the one the sheet was
     * put into. It sits in the dialog's window, the only place a view can draw over the dialog.
     */
    @Nullable
    private static CoordinatorLayout coordinatorOf(@NonNull AppCompatDialog dialog,
                                                   @Nullable CoordinatorLayout own) {
        if (own != null) return own;
        return dialog.findViewById(com.google.android.material.R.id.coordinator);
    }

    private static String basename(@Nullable String path) {
        if (path == null || path.isEmpty()) return "";
        String trimmed = path.endsWith("/") && path.length() > 1
            ? path.substring(0, path.length() - 1) : path;
        int slash = trimmed.lastIndexOf('/');
        return slash >= 0 && slash + 1 < trimmed.length() ? trimmed.substring(slash + 1) : trimmed;
    }

    private static View buildTermuxSessionRow(Context context,
                                              TermuxSessionEntry entry,
                                              int fg,
                                              int muted,
                                              int shelf,
                                              int accent,
                                              View.OnClickListener onClick) {
        LinearLayout card = new LinearLayout(context);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(context, 12), dp(context, 9), dp(context, 12), dp(context, 9));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(context, 14));
        if (entry.active) {
            bg.setColor(ColorUtils.setAlphaComponent(accent, 26));
            bg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(accent, 110));
        } else {
            bg.setColor(ColorUtils.setAlphaComponent(shelf, 195));
            bg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 24));
        }
        card.setBackground(bg);

        FrameLayout badge = new FrameLayout(context);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setShape(GradientDrawable.OVAL);
        badgeBg.setColor(entry.active
            ? ColorUtils.setAlphaComponent(accent, 50)
            : ColorUtils.setAlphaComponent(muted, 30));
        badge.setBackground(badgeBg);

        ImageView icon = new ImageView(context);
        icon.setImageResource(R.drawable.ui_ic_terminal);
        icon.setImageTintList(ColorStateList.valueOf(entry.active ? accent : fg));
        FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(dp(context, 16), dp(context, 16), Gravity.CENTER);
        badge.addView(icon, iconLp);

        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(dp(context, 34), dp(context, 34));
        badgeLp.setMarginEnd(dp(context, 12));
        card.addView(badge, badgeLp);

        TextView titleView = new TextView(context);
        titleView.setText(entry.title);
        titleView.setTextColor(fg);
        titleView.setTextSize(14);
        titleView.setTypeface(Typeface.SANS_SERIF, entry.active ? Typeface.BOLD : Typeface.NORMAL);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        TextView numPill = new TextView(context);
        numPill.setText("#" + entry.number);
        numPill.setTextColor(entry.active ? accent : muted);
        numPill.setTextSize(11);
        numPill.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        numPill.setPadding(dp(context, 7), dp(context, 2), dp(context, 7), dp(context, 2));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setCornerRadius(dp(context, 8));
        pillBg.setColor(ColorUtils.setAlphaComponent(muted, 26));
        numPill.setBackground(pillBg);
        LinearLayout.LayoutParams numLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        numLp.setMarginStart(dp(context, 8));
        card.addView(numPill, numLp);

        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.bottomMargin = dp(context, 7);
        card.setLayoutParams(rowLp);
        card.setOnClickListener(onClick);
        return card;
    }

    @NonNull
    private static LinearLayout buildHeaderPill(@NonNull Context context, int shelf, int fg, int muted,
                                                int iconRes, @NonNull String label) {
        LinearLayout pill = new LinearLayout(context);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(context, 10), dp(context, 6), dp(context, 11), dp(context, 6));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(context, 16));
        bg.setColor(shelf);
        bg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 42));
        pill.setBackground(bg);

        ImageView icon = new ImageView(context);
        icon.setImageResource(iconRes);
        icon.setImageTintList(ColorStateList.valueOf(fg));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(context, 15), dp(context, 15));
        iconLp.setMarginEnd(dp(context, 5));
        pill.addView(icon, iconLp);

        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextColor(fg);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        pill.addView(tv);
        return pill;
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
