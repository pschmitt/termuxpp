package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;
import androidx.core.widget.NestedScrollView;

import com.termux.R;
import com.termux.app.PanelLook;
import com.termux.app.terminal.TmuxProgramIcon;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The part of the new conversation sheet that resumes: the recorded conversations of a host with a search and filters
 * ({@link #list}), and the end of a chosen one ({@link #preview}, which takes over the sheet).
 */
final class ChatResumePane {
    private static final long SEARCH_DELAY_MS = 300;
    static final int MIN_HEIGHT_DP = 480;
    /** Shorter texts are in nearly every message. */
    private static final int MESSAGE_SEARCH_CHARS = 3;

    interface Host {
        /** The preview was opened or closed, or what its button does changed. */
        void onPreviewChanged();

        /** The conversation runs in a tmux window of the host now. */
        void onOpened(@NonNull ChatModels.Session session);

        /** The tmux session a new window goes to; null leaves it to the daemon. */
        @Nullable String tmuxSession();
    }

    final LinearLayout list;
    final LinearLayout preview;

    private final Context context;
    private final PanelLook look;
    private final int good;
    private final Host host;
    private final EditText search;
    private final LinearLayout agentChips;
    private final LinearLayout folderChips;
    private final LinearLayout rows;
    private final TextView status;
    private final TextView title;
    private final TextView about;
    /** Sends the chosen conversation to another host. */
    final ImageView move;
    private final LinearLayout messages;
    private final NestedScrollView messageScroll;
    private final Handler later = new Handler(Looper.getMainLooper());
    private final Runnable reload = this::reload;

    @Nullable private ChatClient client;
    private String notConnected = "";
    private List<ChatNewSessionSheet.AgentOption> agents = new ArrayList<>();
    private final List<String> folders;
    @Nullable private String agent;
    @Nullable private String folder;
    private int request;
    private boolean loading;
    /** The rows are of the search before; the first conversations found take their place. */
    private boolean stale;
    private boolean searchesMessages;
    @Nullable private Double next;
    @Nullable private ChatRecorded.Entry chosen;
    private boolean opening;
    private boolean force;

    ChatResumePane(@NonNull Context context, @NonNull PanelLook look, @NonNull List<String> folders,
                   @NonNull Host host) {
        this.context = context;
        this.look = look;
        this.folders = folders;
        this.host = host;
        good = ContextCompat.getColor(context, R.color.ui_service_running);

        list = look.column();
        LinearLayout field = new LinearLayout(context);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setPadding(look.dp(16), 0, look.dp(16), 0);
        field.setBackground(PanelLook.shape(look.raised, look.dp(22)));
        ImageView glass = look.icon(18);
        glass.setImageResource(R.drawable.ui_ic_search);
        glass.setImageTintList(ColorStateList.valueOf(look.dim));
        field.addView(glass);
        search = new EditText(context);
        search.setHint(R.string.ui_resume_search);
        search.setHintTextColor(look.dim);
        search.setTextColor(look.fg);
        search.setTextSize(15);
        search.setBackground(null);
        search.setSingleLine();
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setPadding(look.dp(10), 0, 0, 0);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override
            public void afterTextChanged(Editable s) {
                later.removeCallbacks(reload);
                later.postDelayed(reload, SEARCH_DELAY_MS);
            }
        });
        field.addView(search, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1));
        LinearLayout.LayoutParams fieldParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, look.dp(44));
        fieldParams.setMargins(look.dp(6), look.dp(14), look.dp(6), look.dp(8));
        list.addView(field, fieldParams);
        agentChips = chips();
        folderChips = chips();
        rows = look.column();
        list.addView(rows);
        status = look.text(14, look.dim, false);
        status.setSingleLine(false);
        status.setPadding(look.dp(14), look.dp(14), look.dp(14), look.dp(14));
        list.addView(status);

        preview = look.column();
        preview.setVisibility(View.GONE);
        LinearLayout top = new LinearLayout(context);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView back = look.iconButton(R.drawable.ui_ic_arrow_back, context.getString(R.string.ui_new_back), look.fg,
            Color.TRANSPARENT);
        back.setOnClickListener(v -> closePreview());
        top.addView(back, new LinearLayout.LayoutParams(look.dp(48), look.dp(48)));
        title = look.text(17, look.fg, true);
        about = look.text(13, look.dim, false);
        LinearLayout lines = look.column();
        lines.addView(title);
        lines.addView(about);
        top.addView(lines, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        move = look.iconButton(R.drawable.ui_ic_action_switch, context.getString(R.string.ui_move), look.fg,
            Color.TRANSPARENT);
        move.setOnClickListener(v -> {
            ChatShelf.Choice choice = chosen == null ? null : moveChoice(chosen);
            if (choice != null) choice.action.run();
        });
        top.addView(move, new LinearLayout.LayoutParams(look.dp(48), look.dp(48)));
        preview.addView(top);
        messages = look.column();
        messages.setPadding(look.dp(6), look.dp(8), look.dp(6), look.dp(8));
        // About as high as the list, so that the sheet does not jump
        messages.setMinimumHeight(look.dp(MIN_HEIGHT_DP));
        messageScroll = new NestedScrollView(context);
        messageScroll.addView(messages);
        preview.addView(messageScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
    }

    /** Lists the conversations of another host; {@code note} is shown while {@code from} is null. */
    void show(@Nullable ChatClient from, @NonNull String note) {
        client = from;
        notConnected = note;
        agent = null;
        bindChips();
        reload();
    }

    void setAgents(@NonNull List<ChatNewSessionSheet.AgentOption> known) {
        agents = known;
        bindChips();
    }

    void close() {
        later.removeCallbacks(reload);
        request++;
    }

    // ---- The list

    private void bindChips() {
        agentChips.removeAllViews();
        chip(agentChips, context.getString(R.string.ui_resume_all_agents), agent == null, () -> filter(null, folder));
        for (ChatNewSessionSheet.AgentOption a : agents)
            chip(agentChips, a.label, a.id.equals(agent), () -> filter(a.id, folder));
        folderChips.removeAllViews();
        chip(folderChips, context.getString(R.string.ui_resume_all_folders), folder == null, () -> filter(agent, null));
        for (String f : folders) {
            // Everything is below the home directory; conversations of the home directory itself are rare
            if (f.equals("~")) continue;
            chip(folderChips, ChatNewSessionView.shortName(f), f.equals(folder), () -> filter(agent, f));
        }
        PanelLook.show((View) folderChips.getParent(), folderChips.getChildCount() > 1);
    }

    private void filter(@Nullable String newAgent, @Nullable String newFolder) {
        agent = newAgent;
        folder = newFolder;
        bindChips();
        reload();
    }

    private void reload() {
        later.removeCallbacks(reload);
        request++;
        next = null;
        searchesMessages = false;
        stale = true;
        if (client == null) {
            rows.removeAllViews();
            note(notConnected);
            loading = false;
            return;
        }
        if (rows.getChildCount() == 0) note(context.getString(R.string.ui_resume_loading));
        load(null, false);
    }

    /** The end of the list is near. */
    void loadMore() {
        if (!loading && next != null && client != null) load(next, searchesMessages);
    }

    private void load(@Nullable Double before, boolean inMessages) {
        ChatRecorded.Query query = new ChatRecorded.Query();
        query.text = search.getText().toString().trim();
        query.messages = inMessages;
        query.agent = agent;
        query.cwd = folder;
        query.before = before;
        boolean more = !inMessages && before == null && query.text.length() >= MESSAGE_SEARCH_CHARS;
        int asked = request;
        loading = true;
        client.listHistory(query, new ChatClient.Callback<ChatRecorded.Page>() {
            @Override
            public void onSuccess(ChatRecorded.Page page) {
                if (asked != request) return;
                loading = false;
                // Titles are there at once; the messages take longer and then replace them, in the same order
                if (stale && (!page.entries.isEmpty() || page.next == null)) {
                    rows.removeAllViews();
                    stale = false;
                }
                for (ChatRecorded.Entry entry : page.entries) row(entry, query.text);
                next = page.next;
                searchesMessages = inMessages;
                if (more) {
                    stale = true;
                    note(context.getString(R.string.ui_resume_searching));
                    load(null, true);
                } else if (page.next != null && page.entries.isEmpty()) {
                    note(context.getString(R.string.ui_resume_searching));
                    load(page.next, inMessages);
                } else if (page.next != null) {
                    note(context.getString(R.string.ui_resume_loading));
                } else {
                    note(rows.getChildCount() > 0 ? "" : context.getString(R.string.ui_resume_none));
                }
            }

            @Override
            public void onNotFound(@NonNull String body, @NonNull String message) {
                failed(context.getString(R.string.ui_resume_unsupported));
            }

            @Override
            public void onError(@NonNull String message) {
                failed(context.getString(R.string.ui_resume_failed, message));
            }

            private void failed(@NonNull String message) {
                if (asked != request) return;
                loading = false;
                next = null;
                note(message);
            }
        });
    }

    private void note(@NonNull String text) {
        PanelLook.setText(status, text);
        PanelLook.show(status, !text.isEmpty());
    }

    private void row(@NonNull ChatRecorded.Entry entry, @NonNull String searched) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(look.dp(14), look.dp(9), look.dp(14), look.dp(9));
        row.setMinimumHeight(look.dp(56));
        row.setBackground(look.pressable(Color.TRANSPARENT, look.dp(16)));
        ImageView icon = look.icon(20);
        bindIcon(icon, entry);
        row.addView(icon);
        LinearLayout lines = look.column();
        TextView name = look.text(16, entry.missing ? look.muted : look.fg, false);
        name.setText(titleOf(entry));
        lines.addView(name);
        if (entry.match != null) {
            TextView match = look.text(13, look.muted, false);
            match.setSingleLine(false);
            match.setMaxLines(2);
            match.setText(marked(entry.match.text, searched));
            lines.addView(match);
        }
        TextView line = look.text(13, look.dim, false);
        line.setText(aboutOf(entry));
        lines.addView(line);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        params.setMarginStart(look.dp(14));
        row.addView(lines, params);
        if (entry.open) {
            TextView open = look.text(13, good, true);
            open.setText(R.string.ui_resume_running);
            open.setPadding(look.dp(12), 0, 0, 0);
            row.addView(open);
        }
        row.setContentDescription(titleOf(entry) + ", " + labelOf(entry) + ", " + line.getText()
            + (entry.open ? ", " + context.getString(R.string.ui_resume_running) : ""));
        row.setOnClickListener(v -> openPreview(entry));
        rows.addView(row);
    }

    @NonNull
    private CharSequence marked(@NonNull String text, @NonNull String searched) {
        SpannableString marked = new SpannableString(text);
        int at = text.toLowerCase(Locale.ROOT).indexOf(searched.toLowerCase(Locale.ROOT));
        if (at >= 0 && at + searched.length() <= text.length()) marked.setSpan(new ForegroundColorSpan(look.accent), at,
            at + searched.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return marked;
    }

    private void bindIcon(@NonNull ImageView icon, @NonNull ChatRecorded.Entry entry) {
        ChatNewSessionSheet.AgentOption option = optionOf(entry);
        TmuxProgramIcon program = TmuxProgramIcon.forCommand(entry.kind);
        icon.setImageResource(program.drawable);
        icon.setImageTintList(ColorStateList.valueOf(option != null && option.color != null ? option.color
            : program.color != TmuxProgramIcon.TEXT_COLOR ? program.color : look.fg));
    }

    @Nullable
    private ChatNewSessionSheet.AgentOption optionOf(@NonNull ChatRecorded.Entry entry) {
        for (ChatNewSessionSheet.AgentOption a : agents) if (a.id.equals(entry.agent)) return a;
        return null;
    }

    @NonNull
    private String labelOf(@NonNull ChatRecorded.Entry entry) {
        ChatNewSessionSheet.AgentOption option = optionOf(entry);
        return option == null ? entry.agent : option.label;
    }

    @NonNull
    private String titleOf(@NonNull ChatRecorded.Entry entry) {
        return entry.title.isEmpty() ? context.getString(R.string.ui_resume_untitled) : entry.title;
    }

    /** Folder and age, and why it may not open. */
    @NonNull
    private String aboutOf(@NonNull ChatRecorded.Entry entry) {
        List<String> parts = new ArrayList<>();
        parts.add(ChatNewSessionView.shortName(entry.cwd));
        parts.add(DateUtils.getRelativeTimeSpanString(entry.updatedAtMs, System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_ALL).toString());
        if (entry.missing) parts.add(context.getString(R.string.ui_resume_missing));
        if (entry.remote) parts.add(context.getString(R.string.ui_resume_remote));
        return TextUtils.join(" · ", parts);
    }

    // ---- The preview

    boolean previewOpen() {
        return chosen != null;
    }

    /** What the sheet's button does in the preview; null when the conversation cannot be opened. */
    @Nullable
    String buttonText() {
        if (chosen == null || chosen.missing) return null;
        @StringRes int text = opening ? R.string.ui_resume_opening : chosen.open ? R.string.ui_resume_open
            : force ? R.string.ui_resume_anyway : R.string.ui_resume_start;
        return context.getString(text);
    }

    @Nullable
    private ChatShelf.Choice moveChoice(@NonNull ChatRecorded.Entry entry) {
        // An open one is moved where it is open
        if (client == null || entry.open || entry.remote) return null;
        String endpoint = client.endpoint();
        return ChatMoveSheet.choice(context, look.accent, new ChatMove.Subject(ChatMove.Subject.Kind.RECORDED,
            ChatSessionHub.get().liveHost(endpoint), endpoint, entry.kind + ":" + entry.id, titleOf(entry)));
    }

    private void openPreview(@NonNull ChatRecorded.Entry entry) {
        chosen = entry;
        opening = false;
        force = false;
        title.setText(titleOf(entry));
        about.setText(context.getString(R.string.ui_resume_about, labelOf(entry), aboutOf(entry)));
        ChatShelf.Choice choice = moveChoice(entry);
        PanelLook.show(move, choice != null);
        if (choice != null) move.setContentDescription(context.getString(choice.label));
        messages.removeAllViews();
        addNote(context.getString(R.string.ui_resume_loading));
        host.onPreviewChanged();
        if (client != null) client.showHistory(entry.agent, entry.id, new ChatClient.Callback<List<ChatRecorded.Message>>() {
            @Override
            public void onSuccess(List<ChatRecorded.Message> result) {
                if (chosen != entry) return;
                messages.removeAllViews();
                if (entry.missing) addNote(context.getString(R.string.ui_resume_missing_note,
                    ChatNewSessionView.shortHome(entry.cwd)));
                if (result.isEmpty()) addNote(context.getString(entry.remote ? R.string.ui_resume_remote_note
                    : R.string.ui_resume_no_messages));
                for (ChatRecorded.Message m : result) addMessage(m);
                messageScroll.post(() -> messageScroll.scrollTo(0, messages.getHeight()));
            }

            @Override
            public void onError(@NonNull String message) {
                if (chosen != entry) return;
                messages.removeAllViews();
                addNote(context.getString(R.string.ui_resume_failed, message));
            }
        });
    }

    /** Back to the list; false when no preview is open. */
    boolean closePreview() {
        if (chosen == null) return false;
        chosen = null;
        host.onPreviewChanged();
        return true;
    }

    /** The sheet's button. */
    void open() {
        ChatRecorded.Entry entry = chosen;
        if (entry == null || client == null || opening || entry.missing) return;
        opening = true;
        host.onPreviewChanged();
        client.resumeHistory(entry.agent, entry.id, host.tmuxSession(), force, new ChatRecorded.Opened() {
            @Override
            public void onSuccess(ChatModels.Session session) {
                host.onOpened(session);
            }

            @Override
            public void onOpenElsewhere() {
                stopped(context.getString(R.string.ui_resume_elsewhere), true);
            }

            @Override
            public void onError(@NonNull String message) {
                stopped(context.getString(R.string.ui_resume_not_started, message), false);
            }

            private void stopped(@NonNull String why, boolean mayForce) {
                if (chosen != entry) return;
                opening = false;
                force = mayForce;
                addNote(why);
                messageScroll.post(() -> messageScroll.scrollTo(0, messages.getHeight()));
                host.onPreviewChanged();
            }
        });
    }

    private void addMessage(@NonNull ChatRecorded.Message message) {
        TextView view = look.text(15, message.user ? look.fg : look.muted, false);
        view.setSingleLine(false);
        view.setEllipsize(null);
        view.setText(message.text);
        view.setPadding(look.dp(14), look.dp(10), look.dp(14), look.dp(10));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = look.dp(6);
        if (message.user) {
            view.setBackground(PanelLook.shape(look.raised, look.dp(18)));
            params.gravity = Gravity.END;
            params.setMarginStart(look.dp(48));
        }
        messages.addView(view, params);
    }

    private void addNote(@NonNull String text) {
        TextView view = look.text(14, look.dim, false);
        view.setSingleLine(false);
        view.setText(text);
        view.setPadding(look.dp(14), look.dp(10), look.dp(14), look.dp(10));
        messages.addView(view);
    }

    // ---- Building blocks

    @NonNull
    private LinearLayout chips() {
        LinearLayout row = new LinearLayout(context);
        row.setPadding(look.dp(6), 0, 0, 0);
        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, 0, 0, look.dp(8));
        scroll.addView(row);
        list.addView(scroll);
        return row;
    }

    private void chip(@NonNull LinearLayout parent, @NonNull String label, boolean on, @NonNull Runnable tapped) {
        TextView view = look.text(14, on ? look.accent : look.muted, on);
        view.setText(label);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(look.dp(14), 0, look.dp(14), 0);
        view.setSelected(on);
        view.setBackground(look.choice(on, look.raised, look.dp(18)));
        view.setOnClickListener(v -> tapped.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
            look.dp(36));
        params.setMarginEnd(look.dp(8));
        parent.addView(view, params);
    }
}
