package com.termux.app;

import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.content.res.ColorStateList;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.appcompat.app.AlertDialog;
import androidx.core.graphics.ColorUtils;

import com.google.android.material.color.MaterialColors;
import com.termux.R;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxSharedProperties;
import com.termux.app.terminal.BackAwareEditText;
import com.termux.app.activities.SettingsActivity;
import com.termux.app.fragments.settings.termux.PropertiesPreferencesFragment;
import com.termux.app.settings.SettingsSearchIndex;
import com.termux.app.terminal.TmuxProgramIcon;
import com.termux.app.chat.ChatClient;
import com.termux.app.chat.ChatModels;
import com.termux.terminal.TerminalSession;

import dev.pschmitt.termux.shared.termux.settings.properties.TerminalGestureAction;
import dev.pschmitt.termux.shared.termux.shell.command.runner.terminal.TermuxSession;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The command palette: one search over the actions, the sessions, their tmux windows and the settings. Enter or
 * a tap runs an entry. It is a picker dialog like the session and tmux switchers, placed the same way.
 */
public final class CommandPalette {

    /** The kinds of entries, in the order they rank on equal matches. */
    enum Kind { SESSION, WINDOW, CONVERSATION, SHORTCUT, BOOKMARK, ACTION, SETTING, LINE }

    /** The outcome of {@code tpp ui picker}: the chosen line, or {@code null} when the picker was closed. */
    public interface Picked {
        void done(@Nullable String line);
    }

    @VisibleForTesting
    static final class Entry {
        final Kind kind;
        final String title;
        final String detail;
        final Runnable run;
        private final String searchable;
        /** A drawable, or 0 for none (picker lines). */
        @DrawableRes int icon;
        @Nullable Drawable shortcutIcon;
        /** A tmux window's program, whose brand colour tints the icon; {@code null} for the palette's colour. */
        @Nullable TmuxProgramIcon program;

        Entry(@NonNull Kind kind, @NonNull String title, @NonNull String detail, @NonNull Runnable run) {
            this(kind, title, detail, "", run);
        }

        /** {@code keywords} match too without being shown: an action's config name, a setting's key. */
        Entry(@NonNull Kind kind, @NonNull String title, @NonNull String detail, @NonNull String keywords,
              @NonNull Runnable run) {
            this.kind = kind;
            this.title = title;
            this.detail = detail;
            this.run = run;
            this.searchable = normalize(title + " " + detail + " " + keywords);
        }

        Entry icon(@DrawableRes int drawable) {
            icon = drawable;
            return this;
        }

        Entry program(@NonNull TmuxProgramIcon icon) {
            this.icon = icon.drawable;
            program = icon;
            return this;
        }
    }

    /** Most entries a search shows: the rest is a refinement away. */
    private static final int LIMIT = 60;
    /** Most lines a picker search shows. */
    private static final int PICKER_LIMIT = 300;

    private final TermuxActivity activity;
    @Nullable private AlertDialog dialog;
    @Nullable private List<SettingsSearchIndex.Result> settings;
    private final List<Entry> entries = new ArrayList<>();
    private List<Entry> shown = Collections.emptyList();
    private int selected;
    private BackAwareEditText search;
    private LinearLayout list;
    private ScrollView scroll;
    /** Set while the dialog is a {@code tpp ui picker} instead of the palette. */
    @Nullable private Picked picked;
    /** Set while the dialog shows only the shortcuts ({@code tpp ui shortcuts}). */
    private boolean shortcutsOnly;
    /**
     * The agent conversations of the connected chat daemons, as last fetched: the palette shows them at once and
     * replaces them when a fresh list arrives.
     */
    @NonNull private static List<ChatModels.Session> conversations = Collections.emptyList();
    /** Counts palette openings, so a late conversation list does not land in a later palette. */
    private int conversationsRequest;
    /** Whether the open dialog's choice was made; one flag per dialog, see {@link #open}. */
    private boolean[] answered = {false};

    CommandPalette(@NonNull TermuxActivity activity) {
        this.activity = activity;
    }

    boolean isShowing() {
        return dialog != null && dialog.isShowing();
    }

    /** Whether the palette itself is showing, not the shortcuts or a {@code tpp ui picker}. */
    boolean isShowingPalette() {
        return isShowing() && picked == null && !shortcutsOnly;
    }

