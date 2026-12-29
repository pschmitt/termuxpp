package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.util.TypedValue;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.Spanned;
import android.text.TextUtils;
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
import com.termux.app.HostLooks;
import com.termux.app.terminal.TmuxAgentStateIcon;
import com.termux.app.terminal.TmuxProgramIcon;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * The Chat View header, built in code and laid out like the one of tmux-harness's web UI on a phone: one quiet row
 * on the chat background with a hairline under it. The conversations button (with how many other agents need you),
 * the agent's logo in its colour with the state as a badge, the conversation's name and under it the computer
 * and the window ({@link ChatHeaderMeta}), the one button for panels and background tasks
 * ({@link ChatBackgroundButton}) and the button to the terminal. Tapping the logo or the text opens the
 * conversation sheet; the model, the permission mode and the usage are in it.
 */
final class ChatHeader {

    interface Listener {
        void onMenu();
        /** The avatar or the text was tapped: open the conversation sheet. */
        void onDetails();
        void onTerminal();
        /** The panels and background tasks button. */
        default void onBackground() { }
    }

    private final Context context;
    private final int fg;
    private final int muted;
    private final int shelf;
    private final int surface;
    private final boolean dark;
    private final int warn;
    private final int good;
    private final int bad;

    private final LinearLayout root;
    private final FrameLayout menuBox;
    private final ImageButton menuBtn;
    private final TextView asking;
    private final View detailsArea;
    private final ImageView avatar;
    private final TextView title;
    private final ChatStateIcon stateIcon;
    /** The round spot under the state icon, cut out of the logo. */
    private final FrameLayout badge;
    private final TextView stateWord;
    private final ChatHeaderMeta meta;
    private final ChatBackgroundButton background;
    private final ImageButton terminalBtn;

    @Nullable private String host;
    /** The {@link HostLooks#version} on the line. */
    private int looks;
    @Nullable private String place;
    @Nullable private String model;
    @Nullable private String effort;
    @Nullable private String paceText;
    @Nullable private ChatUsagePace.Level paceLevel;
    @Nullable private String status;
    /** An open panel's line in place of the meta line (the panel hangs from the header). */
    @Nullable private Spanned panelLine;
    @Nullable private View panelAction;
    @Nullable private ChatPanels.Pull pull;
    private final LinearLayout topBar;
    private boolean compacting;
    private int askingCount;
    @NonNull private List<ChatModels.Panel> panels = Collections.emptyList();
    @NonNull private List<ChatModels.Task> tasks = Collections.emptyList();
    /** Takes the button away a while after the last task ended. */
    private final Runnable expire = this::showBackground;

    ChatHeader(@NonNull Context context, int surface, int accent, @NonNull Listener listener) {
        this.context = context;
        this.surface = surface;
        this.dark = ColorUtils.calculateLuminance(surface) < 0.5;
        this.fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        this.muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        this.shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        this.warn = ChatStateColors.working(context);
        this.good = ContextCompat.getColor(context, R.color.ui_service_running);
        this.bad = ContextCompat.getColor(context, R.color.ui_danger);

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(surface);

        topBar = new LinearLayout(context) {
            @Override public boolean onInterceptTouchEvent(android.view.MotionEvent e) {
                return pull != null && pull.onIntercept(e);
            }

            @android.annotation.SuppressLint("ClickableViewAccessibility")
            @Override public boolean onTouchEvent(android.view.MotionEvent e) {
                return pull != null && pull.onTouch(e) || super.onTouchEvent(e);
            }
        };
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setClipChildren(false);
        topBar.setPadding(dp(4), 0, dp(4), 0);

        menuBox = new FrameLayout(context);
        menuBtn = iconButton(R.drawable.ui_ic_menu, "Conversations");
        menuBtn.setOnClickListener(v -> listener.onMenu());
        menuBox.addView(menuBtn, new FrameLayout.LayoutParams(dp(48), dp(48)));
        asking = new TextView(context);
        asking.setTextColor(surface);
        asking.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
        asking.setTypeface(Typeface.DEFAULT_BOLD);
        asking.setGravity(Gravity.CENTER);
        asking.setIncludeFontPadding(false);
        asking.setMinWidth(dp(17));
        asking.setPadding(dp(4), 0, dp(4), 0);
        GradientDrawable askingBg = new GradientDrawable();
        askingBg.setCornerRadius(dp(9));
        askingBg.setColor(bad);
        asking.setBackground(askingBg);
        asking.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        asking.setVisibility(View.GONE);
        FrameLayout.LayoutParams askingLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(17), Gravity.TOP | Gravity.END);
        askingLp.topMargin = dp(6);
        askingLp.setMarginEnd(dp(3));
        menuBox.addView(asking, askingLp);
        topBar.addView(menuBox, new LinearLayout.LayoutParams(dp(48), dp(48)));

