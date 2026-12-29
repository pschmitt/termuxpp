package com.termux.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.termux.R;
import com.termux.app.chat.ChatFolds;
import com.termux.app.chat.ChatModels;
import com.termux.app.chat.ChatMoveTrack;
import com.termux.app.chat.ChatMoving;
import com.termux.app.chat.ChatShelf;
import com.termux.app.terminal.TmuxAgentStateIcon;
import com.termux.app.terminal.TmuxProgramIcon;

import static com.termux.app.PanelLook.medium;
import static com.termux.app.PanelLook.setText;
import static com.termux.app.PanelLook.shape;
import static com.termux.app.PanelLook.show;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The list and rail sidebars. Rows are kept while the same windows are listed and only their texts and icons change,
 * so an agent's progress neither lays the list out anew nor takes a row away from under a finger.
 */
@SuppressLint("ViewConstructor")
final class SidebarView extends FrameLayout {
    interface Listener {
        /** A row was chosen: a window, a terminal without windows, or a conversation. */
        void onRow(@NonNull SidebarModel.Row row);

        /** Allow what an agent asks for; {@code failed} runs when the answer did not arrive. */
        void onAllow(@NonNull SidebarModel.Row row, @NonNull ChatModels.QuickOption option, @NonNull Runnable failed);

        /** A terminal without windows was chosen on the rail. */
        void onTerminal(@NonNull String handle);

        void onTerminalActions(@NonNull String handle);

        void onNewSession(boolean named);

        void onNewWindow(@NonNull String handle);

        void onNewConversation();

        /** Open a conversation of the shelf; {@code failed} runs when that did not work. */
        void onUnshelve(@NonNull ChatShelf.Item item, @NonNull Runnable failed);

        /** Take a conversation off the shelf without opening it. */
        void onRemoveShelved(@NonNull ChatShelf.Item item);

        void onSettings();

        void onShowChat(boolean chat);
    }

    private enum Kind { CARD, LABEL, ROW, CHAT, MORE, NOTE, SHELF, SHELVED }

    /** One line of the list, in the order shown. */
    private static final class Item {
        final Kind kind;
        final String key;
        @Nullable final SidebarModel.Row row;
        @Nullable final String text;
        /** The terminal whose actions a long press opens. */
        @Nullable final String terminal;
        final int height;
        final boolean line;
        /** The name of the part under a {@link Kind#LABEL}. */
        @Nullable String part;
        /** The computer that a {@link Kind#LABEL} names. */
        @Nullable String host;
        /** The conversation of a {@link Kind#SHELVED} row. */
        @Nullable ChatShelf.Item shelved;

        Item(Kind kind, String key, @Nullable SidebarModel.Row row, @Nullable String text, @Nullable String terminal,
             int height, boolean line) {
            this.kind = kind;
            this.key = key;
            this.row = row;
            this.text = text;
            this.terminal = terminal;
            this.height = height;
            this.line = line;
        }

        boolean sameView(Item other) {
            return kind == other.kind && key.equals(other.key) && height == other.height && line == other.line;
        }
    }

    private abstract static class Holder {
        View view;
        Item item;

        abstract void bind();
    }

    private final boolean rail;
    private final boolean right;
    private final Listener listener;
    private final PanelLook look;

    private final int fg;
    private final int muted;
    private final int dim;
    private final int panel;
    private final int raised;
    private final int selected;
    private final int accent;
    private final int onAccent;
    /** The accent for text on a chosen button, or the text colour where a custom accent would be hard to read. */
    private final int accentText;
    @Nullable private final Integer customAccent;
    private final int danger;

    private final LinearLayout list;
    private final ScrollView scroll;
    @Nullable private LinearLayout tiles;
    @Nullable private TextView title;
    @Nullable private View titleAdd;
    private View addButton;
    private TextView chatButton;
    private TextView terminalButton;

    private final List<Holder> holders = new ArrayList<>();
    private String tileSignature = "";
    private boolean touching;
    @Nullable private SidebarModel model;
    @Nullable private SidebarModel pending;
    /** The terminal chosen on the rail; null follows the current one. */
    @Nullable private String chosen;
    /** Conversations of the shelf that are being opened. */
    private final Set<String> opening = new HashSet<>();
    /** Questions already answered from here, until the agent moves on. */
    private final Set<String> answered = new HashSet<>();

