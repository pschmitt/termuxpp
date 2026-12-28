package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.termux.R;
import com.termux.app.PanelLook;

import java.util.Objects;

/** Over the messages of a conversation that moves to another host: the step, the numbers and what is possible meanwhile. */
final class ChatMoveBanner {
    final LinearLayout root;
    final TextView title;
    final TextView step;
    final TextView note;
    /** Leads to the question on the other host; only while the app shows that host. */
    final TextView answer;
    private final ImageView icon;
    private final ChatMoveTrack track;
    private final Context context;
    private final int surface;
    @Nullable private ChatMoving shown;
    @Nullable private String shownFrom;
    private boolean shownReachable;

    ChatMoveBanner(@NonNull Context context, int surface, int fg, int muted, @NonNull Runnable onAnswer) {
        this.context = context;
        this.surface = surface;
        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(10), dp(16), dp(12));
        root.setClickable(true);
        root.setSoundEffectsEnabled(false);
        root.setVisibility(View.GONE);

        LinearLayout top = new LinearLayout(context);
        top.setGravity(Gravity.CENTER_VERTICAL);
        icon = new ImageView(context);
        top.addView(icon, new LinearLayout.LayoutParams(dp(20), dp(20)));
        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        title = text(15, fg);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        step = text(14, muted);
        texts.addView(title);
        texts.addView(step);
        LinearLayout.LayoutParams middle = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        middle.setMarginStart(dp(12));
        top.addView(texts, middle);
        answer = text(14, fg);
        answer.setText(R.string.ui_move_answer);
        answer.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        answer.setGravity(Gravity.CENTER);
        answer.setMinHeight(dp(44));
        answer.setPadding(dp(16), 0, dp(16), 0);
        answer.setOnClickListener(v -> onAnswer.run());
        answer.setVisibility(View.GONE);
        LinearLayout.LayoutParams end = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        end.setMarginStart(dp(8));
        top.addView(answer, end);
        root.addView(top);

        track = new ChatMoveTrack(context);
        LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        line.topMargin = dp(8);
        root.addView(track, line);
        note = text(13, muted);
        LinearLayout.LayoutParams below = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        below.topMargin = dp(8);
        root.addView(note, below);
    }

    /** {@code from}: the host it is on now; {@code reachable}: the app shows the conversation on the other host. */
    void bind(@Nullable ChatMoving moving, @Nullable String from, boolean reachable) {
        if (Objects.equals(moving, shown) && Objects.equals(from, shownFrom) && reachable == shownReachable) return;
        boolean stepChanged = moving != null && (shown == null || !moving.phase.equals(shown.phase));
        shown = moving;
        shownFrom = from;
        shownReachable = reachable;
        track.bind(moving);
        root.setVisibility(moving == null ? View.GONE : View.VISIBLE);
        if (moving == null) return;
        int color = ChatMoveTrack.color(context, moving);
        root.setBackgroundColor(ColorUtils.blendARGB(surface, color, 0.14f));
        icon.setImageResource(moving.asks() ? R.drawable.ui_ic_help : R.drawable.ui_ic_action_switch);
        icon.setImageTintList(ColorStateList.valueOf(color));
        title.setText(context.getString(R.string.ui_move_title, from == null || from.isEmpty() ? "here" : from, moving.to));
        step.setText(moving.stepAndPercent());
        boolean there = moving.asks() && reachable;
        answer.setVisibility(there ? View.VISIBLE : View.GONE);
        answer.setBackground(com.termux.app.PanelLook.shape(color, dp(22)));
        answer.setTextColor(ColorUtils.calculateLuminance(color) > 0.35 ? 0xFF1B1B1F : Color.WHITE);
        String details = moving.details();
        note.setText((details.isEmpty() ? "" : details + ". ")
            + (moving.asks() && !reachable ? context.getString(R.string.ui_move_answer_where, moving.to) + " " : "")
            + moving.rule());
        // A screen reader hears of the steps, not of every megabyte
        if (stepChanged) root.announceForAccessibility(title.getText() + ". " + moving.step());
    }

    private TextView text(int sp, int color) {
        TextView view = new TextView(context);
        view.setTextSize(sp);
        view.setTextColor(color);
        return view;
    }

    private int dp(int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
