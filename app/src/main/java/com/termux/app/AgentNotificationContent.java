package com.termux.app;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.app.chat.ChatModels;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What an agent notification says, shared by the state notification of {@link DaemonAgentNotifications} and the
 * Live Update of {@link AgentLiveNotification}: the text, with the agent's injected transcript XML removed, the
 * question of an {@code AskUserQuestion} or the tool and command of an approval, and the actions that fit.
 */
final class AgentNotificationContent {
    enum Kind { QUESTION, APPROVAL, OTHER }

    /** The action of a question's option: the value is the {@code answers} JSON of the respond call. */
    static final String ACTION_ANSWERS = "answers";
    /** Most options of a question that become buttons; more are offered as choices of the Answer field. */
    static final int MAX_QUESTION_BUTTONS = 3;
    private static final int MAX_BUTTON_LABEL = 24;
    static final int MAX_TITLE = 48;
    private static final String ASK_TOOL = "AskUserQuestion";
    private static final Pattern BLOCK = Pattern.compile("(?s)<([a-zA-Z][a-zA-Z0-9]*(?:-[a-zA-Z0-9]+)+)(?:\\s[^>]*)?>.*?</\\1>");
    private static final Pattern UNCLOSED = Pattern.compile("(?s)<[a-zA-Z][a-zA-Z0-9]*(?:-[a-zA-Z0-9]+)+(?:\\s[^>]*)?>.*$");
    private static final Pattern TOOL_TWICE = Pattern.compile("^(.+?):\\s+\\1$");

    @NonNull final Kind kind;
    /** What the notification says; null when there is nothing human, so that the caller names the state. */
    @Nullable final String text;
    /** The buttons that answer through the daemon. */
    @NonNull final List<ChatModels.QuickOption> options;
    /** A single Answer button opens the Chat View on the conversation instead of the option buttons. */
    final boolean answerInChat;
    /** The answers of a question that a typed text can name, in their order; empty when it takes none here. */
    @NonNull private final List<ChatModels.QuestionOption> choices;
    /** The dialog that a typed answer is for. */
    @Nullable final String dialogId;

    private AgentNotificationContent(@NonNull Kind kind, @Nullable String text,
                                     @NonNull List<ChatModels.QuickOption> options, boolean answerInChat) {
        this(kind, text, options, answerInChat, Collections.emptyList(), null);
    }

    private AgentNotificationContent(@NonNull Kind kind, @Nullable String text,
                                     @NonNull List<ChatModels.QuickOption> options, boolean answerInChat,
                                     @NonNull List<ChatModels.QuestionOption> choices, @Nullable String dialogId) {
        this.choices = choices;
        this.dialogId = dialogId;
        this.kind = kind;
        this.text = text;
        this.options = options;
        this.answerInChat = answerInChat;
    }

    /** Whether a typed text reaches the agent: a prompt, or the answer to its question. Not during an approval. */
    boolean takesText() {
        return kind == Kind.OTHER || !choices.isEmpty();
    }