    /** {@code customAccent} replaces the theme's accent. */
    SidebarView(@NonNull Context context, boolean rail, boolean right, @Nullable Integer customAccent,
                @NonNull Listener listener) {
        super(context);
        this.rail = rail;
        this.right = right;
        this.listener = listener;
        this.customAccent = customAccent;
        look = new PanelLook(context, customAccent);
        fg = look.fg;
        muted = look.muted;
        accent = look.accent;
        onAccent = look.onAccent;
        danger = look.danger;
        dim = look.dim;
        panel = look.panel;
        raised = look.raised;
        selected = look.selected;
        accentText = customAccent == null || ColorUtils.calculateContrast(accent, selected) >= 4.5 ? accent : fg;

        // Opening the drawer must not take the focus from the terminal or the composer
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));
        LinearLayout shelf = rail ? railPanel() : listPanel();
        shelf.setClipToOutline(true);
        shelf.setClickable(true);
        shelf.setSoundEffectsEnabled(false);
        addView(shelf, new LayoutParams(-1, -1));
        if (rail) setPadding(right ? 0 : dp(10), dp(10), right ? dp(10) : 0, dp(10));
    }

    /** The width of the drawer for a design, on a screen of {@code screenDp}: some of the page stays visible. */
    static int widthDp(boolean rail, int screenDp) {
        return Math.min(rail ? 352 : 324, screenDp - 40);
    }

    boolean hasAccent(@Nullable Integer accent) {
        return Objects.equals(customAccent, accent);
    }

    private void bindSegment(@NonNull TextView button, boolean on) {
        look.bindSegment(button, on);
        if (!on) return;
        button.setTextColor(accentText);
        button.setCompoundDrawableTintList(ColorStateList.valueOf(accentText));
    }

    boolean isRail() {
        return rail;
    }

    /** Whether the drawer is at the right edge of the screen; {@link #right} is the end edge. */
    private boolean atRight() {
        return right != (getResources().getConfiguration().getLayoutDirection() == LAYOUT_DIRECTION_RTL);
    }

    /** The corners of one side rounded. */
    private float[] side(boolean rightSide) {
        float r = dp(28);
        return rightSide ? new float[] {0, 0, r, r, r, r, 0, 0} : new float[] {r, r, 0, 0, 0, 0, r, r};
    }

    private LinearLayout listPanel() {
        LinearLayout shelf = column();
        shelf.setBackground(shape(panel, side(!atRight())));
        shelf.setPadding(dp(10), dp(14), dp(10), dp(14));
        shelf.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout bar = new LinearLayout(getContext());
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, dp(8), 0, 0);
        bar.addView(viewSwitch(), new LinearLayout.LayoutParams(-2, -2));
        bar.addView(new View(getContext()), new LinearLayout.LayoutParams(0, 1, 1));
        bar.addView(settingsButton(), new LinearLayout.LayoutParams(dp(44), dp(44)));
        addButton = iconButton(R.drawable.ui_ic_add, R.string.action_new_session, onAccent, accent);
        addButton.setOnClickListener(v -> {
            if (model != null && model.chat) listener.onNewConversation();
            else listener.onNewSession(false);
        });
        addButton.setOnLongClickListener(v -> {
            listener.onNewSession(true);
            return true;
        });
        LinearLayout.LayoutParams add = new LinearLayout.LayoutParams(dp(44), dp(44));
        add.setMarginStart(dp(4));
        bar.addView(addButton, add);
        shelf.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        return shelf;
    }

    private LinearLayout railPanel() {
        LinearLayout shelf = new LinearLayout(getContext());
        shelf.setBackground(shape(panel, dp(28)));

        LinearLayout strip = column();
        strip.setBackground(shape(ColorUtils.blendARGB(panel, fg, 0.045f), side(atRight())));
        strip.setPadding(0, dp(10), 0, dp(10));
        tiles = column();
        tiles.setGravity(Gravity.CENTER_HORIZONTAL);
        ScrollView tileScroll = new ScrollView(getContext());
        tileScroll.setVerticalScrollBarEnabled(false);
        tileScroll.addView(tiles, new ScrollView.LayoutParams(-1, -2));
        strip.addView(tileScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout.LayoutParams settings = new LinearLayout.LayoutParams(dp(48), dp(48));
        settings.gravity = Gravity.CENTER_HORIZONTAL;
        strip.addView(settingsButton(), settings);

        LinearLayout content = column();
        content.setPadding(dp(8), dp(12), dp(8), dp(12));
        LinearLayout heading = new LinearLayout(getContext());
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setPaddingRelative(dp(14), 0, 0, 0);
        title = text(22, fg, true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) title.setAccessibilityHeading(true);
        heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        titleAdd = iconButton(R.drawable.ui_ic_add, R.string.ui_sidebar_new_window, fg, Color.TRANSPARENT);
        titleAdd.setOnClickListener(v -> {
            SidebarModel.Group group = shownGroup();
            if (model != null && model.chat) listener.onNewConversation();
            else if (group != null && group.terminal != null) listener.onNewWindow(group.terminal);
        });
        heading.addView(titleAdd, new LinearLayout.LayoutParams(dp(48), dp(48)));
        content.addView(heading, new LinearLayout.LayoutParams(-1, dp(52)));
        content.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout.LayoutParams foot = new LinearLayout.LayoutParams(-2, -2);
        foot.topMargin = dp(8);
        content.addView(viewSwitch(), foot);

        // The rail is at the edge of the screen on both sides
        LinearLayout.LayoutParams stripParams = new LinearLayout.LayoutParams(dp(68), -1);
        LinearLayout.LayoutParams contentParams = new LinearLayout.LayoutParams(0, -1, 1);
        shelf.addView(right ? content : strip, right ? contentParams : stripParams);
        shelf.addView(right ? strip : content, right ? stripParams : contentParams);
        return shelf;
    }

    private View viewSwitch() {
        LinearLayout box = new LinearLayout(getContext());
        box.setBackground(shape(raised, dp(22)));
        chatButton = look.segment(R.drawable.ui_ic_chat, string(R.string.ui_sidebar_chat));
        terminalButton = look.segment(R.drawable.ui_ic_terminal, string(R.string.ui_sidebar_terminal));
        chatButton.setOnClickListener(v -> listener.onShowChat(true));
        terminalButton.setOnClickListener(v -> listener.onShowChat(false));
        box.addView(chatButton, new LinearLayout.LayoutParams(-2, dp(44)));
        box.addView(terminalButton, new LinearLayout.LayoutParams(-2, dp(44)));
        return box;
    }

    private View settingsButton() {
        View view = iconButton(R.drawable.ui_ic_settings, R.string.action_open_settings, muted, Color.TRANSPARENT);
        view.setOnClickListener(v -> listener.onSettings());
        return view;
    }

    /** Follow the current terminal again; called when the drawer has closed. */
    void reset() {
        chosen = null;
        scroll.scrollTo(0, 0);
    }

    void bind(@NonNull SidebarModel next) {
        if (touching) {
            pending = next;
            return;
        }
        pending = null;
        model = next;
        bindSegment(chatButton, next.chat);
        bindSegment(terminalButton, !next.chat);
        if (addButton != null)
            addButton.setContentDescription(getContext().getString(next.chat
                ? R.string.ui_sidebar_new_conversation : R.string.action_new_session));
        Set<String> open = new HashSet<>();
        for (SidebarModel.Row row : next.waiting()) open.add(row.question());
        answered.retainAll(open);
        Set<String> shelved = new HashSet<>();
        for (ChatShelf.Item item : next.shelf) shelved.add(item.key());
        opening.retainAll(shelved);
        if (rail) bindTiles(next);
        bindItems(rail ? railItems(next) : listItems(next));
    }

    @Nullable
    private SidebarModel.Group shownGroup() {
        if (model == null) return null;
        SidebarModel.Group group = model.group(chosen);
        return group != null ? group : model.currentGroup();
    }

    /**
     * The agents that wait on cards, then the conversations of all hosts with the newest first, and the windows
     * without an agent folded away.
     */
    private List<Item> chatItems(List<SidebarModel.Group> groups, boolean cards) {
        List<Item> items = new ArrayList<>();
        List<SidebarModel.Row> chats = new ArrayList<>();
        List<SidebarModel.Row> others = new ArrayList<>();
        Set<String> hosts = new HashSet<>();
        for (SidebarModel.Group g : groups) for (SidebarModel.Row row : g.rows) {
            if (!row.agent) {
                others.add(row);
                continue;
            }
            hosts.add(g.id);
            chats.add(row);
        }
        chats.sort((a, b) -> Long.compare(since(b), since(a)));
        boolean severalHosts = hosts.size() > 1;
        for (int pass = 0; pass < 2; pass++) for (SidebarModel.Row row : chats) {
            boolean card = cards && row.chat != null && row.needsYou();
            if (card != (pass == 0)) continue;
            String host = severalHosts && row.chat != null ? row.chat.host : null;
            items.add(card ? new Item(Kind.CARD, "card:" + row.id, row, host, row.terminal, 0, true)
                : new Item(Kind.CHAT, "chat:" + row.id, row, host, row.terminal, 64, true));
        }
        if (items.isEmpty()) items.add(note());
        addShelf(items, groups, severalHosts);
        if (!others.isEmpty()) {
            boolean othersOpen = ChatFolds.isOpen(getContext(), ChatFolds.WINDOWS, false);
            items.add(new Item(Kind.MORE, "more", null, getContext().getResources().getQuantityString(
                R.plurals.ui_sidebar_terminal_windows, others.size(), others.size()), null, 0, othersOpen));
            if (othersOpen) for (SidebarModel.Row row : others) items.add(row(row, 44, false));
        }
        return items;
    }

    /** What is on the shelves of the hosts of {@code groups}, folded at first. */
    private void addShelf(List<Item> items, List<SidebarModel.Group> groups, boolean severalHosts) {
        if (model == null) return;
        Set<String> ids = new HashSet<>();
        for (SidebarModel.Group g : groups) ids.add(g.id);
        List<ChatShelf.Item> shelf = new ArrayList<>();
        Set<String> hosts = new HashSet<>();
        for (ChatShelf.Item item : model.shelf) {
            if (!ids.contains(SidebarModel.shelfGroup(item))) continue;
            shelf.add(item);
            hosts.add(SidebarModel.shelfGroup(item));
        }
        if (shelf.isEmpty()) return;
        boolean open = ChatShelf.isOpen(getContext());
        items.add(new Item(Kind.SHELF, "shelf", null, getContext().getString(R.string.ui_shelf_title, shelf.size()),
            null, shelf.size(), open));
        // What moves to another host shows also while the shelf is folded
        for (ChatShelf.Item item : ChatShelf.shown(shelf, open)) {
            Item row = new Item(Kind.SHELVED, "shelved:" + item.key(), null,
                severalHosts || hosts.size() > 1 ? item.host : null, null, 64, true);
            row.shelved = item;
            items.add(row);
        }
    }

    private static long since(SidebarModel.Row row) {
        return row.chat == null ? 0 : row.chat.stateSinceMs;
    }

    private List<Item> listItems(SidebarModel m) {
        if (m.chat) return chatItems(m.groups, true);
        List<Item> items = new ArrayList<>();
        Set<String> onCards = new HashSet<>();
        for (SidebarModel.Row row : m.waiting()) {
            if (row.chat == null) continue;
            items.add(new Item(Kind.CARD, "card:" + row.id, row, null, row.terminal, 0, true));
            onCards.add(row.id);
        }
        List<SidebarModel.Group> single = new ArrayList<>();
        for (SidebarModel.Group g : m.groups) {
            if (!g.windows) {
                single.add(g);
                continue;
            }
            List<SidebarModel.Row> rows = new ArrayList<>();
            for (SidebarModel.Row row : g.rows) {
                if (onCards.contains(row.id)) continue;
                rows.add(row);
            }
            if (rows.isEmpty()) continue;
            boolean open = part(items, "label:" + g.id, g.name, rows.size(), g.terminal);
            items.get(items.size() - 1).host = g.host;
            if (open) for (SidebarModel.Row row : rows) items.add(row(row, 52, true));
        }
        if (!single.isEmpty()) {
            boolean open = items.isEmpty() || part(items, "label:others", string(R.string.ui_sidebar_other_terminals),
                single.size(), null);
            if (open) for (SidebarModel.Group g : single) for (SidebarModel.Row row : g.rows) items.add(row(row, 52, true));
        }
        return items;
    }

    private List<Item> railItems(SidebarModel m) {
        List<Item> items = new ArrayList<>();
        SidebarModel.Group group = shownGroup();
        if (group == null) return items;
        if (m.chat) return chatItems(java.util.Collections.singletonList(group), false);
        for (SidebarModel.Row row : group.rows) items.add(row(row, 60, true));
        return items;
    }

    private Item note() {
        return new Item(Kind.NOTE, "note", null, string(R.string.ui_sidebar_no_agents), null, 0, false);
    }

    /** Adds the heading of a part of {@code count} rows; returns whether it is unfolded. */
    private boolean part(List<Item> items, String key, String name, int count, @Nullable String terminal) {
        boolean open = ChatFolds.isOpen(getContext(), foldKey(name), true);
        items.add(new Item(Kind.LABEL, key, null, open ? name
            : getContext().getString(R.string.ui_part_folded, name, count), terminal, 0, open));
        items.get(items.size() - 1).part = name;
        return open;
    }

    /** By name: a terminal has another handle after a restart. */
    private static String foldKey(String name) {
        return "terminal:" + name;
    }

    private static Item row(SidebarModel.Row row, int height, boolean line) {
        return new Item(Kind.ROW, "row:" + row.id, row, null, row.terminal, height, line);
    }

    private void bindItems(List<Item> items) {
        boolean same = items.size() == holders.size();
        for (int i = 0; same && i < items.size(); i++) same = items.get(i).sameView(holders.get(i).item);
        if (!same) {
            list.removeAllViews();
            List<Holder> old = new ArrayList<>(holders);
            holders.clear();
            for (Item item : items) {
                Holder holder = null;
                for (int i = 0; holder == null && i < old.size(); i++)
                    if (old.get(i).item.sameView(item)) holder = old.remove(i);
                if (holder == null) {
                    holder = item.kind == Kind.CARD ? new CardHolder() : item.kind == Kind.ROW ? new RowHolder(item)
                        : item.kind == Kind.CHAT ? new ChatHolder() : item.kind == Kind.SHELVED ? new ShelvedHolder()
                        : item.kind == Kind.MORE || item.kind == Kind.SHELF ? new MoreHolder()
                        : new TextHolder(item.kind);
                }
                holders.add(holder);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
                if (item.kind == Kind.CARD) params.bottomMargin = dp(6);
                list.addView(holder.view, params);
            }
        }
        for (int i = 0; i < items.size(); i++) {
            Holder holder = holders.get(i);
            holder.item = items.get(i);
            holder.bind();
        }
    }

    private void longPress(View view, Holder holder) {
        view.setOnLongClickListener(v -> {
            if (holder.item.terminal == null) return false;
            listener.onTerminalActions(holder.item.terminal);
            return true;
        });
    }

    private final class TextHolder extends Holder {
        TextHolder(Kind kind) {
            TextView label = text(kind == Kind.NOTE ? 14 : 13, dim, kind == Kind.LABEL);
            label.setPadding(dp(14), dp(kind == Kind.NOTE ? 10 : 14), dp(14), dp(kind == Kind.NOTE ? 10 : 6));
            view = label;
            if (kind != Kind.LABEL) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) label.setAccessibilityHeading(true);
            label.setGravity(Gravity.CENTER_VERTICAL);
            label.setMinHeight(dp(44));
            label.setBackground(pressable(Color.TRANSPARENT, dp(16)));
            label.setOnClickListener(v -> {
                if (item.part == null) return;
                ChatFolds.setOpen(getContext(), foldKey(item.part), !item.line);
                bindAfterTouch();
            });
            longPress(label, this);
        }

        @Override
        void bind() {
            setText((TextView) view, item.text);
            if (item.kind != Kind.LABEL) return;
            arrow((TextView) view, item.line);
            HostLooks.before((TextView) view, item.host, dim, 16);
        }
    }

    /** Folds the shelf, or the windows without an agent, out and in. */
    private final class MoreHolder extends Holder {
        MoreHolder() {
            TextView more = text(14, muted, false);
            more.setGravity(Gravity.CENTER_VERTICAL);
            more.setMinHeight(dp(48));
            more.setPadding(dp(14), 0, dp(14), 0);
            more.setBackground(pressable(Color.TRANSPARENT, dp(16)));
            more.setOnClickListener(v -> {
                if (item.kind == Kind.SHELF) ChatShelf.setOpen(getContext(), !ChatShelf.isOpen(getContext()));
                else ChatFolds.setOpen(getContext(), ChatFolds.WINDOWS, !item.line);
                bindAfterTouch();
            });
            view = more;
        }

        @Override
        void bind() {
            TextView more = (TextView) view;
            setText(more, item.text);
            if (item.kind == Kind.SHELF) more.setContentDescription(
                getResources().getQuantityString(R.plurals.ui_shelf, item.height, item.height));
            arrow(more, item.line);
        }
    }

    /** Says whether the part below a heading is unfolded. */
    private void arrow(TextView heading, boolean open) {
        Drawable arrow = ContextCompat.getDrawable(getContext(),
            open ? R.drawable.ui_ic_menu_chevron_down : R.drawable.ui_ic_chevron_end);
        if (arrow == null) return;
        arrow = arrow.mutate();
        arrow.setBounds(0, 0, dp(20), dp(20));
        arrow.setTint(muted);
        heading.setCompoundDrawablesRelative(heading.getCompoundDrawablesRelative()[0], null, arrow, null);
    }

    private final class ChatHolder extends Holder {
        private final ConversationRow line = new ConversationRow(getContext(), look, Color.TRANSPARENT);

        ChatHolder() {
            view = line;
            line.setOnClickListener(v -> listener.onRow(item.row));
            longPress(line, this);
        }

        @Override
        void bind() {
            SidebarModel.Row row = item.row;
            line.setPinned(row.chat != null && row.chat.pinned);
            line.setMoving(row.chat != null ? row.chat.moving : null);
            line.setLost(row.chat != null ? ChatMoveTrack.lost(getContext(), row.chat) : null);
            line.bind(row.name, row.program, row.chat != null ? row.chat.agentColor() : null, row.state, row.line,
                since(row), item.text, row.current);
        }
    }

    /** A conversation on the shelf: a tap opens it again. */
    private final class ShelvedHolder extends Holder {
        private final ConversationRow line = new ConversationRow(getContext(), look, Color.TRANSPARENT);

        ShelvedHolder() {
            view = line;
            line.setOnClickListener(v -> unshelve());
            line.setOnLongClickListener(v -> {
                ChatShelf.Item shelved = item.shelved;
                if (shelved != null) ChatShelf.itemMenu(v, shelved, accent, this::unshelve, () -> listener.onRemoveShelved(shelved));
                return true;
            });
        }

        private void unshelve() {
            ChatShelf.Item shelved = item.shelved;
            if (shelved == null || shelved.moving != null || !opening.add(shelved.key())) return;
            bind();
            listener.onUnshelve(shelved, () -> {
                if (opening.remove(shelved.key()) && model != null) SidebarView.this.bind(model);
            });
        }

        @Override
        void bind() {
            if (item.shelved != null) line.bind(item.shelved, item.text, opening.contains(item.shelved.key()));
        }
    }

    private class RowHolder extends Holder {
        final LinearLayout line;
        final ImageView icon;
        final TextView name;
        final TextView sub;
        final ImageView state;
        final ChatMoveTrack track = new ChatMoveTrack(getContext());
        @Nullable private Boolean current;

        RowHolder(Item item) {
            this(item.height, 14, true);
        }

        RowHolder(int height, int inset, boolean clickable) {
            line = new LinearLayout(getContext());
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setMinimumHeight(dp(height));
            line.setPadding(dp(inset), dp(4), dp(inset), dp(4));
            icon = icon(20);
            line.addView(icon);
            LinearLayout texts = column();
            name = text(16, fg, false);
            sub = text(13, dim, false);
            texts.addView(name);
            texts.addView(sub);
            LinearLayout.LayoutParams under = new LinearLayout.LayoutParams(-1, dp(4));
            under.topMargin = dp(5);
            texts.addView(track, under);
            LinearLayout.LayoutParams middle = new LinearLayout.LayoutParams(0, -2, 1);
            middle.setMarginStart(dp(14));
            middle.setMarginEnd(dp(8));
            line.addView(texts, middle);
            state = icon(17);
            line.addView(state);
            view = line;
            if (!clickable) return;
            line.setOnClickListener(v -> listener.onRow(this.item.row));
            longPress(line, this);
        }

        @Override
        void bind() {
            SidebarModel.Row row = item.row;
            boolean chatRows = model != null && model.chat;
            TmuxProgramIcon program = TmuxProgramIcon.forCommand(row.program != null ? row.program : "sh");
            icon.setImageResource(program.drawable);
            Integer agentColor = row.chat != null ? row.chat.agentColor() : null;
            icon.setImageTintList(ColorStateList.valueOf(agentColor != null ? agentColor
                : TmuxProgramIcon.tint(program, muted, panel)));
            setText(name, row.name);
            name.setTextColor(row.agent || !chatRows ? fg : muted);
            boolean red = "waiting".equals(row.state) || "error".equals(row.state);
            TmuxAgentStateIcon badge = TmuxAgentStateIcon.forState(row.state);
            ChatMoving moving = row.chat != null ? row.chat.moving : null;
            track.bind(moving);
            // The card of a question keeps it, and says the rest below
            boolean moves = moving != null && item.kind != Kind.CARD;
            String text = moves ? moving.line() : row.line != null ? row.line
                : badge != null ? sentence(string(badge.label)) : null;
            boolean showSub = (item.line || moves) && text != null;
            if (showSub) setText(sub, text);
            sub.setTextColor(red && !moves ? danger : row.current ? muted : dim);
            show(sub, showSub);
            boolean showState = badge != null && !"idle".equals(row.state);
            if (showState) {
                state.setImageResource(badge.drawable);
                state.setImageTintList(ColorStateList.valueOf(red ? danger : TmuxAgentStateIcon.tint(badge, muted, panel)));
            }
            show(state, showState);
            if (current == null || current != row.current) {
                current = row.current;
                name.setTypeface(row.current ? medium() : Typeface.SANS_SERIF);
                line.setSelected(row.current);
                if (item.kind == Kind.ROW) line.setBackground(pressable(row.current ? selected : Color.TRANSPARENT, dp(16)));
            }
            String description = row.name + (showSub ? ", " + text : "")
                + (badge != null ? ", " + string(badge.label) : "");
            if (!Objects.equals(line.getContentDescription(), description)) line.setContentDescription(description);
        }
    }

    /** An agent that waits: what it asks, and its answer when that is a plain yes. */
    private final class CardHolder extends Holder {
        final RowHolder top = new RowHolder(40, 0, false);
        final TextView host = text(13, muted, true);
        final TextView move = text(13, muted, false);
        final TextView allow;
        final TextView open;

        CardHolder() {
            LinearLayout card = column();
            int background = ColorUtils.blendARGB(panel, danger, 0.16f);
            card.setBackground(shape(background, dp(20)));
            card.setPadding(dp(14), dp(10), dp(14), dp(12));
            top.sub.setMaxLines(3);
            top.sub.setSingleLine(false);
            top.sub.setEllipsize(TextUtils.TruncateAt.END);
            host.setMaxWidth(dp(96));
            LinearLayout.LayoutParams before = new LinearLayout.LayoutParams(-2, -2);
            before.setMarginEnd(dp(8));
            top.line.addView(host, top.line.indexOfChild(top.state), before);
            card.addView(top.view);
            LinearLayout.LayoutParams said = new LinearLayout.LayoutParams(-1, -2);
            said.setMarginStart(dp(34));
            said.topMargin = dp(4);
            card.addView(move, said);
            LinearLayout buttons = new LinearLayout(getContext());
            allow = action(danger, ContextCompat.getColor(getContext(), R.color.ui_surface));
            open = action(ColorUtils.blendARGB(panel, danger, 0.3f), fg);
            LinearLayout.LayoutParams first = new LinearLayout.LayoutParams(0, dp(44), 1);
            first.setMarginEnd(dp(8));
            buttons.addView(allow, first);
            buttons.addView(open, new LinearLayout.LayoutParams(0, dp(44), 1));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.topMargin = dp(8);
            card.addView(buttons, params);
            view = card;
            longPress(card, this);
            open.setOnClickListener(v -> listener.onRow(item.row));
            allow.setOnClickListener(v -> {
                ChatModels.QuickOption option = item.row.allow();
                String question = item.row.question();
                if (option == null || !answered.add(question)) return;
                bind();
                listener.onAllow(item.row, option, () -> {
                    if (answered.remove(question) && model != null) SidebarView.this.bind(model);
                });
            });
        }

        @Override
        void bind() {
            top.item = item;
            top.bind();
            top.name.setTypeface(medium());
            ChatMoving moving = item.row.chat != null ? item.row.chat.moving : null;
            setText(move, moving != null ? moving.line() : "");
            show(move, moving != null);
            setText(host, item.text);
            show(host, item.text != null);
            HostLooks.before(host, item.text, host.getCurrentTextColor(), 14);
            top.sub.setTextColor(ColorUtils.blendARGB(danger, fg, 0.35f));
            ChatModels.QuickOption option = item.row.allow();
            boolean sent = answered.contains(item.row.question());
            show(allow, option != null);
            if (option != null) setText(allow, sent ? string(R.string.ui_sidebar_sent) : option.label);
            allow.setEnabled(!sent);
            allow.setAlpha(sent ? 0.6f : 1f);
            setText(open, string(option != null ? R.string.ui_sidebar_open : R.string.ui_sidebar_answer));
        }
    }

    private void bindTiles(SidebarModel m) {
        SidebarModel.Group shown = shownGroup();
        if (title != null) setText(title, shown == null ? "" : shown.name);
        if (titleAdd != null) {
            show(titleAdd, m.chat || shown != null && shown.windows && shown.terminal != null);
            titleAdd.setContentDescription(string(m.chat ? R.string.ui_sidebar_new_conversation
                : R.string.ui_sidebar_new_window));
        }
        StringBuilder signature = new StringBuilder();
        for (SidebarModel.Group g : m.groups)
            signature.append(g.id).append('|').append(g.name).append('|').append(g.badge).append('|').append(g.color)
                .append('|').append(g == shown).append(g.needsYou()).append('\n');
        if (tiles == null || signature.toString().equals(tileSignature) && tiles.getChildCount() > 0) return;
        tileSignature = signature.toString();
        tiles.removeAllViews();
        for (SidebarModel.Group g : m.groups) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(56), dp(56));
            params.bottomMargin = dp(2);
            tiles.addView(tile(g, g == shown), params);
        }
        View add = iconButton(R.drawable.ui_ic_add, R.string.action_new_session, muted, Color.TRANSPARENT);
        add.setOnClickListener(v -> listener.onNewSession(false));
        add.setOnLongClickListener(v -> {
            listener.onNewSession(true);
            return true;
        });
        tiles.addView(add, new LinearLayout.LayoutParams(dp(48), dp(48)));
    }

    private View tile(SidebarModel.Group group, boolean on) {
        FrameLayout frame = new FrameLayout(getContext());
        TextView view = text(15, on ? onAccent : group.color != null
            && ColorUtils.calculateContrast(group.color, raised) >= 3 ? group.color : fg, true);
        view.setText(group.badge);
        view.setGravity(Gravity.CENTER);
        view.setBackground(pressable(on ? accent : ColorUtils.blendARGB(panel, fg, 0.14f), dp(on ? 16 : 24)));
        frame.addView(view, new LayoutParams(dp(48), dp(48), Gravity.CENTER));
        if (group.needsYou()) {
            View dot = new View(getContext());
            GradientDrawable circle = shape(danger, dp(9));
            circle.setStroke(dp(3), ColorUtils.blendARGB(panel, fg, 0.045f));
            dot.setBackground(circle);
            frame.addView(dot, new LayoutParams(dp(18), dp(18), Gravity.TOP | Gravity.END));
        }
        view.setSelected(on);
        view.setContentDescription(group.needsYou()
            ? getContext().getString(R.string.ui_sidebar_agent_waits, group.name) : group.name);
        view.setOnClickListener(v -> {
            if (model == null) return;
            if (!model.chat && !group.windows && group.terminal != null) {
                listener.onTerminal(group.terminal);
                return;
            }
            chosen = group.id;
            scroll.scrollTo(0, 0);
            bindAfterTouch();
        });
        view.setOnLongClickListener(v -> {
            if (group.terminal == null) return false;
            listener.onTerminalActions(group.terminal);
            return true;
        });
        return frame;
    }

    private void bindAfterTouch() {
        if (model != null) bind(pending != null ? pending : model);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) touching = true;
        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            touching = false;
            // The click of this touch is posted, so what waited comes after it
            if (pending != null) post(() -> {
                if (pending != null && !touching) bind(pending);
            });
        }
        return handled;
    }

    // Building blocks

    private LinearLayout column() {
        return look.column();
    }

    private TextView text(int sp, int color, boolean strong) {
        return look.text(sp, color, strong);
    }

    private TextView action(int background, int color) {
        TextView view = text(14, color, true);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(12), 0, dp(12), 0);
        view.setBackground(pressable(background, dp(22)));
        return view;
    }

    private ImageView icon(int size) {
        return look.icon(size);
    }

    private View iconButton(@DrawableRes int icon, @StringRes int label, int color, int background) {
        return look.iconButton(icon, string(label), color, background);
    }

    private Drawable pressable(int color, float radius) {
        return look.pressable(color, radius);
    }

    private static String sentence(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private String string(@StringRes int id) {
        return getContext().getString(id);
    }

    private int dp(int value) {
        return look.dp(value);
    }
}
