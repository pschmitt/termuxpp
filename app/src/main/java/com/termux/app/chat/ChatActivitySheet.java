package com.termux.app.chat;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The list behind the header's one button for what is beside the agent: its panels and background tasks in one
 * bottom sheet, ordered as in tmux-harness's web UI ({@link ChatBackground#entries}), and the read-only transcript
 * of a subagent. The list follows the conversation while it is open.
 */
final class ChatActivitySheet {
    private static final int PAGE = 50;
    private static final int MIN_ROW_DP = 56;

    private ChatActivitySheet() { }

    /** What the rows of the list do. */
    interface Actions {
        void openPanel(@NonNull String paneId);

        void openTask(@NonNull ChatModels.Task task);

        /** Ctrl-C to a log's command. */
        void stopPanel(@NonNull String paneId);

        void removePanel(@NonNull String paneId);
    }

    @DrawableRes
    static int iconFor(@NonNull String kind) {
        switch (kind) {
            case "agent": return R.drawable.ui_ic_program_agent;
            case "monitor": return R.drawable.ui_ic_program_monitor;
            default: return R.drawable.ui_ic_program_bash;
        }
    }

    @DrawableRes
    static int panelIconFor(@NonNull String kind) {
        switch (kind) {
            case ChatModels.Panel.DIFF: return R.drawable.ui_ic_panel_diff;
            case ChatModels.Panel.IMAGE: return R.drawable.ui_ic_photo_library;
            case ChatModels.Panel.FILE: return R.drawable.ui_ic_article;
            case ChatModels.Panel.PROGRESS: return R.drawable.ui_ic_panel_progress;
            default: return R.drawable.ui_ic_menu_terminal;
        }
    }

    /** The open list. */
    static final class ListSheet {
        private final Context context;
        private final BottomSheetDialog dialog;
        private final LinearLayout list;
        private final Actions actions;
        private final int accent;
        private final Live live;
        @NonNull private List<ChatModels.Panel> panels = Collections.emptyList();
        @NonNull private List<ChatModels.Task> tasks = Collections.emptyList();
        /** The finished tasks are listed. */
        private boolean unfolded;
        /** The panel a long press armed: its row offers Stop or Remove. */
        @Nullable private String armed;

        private ListSheet(@NonNull Context context, int accent, @NonNull Actions actions) {
            this.context = context;
            this.accent = accent;
            this.actions = actions;
            int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
            int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
            dialog = ChatSheets.create(context);
            LinearLayout sheet = sheetRoot(context, raised(context), muted);
            sheet.addView(handle(context, muted), handleLp(context));

            LinearLayout head = new LinearLayout(context);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setPadding(dp(context, 10), 0, dp(context, 10), dp(context, 12));
            ImageView icon = icon(context, R.drawable.ui_ic_layers, muted);
            head.addView(icon, new LinearLayout.LayoutParams(dp(context, 20), dp(context, 20)));
            TextView title = new TextView(context);
            title.setText("Panels and tasks");
            title.setTextColor(fg);
            title.setTextSize(16);
            title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
            title.setPadding(dp(context, 12), 0, 0, 0);
            head.addView(title);
            sheet.addView(head);
            View divider = new View(context);
            divider.setBackgroundColor(ColorUtils.setAlphaComponent(muted, 40));
            sheet.addView(divider, new LinearLayout.LayoutParams(-1, Math.max(1, dp(context, 1))));

            list = new LinearLayout(context);
            list.setOrientation(LinearLayout.VERTICAL);
            list.setPadding(0, dp(context, 6), 0, 0);
            list.setMinimumHeight(dp(context, 3 * MIN_ROW_DP));
            NestedScrollView scroll = new NestedScrollView(context);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.addView(list);
            sheet.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            live = new Live(context);
            dialog.setOnDismissListener(d -> live.stop());
            // Pulses and the tick pause while the sheet's window is not visible (the app is in the background)
            sheet.addView(new WindowProbe(context, live::setOnScreen), new LinearLayout.LayoutParams(0, 0));
            content = sheet;
        }

        private final View content;

        boolean isShowing() {
            return dialog.isShowing();
        }

        void dismiss() {
            dialog.dismiss();
        }

        /** The conversation's panels and tasks changed; the list is drawn again only then. */
        void update(@NonNull List<ChatModels.Panel> nextPanels, @NonNull List<ChatModels.Task> nextTasks) {
            if (nextPanels.equals(panels) && nextTasks.equals(tasks)) return;
            panels = new ArrayList<>(nextPanels);
            tasks = new ArrayList<>(nextTasks);
            render();
        }

