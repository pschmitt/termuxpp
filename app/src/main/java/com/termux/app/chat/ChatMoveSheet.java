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
import android.widget.Toast;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;
import com.termux.app.HostLooks;
import com.termux.app.PanelLook;

import org.json.JSONArray;

import java.util.List;

/**
 * Sends a conversation to another host: which one, then what goes along and what stays behind, as the web page of
 * tmux-harness asks it. For a conversation that moves already it shows how far that is, or why it failed.
 */
final class ChatMoveSheet {
    /** What the sheet asks of the {@link ChatGateway}. */
    interface Moves {
        @NonNull List<ChatMove.Place> places();

        /** The one that goes on, or failed; null when there is nothing to say. */
        @Nullable ChatMove current();

        @Nullable ChatMove byId(long id);

        /** What the conversation's own host says of the move, with the numbers; null when it says nothing. */
        @Nullable ChatMoving progress();

        /** {@code leave}: the project's git state is not to go along. */
        void plan(@NonNull String to, boolean leave, @NonNull ChatClient.Callback<ChatMove.Plan> callback);

        void start(@NonNull String to, @NonNull JSONArray accepted, boolean open, boolean leave,
                   @NonNull ChatClient.Callback<ChatMove> callback);
    }

    final BottomSheetDialog dialog;
    /** What the sheet shows now, below its title. */
    final LinearLayout body;
    private final Context context;
    private final PanelLook look;
    private final ChatMove.Subject subject;
    private final Moves moves;
    private final TextView title;
    private final ChatSessionHub.Listener hub = this::follow;
    /** The answers to what was asked for another host, or before, are dropped. */
    private int request;
    private boolean open;
    /** The project's commits and changed files go along. */
    private boolean along = true;
    private boolean starting;
    /** The move the sheet shows; 0 while it asks. */
    private long shown;
    @Nullable private ChatMoveBanner banner;

    private ChatMoveSheet(@NonNull Context context, int accent, @NonNull ChatMove.Subject subject, @NonNull Moves moves) {
        this.context = context;
        this.subject = subject;
        this.moves = moves;
        look = new PanelLook(context, accent);
        dialog = ChatSheets.create(context);
        LinearLayout sheet = ChatModeSheet.frame(context, dialog);
        title = look.text(18, look.fg, true);
        ViewCompat.setAccessibilityHeading(title, true);
        sheet.addView(title);
        TextView name = look.text(14, look.muted, false);
        name.setText(subject.title);
        sheet.addView(name);
        body = look.column();
        NestedScrollView scroll = new NestedScrollView(context);
        scroll.addView(body);
        sheet.addView(scroll);
        ChatMove now = moves.current();
        if (now != null) showMove(now);
        else askWhere();
        ChatSessionHub.get().addListener(hub);
        dialog.setOnDismissListener(d -> {
            request++;
            ChatSessionHub.get().removeListener(hub);
        });
        ChatSheets.show(dialog, sheet, 0.4f, ViewGroup.LayoutParams.WRAP_CONTENT, false);
    }

    /** What the menu of a conversation offers: to move it, or to see how its move goes; null when it cannot be moved. */
    @Nullable
    static ChatShelf.Choice choice(@NonNull Context context, int accent, @NonNull ChatMove.Subject subject) {
        ChatGateway gateway = ChatGateway.get();
        ChatMove now = gateway.moveOf(subject.host, subject.endpoint, subject.id);
        if (now == null && !gateway.canMove(subject.host, subject.endpoint)) return null;
        return new ChatShelf.Choice(R.drawable.ui_ic_action_switch, now == null ? R.string.ui_move
            : now.hasFailed() ? R.string.ui_move_why : R.string.ui_move_show, () -> show(context, accent, subject));
    }

    @NonNull
    static ChatMoveSheet show(@NonNull Context context, int accent, @NonNull ChatMove.Subject subject) {
        ChatGateway gateway = ChatGateway.get();
        return show(context, accent, subject, new Moves() {
            @NonNull
            @Override
            public List<ChatMove.Place> places() {
                return gateway.places(subject.host, subject.endpoint);
            }

            @Nullable
            @Override
            public ChatMove current() {
                return gateway.moveOf(subject.host, subject.endpoint, subject.id);
            }

            @Nullable
            @Override
            public ChatMove byId(long id) {
                return gateway.move(id);
            }

            @Nullable
            @Override
            public ChatMoving progress() {
                ChatSessionHub hub = ChatSessionHub.get();
                if (subject.endpoint == null) return null;
                List<ChatModels.Session> sessions = subject.hasWindow() ? hub.liveSessions(subject.endpoint) : null;
                if (sessions != null) for (ChatModels.Session s : sessions) if (s.id.equals(subject.id)) return s.moving;
                List<ChatShelf.Item> shelf = subject.hasWindow() ? null : hub.shelf(subject.endpoint);
                if (shelf != null) for (ChatShelf.Item item : shelf) if (item.id.equals(subject.id)) return item.moving;
                return null;
            }

            @Override
            public void plan(@NonNull String to, boolean leave, @NonNull ChatClient.Callback<ChatMove.Plan> callback) {
                gateway.planMove(subject, to, leave, callback);
            }

            @Override
            public void start(@NonNull String to, @NonNull JSONArray accepted, boolean open, boolean leave,
                              @NonNull ChatClient.Callback<ChatMove> callback) {
                gateway.startMove(subject, to, accepted, open, leave, callback);
            }
        });
    }