    @NonNull
    String[] choiceLabels() {
        String[] labels = new String[choices.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = choices.get(i).label;
        return labels;
    }

    @NonNull
    String[] choiceKeys() {
        String[] keys = new String[choices.size()];
        for (int i = 0; i < keys.length; i++) keys[i] = choices.get(i).key;
        return keys;
    }

    /** The text of the open notification: with the answers in full when the buttons do not show them. */
    @Nullable
    String fullText() {
        boolean shown = options.size() == choices.size();
        for (int i = 0; shown && i < choices.size(); i++) shown = options.get(i).label.equals(choices.get(i).label);
        if (shown || text == null) return text;
        StringBuilder sb = new StringBuilder(text);
        for (int i = 0; i < choices.size(); i++)
            sb.append('\n').append(i + 1).append(". ").append(choices.get(i).label);
        return sb.toString();
    }

    /** Whether the notification of another content looks and answers the same. */
    boolean sameAs(@Nullable AgentNotificationContent other) {
        return other != null && kind == other.kind && java.util.Objects.equals(fullText(), other.fullText())
            && options.equals(other.options) && answerInChat == other.answerInChat
            && java.util.Objects.equals(dialogId, other.dialogId)
            && java.util.Arrays.equals(choiceKeys(), other.choiceKeys());
    }

    /**
     * The {@code answers} for a typed text: the option it names by its label or its number in the list, else the
     * text itself.
     */
    @NonNull
    static String answerFor(@NonNull String typed, @Nullable String[] labels, @Nullable String[] keys) {
        String text = typed.trim();
        if (labels != null && keys != null) {
            for (int i = 0; i < labels.length; i++) if (labels[i].trim().equalsIgnoreCase(text)) return answers(keys[i]);
            for (int i = 0; i < labels.length; i++) if (text.equals(Integer.toString(i + 1))) return answers(keys[i]);
        }
        try {
            return new JSONArray().put(new JSONObject().put("question", 0).put("text", text)).toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Content for an agent in a state.
     *
     * @param session The daemon's session, or null when only the terminal report knows the window.
     * @param reportPrompt The prompt of the terminal report, or null.
     */
    @NonNull
    static AgentNotificationContent of(@Nullable ChatModels.Session session, @NonNull String state,
                                       @Nullable String reportPrompt) {
        String prompt = strip(session != null ? session.prompt : null);
        String reported = strip(reportPrompt);
        // The daemon's snippet is the latest news (a reply, a running tool, an error); one that is the
        // user's own prompt ("You: ...") tells the user nothing
        String rawSnippet = strip(session != null ? session.lastSnippet : null);
        String snippet = notOwn(rawSnippet);
        ChatModels.ApprovalDialog dialog = session != null ? session.dialog : null;
        if ("waiting".equals(state)) {
            if (dialog != null && !dialog.questions.isEmpty()) return question(dialog);
            String line = firstNonNull(prompt, reported);
            if (isAskTool(line)) return new AgentNotificationContent(Kind.QUESTION, null, Collections.emptyList(), true);
            if (dialog != null) return approval(session, dialog);
            List<ChatModels.QuickOption> options = session != null && !session.options.isEmpty()
                ? session.options : approveDeny();
            // The daemon puts what the agent waits for into the snippet, and leaves the user's own prompt out
            String waitingFor = snippet != null ? snippet : rawSnippet == null ? line : null;
            return new AgentNotificationContent(Kind.APPROVAL, toolOnce(waitingFor), options, false);
        }
        // Never the user's prompt: the error itself, or the agent's last words
        String text = snippet != null ? snippet : rawSnippet == null && !"error".equals(state) ? reported : null;
        List<ChatModels.QuickOption> options = session != null ? session.options : Collections.emptyList();
        return new AgentNotificationContent(Kind.OTHER, toolOnce(text), options, false);
    }

    @NonNull
    private static AgentNotificationContent question(@NonNull ChatModels.ApprovalDialog dialog) {
        ChatModels.DialogQuestion q = dialog.questions.get(0);
        StringBuilder text = new StringBuilder();
        if (!q.header.trim().isEmpty()) text.append(q.header.trim()).append(" · ");
        text.append(q.question.trim());
        if (dialog.questions.size() > 1) text.append(" (+").append(dialog.questions.size() - 1).append(" more)");
        List<ChatModels.QuickOption> buttons = new ArrayList<>();
        // One choice can be made here; several questions or ticks need the card
        if (dialog.questions.size() > 1 || q.multiSelect)
            return new AgentNotificationContent(Kind.QUESTION, text.toString(), buttons, true);
        if (q.options.size() <= MAX_QUESTION_BUTTONS) {
            for (ChatModels.QuestionOption option : q.options) {
                buttons.add(new ChatModels.QuickOption(buttonLabel(option.label), ACTION_ANSWERS,
                    answers(option.key), dialog.id));
            }
        }
        return new AgentNotificationContent(Kind.QUESTION, text.toString(), buttons, false, q.options, dialog.id);
    }

    /** A label short enough for a button, cut after a word where possible. */
    @NonNull
    static String buttonLabel(@NonNull String label) {
        String text = label.trim();
        if (text.length() <= MAX_BUTTON_LABEL) return text;
        int end = text.lastIndexOf(' ', MAX_BUTTON_LABEL - 1);
        if (end < MAX_BUTTON_LABEL / 2) end = MAX_BUTTON_LABEL - 1;
        return text.substring(0, end).replaceAll("[\\s,;:.(-]+$", "") + "…";
    }

    @NonNull
    private static String answers(@NonNull String key) {
        try {
            return new JSONArray().put(new JSONObject().put("question", 0).put("options", new JSONArray().put(key)))
                .toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    @NonNull
    private static AgentNotificationContent approval(@NonNull ChatModels.Session session,
                                                     @NonNull ChatModels.ApprovalDialog dialog) {
        String detail = null;
        for (String line : dialog.detail) {
            String clean = strip(line);
            if (clean != null) {
                detail = clean;
                break;
            }
        }
        String tool = dialog.title == null ? null : strip(dialog.title);
        String text;
        if (tool != null && detail != null) text = tool.equals(detail) ? tool : tool + ": " + detail;
        else if (tool != null) text = tool.equalsIgnoreCase(dialog.question) ? tool : tool + ": " + dialog.question;
        else text = firstNonNull(detail, strip(dialog.question));
        String warning = dialog.warning == null ? null : strip(dialog.warning);
        if (warning != null) text = "Warning: " + warning + "\n" + text;
        List<ChatModels.QuickOption> options = new ArrayList<>();
        for (ChatModels.QuickOption o : session.options.isEmpty() ? approveDeny() : session.options) {
            // A prompt ("send") answers no dialog
            options.add("respond".equals(o.action)
                ? new ChatModels.QuickOption(o.label, o.action, o.value, dialog.id) : o);
        }
        return new AgentNotificationContent(Kind.APPROVAL, text, options, false);
    }

    @NonNull
    private static List<ChatModels.QuickOption> approveDeny() {
        List<ChatModels.QuickOption> list = new ArrayList<>();
        list.add(new ChatModels.QuickOption("Approve", "respond", "approve"));
        list.add(new ChatModels.QuickOption("Deny", "respond", "deny"));
        return list;
    }

    private static boolean isAskTool(@Nullable String line) {
        return line != null && (line.equals(ASK_TOOL) || line.startsWith(ASK_TOOL + ":"));
    }

    /** The agent's name as people say it: {@code claude} is Claude, {@code opencode} OpenCode. */
    @NonNull
    static String agentLabel(@Nullable String agent) {
        if (agent == null || agent.isEmpty()) return "Agent";
        switch (agent) {
            case "claude": return "Claude";
            case "codex": return "Codex";
            case "opencode": return "OpenCode";
            case "agy": return "Agy";
            default: return Character.toUpperCase(agent.charAt(0)) + agent.substring(1);
        }
    }

    /** "Bash: Bash" is "Bash"; any other text stays. */
    @Nullable
    private static String toolOnce(@Nullable String text) {
        if (text == null) return null;
        Matcher m = TOOL_TWICE.matcher(text);
        return m.matches() ? m.group(1) : text;
    }

    /** Null for a snippet that is the user's own prompt, as the daemon writes it ({@code You: ...}). */
    @Nullable
    static String notOwn(@Nullable String snippet) {
        return snippet != null && snippet.startsWith("You: ") ? null : snippet;
    }

    @Nullable
    private static String firstNonNull(@Nullable String... values) {
        for (String v : values) if (v != null) return v;
        return null;
    }

    /**
     * The human text of a prompt or snippet: the XML blocks that the agent's harness injects into the transcript
     * ({@code <task-notification>}, {@code <system-reminder>} and the like, closed or cut off) are removed, and
     * white space is collapsed.
     *
     * @return The text, or null when nothing human is left.
     */
    @Nullable
    static String strip(@Nullable String raw) {
        if (raw == null) return null;
        String s = raw;
        Matcher m = BLOCK.matcher(s);
        while (m.find()) {
            s = m.replaceAll(" ");
            m = BLOCK.matcher(s);
        }
        s = UNCLOSED.matcher(s).replaceAll(" ");
        s = s.replaceAll("<[^>]+>", " ").replaceAll("<[a-zA-Z0-9_-]+[^>]*$", " ");
        s = s.replaceAll("\\s+", " ").trim();
        return s.isEmpty() ? null : s;
    }

    /** Shortens a title at a word boundary, with an ellipsis; leaves one that already ends in one. */
    @NonNull
    static String ellipsize(@NonNull String text, int max) {
        String s = text.trim();
        if (s.length() <= max) return s;
        int cut = s.lastIndexOf(' ', max - 1);
        if (cut < max / 2) cut = max - 1;
        String head = s.substring(0, cut).replaceAll("[\\s.,;:…-]+$", "");
        return head + "…";
    }
}