        private void render() {
            live.clear();
            list.removeAllViews();
            long now = System.currentTimeMillis();
            for (ChatBackground.Entry e : ChatBackground.entries(panels, tasks, unfolded)) {
                if (e.panel != null) {
                    list.addView(panelRow(e.panel), rowLp(context));
                } else if (e.task != null) {
                    list.addView(taskRow(e.task, now), rowLp(context));
                } else {
                    list.addView(showFinished(context, e.finished, unfolded, () -> {
                        unfolded = !unfolded;
                        render();
                    }), rowLp(context));
                }
            }
            if (list.getChildCount() == 0) {
                TextView none = new TextView(context);
                none.setText("Nothing runs in the background.");
                none.setTextColor(ContextCompat.getColor(context, R.color.ui_on_surface_variant));
                none.setPadding(dp(context, 12), dp(context, 16), dp(context, 12), dp(context, 16));
                list.addView(none);
            }
            live.start();
        }

        private View panelRow(@NonNull ChatModels.Panel p) {
            ChatBackground.Status status = ChatBackground.status(p);
            int color = status == ChatBackground.Status.RUNNING ? ChatStateColors.working(context)
                : status == ChatBackground.Status.DONE ? ChatStateColors.done(context)
                : status == ChatBackground.Status.FAILED ? ChatStateColors.failed(context)
                : ChatStateColors.quiet(context);
            boolean stops = p.isLog() && p.running;
            String detail = ChatBackground.panelDetail(p);
            int end = status == ChatBackground.Status.DONE ? R.drawable.ui_ic_check
                : status == ChatBackground.Status.FAILED ? R.drawable.ui_ic_close : 0;
            boolean running = status == ChatBackground.Status.RUNNING;
            Row row = new Row(context, panelIconFor(p.kind), color, p.title, false, detail, running, end, true);
            row.view.setTag(p.paneId);
            row.view.setContentDescription(p.title + ", " + detail);
            row.view.setOnClickListener(v -> {
                if (p.paneId.equals(armed)) {
                    armed = null;
                    render();
                    return;
                }
                dismiss();
                actions.openPanel(p.paneId);
            });
            row.view.setOnLongClickListener(v -> {
                armed = p.paneId;
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                render();
                return true;
            });
            String act = stops ? "Stop" : "Remove";
            ViewCompat.addAccessibilityAction(row.view, act + " panel", (v, args) -> {
                end(p.paneId, stops);
                return true;
            });
            if (p.paneId.equals(armed)) row.offer(act, stops ? R.drawable.ui_ic_stop : R.drawable.ui_ic_delete,
                () -> end(p.paneId, stops));
            if (running) live.pulse(row.dot);
            return row.view;
        }

        private void end(@NonNull String paneId, boolean stop) {
            armed = null;
            if (stop) actions.stopPanel(paneId);
            else actions.removePanel(paneId);
            render();
        }

