package com.termux.app.chat;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.PopupWindow;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.termux.R;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * The shelf of a host: conversations whose tmux window is closed and that the daemon keeps at hand until they are
 * resumed (unshelved) or taken off the shelf. Every host has its own; the lists come with its event stream.
 */
public final class ChatShelf {
    /** A conversation on the shelf. */
    public static final class Item {
        /** The session's id, which it has again once it is resumed. */
        @NonNull public final String id;
        /** The agent's kind ({@code claude}), for the icon. */
        @NonNull public final String agent;
        @NonNull public final String title;
        @NonNull public final String cwd;
        @NonNull final String lastWords;
        public final boolean pinned;
        public final long shelvedAtMs;
        @Nullable public final String host;
        @Nullable public final String endpointUrl;
        /** How far its move to another host is; null while it does not move. */
        @Nullable public final ChatMoving moving;

        Item(@NonNull String id, @NonNull String agent, @NonNull String title, @NonNull String cwd,
             @NonNull String lastWords, boolean pinned, long shelvedAtMs, @Nullable String host,
             @Nullable String endpointUrl, @Nullable ChatMoving moving) {
            this.id = id;
            this.agent = agent;
            this.title = title;
            this.cwd = cwd;
            this.lastWords = lastWords;
            this.pinned = pinned;
            this.shelvedAtMs = shelvedAtMs;
            this.host = host;
            this.endpointUrl = endpointUrl;
            this.moving = moving;
        }

        /** Null for something that is no item. */
        @Nullable
        static Item parse(@Nullable JSONObject o) {
            String id = o == null ? "" : text(o, "id");
            if (id.isEmpty()) return null;
            String agent = text(o, "agent");
            String cwd = text(o, "cwd");
            String title = text(o, "title").trim().replaceAll("\\s+", " ");
            if (title.isEmpty()) title = cwd.substring(cwd.lastIndexOf('/') + 1);
            if (title.isEmpty()) title = agent;
            return new Item(id, agent, title, cwd, text(o, "lastWords"), o.optBoolean("pinned", false),
                o.optLong("shelvedAt", 0) * 1000, null, null,
                ChatMoving.fromJson(o.optJSONObject("moving")));
        }

        private static String text(@NonNull JSONObject o, @NonNull String key) {
            return o.isNull(key) ? "" : o.optString(key, "");
        }

        @NonNull
        public Item withEndpoint(@Nullable String host, @Nullable String endpointUrl) {
            return new Item(id, agent, title, cwd, lastWords, pinned, shelvedAtMs, host, endpointUrl, moving);
        }

        /** The same for the same conversation of the same host. */
        @NonNull
        public String key() {
            return (host != null ? host : "") + "\0" + id;
        }

        /** The folder, short: {@code ~/project}. */
        @NonNull
        public String folder() {
            return cwd.replaceFirst("^(/home/[^/]+|/Users/[^/]+|/root)(?=/|$)", "~");
        }

