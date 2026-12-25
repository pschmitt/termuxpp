package com.termux.app.chat;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.view.animation.AnticipateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.termux.R;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Panels in the Chat View: panes an agent opened next to its own to show something, a log by default. While the conversation has panels, compact chips sit at the right of the composer's status row
 * (see {@link ChatRunRow}): one chip per panel (the kind's icon and, for a log, a status dot; a progress panel
 * shows "3/4" instead of an icon; no names, the content descriptions have them). A tap on a chip opens that
 * panel as a drawer; {@link Layout} says where it sits and where its controls are, {@link ChatPanelPlace} puts it
 * there. A tap on the open panel's chip or tab, or a swipe of the drawer's bar towards the edge it hangs from,
 * closes it; a swipe up on the status row ({@link Pull}) brings a panel out. A long press on any chip arms
 * Close (a second tap kills that panel's pane in tmux, running or not). Only the open drawer holds a stream open (a log, and
 * only while the chat is shown) or fetches content (a diff, image or file, once and again when its source
 * changes); a progress panel is drawn from the session's {@code panels}. Nothing here polls: the lines arrive
 * on the stream and only the changed rows redraw.
 */
final class ChatPanels {
    interface ClientSource {
        @Nullable ChatClient client();
    }

    /** Where the drawer sits and what surrounds it ({@code sessions.chat.panels.layout}). */
    enum Layout {
        /** A bottom sheet over the whole chat: half its height or nearly all of it; the row of tabs is on top. */
        SHEET,
        /** Edge to edge above the input; one row on top has every panel's tab and maximize. */
        TABS,
        /** Edge to edge above the input; a small pill floats over the content. */
        FLOATING,
        /** Edge to edge down to the bottom; the row of tabs is below the content and the input is folded away. */
        READING,
        /** Under the chat's header, which names the panel; the messages and the composer stay below. */
        TOP;

        @NonNull
        static Layout of(@Nullable String value) {
            for (Layout l : values()) if (l.name().equalsIgnoreCase(value)) return l;
            return SHEET;
        }

        /** The panels are tabs in the drawer's own row while it is open. */
        boolean hasTabs() {
            return this == SHEET || this == TABS || this == READING;
        }
    }