    boolean isShowingShortcuts() {
        return isShowing() && shortcutsOnly;
    }

    void dismiss() {
        if (dialog != null) dialog.dismiss();
    }

    /** Show the palette (full screen or as a dialog), or type {@code query} into the open one. */
    boolean show(@Nullable String query, boolean fullscreen) {
        if (isShowingPalette()) {
            if (query != null) {
                search.setText(query);
                search.setSelection(query.length());
            }
            return true;
        }
        dismiss();
        picked = null;
        shortcutsOnly = false;
        collectEntries();
        boolean opened = open(activity.getString(R.string.ui_palette_title), query, fullscreen);
        if (opened) refreshConversations();
        return opened;
    }

    /** Show the shortcuts to run one, or type {@code query} into the open shortcuts picker. */
    boolean showShortcuts(@Nullable String query, boolean fullscreen) {
        if (isShowingShortcuts()) {
            if (query != null) {
                search.setText(query);
                search.setSelection(query.length());
            }
            return true;
        }
        dismiss();
        picked = null;
        shortcutsOnly = true;
        entries.clear();
        addShortcuts();
        return open(activity.getString(R.string.ui_shortcuts_title), query, fullscreen);
    }

    private void addShortcuts() {
        for (Shortcuts.Shortcut shortcut : Shortcuts.list()) {
            String detail = activity.getString(shortcut.guest ? R.string.ui_palette_kind_shortcut
                : R.string.ui_palette_kind_shortcut_native)
                + (shortcut.background ? " · " + activity.getString(R.string.ui_palette_background) : "");
            if (!shortcut.name.equals(shortcut.displayName)) detail += " · " + shortcut.name;
            if (shortcut.description != null) detail = shortcut.description + " · " + detail;
            Entry entry = new Entry(Kind.SHORTCUT, shortcut.displayName, detail, shortcut.homePath, () -> {
                TermuxService service = activity.getTermuxService();
                if (service != null) service.executeShortcut(shortcut);
            }).icon(R.drawable.ui_ic_bolt);
            entry.shortcutIcon = ShortcutIcon.load(activity, shortcut);
            entries.add(entry);
        }
    }

    /**
     * Show {@code lines} to pick one from, like fzf: {@code result} gets the chosen line, or {@code null} when the
     * picker closes without one (also when another picker or the palette replaces it).
     */
    boolean showPicker(@Nullable String title, @NonNull List<String> lines, @Nullable String query,
                       boolean fullscreen, @NonNull Picked result) {
        dismiss();
        entries.clear();
        for (String line : lines) entries.add(new Entry(Kind.LINE, line, "", () -> result.done(line)));
        picked = result;
        shortcutsOnly = false;
        return open(title == null ? activity.getString(R.string.ui_picker_title) : title, query, fullscreen);
    }

