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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDialog;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.termux.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Bottom sheet listing the background commands, monitors and subagents of a session (running first, then the
 * recent finished ones), and the read-only transcript of a subagent.
 */
final class ChatActivitySheet {
    private static final int PAGE = 50;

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

    /** Lists {@code tasks}; a tap on a subagent with a transcript opens it through {@code client}. */
    static void show(@NonNull Context context, @NonNull ChatClient client, @NonNull String sessionId,
                     @NonNull List<ChatModels.Task> tasks, int accent) {
        AppCompatDialog dialog = new AppCompatDialog(context);
        dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE);
        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        int shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);

        LinearLayout sheet = sheetRoot(context, surface, muted);
        sheet.addView(handle(context, muted), handleLp(context));

        TextView title = new TextView(context);
        int running = ChatActivityFormat.running(tasks);
        title.setText(running > 0 ? "Activity · " + running + " running" : "Activity");
        title.setTextColor(fg);
        title.setTextSize(16);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.bottomMargin = dp(context, 10);
        sheet.addView(title, titleLp);

        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        long now = System.currentTimeMillis();
        for (ChatModels.Task t : ChatActivityFormat.ordered(tasks)) {
            list.addView(row(context, t, now, shelf, fg, muted, accent, () -> {
                if (t.transcript == null) return;
                dialog.dismiss();
                showTranscript(context, client, sessionId, t, accent);
            }), rowLp(context));
        }
        if (tasks.isEmpty()) {
            TextView empty = new TextView(context);
            empty.setText("Nothing running in the background.");
            empty.setTextColor(muted);
            empty.setTextSize(13);
            empty.setPadding(0, dp(context, 8), 0, dp(context, 8));
            list.addView(empty);
        }
        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(list);
        sheet.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        showBottom(dialog, sheet, 0.5f, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static View row(Context context, ChatModels.Task t, long now, int shelf, int fg, int muted,
                            int accent, Runnable onClick) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(context, 14));
        bg.setColor(ColorUtils.setAlphaComponent(shelf, 200));
        row.setBackground(bg);
        int color = statusColor(t.status, accent);

        ImageView icon = new ImageView(context);
        icon.setImageResource(iconFor(t.kind));
        icon.setImageTintList(ColorStateList.valueOf(color));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(context, 20), dp(context, 20));
        iconLp.setMarginEnd(dp(context, 12));
        row.addView(icon, iconLp);

        LinearLayout info = new LinearLayout(context);
        info.setOrientation(LinearLayout.VERTICAL);
        TextView label = new TextView(context);
        label.setText(t.label);
        label.setTextColor(fg);
        label.setTextSize(13.5f);
        label.setMaxLines(2);
        label.setEllipsize(TextUtils.TruncateAt.END);
        if ("shell".equals(t.kind) || "monitor".equals(t.kind)) label.setTypeface(Typeface.MONOSPACE);
        info.addView(label);
        String detail = t.detail != null ? t.detail : "";
        if (t.transcript != null) detail = detail.isEmpty() ? "view transcript" : detail + " · view transcript";
        if (!detail.isEmpty()) {
            TextView sub = new TextView(context);
            sub.setText(detail);
            sub.setTextColor(muted);
            sub.setTextSize(11.5f);
            sub.setSingleLine();
            sub.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(sub);
        }
        row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        LinearLayout right = new LinearLayout(context);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setGravity(Gravity.END);
        TextView status = new TextView(context);
        status.setText(t.status);
        status.setTextColor(color);
        status.setTextSize(11.5f);
        status.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        right.addView(status);
        String elapsed = ChatActivityFormat.elapsed(t, now);
        if (!elapsed.isEmpty()) {
            TextView time = new TextView(context);
            time.setText(elapsed);
            time.setTextColor(muted);
            time.setTextSize(11);
            time.setTypeface(Typeface.MONOSPACE);
            right.addView(time);
        }
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rightLp.setMarginStart(dp(context, 10));
        row.addView(right, rightLp);

        if (t.transcript != null) row.setOnClickListener(v -> onClick.run());
        return row;
    }

    /** A subagent's transcript, read only: the newest page, older ones when scrolled to the top. */
    static void showTranscript(@NonNull Context context, @NonNull ChatClient client, @NonNull String sessionId,
                               @NonNull ChatModels.Task task, int accent) {
        String transcript = task.transcript;
        if (transcript == null) return;
        AppCompatDialog dialog = new AppCompatDialog(context);
        dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE);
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
        lp.bottomMargin = dp(context, 8);
        return lp;
    }

    private static void showBottom(AppCompatDialog dialog, View content, float dim, int height) {
        dialog.setContentView(content);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, height);
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.dimAmount = dim;
            window.setAttributes(lp);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        dialog.show();
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
