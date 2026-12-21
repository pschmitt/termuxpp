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
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Bottom sheet listing the background commands, monitors and subagents of a session (running first, then the
 * recent finished ones), and the read-only transcript of a subagent.
 */
final class ChatActivitySheet {
    private static final int PAGE = 50;
    private static final int MIN_ROW_DP = 56;

    private ChatActivitySheet() { }

    @DrawableRes
    static int iconFor(@NonNull String kind) {
        switch (kind) {
            case "agent": return R.drawable.ui_ic_program_agent;
            case "monitor": return R.drawable.ui_ic_program_monitor;
            default: return R.drawable.ui_ic_program_bash;
        }
    }

    static int statusColor(@NonNull String status, int accent) {
        switch (status) {
            case "completed": return 0xFFA3BE8C;
            case "failed": return 0xFFEF5350;
            case "killed": return 0xFFEBCB8B;
            default: return accent;
        }
    }

    /**
     * Lists {@code tasks} in sections (subagents, background commands, monitors), the running ones first. A tap
     * on a subagent with a transcript opens it through {@code client}; a long press on a command copies it.
     */
    static void show(@NonNull Context context, @NonNull ChatClient client, @NonNull String sessionId,
                     @NonNull List<ChatModels.Task> tasks, int accent) {
        BottomSheetDialog dialog = ChatSheets.create(context);
        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);

        LinearLayout sheet = sheetRoot(context, surface, muted);
        sheet.addView(handle(context, muted), handleLp(context));

