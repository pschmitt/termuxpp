package com.termux.app.chat;

import android.animation.ValueAnimator;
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
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.termux.R;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Panels in the Chat View: panes an agent opened next to its own to show something, a log by default. A panel
 * starts floating, a round button at the bottom right above the composer: a terminal with a status dot for a
 * log, a diff, image or file icon, a ring with the finished steps ("3/4") for progress. A tap docks it under
 * the header as a read-only view; a long press opens a small menu (Open, and for a running log Stop with a
 * second tap to confirm). Only the docked log panel holds its stream open, and only while the chat is shown;
 * a diff, image or file panel is fetched once when docked (and again when its source changes), a progress
 * panel is drawn from the session's {@code panels}. Nothing here polls: the lines arrive on the stream and
 * only the changed rows redraw.
 */
final class ChatPanels {
    interface ClientSource {
        @Nullable ChatClient client();
    }

    static final long STOP_CONFIRM_MS = 3000;
    private static final long RECONNECT_MS = 3000;
    private static final int DEFAULT_DOCK_DP = 220;
    private static final int MIN_DOCK_DP = 96;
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
    private final SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final FrameLayout floating;
    private final View menuScrim;
    private final LinearLayout column;
    private final LinearLayout menuCard;
    private final Dock dock;

    @NonNull private List<ChatModels.Panel> panels = Collections.emptyList();
    @Nullable private String convKey;
    @Nullable private String dockedId;
    @Nullable private String menuPaneId;
    private boolean stopArmed;
    private boolean hostVisible = true;
    private int bottomInsetDp = 6;
    private int endInsetDp = 8;
    private boolean hadFloating;
    @Nullable private Runnable onFloatingChanged;