        private View taskRow(@NonNull ChatModels.Task t, long now) {
            boolean opens = ChatActivityFormat.opensTranscript(t);
            boolean command = ChatActivityFormat.copyable(t);
            int color = t.isRunning() ? ChatStateColors.working(context)
                : "completed".equals(t.status) ? ChatStateColors.done(context)
                : "failed".equals(t.status) ? ChatStateColors.failed(context) : ChatStateColors.quiet(context);
            int end = t.isRunning() ? 0 : "completed".equals(t.status) ? R.drawable.ui_ic_check
                : "failed".equals(t.status) ? R.drawable.ui_ic_close : R.drawable.ui_ic_stop;
            Row row = new Row(context, iconFor(t.kind), color, t.label, command,
                ChatActivityFormat.stateLine(t, now), t.isRunning(), end, opens);
            if (opens) {
                row.view.setOnClickListener(v -> {
                    dismiss();
                    actions.openTask(t);
                });
            } else {
                row.view.setClickable(false);
            }
            if (command) {
                row.view.setOnLongClickListener(v -> {
                    ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("command", t.label));
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show();
                    return true;
                });
            }
            if (t.isRunning()) {
                live.pulse(row.dot);
                live.track(row.detail, t);
            }
            return row.view;
        }
    }

    /**
     * Shows the list of {@code panels} and {@code tasks}. A tap on a panel or on a subagent with a transcript
     * opens it, a long press on a panel offers Stop or Remove, one on a command copies it.
     */
    @NonNull
    static ListSheet show(@NonNull Context context, @NonNull List<ChatModels.Panel> panels,
                          @NonNull List<ChatModels.Task> tasks, int accent, @NonNull Actions actions) {
        ListSheet sheet = new ListSheet(context, accent, actions);
        sheet.panels = new ArrayList<>(panels);
        sheet.tasks = new ArrayList<>(tasks);
        sheet.render();
        showBottom(sheet.dialog, sheet.content, 0.5f, ViewGroup.LayoutParams.WRAP_CONTENT);
        return sheet;
    }

    /** The sheet's surface: a little lighter than the chat in the dark, as the panels' sheet. */
    private static int raised(Context context) {
        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        return ColorUtils.blendARGB(surface, fg, ChatStateColors.dark(context) ? 0.08f : 0f);
    }

    /** One row: the kind's icon in its state's colour, the name over a quiet line, a mark and a chevron. */
    private static final class Row {
        final LinearLayout view;
        final TextView detail;
        final View dot;
        private final LinearLayout end;

        Row(Context context, @DrawableRes int iconRes, int color, String label, boolean command, String detailText,
            boolean running, @DrawableRes int mark, boolean opens) {
            int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
            int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
            view = new LinearLayout(context);
            view.setGravity(Gravity.CENTER_VERTICAL);
            view.setMinimumHeight(dp(context, MIN_ROW_DP));
            view.setPadding(dp(context, 10), dp(context, 6), dp(context, 6), dp(context, 6));
            view.setBackground(ripple(context, 0, muted));
            view.setClickable(true);
            view.setFocusable(true);
            view.addView(icon(context, iconRes, color),
                new LinearLayout.LayoutParams(dp(context, 20), dp(context, 20)));

            LinearLayout info = new LinearLayout(context);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setPadding(dp(context, 14), 0, dp(context, 8), 0);
            TextView name = new TextView(context);
            name.setText(label);
            name.setTextColor(fg);
            name.setTextSize(command ? 14 : 15);
            name.setTypeface(command ? Typeface.MONOSPACE : Typeface.SANS_SERIF, Typeface.BOLD);
            name.setSingleLine();
            name.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(name);
            detail = new TextView(context);
            detail.setText(detailText);
            detail.setTextColor(muted);
            detail.setTextSize(13);
            detail.setSingleLine();
            detail.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(detail);
            view.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            end = new LinearLayout(context);
            end.setGravity(Gravity.CENTER_VERTICAL);
            dot = new View(context);
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(color);
            dot.setBackground(dotBg);
            if (running) {
                end.addView(dot, new LinearLayout.LayoutParams(dp(context, 9), dp(context, 9)));
            } else if (mark != 0) {
                end.addView(icon(context, mark, color),
                    new LinearLayout.LayoutParams(dp(context, 18), dp(context, 18)));
            }
            ImageView chevron = icon(context, R.drawable.ui_ic_chevron_right, muted);
            chevron.setVisibility(opens ? View.VISIBLE : View.INVISIBLE);
            LinearLayout.LayoutParams chevronLp = new LinearLayout.LayoutParams(dp(context, 20), dp(context, 20));
            chevronLp.setMarginStart(dp(context, 10));
            end.addView(chevron, chevronLp);
            view.addView(end);
        }

        /** The mark and the chevron give way to the button a long press asks for. */
        void offer(String label, @DrawableRes int iconRes, Runnable act) {
            Context context = view.getContext();
            int red = ChatStateColors.failed(context);
            end.removeAllViews();
            LinearLayout button = new LinearLayout(context);
            button.setGravity(Gravity.CENTER);
            button.setMinimumHeight(dp(context, 48));
            button.setPadding(dp(context, 12), 0, dp(context, 12), 0);
            button.setBackground(ripple(context, ColorUtils.setAlphaComponent(red, 36), red));
            button.setClickable(true);
            button.setFocusable(true);
            button.setOnClickListener(v -> act.run());
            button.addView(icon(context, iconRes, red),
                new LinearLayout.LayoutParams(dp(context, 18), dp(context, 18)));
            TextView text = new TextView(context);
            text.setText(label);
            text.setTextColor(red);
            text.setTextSize(14);
            text.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            text.setPadding(dp(context, 6), 0, 0, 0);
            button.addView(text);
            end.addView(button);
        }
    }

    private static ImageView icon(Context context, @DrawableRes int res, int color) {
        ImageView icon = new ImageView(context);
        icon.setImageResource(res);
        icon.setImageTintList(ColorStateList.valueOf(color));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return icon;
    }

    /** The "Show N finished" row; it is a button, so it ripples and has a chevron. */
    private static View showFinished(Context context, int count, boolean open, Runnable onClick) {
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(context, 48));
        row.setPadding(dp(context, 10), 0, dp(context, 10), 0);
        row.setBackground(ripple(context, 0, muted));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(v -> onClick.run());
        ImageView arrow = icon(context, R.drawable.ui_ic_menu_chevron_down, muted);
        arrow.setRotation(open ? 180f : 0f);
        row.addView(arrow, new LinearLayout.LayoutParams(dp(context, 20), dp(context, 20)));
        TextView text = new TextView(context);
        text.setText(ChatActivityFormat.showFinishedLabel(count, open));
        text.setTextColor(muted);
        text.setTextSize(14);
        text.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        text.setPadding(dp(context, 14), 0, 0, 0);
        row.addView(text);
        return row;
    }

    /** A rounded ripple, over a filled card when {@code fill} is not 0. */
    private static RippleDrawable ripple(Context context, int fill, int accent) {
        GradientDrawable content = null;
        if (fill != 0) {
            content = new GradientDrawable();
            content.setCornerRadius(dp(context, 14));
            content.setColor(fill);
        }
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(context, 14));
        mask.setColor(Color.BLACK);
        return new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 70)), content, mask);
    }

    /** A zero-size view that reports whether its window is visible. */
    private static final class WindowProbe extends View {
        private final java.util.function.Consumer<Boolean> listener;

        WindowProbe(Context context, java.util.function.Consumer<Boolean> listener) {
            super(context);
            this.listener = listener;
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            listener.accept(visibility == VISIBLE);
        }
    }

    private static final class Live {
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final List<TextView> lines = new ArrayList<>();
        private final List<ChatModels.Task> running = new ArrayList<>();
        private final List<ObjectAnimator> pulses = new ArrayList<>();
        private boolean stopped;
        /** The sheet's window is on screen; the pulses and the tick pause while the app is in the background. */
        private boolean onScreen = true;
        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (stopped) return;
                long now = System.currentTimeMillis();
                for (int i = 0; i < lines.size(); i++) {
                    lines.get(i).setText(ChatActivityFormat.stateLine(running.get(i), now));
                }
                handler.postDelayed(this, 1000);
            }
        };

        Live(Context context) { }

        /** The time of a running task's line ticks. */
        void track(TextView line, ChatModels.Task task) {
            lines.add(line);
            running.add(task);
        }

        void pulse(View dot) {
            if (!ChatWorkingIndicator.animationsEnabled()) return;
            ObjectAnimator pulse = ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.3f);
            pulse.setDuration(900);
            pulse.setRepeatMode(ValueAnimator.REVERSE);
            pulse.setRepeatCount(ValueAnimator.INFINITE);
            pulses.add(pulse);
        }

        void clear() {
            handler.removeCallbacks(tick);
            for (ObjectAnimator a : pulses) a.cancel();
            pulses.clear();
            lines.clear();
            running.clear();
        }

        void start() {
            if (stopped || !onScreen) return;
            for (ObjectAnimator a : pulses) if (!a.isStarted()) a.start();
            handler.removeCallbacks(tick);
            if (!lines.isEmpty()) handler.postDelayed(tick, 1000);
        }

        /** Whether the sheet's window is visible: pauses the pulses and the tick while it is not. */
        void setOnScreen(boolean visible) {
            if (onScreen == visible) return;
            onScreen = visible;
            if (visible) {
                start();
                return;
            }
            handler.removeCallbacks(tick);
            for (ObjectAnimator a : pulses) a.cancel();
        }

        boolean isPulsing() {
            for (ObjectAnimator a : pulses) if (a.isStarted()) return true;
            return false;
        }

        void stop() {
            stopped = true;
            clear();
        }
    }

    /** A subagent's transcript, read only: the newest page, older ones when scrolled to the top. */
    static void showTranscript(@NonNull Context context, @NonNull ChatClient client, @NonNull String sessionId,
                               @NonNull ChatModels.Task task, int accent, @Nullable Runnable back) {
        String transcript = task.transcript;
        if (transcript == null) return;
        BottomSheetDialog dialog = ChatSheets.create(context);
        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        int shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);

        LinearLayout root = sheetRoot(context, surface, muted);
        root.setPadding(0, dp(context, 10), 0, 0);
        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(context, back != null ? 2 : 14), dp(context, 4), dp(context, 10), dp(context, 8));
        if (back != null) {
            ImageView up = icon(context, R.drawable.ui_ic_chevron_left, muted);
            up.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            up.setContentDescription("All panels and tasks");
            up.setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12));
            up.setBackground(ripple(context, 0, muted));
            up.setOnClickListener(v -> {
                dialog.dismiss();
                back.run();
            });
            header.addView(up, new LinearLayout.LayoutParams(dp(context, 48), dp(context, 48)));
        }
        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(context);
        name.setText(task.label);
        name.setTextColor(fg);
        name.setTextSize(15);
        name.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(name);
        TextView sub = new TextView(context);
        sub.setText((task.detail != null ? task.detail + " · " : "") + task.status + " · read only");
        sub.setTextColor(muted);
        sub.setTextSize(11);
        sub.setSingleLine();
        titleCol.addView(sub);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView close = new TextView(context);
        close.setText("×");
        close.setTextColor(muted);
        close.setTextSize(18);
        close.setGravity(Gravity.CENTER);
        close.setPadding(dp(context, 12), dp(context, 2), dp(context, 12), dp(context, 2));
        GradientDrawable closeBg = new GradientDrawable();
        closeBg.setCornerRadius(dp(context, 12));
        closeBg.setColor(ColorUtils.setAlphaComponent(shelf, 220));
        close.setBackground(closeBg);
        close.setOnClickListener(v -> dialog.dismiss());
        header.addView(close);
        root.addView(header);

        TextView status = new TextView(context);
        status.setText("Loading…");
        status.setTextColor(muted);
        status.setTextSize(13);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(context, 24), 0, dp(context, 24));
        root.addView(status);

        RecyclerView recycler = new RecyclerView(context);
        LinearLayoutManager lm = new LinearLayoutManager(context);
        recycler.setLayoutManager(lm);
        ChatAdapter adapter = new ChatAdapter(context,
            (urls, idx) -> ChatImageViewerDialog.show(context, client, urls, idx),
            path -> ChatFilePreviewDialog.show(context, client, sessionId, path));
        adapter.setClient(client);
        recycler.setAdapter(adapter);
        recycler.setVisibility(View.GONE);
        root.addView(recycler, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        List<ChatModels.Item> items = new ArrayList<>();
        Integer[] cursor = { null };
        boolean[] loading = { false };
        boolean[] more = { true };
        Runnable[] load = new Runnable[1];
        load[0] = () -> {
            if (loading[0] || !more[0] || !dialog.isShowing()) return;
            loading[0] = true;
            boolean first = items.isEmpty();
            client.fetchTaskItems(sessionId, transcript, PAGE, cursor[0],
                new ChatClient.Callback<ChatClient.ItemsPage>() {
                    @Override
                    public void onSuccess(ChatClient.ItemsPage page) {
                        loading[0] = false;
                        int before = adapter.getItemCount();
                        items.addAll(0, page.items);
                        cursor[0] = page.nextCursor;
                        more[0] = page.nextCursor != null;
                        adapter.submitList(new ArrayList<>(items));
                        if (items.isEmpty()) {
                            status.setText("The subagent has not written anything yet.");
                            return;
                        }
                        status.setVisibility(View.GONE);
                        recycler.setVisibility(View.VISIBLE);
                        if (first) {
                            recycler.scrollToPosition(adapter.getItemCount() - 1);
                        } else {
                            lm.scrollToPositionWithOffset(adapter.getItemCount() - before, 0);
                        }
                    }

                    @Override
                    public void onError(@NonNull String message) {
                        loading[0] = false;
                        if (items.isEmpty()) status.setText("Could not load the transcript: " + message);
                    }
                });
        };
        recycler.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (dy < 0 && lm.findFirstVisibleItemPosition() <= 2) load[0].run();
            }
        });
        showBottom(dialog, root, 0.55f,
            Math.round(context.getResources().getDisplayMetrics().heightPixels * 0.85f));
        load[0].run();
    }

    private static LinearLayout sheetRoot(Context context, int surface, int muted) {
        LinearLayout sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        float r = dp(context, 22);
        bg.setCornerRadii(new float[] {r, r, r, r, 0f, 0f, 0f, 0f});
        bg.setColor(surface);
        bg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 28));
        sheet.setBackground(bg);
        sheet.setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 22));
        return sheet;
    }

    private static View handle(Context context, int muted) {
        View handle = new View(context);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(dp(context, 2));
        handleBg.setColor(ColorUtils.setAlphaComponent(muted, 95));
        handle.setBackground(handleBg);
        return handle;
    }

    private static LinearLayout.LayoutParams handleLp(Context context) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(context, 36), dp(context, 4));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.bottomMargin = dp(context, 14);
        return lp;
    }

    private static LinearLayout.LayoutParams rowLp(Context context) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(context, 4);
        return lp;
    }

    private static void showBottom(BottomSheetDialog dialog, View content, float dim, int height) {
        ChatSheets.show(dialog, content, dim, height, false);
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
