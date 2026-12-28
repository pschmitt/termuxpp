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

/**
 * Over the messages of a conversation that moves to another host: the step, the numbers and what is possible meanwhile.
 * When it failed, why, until the user has read it. The gateway's part of it ({@link ChatMove}) may be missing.
 */
final class ChatMoveBanner {
    final LinearLayout root;
    final TextView title;
    final TextView step;
    final TextView note;
    /** Leads to the question on the other host; only while the app shows that host. */
    final TextView answer;
    final TextView cancel;
    final TextView again;
    final TextView dismiss;
    /** The last lines of an agent that ended over there. */
    final TextView said;
    private final ImageView icon;
    private final ChatMoveTrack track;
    private final Context context;
    private final int surface;
    /** Of the corners; none over the messages. */
    private float radius;
    @Nullable private ChatMoving shown;
    @Nullable private String shownFrom;
    private boolean shownReachable;
    @Nullable private ChatMove move;
    /** The move that a button was pressed for, whose answer has not come. */
    private long asked;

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
        said = text(12, fg);
        said.setTypeface(Typeface.MONOSPACE);
        said.setPadding(dp(10), dp(8), dp(10), dp(8));
        said.setBackground(PanelLook.shape(ColorUtils.setAlphaComponent(fg, 20), dp(10)));
        LinearLayout.LayoutParams lines = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        lines.topMargin = dp(8);
        root.addView(said, lines);
        note = text(13, muted);
        LinearLayout actions = new LinearLayout(context);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.addView(note, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        cancel = action(R.string.ui_move_cancel, R.drawable.ui_ic_close, fg);
        cancel.setOnClickListener(v -> cancel());
        again = action(R.string.ui_move_again, R.drawable.ui_ic_refresh, fg);
        again.setOnClickListener(v -> again());
        dismiss = action(R.string.ui_move_read, R.drawable.ui_ic_check, fg);
        dismiss.setOnClickListener(v -> {
            if (move != null) ChatGateway.get().dismissMove(move);
        });
        for (TextView view : new TextView[] {cancel, again, dismiss}) actions.addView(view);
        LinearLayout.LayoutParams below = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        below.topMargin = dp(8);
        root.addView(actions, below);
        PanelLook.show(said, false);
    }

    /** As a card, not across the whole width. */
    void setCard() {
        radius = dp(18);
    }

    private TextView action(int label, int icon, int color) {
        TextView view = text(14, color);
        view.setText(label);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        icon(view, icon, color);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(44));
        view.setPadding(dp(12), 0, dp(12), 0);
        android.util.TypedValue ripple = new android.util.TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        view.setBackgroundResource(ripple.resourceId);
        view.setVisibility(View.GONE);
        return view;
    }

    /** An icon before the text of a button. */
    static void icon(@NonNull TextView view, int icon, int color) {
        android.graphics.drawable.Drawable drawable = androidx.core.content.ContextCompat.getDrawable(view.getContext(), icon);
        if (drawable == null) return;
        float density = view.getResources().getDisplayMetrics().density;
        drawable = drawable.mutate();
        drawable.setTint(color);
        drawable.setBounds(0, 0, Math.round(18 * density), Math.round(18 * density));
        view.setCompoundDrawablesRelative(drawable, null, null, null);
        view.setCompoundDrawablePadding(Math.round(8 * density));
    }

    private void cancel() {
        ChatMove going = move;
        if (going == null || asked == going.id) return;
        asked = going.id;
        cancel.setEnabled(false);
        ChatGateway.get().cancelMove(going, new ChatClient.Callback<Void>() {
            // It stays pressed until the move is told to be over
            @Override public void onSuccess(Void nothing) { }
            @Override public void onError(@NonNull String message) { refused(message); }
        });
    }

    private void again() {
        ChatMove lost = move;
        if (lost == null || asked == lost.id) return;
        asked = lost.id;
        again.setEnabled(false);
        ChatGateway.get().repeatMove(lost, new ChatClient.Callback<ChatMove>() {
            @Override public void onSuccess(ChatMove begun) { }
            @Override public void onError(@NonNull String message) { refused(message); }
        });
    }

    private void refused(@NonNull String message) {
        asked = 0;
        cancel.setEnabled(true);
        again.setEnabled(true);
        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show();
    }

    /**
     * {@code move}: what the gateway tells; {@code hasWindow}: the conversation is open here, not shelved or recorded.
     * The rest as in {@link #bind(ChatMoving, String, boolean)}.
     */
    void bind(@Nullable ChatMoving moving, @Nullable String from, boolean reachable, @Nullable ChatMove move,
              boolean hasWindow) {
        if (move != null && move.isOver() && !move.hasFailed()) move = null;
        boolean fresh = !Objects.equals(move, this.move);
        this.move = move;
        // In its first moment only the gateway knows
        if (moving == null && move != null) moving = move.progress(ChatGateway.get().labelOf(move.to));
        if (move != null && asked != move.id) {
            cancel.setEnabled(true);
            again.setEnabled(true);
        }
        if (moving == null && move != null) {
            if (fresh || shown != null) showFailure(move);
            return;
        }
        PanelLook.show(said, false);
        PanelLook.show(again, false);
        PanelLook.show(dismiss, false);
        PanelLook.show(cancel, move != null && move.canBeCancelled());
        // A failure was shown
        if (moving == null && shown == null) root.setVisibility(View.GONE);
        bind(moving, from, reachable);
        if (moving == null) return;
        String details = moving.details();
        String asks = moving.asks() && move != null ? move.message : "";
        PanelLook.setText(note, (asks.isEmpty() ? "" : asks + "\n") + (details.isEmpty() ? "" : details + ". ")
            + (moving.asks() && !reachable ? context.getString(R.string.ui_move_answer_where, moving.to) + " " : "")
            + moving.rule(hasWindow));
    }

    private void showFailure(@NonNull ChatMove lost) {
        shown = null;
        track.bind(null);
        int color = ChatStateColors.failed(context);
        root.setBackground(PanelLook.shape(ColorUtils.blendARGB(surface, color, 0.12f), radius));
        icon.setImageResource(R.drawable.ui_ic_warning);
        icon.setImageTintList(ColorStateList.valueOf(color));
        title.setText(context.getString(R.string.ui_move_failed, ChatGateway.get().labelOf(lost.to)));
        step.setText(lost.message);
        note.setText("");
        PanelLook.setText(said, android.text.TextUtils.join("\n", lost.said));
        PanelLook.show(said, !lost.said.isEmpty());
        PanelLook.show(answer, false);
        PanelLook.show(cancel, false);
        PanelLook.show(again, true);
        PanelLook.show(dismiss, true);
        root.setVisibility(View.VISIBLE);
        root.announceForAccessibility(title.getText() + ". " + lost.message);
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
        root.setBackground(PanelLook.shape(ColorUtils.blendARGB(surface, color, 0.14f), radius));
        icon.setImageResource(moving.asks() ? R.drawable.ui_ic_help : R.drawable.ui_ic_action_switch);
        icon.setImageTintList(ColorStateList.valueOf(color));
        title.setText(context.getString(R.string.ui_move_title, from == null || from.isEmpty() ? "here" : from, moving.to));
        step.setText(moving.stepAndPercent());
        boolean there = moving.asks() && reachable;
        answer.setVisibility(there ? View.VISIBLE : View.GONE);
        answer.setBackground(PanelLook.shape(color, dp(22)));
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
