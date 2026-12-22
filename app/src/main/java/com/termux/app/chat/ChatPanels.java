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
 * Panels in the Chat View: panes an agent opened next to its own to show something, a log by default. They live
 * in the composer. While the conversation has panels, compact chips sit at the right of the composer's status row
 * (see {@link ChatRunRow}): one chip per panel (the kind's icon and, for a log, a status dot; a progress panel
 * shows "3/4" instead of an icon; no names, the content descriptions have them). A tap on a chip opens that
 * panel as a drawer in the composer, under the status row and above the input;
 * a tap on the open chip or on the chevron at the end of the row closes it; a long press on any chip arms
 * Close (a second tap kills that panel's pane in tmux, running or not). Only the open drawer holds a stream open (a log, and
 * only while the chat is shown) or fetches content (a diff, image or file, once and again when its source
 * changes); a progress panel is drawn from the session's {@code panels}. Nothing here polls: the lines arrive
 * on the stream and only the changed rows redraw.
 */
final class ChatPanels {
    interface ClientSource {
        @Nullable ChatClient client();
    }

    static final long STOP_CONFIRM_MS = 3000;
    private static final long RECONNECT_MS = 3000;
    private static final int DEFAULT_DRAWER_DP = 250;
    private static final int MIN_DRAWER_DP = 120;
    /** Below this the drawer is hidden (kept open) instead of squeezed: the keyboard left no room. */
    private static final int HIDE_BELOW_DP = 72;
    /** What the overlay needs besides the drawer: header, chip row, input row, a few lines of the chat. */
    private static final int RESERVED_DP = 240;
    /** The same for a maximized drawer, which covers the messages: header, status row and input only. */
    private static final int RESERVED_MAXIMIZED_DP = 200;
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
    private final ImageView closeButton;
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
        closeButton = new ImageView(context);
        closeButton.setImageResource(R.drawable.ui_ic_menu_chevron_down);
        closeButton.setImageTintList(ColorStateList.valueOf(muted));
        closeButton.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        closeButton.setPadding(dp(12), dp(12), dp(12), dp(12));
        closeButton.setContentDescription("Close the panel");
        closeButton.setClickable(true);
        closeButton.setFocusable(true);
        closeButton.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 60)),
            null, new GradientDrawable()));
        closeButton.setOnClickListener(v -> close());
        closeButton.setVisibility(View.GONE);
        chipRow.addView(closeButton, new LinearLayout.LayoutParams(dp(44), dp(44)));
        chipRow.setVisibility(View.GONE);

        dock = new Dock(context);
        dock.setVisibility(View.GONE);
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

    /** The drawer, for the composer under the chip row; gone while no panel is open. */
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
        if (find(paneId) == null) return;
        disarm();
        if (paneId.equals(dockedId)) return;
        closeStream();
        dockedId = paneId;
        content = new ChatPanelContent();
        shownCount = 0;
        following = true;
        loadedSrc = null;
        otherMeta = null;
        contentGen++;
        dock.reset();
        dock.setVisibility(View.VISIBLE);
        dock.applyHeight();
        rebuildChips();
        refreshDock();
        ChatModels.Panel p = find(paneId);
        if (p != null && p.isLog()) openStream();
    }

    /** Closes the drawer; its stream closes with it. */
    void close() {
        undockQuietly();
        rebuildChips();
    }

    /** The chip's tap: opens its panel, closes it when it is the open one; a tap on an armed Stop confirms it. */
    void onChipTapped(@NonNull String paneId) {
        if (paneId.equals(armedPaneId)) {
            disarm();
            closePane(paneId);
            return;
        }
        if (paneId.equals(dockedId)) close();
        else open(paneId);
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
        View chip = chips.findViewWithTag(paneId);
        boolean last = panels.size() == 1;
        List<ChatModels.Panel> rest = new ArrayList<>(panels);
        rest.remove(find(paneId));
        panels = rest;
        if (paneId.equals(dockedId)) animateDockOut();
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

    /** The open drawer of a closed panel slides down and fades, then goes. */
    private void animateDockOut() {
        dock.animate().cancel();
        dock.animate().alpha(0f).translationY(dp(24)).setDuration(CLOSE_FOLD_MS)
            .setInterpolator(new DecelerateInterpolator())
            .withEndAction(() -> {
                undockQuietly();
                dock.setAlpha(1f);
                dock.setTranslationY(0f);
                closeButton.setVisibility(View.GONE);
            }).start();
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
        dock.setMaximized(false);
        dock.setVisibility(View.GONE);
        dock.reset();
        dock.showLog();
    }

    // ------------------------------------------------------------------ the chips

    @Nullable
    private ChatModels.Panel find(@NonNull String paneId) {
        for (ChatModels.Panel p : panels) if (p.paneId.equals(paneId)) return p;
        return null;
    }

    private void rebuildChips() {
        chips.removeAllViews();
        for (ChatModels.Panel p : panels) chips.addView(chip(p));
        closeButton.setVisibility(dockedId != null ? View.VISIBLE : View.GONE);
        int vis = panels.isEmpty() ? View.GONE : View.VISIBLE;
        if (chipRow.getVisibility() != vis) {
            chipRow.setVisibility(vis);
            if (chipRowListener != null) chipRowListener.run();
        }
        if (stepListener != null) stepListener.accept(stepPanel());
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
     * dot; the open one is tonal accent, the armed one a red close icon.
     */
    @NonNull
    private View chip(@NonNull ChatModels.Panel p) {
        boolean open = p.paneId.equals(dockedId);
        boolean armed = p.paneId.equals(armedPaneId);
        boolean progress = ChatModels.Panel.PROGRESS.equals(p.kind);
        int fill = armed ? (dark ? 0xFF3A1C22 : 0xFFFBE4E4)
            : open ? ColorUtils.blendARGB(surface, accent, dark ? 0.32f : 0.20f)
            : ColorUtils.blendARGB(surface, fg, dark ? 0.16f : 0.10f);
        int ink = armed ? (dark ? 0xFFFF8A8A : 0xFFB3261E) : fg;

        FrameLayout wrap = new FrameLayout(context);
        wrap.setTag(p.paneId);
        wrap.setClickable(true);
        wrap.setFocusable(true);
        wrap.setSelected(open);
        wrap.setContentDescription(armed ? "Close panel " + p.title + ", tap again to confirm" : describe(p));
        wrap.setOnClickListener(v -> onChipTapped(p.paneId));
        wrap.setOnLongClickListener(v -> onChipLongPressed(p.paneId));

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
            stopIcon.setImageResource(R.drawable.ui_ic_close);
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

    /** The drawer: a slim title row (name, counts or exit status), the body. The title row is
     * also the handle: the drawer stands on the input row, so its top edge is the one that moves. */
    private final class Dock extends LinearLayout {
        private final StatusDot dot;
        private final TextView title;
        private final TextView exit;
        private final ImageView maximize;
        private final SidewaysList list;
        private final RevealHost bodyHost;
        private final FrameLayout bodyContent;
        private final int codeBg;
        @Nullable private View body;
        private final LineAdapter adapter = new LineAdapter();

        Dock(Context c) {
            super(c);
            setOrientation(VERTICAL);
            codeBg = ColorUtils.blendARGB(surface, Color.BLACK, dark ? 0.25f : 0.03f);
            GradientDrawable shape = new GradientDrawable();
            shape.setCornerRadius(dp(16));
            shape.setColor(codeBg);
            setBackground(shape);
            setClipToOutline(true);
            setClickable(true);

            setPadding(0, 0, 0, dp(8));

            FrameLayout header = new FrameLayout(c);
            FrameLayout handle = new FrameLayout(c);
            handle.setContentDescription("Resize the panel");
            View grip = new View(c);
            GradientDrawable gb = new GradientDrawable();
            gb.setCornerRadius(dp(2));
            gb.setColor(ColorUtils.blendARGB(codeBg, fg, 0.35f));
            grip.setBackground(gb);
            FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(dp(40), dp(4), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            glp.topMargin = dp(4);
            handle.addView(grip, glp);
            header.addView(handle, new FrameLayout.LayoutParams(-1, dp(14), Gravity.TOP));
            OnTouchListener resize = new ResizeListener();
            handle.setOnTouchListener(resize);
            header.setOnTouchListener(resize);

            LinearLayout bar = new LinearLayout(c);
            bar.setOrientation(HORIZONTAL);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setPadding(dp(14), 0, 0, 0);
            dot = new StatusDot(c, codeBg, 0);
            bar.addView(dot, new LayoutParams(dp(9), dp(9)));
            title = new TextView(c);
            title.setTextColor(fg);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, chipSp);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LayoutParams tlp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.setMarginStart(dp(8));
            // Clear of the grip above it, also with a large font
            title.setPadding(0, dp(9), 0, dp(9));
            bar.addView(title, tlp);
            exit = new TextView(c);
            exit.setTextSize(TypedValue.COMPLEX_UNIT_SP, chipSp);
            exit.setTypeface(Typeface.DEFAULT_BOLD);
            exit.setVisibility(GONE);
            LayoutParams elp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bar.addView(exit, elp);
            maximize = new ImageView(c);
            maximize.setImageTintList(ColorStateList.valueOf(muted));
            maximize.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            maximize.setPadding(dp(13), dp(13), dp(13), dp(13));
            maximize.setClickable(true);
            maximize.setFocusable(true);
            maximize.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 60)),
                null, new GradientDrawable()));
            maximize.setOnClickListener(v -> setMaximized(!maximized));
            bar.addView(maximize, new LayoutParams(dp(44), dp(44)));
            header.addView(bar, new FrameLayout.LayoutParams(-1, -2));
            addView(header, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            addView(rule(), new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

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
            addView(bodyHost, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            // The hidden Close panel is also an action for screen readers: the drag alone is not accessible
            ViewCompat.addAccessibilityAction(this, "Close panel", (v, args) -> {
                if (dockedId == null) return false;
                closeFromReveal();
                return true;
            });
            LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(userDp));
            lp.setMargins(dp(8), dp(2), dp(8), dp(4));
            setLayoutParams(lp);
            setMaximized(false);
        }

        /** Dragging the title row up makes the drawer taller, its top edge following the finger. */
        private final class ResizeListener implements OnTouchListener {
            private float startY;
            private int startH;

            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startY = e.getRawY();
                        startH = Dock.this.getHeight();
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float up = startY - e.getRawY();
                        // A tap that wobbles does not leave the maximized size
                        if (maximized && Math.abs(up) <= dp(8)) return true;
                        int px = Math.min(maxHeightPx(), Math.round(startH + up));
                        userDp = Math.max(MIN_DRAWER_DP, Math.round(px / density));
                        dragged = true;
                        if (maximized) setMaximized(false);
                        applyHeight();
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (dragged) prefs.edit().putInt("drawer_dp", userDp).apply();
                        dragged = false;
                        return true;
                    default:
                        return false;
                }
            }
        }

        private boolean dragged;
        /** As tall as the chat allows; until restored, dragged or the drawer closes. The set height is kept. */
        private boolean maximized;

        void setMaximized(boolean on) {
            maximized = on;
            maximize.setImageResource(on ? R.drawable.ui_ic_restore_size : R.drawable.ui_ic_maximize);
            maximize.setContentDescription(on ? "Restore the panel's size" : "Maximize the panel");
            applyHeight();
        }

        private int userDp = Math.max(MIN_DRAWER_DP, prefs.getInt("drawer_dp", DEFAULT_DRAWER_DP));

        void setTextSize(float sp) {
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            exit.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        }

        /** The most the drawer may be: what the header, the status row, the input and a bit of the chat leave. */
        int maxHeightPx() {
            int h = overlayHeightPx > 0 ? overlayHeightPx : getResources().getDisplayMetrics().heightPixels;
            return h - dp(maximized ? RESERVED_MAXIMIZED_DP : RESERVED_DP);
        }

        /** The height the drawer has now; 0 while it is hidden for lack of room (it stays open). */
        int shownHeightPx() {
            return getVisibility() == VISIBLE ? getLayoutParams().height : 0;
        }

        /** The drawer's height: the user's, clamped to 120dp..max; hidden below 72dp of room. */
        void applyHeight() {
            if (dockedId == null) return;
            int max = maxHeightPx();
            ViewGroup.LayoutParams lp = getLayoutParams();
            if (max < dp(HIDE_BELOW_DP)) {
                if (getVisibility() != GONE) setVisibility(GONE);
                return;
            }
            if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
            int h = Math.max(Math.min(dp(MIN_DRAWER_DP), max), Math.min(max, maximized ? max : dp(userDp)));
            if (lp.height != h) {
                lp.height = h;
                setLayoutParams(lp);
            }
        }

        private View rule() {
            View v = new View(getContext());
            v.setBackgroundColor(divider);
            return v;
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
            if (meta == null) {
                exit.setVisibility(GONE);
            } else {
                exit.setText(meta);
                exit.setTextColor(muted);
                exit.setVisibility(VISIBLE);
            }
        }

        void bindTitle(@NonNull String text, boolean running, @Nullable Integer exitStatus) {
            if (!text.contentEquals(title.getText())) title.setText(text);
            dot.setStatus(running, exitStatus);
            if (running) {
                exit.setVisibility(GONE);
            } else {
                String s = exitStatus == null ? "ended" : "exit " + exitStatus;
                exit.setText(s);
                exit.setTextColor(exitStatus != null && exitStatus == 0 ? green : RED);
                exit.setVisibility(VISIBLE);
            }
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
     * The drawer's body with a hidden "Close panel" below it. Dragging up past the end of the content (it cannot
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
            icon.setImageResource(R.drawable.ui_ic_close);
            icon.setImageTintList(ColorStateList.valueOf(RED));
            icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            button.addView(icon, new LinearLayout.LayoutParams(dp(18), dp(18)));
            TextView label = new TextView(c);
            label.setText("Close panel");
            label.setTextColor(RED);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, chipSp);
            label.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.setMarginStart(dp(8));
            button.addView(label, llp);
            button.setContentDescription("Close panel");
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

        @Override public boolean dispatchTouchEvent(MotionEvent e) {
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
