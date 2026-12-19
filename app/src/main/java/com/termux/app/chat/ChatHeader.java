package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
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

/**
 * The Chat View header, built in code. Two looks, picked by {@code sessions.chat.header}: the default
 * Material 3 top app bar (tonal surface, tonal avatar in the agent's color, title with a state dot,
 * a subtitle row with host, model chip, permission-mode chip, usage-pace chip and background activity, 48dp icon
 * buttons) and a compact single dense row.
 */
final class ChatHeader {

    interface Listener {
        void onMenu();
        void onConversations();
        void onModel();
        void onMode();
        void onPace();
        void onActivity();
        void onTerminal();
    }

    private final Context context;
    private final boolean compact;
    private final int fg;
    private final int muted;
    private final int shelf;
    private final int accent;
    private final int tonal;
    private final int tonalScrolled;

    private final LinearLayout root;
    private final LinearLayout topBar;
    private final View divider;
    private final ImageButton menuBtn;
    private final ImageView avatar;
    private final TextView title;
    private final TextView status;
    @Nullable private final TextView subtitle;
    private final TextView modelChip;
    private final FitChip modeChip;
    private final TextView paceChip;
    private final int warn;
    private final int good;
    private final int bad;
    private final LinearLayout activityPill;
    private boolean scrolled;
    @Nullable private String shownPace;
    @Nullable private ChatUsagePace.Level shownLevel;

    ChatHeader(@NonNull Context context, boolean compact, int surface, int accent, @NonNull Listener listener) {
        this.context = context;
        this.compact = compact;
        this.accent = accent;
        this.fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        this.muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        this.shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        this.warn = ContextCompat.getColor(context, R.color.ui_active);
        this.good = ContextCompat.getColor(context, R.color.ui_service_running);
        this.bad = ContextCompat.getColor(context, R.color.ui_danger);
        this.tonal = ColorUtils.blendARGB(surface, accent, 0.06f);
        this.tonalScrolled = ColorUtils.blendARGB(surface, accent, 0.14f);

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);

        topBar = new LinearLayout(context);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(compact ? surface : tonal);
        topBar.setMinimumHeight(dp(compact ? 44 : 64));
        topBar.setPadding(dp(compact ? 6 : 4), dp(compact ? 2 : 4), dp(compact ? 6 : 4), dp(compact ? 2 : 4));
        int btn = compact ? 40 : 48;

        menuBtn = iconButton(R.drawable.ui_ic_menu, "Open sidebar");
        menuBtn.setOnClickListener(v -> listener.onMenu());
        topBar.addView(menuBtn, new LinearLayout.LayoutParams(dp(btn), dp(btn)));

