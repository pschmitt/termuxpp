package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;
import com.termux.app.PanelLook;

import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Asks before a saved reset of the usage limits is used: what it refills and what not, how many are left, and that it
 * is early while no limit is reached. While the answer to an earlier use is not known it asks about that one instead.
 */
final class ChatResetSheet {
    final BottomSheetDialog dialog;
    /** What the sheet shows now, below its title. */
    final LinearLayout body;
    /** "Use reset" or "Ask again". */
    @Nullable TextView go;
    private final Context context;
    private final PanelLook look;
    private final ChatResetUse.Account account;
    private final ChatResetUse uses;
    private final boolean atLimit;
    private final Supplier<ChatClient.AgentUsage> latest;
    private final TextView title;
    @Nullable private ChatClient.AgentUsage usage;
    @Nullable private String picked;
    @Nullable private String problem;

    /**
     * {@code known}: the account's usage as it was shown. {@code atLimit}: a limit is reached, whatever the numbers
     * say. {@code closed} runs when the sheet is gone.
     */
    static ChatResetSheet show(@NonNull Context context, int accent, @NonNull ChatResetUse.Account account,
                               @Nullable ChatClient.AgentUsage known, boolean atLimit, @NonNull Runnable closed) {
        return new ChatResetSheet(context, accent, account, known, atLimit, closed, ChatResetUse.get(context), () -> {
            Map<String, ChatClient.AgentUsage> all = ChatSessionHub.get().usage(account.endpoint);
            return all == null ? null : all.get(account.agentId);
        });
    }

    ChatResetSheet(@NonNull Context context, int accent, @NonNull ChatResetUse.Account account,
                   @Nullable ChatClient.AgentUsage known, boolean atLimit, @NonNull Runnable closed,
                   @NonNull ChatResetUse uses, @NonNull Supplier<ChatClient.AgentUsage> latest) {
        this.context = context;
        this.account = account;
        this.usage = known;
        this.atLimit = atLimit;
        this.uses = uses;
        this.latest = latest;
        look = new PanelLook(context, accent);
        dialog = ChatSheets.create(context);
        LinearLayout sheet = ChatModeSheet.frame(context, dialog);
        title = look.text(18, look.fg, true);
        ViewCompat.setAccessibilityHeading(title, true);
        sheet.addView(title);
        TextView name = look.text(14, look.muted, false);
        name.setText(account.host == null ? account.label
            : context.getString(R.string.ui_reset_account, account.label, account.host));
        sheet.addView(name);
        body = look.column();
        NestedScrollView scroll = new NestedScrollView(context);
        scroll.addView(body);
        sheet.addView(scroll);
        bind();
        ChatResetUse.Listener listener = this::onUse;
        ChatSessionHub.Listener hub = new ChatSessionHub.Listener() {
            @Override
            public void onSessionsChanged() { }

            @Override
            public void onUsageChanged(@NonNull String endpointUrl) {
                if (!endpointUrl.equals(account.endpoint)) return;
                ChatClient.AgentUsage now = latest.get();
                if (now == null || uses.isRunning(account)) return;
                usage = now;
                bind();
            }
        };
        uses.addListener(listener);
        ChatSessionHub.get().addListener(hub);
        dialog.setOnDismissListener(d -> {
            uses.removeListener(listener);
            ChatSessionHub.get().removeListener(hub);
            closed.run();
        });
        ChatSheets.show(dialog, sheet, 0.4f, ViewGroup.LayoutParams.WRAP_CONTENT, false);
    }

    private boolean onUse(@NonNull String key, boolean done, @Nullable String problem) {
        if (!key.equals(account.key())) return false;
        this.problem = problem;
        if (done) {
            dialog.dismiss();
            return true;
        }
        ChatClient.AgentUsage now = latest.get();
        if (now != null) usage = now;
        bind();
        return problem != null;
    }

