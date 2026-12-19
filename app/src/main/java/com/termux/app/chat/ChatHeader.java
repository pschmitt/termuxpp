package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.termux.R;
import com.termux.app.terminal.TmuxAgentStateIcon;
import com.termux.app.terminal.TmuxProgramIcon;

import java.util.Objects;

/**
 * The Chat View header, built in code: one quiet row on the chat background with a hairline under it. The
 * conversations button, the agent's avatar (a tint of the agent's colour, its icon and a state dot), the title
 * with a single meta line ({@code host · model · +12% pace}) and the button back to the terminal. Tapping the
 * avatar or the text opens the conversation sheet; the model, the permission mode and the usage are in it, not
 * in the header.
 */
final class ChatHeader {

    interface Listener {
        void onMenu();
        /** The avatar or the text was tapped: open the conversation sheet. */
        void onDetails();
        void onActivity();
        void onTerminal();
    }

    private final Context context;
    private final int fg;
    private final int muted;
    private final int shelf;
    private final int surface;
    private final boolean dark;
    private final int accent;
    private final int warn;
    private final int good;
    private final int bad;

    private final LinearLayout root;
    private final ImageButton menuBtn;
    private final View detailsArea;
    private final ImageView avatar;
    private final View badge;
    private final TextView title;
    private final TextView meta;
    private final LinearLayout activityPill;

    @Nullable private String host;
    @Nullable private String model;
    @Nullable private String paceText;
    @Nullable private ChatUsagePace.Level paceLevel;
    @Nullable private String status;
    /** What the meta line shows now: it is rebuilt only when this changes. */
    @Nullable private String shownMeta;