    @NonNull
    static ChatMoveSheet show(@NonNull Context context, int accent, @NonNull ChatMove.Subject subject, @NonNull Moves moves) {
        return new ChatMoveSheet(context, accent, subject, moves);
    }

    // ---- To where

    private void askWhere() {
        request++;
        shown = 0;
        banner = null;
        title.setText(R.string.ui_move);
        body.removeAllViews();
        if (subject.hasWindow()) say(R.string.ui_move_typed);
        else if (subject.kind == ChatMove.Subject.Kind.SHELVED) say(R.string.ui_move_shelf);
        if (subject.kind == ChatMove.Subject.Kind.RECORDED) {
            LinearLayout row = row(open ? R.drawable.ui_ic_checkbox_on : R.drawable.ui_ic_checkbox_off,
                context.getString(R.string.ui_move_open), null);
            row.setSelected(open);
            row.setOnClickListener(v -> {
                open = !open;
                askWhere();
            });
        }
        for (ChatMove.Place place : moves.places()) {
            LinearLayout row = row(R.drawable.ui_ic_computer, place.label,
                place.connected ? null : context.getString(R.string.ui_move_not_connected));
            ImageView image = (ImageView) row.getChildAt(0);
            image.setImageTintList(null);
            image.setImageDrawable(HostLooks.icon(context, place.label, look.muted));
            row.setEnabled(place.connected);
            row.setAlpha(place.connected ? 1f : 0.5f);
            if (place.connected) row.setOnClickListener(v -> plan(place));
        }
    }

    // ---- What goes along

    private void plan(@NonNull ChatMove.Place place) {
        starting = false;
        along = true;
        title.setText(context.getString(R.string.ui_move_to, place.label));
        body.removeAllViews();
        say(R.string.ui_move_looking);
        buttons(null, null);
        look(place, true);
    }

    /** {@code first}: nothing is shown yet, so a move without anything to agree to can start. */
    private void look(@NonNull ChatMove.Place place, boolean first) {
        int asked = ++request;
        moves.plan(place.name, !along, new ChatClient.Callback<ChatMove.Plan>() {
            @Override
            public void onSuccess(ChatMove.Plan plan) {
                if (asked != request) return;
                // Nothing to agree to
                if (first && plan.notes.isEmpty()) start(place, plan);
                else showPlan(place, plan);
            }

            @Override
            public void onError(@NonNull String message) {
                if (asked == request) refused(message);
            }
        });
    }

    private void refused(@NonNull String message) {
        body.removeAllViews();
        starting = false;
        TextView why = say(message);
        why.setTextColor(ChatStateColors.failed(context));
        ViewCompat.setAccessibilityLiveRegion(why, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE);
        buttons(null, null);
    }

