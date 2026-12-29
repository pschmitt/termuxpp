package com.termux.app.chat;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;
import androidx.core.widget.NestedScrollView;

import com.termux.R;
import com.termux.app.HostLooks;
import com.termux.app.PanelLook;
import com.termux.app.terminal.TmuxProgramIcon;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The content of the new conversation sheet, in the look of the sidebars: a switch between a conversation and a
 * terminal, the host, a way to the recorded conversations ({@link ChatResumePane}), the agent and its model
 * (conversations only), the folder, and one button. Choosing a folder or a recorded conversation takes over the sheet.
 */
@SuppressLint("ViewConstructor")
final class ChatNewSessionView extends LinearLayout {
    private static final long AGENTS_RETRY_MS = 3000;
    private static final long FILTER_DELAY_MS = 200;

    private final PanelLook look;
    private final int good;
    private final int warn;

    private final List<ChatNewSessionSheet.HostOption> hosts;
    private final ChatNewSessionSheet.ClientResolver clients;
    @Nullable private final ChatNewSessionSheet.HostConnector connector;
    @Nullable private final String agentsJson;
    @Nullable private final String defaultAgent;
    private final ChatNewSessionSheet.Listener listener;
    private final Runnable dismiss;

    private boolean terminal;
    /** The recorded conversations took over the sheet. */
    private boolean resuming;
    /** Terminal only: a session on this phone instead of the host. */
    private boolean thisPhone;
    private ChatNewSessionSheet.HostOption host;
    @Nullable private ChatClient client;
    /** Hosts (lower case) whose connection is being opened. */
    private final Set<String> connecting = new HashSet<>();
    /** The button was tapped before the host was connected. */
    private boolean startPending;
    private boolean closed;

    private List<ChatNewSessionSheet.AgentOption> agents;
    private ChatNewSessionSheet.AgentOption agent;
    private boolean agentTapped;
    private boolean showingHostAgents;
    private final HostAgentsMemory hostAgents = new HostAgentsMemory();
    /** The usage of the host's agents; null until its daemon answered. */
    @Nullable private Map<String, ChatClient.AgentUsage> usage;
    private int usageRequest;
    /** The model picked for the agent; null is its default. */
    @Nullable private String model;

    private String folder;
    private final List<String> recent;
    /** What the folder chooser shows; the chosen folder changes only with its button. */
    private String browsing;
    private int dirRequest;

    private final LinearLayout main;
    private final NestedScrollView mainScroll;
    private final FrameLayout conversationSide;
    private final FrameLayout terminalSide;
    private final TextView conversationLabel;
    private final TextView terminalLabel;
    private final View resumeRow;
    private final ChatResumePane resume;
    private final LinearLayout resumePage;
    private final TextView resumeHost;
    private final TextView hostLabel;
    private final LinearLayout hostRow;
    private final View hostScroll;
    private final View agentLabel;
    private final LinearLayout agentRows;
    /** The saved resets of the chosen agent's account. */
    private final ChatResetSheet.Line resetLine;
    private final Map<String, AgentRow> rows = new HashMap<>();
    private final View modelLabel;
    private final LinearLayout modelRow;
    private final View modelScroll;
    private final View folderLabel;
    private final View folderRow;
    private final TextView folderName;
    private final TextView folderPath;
    private final LinearLayout recentRow;
    private final View recentScroll;

    private final LinearLayout chooser;
    private final EditText filter;
    private final TextView browsingPath;
    /** To the folder above; it stays while the list scrolls. */
    private final LinearLayout folderUp;
    private final NestedScrollView folderScroll;
    private final LinearLayout folders;
    private final Runnable listFolders = this::listFolders;

    private final TextView button;

