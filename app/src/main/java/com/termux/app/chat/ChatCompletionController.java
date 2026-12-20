package com.termux.app.chat;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Prompt completion in the composer: {@code @} lists files of the conversation's working directory, {@code /}
 * commands and skills of the agent (see {@link ChatCompletion} for the rules), in a {@link ChatCompletionPopup}.
 *
 * <p>Nothing runs per keystroke: a change of the word under the caret waits {@link #DEBOUNCE_MS}, a newer word
 * supersedes the request in flight (its answer is dropped), the same word asks nothing again, and a daemon without
 * the endpoint (404) is not asked again for the conversation. Codex runs skills as {@code $name}; the field shows
 * {@code /name}, and {@link #toAgent} / {@link #fromAgent} translate for everything that goes to or comes from the
 * pane.
 */
final class ChatCompletionController {
    static final long DEBOUNCE_MS = 120;
    private static final int FILE_LIMIT = 30;
    private static final int COMMAND_LIMIT = 50;

    interface Host {
        @Nullable ChatClient client();
        @Nullable ChatModels.Session session();
        int accentColor();
    }

    private final EditText input;
    private final android.view.View anchor;
    private final Host host;
    private final ChatCompletionPopup popup;
    private final Handler handler = new Handler(Looper.getMainLooper());
    @Nullable private ChatCompletion.Trigger current;
    private int generation;
    @Nullable private Runnable pending;
    /** The daemon answered 404 for this conversation: no completion. */
    @Nullable private String unsupportedFor;
    /** Names of Codex skills to their {@code $name}, and the names of everything else. */
    private final Map<String, String> dollarSkills = new HashMap<>();
    private final Set<String> otherNames = new HashSet<>();

    ChatCompletionController(@NonNull Context context, @NonNull ChatComposerBar bar, int surface, int fg,
                             int muted, @NonNull Host host) {
        this.input = bar.input;
        this.anchor = bar.pill;
        this.host = host;
        this.popup = new ChatCompletionPopup(context, surface, fg, muted, new ChatCompletionPopup.Listener() {
            @Override public void onFile(@NonNull ChatCompletion.FileEntry file) { chooseFile(file); }
            @Override public void onCommand(@NonNull ChatCompletion.CommandEntry command) { chooseCommand(command); }
        });
    }

    boolean isShowing() {
        return popup.isShowing();
    }

    /** Closes the list; true when there was one (the Back key stops there). */
    boolean dismiss() {
        boolean was = popup.isShowing();
        cancel();
        current = null;
        popup.dismiss();
        return was;
    }

    private void cancel() {
        generation++;
        if (pending != null) {
            handler.removeCallbacks(pending);
            pending = null;
        }
    }

    /** The text or the caret of the field changed by the user. */
    void onChanged() {
        Editable text = input.getText();
        if (text == null || input.getSelectionStart() != input.getSelectionEnd()) {
            dismiss();
            return;
        }
        ChatCompletion.Trigger trigger = ChatCompletion.detect(text, input.getSelectionStart());
        if (trigger == null || isUnsupported()) {
            dismiss();
            return;
        }
        if (trigger.sameAs(current)) return;
        current = trigger;
        cancel();
        pending = () -> {
            pending = null;
            request(trigger);
        };
        handler.postDelayed(pending, DEBOUNCE_MS);
    }

    private boolean isUnsupported() {
        ChatModels.Session s = host.session();
        return host.client() == null || s == null || s.id.equals(unsupportedFor);
    }

    private void request(@NonNull ChatCompletion.Trigger trigger) {
        ChatClient client = host.client();
        ChatModels.Session session = host.session();
        if (client == null || session == null) return;
        String sid = session.id;
        int mine = ++generation;
        boolean files = trigger.kind == ChatCompletion.KIND_FILE;
        client.complete(sid, files ? "file" : "command", trigger.query, files ? FILE_LIMIT : COMMAND_LIMIT,
            new ChatClient.Callback<JSONArray>() {
                @Override
                public void onSuccess(JSONArray result) {
                    if (mine != generation || current == null) return;
                    if (files) {
                        show(trigger, ChatCompletion.parseFiles(result), null);
                    } else {
                        List<ChatCompletion.CommandEntry> all = ChatCompletion.parseCommands(result);
                        learn(sid, all);
                        show(trigger, null, trigger.skillsOnly
                            ? all.stream().filter(ChatCompletion.CommandEntry::isSkill).collect(Collectors.toList())
                            : all);
                    }
                }

                @Override
                public void onNotFound(@NonNull String body, @NonNull String message) {
                    // An older daemon (or a session that went away): no popup, and no more asking
                    unsupportedFor = sid;
                    if (mine == generation) dismiss();
                }

                @Override
                public void onError(@NonNull String message) {
                    if (mine == generation) dismiss();
                }
            });
    }

    private void show(@NonNull ChatCompletion.Trigger trigger,
                      @Nullable List<ChatCompletion.FileEntry> files,
                      @Nullable List<ChatCompletion.CommandEntry> commands) {
        boolean any = files != null ? !files.isEmpty() : commands != null && !commands.isEmpty();
        if (!any) {
            popup.dismiss();
            return;
        }
        if (files != null) popup.setFiles(files);
        else popup.setCommands(commands, host.accentColor());
        popup.show(anchor);
    }

    /** Re-anchors the list after the pill moved (the keyboard came or went). */
    void reposition() {
        if (popup.isShowing()) popup.show(anchor);
    }

    // ---- choosing

    private void chooseFile(@NonNull ChatCompletion.FileEntry file) {
        ChatCompletion.Trigger trigger = triggerAtCaret();
        if (trigger == null) return;
        apply(ChatCompletion.chooseFile(input.getText(), trigger, file));
    }

    private void chooseCommand(@NonNull ChatCompletion.CommandEntry command) {
        ChatCompletion.Trigger trigger = triggerAtCaret();
        if (trigger == null) return;
        boolean taken = otherNames.contains(command.name);
        apply(ChatCompletion.chooseCommand(input.getText(), trigger, command, taken));
    }

    @Nullable
    private ChatCompletion.Trigger triggerAtCaret() {
        Editable text = input.getText();
        ChatCompletion.Trigger t = text == null ? null : ChatCompletion.detect(text, input.getSelectionStart());
        return t != null ? t : current;
    }

    private void apply(@NonNull ChatCompletion.Edit edit) {
        Editable text = input.getText();
        if (text == null) return;
        if (!edit.drill) {
            cancel();
            current = null;
            popup.dismiss();
        }
        // An edit of the field in place keeps the chips and other spans of the text
        text.replace(edit.from, edit.to, edit.insert);
        input.setSelection(Math.min(edit.caret, text.length()));
    }

    // ---- Codex: /skill in the field, $skill in the pane

    /** A new conversation: forget the last one's skills and, for Codex, read its list once. */
    void onSessionChanged() {
        dismiss();
        dollarSkills.clear();
        otherNames.clear();
        ChatModels.Session s = host.session();
        ChatClient client = host.client();
        if (s == null || client == null || !"codex".equals(s.agent)) return;
        String sid = s.id;
        client.complete(sid, "command", "", 200, new ChatClient.Callback<JSONArray>() {
            @Override public void onSuccess(JSONArray result) { learn(sid, ChatCompletion.parseCommands(result)); }
            @Override public void onNotFound(@NonNull String body, @NonNull String message) { }
            @Override public void onError(@NonNull String message) { }
        });
    }

    private void learn(@NonNull String sid, @NonNull List<ChatCompletion.CommandEntry> entries) {
        ChatModels.Session s = host.session();
        if (s == null || !s.id.equals(sid)) return;
        for (ChatCompletion.CommandEntry e : entries) {
            if (e.isDollarSkill()) dollarSkills.put(e.name, e.insert);
            else otherNames.add(e.name);
        }
    }

    /** The skills whose slash word means exactly one thing: not also a command of the same name. */
    @NonNull
    private Map<String, String> unambiguous() {
        if (dollarSkills.isEmpty()) return dollarSkills;
        Map<String, String> out = new HashMap<>(dollarSkills);
        out.keySet().removeAll(otherNames);
        return out;
    }

    /** The prompt as the pane's agent wants it ({@code /skill} to {@code $skill} for Codex). */
    @NonNull
    String toAgent(@NonNull String text) {
        return ChatCompletion.toAgent(text, unambiguous());
    }

    /** A pane's text as the field shows it. */
    @NonNull
    String fromAgent(@NonNull String text) {
        return ChatCompletion.fromAgent(text, unambiguous());
    }
}