        boolean matches(@NonNull String query) {
            String all = (title + "\n" + (host != null ? host : "") + "\n" + agent + "\n" + cwd + "\n" + lastWords)
                .toLowerCase(Locale.ROOT);
            for (String word : query.trim().toLowerCase(Locale.ROOT).split("\\s+")) if (!all.contains(word)) return false;
            return true;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Item)) return false;
            Item o = (Item) other;
            return key().equals(o.key()) && agent.equals(o.agent) && title.equals(o.title) && cwd.equals(o.cwd)
                && lastWords.equals(o.lastWords) && pinned == o.pinned && shelvedAtMs == o.shelvedAtMs
                && Objects.equals(endpointUrl, o.endpointUrl) && Objects.equals(moving, o.moving);
        }

        @Override
        public int hashCode() {
            return key().hashCode();
        }
    }

    /** What stands against closing a conversation without asking. */
    enum Doubt { NONE, WORKING, WAITING, TASKS }

    private static final String PREFS = "chat_shelf";
    private static final String OPEN = "open";

    private ChatShelf() { }

    /** The items of a frame or an answer, in its order (newest first). */
    @NonNull
    public static List<Item> parse(@Nullable JSONArray items) {
        if (items == null) return Collections.emptyList();
        List<Item> out = new ArrayList<>(items.length());
        for (int i = 0; i < items.length(); i++) {
            Item item = Item.parse(items.optJSONObject(i));
            if (item != null) out.add(item);
        }
        return out;
    }

    /** The shelves of several hosts as one list, newest first; a host reached in two ways counts once. */
    @NonNull
    static List<Item> merge(@NonNull Iterable<List<Item>> shelves) {
        java.util.Map<String, Item> all = new java.util.LinkedHashMap<>();
        for (List<Item> shelf : shelves) for (Item item : shelf) all.putIfAbsent(item.key(), item);
        List<Item> out = new ArrayList<>(all.values());
        out.sort((a, b) -> Long.compare(b.shelvedAtMs, a.shelvedAtMs));
        return out;
    }

    /** Whether shelving the conversation now would stop something, so that the user is asked first. */
    @NonNull
    static Doubt doubt(@NonNull ChatModels.Session session) {
        if ("working".equals(session.state)) return Doubt.WORKING;
        if ("waiting".equals(session.state)) return Doubt.WAITING;
        for (ChatModels.Task task : session.tasks) if (ChatModels.Task.RUNNING.equals(task.status)) return Doubt.TASKS;
        return Doubt.NONE;
    }

    @StringRes
    static int question(@NonNull Doubt doubt) {
        return doubt == Doubt.WORKING ? R.string.ui_shelf_ask_working
            : doubt == Doubt.WAITING ? R.string.ui_shelf_ask_waiting : R.string.ui_shelf_ask_tasks;
    }

    /** What a list shows of the items: all while it is unfolded, else those that move to another host. */
    @NonNull
    public static List<Item> shown(@NonNull List<Item> items, boolean open) {
        if (open) return items;
        List<Item> out = new ArrayList<>();
        for (Item item : items) if (item.moving != null) out.add(item);
        return out;
    }

    /** Whether the lists show the section unfolded; one choice for all of them, folded at first. */
    public static boolean isOpen(@NonNull Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(OPEN, false);
    }

    public static void setOpen(@NonNull Context context, boolean open) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(OPEN, open).apply();
    }

    /** The menu of a held row of the shelf; one that moves can only be asked how far it is. */
    public static void itemMenu(@NonNull View anchor, @NonNull Item item, int accent, @NonNull Runnable unshelve,
                                @NonNull Runnable remove) {
        List<Choice> choices = new ArrayList<>();
        Choice move = ChatMoveSheet.choice(anchor.getContext(), accent, ChatMove.Subject.of(item));
        if (item.moving == null) choices.add(new Choice(R.drawable.ui_ic_archive, R.string.ui_shelf_unshelve, unshelve));
        if (move != null) choices.add(move);
        if (item.moving == null) choices.add(new Choice(R.drawable.ui_ic_delete, R.string.ui_shelf_remove, remove));
        if (!choices.isEmpty()) menu(anchor, choices);
    }

    /** A line of a {@link #menu}. */
    static final class Choice {
        @DrawableRes final int icon;
        @StringRes final int label;
        @NonNull final Runnable action;

        Choice(@DrawableRes int icon, @StringRes int label, @NonNull Runnable action) {
            this.icon = icon;
            this.label = label;
            this.action = action;
        }
    }

    /** The menu of a held row, by the row; a tap outside and Back close it. */
    @NonNull
    static PopupWindow menu(@NonNull View anchor, @NonNull List<Choice> choices) {
        Context context = anchor.getContext();
        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(ChatAttachMenu.dp(context, 18));
        bg.setColor(ColorUtils.blendARGB(surface, fg, ColorUtils.calculateLuminance(surface) < 0.5 ? 0.12f : 0f));
        bg.setStroke(ChatAttachMenu.dp(context, 1), ColorUtils.setAlphaComponent(muted, 50));
        card.setBackground(bg);
        card.setPadding(0, ChatAttachMenu.dp(context, 6), 0, ChatAttachMenu.dp(context, 6));
        card.setElevation(ChatAttachMenu.dp(context, 8));
        int pad = ChatAttachMenu.dp(context, 12);
        LinearLayout wrap = new LinearLayout(context);
        wrap.setPadding(pad, ChatAttachMenu.dp(context, 4), pad, pad);
        wrap.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        PopupWindow popup = new PopupWindow(wrap, ChatAttachMenu.dp(context, 240) + 2 * pad,
            ViewGroup.LayoutParams.WRAP_CONTENT, true);
        for (Choice choice : choices) {
            card.addView(ChatAttachMenu.row(context, choice.icon, context.getString(choice.label), fg, muted, () -> {
                popup.dismiss();
                choice.action.run();
            }));
        }
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        wrap.measure(View.MeasureSpec.makeMeasureSpec(popup.getWidth(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int[] at = new int[2];
        anchor.getLocationInWindow(at);
        boolean below = at[1] + anchor.getHeight() + wrap.getMeasuredHeight() < anchor.getRootView().getHeight();
        popup.showAsDropDown(anchor, 0, below ? 0 : -(anchor.getHeight() + wrap.getMeasuredHeight()), Gravity.END);
        return popup;
    }
}