        // The agent's icon: a tonal circle tinted with the agent's color (default) or the bare glyph (compact)
        avatar = new ImageView(context);
        avatar.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams logoLp;
        if (compact) {
            logoLp = new LinearLayout.LayoutParams(dp(16), dp(16));
            logoLp.setMarginStart(dp(6));
            logoLp.setMarginEnd(dp(8));
        } else {
            avatar.setPadding(dp(9), dp(9), dp(9), dp(9));
            logoLp = new LinearLayout.LayoutParams(dp(40), dp(40));
            logoLp.setMarginStart(dp(12));
            logoLp.setMarginEnd(dp(12));
        }
        topBar.addView(avatar, logoLp);

        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setGravity(Gravity.CENTER_VERTICAL);
        titleCol.setOnClickListener(v -> listener.onConversations());
        titleCol.setContentDescription("Conversations");
        titleCol.setBackground(roundedRipple(8));
        title = new TextView(context);
        title.setText("Chat View");
        title.setTextColor(fg);
        title.setTextSize(compact ? 13.5f : 17f);
        title.setTypeface(compact ? Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            : Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        // Wrap the text so the state dot follows the name instead of sitting at the far edge
        titleCol.addView(title, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        status = new TextView(context);
        status.setTextColor(muted);
        status.setTextSize(11);
        status.setSingleLine();
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setVisibility(View.GONE);
        titleCol.addView(status);
        topBar.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        modelChip = new TextView(context);
        modelChip.setTextColor(compact ? muted : fg);
        modelChip.setTextSize(compact ? 11 : 11.5f);
        modelChip.setSingleLine();
        modelChip.setEllipsize(TextUtils.TruncateAt.END);
        modelChip.setMaxWidth(dp(120));
        modelChip.setPadding(dp(8), dp(compact ? 3 : 2), dp(8), dp(compact ? 3 : 2));
        GradientDrawable chipBg = new GradientDrawable();
        chipBg.setCornerRadius(dp(10));
        chipBg.setColor(ColorUtils.setAlphaComponent(compact ? muted : accent, compact ? 28 : 40));
        modelChip.setBackground(chipBg);
        modelChip.setVisibility(View.GONE);
        modelChip.setContentDescription("Model");
        modelChip.setOnClickListener(v -> listener.onModel());

        // Claude's permission mode: icon and label, tapping opens the mode sheet
        modeChip = new FitChip(context);
        modeChip.setTextColor(compact ? muted : fg);
        modeChip.setTextSize(compact ? 11 : 11.5f);
        modeChip.setSingleLine();
        modeChip.setMaxWidth(dp(112));
        modeChip.setCompoundDrawablePadding(dp(4));
        modeChip.setGravity(Gravity.CENTER_VERTICAL);
        modeChip.setVisibility(View.GONE);
        modeChip.setOnClickListener(v -> listener.onMode());

        // The usage pace of the agent: a speedometer and "+12%", coloured by how far ahead of the week it is
        paceChip = new TextView(context);
        paceChip.setTextColor(compact ? muted : fg);
        paceChip.setTextSize(compact ? 11 : 11.5f);
        paceChip.setSingleLine();
        paceChip.setCompoundDrawablePadding(dp(4));
        paceChip.setGravity(Gravity.CENTER_VERTICAL);
        paceChip.setPadding(dp(8), dp(compact ? 3 : 2), dp(8), dp(compact ? 3 : 2));
        paceChip.setVisibility(View.GONE);
        paceChip.setContentDescription("Usage pace");
        paceChip.setOnClickListener(v -> listener.onPace());

        activityPill = new LinearLayout(context);
        activityPill.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        activityPill.setVisibility(View.GONE);
        activityPill.setOnClickListener(v -> listener.onActivity());

        if (compact) {
            // The model sits on the title's line; the activity pill gets a slim row under the bar
            subtitle = null;
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            chipLp.setMarginStart(dp(6));
            topBar.addView(modelChip, chipLp);
            LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            modeLp.setMarginStart(dp(4));
            topBar.addView(modeChip, modeLp);
            LinearLayout.LayoutParams paceLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            paceLp.setMarginStart(dp(4));
            topBar.addView(paceChip, paceLp);
        } else {
            // Subtitle row under the title: host or window, the model chip, the background activity
            LinearLayout subtitleRow = new LinearLayout(context);
            subtitleRow.setGravity(Gravity.CENTER_VERTICAL);
            subtitle = new TextView(context);
            subtitle.setTextColor(muted);
            subtitle.setTextSize(12);
            subtitle.setSingleLine();
            subtitle.setEllipsize(TextUtils.TruncateAt.END);
            subtitle.setMaxWidth(dp(84));
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            subLp.setMarginEnd(dp(6));
            subtitleRow.addView(subtitle, subLp);
            subtitleRow.addView(modelChip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            modeLp.setMarginStart(dp(4));
            subtitleRow.addView(modeChip, modeLp);
            LinearLayout.LayoutParams paceLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            paceLp.setMarginStart(dp(4));
            // On the bar itself: the subtitle row is full with the model and mode chips
            topBar.addView(paceChip, paceLp);
            LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pillLp.setMarginStart(dp(6));
            subtitleRow.addView(activityPill, pillLp);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = dp(2);
            titleCol.addView(subtitleRow, rowLp);
        }

        // The way back to the terminal: what leaving the Chat View does
        ImageButton terminalBtn = iconButton(R.drawable.ui_ic_terminal, "Show terminal");
        terminalBtn.setOnClickListener(v -> listener.onTerminal());
        LinearLayout.LayoutParams terminalLp = new LinearLayout.LayoutParams(dp(btn), dp(btn));
        terminalLp.setMarginStart(dp(compact ? 4 : 8));
        topBar.addView(terminalBtn, terminalLp);
        root.addView(topBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        divider = new View(context);
        divider.setBackgroundColor(ColorUtils.setAlphaComponent(muted, compact ? 32 : 48));
        divider.setAlpha(compact ? 1f : 0f);
        root.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        if (compact) {
            // Background work of the agent: a slim pill under the header, shown while something runs
            activityPill.setPadding(dp(12), dp(4), dp(12), dp(4));
            activityPill.setBackgroundColor(surface);
            root.addView(activityPill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    @NonNull
    View view() {
        return root;
    }

    void setMenuVisible(boolean visible) {
        menuBtn.setVisibility(visible ? View.VISIBLE : View.GONE);
        // Without the menu button the avatar keeps the edge margin on its own
    }

    /** A connection or error line under the title; null or empty hides it. */
    void setStatus(@Nullable String text) {
        status.setText(text);
        status.setVisibility(text != null && !text.isEmpty() ? View.VISIBLE : View.GONE);
    }

    /** The default app bar takes a deeper tint and a hairline once the list scrolls under it. */
    void setListScrolled(boolean listScrolled) {
        if (compact || listScrolled == scrolled) return;
        scrolled = listScrolled;
        topBar.setBackgroundColor(listScrolled ? tonalScrolled : tonal);
        divider.animate().alpha(listScrolled ? 1f : 0f).setDuration(150).start();
    }

    /** Fills the title, avatar, state dot, subtitle and model chip from {@code session}. */
    void bind(@NonNull ChatModels.Session session, @Nullable String state, boolean showHost) {
        String name = !session.windowName.isEmpty() ? session.windowName : session.agentLabel();
        if (compact) {
            title.setText((showHost ? session.host : String.valueOf(session.windowIndex)) + " · " + name);
        } else {
            title.setText(name);
        }
        if (subtitle != null) {
            subtitle.setText(showHost ? session.host : "Window " + session.windowIndex);
        }

        TmuxProgramIcon icon = TmuxProgramIcon.forCommand(session.agent);
        if (icon != null || !compact) {
            avatar.setVisibility(View.VISIBLE);
            int tint;
            if (icon != null) {
                avatar.setImageResource(icon.drawable);
                tint = session.agentColor() != null ? session.agentColor() : TmuxProgramIcon.tint(icon, fg, shelf);
            } else {
                avatar.setImageResource(R.drawable.ui_ic_chat);
                tint = muted;
            }
            avatar.setImageTintList(ColorStateList.valueOf(tint));
            if (!compact) {
                GradientDrawable circle = new GradientDrawable();
                circle.setShape(GradientDrawable.OVAL);
                circle.setColor(ColorUtils.setAlphaComponent(tint, 40));
                avatar.setBackground(circle);
            }
        } else {
            avatar.setVisibility(View.GONE);
        }

        // The state sits right after the name as a small dot: the title ellipsizes before it, never the other way round.
        TmuxAgentStateIcon badge = TmuxAgentStateIcon.forState(state);
        if (badge != null) {
            int size = dp(compact ? 8 : 10);
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(badge.color);
            dot.setSize(size, size);
            dot.setBounds(0, 0, size, size);
            title.setCompoundDrawablesRelative(null, null, dot, null);
            title.setCompoundDrawablePadding(dp(8));
            title.setContentDescription(name + ", " + context.getString(badge.label));
        } else {
            title.setCompoundDrawablesRelative(null, null, null, null);
            title.setContentDescription(name);
        }
        bindActivity(session);
    }

    /** Shows the model chip and the activity pill of {@code session}; both stay hidden for daemons that send none. */
    void bindActivity(@NonNull ChatModels.Session session) {
        if (session.model != null) {
            modelChip.setText(ChatActivityFormat.shortModel(session.model));
            modelChip.setVisibility(View.VISIBLE);
        } else {
            modelChip.setVisibility(View.GONE);
        }
        bindMode(session);
        activityPill.removeAllViews();
        if (ChatActivityFormat.running(session.tasks) == 0) {
            activityPill.setVisibility(View.GONE);
            return;
        }
        LinearLayout pill = new LinearLayout(context);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(10), dp(compact ? 4 : 2), dp(10), dp(compact ? 4 : 2));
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
            // The slim default row has no room for the words: icon and count, the words go to the description
            label.setText(compact ? n + " " + ChatActivityFormat.kindLabel(kind) : String.valueOf(n));
            label.setTextColor(fg);
            label.setTextSize(11.5f);
            pill.addView(label);
            description.append(' ').append(n).append(' ').append(ChatActivityFormat.kindLabel(kind));
        }
        activityPill.setContentDescription(description);
        activityPill.addView(pill);
        activityPill.setVisibility(View.VISIBLE);
    }

    /** The permission-mode chip; hidden for other agents and older daemons. */
    private void bindMode(@NonNull ChatModels.Session session) {
        ChatPermissionMode mode = ChatPermissionMode.fromId(session.permissionMode);
        if (mode == null) {
            modeChip.setVisibility(View.GONE);
        } else {
            boolean bypass = mode.warning;
            boolean plain = mode == ChatPermissionMode.DEFAULT;
            int tint = bypass ? warn : plain ? muted : accent;
            Drawable icon = ContextCompat.getDrawable(context, mode.icon);
            if (icon != null) {
                icon = icon.mutate();
                icon.setTint(tint);
                int size = dp(12);
                icon.setBounds(0, 0, size, size);
                modeChip.setCompoundDrawablesRelative(icon, null, null, null);
            }
            // The plain mode is a subtle icon-only chip: it is the unremarkable case, but still the way to the sheet
            // The label stays whole or goes: when it does not fit the chip shows only its icon
            modeChip.setLabel(plain ? "" : mode.chipLabel, dp(4), dp(8), dp(7), dp(compact ? 3 : 2));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(10));
            bg.setColor(ColorUtils.setAlphaComponent(tint, bypass ? 70 : plain ? 22 : compact ? 36 : 40));
            modeChip.setBackground(bg);
            modeChip.setContentDescription("Permission mode: " + mode.title);
            modeChip.setVisibility(View.VISIBLE);
        }
    }

    /**
     * Shows the usage pace of the conversation's agent as {@code +12%}; null (no pace known, an older daemon)
     * hides the chip.
     */
    void setPace(@Nullable Double pace) {
        // Called with every header update: redo the drawables only when the shown value changed
        String shown = pace == null ? null : ChatUsagePace.format(pace);
        if (java.util.Objects.equals(shown, shownPace) && ChatUsagePace.level(pace == null ? 0 : pace) == shownLevel) return;
        shownPace = shown;
        shownLevel = ChatUsagePace.level(pace == null ? 0 : pace);
        if (pace == null) {
            paceChip.setVisibility(View.GONE);
            return;
        }
        ChatUsagePace.Level level = ChatUsagePace.level(pace);
        int tint = level == ChatUsagePace.Level.BAD ? bad : level == ChatUsagePace.Level.WARN ? warn : good;
        Drawable icon = ContextCompat.getDrawable(context, R.drawable.ui_ic_speed);
        if (icon != null) {
            icon = icon.mutate();
            icon.setTint(tint);
            int size = dp(12);
            icon.setBounds(0, 0, size, size);
            paceChip.setCompoundDrawablesRelative(icon, null, null, null);
        }
        String text = ChatUsagePace.format(pace);
        paceChip.setText(text);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(ColorUtils.setAlphaComponent(tint, level == ChatUsagePace.Level.BAD ? 70 : 46));
        paceChip.setBackground(bg);
        paceChip.setContentDescription("Usage pace " + text);
        paceChip.setVisibility(View.VISIBLE);
    }

    /**
     * A chip whose label is never cut: measured too narrow for icon, label and padding, it drops the label and
     * keeps the icon (and its description), like the chip of the plain mode.
     */
    private static final class FitChip extends TextView {
        private String label = "";
        private int gap;
        private int padFull;
        private int padIcon;
        private int padV;

        FitChip(Context context) {
            super(context);
        }

        void setLabel(String label, int gap, int padFull, int padIcon, int padV) {
            this.label = label;
            this.gap = gap;
            this.padFull = padFull;
            this.padIcon = padIcon;
            this.padV = padV;
            apply(!label.isEmpty());
            requestLayout();
        }

        private void apply(boolean showLabel) {
            String text = showLabel ? label : "";
            if (!text.contentEquals(getText())) setText(text);
            int h = showLabel ? padFull : padIcon;
            if (getPaddingLeft() != h || getPaddingTop() != padV) setPadding(h, padV, h, padV);
            setCompoundDrawablePadding(showLabel ? gap : 0);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            if (!label.isEmpty()) {
                Drawable[] d = getCompoundDrawablesRelative();
                int icon = d[0] != null ? d[0].getBounds().width() : 0;
                int need = icon + gap + (int) Math.ceil(getPaint().measureText(label)) + 2 * padFull;
                int avail = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED
                    ? Integer.MAX_VALUE : MeasureSpec.getSize(widthSpec);
                apply(need <= avail && need <= getMaxWidth());
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }

    /** A 48dp (40dp compact) icon button with a round ripple. */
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
        int pad = dp(compact ? 8 : 12);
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
