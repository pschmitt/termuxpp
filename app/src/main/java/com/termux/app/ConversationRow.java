package com.termux.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.R;
import com.termux.app.chat.ChatModels;
import com.termux.app.chat.ChatMoveTrack;
import com.termux.app.chat.ChatMoving;
import com.termux.app.chat.ChatShelf;
import com.termux.app.terminal.TmuxAgentStateIcon;
import com.termux.app.terminal.TmuxProgramIcon;

import java.util.Objects;

/**
 * A conversation in the sidebars and the conversation list: its agent, topic and how long it has been in its state;
 * below them its host, what it said last and its state.
 */
@SuppressLint("ViewConstructor")
public final class ConversationRow extends LinearLayout {
    private final PanelLook look;
    /** The background while it is not the shown conversation. */
    private final int background;
    private final ImageView icon;
    private final TextView name;
    private final TextView age;
    private final ImageView pin;
    private final TextView host;
    private final TextView sub;
    private final ImageView state;
    private final ChatMoveTrack track;
    @Nullable private ChatMoving moving;
    @Nullable private String lost;
    @Nullable private Boolean current;
    private boolean grouped;

    public ConversationRow(@NonNull Context context, @NonNull PanelLook look, int background) {
        super(context);
        this.look = look;
        this.background = background;
        icon = look.icon(20);
        name = look.text(16, look.fg, true);
        age = look.text(12, look.dim, false);
        pin = look.icon(14);
        pin.setImageResource(R.drawable.ui_ic_pin);
        pin.setImageTintList(ColorStateList.valueOf(look.dim));
        pin.setVisibility(GONE);
        host = look.text(13, look.muted, true);
        sub = look.text(13, look.dim, false);
        state = look.icon(16);

        setGravity(Gravity.CENTER_VERTICAL);
        setMinimumHeight(look.dp(64));
        setPadding(look.dp(10), look.dp(8), look.dp(12), look.dp(8));
        FrameLayout tile = new FrameLayout(context);
        tile.setBackground(PanelLook.shape(look.raised, look.dp(20)));
        tile.addView(icon, new FrameLayout.LayoutParams(look.dp(20), look.dp(20), Gravity.CENTER));
        addView(tile, new LayoutParams(look.dp(40), look.dp(40)));
        LinearLayout top = new LinearLayout(context);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(name, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        LayoutParams end = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        end.setMarginStart(look.dp(8));
        LayoutParams pinned = new LayoutParams(look.dp(14), look.dp(14));
        pinned.setMarginStart(look.dp(8));
        top.addView(pin, pinned);
        top.addView(age, end);
        LinearLayout bottom = new LinearLayout(context);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        host.setMaxWidth(look.dp(115));
        LayoutParams before = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        before.setMarginEnd(look.dp(6));
        bottom.addView(host, before);
        bottom.addView(sub, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        LayoutParams badge = new LayoutParams(look.dp(16), look.dp(16));
        badge.setMarginStart(look.dp(8));
        bottom.addView(state, badge);
        LinearLayout texts = look.column();
        texts.addView(top);
        LayoutParams second = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        second.topMargin = look.dp(2);
        texts.addView(bottom, second);
        track = new ChatMoveTrack(context);
        LayoutParams line = new LayoutParams(LayoutParams.MATCH_PARENT, look.dp(4));
        line.topMargin = look.dp(5);
        texts.addView(track, line);
        LayoutParams middle = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
        middle.setMarginStart(look.dp(12));
        addView(texts, middle);
    }

    /**
     * Shows a conversation. {@code hostName} is null when the list says it elsewhere.
     */
    public void bind(@NonNull ChatModels.Session session, @Nullable String hostName, boolean shown) {
        setPinned(session.pinned);
        setMoving(session.moving);
        setLost(ChatMoveTrack.lost(getContext(), session));
        bind(session.displayName(), session.agent, session.agentColor(), session.state, SidebarModel.snippetOf(session),
            session.stateSinceMs, hostName, shown);
    }

    /** Shows a conversation on the shelf: its folder and since when it is there, or that it is being opened. */
    public void bind(@NonNull ChatShelf.Item item, @Nullable String hostName, boolean opening) {
        setPinned(item.pinned);
        setMoving(item.moving);
        setLost(ChatMoveTrack.lost(getContext(), item));
        bind(item.title, item.agent, null, null,
            opening ? getContext().getString(R.string.ui_shelf_opening) : item.folder(), item.shelvedAtMs, hostName, false);
        // It can still be held, for the menu
        setEnabled(!opening);
        setAlpha(opening ? 0.6f : 1f);
    }

    /** Below the heading of its state, which then does not need an icon in every row; before {@code bind}. */
    void setGrouped(boolean below) {
        grouped = below;
    }

    /** Whether the conversation has a pin; before {@code bind}, which describes the row. */
    void setPinned(boolean pinned) {
        PanelLook.show(pin, pinned);
    }

    /** The move of the conversation to another host, which the row then tells about; before {@code bind}. */
    void setMoving(@Nullable ChatMoving next) {
        moving = next;
        track.bind(next);
    }

    /** That the conversation could not be moved; before {@code bind}. */
    void setLost(@Nullable String line) {
        lost = line;
    }

    /** Whether {@code session} has to be bound again because a move of it failed, or that was read. */
    public boolean isLostNews(@NonNull ChatModels.Session session) {
        return !Objects.equals(lost, ChatMoveTrack.lost(getContext(), session));
    }

    void bind(@NonNull String title, @Nullable String agent, @Nullable Integer agentColor, @Nullable String agentState,
              @Nullable String line, long sinceMs, @Nullable String hostName, boolean shown) {
        TmuxProgramIcon program = TmuxProgramIcon.forCommand(agent != null ? agent : "sh");
        icon.setImageResource(program != null ? program.drawable : R.drawable.ui_ic_program_agent);
        icon.setImageTintList(ColorStateList.valueOf(agentColor != null ? agentColor
            : program != null ? TmuxProgramIcon.tint(program, look.muted, look.raised) : look.muted));
        PanelLook.setText(name, title);
        String when = age(sinceMs);
        PanelLook.setText(age, when);
        PanelLook.show(age, !when.isEmpty());
        PanelLook.setText(host, hostName);
        PanelLook.show(host, hostName != null);
        HostLooks.before(host, hostName, look.muted, 14);
        boolean red = "waiting".equals(agentState) || "error".equals(agentState);
        TmuxAgentStateIcon badge = TmuxAgentStateIcon.forState(agentState);
        String label = badge != null ? getContext().getString(badge.label) : "";
        String text = moving != null ? moving.line() : lost != null ? lost : line != null ? line
            : label.isEmpty() ? "" : Character.toUpperCase(label.charAt(0)) + label.substring(1);
        PanelLook.setText(sub, text);
        sub.setTextColor(moving != null ? look.muted : red || lost != null ? look.danger : look.dim);
        boolean showState = !grouped && badge != null && !"idle".equals(agentState);
        if (showState) {
            state.setImageResource(badge.drawable);
            state.setImageTintList(ColorStateList.valueOf(red ? look.danger
                : TmuxAgentStateIcon.tint(badge, look.muted, look.panel)));
        }
        PanelLook.show(state, showState);
        if (current == null || current != shown) {
            current = shown;
            setSelected(shown);
            setBackground(look.choice(shown, background, look.dp(18)));
        }
        String description = (pin.getVisibility() == VISIBLE ? "Pinned, " : "") + title + (hostName != null ? ", " + hostName : "") + (text.isEmpty() ? "" : ", " + text)
            + (label.isEmpty() ? "" : ", " + label) + (when.isEmpty() ? "" : ", " + when);
        if (!Objects.equals(getContentDescription(), description)) setContentDescription(description);
    }

    /** How long ago, short; empty when unknown. */
    @NonNull
    private String age(long since) {
        if (since <= 0) return "";
        long minutes = Math.max(0, System.currentTimeMillis() - since) / 60_000;
        if (minutes < 1) return getContext().getString(R.string.ui_sidebar_now);
        if (minutes < 60) return getContext().getString(R.string.ui_sidebar_minutes, minutes);
        if (minutes < 24 * 60) return getContext().getString(R.string.ui_sidebar_hours, minutes / 60);
        return getContext().getString(R.string.ui_sidebar_days, minutes / (24 * 60));
    }
}