    private boolean open(@NonNull String title, @Nullable String query, boolean fullscreen) {

        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        View bar = android.view.LayoutInflater.from(activity).inflate(R.layout.ui_palette_search, content, false);
        search = bar.findViewById(R.id.palette_search_query);
        View clear = bar.findViewById(R.id.palette_search_clear);
        clear.setOnClickListener(view -> search.setText(""));
        // One Back closes the palette, also while the keyboard is up.
        search.setOnBack(this::dismiss);
        search.setHint(picked != null ? R.string.ui_picker_hint
            : shortcutsOnly ? R.string.ui_shortcuts_hint : R.string.ui_palette_hint);
        // No autocorrect: keyboards like Gboard replace a query ("font") on Enter despite
        // NO_SUGGESTIONS; a visible password field is never corrected and stays readable.
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setTypeface(Typeface.DEFAULT);
        // A password-like field invites password managers ("Unlock …" chips): it is a search, not a login.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            search.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        search.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        LinearLayout.LayoutParams searchLayout = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        searchLayout.setMarginStart(dp(20));
        searchLayout.setMarginEnd(dp(20));
        searchLayout.bottomMargin = dp(8);
        content.addView(bar, searchLayout);

        list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPaddingRelative(dp(8), dp(4), dp(8), dp(8));
        scroll = new ScrollView(activity);
        scroll.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        // A fixed height, so the dialog does not jump while the results change; full screen, all that is left.
        int height = Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.42f);
        content.addView(scroll, fullscreen ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1)
            : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                clear.setVisibility(text.length() == 0 ? View.INVISIBLE : View.VISIBLE);
                refresh(text.toString());
            }
        });
        search.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE
                || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                runSelected();
                return true;
            }
            return false;
        });
        // Hardware keyboards: arrows move the selection, Enter runs it.
        search.setOnKeyListener((view, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_DOWN: select(selected + 1); return true;
                case KeyEvent.KEYCODE_DPAD_UP: select(selected - 1); return true;
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER: runSelected(); return true;
                default: return false;
            }
        });

        AlertDialog created = activity.pickerBuilder(fullscreen)
            .setTitle(title)
            .setView(content)
            .create();
        dialog = created;
        // Dismissal is reported later through a message: by then another dialog may have replaced this
        // one, so everything here belongs to this dialog alone.
        Picked owner = picked;
        boolean[] choice = {false};
        answered = choice;
        created.setOnDismissListener(closed -> {
            if (dialog == created) {
                dialog = null;
                picked = null;
                shortcutsOnly = false;
            }
            if (owner != null && !choice[0]) owner.done(null);
        });
        if (created.getWindow() != null)
            created.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        created.show();
        activity.placePicker(created, fullscreen);
        if (query != null) {
            search.setText(query);
            search.setSelection(query.length());
        } else {
            refresh("");
        }
        search.requestFocus();
        return true;
    }

    /** The entries of this moment: sessions and tmux windows change while the palette is closed. */
    private void collectEntries() {
        entries.clear();
        TermuxService service = activity.getTermuxService();
        TerminalSession current = activity.getCurrentSession();
        if (service != null) {
            for (int index = 0; index < service.getTermuxSessionsSize(); index++) {
                TermuxSession termuxSession = service.getTermuxSession(index);
                TerminalSession session = termuxSession == null ? null : termuxSession.getTerminalSession();
                if (session == null) continue;
                String name = sessionName(session);
                String detail = activity.getString(session == current
                    ? R.string.ui_palette_kind_current_session : R.string.ui_palette_kind_session);
                entries.add(new Entry(Kind.SESSION, (index + 1) + "  " + name, detail, () -> {
                    if (activity.getTermuxService() != null
                        && activity.getTermuxService().getTermuxSessionForTerminalSession(session) != null)
                        activity.getTermuxTerminalSessionClient().setCurrentSession(session);
                }).icon(R.drawable.ui_ic_terminal));
                JSONArray windows = service.getTmuxWindows(session);
                for (int window = 0; window < windows.length(); window++) {
                    JSONObject object = windows.optJSONObject(window);
                    if (object == null) continue;
                    String id = object.optString("id");
                    String label = object.optString("label");
                    if (id.isEmpty() || label.isEmpty()) continue;
                    String detail1 = activity.getString(R.string.ui_palette_kind_window, name)
                        + (object.optBoolean("active") ? " · " + activity.getString(R.string.ui_palette_active) : "");
                    TmuxProgramIcon program = TmuxProgramIcon.forCommand(object.optString("program", null));
                    Entry entry = new Entry(Kind.WINDOW, label, detail1, () -> activity.selectTmuxWindow(session, id));
                    entries.add(program != null ? entry.program(program) : entry.icon(R.drawable.ui_ic_program_tmux));
                }
            }
        }
        addConversations();
        addShortcuts();
        // sessions.bookmarks: each opens a new session.
        String bookmarkKind = activity.getString(R.string.ui_palette_kind_bookmark);
        for (TermuxSharedProperties.SessionBookmark bookmark : activity.getSessionBookmarks()) {
            Entry entry = new Entry(Kind.BOOKMARK, bookmark.name, bookmarkKind + " · " + bookmark.command,
                () -> activity.openSessionBookmark(bookmark, true));
            // The bookmark's icon (a program name) and colour; the bookmark glyph without an icon.
            TmuxProgramIcon program = bookmark.icon != null ? TmuxProgramIcon.forCommand(bookmark.icon) : null;
            if (program != null) {
                entry.program(bookmark.color != null ? program.withColor(bookmark.color) : program);
            } else {
                entry.icon(R.drawable.ui_ic_bookmark);
                // Only the tint of the program is used when the drawable comes from icon().
                if (bookmark.color != null) entry.program = TmuxProgramIcon.forCommand("sh").withColor(bookmark.color);
            }
            entries.add(entry);
        }
        String action = activity.getString(R.string.ui_palette_kind_action);
        entries.add(new Entry(Kind.ACTION, activity.getString(R.string.action_open_settings), action,
            () -> activity.openTerminalUi("settings", null)).icon(R.drawable.ui_ic_settings));
        for (TerminalGestureAction gesture : TerminalGestureAction.values()) {
            switch (gesture) {
                case NONE: case RUN_COMMAND: case SEND_KEYS: case OPEN_PALETTE: continue;
                default: break;
            }
            entries.add(new Entry(Kind.ACTION, gesture.getLabel(), action, gesture.getValue(),
                () -> activity.getTermuxTerminalViewClient().performGestureAction(gesture)).icon(iconFor(gesture)));
        }
    }

    /** The icon of an action in the palette and in the gesture feedback pills. */
    @DrawableRes
    public static int iconFor(@NonNull TerminalGestureAction action) {
        switch (action) {
            case SHOW_KEYBOARD: case TOGGLE_KEYBOARD: case HIDE_KEYBOARD: return R.drawable.ui_ic_keyboard;
            case TOGGLE_TEXT_INPUT: return R.drawable.ui_ic_select_text;
            case SHOW_EXTRA_KEYS: case HIDE_EXTRA_KEYS: case TOGGLE_EXTRA_KEYS: case MINIMIZE_EXTRA_KEYS: return R.drawable.ui_ic_menu_key;
            case NEXT_SESSION: return R.drawable.ui_ic_action_next;
            case NEXT_TMUX_WINDOW: return R.drawable.ui_ic_tmux_window_next;
            case PREVIOUS_SESSION: return R.drawable.ui_ic_action_previous;
            case PREVIOUS_TMUX_WINDOW: return R.drawable.ui_ic_tmux_window_previous;
            case SEND_KEYS: return R.drawable.ui_ic_keyboard;
            case NEW_SESSION: return R.drawable.ui_ic_add;
            case OPEN_SIDEBAR: case OPEN_RIGHT_SIDEBAR: return R.drawable.ui_ic_action_sidebar;
            case OPEN_SESSION_SWITCHER: return R.drawable.ui_ic_action_switch;
            case OPEN_TMUX_SWITCHER: case NEW_TMUX_WINDOW: return R.drawable.ui_ic_program_tmux;
            case OPEN_MENU: return R.drawable.ui_ic_menu_more;
            case OPEN_SHORTCUTS: return R.drawable.ui_ic_bolt;
            case TOGGLE_CHAT_VIEW: return R.drawable.ui_ic_program_agent;
            case NEXT_CONVERSATION: return R.drawable.ui_ic_action_next;
            case PREVIOUS_CONVERSATION: return R.drawable.ui_ic_action_previous;
            case FONT_SIZE_UP: return R.drawable.ui_ic_action_zoom_in;
            case FONT_SIZE_DOWN: return R.drawable.ui_ic_action_zoom_out;
            case VOICE_INPUT: return R.drawable.ui_ic_mic;
            default: return R.drawable.ui_ic_bolt;
        }
    }

    /** The settings join the results once something is typed: there are hundreds of them. */
    private List<Entry> settingsEntries() {
        if (settings == null) settings = SettingsSearchIndex.build(activity);
        String kind = activity.getString(R.string.ui_palette_kind_setting);
        List<Entry> result = new ArrayList<>(settings.size());
        for (SettingsSearchIndex.Result setting : settings) {
            String detail = setting.breadcrumb.isEmpty() ? kind : kind + " · " + setting.breadcrumb;
            result.add(new Entry(Kind.SETTING, setting.title, detail, setting.keywords(), () -> activity.startActivity(
                new Intent(activity, SettingsActivity.class).putExtra(SettingsActivity.EXTRA_OPEN_SETTING, setting.id())))
                .icon(setting.preferenceKey == null ? R.drawable.ui_ic_settings
                    : PropertiesPreferencesFragment.iconFor(setting.preferenceKey)));
        }
        return result;
    }

    /** The agent conversations: each opens in the Chat View. */
    private void addConversations() {
        String kind = activity.getString(R.string.ui_palette_kind_conversation);
        for (ChatModels.Session session : conversations) {
            String title = session.title != null && !session.title.trim().isEmpty() ? session.title.trim()
                : session.windowName.isEmpty() ? session.cwd : session.windowName;
            StringBuilder detail = new StringBuilder(kind).append(" · ").append(session.agentLabel());
            if (session.host != null) detail.append(" · ").append(session.host);
            if (session.state != null && !session.state.isEmpty()) detail.append(" · ").append(session.state);
            Entry entry = new Entry(Kind.CONVERSATION, title, detail.toString(), session.cwd,
                () -> activity.openChatViewForSession(session.id, session.windowId));
            TmuxProgramIcon program = TmuxProgramIcon.forCommand(session.agent);
            entries.add(program != null ? entry.program(program) : entry.icon(R.drawable.ui_ic_chat));
        }
    }

    /** Fetch the conversations again and show them in the open palette. */
    private void refreshConversations() {
        int request = ++conversationsRequest;
        activity.discoverChatConversations(new ChatClient.Callback<ChatClient.DiscoveryResult>() {
            @Override
            public void onSuccess(ChatClient.DiscoveryResult result) {
                conversations = new ArrayList<>(result.sessions);
                if (request != conversationsRequest || !isShowingPalette()) return;
                entries.removeIf(entry -> entry.kind == Kind.CONVERSATION);
                int at = 0;
                while (at < entries.size() && entries.get(at).kind.ordinal() <= Kind.CONVERSATION.ordinal()) at++;
                List<Entry> rest = new ArrayList<>(entries.subList(at, entries.size()));
                entries.subList(at, entries.size()).clear();
                addConversations();
                entries.addAll(rest);
                refresh(search.getText() == null ? "" : search.getText().toString());
            }

            @Override
            public void onError(@NonNull String message) {
                // No daemon reachable: keep what the palette shows.
            }
        });
    }

    private void refresh(String query) {
        List<Entry> candidates = new ArrayList<>(entries);
        if (picked == null && !query.trim().isEmpty()) candidates.addAll(settingsEntries());
        shown = filter(candidates, query, picked == null ? LIMIT : PICKER_LIMIT);
        list.removeAllViews();
        if (shown.isEmpty()) {
            TextView empty = text(activity.getString(shortcutsOnly && entries.isEmpty()
                ? R.string.ui_shortcuts_empty : R.string.ui_palette_empty), 14, false);
            empty.setSingleLine(false);
            empty.setPaddingRelative(dp(24), dp(16), dp(24), dp(16));
            list.addView(empty);
        }
        for (int index = 0; index < shown.size(); index++) list.addView(row(shown.get(index), index));
        select(0);
    }

    private View row(Entry entry, int index) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPaddingRelative(dp(entry.icon != 0 ? 12 : 16), dp(8), dp(16), dp(8));
        row.setMinimumHeight(dp(entry.icon != 0 ? 56 : 44));
        row.setGravity(Gravity.CENTER_VERTICAL);
        if (entry.icon != 0) row.addView(icon(entry), iconLayout());
        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TypedValue ripple = new TypedValue();
        activity.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            row.setForeground(activity.getDrawable(ripple.resourceId));
        TextView title = text(entry.title, entry.kind == Kind.LINE ? 13 : 15, true);
        // Picker lines are often columns (ls -l): keep them aligned, and wrap them, since what matters
        // (a file name) is often at the end.
        if (entry.kind == Kind.LINE) {
            title.setTypeface(Typeface.MONOSPACE);
            title.setSingleLine(false);
            title.setMaxLines(3);
        }
        texts.addView(title);
        if (!entry.detail.isEmpty()) {
            TextView detail = text(entry.detail, 12, false);
            if (entry.kind == Kind.SHORTCUT) {
                detail.setSingleLine(false);
                detail.setMaxLines(2);
            }
            texts.addView(detail);
        }
        row.setOnClickListener(view -> run(entry));
        row.setOnHoverListener((view, event) -> {
            select(index);
            return false;
        });
        return row;
    }

    /** The entry's icon in a round tonal container, like the Settings rows. */
    private View icon(Entry entry) {
        FrameLayout container = new FrameLayout(activity);
        container.setBackgroundResource(R.drawable.ui_icon_container);
        ImageView image = new ImageView(activity);
        if (entry.shortcutIcon != null) image.setImageDrawable(entry.shortcutIcon);
        else image.setImageResource(entry.icon);
        int onContainer = MaterialColors.getColor(list, dev.pschmitt.termux.shared.R.attr.termuxUiOnContainer);
        int background = MaterialColors.getColor(list, dev.pschmitt.termux.shared.R.attr.termuxUiContainer);
        if (!(entry.shortcutIcon instanceof android.graphics.drawable.BitmapDrawable))
            image.setImageTintList(ColorStateList.valueOf(entry.program == null ? onContainer
                : TmuxProgramIcon.tint(entry.program, onContainer, background)));
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        container.addView(image, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        return container;
    }

    private LinearLayout.LayoutParams iconLayout() {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(dp(40), dp(40));
        layout.setMarginEnd(dp(14));
        return layout;
    }

    private TextView text(String value, int sp, boolean primary) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setTextColor(MaterialColors.getColor(list, primary
            ? android.R.attr.textColorPrimary : android.R.attr.textColorSecondary));
        return view;
    }

    /** Highlight entry {@code index} (Enter runs it) and keep it in view. */
    private void select(int index) {
        if (shown.isEmpty()) return;
        selected = Math.max(0, Math.min(shown.size() - 1, index));
        int accent = MaterialColors.getColor(list, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary);
        for (int child = 0; child < list.getChildCount(); child++) {
            View row = list.getChildAt(child);
            if (child == selected) {
                GradientDrawable fill = new GradientDrawable();
                fill.setCornerRadius(dp(16));
                fill.setColor(ColorUtils.setAlphaComponent(accent, 40));
                row.setBackground(fill);
            } else {
                row.setBackground(null);
            }
        }
        View row = list.getChildAt(selected);
        if (row != null) scroll.post(() -> {
            if (row.getTop() < scroll.getScrollY()) scroll.smoothScrollTo(0, row.getTop());
            else if (row.getBottom() > scroll.getScrollY() + scroll.getHeight())
                scroll.smoothScrollTo(0, row.getBottom() - scroll.getHeight());
        });
    }

    private void runSelected() {
        if (selected < shown.size()) run(shown.get(selected));
    }

    /** Close the palette first: an entry may open another picker or move the keyboard. */
    private void run(Entry entry) {
        // The choice reports itself: the dismissal must not report a cancel too.
        answered[0] = true;
        dismiss();
        activity.getWindow().getDecorView().post(entry.run);
    }

    private String sessionName(TerminalSession session) {
        if (!TextUtils.isEmpty(session.mSessionName)) return session.mSessionName;
        if (!TextUtils.isEmpty(session.getTitle())) return session.getTitle();
        return activity.getString(R.string.ui_palette_unnamed_session);
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    /**
     * The entries that contain every word of {@code query}, best first: a title that starts with the query, then a
     * word of the title that does, then the rest; equal matches keep the kind order and then their own order.
     */
    @VisibleForTesting
    static List<Entry> filter(@NonNull List<Entry> entries, @NonNull String query, int limit) {
        String normalized = normalize(query);
        String[] terms = normalized.isEmpty() ? new String[0] : normalized.split(" ");
        List<Entry> matches = new ArrayList<>();
        for (Entry entry : entries) {
            boolean all = true;
            for (String term : terms) {
                if (!entry.searchable.contains(term)) {
                    all = false;
                    break;
                }
            }
            if (all) matches.add(entry);
        }
        if (!normalized.isEmpty()) {
            // A stable sort: equal entries keep their order.
            Collections.sort(matches, (first, second) -> {
                int byRank = Integer.compare(rank(first, normalized), rank(second, normalized));
                return byRank != 0 ? byRank : first.kind.compareTo(second.kind);
            });
        }
        return matches.size() > limit ? new ArrayList<>(matches.subList(0, limit)) : matches;
    }

    private static int rank(Entry entry, String query) {
        String title = normalize(entry.title);
        if (title.startsWith(query)) return 0;
        if (title.contains(" " + query)) return 1;
        if (title.contains(query)) return 2;
        return 3;
    }

    static String normalize(String text) {
        return text.toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ");
    }
}