    private void bind() {
        body.removeAllViews();
        boolean running = uses.isRunning(account);
        // While it runs it is the one just agreed to, or asked about again
        boolean open = !running && uses.pending(account) != null;
        title.setText(open ? R.string.ui_reset_open : R.string.ui_reset_title);
        if (open) {
            note(ChatResetUse.UNKNOWN, true);
            buttons(R.string.ui_reset_close, R.string.ui_reset_again, R.drawable.ui_ic_refresh, true,
                () -> uses.askAgain(account));
            TextView quiet = look.text(13, look.muted, false);
            wrap(quiet);
            quiet.setText(R.string.ui_reset_again_safe);
            quiet.setPadding(0, look.dp(10), 0, 0);
            body.addView(quiet);
            return;
        }
        ChatSavedResets saved = usage == null ? null : usage.resets;
        List<ChatSavedResets.Kind> kinds = saved == null ? java.util.Collections.emptyList() : saved.kinds();
        ChatSavedResets.Kind kind = null;
        for (ChatSavedResets.Kind k : kinds) if (k.usable && k.id.equals(picked)) kind = k;
        for (ChatSavedResets.Kind k : kinds) if (kind == null && k.usable) kind = k;
        if (kind == null && !kinds.isEmpty()) kind = kinds.get(0);
        if (kinds.size() > 1) for (ChatSavedResets.Kind k : kinds) choice(k, k == kind, running);
        boolean some = saved != null && saved.available > 0;
        if (some) {
            for (ChatSavedResets.Fact f : saved.facts(kind, ZoneId.systemDefault(), Locale.getDefault()))
                fact(f.what, f.value);
            String reset = ChatUsagePace.formatResetOrKeep(usage.reset, ZoneId.systemDefault(), Locale.getDefault(),
                java.time.Instant.now());
            if (reset != null) fact(context.getString(R.string.ui_reset_without),
                context.getString(R.string.ui_reset_five_hours, reset));
        }
        String early = atLimit ? null : ChatSavedResets.room(usage);
        if (problem != null) note(problem, true);
        else if (!some) note(context.getString(R.string.ui_reset_none), false);
        else if (kind != null && !kind.usable)
            note(kind.whyNot != null ? kind.whyNot : context.getString(R.string.ui_reset_not_now), false);
        else if (early != null) note(early, false);
        ChatSavedResets.Kind use = kind;
        buttons(R.string.ui_reset_keep, running ? R.string.ui_reset_running : R.string.ui_reset_use,
            R.drawable.ui_ic_menu_reset, !running && some && (use == null || use.usable), () -> {
                problem = null;
                uses.use(account, saved.available, use == null ? null : use.id);
            });
    }

    // ---- Building blocks

    private static void wrap(@NonNull TextView view) {
        view.setSingleLine(false);
        view.setEllipsize(null);
    }

    private void choice(@NonNull ChatSavedResets.Kind kind, boolean on, boolean locked) {
        LinearLayout row = look.column();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(look.dp(56));
        row.setPadding(look.dp(14), look.dp(8), look.dp(14), look.dp(8));
        row.setBackground(look.choice(on && kind.usable, look.raised, look.dp(16)));
        row.setSelected(on);
        TextView name = look.text(16, kind.usable ? look.fg : look.muted, on);
        name.setText(kind.title != null ? kind.title : context.getString(R.string.ui_reset_kind));
        row.addView(name);
        TextView line = look.text(13, look.muted, false);
        wrap(line);
        line.setText(kind.usable ? context.getString(R.string.ui_reset_left, kind.left)
            : kind.whyNot != null ? kind.whyNot : context.getString(R.string.ui_reset_not_now));
        row.addView(line);
        row.setEnabled(kind.usable && !locked);
        if (row.isEnabled()) row.setOnClickListener(v -> {
            picked = kind.id;
            problem = null;
            bind();
        });
        body.addView(row, below(8));
    }

