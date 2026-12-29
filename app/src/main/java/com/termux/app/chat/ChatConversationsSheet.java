package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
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
import com.google.android.material.snackbar.Snackbar;
import com.termux.R;
import com.termux.app.ConversationRow;
import com.termux.app.HostLooks;
import com.termux.app.PanelLook;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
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

        /** Whether the conversation's host has a shelf to put it on. */
        default boolean canShelve(@NonNull ChatModels.Session session) {
            return false;
        }

        /**
         * Close the conversation and keep it on its host's shelf; the listener asks first when that stops something,
         * and tells the user why it failed. {@code done} runs on the main thread once it is on the shelf.
         */
        default void onShelveSession(@NonNull ChatModels.Session session,
                                     @NonNull java.util.function.Consumer<ChatShelf.Item> done) { }

        /** Open a conversation of the shelf and show it. */
        default void onUnshelve(@NonNull ChatShelf.Item item, @NonNull ResumeCallback callback) { }

        /** Take a conversation off the shelf without opening it; the listener asks first. */
        default void onRemoveShelved(@NonNull ChatShelf.Item item) { }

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

        /** What is on the shelves of the hosts, newest first; empty for hosts without one. */
        @NonNull
        default List<ChatShelf.Item> shelf() {
            return Collections.emptyList();
        }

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
        ConversationRow view;
        boolean active;
        ChatModels.Session[] current;
        /** The search does not match it; {@code entry.filtered} is also true in a folded part. */
        boolean unmatched;
        /** Undone a moment ago: the row is on its way back, and counts as there. */
        boolean undoing;
    }

    private interface RowMaker {
        Row make(@NonNull ChatModels.Session session);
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
        return Objects.equals(a.moving, b.moving) && a.agent.equals(b.agent) && a.displayName().equals(b.displayName()) && a.windowIndex == b.windowIndex
            && a.pinned == b.pinned && a.paneId.equals(b.paneId) && Objects.equals(a.state, b.state) && a.stateSinceMs == b.stateSinceMs
            && Objects.equals(a.look, b.look) && Objects.equals(a.lastSnippet, b.lastSnippet)
            && (!"waiting".equals(a.state) || Objects.equals(a.prompt, b.prompt)
                && Objects.equals(a.dialog == null ? null : a.dialog.signature(),
                    b.dialog == null ? null : b.dialog.signature()));
    }

    /** A closed conversation the snackbar can reopen. {@code callback} is null once the sheet is gone. */
    static final class UndoItem {
        final ChatModels.Session session;
        /** How to reopen it: what the close answered, or its place on the shelf. One of the two is set. */
        @Nullable final ChatClient.CloseResult closed;
        @Nullable final ChatShelf.Item shelved;
        @Nullable ResumeCallback callback;

        UndoItem(@NonNull ChatModels.Session session, @NonNull ChatShelf.Item shelved,
                 @Nullable ResumeCallback callback) {
            this.session = session;
            this.closed = null;
            this.shelved = shelved;
            this.callback = callback;
        }

        UndoItem(@NonNull ChatModels.Session session, @NonNull ChatClient.CloseResult closed,
                 @Nullable ResumeCallback callback) {
            this.session = session;
            this.closed = closed;
            this.shelved = null;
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

        PanelLook look = new PanelLook(context, customAccent);
        int shelf = look.raised;
        int fg = look.fg;
        int muted = look.muted;
        int accent = look.accent;

        LinearLayout sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sheetBg = new GradientDrawable();
        float r = dp(context, 28);
        if (isDialog) {
            sheetBg.setCornerRadius(r);
        } else if (isSidebarLeft) {
            sheetBg.setCornerRadii(new float[] {0f, 0f, r, r, r, r, 0f, 0f});
        } else if (isSidebarRight) {
            sheetBg.setCornerRadii(new float[] {r, r, 0f, 0f, 0f, 0f, r, r});
        } else {
            sheetBg.setCornerRadii(new float[] {r, r, r, r, 0f, 0f, 0f, 0f});
        }
        sheetBg.setColor(look.panel);
        sheet.setBackground(sheetBg);
        sheet.setPadding(
            dp(context, 10),
            isSidebar ? dp(context, 22) : dp(context, isDialog ? 16 : 10),
            dp(context, 10),
            dp(context, 14)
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

        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(context, 14), dp(context, 2), dp(context, 14), dp(context, 10));
        TextView title = look.text(22, fg, true);
        title.setText(R.string.ui_sidebar_conversations);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) title.setAccessibilityHeading(true);
        header.addView(title);
        TextView count = look.text(16, look.dim, false);
        count.setText(String.valueOf(rawSessions.size()));
        count.setVisibility(rawSessions.isEmpty() ? View.GONE : View.VISIBLE);
        LinearLayout.LayoutParams countLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        countLp.setMarginStart(dp(context, 10));
        header.addView(count, countLp);
        header.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1));
        android.widget.ImageView searchButton = look.iconButton(R.drawable.ui_ic_search, "Search conversations",
            muted, Color.TRANSPARENT);
        header.addView(searchButton, new LinearLayout.LayoutParams(dp(context, 44), dp(context, 44)));
        sheet.addView(header, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        android.widget.EditText search = new android.widget.EditText(context);
        search.setHint("Title, host, folder or last message");
        search.setHintTextColor(look.dim);
        search.setTextColor(fg);
        search.setTextSize(16);
        search.setSingleLine();
        search.setInputType(android.text.InputType.TYPE_CLASS_TEXT
            | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        search.setBackground(PanelLook.shape(look.raised, dp(context, 22)));
        search.setPadding(dp(context, 16), 0, dp(context, 16), 0);
        search.setVisibility(View.GONE);
        search.setTag("search");
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 44));
        searchLp.setMargins(dp(context, 6), 0, dp(context, 6), dp(context, 8));
        sheet.addView(search, searchLp);

        // The bar at the bottom, as in the sidebars
        LinearLayout bar = new LinearLayout(context);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, dp(context, 8), 0, 0);
        LinearLayout views = new LinearLayout(context);
        views.setBackground(PanelLook.shape(look.raised, dp(context, 22)));
        TextView chatSide = look.segment(R.drawable.ui_ic_chat, context.getString(R.string.ui_sidebar_chat));
        TextView terminalSide = look.segment(R.drawable.ui_ic_terminal, context.getString(R.string.ui_sidebar_terminal));
        look.bindSegment(chatSide, true);
        look.bindSegment(terminalSide, false);
        chatSide.setOnClickListener(v -> dialog.dismiss());
        terminalSide.setOnClickListener(v -> {
            dialog.dismiss();
            listener.onReturnToTerminal();
        });
        views.addView(chatSide, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, 44)));
        views.addView(terminalSide, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, 44)));
        bar.addView(views);
        bar.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1));
        if (!mergeTermuxSessions) {
            View switcher = look.iconButton(R.drawable.ui_ic_action_switch,
                context.getString(R.string.ui_conversations_switch_terminal), muted, Color.TRANSPARENT);
            switcher.setOnClickListener(v -> {
                dialog.dismiss();
                listener.onSwitchSession();
            });
            bar.addView(switcher, new LinearLayout.LayoutParams(dp(context, 44), dp(context, 44)));
        }
        View add = look.iconButton(R.drawable.ui_ic_add, context.getString(R.string.ui_sidebar_new_conversation),
            look.onAccent, accent);
        add.setOnClickListener(v -> {
            dialog.dismiss();
            listener.onNewSession();
        });
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(dp(context, 44), dp(context, 44));
        addLp.setMarginStart(dp(context, 4));
        bar.addView(add, addLp);

        // Sort sessions by host (alphabetical, with active host first), then tmux window index, then pane id
        List<ChatModels.Session> sessions = sorted(rawSessions, activeHost);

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
        TextView noMatch = new TextView(context);
        noMatch.setText("No conversation matches");
        noMatch.setTextColor(muted);
        noMatch.setTextSize(13);
        noMatch.setGravity(Gravity.CENTER);
        noMatch.setPadding(dp(context, 16), dp(context, 24), dp(context, 16), dp(context, 24));
        noMatch.setVisibility(View.GONE);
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
        RowMaker makeRow = s -> {
            boolean sameHost = activeHost == null || activeHost.isEmpty()
                || activeHost.equals(s.host);
            boolean active = s.id.equals(activeSessionId) && sameHost;
            ChatModels.Session[] current = {s};
            Row row = new Row();
            row.active = active;
            row.current = current;
            // Opaque: the red of a swipe lies behind it
            row.view = new ConversationRow(context, look, look.panel);
            row.view.bind(s, null, active);
            row.view.setOnClickListener(v -> {
                dialog.dismiss();
                listener.onSelect(current[0]);
            });
            ChatSwipeRow swipe = new ChatSwipeRow(context, row.view, dp(context, 18), danger, Color.WHITE);
            row.swipe = swipe;
            row.lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            row.lp.bottomMargin = dp(context, 2);
            row.entry = new ChatRowReorder.Entry(swipe, current);
            entries.add(row.entry);
            reorder.attach(row.entry);
            swipe.setOnSwipeEnd(() -> {
                if (liveApply[0] != null) liveApply[0].run();
            });
            // What an undo does: the row comes back, unless the live list brought one already.
            java.util.function.Function<String, ResumeCallback> restoring = closingKey -> new ResumeCallback() {
                @Override
                public void onResumed(@NonNull ChatModels.Session resumed) {
                    suppressed.remove(closingKey);
                    suppressed.remove(keyOf(resumed));
                    if (!sheetOpen[0] || findLive(rows, keyOf(resumed)) != null) return;
                    current[0] = resumed;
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
            Runnable offerUndo = () -> {
                if (!sheetOpen[0]) {
                    // Closed on a host while the sheet went away: the snackbar moves to the overlay.
                    listener.onUndoHandoff();
                    return;
                }
                CoordinatorLayout host = coordinatorOf(dialog, ownCoordinator[0]);
                if (host == null) return;
                undoBar[0] = ChatUndoSnackbar.show(host, undoStack,
                    () -> listener.onUndoAll(undoStack.undoAll()), fg, accent, shelf);
            };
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
                        undoStack.push(name, result.resumable
                            ? new UndoItem(closing, result, sheetOpen[0] ? restoring.apply(closingKey) : null) : null);
                        offerUndo.run();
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
            Runnable shelve = () -> {
                ChatModels.Session going = current[0];
                String goingKey = keyOf(going);
                listener.onShelveSession(going, item -> {
                    if (sheetOpen[0]) {
                        // Until the host's list says so too; the row is gone already when that was faster
                        if (seen.containsKey(goingKey)) suppressed.add(goingKey);
                        if (row.entry.isOpen()) {
                            swipe.dismiss();
                            open[0]--;
                            refreshOpen.run();
                            reorder.rowsChanged();
                        }
                    }
                    undoStack.pushShelved(rowTitle(going),
                        new UndoItem(going, item, sheetOpen[0] ? restoring.apply(goingKey) : null));
                    offerUndo.run();
                });
            };
            swipe.setOnHeld(() -> {
                ChatMoving moving = current[0].moving;
                ChatShelf.Choice move = ChatMoveSheet.choice(context, accent, ChatMove.Subject.of(current[0]));
                if (moving != null && move != null) {
                    ChatShelf.menu(swipe, Collections.singletonList(move));
                    return;
                }
                if (moving != null) {
                    // Its host refuses both until it is over
                    android.widget.Toast.makeText(context, context.getString(R.string.ui_move_locked, moving.to),
                        android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                List<ChatShelf.Choice> choices = new ArrayList<>();
                if (listener.canShelve(current[0])) {
                    choices.add(new ChatShelf.Choice(R.drawable.ui_ic_archive, R.string.ui_shelf_shelve, shelve));
                }
                if (move != null) choices.add(move);
                choices.add(new ChatShelf.Choice(R.drawable.ui_ic_close, R.string.ui_shelf_close, swipe::close));
                ChatShelf.menu(swipe, choices);
            });
            if (listener.canShelve(s)) {
                androidx.core.view.ViewCompat.addAccessibilityAction(swipe,
                    context.getString(R.string.ui_shelf_shelve), (v, args) -> {
                        if (!row.entry.isOpen()) return false;
                        shelve.run();
                        return true;
                    });
            }
            return row;
        };
        for (ChatModels.Session s : sessions) {
            Row row = makeRow.make(s);
            rows.add(row);
            list.addView(row.swipe, row.lp);
        }
        // Host headers, when the rows span several hosts; they follow the rows as these come and go.
        List<TextView> headers = new ArrayList<>();
        String[] headerSig = {null};
        Runnable[] syncHeadersRef = {null};
        Runnable syncHeaders = () -> {
            List<Row> openRows = new ArrayList<>();
            for (ChatRowReorder.Entry e : entries) {
                for (Row row : rows) if (row.entry == e && e.isOpen() && !row.unmatched) openRows.add(row);
            }
            java.util.LinkedHashSet<String> hostSet = new java.util.LinkedHashSet<>();
            for (Row row : openRows) {
                String h = row.current[0].host;
                if (h != null && !h.isEmpty()) hostSet.add(h);
            }
            boolean pins = !openRows.isEmpty() && openRows.get(0).current[0].pinned;
            boolean severalHosts = hostSet.size() > 1;
            // A search shows what it finds, also in a folded part
            boolean searching = search.getVisibility() == View.VISIBLE && !search.getText().toString().trim().isEmpty();
            StringBuilder sig = new StringBuilder();
            List<Row> firsts = new ArrayList<>();
            List<String> labels = new ArrayList<>();
            List<Boolean> unfolded = new ArrayList<>();
            List<Integer> counts = new ArrayList<>();
            Set<Row> hidden = new HashSet<>();
            if (severalHosts || pins) {
                String last = null;
                for (Row row : openRows) {
                    String h = row.current[0].host;
                    String label = row.current[0].pinned ? "Pinned" : !severalHosts ? "Others"
                        : h != null && !h.isEmpty() ? h : "local";
                    if (!label.equals(last)) {
                        firsts.add(row);
                        labels.add(label);
                        unfolded.add(searching || ChatFolds.isOpen(context, "list:" + label, true));
                        counts.add(0);
                        last = label;
                    }
                    int part = labels.size() - 1;
                    counts.set(part, counts.get(part) + 1);
                    if (!unfolded.get(part)) hidden.add(row);
                }
            }
            for (int i = 0; i < labels.size(); i++) sig.append(keyOf(firsts.get(i).current[0])).append('>')
                .append(labels.get(i)).append(unfolded.get(i) ? "" : " " + counts.get(i)).append('\n');
            for (Row row : rows) {
                if (!row.entry.isOpen()) continue;
                boolean hide = row.unmatched || hidden.contains(row);
                if (hide == row.entry.filtered) continue;
                row.entry.filtered = hide;
                row.swipe.setVisibility(hide ? View.GONE : View.VISIBLE);
            }
            sig.append(HostLooks.version());
            if (sig.toString().equals(headerSig[0])) return;
            headerSig[0] = sig.toString();
            for (TextView h : headers) list.removeView(h);
            headers.clear();
            for (int i = 0; i < firsts.size(); i++) {
                TextView hostHeader = look.text(13, look.dim, true);
                String label = labels.get(i);
                boolean partOpen = unfolded.get(i);
                hostHeader.setText(partOpen ? label : context.getString(R.string.ui_part_folded, label, counts.get(i)));
                hostHeader.setPadding(dp(context, 14), dp(context, 6), dp(context, 14), dp(context, 6));
                hostHeader.setGravity(Gravity.CENTER_VERTICAL);
                hostHeader.setMinHeight(dp(context, 44));
                hostHeader.setBackground(look.pressable(Color.TRANSPARENT, dp(context, 16)));
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) hostHeader.setAccessibilityHeading(true);
                setFolded(hostHeader, look, partOpen);
                ChatModels.Session first = firsts.get(i).current[0];
                if (severalHosts && !first.pinned) HostLooks.before(hostHeader, first.host, look.dim, 16);
                hostHeader.setOnClickListener(v -> {
                    if (reorder.isBusy()) return;
                    ChatFolds.setOpen(context, "list:" + label, !partOpen);
                    syncHeadersRef[0].run();
                });
                list.addView(hostHeader, list.indexOfChild(firsts.get(i).swipe), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                headers.add(hostHeader);
            }
        };
        syncHeadersRef[0] = syncHeaders;
        syncHeaders.run();

        // The shelf, below the conversations: folded at first, and remembered. A search shows what matches on it.
        TextView shelfHeader = foldHeader(look);
        shelfHeader.setTag("shelf");
        LinearLayout shelfRows = look.column();
        Map<String, ConversationRow> shelfViews = new LinkedHashMap<>();
        Set<String> opening = new HashSet<>();
        boolean[] shelfOpen = {ChatShelf.isOpen(context)};
        int[] shelfShown = {0};
        Runnable[] syncShelf = {null};
        syncShelf[0] = () -> {
            String query = search.getVisibility() == View.VISIBLE ? search.getText().toString().trim() : "";
            Set<String> hosts = new HashSet<>();
            for (Row row : rows) if (row.entry.isOpen()) hosts.add(String.valueOf(row.current[0].host));
            List<ChatShelf.Item> items = new ArrayList<>();
            Set<String> keys = new HashSet<>();
            for (ChatShelf.Item item : source != null ? source.shelf() : Collections.<ChatShelf.Item>emptyList()) {
                keys.add(item.key());
                hosts.add(String.valueOf(item.host));
                if (query.isEmpty() || item.matches(query)) items.add(item);
            }
            opening.retainAll(keys);
            shelfShown[0] = items.size();
            boolean unfolded = shelfOpen[0] || !query.isEmpty();
            PanelLook.setText(shelfHeader, context.getString(R.string.ui_shelf_title, items.size()));
            shelfHeader.setContentDescription(
                context.getResources().getQuantityString(R.plurals.ui_shelf, items.size(), items.size()));
            setFolded(shelfHeader, look, unfolded);
            PanelLook.show(shelfHeader, !items.isEmpty());
            List<ChatShelf.Item> shown = ChatShelf.shown(items, unfolded);
            PanelLook.show(shelfRows, !shown.isEmpty());
            List<ConversationRow> wanted = new ArrayList<>();
            for (ChatShelf.Item item : shown) {
                ConversationRow view = shelfViews.computeIfAbsent(item.key(),
                    k -> new ConversationRow(context, look, look.panel));
                view.bind(item, hosts.size() > 1 ? item.host : null, opening.contains(item.key()));
                Runnable unshelve = () -> {
                    if (item.moving != null || !opening.add(item.key())) return;
                    syncShelf[0].run();
                    listener.onUnshelve(item, new ResumeCallback() {
                        @Override
                        public void onResumed(@NonNull ChatModels.Session session) {
                            if (sheetOpen[0]) dialog.dismiss();
                        }

                        @Override
                        public void onFailed(@NonNull String message) {
                            opening.remove(item.key());
                            if (sheetOpen[0]) syncShelf[0].run();
                        }
                    });
                };
                view.setOnClickListener(v -> unshelve.run());
                view.setOnLongClickListener(v -> {
                    ChatShelf.itemMenu(v, item, accent, unshelve, () -> listener.onRemoveShelved(item));
                    return true;
                });
                wanted.add(view);
            }
            shelfViews.keySet().retainAll(keys);
            boolean same = shelfRows.getChildCount() == wanted.size();
            for (int i = 0; same && i < wanted.size(); i++) same = shelfRows.getChildAt(i) == wanted.get(i);
            if (same) return;
            shelfRows.removeAllViews();
            for (ConversationRow view : wanted) shelfRows.addView(view);
        };
        shelfHeader.setOnClickListener(v -> {
            shelfOpen[0] = !shelfOpen[0];
            ChatShelf.setOpen(context, shelfOpen[0]);
            syncShelf[0].run();
        });
        syncShelf[0].run();

        // The search hides the rows that do not match; the live updates go on under it
        Runnable applyFilter = () -> {
            String query = search.getVisibility() == View.VISIBLE ? search.getText().toString() : "";
            boolean filtering = !query.trim().isEmpty();
            reorder.setEnabled(!filtering);
            int matching = 0;
            for (Row row : rows) {
                if (!row.entry.isOpen()) continue;
                row.unmatched = filtering && !matches(row.current[0], query);
                if (!row.unmatched) matching++;
            }
            syncShelf[0].run();
            noMatch.setVisibility(filtering && matching == 0 && shelfShown[0] == 0
                && (open[0] > 0 || source != null && !source.shelf().isEmpty()) ? View.VISIBLE : View.GONE);
            syncHeaders.run();
        };
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int c, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                applyFilter.run();
            }
        });
        searchButton.setOnClickListener(v -> {
            boolean show = search.getVisibility() != View.VISIBLE;
            search.setVisibility(show ? View.VISIBLE : View.GONE);
            android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager)
                context.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (show) {
                search.requestFocus();
                search.post(() -> {
                    if (imm != null) imm.showSoftInput(search, 0);
                });
            } else {
                if (imm != null) imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
                search.setText("");
            }
            applyFilter.run();
        });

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
                // Gone from its host: when it comes back it was opened again, here or on another device
                suppressed.removeIf(key -> !now.containsKey(key));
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
                    Row row = findLive(rows, e.getKey());
                    if (row != null && row.view.isLostNews(fresh)) row.view.bind(fresh, null, row.active);
                    if (old != null && rowSame(old, fresh)) continue;
                    if (row != null) {
                        if (!rowSame(row.current[0], fresh)) {
                            row.current[0] = fresh;
                            row.view.bind(fresh, null, row.active);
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
                    Row added = makeRow.make(fresh);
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
                applyFilter.run();
                refreshOpen.run();
                reorder.rowsChanged();
            };
            Runnable unsubscribe = source.subscribe(() -> {
                dirty[0] = true;
                syncShelf[0].run();
                liveApply[0].run();
            });
            unsubscribeLive[0] = unsubscribe;
            reorder.setOnIdle(liveApply[0]);
        }

        list.addView(shelfHeader, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        list.addView(shelfRows);

        if (mergeTermuxSessions && !termuxSessions.isEmpty()) {
            TextView more = foldHeader(look);
            more.setText(context.getResources().getQuantityString(R.plurals.ui_conversations_terminals,
                termuxSessions.size(), termuxSessions.size()));
            LinearLayout terminals = look.column();
            for (TermuxSessionEntry entry : termuxSessions) {
                terminals.addView(terminalRow(context, look, entry, v -> {
                    dialog.dismiss();
                    listener.onSelectTermuxSession(entry.handle);
                }));
            }
            // Without a conversation they are all there is to choose
            boolean[] unfolded = {ChatFolds.isOpen(context, ChatFolds.TERMINALS, sessions.isEmpty())};
            setFolded(more, look, unfolded[0]);
            PanelLook.show(terminals, unfolded[0]);
            more.setOnClickListener(v -> {
                unfolded[0] = !unfolded[0];
                ChatFolds.setOpen(context, ChatFolds.TERMINALS, unfolded[0]);
                setFolded(more, look, unfolded[0]);
                PanelLook.show(terminals, unfolded[0]);
            });
            list.addView(more, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            list.addView(terminals);
        }

        list.addView(noMatch, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(list, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (isSidebar) {
            sheet.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            sheet.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        sheet.addView(bar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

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
     * The sessions in the order of the list: the pinned ones first, then by host (alphabetical, the active host
     * first if there is one), then tmux window index, then pane id. Without an active host the order does not depend on the shown conversation,
     * which is what cycling through the conversations needs.
     */
    @NonNull
    static List<ChatModels.Session> sorted(@NonNull List<ChatModels.Session> rawSessions, @Nullable String activeHost) {
        List<ChatModels.Session> sessions = new ArrayList<>(rawSessions);
        Collections.sort(sessions, Comparator
            .comparing((ChatModels.Session s) -> !s.pinned)
            .thenComparing((ChatModels.Session s) -> {
                String h = s.host != null ? s.host : "";
                if (activeHost != null && activeHost.equals(h)) return "";
                return h;
            })
            .thenComparingInt((ChatModels.Session s) -> s.windowIndex)
            .thenComparing(s -> s.paneId));
        return sessions;
    }

    /** Whether every word of {@code query} is in the title, host, agent, tmux window, folder or last message. */
    static boolean matches(@NonNull ChatModels.Session s, @NonNull String query) {
        String text = (s.displayName() + "\n" + (s.host != null ? s.host : "") + "\n" + s.agentLabel() + "\n"
            + s.windowName + "\n" + s.cwd + "\n" + (s.lastSnippet != null ? s.lastSnippet : ""))
            .toLowerCase(java.util.Locale.ROOT);
        for (String word : query.trim().toLowerCase(java.util.Locale.ROOT).split("\\s+")) {
            if (!text.contains(word)) return false;
        }
        return true;
    }

    /** What a row calls its conversation. */
    @NonNull
    static String rowTitle(@NonNull ChatModels.Session s) {
        return s.displayName();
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

    /** A terminal of the app, one line. */
    private static View terminalRow(@NonNull Context context, @NonNull PanelLook look, @NonNull TermuxSessionEntry entry,
                                    @NonNull View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(look.dp(48));
        row.setPadding(look.dp(20), 0, look.dp(14), 0);
        row.setBackground(look.pressable(Color.TRANSPARENT, look.dp(16)));
        ImageView icon = look.icon(20);
        icon.setImageResource(R.drawable.ui_ic_terminal);
        icon.setImageTintList(ColorStateList.valueOf(look.muted));
        row.addView(icon);
        TextView name = look.text(16, look.muted, false);
        name.setText(entry.title);
        LinearLayout.LayoutParams rest = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        rest.setMarginStart(look.dp(22));
        row.addView(name, rest);
        row.setContentDescription(entry.title);
        row.setOnClickListener(onClick);
        return row;
    }

    /** A line that folds the rows below it (the shelf, the terminals) out and in. */
    private static TextView foldHeader(@NonNull PanelLook look) {
        TextView more = look.text(14, look.muted, false);
        more.setGravity(Gravity.CENTER_VERTICAL);
        more.setMinHeight(look.dp(48));
        more.setPadding(look.dp(14), 0, look.dp(14), 0);
        more.setBackground(look.pressable(Color.TRANSPARENT, look.dp(16)));
        return more;
    }

    private static void setFolded(@NonNull TextView more, @NonNull PanelLook look, boolean open) {
        Drawable arrow = ContextCompat.getDrawable(more.getContext(),
            open ? R.drawable.ui_ic_menu_chevron_down : R.drawable.ui_ic_chevron_end);
        if (arrow == null) return;
        arrow = arrow.mutate();
        arrow.setBounds(0, 0, look.dp(20), look.dp(20));
        arrow.setTint(look.muted);
        more.setCompoundDrawablesRelative(null, null, arrow, null);
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