        TextView title = new TextView(context);
        title.setText("Activity");
        title.setTextColor(fg);
        title.setTextSize(18);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        sheet.addView(title);
        String summary = ChatActivityFormat.summary(tasks);
        TextView sub = new TextView(context);
        sub.setText(summary.isEmpty() ? "Nothing running in the background." : summary);
        sub.setTextColor(muted);
        sub.setTextSize(13);
        sub.setPadding(0, dp(context, 2), 0, dp(context, 12));
        sheet.addView(sub);

        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        NestedScrollView scroll = new NestedScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(list);
        sheet.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Live live = new Live(context);
        dialog.setOnDismissListener(d -> live.stop());
        // Pulses and the tick pause while the sheet's window is not visible (the app is in the background)
        sheet.addView(new WindowProbe(context, live::setOnScreen), new LinearLayout.LayoutParams(0, 0));
        Set<String> expanded = new HashSet<>();
        Runnable[] render = new Runnable[1];
        render[0] = () -> {
            live.clear();
            list.removeAllViews();
            long now = System.currentTimeMillis();
            for (ChatActivityFormat.Section section : ChatActivityFormat.sections(tasks)) {
                list.addView(sectionHeader(context, section, muted), headerLp(context));
                boolean open = expanded.contains(section.kind);
                for (ChatModels.Task t : section.running) {
                    list.addView(row(context, t, now, live, accent, () -> open(dialog, context, client, sessionId,
                        t, accent)), rowLp(context));
                }
                if (!section.hasFinished()) continue;
                list.addView(showFinished(context, section, open, accent, () -> {
                    if (!expanded.remove(section.kind)) expanded.add(section.kind);
                    render[0].run();
                }), rowLp(context));
                if (open) {
                    for (ChatModels.Task t : section.finished) {
                        list.addView(row(context, t, now, live, accent, () -> open(dialog, context, client,
                            sessionId, t, accent)), rowLp(context));
                    }
                }
            }
            live.start();
        };
        render[0].run();
        showBottom(dialog, sheet, 0.5f, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static void open(BottomSheetDialog dialog, Context context, ChatClient client, String sessionId,
                             ChatModels.Task t, int accent) {
        dialog.dismiss();
        showTranscript(context, client, sessionId, t, accent);
    }

    /** Header of a section: its name and how many entries it holds. */
    private static View sectionHeader(Context context, ChatActivityFormat.Section section, int muted) {
        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(context, 4), 0, dp(context, 4), 0);
        ImageView icon = new ImageView(context);
        icon.setImageResource(iconFor(section.kind));
        icon.setImageTintList(ColorStateList.valueOf(muted));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(context, 16), dp(context, 16));
        iconLp.setMarginEnd(dp(context, 8));
        header.addView(icon, iconLp);
        TextView text = new TextView(context);
        text.setText(ChatActivityFormat.sectionTitle(section.kind) + " · " + section.count());
        text.setTextColor(muted);
        text.setTextSize(12.5f);
        text.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        text.setLetterSpacing(0.03f);
        header.addView(text);
        return header;
    }

    /** The "Show N finished" row of a collapsed section; it is a button, so it ripples and has a chevron. */
    private static View showFinished(Context context, ChatActivityFormat.Section section, boolean open,
                                     int accent, Runnable onClick) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(context, MIN_ROW_DP));
        row.setPadding(dp(context, 12), 0, dp(context, 12), 0);
        row.setBackground(ripple(context, 0, accent));
        row.setClickable(true);
        row.setOnClickListener(v -> onClick.run());
        TextView text = new TextView(context);
        text.setText(ChatActivityFormat.showFinishedLabel(section.finished.size(), open));
        text.setTextColor(accent);
        text.setTextSize(13.5f);
        text.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ImageView arrow = chevron(context, R.drawable.ui_ic_menu_chevron_down, accent);
        arrow.setRotation(open ? 180f : 0f);
        row.addView(arrow);
        return row;
    }

    private static ImageView chevron(Context context, @DrawableRes int res, int color) {
        ImageView chevron = new ImageView(context);
        chevron.setImageResource(res);
        chevron.setImageTintList(ColorStateList.valueOf(color));
        chevron.setLayoutParams(new LinearLayout.LayoutParams(dp(context, 20), dp(context, 20)));
        return chevron;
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

    private static View row(Context context, ChatModels.Task t, long now, Live live, int accent,
                            Runnable onClick) {
        int shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        boolean opens = ChatActivityFormat.opensTranscript(t);
        boolean command = ChatActivityFormat.copyable(t);
        int color = statusColor(t.status, accent);

        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(context, MIN_ROW_DP));
        row.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
        if (opens) {
            // Looks like a button: a filled card with a ripple and a chevron.
            row.setBackground(ripple(context, ColorUtils.setAlphaComponent(shelf, 220), accent));
            row.setClickable(true);
            row.setOnClickListener(v -> onClick.run());
        }
        if (command) {
            row.setOnLongClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("command", t.label));
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show();
                return true;
            });
        }

        FrameLayout badge = new FrameLayout(context);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setShape(GradientDrawable.OVAL);
        badgeBg.setColor(ColorUtils.setAlphaComponent(color, 40));
        badge.setBackground(badgeBg);
        ImageView icon = new ImageView(context);
        icon.setImageResource(iconFor(t.kind));
        icon.setImageTintList(ColorStateList.valueOf(color));
        badge.addView(icon, new FrameLayout.LayoutParams(dp(context, 20), dp(context, 20), Gravity.CENTER));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(dp(context, 36), dp(context, 36));
        badgeLp.setMarginEnd(dp(context, 12));
        row.addView(badge, badgeLp);

        LinearLayout info = new LinearLayout(context);
        info.setOrientation(LinearLayout.VERTICAL);
        TextView label = new TextView(context);
        label.setText(t.label);
        label.setTextColor(fg);
        label.setTextSize(command ? 13 : 14);
        label.setSingleLine();
        label.setEllipsize(TextUtils.TruncateAt.END);
        if (command) label.setTypeface(Typeface.MONOSPACE);
        info.addView(label);

        LinearLayout state = new LinearLayout(context);
        state.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(context);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(color);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(context, 7), dp(context, 7));
        dotLp.setMarginEnd(dp(context, 6));
        state.addView(dot, dotLp);
        TextView line = new TextView(context);
        line.setText(ChatActivityFormat.stateLine(t, now));
        line.setTextColor(muted);
        line.setTextSize(12);
        line.setSingleLine();
        line.setEllipsize(TextUtils.TruncateAt.END);
        state.addView(line);
        LinearLayout.LayoutParams stateLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stateLp.topMargin = dp(context, 2);
        info.addView(state, stateLp);
        row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (t.isRunning()) live.track(dot, line, t);

        if (opens) {
            LinearLayout.LayoutParams chevronLp = new LinearLayout.LayoutParams(dp(context, 20), dp(context, 20));
            chevronLp.setMarginStart(dp(context, 8));
            ImageView chevron = chevron(context, R.drawable.ui_ic_chevron_right, muted);
            row.addView(chevron, chevronLp);
        }
        return row;
    }

    /**
     * The running rows: their time ticks every second and their dot pulses (unless the system's animations are
     * off). Stopped when the sheet goes away.
     */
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

        void track(View dot, TextView line, ChatModels.Task task) {
            lines.add(line);
            running.add(task);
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
                               @NonNull ChatModels.Task task, int accent) {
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
        header.setPadding(dp(context, 14), dp(context, 4), dp(context, 10), dp(context, 8));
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

    private static LinearLayout.LayoutParams headerLp(Context context) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(context, 10);
        lp.bottomMargin = dp(context, 6);
        return lp;
    }

    private static void showBottom(BottomSheetDialog dialog, View content, float dim, int height) {
        ChatSheets.show(dialog, content, dim, height, false);
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