    private void showPlan(@NonNull ChatMove.Place place, @NonNull ChatMove.Plan plan) {
        body.removeAllViews();
        for (ChatMove.Note note : plan.notes) {
            LinearLayout line = new LinearLayout(context);
            line.setPadding(0, look.dp(10), 0, 0);
            ImageView icon = look.icon(18);
            icon.setImageResource("folders".equals(note.code) ? R.drawable.ui_ic_program_files : R.drawable.ui_ic_info);
            icon.setImageTintList(ColorStateList.valueOf(look.muted));
            line.addView(icon);
            LinearLayout texts = look.column();
            TextView text = look.text(15, look.fg, false);
            wrap(text);
            text.setText(note.text);
            texts.addView(text);
            if (!note.items.isEmpty()) {
                TextView items = look.text(13, look.muted, false);
                wrap(items);
                items.setTypeface(Typeface.MONOSPACE);
                items.setPadding(0, look.dp(4), 0, 0);
                items.setText(android.text.TextUtils.join("\n", note.items));
                texts.addView(items);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            lp.setMarginStart(look.dp(12));
            line.addView(texts, lp);
            body.addView(line);
        }
        if (plan.brings != null) {
            LinearLayout row = row(along ? R.drawable.ui_ic_checkbox_on : R.drawable.ui_ic_checkbox_off,
                context.getString(R.string.ui_move_along), null);
            row.setSelected(along);
            row.setOnClickListener(v -> {
                if (starting) return;
                along = !along;
                // What is shown is about the other choice until the answer is there
                showPlan(place, plan);
                look(place, false);
            });
        }
        if (plan.busy) say(R.string.ui_move_busy);
        TextView go = buttons(context.getString(plan.clones ? R.string.ui_move_clone : R.string.ui_move_go),
            () -> start(place, plan));
        if (go != null && plan.brings != null && plan.brings != along) disable(go);
    }

    private void start(@NonNull ChatMove.Place place, @NonNull ChatMove.Plan plan) {
        if (starting) return;
        starting = true;
        int asked = ++request;
        moves.start(place.name, plan.codes(), open, !along, new ChatClient.Callback<ChatMove>() {
            @Override
            public void onSuccess(ChatMove move) {
                if (asked != request) return;
                // Its row tells the rest; a recorded one has none
                if (subject.kind == ChatMove.Subject.Kind.RECORDED) showMove(move);
                else dialog.dismiss();
            }

            @Override
            public void onError(@NonNull String message) {
                if (asked == request) refused(message);
                else Toast.makeText(context, message, Toast.LENGTH_LONG).show();
            }
        });
    }

    // ---- How it goes

    private void showMove(@NonNull ChatMove move) {
        request++;
        shown = move.id;
        title.setText(R.string.ui_move);
        body.removeAllViews();
        banner = new ChatMoveBanner(context, look.panel, look.fg, look.muted, () -> { });
        banner.setCard();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = look.dp(12);
        body.addView(banner.root, lp);
        bindBanner(move);
    }

    private void bindBanner(@NonNull ChatMove move) {
        if (banner != null) banner.bind(moves.progress(), subject.host, false, move, subject.hasWindow());
    }

    private void follow() {
        if (shown == 0) return;
        ChatMove move = moves.byId(shown);
        // Tried again, here or elsewhere
        if (move == null) move = moves.current();
        if (move != null && !(move.isOver() && !move.hasFailed())) {
            shown = move.id;
            bindBanner(move);
        } else if (move != null && ChatMove.DONE.equals(move.phase)) {
            shown = 0;
            banner = null;
            body.removeAllViews();
            say(context.getString(R.string.ui_move_done, ChatGateway.get().labelOf(move.to)));
            if (!move.message.isEmpty()) say(move.message);
        } else {
            dialog.dismiss();
        }
    }

    // ---- Building blocks

    private TextView say(int text) {
        return say(context.getString(text));
    }

    private TextView say(@NonNull String text) {
        TextView view = look.text(14, look.muted, false);
        wrap(view);
        view.setText(text);
        view.setPadding(0, look.dp(10), 0, look.dp(6));
        body.addView(view);
        return view;
    }

    private static void wrap(@NonNull TextView view) {
        view.setSingleLine(false);
        view.setEllipsize(null);
    }

    private LinearLayout row(@DrawableRes int icon, @NonNull String label, @Nullable String detail) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(look.dp(52));
        row.setPadding(look.dp(14), look.dp(6), look.dp(14), look.dp(6));
        row.setBackground(look.pressable(look.raised, look.dp(16)));
        ImageView image = look.icon(20);
        image.setImageResource(icon);
        image.setImageTintList(ColorStateList.valueOf(look.accent));
        row.addView(image);
        TextView name = look.text(16, look.fg, false);
        name.setText(label);
        LinearLayout.LayoutParams middle = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        middle.setMarginStart(look.dp(14));
        row.addView(name, middle);
        if (detail != null) {
            TextView more = look.text(13, look.dim, false);
            more.setText(detail);
            row.addView(more);
        }
        row.setContentDescription(label + (detail != null ? ", " + detail : ""));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = look.dp(8);
        body.addView(row, lp);
        return row;
    }

    /** Back, and what goes on from here. */
    @Nullable
    private TextView buttons(@Nullable String go, @Nullable Runnable action) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.END);
        row.setPadding(0, look.dp(16), 0, 0);
        TextView back = look.text(15, look.fg, true);
        back.setText(R.string.ui_new_back);
        button(back, R.drawable.ui_ic_arrow_back, look.fg, Color.TRANSPARENT);
        back.setOnClickListener(v -> askWhere());
        row.addView(back);
        TextView move = null;
        if (go != null && action != null) {
            move = look.text(15, look.onAccent, true);
            move.setText(go);
            button(move, R.drawable.ui_ic_action_switch, look.onAccent, look.accent);
            move.setOnClickListener(v -> {
                disable(v);
                action.run();
            });
            row.addView(move);
        }
        body.addView(row);
        return move;
    }

    private static void disable(@NonNull View button) {
        button.setEnabled(false);
        button.setAlpha(0.6f);
    }

    private void button(@NonNull TextView view, @DrawableRes int icon, int color, int background) {
        ChatMoveBanner.icon(view, icon, color);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(look.dp(48));
        view.setPadding(look.dp(16), 0, look.dp(20), 0);
        view.setBackground(look.pressable(background, look.dp(24)));
    }
}