        // Logo and text are one tap target
        LinearLayout area = new LinearLayout(context);
        area.setGravity(Gravity.CENTER_VERTICAL);
        area.setPadding(dp(2), dp(4), dp(4), dp(4));
        area.setMinimumHeight(dp(48));
        area.setClickable(true);
        area.setFocusable(true);
        area.setOnClickListener(v -> listener.onDetails());
        area.setBackground(roundedRipple(12));
        detailsArea = area;

        avatar = new ImageView(context);
        avatar.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int inset = dp(7);
        avatar.setPadding(inset, inset, inset, inset);
        // The badge stands out of the logo's lower right corner by 4dp
        FrameLayout mark = new FrameLayout(context);
        mark.addView(avatar, new FrameLayout.LayoutParams(dp(32), dp(32), Gravity.START | Gravity.CENTER_VERTICAL));
        stateIcon = new ChatStateIcon(context);
        badge = new FrameLayout(context);
        GradientDrawable spot = new GradientDrawable();
        spot.setShape(GradientDrawable.OVAL);
        spot.setColor(surface);
        badge.setBackground(spot);
        badge.setVisibility(View.GONE);
        badge.addView(stateIcon, new FrameLayout.LayoutParams(dp(13), dp(13), Gravity.CENTER));
        mark.addView(badge, new FrameLayout.LayoutParams(dp(17), dp(17), Gravity.END | Gravity.BOTTOM));
        area.addView(mark, new LinearLayout.LayoutParams(dp(36), dp(40)));