    ChatNewSessionView(@NonNull Context context, @NonNull List<ChatNewSessionSheet.HostOption> hosts,
                       @Nullable String activeHost, @Nullable ChatClient initialClient,
                       @NonNull ChatNewSessionSheet.ClientResolver clients,
                       @Nullable ChatNewSessionSheet.HostConnector connector, @Nullable String agentsJson,
                       @Nullable String defaultAgent, @Nullable String defaultFolder,
                       @NonNull List<ChatModels.Session> sessions, @Nullable Integer customAccent,
                       @NonNull ChatNewSessionSheet.Listener listener, @NonNull Runnable dismiss) {
        super(context);
        this.hosts = hosts;
        this.clients = clients;
        this.connector = connector;
        this.agentsJson = agentsJson;
        this.defaultAgent = defaultAgent == null || defaultAgent.isEmpty() ? null : defaultAgent;
        this.listener = listener;
        this.dismiss = dismiss;
        look = new PanelLook(context, customAccent);
        good = ContextCompat.getColor(context, R.color.ui_service_running);
        warn = ContextCompat.getColor(context, R.color.ui_active);

        host = hosts.isEmpty() ? new ChatNewSessionSheet.HostOption(
            activeHost == null || activeHost.isEmpty() ? "local" : activeHost, null, initialClient != null) : hosts.get(0);
        for (ChatNewSessionSheet.HostOption h : hosts) if (h.name.equalsIgnoreCase(activeHost)) {
            host = h;
            break;
        }
        client = host.endpointUrl != null ? clients.resolve(host.endpointUrl) : hosts.isEmpty() ? initialClient : null;
        agents = ChatNewSessionSheet.resolveAgents(agentsJson);
        if (agents.isEmpty()) agents.add(new ChatNewSessionSheet.AgentOption("claude", "Claude", "claude", "claude",
            "claude", 0xFFF5A582, null));
        agent = pickAgent(this.defaultAgent);
        folder = defaultFolder == null || defaultFolder.isEmpty() ? "~" : defaultFolder;
        browsing = folder;
        Set<String> dirs = new LinkedHashSet<>();
        dirs.add(folder);
        for (ChatModels.Session s : sessions) if (!s.cwd.isEmpty()) dirs.add(s.cwd);
        dirs.add("~");
        recent = new ArrayList<>(dirs);

        setOrientation(VERTICAL);
        float r = look.dp(28);
        setBackground(PanelLook.shape(look.panel, new float[] {r, r, r, r, 0, 0, 0, 0}));
        setPadding(look.dp(10), look.dp(10), look.dp(10), look.dp(22));

        View handle = new View(context);
        handle.setBackground(PanelLook.shape(androidx.core.graphics.ColorUtils.blendARGB(look.panel, look.fg, 0.28f),
            look.dp(2)));
        LayoutParams handleParams = new LayoutParams(look.dp(36), look.dp(4));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        handleParams.bottomMargin = look.dp(14);
        addView(handle, handleParams);

        // ---- What to start
        main = look.column();
        LinearLayout sides = new LinearLayout(context);
        sides.setBackground(PanelLook.shape(look.raised, look.dp(22)));
        conversationLabel = look.segment(R.drawable.ui_ic_chat, string(R.string.ui_new_conversation));
        terminalLabel = look.segment(R.drawable.ui_ic_terminal, string(R.string.ui_sidebar_terminal));
        conversationSide = side(sides, conversationLabel, false);
        terminalSide = side(sides, terminalLabel, true);
        main.addView(sides, inset(LayoutParams.MATCH_PARENT, look.dp(44)));

        hostLabel = label(R.string.ui_new_host);
        main.addView(hostLabel);
        hostRow = new LinearLayout(context);
        hostScroll = chipScroll(hostRow);
        main.addView(hostScroll);

        ImageView resumeIcon = look.icon(20);
        resumeIcon.setImageResource(R.drawable.ui_ic_history);
        resumeIcon.setImageTintList(ColorStateList.valueOf(look.accent));
        TextView resumeText = look.text(16, look.fg, false);
        resumeText.setText(R.string.ui_resume);
        ImageView resumeArrow = look.icon(18);
        resumeArrow.setImageResource(R.drawable.ui_ic_chevron_end);
        resumeArrow.setImageTintList(ColorStateList.valueOf(look.dim));
        LinearLayout resumeButton = row(resumeIcon, resumeText, resumeArrow);
        resumeButton.setBackground(look.pressable(look.raised, look.dp(16)));
        resumeButton.setContentDescription(string(R.string.ui_resume));
        resumeButton.setOnClickListener(v -> openRecorded());
        resumeRow = resumeButton;
        LayoutParams resumeParams = new LayoutParams(LayoutParams.MATCH_PARENT, look.dp(48));
        resumeParams.topMargin = look.dp(14);
        main.addView(resumeRow, resumeParams);

        agentLabel = label(R.string.ui_new_agent);
        main.addView(agentLabel);
        agentRows = look.column();
        main.addView(agentRows);
        resetLine = new ChatResetSheet.Line(context, look.accent);
        resetLine.view.setPadding(look.dp(14), 0, look.dp(4), 0);
        main.addView(resetLine.view);
        modelLabel = label(R.string.ui_new_model);
        main.addView(modelLabel);
        modelRow = new LinearLayout(context);
        modelScroll = chipScroll(modelRow);
        main.addView(modelScroll);

        folderLabel = label(R.string.ui_new_folder);
        main.addView(folderLabel);
        folderName = look.text(16, look.fg, false);
        folderPath = look.text(13, look.dim, false);
        TextView change = look.text(14, look.accent, true);
        change.setText(R.string.ui_new_change);
        ImageView folderIcon = look.icon(20);
        folderIcon.setImageResource(R.drawable.ui_ic_program_files);
        folderIcon.setImageTintList(ColorStateList.valueOf(look.accent));
        LinearLayout row = row(folderIcon, twoLines(folderName, folderPath), change);
        row.setBackground(look.pressable(look.raised, look.dp(16)));
        row.setOnClickListener(v -> openFolders());
        folderRow = row;
        main.addView(folderRow, new LayoutParams(LayoutParams.MATCH_PARENT, look.dp(56)));
        recentRow = new LinearLayout(context);
        recentScroll = chipScroll(recentRow);
        recentScroll.setPadding(0, look.dp(8), 0, 0);
        main.addView(recentScroll);

        resume = new ChatResumePane(context, look, recent, new ChatResumePane.Host() {
            @Override
            public void onPreviewChanged() {
                hideKeyboard();
                resume().preview.setVisibility(resume().previewOpen() ? VISIBLE : GONE);
                resumePage().setVisibility(resume().previewOpen() ? GONE : VISIBLE);
                bindButton();
            }

            @Override
            public void onOpened(@NonNull ChatModels.Session session) {
                if (closed) return;
                dismiss.run();
                listener.onResumed(host, session);
            }

            @Nullable
            @Override
            public String tmuxSession() {
                return listener.tmuxSession(host);
            }
        });
        mainScroll = new NestedScrollView(context);
        mainScroll.addView(main);
        addView(mainScroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));

