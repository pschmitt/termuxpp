package com.termux.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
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

import com.google.android.material.color.MaterialColors;
import com.termux.R;
import com.termux.app.chat.ChatModels;
import com.termux.app.terminal.TmuxAgentStateIcon;
import com.termux.app.terminal.TmuxProgramIcon;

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

        void onSettings();

        void onShowChat(boolean chat);
    }

    private enum Kind { CARD, LABEL, ROW, NOTE }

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
    private final float density;

    private final int fg;
    private final int muted;
    private final int dim;
    private final int panel;
    private final int raised;
    private final int selected;
    private final int accent;
    private final int onAccent;
    private final int danger;
    private final int ripple;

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
    /** Questions already answered from here, until the agent moves on. */
    private final Set<String> answered = new HashSet<>();

    SidebarView(@NonNull Context context, boolean rail, boolean right, @NonNull Listener listener) {
        super(context);
        this.rail = rail;
        this.right = right;
        this.listener = listener;
        density = context.getResources().getDisplayMetrics().density;
        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        accent = MaterialColors.getColor(context, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary, fg);
        onAccent = MaterialColors.getColor(context, dev.pschmitt.termux.shared.R.attr.termuxUiOnPrimary, surface);
        ripple = MaterialColors.getColor(context, dev.pschmitt.termux.shared.R.attr.termuxUiRipple,
            ColorUtils.setAlphaComponent(fg, 40));
        danger = ContextCompat.getColor(context, R.color.ui_danger);
        dim = ColorUtils.blendARGB(muted, surface, 0.18f);
        panel = ColorUtils.blendARGB(surface, fg, 0.035f);
        raised = ColorUtils.blendARGB(surface, fg, 0.09f);
        selected = ColorUtils.blendARGB(surface, accent, 0.18f);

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
        chatButton = segment(R.drawable.ui_ic_chat, R.string.ui_sidebar_chat);
        terminalButton = segment(R.drawable.ui_ic_terminal, R.string.ui_sidebar_terminal);
        chatButton.setOnClickListener(v -> listener.onShowChat(true));
        terminalButton.setOnClickListener(v -> listener.onShowChat(false));
        box.addView(chatButton, new LinearLayout.LayoutParams(-2, dp(44)));
        box.addView(terminalButton, new LinearLayout.LayoutParams(-2, dp(44)));
        return box;
    }

    private TextView segment(@DrawableRes int icon, @StringRes int label) {
        TextView view = text(14, muted, true);
        view.setText(label);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(dp(14), 0, dp(14), 0);
        Drawable drawable = ContextCompat.getDrawable(getContext(), icon);
        if (drawable != null) {
            drawable = drawable.mutate();
            drawable.setBounds(0, 0, dp(17), dp(17));
            view.setCompoundDrawablesRelative(drawable, null, null, null);
            view.setCompoundDrawablePadding(dp(7));
        }
        return view;
    }

    private void bindSegment(TextView view, boolean on) {
        if (view.isSelected() == on && view.getBackground() != null) return;
        view.setSelected(on);
        view.setTextColor(on ? fg : muted);
        view.setCompoundDrawableTintList(ColorStateList.valueOf(on ? fg : muted));
        view.setBackground(pressable(on ? selected : Color.TRANSPARENT, dp(22)));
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
        if (rail) bindTiles(next);
        bindItems(rail ? railItems(next) : listItems(next));
    }

    @Nullable
    private SidebarModel.Group shownGroup() {
        if (model == null) return null;
        SidebarModel.Group group = model.group(chosen);
        return group != null ? group : model.currentGroup();
    }

    private List<Item> listItems(SidebarModel m) {
        List<Item> items = new ArrayList<>();
        Set<String> onCards = new HashSet<>();
        for (SidebarModel.Row row : m.waiting()) {
            if (row.chat == null) continue;
            items.add(new Item(Kind.CARD, "card:" + row.id, row, null, row.terminal, 0, true));
            onCards.add(row.id);
        }
        List<SidebarModel.Row> others = new ArrayList<>();
        List<SidebarModel.Group> single = new ArrayList<>();
        for (SidebarModel.Group g : m.groups) {
            if (!g.windows) {
                single.add(g);
                continue;
            }
            List<SidebarModel.Row> rows = new ArrayList<>();
            for (SidebarModel.Row row : g.rows) {
                if (onCards.contains(row.id)) continue;
                if (m.chat && !row.agent) others.add(row);
                else rows.add(row);
            }
            if (rows.isEmpty()) continue;
            items.add(label("label:" + g.id, g.name, g.terminal));
            for (SidebarModel.Row row : rows) items.add(row(row, 52, true));
        }
        if (m.chat) {
            for (SidebarModel.Group g : single) others.addAll(g.rows);
            if (items.isEmpty()) items.add(note());
            if (!others.isEmpty()) items.add(label("label:others", string(R.string.ui_sidebar_other_windows), null));
            for (SidebarModel.Row row : others) items.add(row(row, 44, false));
        } else if (!single.isEmpty()) {
            if (!items.isEmpty()) items.add(label("label:others", string(R.string.ui_sidebar_other_terminals), null));
            for (SidebarModel.Group g : single) for (SidebarModel.Row row : g.rows) items.add(row(row, 52, true));
        }
        return items;
    }

    private List<Item> railItems(SidebarModel m) {
        List<Item> items = new ArrayList<>();
        SidebarModel.Group group = shownGroup();
        if (group == null) return items;
        List<SidebarModel.Row> others = new ArrayList<>();
        for (SidebarModel.Row row : group.rows) {
            if (m.chat && !row.agent) others.add(row);
            else items.add(row(row, 60, true));
        }
        if (m.chat && items.isEmpty()) items.add(note());
        if (!others.isEmpty()) items.add(label("label:others", string(R.string.ui_sidebar_other_windows), null));
        for (SidebarModel.Row row : others) items.add(row(row, 48, false));
        return items;
    }

    private Item note() {
        return new Item(Kind.NOTE, "note", null, string(R.string.ui_sidebar_no_agents), null, 0, false);
    }

    private static Item label(String key, String text, @Nullable String terminal) {
        return new Item(Kind.LABEL, key, null, text, terminal, 0, false);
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
            longPress(label, this);
        }

        @Override
        void bind() {
            setText((TextView) view, item.text);
        }
    }

    private class RowHolder extends Holder {
        final LinearLayout line;
        final ImageView icon;
        final TextView name;
        final TextView sub;
        final ImageView state;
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
            String text = row.line != null ? row.line
                : badge != null ? sentence(string(badge.label)) : null;
            boolean showSub = item.line && text != null;
            if (showSub) setText(sub, text);
            sub.setTextColor(red ? danger : row.current ? muted : dim);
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
            card.addView(top.view);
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
        LinearLayout view = new LinearLayout(getContext());
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private TextView text(int sp, int color, boolean strong) {
        TextView view = new TextView(getContext());
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setTypeface(strong ? medium() : Typeface.SANS_SERIF);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        // Lay the text out in the width it has: a centred one would otherwise be scrolled into place on each draw
        view.setHorizontallyScrolling(false);
        return view;
    }

    private static Typeface medium() {
        return Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    private TextView action(int background, int color) {
        TextView view = text(14, color, true);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(12), 0, dp(12), 0);
        view.setBackground(pressable(background, dp(22)));
        return view;
    }

    private ImageView icon(int size) {
        ImageView view = new ImageView(getContext());
        view.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        return view;
    }

    private View iconButton(@DrawableRes int icon, @StringRes int label, int color, int background) {
        ImageView view = new ImageView(getContext());
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setPadding(dp(12), dp(12), dp(12), dp(12));
        view.setImageResource(icon);
        view.setImageTintList(ColorStateList.valueOf(color));
        view.setContentDescription(string(label));
        view.setBackground(pressable(background, dp(24)));
        return view;
    }

    private Drawable pressable(int color, float radius) {
        return new RippleDrawable(ColorStateList.valueOf(ripple), shape(color, radius), shape(Color.WHITE, radius));
    }

    private static GradientDrawable shape(int color, float radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        return drawable;
    }

    /** {@code radii}: x and y are the same for each corner, given twice from the top left clockwise. */
    private static GradientDrawable shape(int color, float[] radii) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadii(radii);
        return drawable;
    }

    private static void show(View view, boolean shown) {
        int visibility = shown ? VISIBLE : GONE;
        if (view.getVisibility() != visibility) view.setVisibility(visibility);
    }

    private static void setText(TextView view, @Nullable String text) {
        String next = text == null ? "" : text;
        if (!next.contentEquals(view.getText())) view.setText(next);
    }

    private static String sentence(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private String string(@StringRes int id) {
        return getContext().getString(id);
    }

    private int dp(int value) {
        return Math.round(value * density);
    }
}