        LinearLayout col = new LinearLayout(context);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);

        title = new TextView(context);
        title.setText("Chat View");
        title.setTextColor(fg);
        title.setTextSize(16f);
        title.setTypeface(semibold());
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        stateWord = new TextView(context);
        stateWord.setText("Compacting");
        stateWord.setTextColor(warn);
        stateWord.setTextSize(13f);
        stateWord.setTypeface(semibold());
        stateWord.setSingleLine();
        stateWord.setVisibility(View.GONE);
        // "Compacting" stands right after the name, which gives way to it
        LinearLayout name = new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
                    int taken = 0;
                    if (stateWord.getVisibility() != GONE) {
                        int free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                        stateWord.measure(free, free);
                        taken = stateWord.getMeasuredWidth()
                            + ((LayoutParams) stateWord.getLayoutParams()).getMarginStart();
                    }
                    int max = Math.max(0, MeasureSpec.getSize(widthSpec) - taken);
                    if (title.getMaxWidth() != max) title.setMaxWidth(max);
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        name.setGravity(Gravity.CENTER_VERTICAL);
        name.addView(title, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams wordLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wordLp.setMarginStart(dp(6));
        name.addView(stateWord, wordLp);
        col.addView(name, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        meta = new ChatHeaderMeta(context, muted);
        meta.setVisibility(View.GONE);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = dp(1);
        col.addView(meta, metaLp);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        colLp.setMarginStart(dp(6));
        area.addView(col, colLp);
        area.setContentDescription("Conversation details");
        topBar.addView(area, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        background = new ChatBackgroundButton(context);
        background.setOnClickListener(v -> listener.onBackground());
        LinearLayout.LayoutParams backgroundLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(48));
        backgroundLp.setMarginStart(dp(2));
        topBar.addView(background, backgroundLp);

        // The way to the terminal, the other view of the same window: what leaving the Chat View does
        terminalBtn = iconButton(R.drawable.ui_ic_terminal, "Show terminal");
        terminalBtn.setImageTintList(ColorStateList.valueOf(accent));
        GradientDrawable well = new GradientDrawable();
        well.setCornerRadius(dp(12));
        well.setColor(ColorUtils.blendARGB(surface, dark ? Color.BLACK : fg, dark ? 0.3f : 0.04f));
        well.setStroke(Math.max(1, dp(1)), ColorUtils.blendARGB(surface, fg, 0.14f));
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(12));
        mask.setColor(Color.BLACK);
        terminalBtn.setBackground(new InsetDrawable(new RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 60)), well, mask), dp(5)));
        terminalBtn.setPadding(dp(13), dp(13), dp(13), dp(13));
        terminalBtn.setOnClickListener(v -> listener.onTerminal());
        LinearLayout.LayoutParams terminalLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        terminalLp.setMarginStart(dp(2));
        topBar.addView(terminalBtn, terminalLp);
        root.addView(topBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        View divider = new View(context);
        divider.setBackgroundColor(ColorUtils.setAlphaComponent(muted, 56));
        root.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
    }

    @NonNull
    View view() {
        return root;
    }

    void setMenuVisible(boolean visible) {
        menuBox.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    /** How many other conversations wait for the user: a badge on the conversations button. */
    void setAsking(int count) {
        if (count == askingCount) return;
        askingCount = count;
        asking.setText(String.valueOf(count));
        asking.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
        menuBtn.setContentDescription(count > 0
            ? "Conversations: " + count + (count == 1 ? " needs you" : " need you") : "Conversations");
    }

    /** The agent compacts the conversation: the state says so in words. */
    void setCompacting(boolean on) {
        if (on == compacting) return;
        compacting = on;
        stateWord.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    /** The panels and background tasks of the conversation: the button for them. */
    void setBackground(@NonNull List<ChatModels.Panel> nextPanels, @NonNull List<ChatModels.Task> nextTasks) {
        panels = nextPanels;
        tasks = nextTasks;
        showBackground();
    }

    private void showBackground() {
        long now = System.currentTimeMillis();
        ChatBackground.Summary summary = ChatBackground.summary(panels, tasks, now);
        background.removeCallbacks(expire);
        // With a panel's buttons in the header, the way to the list is the back button among them
        if (panelAction != null) {
            background.setVisibility(View.GONE);
            return;
        }
        background.show(summary);
        if (summary.goesAt > now) background.postDelayed(expire, summary.goesAt - now);
    }

    @NonNull
    ChatBackgroundButton backgroundButton() {
        return background;
    }

    @NonNull
    ChatStateIcon stateIcon() {
        return stateIcon;
    }

    @NonNull
    ChatHeaderMeta meta() {
        return meta;
    }

    /** A connection or error line in place of the meta line; null or empty brings the meta line back. */
    void setStatus(@Nullable String text) {
        String next = text != null && !text.isEmpty() ? text : null;
        if (Objects.equals(next, status)) return;
        status = next;
        refreshMessage();
    }

    /** The swipe down that brings out a panel which hangs from the header. */
    void setPull(@Nullable ChatPanels.Pull pull) {
        this.pull = pull;
    }

    /** The panel under the header: its line and its buttons (left of the terminal's); null for none. */
    void setPanel(@Nullable Spanned line, @Nullable View action) {
        if (line == null && action == null && panelLine == null && panelAction == null) return;
        if (action != panelAction) {
            if (panelAction != null) topBar.removeView(panelAction);
            panelAction = action;
            if (action != null) {
                topBar.addView(action, topBar.indexOfChild(terminalBtn),
                    new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
            }
            showBackground();
        }
        panelLine = line;
        refreshMessage();
    }

    private void refreshMessage() {
        meta.setMessage(status != null ? status : panelLine);
    }

    /** Fills the title, logo, state and second line from {@code session}. */
    void bind(@NonNull ChatModels.Session session, @Nullable String state) {
        String name = session.displayName();
        if (!name.contentEquals(title.getText())) title.setText(name);
        String nextHost = session.host != null && !session.host.isEmpty() ? session.host : null;
        String nextPlace = ChatBackground.windowPlace(session.tmuxSessionName, session.tmuxSession,
            session.windowIndex);
        if (!Objects.equals(nextHost, host) || !Objects.equals(nextPlace, place) || looks != HostLooks.version()) {
            looks = HostLooks.version();
            host = nextHost;
            place = nextPlace;
            meta.setPlace(host, place);
        }

        TmuxProgramIcon icon = TmuxProgramIcon.forCommand(session.agent);
        int tint;
        if (icon != null) {
            avatar.setImageResource(icon.drawable);
            tint = session.agentColor() != null ? session.agentColor() : TmuxProgramIcon.tint(icon, fg, shelf);
        } else {
            avatar.setImageResource(R.drawable.ui_ic_chat);
            tint = muted;
        }
        // The logo in the agent's colour, a little towards the text, on a tint of it
        avatar.setImageTintList(ColorStateList.valueOf(ColorUtils.blendARGB(tint, fg, 0.3f)));
        GradientDrawable mark = new GradientDrawable();
        mark.setCornerRadius(dp(10));
        mark.setColor(ColorUtils.blendARGB(surface, tint, dark ? 0.24f : 0.18f));
        avatar.setBackground(mark);

        TmuxAgentStateIcon known = TmuxAgentStateIcon.forState(state);
        // Nothing to say of an idle agent
        boolean shown = known != null && !"idle".equals(state);
        badge.setVisibility(shown ? View.VISIBLE : View.GONE);
        stateIcon.setState(shown ? state : null);
        detailsArea.setContentDescription(known != null ? name + ", " + context.getString(known.label) : name);
        bindActivity(session);
    }

    /** Updates the model of the second line of {@code session}. */
    void bindActivity(@NonNull ChatModels.Session session) {
        String next = session.model != null && !session.model.isEmpty() ? modelLabel(session.model, session.effort) : null;
        String nextEffort = session.effort != null && !session.effort.isEmpty() ? effortLabel(session.effort) : null;
        boolean changed = !Objects.equals(next, model) || !Objects.equals(nextEffort, effort);
        model = next;
        effort = nextEffort;
        if (changed) refreshExtras();
    }

    /** A model id as it reads: see {@link #modelLabel(String, String)}. */
    @NonNull
    static String modelLabel(@NonNull String raw) {
        return modelLabel(raw, null);
    }

    /**
     * A model id as people say it, as tmux-harness's web UI writes it ({@code modelName}): without the provider,
     * the {@code #variant}, the date and, when the id ends with the session's {@code effort}, without that;
     * {@code claude-opus-5-6[1m]} is {@code Opus 5.6 (1M)}, {@code gpt-6.3-astra} is {@code GPT-6.3 Astra},
     * {@code qwen3.8-27b} is {@code Qwen3.8 27B}.
     */
    @NonNull
    static String modelLabel(@NonNull String raw, @Nullable String effort) {
        String id = raw.trim();
        id = id.substring(id.lastIndexOf('/') + 1);
        int hash = id.indexOf('#');
        if (hash >= 0) id = id.substring(0, hash);
        id = id.replaceFirst("^claude-", "").replaceFirst("-\\d{8}(?=$|\\[)", "");
        if (effort != null && !effort.isEmpty() && id.endsWith("-" + effort)) {
            id = id.substring(0, id.length() - effort.length() - 1);
        }
        // A version written with dashes: 5-6 is 5.6
        id = id.replaceAll("(?<=(?:^|-)\\d{1,2})-(?=\\d{1,2}(?:$|[-\\[]))", ".");
        java.util.regex.Matcher size = java.util.regex.Pattern.compile("\\[(\\w+)\\]$").matcher(id);
        if (size.find()) id = id.substring(0, size.start()) + "-(" + size.group(1).toUpperCase(Locale.ROOT) + ")";
        StringBuilder out = new StringBuilder();
        for (String word : id.split("-")) {
            if (word.isEmpty()) continue;
            if (out.length() > 0) out.append(' ');
            out.append(word.matches("gpt|glm|\\d+[bm]") ? word.toUpperCase(Locale.ROOT) : capital(word));
        }
        if (out.length() == 0) return raw.trim();
        return out.toString().replaceFirst("^GPT (?=\\d)", "GPT-");
    }

    /** A reasoning effort as it reads: {@code Medium}, {@code Extra high}. */
    @NonNull
    static String effortLabel(@NonNull String effort) {
        return effort.equalsIgnoreCase("xhigh") ? "Extra high" : capital(effort);
    }

    @NonNull
    private static String capital(@NonNull String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** The usage pace of the conversation's agent, as {@code +12% pace}; null leaves it out. */
    void setPace(@Nullable Double pace) {
        // Called with every header update: the line is rebuilt only when what it shows changed
        String text = pace == null ? null : ChatUsagePace.format(pace) + " pace";
        ChatUsagePace.Level level = pace == null ? null : ChatUsagePace.level(pace);
        if (Objects.equals(text, paceText) && level == paceLevel) return;
        paceText = text;
        paceLevel = level;
        refreshExtras();
    }

    private boolean showsModel = true;

    /** Whether the second line has the model and the effort: not when the composer has them. */
    void setShowsModel(boolean shows) {
        if (shows == showsModel) return;
        showsModel = shows;
        refreshExtras();
    }

    private void refreshExtras() {
        int color = paceLevel == ChatUsagePace.Level.BAD ? bad : paceLevel == ChatUsagePace.Level.WARN ? warn : good;
        meta.setExtras(showsModel ? model : null, showsModel ? effort : null, paceText, color);
    }

    @NonNull
    private static Typeface semibold() {
        return Build.VERSION.SDK_INT >= 28 ? Typeface.create(Typeface.DEFAULT, 600, false)
            : Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    /** A 48dp icon button with a round ripple. */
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
        int pad = dp(12);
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