    private void fact(@NonNull String what, @NonNull String value) {
        LinearLayout row = new LinearLayout(context);
        TextView name = look.text(14, look.muted, false);
        name.setText(what);
        row.addView(name, new LinearLayout.LayoutParams(look.dp(116), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView text = look.text(15, look.fg, false);
        wrap(text);
        text.setText(value);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        body.addView(row, below(10));
    }

    private void note(@NonNull String text, boolean bad) {
        int tone = bad ? ChatNoticeCard.ERROR_COLOR : ChatNoticeCard.WARNING_COLOR;
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(look.dp(14), look.dp(10), look.dp(14), look.dp(10));
        row.setBackground(PanelLook.shape(ColorUtils.blendARGB(
            ContextCompat.getColor(context, R.color.ui_surface), tone, 0.16f), look.dp(14)));
        ImageView icon = look.icon(20);
        icon.setImageResource(R.drawable.ui_ic_warning);
        icon.setImageTintList(ColorStateList.valueOf(tone));
        row.addView(icon);
        TextView view = look.text(14, look.fg, false);
        wrap(view);
        view.setText(text);
        ViewCompat.setAccessibilityLiveRegion(view, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.setMarginStart(look.dp(12));
        row.addView(view, lp);
        body.addView(row, below(14));
    }

    private void buttons(int close, int action, @DrawableRes int icon, boolean enabled, @NonNull Runnable run) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.END);
        TextView back = look.text(15, look.fg, true);
        back.setText(close);
        button(back, R.drawable.ui_ic_arrow_back, look.fg, Color.TRANSPARENT);
        back.setOnClickListener(v -> dialog.dismiss());
        row.addView(back);
        go = look.text(15, look.onAccent, true);
        go.setText(action);
        button(go, icon, look.onAccent, look.accent);
        go.setEnabled(enabled);
        go.setAlpha(enabled ? 1f : 0.6f);
        if (enabled) go.setOnClickListener(v -> {
            v.setEnabled(false);
            run.run();
        });
        row.addView(go);
        body.addView(row, below(18));
    }

    private void button(@NonNull TextView view, @DrawableRes int icon, int color, int background) {
        ChatMoveBanner.icon(view, icon, color);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(look.dp(48));
        view.setPadding(look.dp(16), 0, look.dp(20), 0);
        view.setBackground(look.pressable(background, look.dp(24)));
    }

    @NonNull
    private LinearLayout.LayoutParams below(int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = look.dp(dp);
        return lp;
    }

    /**
     * The line under an account's usage: how many saved resets there are and until when, and the button. An open use
     * is told of even when none is left. Hidden when there is nothing to say.
     */
    static final class Line {
        final LinearLayout view;
        final TextView text;
        final TextView button;
        private final Context context;

        Line(@NonNull Context context, int accent) {
            this.context = context;
            PanelLook look = new PanelLook(context, accent);
            view = new LinearLayout(context);
            view.setGravity(Gravity.CENTER_VERTICAL);
            text = look.text(13, look.muted, false);
            wrap(text);
            view.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            button = look.text(14, look.fg, true);
            ChatMoveBanner.icon(button, R.drawable.ui_ic_menu_reset, look.accent);
            button.setGravity(Gravity.CENTER);
            button.setMinHeight(look.dp(48));
            // The touch target is taller than what is drawn. The padding comes after: an inset brings its own
            button.setBackground(new android.graphics.drawable.InsetDrawable(
                look.pressable(look.raised, look.dp(20)), 0, look.dp(4), 0, look.dp(4)));
            button.setPadding(look.dp(14), 0, look.dp(16), 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(look.dp(12));
            view.addView(button, lp);
            view.setVisibility(View.GONE);
        }

        /** {@code account} is null where a reset cannot be used from: then there is no button. */
        void bind(@Nullable ChatSavedResets saved, @Nullable ChatResetUse.Account account, @NonNull Runnable ask) {
            boolean open = account != null && ChatResetUse.get(context).pending(account) != null;
            boolean some = saved != null && saved.available > 0;
            PanelLook.show(view, open || some);
            if (open) text.setText(R.string.ui_reset_open_line);
            else if (some) text.setText(saved.summary(ZoneId.systemDefault(), Locale.getDefault()));
            PanelLook.show(button, account != null);
            button.setText(open ? R.string.ui_reset_look : R.string.ui_reset_one);
            button.setOnClickListener(v -> ask.run());
        }
    }
}