    static final long STOP_CONFIRM_MS = 3000;
    /** How long Remove ignores taps after it took Stop's place. */
    static final long END_TURNED_MS = 1000;
    private static final long RECONNECT_MS = 3000;
    private static final int DEFAULT_DRAWER_DP = 250;
    private static final int MIN_DRAWER_DP = 120;
    /** Below this the drawer is hidden (kept open) instead of squeezed: the keyboard left no room. */
    private static final int HIDE_BELOW_DP = 72;
    /** What the overlay needs besides the drawer: header, input row, a few lines of the chat. */
    private static final int RESERVED_DP = 180;
    /** A maximized drawer covers the messages: only the header and the input are left. */
    private static final int MESSAGES_DP = 40;
    /** The status row, which stays only with {@link Layout#TOP}. */
    private static final int STATUS_ROW_DP = 60;
    /** What a folded input gives back. */
    private static final int INPUT_DP = 66;
    /** Released faster than this towards its edge, the drawer closes. */
    private static final int FLING_DP_PER_S = 700;
    private static final long SLIDE_OUT_MS = 300;
    private static final long SLIDE_AWAY_MS = 240;
    /** Quick to start, long to settle. */
    private static final android.view.animation.Interpolator EASE =
        new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f);
    /** The open sheet's share of the chat, and what a full one leaves of it at the top. */
    private static final float SHEET_HALF = 0.55f;
    private static final int SHEET_TOP_DP = 56;
    /** A swipe goes on this long (s) in thought when it lifts: the sheet goes to what is nearest there. */
    private static final float SHEET_COAST_S = 0.2f;
    private static final int AMBER = 0xFFE0A43A;
    private static final int RED = 0xFFE5534B;

    private final Context context;
    private final ClientSource clients;
    private final float density;
    private final boolean dark;
    private final int surface;
    private final int fg;
    private final int muted;
    private final int divider;
    private final int green;
    private final int accent;
    private final SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final LinearLayout chipRow;
    /** Told when the chip row appears or goes (the status row that holds it shows or hides with it). */
    @Nullable private Runnable chipRowListener;
    /** Told after every chip rebuild with the progress panel the status row should show (see {@link #stepPanel}). */
    @Nullable private java.util.function.Consumer<ChatModels.Panel> stepListener;
    private final LinearLayout chips;
    private final Dock dock;

    @NonNull private List<ChatModels.Panel> panels = Collections.emptyList();
    @Nullable private String convKey;
    @Nullable private String dockedId;
    @Nullable private String armedPaneId;
    private boolean hostVisible = true;
    private float chipSp = 13f;
    /** The font and size of the log, diff and file drawers ({@code sessions.chat.panels.*}). */
    @NonNull private Typeface codeFace = Typeface.MONOSPACE;
    private float codeSp = ChatPanelBodies.CODE_SP;
    private int overlayHeightPx;

    @Nullable private ChatPanelContent content;
    @Nullable private ChatClient.PanelSocket socket;
    private int streamGen;
    private int shownCount;
    private boolean following = true;
    private final Runnable reopen = this::openStream;
    /** Counts the content loads of an open diff, image or file, so that a late answer of an old one is dropped. */
    private int contentGen;
    @Nullable private String loadedSrc;
    /** The right side of an open diff or file panel's bar: its counts, its line. */
    @Nullable private CharSequence otherMeta;
    @Nullable private ChatPanelBodies.DiffView diffView;
    @Nullable private ChatPanelBodies.ProgressBody progressBody;
    private static final java.util.concurrent.ExecutorService BUILDER =
        java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "chat-panel-content");
            t.setDaemon(true);
            return t;
        });
    private final Runnable disarmStop = () -> {
        if (armedPaneId == null) return;
        armedPaneId = null;
        rebuildChips();
    };

    ChatPanels(@NonNull Context context, int surface, int fg, int muted, @NonNull ClientSource clients) {
        this(context, surface, fg, muted, 0xFF5E81AC, clients);
    }

    /** {@code accent}: the Chat View's accent, for the open chip and a progress chip's "3/4". */
    ChatPanels(@NonNull Context context, int surface, int fg, int muted, int accent, @NonNull ClientSource clients) {
        this.context = context;
        this.clients = clients;
        this.surface = surface;
        this.fg = fg;
        this.muted = muted;
        this.accent = accent;
        this.dark = ColorUtils.calculateLuminance(surface) < 0.5;
        this.density = context.getResources().getDisplayMetrics().density;
        this.divider = ColorUtils.blendARGB(surface, fg, 0.14f);
        this.green = dark ? 0xFF8FC79A : 0xFF2E7D3A;
        this.prefs = context.getSharedPreferences("chat_panels", Context.MODE_PRIVATE);

        chipRow = new LinearLayout(context);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        chipRow.setPadding(0, 0, 0, 0);
        HorizontalScrollView scroller = new HorizontalScrollView(context);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setOverScrollMode(View.OVER_SCROLL_NEVER);
        chips = new LinearLayout(context);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        scroller.addView(chips, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        chipRow.addView(scroller, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        chipRow.setVisibility(View.GONE);

        dock = new Dock(context);
        dock.setVisibility(View.GONE);
    }

    // ------------------------------------------------------------------ the layout

    @NonNull private Layout layout = Layout.TABS;
    @Nullable private Runnable stateListener;
    @Nullable private Runnable writeAction;
    /** {@link Layout#READING} has folded the input away: the drawer goes down to the bottom edge. */
    private float inputFold;

    @NonNull
    Layout layout() {
        return layout;
    }

    /** Rearranges the drawer; an open panel stays open. */
    void setLayout(@NonNull Layout next) {
        if (next == layout) return;
        layout = next;
        inputFold = 0f;
        dock.stopMotion();
        dock.arrange();
        rebuildChips();
        refreshDock();
        dock.applyHeight();
        stateChanged();
    }

    /** Told when the drawer appears or goes, and when what its header line says changes. */
    void setStateListener(@Nullable Runnable listener) {
        stateListener = listener;
    }

    /** What the message button of {@link Layout#READING} does. */
    void setWriteAction(@Nullable Runnable action) {
        writeAction = action;
    }

    /** {@code fold}: 1 while the input is folded away under the drawer, 0 while it is shown, between on the way. */
    void setInputFold(float fold) {
        if (fold == inputFold) return;
        inputFold = fold;
        dock.foldChanged();
        dock.applyHeight();
    }

    /** How far the drawer is out: 0 closed, 1 open, between while it slides or follows a finger. */
    float openFraction() {
        return isDrawerShown() ? dock.open : 0f;
    }

    /** Slides an open bottom sheet away (Back, a question of the agent behind it); false: there is none. */
    boolean hideSheet() {
        if (layout != Layout.SHEET || !isDrawerShown() || dock.closing) return false;
        close();
        return true;
    }

    /** The drawer slides or a finger holds it. */
    boolean isMoving() {
        return dock.held || dock.motion != null;
    }

    /** The panel a swipe brings out when it did not start on a chip: the last one that was open, else the step's. */
    @Nullable private String lastOpenId;

    @Nullable
    private String panelToPull(float rawX, float rawY) {
        int[] at = new int[2];
        for (int i = 0; i < chips.getChildCount(); i++) {
            View chip = chips.getChildAt(i);
            chip.getLocationOnScreen(at);
            if (rawX >= at[0] && rawX < at[0] + chip.getWidth() && rawY >= at[1] && rawY < at[1] + chip.getHeight()) {
                return (String) chip.getTag();
            }
        }
        if (lastOpenId != null && find(lastOpenId) != null) return lastOpenId;
        ChatModels.Panel step = stepPanel();
        if (step != null) return step.paneId;
        return panels.isEmpty() ? null : panels.get(panels.size() - 1).paneId;
    }

    /**
     * The swipe that brings a panel out: up on the status row, or down on the chat's header with
     * {@link Layout#TOP}. The drawer follows the finger and goes on by itself when it lifts (a short, slow pull
     * goes back). With {@link Layout#TOP} the drawer is at the other end of the screen from the status row: there
     * the swipe up just opens it. Taps, long presses and sideways swipes stay with what is under the finger.
     */
    final class Pull {
        private final boolean up;
        private final int slop = ViewConfiguration.get(context).getScaledTouchSlop();
        private float startX;
        private float startY;
        @Nullable private String paneId;
        private boolean pulling;
        @Nullable private VelocityTracker tracker;

        private Pull(boolean up) {
            this.up = up;
        }

        /** The drawer goes the way the finger does. */
        private boolean follows() {
            return up == (layout != Layout.TOP);
        }

        private float moved(MotionEvent e) {
            return up ? startY - e.getRawY() : e.getRawY() - startY;
        }

        private void begin(MotionEvent e) {
            end();
            startX = e.getRawX();
            startY = e.getRawY();
            boolean free = (dockedId == null || dock.closing) && (up || layout == Layout.TOP);
            paneId = free ? panelToPull(startX, startY) : null;
            if (paneId != null) tracker = VelocityTracker.obtain();
            track(tracker, e);
        }

        private void end() {
            if (tracker != null) tracker.recycle();
            tracker = null;
            pulling = false;
        }

        private boolean claims(MotionEvent e) {
            if (pulling || paneId == null) return pulling;
            float d = moved(e);
            if (d <= slop || d < Math.abs(e.getRawX() - startX) || find(paneId) == null) return false;
            pulling = true;
            // Without the slop: the drawer does not jump by it
            startY += up ? -slop : slop;
            if (follows()) open(paneId, true);
            return true;
        }

        /** Watches a gesture a child got; true takes it away from it. */
        boolean onIntercept(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    begin(e);
                    return false;
                case MotionEvent.ACTION_MOVE:
                    track(tracker, e);
                    return claims(e);
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    end();
                    return false;
                default:
                    return false;
            }
        }

        boolean onTouch(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (tracker == null) begin(e);
                    return paneId != null;
                case MotionEvent.ACTION_MOVE:
                    track(tracker, e);
                    if (claims(e) && follows()) dock.pullTo(moved(e));
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    track(tracker, e);
                    boolean lifted = e.getActionMasked() == MotionEvent.ACTION_UP;
                    if (pulling && follows()) dock.releasePull(moved(e), speed(tracker, up), lifted);
                    else if (pulling && lifted && paneId != null) open(paneId);
                    end();
                    return true;
                default:
                    return true;
            }
        }
    }

    /** The swipe up on the status row ({@code up}), or the one down on the chat's header. */
    @NonNull
    Pull pull(boolean up) {
        return new Pull(up);
    }

    /** Adds the event in screen coordinates: what is under the finger moves with it. */
    private static void track(@Nullable VelocityTracker tracker, MotionEvent e) {
        if (tracker == null) return;
        MotionEvent raw = MotionEvent.obtain(e);
        raw.setLocation(e.getRawX(), e.getRawY());
        tracker.addMovement(raw);
        raw.recycle();
    }

    /** The finger's speed in px/s, up or down. */
    private static float speed(@Nullable VelocityTracker tracker, boolean up) {
        if (tracker == null) return 0f;
        tracker.computeCurrentVelocity(1000);
        return up ? -tracker.getYVelocity() : tracker.getYVelocity();
    }

    private void stateChanged() {
        if (stateListener != null) stateListener.run();
    }

    /** A panel is open and its drawer has room on the screen. */
    boolean isDrawerShown() {
        return dockedId != null && dock.getVisibility() == View.VISIBLE;
    }

    /** The open panel for the chat's header: its dot, name and exit status or counts. */
    @NonNull
    android.text.Spanned headerLine() {
        return dock.headerLine();
    }

    /** Maximize, Stop or Remove, and Hide, which the chat's header shows with {@link Layout#TOP}. */
    @NonNull
    View panelButtons() {
        return dock.buttons;
    }

    /** The strip whose chips are on the screen now: the drawer's tabs or the status row's chips. */
    @NonNull
    private LinearLayout shownStrip() {
        return isDrawerShown() && layout.hasTabs() ? dock.tabs : chips;
    }

    /** Opens the panel {@code by} places after the open one, around the ends. */
    void step(int by) {
        ChatModels.Panel p = dockedId == null ? null : find(dockedId);
        if (p == null || panels.size() < 2) return;
        open(panels.get(Math.floorMod(panels.indexOf(p) + by, panels.size())).paneId);
    }

    // ------------------------------------------------------------------ views for the composer

    /** Called after the chip row's visibility may have changed. */
    void setChipRowListener(@Nullable Runnable listener) {
        chipRowListener = listener;
    }

    /**
     * The compact chip row, for the composer's status row; gone (no space) while the conversation has no panels.
     */
    @NonNull
    View chipRow() {
        return chipRow;
    }

    /** The drawer; gone while no panel is open. {@link ChatPanelPlace} puts it where the layout wants it. */
    @NonNull
    View drawerView() {
        return dock;
    }

    /** The chat font size (sp) for the chips and the drawer's bar. */
    void setTypography(float sizeSp) {
        chipSp = Math.max(11f, Math.min(28f, sizeSp));
        dock.setTextSize(chipSp);
        rebuildChips();
    }

    /** The font and size (sp) of the log, diff and file drawers; an open one is redrawn when they changed. */
    void setCodeFont(@NonNull Typeface face, float sizeSp) {
        if (face.equals(codeFace) && sizeSp == codeSp) return;
        codeFace = face;
        codeSp = sizeSp;
        dock.codeFontChanged();
        if (diffView != null) diffView.setCodeFont(face, sizeSp);
        ChatModels.Panel p = dockedId == null ? null : find(dockedId);
        if (p != null && ChatModels.Panel.FILE.equals(p.kind)) {
            // A file is laid out with its font when it is loaded
            loadedSrc = null;
            refreshDock();
        }
    }

    /**
     * The height of the overlay the composer sits in. The keyboard shrinks it, and the drawer shrinks with it so
     * that the input row stays visible: it is capped at what is left after
     * {@link #RESERVED_DP}; with less than {@link #HIDE_BELOW_DP} left it is hidden (the panel stays open).
     */
    void setOverlayHeightPx(int px) {
        if (px == overlayHeightPx) return;
        overlayHeightPx = px;
        dock.applyHeight();
    }

    // ------------------------------------------------------------------ state

    @Nullable
    String openPaneId() {
        return dockedId;
    }

    boolean isStopArmed() {
        return armedPaneId != null;
    }

    boolean hasStream() {
        return socket != null;
    }

    boolean hasChips() {
        return !panels.isEmpty();
    }

    /** The panels of the shown conversation ({@code key} names it); a change of conversation closes everything. */
    void bind(@NonNull List<ChatModels.Panel> next, @Nullable String key) {
        boolean switched = !Objects.equals(key, convKey);
        if (switched) {
            convKey = key;
            closing.clear();
            disarm();
            undockQuietly();
            panels = Collections.emptyList();
        }
        // Another conversation always redraws: one without panels must clear the last one's chips
        lastBound = new ArrayList<>(next);
        List<ChatModels.Panel> shown = new ArrayList<>(next.size());
        for (ChatModels.Panel p : next) if (!closing.contains(p.paneId)) shown.add(p);
        closing.retainAll(ids(next));
        if (!switched && shown.equals(panels)) return;
        for (ChatModels.Panel p : shown) {
            ChatModels.Panel before = find(p.paneId);
            if (before != null && !isDone(before) && isDone(p)) lastDoneId = p.paneId;
        }
        panels = shown;
        if (dockedId != null && find(dockedId) == null) undockQuietly();
        if (armedPaneId != null && find(armedPaneId) == null) disarm();
        rebuildChips();
        refreshDock();
    }

    /** The chat is shown or hidden: a hidden chat holds no stream. */
    void setHostVisible(boolean visible) {
        if (hostVisible == visible) return;
        hostVisible = visible;
        if (!visible) {
            disarm();
            closeStream();
        } else if (dockedId != null) {
            ChatModels.Panel p = find(dockedId);
            if (p != null && p.isLog()) openStream();
        }
    }

    /** Opens a panel's drawer (another open one closes: one at a time). */
    void open(@NonNull String paneId) {
        open(paneId, false);
    }

    /** {@code pulled}: a finger pulls the drawer out ({@link Pull}); else it slides out by itself. */
    private void open(@NonNull String paneId, boolean pulled) {
        if (find(paneId) == null) return;
        disarm();
        if (paneId.equals(dockedId)) {
            if (!dock.closing) return;
            // It was on its way out: back again
            dock.comeOut(pulled);
            rebuildChips();
            return;
        }
        boolean swap = isDrawerShown();
        closeStream();
        dockedId = paneId;
        lastOpenId = paneId;
        content = new ChatPanelContent();
        shownCount = 0;
        following = true;
        loadedSrc = null;
        otherMeta = null;
        contentGen++;
        dock.reset();
        if (!swap) dock.open = 0f;
        dock.comeOut(pulled);
        if (swap) dock.fadeBodyIn();
        rebuildChips();
        refreshDock();
        stateChanged();
        ChatModels.Panel p = find(paneId);
        if (p != null && p.isLog()) openStream();
    }

    /** Closes the drawer: it slides away; its stream closes with it. */
    void close() {
        if (dockedId == null) return;
        dock.slide(false, 0f);
        rebuildChips();
    }

    /** The chip's tap: opens its panel, closes it when it is the open one; a tap on an armed Stop confirms it. */
    void onChipTapped(@NonNull String paneId) {
        if (paneId.equals(armedPaneId)) {
            disarm();
            closePane(paneId);
            return;
        }
        if (!paneId.equals(dockedId) || dock.closing) open(paneId);
        // The tab of a sheet is its title: a swipe, Back or a tap beside it closes it
        else if (layout != Layout.SHEET) close();
    }

    /**
     * The chip's long press arms Close (any panel, running or not); a second tap within {@link #STOP_CONFIRM_MS}
     * kills the panel's pane in tmux, as the agent's {@code panel close} does.
     */
    boolean onChipLongPressed(@NonNull String paneId) {
        ChatModels.Panel p = find(paneId);
        if (p == null) return false;
        armedPaneId = paneId;
        handler.removeCallbacks(disarmStop);
        handler.postDelayed(disarmStop, STOP_CONFIRM_MS);
        rebuildChips();
        return true;
    }

    private void disarm() {
        if (armedPaneId == null) return;
        armedPaneId = null;
        handler.removeCallbacks(disarmStop);
        rebuildChips();
    }

    /** What Close does for a pane; the default is the daemon's close route, tests replace it. */
    interface CloseAction {
        void close(@NonNull String paneId);
    }

    @Nullable private CloseAction closeAction;

    void setCloseActionForTest(@Nullable CloseAction action) {
        closeAction = action;
    }

    /** The daemon's last pane list, to bring a chip back when its close fails. */
    private List<ChatModels.Panel> lastBound = Collections.emptyList();

    /** A close the daemon refused: the chip comes back. */
    void closeFailed(@NonNull String paneId) {
        if (!closing.remove(paneId)) return;
        bind(lastBound, convKey);
    }

    /** Panes closed from here whose removal the daemon has not reported yet: they stay out of the chips. */
    private final java.util.Set<String> closing = new java.util.HashSet<>();

    @NonNull
    private static java.util.Set<String> ids(@NonNull List<ChatModels.Panel> list) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (ChatModels.Panel p : list) out.add(p.paneId);
        return out;
    }

    /**
     * Closes a panel: the chip pops (a quick swell, then it shrinks and fades) while its width folds so the
     * others slide in, an open drawer drops away with it, and the row folds up after the last chip. The
     * daemon is told at once; the chip stays out of the row until the daemon's pane list drops it too.
     */
    private void closePane(@NonNull String paneId) {
        closing.add(paneId);
        // The open panel's tab goes with the drawer; the status row's chips are not on the screen then
        boolean goesWithDrawer = paneId.equals(dockedId) && isDrawerShown() && layout != Layout.TOP;
        View chip = goesWithDrawer ? null : shownStrip().findViewWithTag(paneId);
        boolean last = panels.size() == 1;
        List<ChatModels.Panel> rest = new ArrayList<>(panels);
        rest.remove(find(paneId));
        panels = rest;
        if (paneId.equals(dockedId)) dock.slide(false, 0f);
        if (chip != null) animateChipOut(chip, last);
        else rebuildChips();
        sendClose(paneId);
    }

    private static final long CLOSE_POP_MS = 220;
    private static final long CLOSE_FOLD_MS = 260;

    private void animateChipOut(@NonNull View chip, boolean last) {
        chip.setPivotX(chip.getWidth() / 2f);
        chip.setPivotY(chip.getHeight() / 2f);
        ObjectAnimator sx = ObjectAnimator.ofFloat(chip, View.SCALE_X, 1f, 1.12f, 0.4f);
        ObjectAnimator sy = ObjectAnimator.ofFloat(chip, View.SCALE_Y, 1f, 1.12f, 0.4f);
        ObjectAnimator fade = ObjectAnimator.ofFloat(chip, View.ALPHA, 1f, 1f, 0f);
        AnimatorSet pop = new AnimatorSet();
        pop.playTogether(sx, sy, fade);
        pop.setDuration(CLOSE_POP_MS);
        pop.setInterpolator(new AnticipateInterpolator(0.6f));
        int from = chip.getWidth();
        ValueAnimator fold = ValueAnimator.ofInt(Math.max(from, 0), 0);
        fold.setDuration(CLOSE_FOLD_MS);
        fold.setStartDelay(CLOSE_POP_MS / 2);
        fold.setInterpolator(new DecelerateInterpolator());
        fold.addUpdateListener(a -> {
            ViewGroup.LayoutParams lp = chip.getLayoutParams();
            if (lp == null) return;
            lp.width = (int) a.getAnimatedValue();
            chip.setLayoutParams(lp);
        });
        AnimatorSet all = new AnimatorSet();
        all.playTogether(pop, fold);
        all.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (last && panels.isEmpty()) foldRowOut();
                else rebuildChips();
            }
        });
        all.start();
    }

    /** After the last chip: the chip area folds in and fades instead of vanishing in one frame. */
    private void foldRowOut() {
        int h = chipRow.getWidth();
        if (h <= 0) {
            rebuildChips();
            return;
        }
        ValueAnimator fold = ValueAnimator.ofInt(h, 0);
        fold.setDuration(CLOSE_FOLD_MS);
        fold.setInterpolator(new DecelerateInterpolator());
        fold.addUpdateListener(a -> {
            ViewGroup.LayoutParams lp = chipRow.getLayoutParams();
            if (lp == null) return;
            lp.width = (int) a.getAnimatedValue();
            chipRow.setAlpha(1f - a.getAnimatedFraction());
            chipRow.setLayoutParams(lp);
        });
        fold.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                ViewGroup.LayoutParams lp = chipRow.getLayoutParams();
                if (lp != null) {
                    lp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                    chipRow.setLayoutParams(lp);
                }
                chipRow.setAlpha(1f);
                rebuildChips();
            }
        });
        fold.start();
    }

    /** What Stop does for a pane; the default is the daemon's stop route, tests replace it. */
    @Nullable private CloseAction stopAction;

    void setStopActionForTest(@Nullable CloseAction action) {
        stopAction = action;
    }

    /** Ctrl-C to the panel's command; its output stays until the panel is removed. */
    private void sendStop(@NonNull String paneId) {
        if (stopAction != null) {
            stopAction.close(paneId);
            return;
        }
        ChatClient c = clients.client();
        if (c == null) return;
        c.stopPanel(paneId, new ChatClient.Callback<Void>() {
            @Override public void onSuccess(Void result) {
                // The stream reports the end
            }

            @Override public void onError(@NonNull String message) {
                Toast.makeText(context, "Stop failed: " + message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void sendClose(@NonNull String paneId) {
        if (closeAction != null) {
            closeAction.close(paneId);
            return;
        }
        ChatClient c = clients.client();
        if (c == null) return;
        c.closePanel(paneId, new ChatClient.Callback<Void>() {
            @Override public void onSuccess(Void result) {
                // The pane list drops it with the next sessions update
            }

            @Override public void onError(@NonNull String message) {
                Toast.makeText(context, "Close failed: " + message, Toast.LENGTH_SHORT).show();
                closeFailed(paneId);
            }
        });
    }

    // ------------------------------------------------------------------ stream

    private void openStream() {
        handler.removeCallbacks(reopen);
        String id = dockedId;
        ChatClient c = clients.client();
        ChatModels.Panel docked = id == null ? null : find(id);
        if (id == null || c == null || !hostVisible || socket != null || docked == null || !docked.isLog()) return;
        int gen = ++streamGen;
        socket = c.openPanelStream(id, new ChatClient.PanelListener() {
            @Override public void onMessage(@NonNull String json) {
                if (gen == streamGen) onStreamMessage(json);
            }

            @Override public void onClosed(@NonNull String reason) {
                if (gen != streamGen) return;
                socket = null;
                // The pane going away removes the panel; a dropped connection is tried again
                if (dockedId != null && hostVisible) handler.postDelayed(reopen, RECONNECT_MS);
            }
        });
    }

    private void closeStream() {
        handler.removeCallbacks(reopen);
        streamGen++;
        ChatClient.PanelSocket s = socket;
        socket = null;
        if (s != null) s.close();
    }

    /** Applies one frame of the stream to the docked panel. */
    void onStreamMessage(@NonNull String json) {
        ChatPanelContent c = content;
        if (c == null || dockedId == null) return;
        ChatPanelContent.Change change = c.apply(json);
        if (change == null) return;
        dock.apply(c, change);
        if (change.all || change.status) refreshDock();
    }

    private void undockQuietly() {
        closeStream();
        contentGen++;
        loadedSrc = null;
        otherMeta = null;
        dockedId = null;
        content = null;
        shownCount = 0;
        dock.settleClosed();
        dock.setMaximized(false);
        dock.setVisibility(View.GONE);
        dock.reset();
        dock.bindEnd(false);
        dock.showLog();
        stateChanged();
    }

    // ------------------------------------------------------------------ the chips

    @Nullable
    private ChatModels.Panel find(@NonNull String paneId) {
        for (ChatModels.Panel p : panels) if (p.paneId.equals(paneId)) return p;
        return null;
    }

    private void rebuildChips() {
        chips.removeAllViews();
        for (ChatModels.Panel p : panels) chips.addView(chip(p, false));
        dock.rebuildTabs();
        int vis = panels.isEmpty() ? View.GONE : View.VISIBLE;
        if (chipRow.getVisibility() != vis) {
            chipRow.setVisibility(vis);
            if (chipRowListener != null) chipRowListener.run();
        }
        if (stepListener != null) stepListener.accept(stepPanel());
        if (doneListener != null) doneListener.accept(donePanel());
    }

    /** Told after every chip rebuild with the finished panel the status row should name (see {@link #donePanel}). */
    @Nullable private java.util.function.Consumer<ChatModels.Panel> doneListener;

    void setDoneListener(@Nullable java.util.function.Consumer<ChatModels.Panel> listener) {
        doneListener = listener;
        if (listener != null) listener.accept(donePanel());
    }

    /** The panel that was last seen to finish. */
    @Nullable private String lastDoneId;

    /** The finished log or progress panel the status row names: the last one to finish, else the last in the row. */
    @Nullable
    ChatModels.Panel donePanel() {
        ChatModels.Panel last = lastDoneId == null ? null : find(lastDoneId);
        if (last != null && isDone(last)) return last;
        for (int i = panels.size() - 1; i >= 0; i--) if (isDone(panels.get(i))) return panels.get(i);
        return null;
    }

    private static boolean isDone(@NonNull ChatModels.Panel p) {
        if (p.isLog()) return !p.running;
        return ChatModels.Panel.PROGRESS.equals(p.kind) && p.progress != null && p.progress.current < 0
            && !p.progress.steps.isEmpty() && p.progress.finishedCount() == p.progress.steps.size();
    }

    static boolean isFailed(@NonNull ChatModels.Panel p) {
        return p.isLog() && p.exitStatus != null && p.exitStatus != 0;
    }

    /** {@code deploy done}, {@code nix flake check failed (exit 1)}: how a finished panel ended. */
    @NonNull
    static String doneText(@NonNull ChatModels.Panel p) {
        if (isFailed(p)) return p.title + " failed (exit " + p.exitStatus + ")";
        return p.title + (p.isLog() && p.exitStatus == null ? " ended" : " done");
    }

    /** Whether a long press armed closing the panel {@code paneId}. */
    boolean isArmed(@Nullable String paneId) {
        return paneId != null && paneId.equals(armedPaneId);
    }

    /** Called with {@link #stepPanel} whenever the panels change; the status row shows its current step. */
    void setStepListener(@Nullable java.util.function.Consumer<ChatModels.Panel> listener) {
        stepListener = listener;
        if (listener != null) listener.accept(stepPanel());
    }

    /**
     * The progress panel whose current step the status row shows: of the progress panels with a running step,
     * the one whose step started last (the later panel on a tie); null with none.
     */
    @Nullable
    ChatModels.Panel stepPanel() {
        ChatModels.Panel best = null;
        long bestStart = -1;
        for (ChatModels.Panel p : panels) {
            if (!ChatModels.Panel.PROGRESS.equals(p.kind) || p.progress == null) continue;
            if (p.progress.current < 0 || p.progress.current >= p.progress.steps.size()) continue;
            long started = p.progress.steps.get(p.progress.current).startedAt;
            if (started >= bestStart) {
                best = p;
                bestStart = started;
            }
        }
        return best;
    }

    /**
     * One compact chip: a 32dp rounded pill inside a 44dp touch target, with no name (the content description
     * has it). Shows the kind's icon (a progress panel its "3/4" in the accent colour) and, for a log, the status
     * dot; the open one is tonal accent, the armed one a red close icon. {@code flat}: a tab in the drawer's row,
     * without the fill.
     */
    @NonNull
    private View chip(@NonNull ChatModels.Panel p, boolean flat) {
        // The status row's chip lets go as soon as the drawer starts to close
        boolean open = p.paneId.equals(dockedId) && (flat || !dock.closing);
        boolean armed = p.paneId.equals(armedPaneId);
        boolean progress = ChatModels.Panel.PROGRESS.equals(p.kind);
        int fill = armed ? (dark ? 0xFF3A1C22 : 0xFFFBE4E4)
            : open ? ColorUtils.blendARGB(surface, accent, dark ? 0.32f : 0.20f)
            : flat ? Color.TRANSPARENT : ColorUtils.blendARGB(surface, fg, dark ? 0.16f : 0.10f);
        int ink = armed ? (dark ? 0xFFFF8A8A : 0xFFB3261E) : fg;

        FrameLayout wrap = chipTarget(p, open, armed);
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setGravity(Gravity.CENTER_VERTICAL);
        body.setPadding(dp(9), 0, dp(9), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(fill);
        body.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 60)), bg,
            null));
        body.setDuplicateParentStateEnabled(false);

        if (armed) {
            ImageView stopIcon = new ImageView(context);
            stopIcon.setImageResource(R.drawable.ui_ic_delete);
            stopIcon.setImageTintList(ColorStateList.valueOf(ink));
            body.addView(stopIcon, new LinearLayout.LayoutParams(dp(16), dp(16)));
        } else if (progress) {
            TextView count = new TextView(context);
            count.setText(p.progress == null ? "\u2026"
                : p.progress.finishedCount() + "/" + p.progress.steps.size());
            count.setTextColor(accent);
            count.setTextSize(TypedValue.COMPLEX_UNIT_SP, chipSp);
            count.setTypeface(Typeface.DEFAULT_BOLD);
            count.setSingleLine(true);
            body.addView(count);
        } else {
            ImageView icon = new ImageView(context);
            icon.setImageResource(iconFor(p.kind));
            icon.setImageTintList(ColorStateList.valueOf(ink));
            icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            body.addView(icon, new LinearLayout.LayoutParams(dp(16), dp(16)));
        }
        if (p.isLog() && !armed) {
            StatusDot dot = new StatusDot(context, fill, 0);
            dot.setStatus(p.running, p.exitStatus);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(8), dp(8));
            dlp.setMarginStart(dp(5));
            body.addView(dot, dlp);
        }
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL);
        blp.topMargin = dp(6);
        blp.bottomMargin = dp(6);
        wrap.addView(body, blp);
        // Icon-only chips still have a 44dp touch target
        wrap.setMinimumWidth(dp(44));
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        wlp.setMarginEnd(dp(2));
        wrap.setLayoutParams(wlp);
        return wrap;
    }

    /** What every chip and tab is: the panel's tap target. */
    @NonNull
    private FrameLayout chipTarget(@NonNull ChatModels.Panel p, boolean open, boolean armed) {
        FrameLayout wrap = new FrameLayout(context);
        wrap.setTag(p.paneId);
        wrap.setClickable(true);
        wrap.setFocusable(true);
        wrap.setSelected(open);
        wrap.setContentDescription(armed ? "Remove panel " + p.title + ", tap again to confirm" : describe(p));
        wrap.setOnClickListener(v -> onChipTapped(p.paneId));
        wrap.setOnLongClickListener(v -> onChipLongPressed(p.paneId));
        return wrap;
    }

    private static int iconFor(@NonNull String kind) {
        switch (kind) {
            case ChatModels.Panel.DIFF: return R.drawable.ui_ic_panel_diff;
            case ChatModels.Panel.IMAGE: return R.drawable.ui_ic_photo_library;
            case ChatModels.Panel.FILE: return R.drawable.ui_ic_article;
            default: return R.drawable.ui_ic_menu_terminal;
        }
    }

    /** "Panel gradle tests, running", "Progress Deploy, step 3 of 4": what a screen reader says. */
    @NonNull
    static String describe(@NonNull ChatModels.Panel p) {
        if (ChatModels.Panel.PROGRESS.equals(p.kind)) {
            return "Progress " + p.title + (p.progress == null ? ""
                : ", step " + p.progress.finishedCount() + " of " + p.progress.steps.size());
        }
        return "Panel " + p.title + ", " + (p.isLog() ? statusWord(p.running, p.exitStatus) : p.kind);
    }

    private static String statusWord(boolean running, @Nullable Integer exit) {
        return running ? "running" : exit == null ? "ended" : "exit " + exit;
    }

    // ------------------------------------------------------------------ the dock

    private void refreshDock() {
        String id = dockedId;
        ChatModels.Panel p = id == null ? null : find(id);
        if (p == null) return;
        if (!p.isLog()) {
            refreshOtherDock(p);
            return;
        }
        dock.showLog();
        ChatPanelContent c = content;
        boolean running = c != null && c.hasSnapshot() ? c.isRunning() : p.running;
        Integer exit = c != null && c.hasSnapshot() ? c.exitStatus() : p.exitStatus;
        dock.bindTitle(p.title, running, exit);
    }

    /** The dock of a diff, image, file or progress panel; a changed source is fetched again. */
    private void refreshOtherDock(@NonNull ChatModels.Panel p) {
        dock.bindOtherTitle(p.title, otherMeta);
        if (ChatModels.Panel.PROGRESS.equals(p.kind)) {
            ChatPanelBodies.ProgressBody body = progressBody();
            body.bind(p.progress, System.currentTimeMillis() / 1000);
            dock.setBody(body);
            dock.bindOtherTitle(p.title, p.progress == null ? null
                : p.progress.finishedCount() + "/" + p.progress.steps.size());
            return;
        }
        if (Objects.equals(loadedSrc, p.src) && loadedSrc != null) return;
        loadedSrc = p.src;
        loadContent(p);
    }

    @NonNull
    private ChatPanelBodies.ProgressBody progressBody() {
        if (progressBody == null) {
            progressBody = new ChatPanelBodies.ProgressBody(context, dark, fg, muted, AMBER, green);
        }
        return progressBody;
    }

    private void showMessage(@NonNull String text, boolean error) {
        TextView t = new TextView(context);
        t.setText(text);
        t.setTextColor(error ? RED : muted);
        t.setTextSize(13.5f);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(24), dp(24), dp(24), dp(24));
        dock.setBody(t);
    }

    private void loadContent(@NonNull ChatModels.Panel p) {
        ChatClient c = clients.client();
        if (c == null) return;
        int gen = ++contentGen;
        showMessage("Loading\u2026", false);
        c.fetchPanelContent(p.paneId, dark ? "dark" : "light", new ChatClient.Callback<ChatClient.FilePreview>() {
            @Override public void onSuccess(ChatClient.FilePreview preview) {
                if (gen == contentGen && p.paneId.equals(dockedId)) showContent(p, preview, gen);
            }

            @Override public void onError(@NonNull String message) {
                if (gen != contentGen || !p.paneId.equals(dockedId)) return;
                loadedSrc = null;
                showMessage("Could not load: " + message, true);
            }
        });
    }

    private void showContent(@NonNull ChatModels.Panel p, @NonNull ChatClient.FilePreview preview, int gen) {
        switch (p.kind) {
            case ChatModels.Panel.DIFF:
                showDiff(preview);
                break;
            case ChatModels.Panel.IMAGE:
                showImage(p, preview, gen);
                break;
            default:
                showFile(p, preview, gen);
                break;
        }
    }

    private void showDiff(@NonNull ChatClient.FilePreview preview) {
        ChatDiff d = ChatDiff.parse(preview.content == null ? "" : preview.content);
        if (diffView == null) {
            diffView = new ChatPanelBodies.DiffView(context, dark, dock.codeBackground(), fg, muted);
            diffView.setCodeFont(codeFace, codeSp);
        }
        diffView.setDiff(d);
        dock.setBody(diffView);
        ChatModels.Panel p = dockedId == null ? null : find(dockedId);
        otherMeta = d.files == 0 ? "no changes" : ChatPanelBodies.diffCounts(d.adds, d.dels, dark);
        dock.bindOtherTitle(p == null ? "git diff" : p.title, otherMeta);
    }

    private void showImage(@NonNull ChatModels.Panel p, @NonNull ChatClient.FilePreview preview, int gen) {
        ChatClient c = clients.client();
        if (preview.imageUrl == null || c == null) {
            showMessage("Not an image: " + preview.mimeType, true);
            return;
        }
        c.downloadBytes(preview.imageUrl, new ChatClient.Callback<byte[]>() {
            @Override public void onSuccess(byte[] bytes) {
                BUILDER.execute(() -> {
                    android.graphics.Bitmap bmp = decode(bytes);
                    handler.post(() -> {
                        if (gen != contentGen || !p.paneId.equals(dockedId)) return;
                        if (bmp == null) {
                            showMessage("Could not decode the image", true);
                            return;
                        }
                        ZoomImageView zoom = new ZoomImageView(context);
                        zoom.setImageBitmap(bmp);
                        dock.setBody(zoom);
                    });
                });
            }

            @Override public void onError(@NonNull String message) {
                if (gen == contentGen) showMessage("Could not load the image: " + message, true);
            }
        });
    }

    /** The image, decoded no larger than about 2048 px a side. */
    @Nullable
    private static android.graphics.Bitmap decode(@NonNull byte[] bytes) {
        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        int sample = 1;
        while (o.outWidth / sample > 2048 || o.outHeight / sample > 2048) sample *= 2;
        o = new android.graphics.BitmapFactory.Options();
        o.inSampleSize = sample;
        return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
    }

    private void showFile(@NonNull ChatModels.Panel p, @NonNull ChatClient.FilePreview preview, int gen) {
        if (!preview.isText || preview.content == null) {
            showMessage("Not a text file (" + preview.mimeType + ")", true);
            return;
        }
        int[] target = ChatCode.parseTarget(p.src == null ? "" : p.src);
        ChatCode.Highlight hl = preview.highlight;
        int codeFg = hl != null ? hl.foreground : fg;
        int codeBg = hl != null ? hl.background : surface;
        ChatCodeView codeView = new ChatCodeView(context);
        codeView.setCodeFont(codeFace, codeSp);
        androidx.core.text.PrecomputedTextCompat.Params params = codeView.textParams();
        BUILDER.execute(() -> {
            ChatCode.Built built = ChatCode.build(preview.content, hl);
            built.precompute(params);
            handler.post(() -> {
                if (gen != contentGen || !p.paneId.equals(dockedId)) return;
                codeView.setCode(built, codeFg, codeBg, TARGET_TINT, target[0], target[1]);
                dock.setBody(codeView);
                otherMeta = target[0] > 0 ? "line " + target[0] : null;
                dock.bindOtherTitle(p.title, otherMeta);
            });
        });
    }

    private static final int TARGET_TINT = 0x557AA2F7;

    /**
     * The drawer: the body and, depending on the {@link Layout}, a row of tabs above or below it, a pill over it or
     * only a grip under it. Whatever carries the controls also takes the drags ({@link Drag}).
     */
    private final class Dock extends FrameLayout {
        private final LinearLayout column;
        private final View edge;
        /** The row or the pill: tabs or the title, the exit status, maximize, the message button. */
        private final DragBar bar;
        private final HorizontalScrollView tabScroller;
        private final LinearLayout tabs;
        /** The open panel's dot and name; inside its tab or, in the pill, directly in the bar. */
        private final LinearLayout titleBox;
        private final StatusDot dot;
        private final TextView title;
        private final TextView exit;
        /** {@link #maximize}, {@link #end} and Hide: they go together, also into the chat's header. */
        private final LinearLayout buttons;
        private final ImageView maximize;
        private final ImageView hide;
        /** Ends something: Stop while the log's command runs, else Remove. */
        private final LinearLayout end;
        private final ImageView endIcon;
        private final TextView endAsk;
        private final ImageView write;
        private final FrameLayout topGrip;
        private final FrameLayout bottomGrip;
        private final SidewaysList list;
        private final RevealHost bodyHost;
        private final FrameLayout bodyContent;
        private final int codeBg;
        @Nullable private View body;
        private final LineAdapter adapter = new LineAdapter();

        Dock(Context c) {
            super(c);
            codeBg = ColorUtils.blendARGB(surface, Color.BLACK, dark ? 0.25f : 0.03f);
            setClickable(true);

            column = new LinearLayout(c);
            column.setOrientation(LinearLayout.VERTICAL);
            addView(column, new LayoutParams(-1, -1, Gravity.TOP));
            edge = new View(c);
            edge.setBackgroundColor(divider);

            tabs = new LinearLayout(c);
            tabs.setGravity(Gravity.CENTER_VERTICAL);
            tabScroller = new HorizontalScrollView(c);
            tabScroller.setHorizontalScrollBarEnabled(false);
            tabScroller.setOverScrollMode(OVER_SCROLL_NEVER);
            tabScroller.addView(tabs, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));

            tabScroller.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> showOpenTab());

            titleBox = new LinearLayout(c);
            titleBox.setGravity(Gravity.CENTER_VERTICAL);
            dot = new StatusDot(c, codeBg, 0);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(9), dp(9));
            dlp.setMarginEnd(dp(8));
            titleBox.addView(dot, dlp);
            title = new TextView(c);
            title.setTextColor(fg);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, chipSp);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            title.setMaxWidth(dp(180));
            titleBox.addView(title);

            exit = new TextView(c);
            exit.setTextSize(TypedValue.COMPLEX_UNIT_SP, chipSp);
            exit.setTypeface(Typeface.DEFAULT_BOLD);
            exit.setSingleLine(true);
            exit.setVisibility(GONE);
            maximize = barButton();
            maximize.setOnClickListener(v -> {
                int from = getHeight();
                setMaximized(!maximized);
                growFrom(from);
            });
            end = new LinearLayout(c);
            end.setGravity(Gravity.CENTER);
            end.setMinimumWidth(dp(44));
            end.setClickable(true);
            end.setFocusable(true);
            endIcon = new ImageView(c);
            endIcon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            end.addView(endIcon, new LinearLayout.LayoutParams(dp(18), dp(18)));
            endAsk = new TextView(c);
            endAsk.setText("Stop it?");
            endAsk.setTextColor(RED);
            endAsk.setTextSize(TypedValue.COMPLEX_UNIT_SP, chipSp);
            endAsk.setTypeface(Typeface.DEFAULT_BOLD);
            endAsk.setSingleLine(true);
            endAsk.setPadding(dp(6), 0, 0, 0);
            end.addView(endAsk);
            end.setOnClickListener(v -> onEnd());
            hide = barButton();
            hide.setImageResource(R.drawable.ui_ic_close);
            hide.setContentDescription("Hide the panel");
            hide.setOnClickListener(v -> ChatPanels.this.close());
            buttons = new LinearLayout(c);
            buttons.setGravity(Gravity.CENTER_VERTICAL);
            buttons.addView(maximize, new LinearLayout.LayoutParams(dp(44), dp(44)));
            buttons.addView(end, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
            buttons.addView(hide, new LinearLayout.LayoutParams(dp(44), dp(44)));
            showEnd();
            write = barButton();
            write.setImageResource(R.drawable.ui_ic_chat);
            write.setImageTintList(ColorStateList.valueOf(accent));
            write.setContentDescription("Write a message");
            write.setOnClickListener(v -> {
                if (writeAction != null) writeAction.run();
            });
            bar = new DragBar(c);
            topGrip = grip(Gravity.CENTER);
            bottomGrip = grip(Gravity.CENTER);

            list = new SidewaysList(c);
            list.setAdapter(adapter);
            list.setHasFixedSize(false);
            list.addOnScrollListener(new RecyclerView.OnScrollListener() {
                @Override public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                    // Only the user's own scrolling changes whether new lines pull the view down
                    if (dy != 0 && rv.getScrollState() != RecyclerView.SCROLL_STATE_IDLE) following = !rv.canScrollVertically(1);
                }
            });
            bodyHost = new RevealHost(c);
            bodyContent = bodyHost.content();
            bodyContent.addView(list, new FrameLayout.LayoutParams(-1, -1));
            // The swipes and the hidden Remove panel are also actions for screen readers
            ViewCompat.addAccessibilityAction(this, "Remove panel", (v, args) -> {
                if (dockedId == null) return false;
                closeFromReveal();
                return true;
            });
            ViewCompat.addAccessibilityAction(this, "Hide the panel", (v, args) -> {
                if (dockedId == null) return false;
                ChatPanels.this.close();
                return true;
            });
            ViewCompat.addAccessibilityAction(this, "Change the panel's height", (v, args) -> {
                if (dockedId == null) return false;
                maximize.performClick();
                return true;
            });
            ViewCompat.addAccessibilityAction(this, "Next panel", (v, args) -> {
                if (panels.size() < 2) return false;
                step(1);
                return true;
            });
            setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.round(userDp * density)));
            arrange();
            setMaximized(false);
        }

        /** The open panel's command runs, so {@link #end} is Stop. */
        private boolean endStops;
        private boolean endArmed;
        @Nullable private String endPane;
        private final Runnable disarmEnd = () -> endArmed(false);
        private final Runnable enableEnd = this::enableEnd;

        private void enableEnd() {
            end.setEnabled(true);
        }

        /** {@code running}: the open panel is a log whose command runs. */
        void bindEnd(boolean running) {
            boolean same = Objects.equals(endPane, dockedId);
            if (same && running == endStops) return;
            // Stop has become Remove in the same place: a tap meant for Stop must not throw the output away
            boolean turned = same && dockedId != null && endStops;
            endPane = dockedId;
            endStops = running;
            handler.removeCallbacks(enableEnd);
            end.setEnabled(!turned);
            if (turned) handler.postDelayed(enableEnd, END_TURNED_MS);
            endArmed(false);
        }

        private void endArmed(boolean armed) {
            handler.removeCallbacks(disarmEnd);
            endArmed = armed;
            if (armed) handler.postDelayed(disarmEnd, STOP_CONFIRM_MS);
            showEnd();
        }

        private void showEnd() {
            endIcon.setImageResource(endStops ? R.drawable.ui_ic_stop : R.drawable.ui_ic_delete);
            endIcon.setImageTintList(ColorStateList.valueOf(endStops ? RED : muted));
            endAsk.setVisibility(endArmed ? VISIBLE : GONE);
            GradientDrawable pill = new GradientDrawable();
            pill.setCornerRadius(dp(16));
            pill.setColor(endArmed ? ColorUtils.setAlphaComponent(RED, dark ? 56 : 40) : Color.TRANSPARENT);
            // As tall as a chip in the 44dp target
            end.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 60)),
                new android.graphics.drawable.InsetDrawable(pill, 0, dp(6), 0, dp(6)), new GradientDrawable()));
            // After the background, whose insets become the padding
            end.setPadding(endArmed ? dp(10) : dp(4), 0, endArmed ? dp(10) : dp(4), 0);
            end.setContentDescription(!endStops ? "Remove the panel"
                : endArmed ? "Stop the command, tap again to confirm" : "Stop the command");
        }

        private void onEnd() {
            String id = dockedId;
            if (id == null || closing) return;
            if (!endStops) {
                closeFromReveal();
            } else if (!endArmed) {
                endArmed(true);
            } else {
                endArmed(false);
                sendStop(id);
            }
        }

        private ImageView barButton() {
            ImageView b = new ImageView(getContext());
            b.setImageTintList(ColorStateList.valueOf(muted));
            b.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            b.setPadding(dp(13), dp(13), dp(13), dp(13));
            b.setClickable(true);
            b.setFocusable(true);
            b.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 60)),
                null, new GradientDrawable()));
            return b;
        }

        private FrameLayout grip(int gravity) {
            FrameLayout handle = new FrameLayout(getContext());
            handle.setContentDescription("Resize the panel");
            View line = new View(getContext());
            GradientDrawable shape = new GradientDrawable();
            shape.setCornerRadius(dp(2));
            shape.setColor(ColorUtils.blendARGB(codeBg, fg, 0.35f));
            line.setBackground(shape);
            handle.addView(line, new LayoutParams(dp(40), dp(4), gravity));
            Drag drag = new Drag(true, false);
            handle.setOnTouchListener((v, e) -> drag.onTouch(v, e));
            return handle;
        }

        /** Puts the parts where the {@link #layout} has them. */
        void arrange() {
            column.removeAllViews();
            removeView(bar);
            removeView(topGrip);
            removeView(edge);
            detach(titleBox);
            tabs.removeAllViews();
            bar.removeAllViews();
            detach(buttons);
            // The pill has to leave room for its buttons
            title.setMaxWidth(dp(layout == Layout.FLOATING ? 110 : 180));
            bar.setAlpha(1f);
            // Partly out, the drawer shows the end it leads with: its top, or its bottom when it comes from the header
            ((LayoutParams) column.getLayoutParams()).gravity = layout == Layout.TOP ? Gravity.BOTTOM : Gravity.TOP;
            boolean floating = layout == Layout.FLOATING;
            boolean sheet = layout == Layout.SHEET;
            // A sheet is pulled up for its full height and swiped away
            maximize.setVisibility(sheet ? GONE : VISIBLE);
            hide.setVisibility(sheet ? GONE : VISIBLE);
            bar.drag = new Drag(layout != Layout.READING, floating);

            GradientDrawable shape = new GradientDrawable();
            shape.setColor(codeBg);
            if (layout == Layout.TOP) {
                float r = dp(18);
                shape.setCornerRadii(new float[] {0, 0, 0, 0, r, r, r, r});
            } else if (sheet) {
                float r = dp(28);
                shape.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
                // The header is lighter than the code below it, or in the dark the sheet would not stand out
                shape.setColor(ColorUtils.blendARGB(surface, fg, dark ? 0.08f : 0f));
                shape.setStroke(Math.max(1, dp(1)), divider);
            } else {
                addView(edge, new LayoutParams(-1, Math.max(1, dp(1)), Gravity.TOP));
            }
            setBackground(shape);
            bodyHost.setBackgroundColor(sheet ? codeBg : Color.TRANSPARENT);
            bodyHost.setPadding(0, 0, 0, sheet ? dp(14) : 0);

            LinearLayout.LayoutParams rest = new LinearLayout.LayoutParams(-1, 0, 1f);
            LinearLayout.LayoutParams row = new LinearLayout.LayoutParams(-1, dp(44));
            if (layout == Layout.TOP) {
                column.addView(bodyHost, rest);
                column.addView(bottomGrip, new LinearLayout.LayoutParams(-1, dp(22)));
            } else {
                if (floating) {
                    bar.addView(titleBox);
                    GradientDrawable pill = new GradientDrawable();
                    pill.setCornerRadius(dp(22));
                    pill.setColor(ColorUtils.setAlphaComponent(ColorUtils.blendARGB(codeBg, fg, 0.18f), 0xEE));
                    bar.setBackground(pill);
                    bar.setPadding(dp(14), 0, 0, 0);
                } else {
                    bar.addView(tabScroller, new LinearLayout.LayoutParams(0, dp(44), 1f));
                    bar.setBackground(null);
                    bar.setPadding(dp(sheet ? 10 : 4), 0, sheet ? dp(10) : 0, 0);
                }
                LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
                elp.setMarginStart(dp(8));
                bar.addView(exit, elp);
                bar.addView(buttons, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
                if (sheet) column.addView(topGrip, new LinearLayout.LayoutParams(-1, dp(24)));
                if (sheet || layout == Layout.TABS) column.addView(bar, row);
                column.addView(bodyHost, rest);
                if (layout == Layout.READING) {
                    bar.addView(write, new LinearLayout.LayoutParams(dp(48), dp(44)));
                    column.addView(bar, row);
                    addView(topGrip, new LayoutParams(dp(96), dp(14), Gravity.TOP | Gravity.CENTER_HORIZONTAL));
                }
                if (floating) {
                    LayoutParams plp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44),
                        Gravity.TOP | Gravity.END);
                    plp.topMargin = dp(8);
                    plp.setMarginEnd(dp(8));
                    addView(bar, plp);
                }
            }
            foldChanged();
        }

        /** Folded, the row of tabs is the last thing on the screen: it keeps the input's distance to the edge. */
        void foldChanged() {
            // Reading: the grip has a strip of its own above the first line
            int bottom = layout == Layout.TOP ? 0 : layout == Layout.READING ? Math.round(dp(14) * inputFold)
                : layout == Layout.SHEET ? 0 : dp(6);
            column.setPadding(0, layout == Layout.READING ? dp(10) : 0, 0, bottom);
        }

        private void detach(@NonNull View v) {
            if (v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
        }

        /** The open panel whose tab the row was last scrolled to. */
        @Nullable private String shownTab;

        /**
         * After each layout of the row: scrolls a newly opened panel's tab into view, once; later the user's
         * scrolling stays.
         */
        private void showOpenTab() {
            if (Objects.equals(dockedId, shownTab)) return;
            View tab = dockedId == null ? null : tabs.findViewWithTag(dockedId);
            int width = tabScroller.getWidth();
            if (dockedId != null && (tab == null || width == 0)) return;
            shownTab = dockedId;
            if (tab == null) return;
            int left = tabScroller.getScrollX();
            if (tab.getRight() > left + width) tabScroller.scrollTo(Math.min(tab.getLeft(), tab.getRight() - width), 0);
            else if (tab.getLeft() < left) tabScroller.scrollTo(tab.getLeft(), 0);
        }

        /** The row's tabs: the open panel with its name, the others as in the status row. */
        void rebuildTabs() {
            if (!layout.hasTabs()) return;
            detach(titleBox);
            tabs.removeAllViews();
            if (dockedId == null) {
                shownTab = null;
                return;
            }
            for (ChatModels.Panel p : panels) {
                if (!p.paneId.equals(dockedId) || p.paneId.equals(armedPaneId)) {
                    tabs.addView(chip(p, true));
                    continue;
                }
                FrameLayout tab = chipTarget(p, true, false);
                tab.setPadding(dp(8), 0, dp(8), 0);
                tab.addView(titleBox, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
                tab.setMinimumWidth(dp(44));
                tabs.addView(tab, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
            }
        }

        @NonNull
        android.text.Spanned headerLine() {
            android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder();
            if (dot.getVisibility() == VISIBLE) {
                b.append("\u25CF ");
                b.setSpan(new android.text.style.ForegroundColorSpan(dot.color()), 0, 1,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            b.append(title.getText());
            if (exit.getVisibility() == VISIBLE) b.append("  ").append(exit.getText());
            return b;
        }

        /** The pill steps back while a finger moves the content under it. */
        void dimPill(boolean dim) {
            if (layout != Layout.FLOATING) return;
            bar.animate().alpha(dim ? 0.2f : 1f).setDuration(120).start();
        }

        /**
         * Drags on the drawer's bar or grip. Along the way to its edge and back they resize it, the free edge
         * following the finger (not for the bar of {@link Layout#READING}, which is at the fixed edge); a swipe
         * towards the edge, or a drag well below the smallest height, closes it. {@code sideways}: a sideways swipe
         * goes to the next or previous panel.
         */
        private final class Drag {
            private final boolean resizes;
            private final boolean sideways;
            private final int slop = ViewConfiguration.get(context).getScaledTouchSlop();
            private float startX;
            private float startY;
            private int startH;
            private float startDp;
            /** 0: not decided, 1: towards or away from the edge, 2: sideways. */
            private int axis;
            @Nullable private VelocityTracker tracker;

            Drag(boolean resizes, boolean sideways) {
                this.resizes = resizes;
                this.sideways = sideways;
            }

            private void begin(MotionEvent e) {
                startX = e.getRawX();
                startY = e.getRawY();
                startH = Dock.this.getHeight();
                startDp = userDp;
                axis = 0;
                if (tracker != null) tracker.recycle();
                tracker = VelocityTracker.obtain();
                track(tracker, e);
            }

            private void end() {
                if (tracker != null) tracker.recycle();
                tracker = null;
                axis = 0;
            }

            /** Decides the axis once the finger left the tap's slop; true: this drag is ours. */
            private boolean claims(MotionEvent e) {
                if (axis != 0) return true;
                float dx = Math.abs(e.getRawX() - startX);
                float dy = Math.abs(e.getRawY() - startY);
                if (dy > slop && dy >= dx) {
                    axis = 1;
                    // Without the slop: the drawer does not jump by it
                    startY += e.getRawY() > startY ? slop : -slop;
                    startH = Dock.this.getHeight();
                    stopMotion();
                    closing = false;
                    held = true;
                } else if (sideways && dx > slop) axis = 2;
                return axis != 0;
            }

            /** Watches a gesture that a child (a tab, a button) got; true takes it away from it. */
            boolean onIntercept(MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    begin(e);
                    return false;
                }
                if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    track(tracker, e);
                    return claims(e);
                }
                end();
                return false;
            }

            /** How far the finger went towards the edge the drawer hangs from, in px. */
            private float towardsEdge(float y) {
                return layout == Layout.TOP ? startY - y : y - startY;
            }

            boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        begin(e);
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        track(tracker, e);
                        if (claims(e) && axis == 1) dragTo(startH - towardsEdge(e.getRawY()), resizes);
                        return true;
                    case MotionEvent.ACTION_UP:
                        track(tracker, e);
                        release(e);
                        end();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        if (axis == 1) stay();
                        end();
                        return true;
                    default:
                        return tracker != null;
                }
            }

            private void release(MotionEvent e) {
                if (axis == 2) {
                    float dx = e.getRawX() - startX;
                    if (Math.abs(dx) > dp(40)) step(dx < 0 ? 1 : -1);
                    return;
                }
                if (axis != 1) return;
                float moved = towardsEdge(e.getRawY());
                float speed = speed(tracker, layout == Layout.TOP);
                if (layout == Layout.SHEET) {
                    float end = startH - moved - speed * SHEET_COAST_S;
                    if (end < sheetHalfPx() / 2f) {
                        slide(false, speed);
                        rebuildChips();
                    } else {
                        settleSheet(end >= (sheetHalfPx() + maxHeightPx()) / 2f);
                    }
                    return;
                }
                boolean flung = moved > dp(24) && speed > FLING_DP_PER_S * density;
                boolean far = resizes ? startH - moved < dp(MIN_DRAWER_DP - 40) : moved > dp(72);
                if (flung || far) {
                    // The swipe is no new height
                    restoreDp = startDp;
                    slide(false, speed);
                    rebuildChips();
                } else {
                    stay();
                }
            }

            /** Let go without closing: what is partly in comes out again, a new height is kept. */
            private void stay() {
                if (layout == Layout.SHEET) {
                    settleSheet(maximized);
                    return;
                }
                slide(true, 0f);
                if (resizes) save();
            }

            private void save() {
                prefs.edit().putInt("drawer_dp", Math.round(userDp)).apply();
            }
        }

        /** The row or the pill: its tabs and buttons get taps, drags go to {@link #drag}. */
        private final class DragBar extends LinearLayout {
            @NonNull Drag drag = new Drag(true, false);

            DragBar(Context c) {
                super(c);
                setGravity(Gravity.CENTER_VERTICAL);
            }

            @Override public boolean onInterceptTouchEvent(MotionEvent e) {
                return drag.onIntercept(e);
            }

            @android.annotation.SuppressLint("ClickableViewAccessibility")
            @Override public boolean onTouchEvent(MotionEvent e) {
                return drag.onTouch(this, e);
            }
        }

        /** As tall as the chat allows; until restored, dragged or the drawer closes. The set height is kept. */
        private boolean maximized;

        void setMaximized(boolean on) {
            maximized = on;
            maximize.setImageResource(on ? R.drawable.ui_ic_restore_size : R.drawable.ui_ic_maximize);
            maximize.setContentDescription(on ? "Restore the panel's size" : "Maximize the panel");
            applyHeight();
        }

        /** The sheet's height while a finger pulls it up; 0: half or full. */
        private int sheetPx;

        private int sheetHalfPx() {
            return Math.min(maxHeightPx(), Math.round(chatHeightPx() * SHEET_HALF));
        }

        /** The finger let go of the sheet: it goes to half or {@code full} height from where it is. */
        private void settleSheet(boolean full) {
            int from = getHeight();
            stopMotion();
            held = false;
            closing = false;
            sheetPx = 0;
            open = 1f;
            setMaximized(full);
            growFrom(from);
            stateChanged();
        }

        private float userDp = Math.max(MIN_DRAWER_DP, prefs.getInt("drawer_dp", DEFAULT_DRAWER_DP));

        // ---- Motion: one number says how far the drawer is out, and everything around it follows it

        /** 0: closed, 1: open; between, the drawer's content keeps its size and slides in from its edge. */
        private float open = 1f;
        /** It is sliding away: {@link #dockedId} is still set until it is gone. */
        private boolean closing;
        /** A finger holds it. */
        private boolean held;
        /** The running slide or change of height. */
        @Nullable private ValueAnimator motion;
        /** A change of height on its way: from {@link #blendFrom} px (0) to the height it should have (1). */
        private float blend = 1f;
        private int blendFrom;
        /** The height to go back to once the drawer is closed (the swipe that closed it had shrunk it); 0: none. */
        private float restoreDp;

        void stopMotion() {
            ValueAnimator a = motion;
            motion = null;
            if (a != null) a.cancel();
            blend = 1f;
        }

        private void setOpen(float to) {
            open = Math.max(0f, Math.min(1f, to));
            applyHeight();
            stateChanged();
        }

        private void restoreHeight() {
            if (restoreDp > 0) userDp = restoreDp;
            restoreDp = 0;
        }

        /** The panel was opened: under the finger ({@code pulled}) or by itself, from where the drawer is. */
        void comeOut(boolean pulled) {
            stopMotion();
            closing = false;
            sheetPx = 0;
            restoreHeight();
            if (pulled) {
                held = true;
                pullFrom = Math.round(open * fullHeight());
                setOpen(open);
            } else {
                applyHeight();
                slide(true, 0f);
            }
        }

        private int pullFrom;

        /** The finger pulled the drawer {@code px} out. */
        void pullTo(float px) {
            if (held) setOpen((pullFrom + px) / Math.max(1, fullHeight()));
        }

        /** The finger let go {@code px} out, at {@code speed}. */
        void releasePull(float px, float speed, boolean lifted) {
            if (!held) return;
            boolean flung = speed > FLING_DP_PER_S * density;
            boolean back = speed < -FLING_DP_PER_S * density;
            boolean out = lifted && !back && (flung || pullFrom + px > Math.min(dp(96), fullHeight() / 3));
            slide(out, Math.abs(speed));
            if (!out) rebuildChips();
        }

        /** A drag on the bar or grip wants the drawer {@code px} high; below the smallest height it slides in. */
        private void dragTo(float px, boolean resizes) {
            if (layout == Layout.SHEET) {
                int rest = maximized ? maxHeightPx() : sheetHalfPx();
                sheetPx = px > rest ? Math.round(Math.min(maxHeightPx(), px)) : 0;
                setOpen(px / Math.max(1, rest));
                return;
            }
            if (resizes) {
                if (maximized && px < getHeight()) setMaximized(false);
                userDp = Math.max(MIN_DRAWER_DP, Math.min(maxHeightPx(), px) / density);
                float least = Math.min(dp(MIN_DRAWER_DP), fullHeight());
                setOpen(px >= least ? 1f : px / Math.max(1f, least));
            } else {
                setOpen(px / Math.max(1, fullHeight()));
            }
        }

        /** Slides the drawer out or away; {@code speed}: the finger's (px/s) that way, which it goes on with. */
        void slide(boolean out, float speed) {
            stopMotion();
            held = false;
            closing = !out;
            float to = out ? 1f : 0f;
            float way = Math.abs(to - open) * fullHeight();
            // Not on the screen, or already there: nothing to see
            if (!isAttachedToWindow() || way < 1f) {
                slid(out);
                return;
            }
            ValueAnimator a = ValueAnimator.ofFloat(open, to);
            if (speed > FLING_DP_PER_S * density) {
                // This curve starts three times as fast as its average: at the finger's own speed
                a.setInterpolator(new DecelerateInterpolator(1.5f));
                a.setDuration(Math.max(120, Math.min(300, Math.round(3000 * way / speed))));
            } else {
                a.setInterpolator(EASE);
                a.setDuration(out ? SLIDE_OUT_MS : SLIDE_AWAY_MS);
            }
            a.addUpdateListener(x -> {
                if (motion == x) setOpen((float) x.getAnimatedValue());
            });
            a.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) {
                    if (motion != animation) return;
                    motion = null;
                    slid(out);
                }
            });
            motion = a;
            a.start();
        }

        private void slid(boolean out) {
            if (out) {
                setOpen(1f);
            } else {
                undockQuietly();
                rebuildChips();
            }
        }

        /** Closed, by whatever way: the next panel starts from here. */
        void settleClosed() {
            stopMotion();
            held = false;
            closing = false;
            open = 1f;
            sheetPx = 0;
            restoreHeight();
        }

        /** Maximized or restored: the height goes there from {@code from} px. */
        private void growFrom(int from) {
            stopMotion();
            if (!isAttachedToWindow() || dockedId == null || open < 1f || from <= 0) return;
            blendFrom = from;
            blend = 0f;
            applyHeight();
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            a.setInterpolator(EASE);
            a.setDuration(SLIDE_OUT_MS);
            a.addUpdateListener(x -> {
                if (motion != x) return;
                blend = (float) x.getAnimatedValue();
                applyHeight();
            });
            a.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) {
                    if (motion != animation) return;
                    motion = null;
                    blend = 1f;
                    applyHeight();
                    stateChanged();
                }
            });
            motion = a;
            a.start();
        }

        /** Another panel in the open drawer: its content fades in where the last one was. */
        void fadeBodyIn() {
            if (!isAttachedToWindow()) return;
            bodyContent.animate().cancel();
            bodyContent.setAlpha(0f);
            bodyContent.animate().alpha(1f).setDuration(140).start();
        }

        /** The height of the open drawer: the user's, clamped to 120dp..max. */
        private int fullHeight() {
            int max = maxHeightPx();
            if (layout == Layout.SHEET) return sheetPx > 0 ? Math.min(max, sheetPx) : maximized ? max : sheetHalfPx();
            return Math.max(Math.min(dp(MIN_DRAWER_DP), max),
                Math.min(max, maximized ? max : Math.round(userDp * density)));
        }

        void setTextSize(float sp) {
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            exit.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            endAsk.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        }

        private int chatHeightPx() {
            return overlayHeightPx > 0 ? overlayHeightPx : getResources().getDisplayMetrics().heightPixels;
        }

        /** The most the drawer may be: what the header, the input and a bit of the chat leave. */
        int maxHeightPx() {
            int h = chatHeightPx();
            if (layout == Layout.SHEET) return h - dp(SHEET_TOP_DP);
            return h - dp(RESERVED_DP - (maximized ? MESSAGES_DP : 0)
                + (layout == Layout.TOP ? STATUS_ROW_DP : 0)) + Math.round(dp(INPUT_DP) * inputFold);
        }

        /** The height the drawer has now; 0 while it is hidden for lack of room (it stays open). */
        int shownHeightPx() {
            return getVisibility() == VISIBLE ? getLayoutParams().height : 0;
        }

        /** Gives the drawer the height it has at this point of its motion; hidden below 72dp of room. */
        void applyHeight() {
            if (dockedId == null) return;
            int max = maxHeightPx();
            ViewGroup.LayoutParams lp = getLayoutParams();
            if (max < dp(HIDE_BELOW_DP)) {
                if (getVisibility() != GONE) {
                    setVisibility(GONE);
                    stateChanged();
                }
                return;
            }
            if (getVisibility() != VISIBLE) {
                setVisibility(VISIBLE);
                stateChanged();
            }
            int full = fullHeight();
            int h = open < 1f ? Math.round(full * open) : Math.round(blendFrom + (full - blendFrom) * blend);
            // Partly out, the content keeps its full size: nothing in it is laid out again on the way
            int inside = open < 1f ? full : ViewGroup.LayoutParams.MATCH_PARENT;
            ViewGroup.LayoutParams clp = column.getLayoutParams();
            if (clp.height != inside) {
                clp.height = inside;
                column.setLayoutParams(clp);
            }
            if (lp.height != h) {
                lp.height = h;
                setLayoutParams(lp);
                // A log at its end stays there while the height changes
                if (open >= 1f && following && shownCount > 0 && body == null) {
                    list.getLayoutManager().scrollToPosition(shownCount - 1);
                }
            }
        }

        void reset() {
            bodyHost.resetReveal();
            shownCount = 0;
            list.resetSideways();
            adapter.notifyDataSetChanged();
        }

        void codeFontChanged() {
            list.resetSideways();
            // The rows are made with the font: drop them all
            list.setAdapter(adapter);
            if (following && shownCount > 0) list.scrollToPosition(shownCount - 1);
        }

        int codeBackground() {
            return codeBg;
        }

        /** Shows the log lines again (the body of any other kind is dropped). */
        void showLog() {
            if (body != null) {
                bodyContent.removeView(body);
                body = null;
            }
            list.setVisibility(VISIBLE);
            dot.setVisibility(VISIBLE);
        }

        /** Shows a diff, image, file or progress view in place of the log lines. */
        void setBody(@NonNull View view) {
            if (body == view) return;
            if (body != null) bodyContent.removeView(body);
            list.setVisibility(GONE);
            body = view;
            bodyContent.addView(view, new FrameLayout.LayoutParams(-1, -1));
        }

        /** The title bar of a panel that is not a log: no status dot, {@code meta} (counts, steps) at the right. */
        void bindOtherTitle(@NonNull String text, @Nullable CharSequence meta) {
            if (!text.contentEquals(title.getText())) title.setText(text);
            dot.setVisibility(GONE);
            bindEnd(false);
            if (meta == null) {
                exit.setVisibility(GONE);
            } else {
                exit.setText(meta);
                exit.setTextColor(muted);
                exit.setVisibility(VISIBLE);
            }
            stateChanged();
        }

        void bindTitle(@NonNull String text, boolean running, @Nullable Integer exitStatus) {
            if (!text.contentEquals(title.getText())) title.setText(text);
            dot.setStatus(running, exitStatus);
            bindEnd(running);
            if (running) {
                exit.setVisibility(GONE);
            } else {
                String s = exitStatus == null ? "ended" : "exit " + exitStatus;
                exit.setText(s);
                exit.setTextColor(exitStatus != null && exitStatus == 0 ? green : RED);
                exit.setVisibility(VISIBLE);
            }
            stateChanged();
        }

        void apply(@NonNull ChatPanelContent c, @NonNull ChatPanelContent.Change change) {
            boolean follow = following;
            int old = shownCount;
            int now = c.visibleCount();
            shownCount = now;
            if (change.all || old != now) {
                adapter.notifyDataSetChanged();
            } else {
                for (int idx : change.lines) if (idx < now) adapter.notifyItemChanged(idx);
            }
            // Through the layout manager: the list's own scrollToPosition would stop a sideways drag or fling
            if (follow && now > 0) list.getLayoutManager().scrollToPosition(now - 1);
        }

        @NonNull
        SidewaysList list() {
            return list;
        }

        @NonNull
        RevealHost revealHost() {
            return bodyHost;
        }

        private final class LineAdapter extends RecyclerView.Adapter<LineHolder> {
            @NonNull @Override public LineHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
                TextView t = new TextView(parent.getContext());
                t.setTypeface(codeFace);
                t.setTextSize(codeSp);
                t.setTextColor(fg);
                t.setSingleLine(true);
                t.setEllipsize(null);
                t.setIncludeFontPadding(false);
                t.setPadding(dp(14), 0, dp(14), 0);
                t.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ChatPanelBodies.rowHeight(t)));
                t.setGravity(Gravity.CENTER_VERTICAL);
                return new LineHolder(t);
            }

            @Override public void onBindViewHolder(@NonNull LineHolder h, int position) {
                ChatPanelContent c = content;
                if (c == null || position >= c.size()) {
                    h.text.setText("");
                    return;
                }
                h.text.setText(ChatAnsi.render(c.line(position), dark, fg));
                list.fit(h.text);
            }

            @Override public int getItemCount() {
                return shownCount;
            }
        }
    }

    /** Closes the open panel from its revealed button (or the drawer's accessibility action): no confirmation. */
    private void closeFromReveal() {
        String id = dockedId;
        if (id == null) return;
        dock.revealHost().resetReveal();
        disarm();
        closePane(id);
    }

    /**
     * The drawer's body with a hidden "Remove panel" below it. Dragging up past the end of the content (it cannot
     * scroll further down, or does not scroll) slides the button in as the content moves up with the finger;
     * released past the button's height it stays {@link #HOLD_MS}, else it slides back. The list, a diff, a file
     * and the others know nothing of it, so the log's tail-follow is untouched. Touches are watched in
     * {@code dispatchTouchEvent}, which a scrolling child cannot disallow, and only claimed (the child gets a
     * cancel) once the content is at its end and the finger moved up past the touch slop.
     */
    private final class RevealHost extends FrameLayout {
        private static final long HOLD_MS = 4000;
        private static final float RESISTANCE = 0.7f;
        private final FrameLayout inner;
        private final LinearLayout button;
        private final int buttonH;
        private final int slop;
        private float baseY;
        private float downX;
        private float downY;
        /** The finger moved sideways first: the content scrolls that way and the button stays away. */
        private boolean sideways;
        private float startY;
        private float startReveal;
        private boolean taking;
        private float reveal;
        private boolean held;
        @Nullable private ValueAnimator settle;
        private final Runnable hide = () -> {
            held = false;
            animateReveal(0f);
        };

        RevealHost(Context c) {
            super(c);
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
            inner = new FrameLayout(c);
            addView(inner, new LayoutParams(-1, -1));
            buttonH = dp(48);
            button = new LinearLayout(c);
            button.setOrientation(LinearLayout.HORIZONTAL);
            button.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(14));
            bg.setColor(ColorUtils.setAlphaComponent(RED, dark ? 56 : 40));
            button.setBackground(bg);
            button.setClickable(true);
            button.setFocusable(true);
            ImageView icon = new ImageView(c);
            icon.setImageResource(R.drawable.ui_ic_delete);
            icon.setImageTintList(ColorStateList.valueOf(RED));
            icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            button.addView(icon, new LinearLayout.LayoutParams(dp(18), dp(18)));
            TextView label = new TextView(c);
            label.setText("Remove panel");
            label.setTextColor(RED);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, chipSp);
            label.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.setMarginStart(dp(8));
            button.addView(label, llp);
            button.setContentDescription("Remove panel");
            button.setOnClickListener(v -> closeFromReveal());
            LayoutParams blp = new LayoutParams(-1, buttonH, Gravity.BOTTOM);
            blp.setMargins(dp(8), 0, dp(8), dp(6));
            addView(button, blp);
            button.setVisibility(INVISIBLE);
        }

        @NonNull
        FrameLayout content() {
            return inner;
        }

        private int travel() {
            return buttonH + dp(6);
        }

        /** The content (log lines, diff, file, image, progress, message) can still scroll down. */
        private boolean canScrollDown(@NonNull View v) {
            if (v.canScrollVertically(1)) return true;
            if (v instanceof RecyclerView || !(v instanceof ViewGroup)) return false;
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View ch = g.getChildAt(i);
                if (ch.getVisibility() == VISIBLE && canScrollDown(ch)) return true;
            }
            return false;
        }

        private boolean dimmed;

        /** Dims the floating pill from the first real movement until the finger lifts. */
        private void dimWhileMoving(MotionEvent e) {
            int action = e.getActionMasked();
            boolean over = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
            if (dimmed ? !over : action != MotionEvent.ACTION_MOVE
                || Math.max(Math.abs(e.getX() - downX), Math.abs(e.getY() - downY)) <= slop) return;
            dimmed = !dimmed;
            dock.dimPill(dimmed);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            dimWhileMoving(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    taking = false;
                    sideways = false;
                    downX = e.getX();
                    downY = e.getY();
                    baseY = e.getY();
                    cancelSettle();
                    handler.removeCallbacks(hide);
                    return super.dispatchTouchEvent(e);
                case MotionEvent.ACTION_MOVE:
                    if (!taking) {
                        float dx = Math.abs(e.getX() - downX);
                        if (dx > slop && dx > Math.abs(e.getY() - downY)) sideways = true;
                        if (sideways) return super.dispatchTouchEvent(e);
                        if (canScrollDown(inner)) {
                            baseY = e.getY();
                            return super.dispatchTouchEvent(e);
                        }
                        if (e.getY() > baseY) baseY = e.getY();
                        if (baseY - e.getY() <= slop) return super.dispatchTouchEvent(e);
                        taking = true;
                        startY = e.getY();
                        startReveal = reveal;
                        MotionEvent cancel = MotionEvent.obtain(e);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        super.dispatchTouchEvent(cancel);
                        cancel.recycle();
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    setReveal(startReveal + (startY - e.getY()) * RESISTANCE);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (taking) {
                        taking = false;
                        release(e.getActionMasked() == MotionEvent.ACTION_UP);
                        return true;
                    }
                    if (reveal > 0f && held) handler.postDelayed(hide, HOLD_MS);
                    return super.dispatchTouchEvent(e);
                default:
                    return taking || super.dispatchTouchEvent(e);
            }
        }

        private void release(boolean up) {
            if (up && reveal >= buttonH) {
                held = true;
                animateReveal(travel());
                handler.postDelayed(hide, HOLD_MS);
            } else {
                held = false;
                animateReveal(0f);
            }
        }

        private void setReveal(float px) {
            reveal = Math.max(0f, Math.min(px, travel() * 1.3f));
            inner.setTranslationY(-reveal);
            button.setTranslationY(travel() - Math.min(reveal, travel() * 1.3f));
            int vis = reveal > 0f ? VISIBLE : INVISIBLE;
            if (button.getVisibility() != vis) button.setVisibility(vis);
        }

        private void animateReveal(float to) {
            cancelSettle();
            if (Math.abs(reveal - to) < 1f) {
                setReveal(to);
                return;
            }
            ValueAnimator a = ValueAnimator.ofFloat(reveal, to);
            a.setDuration(160);
            a.setInterpolator(new DecelerateInterpolator());
            a.addUpdateListener(x -> setReveal((float) x.getAnimatedValue()));
            settle = a;
            a.start();
        }

        private void cancelSettle() {
            if (settle != null) {
                settle.cancel();
                settle = null;
            }
        }

        void resetReveal() {
            cancelSettle();
            handler.removeCallbacks(hide);
            held = false;
            taking = false;
            setReveal(0f);
        }

        @Override protected void onDetachedFromWindow() {
            cancelSettle();
            handler.removeCallbacks(hide);
            super.onDetachedFromWindow();
        }

        boolean isRevealed() {
            return reveal > 0f;
        }

        boolean isHeld() {
            return held;
        }

        @NonNull
        View closeButton() {
            return button;
        }
    }

    private static final class LineHolder extends RecyclerView.ViewHolder {
        final TextView text;

        LineHolder(@NonNull TextView t) {
            super(t);
            text = t;
        }
    }

    /** The status dot: amber and pulsing while the command runs, green after exit 0, red otherwise. */
    private final class StatusDot extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int ring;
        private final int ringWidth;
        private boolean running;
        private int color = AMBER;
        @Nullable private ValueAnimator pulse;

        StatusDot(Context c, int ring, int ringWidth) {
            super(c);
            this.ring = ring;
            this.ringWidth = ringWidth;
        }

        void setStatus(boolean running, @Nullable Integer exit) {
            this.running = running;
            int next = running ? AMBER : exit != null && exit == 0 ? green : RED;
            if (next != color) {
                color = next;
                invalidate();
            }
            updatePulse();
        }

        int color() {
            return color;
        }

        /** Whether the dot pulses now (for the tests). */
        boolean isPulsing() {
            return pulse != null;
        }

        /** Pulses only while it is on screen: running, attached, shown, in a visible window, animations on. */
        private void updatePulse() {
            boolean want = running && isAttachedToWindow() && isShown() && getWindowVisibility() == VISIBLE
                && ChatWorkingIndicator.animationsEnabled();
            if (want && pulse == null) {
                pulse = ValueAnimator.ofFloat(1f, 0.35f);
                pulse.setDuration(800);
                pulse.setRepeatMode(ValueAnimator.REVERSE);
                pulse.setRepeatCount(ValueAnimator.INFINITE);
                pulse.addUpdateListener(a -> setAlpha((float) a.getAnimatedValue()));
                pulse.start();
            } else if (!want && pulse != null) {
                pulse.cancel();
                pulse = null;
                setAlpha(1f);
            }
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            updatePulse();
        }

        @Override protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            updatePulse();
        }

        @Override protected void onVisibilityChanged(@NonNull View changed, int visibility) {
            super.onVisibilityChanged(changed, visibility);
            updatePulse();
        }

        @Override public void onVisibilityAggregated(boolean isVisible) {
            super.onVisibilityAggregated(isVisible);
            updatePulse();
        }

        @Override protected void onDetachedFromWindow() {
            if (pulse != null) {
                pulse.cancel();
                pulse = null;
                setAlpha(1f);
            }
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(@NonNull Canvas canvas) {
            float r = Math.min(getWidth(), getHeight()) / 2f;
            if (ringWidth > 0) {
                paint.setColor(ring);
                canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, r, paint);
            }
            paint.setColor(color);
            canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, r - ringWidth, paint);
        }
    }

    // ------------------------------------------------------------------ for tests

    @NonNull
    SidewaysList linesForTest() {
        return dock.list();
    }

    void maximizeForTest() {
        dock.setMaximized(true);
    }

    /** Stops the drawer on its way, this far out. */
    void setOpenForTest(float fraction) {
        dock.stopMotion();
        dock.held = fraction < 1f;
        dock.setOpen(fraction);
    }

    /** The row or the pill that takes the drags. */
    @NonNull
    View barForTest() {
        return dock.bar;
    }

    /** Stop or Remove. */
    @NonNull
    View endForTest() {
        return dock.end;
    }

    boolean maximizedForTest() {
        return dock.maximized;
    }

    /** The drawer's own tab of a panel; null without one. */
    @Nullable
    View tabForTest(@NonNull String paneId) {
        return dock.tabs.findViewWithTag(paneId);
    }

    /** The drawer's height in px now (0 while hidden for lack of room). */
    int drawerHeightPx() {
        return dock.shownHeightPx();
    }

    @NonNull
    View revealHostForTest() {
        return dock.revealHost();
    }

    @NonNull
    View revealButtonForTest() {
        return dock.revealHost().closeButton();
    }

    boolean revealShownForTest() {
        return dock.revealHost().isRevealed();
    }

    boolean revealHeldForTest() {
        return dock.revealHost().isHeld();
    }

    int shownLines() {
        return shownCount;
    }

    private int dp(int v) {
        return Math.round(v * density);
    }
}