    @Nullable private ChatPanelContent content;
    @Nullable private ChatClient.PanelSocket socket;
    private int streamGen;
    private int shownCount;
    private boolean following = true;
    private final Runnable reopen = this::openStream;
    /** Counts the content loads of a docked diff, image or file, so that a late answer of an old one is dropped. */
    private int contentGen;
    @Nullable private String loadedSrc;
    /** The right side of a docked diff or file panel's title bar: its counts, its line. */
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
        if (!stopArmed) return;
        stopArmed = false;
        fillMenu();
    };

    ChatPanels(@NonNull Context context, int surface, int fg, int muted, @NonNull ClientSource clients) {
        this.context = context;
        this.clients = clients;
        this.surface = surface;
        this.fg = fg;
        this.muted = muted;
        this.dark = ColorUtils.calculateLuminance(surface) < 0.5;
        this.density = context.getResources().getDisplayMetrics().density;
        this.divider = ColorUtils.blendARGB(surface, fg, 0.14f);
        this.green = dark ? 0xFF8FC79A : 0xFF2E7D3A;
        this.prefs = context.getSharedPreferences("chat_panels", Context.MODE_PRIVATE);

        floating = new FrameLayout(context);
        floating.setClipChildren(false);
        floating.setClipToPadding(false);

        menuScrim = new View(context);
        menuScrim.setBackgroundColor(dark ? 0x8C000000 : 0x5914141E);
        menuScrim.setVisibility(View.GONE);
        menuScrim.setOnClickListener(v -> dismissMenu());
        floating.addView(menuScrim, new FrameLayout.LayoutParams(-1, -1));

        column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.END);
        column.setClipChildren(false);
        floating.addView(column, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.END));

        menuCard = new LinearLayout(context);
        menuCard.setOrientation(LinearLayout.VERTICAL);
        menuCard.setPadding(dp(8), dp(8), dp(8), dp(8));
        menuCard.setElevation(dp(8));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(dp(18));
        cardBg.setColor(ColorUtils.blendARGB(surface, fg, dark ? 0.08f : 0.04f));
        menuCard.setBackground(cardBg);
        menuCard.setVisibility(View.GONE);
        floating.addView(menuCard, new FrameLayout.LayoutParams(dp(288), ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.END));

        dock = new Dock(context);
        dock.setVisibility(View.GONE);
        applyInsets();
    }

    // ------------------------------------------------------------------ views for the controller

    /** Covers the message list; passes touches through except on its buttons and an open menu. */
    @NonNull
    View floatingLayer() {
        return floating;
    }

    /** Goes under the header; gone while no panel is docked. */
    @NonNull
    View dockView() {
        return dock;
    }

    /** Where the floating buttons sit: dp from the bottom and the right edge of the message list. */
    void setFloatingInsets(int bottomDp, int endDp) {
        bottomInsetDp = bottomDp;
        endInsetDp = endDp;
        applyInsets();
    }

    /** Called when the first floating button appears or the last goes, so the list can make room. */
    void setOnFloatingChanged(@Nullable Runnable r) {
        onFloatingChanged = r;
    }

    boolean hasFloating() {
        return floatingPanels().size() > 0;
    }

    // ------------------------------------------------------------------ state

    @Nullable
    String dockedPaneId() {
        return dockedId;
    }

    boolean isMenuOpen() {
        return menuCard.getVisibility() == View.VISIBLE;
    }

    boolean isStopArmed() {
        return stopArmed;
    }

    boolean hasStream() {
        return socket != null;
    }

    /** The panels of the shown conversation ({@code key} names it); a change of conversation closes everything. */
    void bind(@NonNull List<ChatModels.Panel> next, @Nullable String key) {
        boolean switched = !Objects.equals(key, convKey);
        if (switched) {
            convKey = key;
            dismissMenu();
            undockQuietly();
            panels = Collections.emptyList();
        }
        // Another conversation always redraws: one without panels must clear the last one's buttons
        if (!switched && next.equals(panels)) return;
        panels = new ArrayList<>(next);
        if (dockedId != null && find(dockedId) == null) undockQuietly();
        if (menuPaneId != null && find(menuPaneId) == null) dismissMenu();
        rebuildFloating();
        refreshDock();
        if (menuPaneId != null) fillMenu();
    }

    /** The chat is shown or hidden: a hidden chat holds no stream. */
    void setHostVisible(boolean visible) {
        if (hostVisible == visible) return;
        hostVisible = visible;
        if (!visible) {
            dismissMenu();
            closeStream();
        } else if (dockedId != null) {
            ChatModels.Panel p = find(dockedId);
            if (p != null && p.isLog()) openStream();
        }
    }

    void dock(@NonNull String paneId) {
        if (find(paneId) == null) return;
        dismissMenu();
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
        rebuildFloating();
        refreshDock();
        ChatModels.Panel p = find(paneId);
        if (p != null && p.isLog()) openStream();
    }

    void floatDock() {
        undockQuietly();
        rebuildFloating();
    }

    void showMenu(@NonNull String paneId) {
        if (find(paneId) == null) return;
        menuPaneId = paneId;
        stopArmed = false;
        handler.removeCallbacks(disarmStop);
        fillMenu();
        menuScrim.setVisibility(View.VISIBLE);
        menuCard.setVisibility(View.VISIBLE);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) menuCard.getLayoutParams();
        lp.setMarginEnd(dp(endInsetDp));
        lp.bottomMargin = dp(bottomInsetDp) + column.getChildCount() * dp(56) + dp(4);
        menuCard.setLayoutParams(lp);
    }

    void dismissMenu() {
        menuPaneId = null;
        stopArmed = false;
        handler.removeCallbacks(disarmStop);
        menuScrim.setVisibility(View.GONE);
        menuCard.setVisibility(View.GONE);
    }

    /** The menu's Stop: the first tap arms it, the second within {@link #STOP_CONFIRM_MS} sends Ctrl-C. */
    void onStopTapped() {
        String id = menuPaneId;
        if (id == null) return;
        if (!stopArmed) {
            stopArmed = true;
            fillMenu();
            handler.postDelayed(disarmStop, STOP_CONFIRM_MS);
            return;
        }
        dismissMenu();
        stop(id);
    }

    /** What Stop does for a pane; the default is the daemon's stop route, tests replace it. */
    interface StopAction {
        void stop(@NonNull String paneId);
    }

    @Nullable private StopAction stopAction;

    void setStopActionForTest(@Nullable StopAction action) {
        stopAction = action;
    }

    private void stop(@NonNull String paneId) {
        if (stopAction != null) {
            stopAction.stop(paneId);
            return;
        }
        ChatClient c = clients.client();
        if (c == null) return;
        c.stopPanel(paneId, new ChatClient.Callback<Void>() {
            @Override public void onSuccess(Void result) {
                Toast.makeText(context, "Stopping panel…", Toast.LENGTH_SHORT).show();
            }

            @Override public void onError(@NonNull String message) {
                Toast.makeText(context, "Stop failed: " + message, Toast.LENGTH_SHORT).show();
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
        dock.setVisibility(View.GONE);
        dock.reset();
        dock.showLog();
    }

    // ------------------------------------------------------------------ floating buttons and menu

    @Nullable
    private ChatModels.Panel find(@NonNull String paneId) {
        for (ChatModels.Panel p : panels) if (p.paneId.equals(paneId)) return p;
        return null;
    }

    @NonNull
    private List<ChatModels.Panel> floatingPanels() {
        List<ChatModels.Panel> list = new ArrayList<>();
        for (ChatModels.Panel p : panels) if (!p.paneId.equals(dockedId)) list.add(p);
        return list;
    }

    private void applyInsets() {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) column.getLayoutParams();
        lp.bottomMargin = dp(bottomInsetDp);
        lp.setMarginEnd(dp(endInsetDp));
        column.setLayoutParams(lp);
    }

    private void rebuildFloating() {
        column.removeAllViews();
        List<ChatModels.Panel> list = floatingPanels();
        // The host lists the oldest first: the newest is on top. No title label: the docked view and the
        // long-press menu name it, and the button's content description does for screen readers
        for (int i = list.size() - 1; i >= 0; i--) {
            ChatModels.Panel p = list.get(i);
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClipChildren(false);
            row.addView(button(p));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < list.size() - 1) lp.topMargin = dp(8);
            column.addView(row, lp);
        }
        if (menuPaneId != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) menuCard.getLayoutParams();
            lp.bottomMargin = dp(bottomInsetDp) + column.getChildCount() * dp(56) + dp(4);
            menuCard.setLayoutParams(lp);
        }
        boolean has = !list.isEmpty();
        if (has != hadFloating) {
            hadFloating = has;
            if (onFloatingChanged != null) onFloatingChanged.run();
        }
    }

    @NonNull
    private View button(@NonNull ChatModels.Panel p) {
        int fill = ColorUtils.blendARGB(surface, fg, dark ? 0.16f : 0.08f);
        FrameLayout root = new FrameLayout(context);
        root.setClipChildren(false);
        if (ChatModels.Panel.PROGRESS.equals(p.kind)) return progressButton(p, fill);
        ImageView icon = new ImageView(context);
        icon.setImageResource(iconFor(p.kind));
        icon.setImageTintList(ColorStateList.valueOf(fg));
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        icon.setPadding(dp(12), dp(12), dp(12), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(fill);
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(0xFF000000);
        icon.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 60)),
            bg, mask));
        icon.setElevation(dp(3));
        root.addView(icon, new FrameLayout.LayoutParams(dp(48), dp(48)));
        if (p.isLog()) {
            StatusDot dot = new StatusDot(context, fill, dp(2));
            dot.setStatus(p.running, p.exitStatus);
            dot.setElevation(dp(4));
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.TOP | Gravity.END);
            root.addView(dot, dlp);
        }
        root.setContentDescription("Panel " + p.title + ", " + statusWord(p));
        root.setClickable(true);
        root.setFocusable(true);
        root.setOnClickListener(v -> dock(p.paneId));
        root.setOnLongClickListener(v -> {
            showMenu(p.paneId);
            return true;
        });
        root.setTag(p.paneId);
        return root;
    }

    private static int iconFor(@NonNull String kind) {
        switch (kind) {
            case ChatModels.Panel.DIFF: return R.drawable.ui_ic_panel_diff;
            case ChatModels.Panel.IMAGE: return R.drawable.ui_ic_photo_library;
            case ChatModels.Panel.FILE: return R.drawable.ui_ic_article;
            default: return R.drawable.ui_ic_menu_terminal;
        }
    }

    private static String statusWord(@NonNull ChatModels.Panel p) {
        if (ChatModels.Panel.PROGRESS.equals(p.kind)) {
            return p.progress == null ? "progress" : p.progress.finishedCount() + " of " + p.progress.steps.size()
                + " steps";
        }
        return p.isLog() ? statusWord(p.running, p.exitStatus) : p.kind;
    }

    private static String statusWord(boolean running, @Nullable Integer exit) {
        return running ? "running" : exit == null ? "ended" : "exit " + exit;
    }

    /** The floating button of a progress panel: a ring of the finished steps with the count in it. */
    @NonNull
    private View progressButton(@NonNull ChatModels.Panel p, int fill) {
        ChatPanelBodies.ProgressRing ring = new ChatPanelBodies.ProgressRing(context, fill,
            ColorUtils.setAlphaComponent(muted, 70), AMBER, fg);
        ring.setProgress(p.progress, green);
        FrameLayout root = new FrameLayout(context);
        root.setClipChildren(false);
        root.addView(ring, new FrameLayout.LayoutParams(dp(48), dp(48)));
        root.setContentDescription("Panel " + p.title + ", " + statusWord(p));
        root.setClickable(true);
        root.setFocusable(true);
        root.setOnClickListener(v -> dock(p.paneId));
        root.setOnLongClickListener(v -> {
            showMenu(p.paneId);
            return true;
        });
        root.setTag(p.paneId);
        return root;
    }

    private void fillMenu() {
        menuCard.removeAllViews();
        String id = menuPaneId;
        ChatModels.Panel p = id == null ? null : find(id);
        if (p == null) return;
        TextView head = new TextView(context);
        head.setText(p.title + " \u00b7 " + statusWord(p));
        head.setTextSize(13f);
        head.setTextColor(muted);
        head.setSingleLine(true);
        head.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.setPadding(dp(12), dp(8), dp(12), dp(4));
        menuCard.addView(head);
        TextView open = menuRow("Open", iconFor(p.kind), fg, 0);
        open.setOnClickListener(v -> dock(p.paneId));
        menuCard.addView(open, rowLp());
        if (p.isLog() && p.running) {
            int ink = dark ? 0xFFFF8A8A : 0xFFB3261E;
            TextView stop = menuRow(stopArmed ? "Stop \u00b7 tap again to confirm" : "Stop", R.drawable.ui_ic_stop, ink,
                stopArmed ? (dark ? 0xFF3A1C22 : 0xFFFBE4E4) : 0);
            if (stopArmed) stop.setTypeface(Typeface.DEFAULT_BOLD);
            stop.setOnClickListener(v -> onStopTapped());
            menuCard.addView(stop, rowLp());
        }
    }

    private LinearLayout.LayoutParams rowLp() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
    }

    @NonNull
    private TextView menuRow(@NonNull String text, int icon, int ink, int fill) {
        TextView t = new TextView(context);
        t.setText(text);
        t.setTextSize(16f);
        t.setTextColor(ink);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
        t.setCompoundDrawableTintList(ColorStateList.valueOf(ink));
        t.setCompoundDrawablePadding(dp(12));
        t.setPadding(dp(12), 0, dp(12), 0);
        t.setClickable(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(fill);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 60)), bg, null));
        return t;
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

    private int dockHeightPx() {
        int max = Math.round(context.getResources().getDisplayMetrics().heightPixels * 0.6f);
        int h = Math.round(prefs.getInt("dock_dp", DEFAULT_DOCK_DP) * density);
        return Math.max(dp(MIN_DOCK_DP), Math.min(max, h));
    }

    /** The docked view: a title row, the lines, a drag handle at the bottom. */
    private final class Dock extends LinearLayout {
        private final StatusDot dot;
        private final TextView title;
        private final TextView exit;
        private final RecyclerView list;
        private final FrameLayout bodyHost;
        private final int codeBg;
        @Nullable private View body;
        private final LineAdapter adapter = new LineAdapter();
        private final LinearLayoutManager lm;

        Dock(Context c) {
            super(c);
            setOrientation(VERTICAL);
            codeBg = ColorUtils.blendARGB(surface, Color.BLACK, dark ? 0.25f : 0.03f);
            setBackgroundColor(codeBg);
            setClickable(true);

            LinearLayout bar = new LinearLayout(c);
            bar.setOrientation(HORIZONTAL);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setPadding(dp(14), dp(2), dp(2), dp(2));
            dot = new StatusDot(c, codeBg, 0);
            bar.addView(dot, new LayoutParams(dp(9), dp(9)));
            title = new TextView(c);
            title.setTextColor(fg);
            title.setTextSize(14f);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LayoutParams tlp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.setMarginStart(dp(8));
            bar.addView(title, tlp);
            exit = new TextView(c);
            exit.setTextSize(13f);
            exit.setTypeface(Typeface.DEFAULT_BOLD);
            exit.setVisibility(GONE);
            LayoutParams elp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.setMarginEnd(dp(2));
            bar.addView(exit, elp);
            ImageView minimise = new ImageView(c);
            minimise.setImageResource(R.drawable.ui_ic_menu_chevron_down);
            minimise.setImageTintList(ColorStateList.valueOf(muted));
            minimise.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            minimise.setPadding(dp(12), dp(12), dp(12), dp(12));
            minimise.setContentDescription("Float the panel");
            minimise.setClickable(true);
            minimise.setFocusable(true);
            minimise.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 60)),
                null, new GradientDrawable()));
            minimise.setOnClickListener(v -> floatDock());
            bar.addView(minimise, new LayoutParams(dp(44), dp(44)));
            addView(bar, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            addView(rule(), new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

            list = new RecyclerView(c);
            lm = new LinearLayoutManager(c);
            list.setLayoutManager(lm);
            list.setAdapter(adapter);
            list.setItemAnimator(null);
            list.setHasFixedSize(false);
            list.setOverScrollMode(OVER_SCROLL_NEVER);
            list.addOnScrollListener(new RecyclerView.OnScrollListener() {
                @Override public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                    // Only the user's own scrolling changes whether new lines pull the view down
                    if (rv.getScrollState() != RecyclerView.SCROLL_STATE_IDLE) following = !rv.canScrollVertically(1);
                }
            });
            bodyHost = new FrameLayout(c);
            bodyHost.addView(list, new FrameLayout.LayoutParams(-1, -1));
            addView(bodyHost, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            addView(rule(), new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

            FrameLayout handle = new FrameLayout(c);
            handle.setContentDescription("Resize the panel");
            View grip = new View(c);
            GradientDrawable gb = new GradientDrawable();
            gb.setCornerRadius(dp(2));
            gb.setColor(ColorUtils.blendARGB(codeBg, fg, 0.35f));
            grip.setBackground(gb);
            handle.addView(grip, new FrameLayout.LayoutParams(dp(40), dp(4), Gravity.CENTER));
            handle.setOnTouchListener(new OnTouchListener() {
                private float startY;
                private int startH;

                @Override public boolean onTouch(View v, MotionEvent e) {
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            startY = e.getRawY();
                            startH = Dock.this.getHeight();
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            setDockHeightPx(startH + Math.round(e.getRawY() - startY));
                            return true;
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            prefs.edit().putInt("dock_dp", Math.round(Dock.this.getLayoutParams().height / density))
                                .apply();
                            return true;
                        default:
                            return false;
                    }
                }
            });
            addView(handle, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(24)));
            setLayoutParams(new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dockHeightPx()));
        }

        private View rule() {
            View v = new View(getContext());
            v.setBackgroundColor(divider);
            return v;
        }

        void setDockHeightPx(int px) {
            int max = Math.round(getContext().getResources().getDisplayMetrics().heightPixels * 0.6f);
            ViewGroup.LayoutParams lp = getLayoutParams();
            lp.height = Math.max(dp(MIN_DOCK_DP), Math.min(max, px));
            setLayoutParams(lp);
        }

        void reset() {
            shownCount = 0;
            adapter.notifyDataSetChanged();
            ViewGroup.LayoutParams lp = getLayoutParams();
            if (lp != null) lp.height = dockHeightPx();
        }

        int codeBackground() {
            return codeBg;
        }

        /** Shows the log lines again (the body of any other kind is dropped). */
        void showLog() {
            if (body != null) {
                bodyHost.removeView(body);
                body = null;
            }
            list.setVisibility(VISIBLE);
            dot.setVisibility(VISIBLE);
        }

        /** Shows a diff, image, file or progress view in place of the log lines. */
        void setBody(@NonNull View view) {
            if (body == view) return;
            if (body != null) bodyHost.removeView(body);
            list.setVisibility(GONE);
            body = view;
            bodyHost.addView(view, new FrameLayout.LayoutParams(-1, -1));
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
            if (follow && now > 0) list.scrollToPosition(now - 1);
        }

        @NonNull
        RecyclerView list() {
            return list;
        }

        private final class LineAdapter extends RecyclerView.Adapter<LineHolder> {
            @NonNull @Override public LineHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
                TextView t = new TextView(parent.getContext());
                t.setTypeface(Typeface.MONOSPACE);
                t.setTextSize(12f);
                t.setTextColor(fg);
                t.setSingleLine(true);
                t.setEllipsize(null);
                t.setIncludeFontPadding(false);
                t.setPadding(dp(14), 0, dp(14), 0);
                t.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(19)));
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
            }

            @Override public int getItemCount() {
                return shownCount;
            }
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

        private void updatePulse() {
            boolean want = running && isAttachedToWindow() && ChatWorkingIndicator.animationsEnabled();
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
    RecyclerView linesForTest() {
        return dock.list();
    }

    int shownLines() {
        return shownCount;
    }

    private int dp(int v) {
        return Math.round(v * density);
    }
}