    ChatHeader(@NonNull Context context, int surface, int accent, @NonNull Listener listener) {
        this.context = context;
        this.surface = surface;
        this.accent = accent;
        this.dark = ColorUtils.calculateLuminance(surface) < 0.5;
        this.fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        this.muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        this.shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        this.warn = ContextCompat.getColor(context, R.color.ui_active);
        this.good = ContextCompat.getColor(context, R.color.ui_service_running);
        this.bad = ContextCompat.getColor(context, R.color.ui_danger);

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(surface);

        LinearLayout topBar = new LinearLayout(context);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setClipChildren(false);
        topBar.setPadding(dp(6), 0, dp(6), 0);

        menuBtn = iconButton(R.drawable.ui_ic_menu, "Conversations");
        menuBtn.setOnClickListener(v -> listener.onMenu());
        topBar.addView(menuBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        // Avatar and text are one tap target
        LinearLayout area = new LinearLayout(context);
        area.setGravity(Gravity.CENTER_VERTICAL);
        area.setClipChildren(false);
        area.setPadding(dp(4), dp(4), dp(4), dp(4));
        area.setMinimumHeight(dp(48));
        area.setClickable(true);
        area.setFocusable(true);
        area.setOnClickListener(v -> listener.onDetails());
        area.setBackground(roundedRipple(12));
        detailsArea = area;

        FrameLayout avatarBox = new FrameLayout(context);
        avatarBox.setClipChildren(false);
        avatar = new ImageView(context);
        avatar.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int inset = Math.round(7.5f * context.getResources().getDisplayMetrics().density);
        avatar.setPadding(inset, inset, inset, inset);
        avatarBox.addView(avatar, new FrameLayout.LayoutParams(dp(34), dp(34)));
        // The state dot: 11dp, ringed in the header's colour so that it reads on the avatar
        badge = new View(context);
        FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(dp(15), dp(15), Gravity.BOTTOM | Gravity.END);
        badgeLp.setMarginEnd(dp(-3));
        badgeLp.bottomMargin = dp(-3);
        badge.setVisibility(View.GONE);
        avatarBox.addView(badge, badgeLp);
        area.addView(avatarBox, new LinearLayout.LayoutParams(dp(34), dp(34)));

        LinearLayout col = new LinearLayout(context);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        title = new TextView(context);
        title.setText("Chat View");
        title.setTextColor(fg);
        title.setTextSize(17f);
        title.setTypeface(semibold());
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(title, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        meta = new TextView(context);
        meta.setTextColor(muted);
        meta.setTextSize(13f);
        meta.setSingleLine();
        meta.setEllipsize(TextUtils.TruncateAt.END);
        meta.setVisibility(View.GONE);
        col.addView(meta, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        colLp.setMarginStart(dp(8));
        area.addView(col, colLp);
        area.setContentDescription("Conversation details");
        topBar.addView(area, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        // The way back to the terminal: what leaving the Chat View does
        ImageButton terminalBtn = iconButton(R.drawable.ui_ic_terminal, "Show terminal");
        terminalBtn.setOnClickListener(v -> listener.onTerminal());
        LinearLayout.LayoutParams terminalLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        terminalLp.setMarginStart(dp(4));
        topBar.addView(terminalBtn, terminalLp);
        root.addView(topBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        View divider = new View(context);
        divider.setBackgroundColor(ColorUtils.setAlphaComponent(muted, 56));
        root.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        // Background work of the agent: a slim pill under the header, shown while something runs
        activityPill = new LinearLayout(context);
        activityPill.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        activityPill.setPadding(dp(12), dp(4), dp(12), dp(4));
        activityPill.setBackgroundColor(surface);
        activityPill.setVisibility(View.GONE);
        activityPill.setOnClickListener(v -> listener.onActivity());
        root.addView(activityPill, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    @NonNull
    View view() {
        return root;
    }

    void setMenuVisible(boolean visible) {
        menuBtn.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    /** A connection or error line in place of the meta line; null or empty brings the meta line back. */
    void setStatus(@Nullable String text) {
        String next = text != null && !text.isEmpty() ? text : null;
        if (Objects.equals(next, status)) return;
        status = next;
        refreshMeta();
    }

    /** Fills the title, avatar, state dot and meta line from {@code session}. */
    void bind(@NonNull ChatModels.Session session, @Nullable String state) {
        String name = !session.windowName.isEmpty() ? session.windowName : session.agentLabel();
        if (!name.contentEquals(title.getText())) title.setText(name);
        String nextHost = session.host != null && !session.host.isEmpty() ? session.host : null;
        boolean hostChanged = !Objects.equals(nextHost, host);
        host = nextHost;

        TmuxProgramIcon icon = TmuxProgramIcon.forCommand(session.agent);
        int tint;
        if (icon != null) {
            avatar.setImageResource(icon.drawable);
            tint = session.agentColor() != null ? session.agentColor() : TmuxProgramIcon.tint(icon, fg, shelf);
        } else {
            avatar.setImageResource(R.drawable.ui_ic_chat);
            tint = muted;
        }
        avatar.setImageTintList(ColorStateList.valueOf(tint));
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(ColorUtils.blendARGB(surface, tint, dark ? 0.25f : 0.15f));
        avatar.setBackground(circle);

        TmuxAgentStateIcon stateIcon = TmuxAgentStateIcon.forState(state);
        if (stateIcon != null) {
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(stateIcon.color);
            dot.setStroke(dp(2), surface);
            badge.setBackground(dot);
            badge.setVisibility(View.VISIBLE);
            detailsArea.setContentDescription(name + ", " + context.getString(stateIcon.label));
        } else {
            badge.setVisibility(View.GONE);
            detailsArea.setContentDescription(name);
        }
        if (hostChanged) refreshMeta();
        bindActivity(session);
    }

    /** Updates the model of the meta line and the activity pill of {@code session}. */
    void bindActivity(@NonNull ChatModels.Session session) {
        String next = session.model != null && !session.model.isEmpty() ? modelLabel(session.model) : null;
        boolean changed = !Objects.equals(next, model);
        model = next;
        if (changed) refreshMeta();
        bindPills(session);
    }

    /** {@code opus 4.7} as {@code Opus 4.7}: the Claude families start with a capital. */
    @NonNull
    static String modelLabel(@NonNull String raw) {
        String s = ChatActivityFormat.shortModel(raw);
        String lower = s.toLowerCase(java.util.Locale.ROOT);
        boolean family = lower.startsWith("opus") || lower.startsWith("sonnet") || lower.startsWith("haiku");
        return family ? Character.toUpperCase(s.charAt(0)) + s.substring(1) : s;
    }

    /** The usage pace of the conversation's agent, as {@code +12% pace} in the meta line; null leaves it out. */
    void setPace(@Nullable Double pace) {
        // Called with every header update: the line is rebuilt only when what it shows changed
        String text = pace == null ? null : ChatUsagePace.format(pace) + " pace";
        ChatUsagePace.Level level = pace == null ? null : ChatUsagePace.level(pace);
        if (Objects.equals(text, paceText) && level == paceLevel) return;
        paceText = text;
        paceLevel = level;
        refreshMeta();
    }

    private int paceColor(@NonNull ChatUsagePace.Level level) {
        return level == ChatUsagePace.Level.BAD ? bad : level == ChatUsagePace.Level.WARN ? warn : good;
    }

    private void refreshMeta() {
        CharSequence line;
        if (status != null) {
            line = status;
        } else {
            SpannableStringBuilder b = new SpannableStringBuilder();
            if (host != null) b.append(host);
            if (model != null) {
                if (b.length() > 0) b.append(" \u00b7 ");
                b.append(model);
            }
            if (paceText != null && paceLevel != null) {
                if (b.length() > 0) b.append(" \u00b7 ");
                int start = b.length();
                b.append(paceText);
                b.setSpan(new ForegroundColorSpan(paceColor(paceLevel)), start, b.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                b.setSpan(new StyleSpan(Typeface.BOLD), start, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            line = b;
        }
        String key = line.toString() + (status == null && paceLevel != null ? "|" + paceLevel : "");
        if (key.equals(shownMeta)) return;
        shownMeta = key;
        meta.setText(line);
        meta.setVisibility(line.length() == 0 ? View.GONE : View.VISIBLE);
    }

    private void bindPills(@NonNull ChatModels.Session session) {
        activityPill.removeAllViews();
        if (ChatActivityFormat.running(session.tasks) == 0) {
            activityPill.setVisibility(View.GONE);
            return;
        }
        LinearLayout pill = new LinearLayout(context);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setCornerRadius(dp(12));
        pillBg.setColor(ColorUtils.setAlphaComponent(accent, 30));
        pill.setBackground(pillBg);
        String[] kinds = {"shell", "monitor", "agent"};
        boolean first = true;
        StringBuilder description = new StringBuilder("Running in the background:");
        for (String kind : kinds) {
            int n = ChatActivityFormat.running(session.tasks, kind);
            if (n == 0) continue;
            if (!first) {
                TextView dot = new TextView(context);
                dot.setText("·");
                dot.setTextColor(muted);
                dot.setPadding(dp(6), 0, dp(6), 0);
                pill.addView(dot);
            }
            first = false;
            ImageView icon = new ImageView(context);
            icon.setImageResource(ChatActivitySheet.iconFor(kind));
            icon.setImageTintList(ColorStateList.valueOf(accent));
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(14), dp(14));
            iconLp.setMarginEnd(dp(4));
            pill.addView(icon, iconLp);
            TextView label = new TextView(context);
            label.setText(n + " " + ChatActivityFormat.kindLabel(kind));
            label.setTextColor(fg);
            label.setTextSize(11.5f);
            pill.addView(label);
            description.append(' ').append(n).append(' ').append(ChatActivityFormat.kindLabel(kind));
        }
        activityPill.setContentDescription(description);
        activityPill.addView(pill);
        activityPill.setVisibility(View.VISIBLE);
    }

    @NonNull
    private static Typeface semibold() {
        return Build.VERSION.SDK_INT >= 28 ? Typeface.create(Typeface.DEFAULT, 600, false)
            : Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    /** A 44dp icon button with a round ripple. */
    @NonNull
    private ImageButton iconButton(int drawable, @NonNull String description) {
        ImageButton b = new ImageButton(context);
        b.setImageResource(drawable);
        b.setImageTintList(ColorStateList.valueOf(fg));
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.BLACK);
        b.setBackground(new RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 60)), null, mask));
        b.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = dp(10);
        b.setPadding(pad, pad, pad, pad);
        b.setContentDescription(description);
        return b;
    }

    @NonNull
    private Drawable roundedRipple(int radiusDp) {
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(radiusDp));
        mask.setColor(Color.BLACK);
        return new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 60)), null, mask);
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