        // ---- The folder chooser
        chooser = look.column();
        chooser.setVisibility(GONE);
        LinearLayout top = new LinearLayout(context);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView back = look.iconButton(R.drawable.ui_ic_arrow_back, string(R.string.ui_new_back), look.fg,
            Color.TRANSPARENT);
        back.setOnClickListener(v -> closeFolders());
        top.addView(back, new LayoutParams(look.dp(48), look.dp(48)));
        TextView title = look.text(18, look.fg, true);
        title.setText(R.string.ui_new_choose_folder);
        top.addView(title);
        chooser.addView(top);
        LinearLayout field = new LinearLayout(context);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setPadding(look.dp(16), 0, look.dp(16), 0);
        field.setBackground(PanelLook.shape(look.raised, look.dp(22)));
        ImageView search = look.icon(18);
        search.setImageResource(R.drawable.ui_ic_search);
        search.setImageTintList(ColorStateList.valueOf(look.dim));
        field.addView(search);
        filter = new EditText(context);
        filter.setHint(R.string.ui_new_filter);
        filter.setHintTextColor(look.dim);
        filter.setTextColor(look.fg);
        filter.setTextSize(15);
        filter.setBackground(null);
        filter.setSingleLine();
        filter.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        filter.setPadding(look.dp(10), 0, 0, 0);
        filter.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override
            public void afterTextChanged(Editable s) {
                if (!foldersOpen()) return;
                removeCallbacks(listFolders);
                postDelayed(listFolders, FILTER_DELAY_MS);
            }
        });
        field.addView(filter, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        chooser.addView(field, inset(LayoutParams.MATCH_PARENT, look.dp(44)));
        browsingPath = look.text(13, look.dim, true);
        browsingPath.setEllipsize(android.text.TextUtils.TruncateAt.START);
        browsingPath.setPadding(look.dp(14), look.dp(12), look.dp(14), look.dp(4));
        chooser.addView(browsingPath);
        folderUp = look.column();
        chooser.addView(folderUp);
        folders = look.column();
        showFolderUp(null);
        folderScroll = new NestedScrollView(context);
        folderScroll.addView(folders);
        chooser.addView(folderScroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        addView(chooser, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));

        // ---- The recorded conversations
        resumePage = look.column();
        resumePage.setVisibility(GONE);
        LinearLayout resumeTop = new LinearLayout(context);
        resumeTop.setGravity(Gravity.CENTER_VERTICAL);
        ImageView resumeBack = look.iconButton(R.drawable.ui_ic_arrow_back, string(R.string.ui_new_back), look.fg,
            Color.TRANSPARENT);
        resumeBack.setOnClickListener(v -> closeRecorded());
        resumeTop.addView(resumeBack, new LayoutParams(look.dp(48), look.dp(48)));
        TextView resumeTitle = look.text(18, look.fg, true);
        resumeTitle.setText(R.string.ui_resume);
        resumeHost = look.text(13, look.dim, false);
        resumeTop.addView(twoLines(resumeTitle, resumeHost));
        resumePage.addView(resumeTop);
        // The sheet keeps its height while the conversations load
        resume.list.setMinimumHeight(look.dp(ChatResumePane.MIN_HEIGHT_DP));
        NestedScrollView resumeScroll = new NestedScrollView(context);
        resumeScroll.addView(resume.list);
        resumeScroll.setOnScrollChangeListener((NestedScrollView.OnScrollChangeListener) (v, x, y, oldX, oldY) -> {
            if (y + v.getHeight() > resume.list.getHeight() - look.dp(300)) resume.loadMore();
        });
        resumePage.addView(resumeScroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        addView(resumePage, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        addView(resume.preview, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));

        button = look.text(16, look.onAccent, true);
        button.setGravity(Gravity.CENTER);
        button.setPadding(look.dp(16), 0, look.dp(16), 0);
        button.setBackground(look.pressable(look.accent, look.dp(26)));
        button.setOnClickListener(v -> {
            if (resuming) resume.open();
            else if (foldersOpen()) useFolder();
            else start();
        });
        LayoutParams buttonParams = inset(LayoutParams.MATCH_PARENT, look.dp(52));
        buttonParams.topMargin = look.dp(14);
        addView(button, buttonParams);

        buildAgents();
        bindMode();
        bindFolder();
        connect();
        loadAgents();
        loadUsage();
    }

    /** The sheet is gone: answers that are still on their way are dropped. */
    void close() {
        closed = true;
        removeCallbacks(listFolders);
        resume.close();
    }

    // For the pane's callbacks, which are written before the fields are set
    private ChatResumePane resume() {
        return resume;
    }

    private View resumePage() {
        return resumePage;
    }

    // ---- What is shown

    private void setTerminal(boolean on) {
        if (terminal == on) return;
        terminal = on;
        startPending = false;
        bindMode();
        if (!on) connect();
    }

    private void openRecorded() {
        resuming = true;
        startPending = false;
        connect();
        mainScroll.setVisibility(GONE);
        resumePage.setVisibility(VISIBLE);
        resumeHost.setText(host.name);
        bindButton();
        listRecorded();
    }

    private void closeRecorded() {
        resuming = false;
        hideKeyboard();
        resumePage.setVisibility(GONE);
        mainScroll.setVisibility(VISIBLE);
        bindButton();
    }

    private void listRecorded() {
        resume.setAgents(agents);
        resume.show(client, getContext().getString(connecting.contains(key(host)) ? R.string.ui_new_connecting
            : R.string.ui_new_not_connected, host.name));
    }

    private boolean onPhone() {
        return terminal && thisPhone;
    }

    private void bindMode() {
        bindSide(conversationSide, conversationLabel, !terminal);
        bindSide(terminalSide, terminalLabel, terminal);
        hostLabel.setText(terminal ? R.string.ui_new_where : R.string.ui_new_host);
        PanelLook.show(resumeRow, !terminal);
        PanelLook.show(agentLabel, !terminal);
        PanelLook.show(agentRows, !terminal);
        bindResets();
        bindModels();
        bindHosts();
        bindButton();
    }

    private void bindSide(@NonNull FrameLayout side, @NonNull TextView label, boolean on) {
        look.bindSegment(label, on);
        label.setBackground(null);
        side.setSelected(on);
        side.setBackground(look.choice(on, Color.TRANSPARENT, look.dp(22)));
    }

    private void bindHosts() {
        hostRow.removeAllViews();
        boolean only = hosts.isEmpty() || hosts.size() == 1 && hosts.get(0).name.equals("local");
        if (!only || terminal) for (ChatNewSessionSheet.HostOption h : hosts) {
            boolean busy = connecting.contains(key(h));
            int dot = h.connected ? good : busy ? warn : look.dim;
            chip(hostRow, h.name, !onPhone() && h.name.equalsIgnoreCase(host.name), dot, h.name, () -> selectHost(h));
        }
        if (terminal) chip(hostRow, string(R.string.ui_new_this_phone), onPhone() || hosts.isEmpty(), null, null, () -> {
            thisPhone = true;
            startPending = false;
            bindHosts();
            bindButton();
        });
        PanelLook.show(hostLabel, hostRow.getChildCount() > 0);
        PanelLook.show(hostScroll, hostRow.getChildCount() > 0);
        // A terminal on the phone starts in the configured directory
        PanelLook.show(folderLabel, !onPhone());
        PanelLook.show(folderRow, !onPhone());
        PanelLook.show(recentScroll, !onPhone() && recent.size() > 1);
    }

    private void bindButton() {
        String text;
        // The list has none: tapping a conversation shows it first
        PanelLook.show(button, !resuming || resume.buttonText() != null);
        if (resuming) text = resume.buttonText();
        else if (foldersOpen()) text = getContext().getString(R.string.ui_new_use_folder, shortHome(browsing));
        else if (startPending) text = getContext().getString(R.string.ui_new_connecting, host.name);
        else text = string(terminal ? R.string.ui_new_open_terminal : R.string.ui_new_start);
        PanelLook.setText(button, text);
    }

    private void bindFolder() {
        folderName.setText(shortName(folder));
        folderPath.setText(shortHome(folder));
        folderRow.setContentDescription(string(R.string.ui_new_folder) + ", " + shortHome(folder));
        recentRow.removeAllViews();
        for (String dir : recent) chip(recentRow, shortName(dir), dir.equals(folder), null, null, () -> {
            folder = dir;
            bindFolder();
        });
    }

    private void bindModels() {
        List<ChatModels.ModelOption> models = agent.models;
        boolean known = false;
        for (ChatModels.ModelOption m : models) known |= m.id.equals(model);
        if (!known) model = null;
        boolean shown = !terminal && !models.isEmpty();
        PanelLook.show(modelLabel, shown);
        PanelLook.show(modelScroll, shown);
        modelRow.removeAllViews();
        if (!shown) return;
        String standard = agent.defaultModelName();
        chip(modelRow, string(R.string.ui_new_default_model) + (standard == null ? "" : " (" + standard + ")"), model == null, null, null, () -> selectModel(null));
        for (ChatModels.ModelOption m : models)
            chip(modelRow, m.label.isEmpty() ? m.id : m.label, m.id.equals(model), null, null, () -> selectModel(m.id));
    }

    private void selectModel(@Nullable String id) {
        model = id;
        bindModels();
    }

    // ---- Agents

    /** One agent: icon, name, one line, and a meter when its usage is known. Every row has the same height. */
    private static final class AgentRow {
        LinearLayout view;
        TextView name;
        TextView line;
        FrameLayout meter;
        View fill;
    }

    @NonNull
    private ChatNewSessionSheet.AgentOption pickAgent(@Nullable String wanted) {
        for (ChatNewSessionSheet.AgentOption a : agents) if (a.id.equals(wanted)) return a;
        for (ChatNewSessionSheet.AgentOption a : agents) if (a.kind.equals(wanted)) return a;
        return agents.get(0);
    }

    private void buildAgents() {
        agentRows.removeAllViews();
        rows.clear();
        for (ChatNewSessionSheet.AgentOption a : agents) {
            AgentRow r = new AgentRow();
            ImageView icon = look.icon(20);
            TmuxProgramIcon program = TmuxProgramIcon.forCommand(a.icon);
            icon.setImageResource(program.drawable);
            icon.setImageTintList(ColorStateList.valueOf(a.color != null ? a.color
                : program.color != TmuxProgramIcon.TEXT_COLOR ? program.color : look.fg));
            r.name = look.text(16, look.fg, false);
            r.name.setText(a.label);
            r.line = look.text(13, look.dim, false);
            r.meter = new FrameLayout(getContext());
            r.meter.setBackground(PanelLook.shape(androidx.core.graphics.ColorUtils.blendARGB(look.panel, look.fg, 0.16f),
                look.dp(3)));
            r.fill = new View(getContext());
            r.meter.addView(r.fill, new FrameLayout.LayoutParams(0, LayoutParams.MATCH_PARENT));
            r.meter.setLayoutParams(new LayoutParams(look.dp(44), look.dp(5)));
            r.view = row(icon, twoLines(r.name, r.line), r.meter);
            r.view.setOnClickListener(v -> {
                agentTapped = true;
                agent = a;
                bindAgents();
                bindModels();
            });
            rows.put(a.id, r);
            agentRows.addView(r.view, new LayoutParams(LayoutParams.MATCH_PARENT, look.dp(54)));
        }
        bindAgents();
    }

    private void bindAgents() {
        for (ChatNewSessionSheet.AgentOption a : agents) {
            AgentRow r = rows.get(a.id);
            if (r == null) continue;
            boolean on = a == agent;
            r.view.setSelected(on);
            r.view.setBackground(look.choice(on, Color.TRANSPARENT, look.dp(16)));
            r.name.setTextColor(on ? look.accent : look.fg);
            r.name.setTypeface(on ? PanelLook.medium() : android.graphics.Typeface.SANS_SERIF);
            r.line.setTextColor(on ? look.muted : look.dim);
            ChatClient.AgentUsage u = usage == null ? null : usage.get(a.id);
            int percent = percentOf(u);
            PanelLook.setText(r.line, lineOf(a, u));
            // Invisible, not gone: the lines of all rows end at the same place
            r.meter.setVisibility(percent < 0 ? INVISIBLE : VISIBLE);
            if (percent >= 0) {
                r.fill.setBackground(PanelLook.shape(percent >= 85 ? look.danger : percent >= 60 ? warn : good, look.dp(3)));
                r.fill.getLayoutParams().width = Math.max(look.dp(3), look.dp(44) * Math.min(100, percent) / 100);
                r.fill.requestLayout();
            }
            r.view.setContentDescription(a.label + ", " + r.line.getText());
        }
        bindResets();
    }

    private void bindResets() {
        ChatClient.AgentUsage u = usage == null || agent == null ? null : usage.get(agent.id);
        String url = host.endpointUrl;
        if (terminal || url == null) {
            PanelLook.show(resetLine.view, false);
            return;
        }
        ChatResetUse.Account account = new ChatResetUse.Account(host.name, url, agent.id, agent.label);
        resetLine.bind(u == null ? null : u.resets, account,
            () -> ChatResetSheet.show(getContext(), look.accent, account, u, false, () -> {
                if (!closed) loadUsage();
            }));
    }

    /** The fuller one of the usage windows, or -1 when none is known. */
    static int percentOf(@Nullable ChatClient.AgentUsage usage) {
        if (usage == null) return -1;
        return Math.max(usage.primaryPercent == null ? -1 : usage.primaryPercent,
            usage.secondaryPercent == null ? -1 : usage.secondaryPercent);
    }

    /** The second line of an agent: its usage; without one the models it offers, so that no row stays empty. */
    @NonNull
    private String lineOf(@NonNull ChatNewSessionSheet.AgentOption a, @Nullable ChatClient.AgentUsage u) {
        if (percentOf(u) >= 0) {
            String text;
            if (u.primaryPercent != null && u.secondaryPercent != null)
                text = getContext().getString(R.string.ui_new_usage_both, u.primaryPercent, u.secondaryPercent);
            else if (u.primaryPercent != null)
                text = getContext().getString(R.string.ui_new_usage_short, u.primaryPercent);
            else text = getContext().getString(R.string.ui_new_usage_week, u.secondaryPercent);
            Double pace = ChatUsagePace.paceOf(u);
            return pace == null ? text
                : text + getContext().getString(R.string.ui_new_usage_pace, ChatUsagePace.format(pace));
        }
        if (client == null) return string(R.string.ui_new_usage_waiting);
        if (usage == null) return string(R.string.ui_new_usage_loading);
        StringBuilder models = new StringBuilder();
        for (ChatModels.ModelOption m : a.models) {
            if (models.length() > 0) models.append(", ");
            models.append(m.label.isEmpty() ? m.id : m.label);
        }
        return models.length() > 0 ? models.toString() : string(R.string.ui_new_usage_none);
    }

    /**
     * The agents of the host's own configuration replace the built-in ones while it is connected; the
     * sessions.chat.agents setting still overrides them. An older daemon has no such list.
     */
    private void loadAgents() {
        ChatClient from = client;
        String url = host.endpointUrl;
        if (from == null || url == null) {
            showAgents(null);
            return;
        }
        List<ChatClient.HostAgent> known = hostAgents.get(url);
        showAgents(known);
        if (known != null) return;
        from.listAgents(new ChatClient.Callback<List<ChatClient.HostAgent>>() {
            @Override
            public void onSuccess(List<ChatClient.HostAgent> result) {
                hostAgents.loaded(url, result);
                if (!closed && url.equals(host.endpointUrl)) showAgents(result);
            }

            @Override
            public void onNotFound(@NonNull String body, @NonNull String message) {
                hostAgents.notFound(url);
            }

            @Override
            public void onError(@NonNull String message) {
                // Says nothing about the agents: ask once more while this host is still the chosen one
                if (hostAgents.failed(url)) postDelayed(() -> {
                    if (!closed && url.equals(host.endpointUrl)) loadAgents();
                }, AGENTS_RETRY_MS);
            }
        });
    }

    private void showAgents(@Nullable List<ChatClient.HostAgent> fromHost) {
        boolean own = fromHost != null && !fromHost.isEmpty();
        if (!own && !showingHostAgents) return;
        List<ChatNewSessionSheet.AgentOption> next = ChatNewSessionSheet.resolveAgents(agentsJson, fromHost);
        if (next.isEmpty()) return;
        // What was tapped stays; before that the conversation's own agent is preferred
        String keep = agentTapped || defaultAgent == null ? agent.id : defaultAgent;
        boolean asked = !customUsage(next).equals(customUsage(agents));
        agents = next;
        agent = pickAgent(keep);
        showingHostAgents = own;
        buildAgents();
        bindModels();
        resume.setAgents(agents);
        if (asked) loadUsage();
    }

    @NonNull
    private static Map<String, String> customUsage(@NonNull List<ChatNewSessionSheet.AgentOption> agents) {
        Map<String, String> commands = new LinkedHashMap<>();
        for (ChatNewSessionSheet.AgentOption a : agents)
            if (a.usageCommand != null && !a.usageCommand.isEmpty()) commands.put(a.id, a.usageCommand);
        return commands;
    }

    private void loadUsage() {
        int request = ++usageRequest;
        usage = null;
        bindAgents();
        if (client == null) return;
        client.fetchUsage(customUsage(agents), new ChatClient.Callback<Map<String, ChatClient.AgentUsage>>() {
            @Override
            public void onSuccess(Map<String, ChatClient.AgentUsage> result) {
                show(result);
            }

            @Override
            public void onError(@NonNull String message) {
                show(Collections.emptyMap());
            }

            private void show(@NonNull Map<String, ChatClient.AgentUsage> result) {
                if (closed || request != usageRequest) return;
                usage = result;
                bindAgents();
            }
        });
    }

    // ---- Hosts

    @NonNull
    private static String key(@NonNull ChatNewSessionSheet.HostOption host) {
        return host.name.toLowerCase(Locale.ROOT);
    }

    private void selectHost(@NonNull ChatNewSessionSheet.HostOption next) {
        thisPhone = false;
        startPending = false;
        boolean other = !next.name.equalsIgnoreCase(host.name);
        if (other) {
            host = next;
            client = next.endpointUrl != null ? clients.resolve(next.endpointUrl) : null;
        }
        bindHosts();
        bindButton();
        connect();
        if (!other) return;
        loadAgents();
        loadUsage();
    }

    /** Connects the chosen host in the background unless it is connected. */
    private void connect() {
        ChatNewSessionSheet.HostOption wanted = host;
        if (onPhone() || client != null || wanted.endpointUrl != null || connector == null) return;
        if (!connecting.add(key(wanted))) return;
        bindHosts();
        connector.connect(wanted.name, url -> {
            connecting.remove(key(wanted));
            if (closed) return;
            boolean chosen = host.name.equalsIgnoreCase(wanted.name);
            if (url != null) {
                ChatNewSessionSheet.HostOption connected = new ChatNewSessionSheet.HostOption(wanted.name, url, true);
                for (int i = 0; i < hosts.size(); i++)
                    if (hosts.get(i).name.equalsIgnoreCase(wanted.name)) hosts.set(i, connected);
                if (chosen) {
                    host = connected;
                    client = clients.resolve(url);
                }
            } else {
                toast(R.string.ui_new_connect_failed, wanted.name);
            }
            bindHosts();
            if (!chosen) return;
            if (resuming) listRecorded();
            boolean start = startPending;
            startPending = false;
            bindButton();
            if (url != null && start) {
                start();
                return;
            }
            loadAgents();
            loadUsage();
            if (foldersOpen()) listFolders();
        });
    }

    private void start() {
        if (onPhone()) {
            dismiss.run();
            listener.onTerminal(null, "");
            return;
        }
        if (client == null) {
            if (connector == null) {
                toast(R.string.ui_new_connect_first, host.name);
                return;
            }
            // Go on once the connection is up
            startPending = true;
            connect();
            bindButton();
            return;
        }
        dismiss.run();
        if (terminal) listener.onTerminal(host, folder);
        else listener.onCreate(host, agent, folder, model);
    }

    // ---- Folders

    private boolean foldersOpen() {
        return chooser.getVisibility() == VISIBLE;
    }

    private void openFolders() {
        browsing = folder;
        filter.setText("");
        mainScroll.setVisibility(GONE);
        chooser.setVisibility(VISIBLE);
        bindButton();
        listFolders();
    }

    /** The back button or gesture; false when it closes the sheet. */
    boolean back() {
        if (!resuming) return closeFolders();
        if (!resume.closePreview()) closeRecorded();
        return true;
    }

    private void hideKeyboard() {
        android.view.inputmethod.InputMethodManager keyboard =
            getContext().getSystemService(android.view.inputmethod.InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(getWindowToken(), 0);
    }

    /** Back from the folder chooser without a choice; false when it is not open. */
    boolean closeFolders() {
        if (!foldersOpen()) return false;
        removeCallbacks(listFolders);
        dirRequest++;
        hideKeyboard();
        chooser.setVisibility(GONE);
        mainScroll.setVisibility(VISIBLE);
        bindButton();
        return true;
    }

    private void useFolder() {
        folder = browsing;
        if (!recent.contains(folder)) recent.add(0, folder);
        closeFolders();
        bindFolder();
        bindHosts();
    }

    private void browse(@NonNull String path) {
        browsing = path;
        // Clearing the filter must not list the folder a second time
        filter.setText("");
        removeCallbacks(listFolders);
        listFolders();
    }

    private void listFolders() {
        int request = ++dirRequest;
        PanelLook.setText(browsingPath, shortHome(browsing));
        bindButton();
        if (client == null) {
            note(getContext().getString(connecting.contains(key(host)) ? R.string.ui_new_connecting
                : R.string.ui_new_not_connected, host.name));
            return;
        }
        if (folders.getChildCount() == 0) note(string(R.string.ui_new_folders_loading));
        String query = filter.getText().toString().trim();
        client.listDirs(browsing, query.isEmpty() ? null : query, new ChatClient.Callback<ChatClient.DirListing>() {
            @Override
            public void onSuccess(ChatClient.DirListing listing) {
                if (closed || request != dirRequest) return;
                browsing = listing.current;
                PanelLook.setText(browsingPath, shortHome(browsing));
                bindButton();
                folders.removeAllViews();
                folderScroll.scrollTo(0, 0);
                showFolderUp(listing.parent);
                for (ChatClient.DirEntry entry : listing.entries)
                    folderEntry(folders, entry.name, entry.isGitRepo ? R.drawable.ui_ic_program_git : R.drawable.ui_ic_program_files,
                        entry.isGitRepo ? 0xFFF15A24 : look.muted, true, entry.path);
                if (listing.entries.isEmpty()) addNote(string(R.string.ui_new_no_folders));
            }

            @Override
            public void onError(@NonNull String message) {
                if (closed || request != dirRequest) return;
                note(getContext().getString(R.string.ui_new_folders_failed, message));
            }
        });
    }

    /** {@code parent}: null when there is no folder above. */
    private void showFolderUp(@Nullable String parent) {
        folderUp.removeAllViews();
        if (parent != null)
            folderEntry(folderUp, string(R.string.ui_new_folder_up), R.drawable.ui_ic_arrow_up, look.muted, false, parent);
        PanelLook.show(folderUp, parent != null);
        // The sheet keeps its height while a folder loads, and without a folder above
        folders.setMinimumHeight(look.dp(parent != null ? 264 : 312));
    }

    private void folderEntry(@NonNull LinearLayout parent, @NonNull String name, @DrawableRes int icon, int color, boolean into, @NonNull String path) {
        ImageView image = look.icon(20);
        image.setImageResource(icon);
        image.setImageTintList(ColorStateList.valueOf(color));
        TextView text = look.text(16, look.fg, false);
        text.setText(name);
        ImageView arrow = null;
        if (into) {
            arrow = look.icon(18);
            arrow.setImageResource(R.drawable.ui_ic_chevron_end);
            arrow.setImageTintList(ColorStateList.valueOf(look.dim));
        }
        LinearLayout row = row(image, text, arrow);
        row.setBackground(look.pressable(Color.TRANSPARENT, look.dp(16)));
        row.setOnClickListener(v -> browse(path));
        parent.addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, look.dp(48)));
    }

    private void note(@NonNull String text) {
        folders.removeAllViews();
        showFolderUp(null);
        addNote(text);
    }

    private void addNote(@NonNull String text) {
        TextView view = look.text(14, look.dim, false);
        view.setSingleLine(false);
        view.setText(text);
        view.setPadding(look.dp(14), look.dp(14), look.dp(14), look.dp(14));
        folders.addView(view);
    }

    @NonNull
    static String shortHome(@NonNull String path) {
        return path.replaceFirst("^(/home/[^/]+|/Users/[^/]+|/root)(?=/|$)", "~");
    }

    @NonNull
    static String shortName(@NonNull String path) {
        String home = shortHome(path);
        while (home.length() > 1 && home.endsWith("/")) home = home.substring(0, home.length() - 1);
        int slash = home.lastIndexOf('/');
        return slash < 0 || home.length() == 1 ? home : home.substring(slash + 1);
    }

    // ---- Building blocks

    private FrameLayout side(@NonNull LinearLayout parent, @NonNull TextView label, boolean forTerminal) {
        FrameLayout side = new FrameLayout(getContext());
        side.setContentDescription(label.getText());
        label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        side.addView(label, new FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT,
            Gravity.CENTER));
        side.setOnClickListener(v -> setTerminal(forTerminal));
        parent.addView(side, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        return side;
    }

    private LayoutParams inset(int width, int height) {
        LayoutParams params = new LayoutParams(width, height);
        params.setMarginStart(look.dp(6));
        params.setMarginEnd(look.dp(6));
        return params;
    }

    private TextView label(@StringRes int text) {
        TextView view = look.text(13, look.dim, true);
        view.setText(text);
        view.setPadding(look.dp(14), look.dp(14), look.dp(14), look.dp(6));
        return view;
    }

    private View chipScroll(@NonNull LinearLayout row) {
        HorizontalScrollView scroll = new HorizontalScrollView(getContext());
        scroll.setHorizontalScrollBarEnabled(false);
        // The chips scroll to the edge of the sheet
        scroll.setClipToPadding(false);
        row.setPadding(look.dp(6), 0, 0, 0);
        scroll.addView(row);
        return scroll;
    }

    private void chip(@NonNull LinearLayout parent, @NonNull String label, boolean on, @Nullable Integer dot,
                      @Nullable String computer, @NonNull Runnable tapped) {
        TextView view = look.text(14, on ? look.accent : look.muted, on);
        view.setText(label);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(look.dp(16), 0, look.dp(16), 0);
        view.setSelected(on);
        view.setBackground(look.choice(on, look.raised, look.dp(20)));
        if (dot != null) {
            GradientDrawable shape = new GradientDrawable();
            shape.setShape(GradientDrawable.OVAL);
            shape.setColor(dot);
            shape.setBounds(0, 0, look.dp(8), look.dp(8));
            // The icon of a computer stands before its name
            view.setCompoundDrawablesRelative(computer == null ? shape : null, null, computer == null ? null : shape, null);
            view.setCompoundDrawablePadding(look.dp(8));
        }
        HostLooks.before(view, computer, look.muted, 17);
        view.setOnClickListener(v -> tapped.run());
        LayoutParams params = new LayoutParams(LayoutParams.WRAP_CONTENT, look.dp(40));
        params.setMarginEnd(look.dp(8));
        parent.addView(view, params);
    }

    private LinearLayout twoLines(@NonNull TextView name, @NonNull TextView line) {
        LinearLayout column = look.column();
        column.addView(name);
        column.addView(line);
        return column;
    }

    private LinearLayout row(@NonNull View icon, @NonNull View middle, @Nullable View end) {
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(look.dp(14), 0, look.dp(14), 0);
        row.addView(icon);
        LayoutParams params = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
        params.setMarginStart(look.dp(14));
        params.setMarginEnd(look.dp(end == null ? 0 : 12));
        row.addView(middle, params);
        if (end != null) row.addView(end);
        return row;
    }

    @NonNull
    private String string(@StringRes int id) {
        return getContext().getString(id);
    }

    private void toast(@StringRes int text, @NonNull String name) {
        Toast.makeText(getContext(), getContext().getString(text, name), Toast.LENGTH_LONG).show();
    }
}
