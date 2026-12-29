package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the question and approval card shows, worked out from the dialog the daemon read from the pane: a
 * question (an {@code AskUserQuestion} picker: header chip, text, options with a description and a
 * "recommended" mark) or an approval (a tool's command and Allow / Deny / "always allow" buttons).
 *
 * <p>The daemon's dialog is flat (title, question, detail lines, numbered options), so the structure is read
 * back from it: a question's description of an option is the detail line {@code "label: description"}, and a
 * label that ends in "(Recommended)" is the recommended one. Two dialogs with the same {@link #signature} are the
 * same card: it is only rebound when the signature changes.
 *
 * <p>The selection is the only mutable part; it lives here, not in the view, so a card the list recycled comes
 * back as the user left it.
 */
final class ChatQuestionModel {
    static final class Option {
        /** What {@code option:KEY} answers. */
        @NonNull final String key;
        /** The label without a "(Recommended)" mark. */
        @NonNull final String label;
        @NonNull final String description;
        final boolean recommended;

        Option(@NonNull String key, @NonNull String label, @NonNull String description, boolean recommended) {
            this.key = key;
            this.label = label;
            this.description = description;
            this.recommended = recommended;
        }
    }

    /**
     * One question of a structured {@code AskUserQuestion} dialog (the daemon's {@code questions}). Its answer is
     * the ticked options or a free text, never both; both live here so a recycled card comes back as left.
     */
    static final class Question {
        @NonNull final String header;
        @NonNull final String text;
        final boolean multi;
        @NonNull final List<Option> options;
        @NonNull final BitSet selection = new BitSet();
        /** The free-text answer ("Other": text and image paths), or null. */
        @Nullable String other;

        Question(@NonNull String header, @NonNull String text, boolean multi, @NonNull List<Option> options) {
            this.header = header;
            this.text = text;
            this.multi = multi;
            this.options = options;
        }

        boolean answered() {
            return other != null || !selection.isEmpty();
        }

        /** The answer as one line: the ticked labels or the free text. */
        @NonNull
        String answerLine() {
            if (other != null) return clip(other, 60);
            StringBuilder sb = new StringBuilder();
            for (int i = selection.nextSetBit(0); i >= 0 && i < options.size(); i = selection.nextSetBit(i + 1)) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(options.get(i).label);
            }
            return sb.toString();
        }
    }

    private static final Pattern RECOMMENDED = Pattern.compile("(?i)\\s*[(\\[]\\s*recommended\\s*[)\\]]\\s*$");
    private static final Pattern RULE = Pattern.compile("(?i)(?:don'?t|do not) ask again for\\s+(.+?)\\s*$");

    final boolean approval;
    /** The chip above the text: the question's header, or "Bash · needs approval". */
    @NonNull final String chip;
    @NonNull final String text;
    /** The command or diff of an approval, one entry per line. */
    @NonNull final List<String> command;
    /** What the agent warns about in this request; null when it does not. */
    @Nullable String warning;
    @NonNull final List<Option> options;
    final boolean multi;
    /** Approval roles: indexes into {@link #options}, -1 when the dialog has none. */
    final int allow;
    final int deny;
    final int always;
    @NonNull final List<Integer> extras;
    /** The options ticked now. */
    @NonNull final BitSet selection = new BitSet();
    @NonNull final String signature;
    /**
     * The key of the picker's "Type something." row, when the daemon listed it: a typed answer chooses it first.
     * Null when there is none (a daemon that answers the question through its hook takes the text as it is).
     */
    @Nullable final String otherKey;
    /** The questions of a structured dialog, all shown in one card; empty for the flat dialog of the screen. */
    @NonNull final List<Question> questions;
    /** The question the composer answers (the user tapped its "Other…" row), or -1. */
    int otherTarget = -1;

    private ChatQuestionModel(boolean approval, @NonNull String chip, @NonNull String text,
                              @NonNull List<String> command, @NonNull List<Option> options, boolean multi,
                              int allow, int deny, int always, @NonNull List<Integer> extras,
                              @NonNull String signature, @Nullable String otherKey,
                              @NonNull List<Question> questions) {
        this.questions = questions;
        this.otherKey = otherKey;
        this.approval = approval;
        this.chip = chip;
        this.text = text;
        this.command = command;
        this.options = options;
        this.multi = multi;
        this.allow = allow;
        this.deny = deny;
        this.always = always;
        this.extras = extras;
        this.signature = signature;
    }

    @NonNull
    static ChatQuestionModel from(@NonNull ChatModels.ApprovalDialog d) {
        if (!d.questions.isEmpty()) return structured(d);
        boolean approval = isApproval(d);
        StringBuilder sig = new StringBuilder(approval ? "A" : "Q").append(d.multiSelect ? "m" : "s")
            .append('\u0001').append(d.title).append('\u0001').append(d.question);
        for (String line : d.detail) sig.append('\u0002').append(line);
        for (ChatModels.ApprovalOption o : d.options) {
            sig.append('\u0003').append(o.key).append('\u0004').append(o.label);
        }
        if (d.warning != null) sig.append('\u0005').append(d.warning);
        String signature = sig.toString();
        List<Option> options = new ArrayList<>(d.options.size());
        if (approval) {
            for (ChatModels.ApprovalOption o : d.options) options.add(new Option(o.key, o.label, "", false));
            int always = -1;
            for (int i = 0; i < options.size(); i++) {
                if (isAlways(options.get(i).label)) {
                    always = i;
                    break;
                }
            }
            int allow = -1;
            for (int i = 0; i < options.size() && allow < 0; i++) {
                if (i != always && isAllow(options.get(i).label)) allow = i;
            }
            if (allow < 0) allow = always == 0 && options.size() > 1 ? 1 : 0;
            int deny = -1;
            for (int i = 0; i < options.size() && deny < 0; i++) {
                if (i != allow && i != always && (d.options.get(i).isNegative() || isDeny(options.get(i).label))) {
                    deny = i;
                }
            }
            if (deny < 0) {
                int last = options.size() - 1;
                if (last != allow && last != always) deny = last;
            }
            List<Integer> extras = new ArrayList<>();
            for (int i = 0; i < options.size(); i++) {
                if (i != allow && i != deny && i != always) extras.add(i);
            }
            String chip = d.title == null ? "Needs approval" : toolName(d.title) + " · needs approval";
            ChatQuestionModel model = new ChatQuestionModel(true, chip, d.question, new ArrayList<>(d.detail), options,
                false, allow, deny, always, extras, signature, null, Collections.emptyList());
            model.warning = d.warning;
            return model;
        }
        int preselect = -1;
        String otherKey = null;
        for (ChatModels.ApprovalOption o : d.options) {
            String lower = o.label.toLowerCase(Locale.ROOT);
            // The picker's own "Type something." and "Chat about this" rows: the composer takes their place
            if (lower.startsWith("type something")) {
                otherKey = o.key;
                continue;
            }
            if (lower.startsWith("chat about this")) continue;
            String label = o.label;
            Matcher m = RECOMMENDED.matcher(label);
            boolean recommended = m.find();
            if (recommended) label = label.substring(0, m.start());
            if (o.selected && preselect < 0) preselect = options.size();
            String described = describe(d.detail, o.label);
            options.add(new Option(o.key, label, described.isEmpty() ? describe(d.detail, label) : described,
                recommended));
        }
        if (options.isEmpty()) {
            for (ChatModels.ApprovalOption o : d.options) options.add(new Option(o.key, o.label, "", false));
            otherKey = null;
        }
        ChatQuestionModel model = new ChatQuestionModel(false,
            d.title == null || d.title.isEmpty() ? d.modelChange ? "Model" : "Question" : d.title,
            d.modelChange && !d.detail.isEmpty() ? d.question + "\n" + String.join(" ", d.detail) : d.question,
            Collections.emptyList(), options, d.multiSelect, -1, -1, -1, Collections.emptyList(), signature,
            otherKey, Collections.emptyList());
        int recommendedAt = -1;
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).recommended) {
                if (recommendedAt < 0) recommendedAt = i;
                if (d.multiSelect) model.selection.set(i);
            }
        }
        if (!d.multiSelect) {
            model.selection.set(recommendedAt >= 0 ? recommendedAt : Math.max(0, preselect));
        }
        return model;
    }

    /** All questions of a structured dialog: the recommended options are ticked, the rest is left to the user. */
    @NonNull
    private static ChatQuestionModel structured(@NonNull ChatModels.ApprovalDialog d) {
        StringBuilder sig = new StringBuilder("S");
        List<Question> questions = new ArrayList<>(d.questions.size());
        for (ChatModels.DialogQuestion dq : d.questions) {
            sig.append('\u0001').append(dq.header).append('\u0001').append(dq.question)
                .append(dq.multiSelect ? "\u0002m" : "\u0002s");
            List<Option> options = new ArrayList<>(dq.options.size());
            for (ChatModels.QuestionOption o : dq.options) {
                options.add(new Option(o.key, o.label, o.description, o.recommended));
                sig.append('\u0003').append(o.key).append('\u0004').append(o.label).append('\u0004')
                    .append(o.description);
            }
            Question q = new Question(dq.header, dq.question, dq.multiSelect, options);
            for (int i = 0; i < options.size(); i++) {
                if (!options.get(i).recommended) continue;
                q.selection.set(i);
                if (!dq.multiSelect) break;
            }
            questions.add(q);
        }
        Question first = questions.get(0);
        String chip = first.header.isEmpty() ? "Question" : first.header;
        return new ChatQuestionModel(false, chip, first.text, Collections.emptyList(), first.options, first.multi,
            -1, -1, -1, Collections.emptyList(), sig.toString(), null, questions);
    }

    /** Every question has an answer: Answer is enabled. */
    boolean allAnswered() {
        for (Question q : questions) {
            if (!q.answered()) return false;
        }
        return !questions.isEmpty();
    }

    private boolean othersAnswered(int index) {
        for (int i = 0; i < questions.size(); i++) {
            if (i != index && !questions.get(i).answered()) return false;
        }
        return true;
    }

    /**
     * The question a message from the composer answers: the one whose "Other…" row was tapped; else the only one;
     * else the first without an answer; else the first.
     */
    int composerTarget() {
        if (otherTarget >= 0 && otherTarget < questions.size()) return otherTarget;
        if (questions.size() == 1) return 0;
        for (int i = 0; i < questions.size(); i++) {
            if (!questions.get(i).answered()) return i;
        }
        return 0;
    }

    /**
     * Takes a free-text answer (text and image paths) for question {@code index}; it replaces the ticked options.
     * Returns whether this completes the answers and they should go out at once: the card has one question, or
     * this one was the only one still open.
     */
    boolean setOther(int index, @NonNull String payload) {
        Question q = questions.get(index);
        boolean completes = questions.size() == 1 || (!q.answered() && othersAnswered(index));
        q.other = payload;
        q.selection.clear();
        otherTarget = -1;
        return completes;
    }

    /** Ticks an option of a structured question; a free text of that question is dropped. */
    void choose(int question, int option) {
        Question q = questions.get(question);
        q.other = null;
        if (otherTarget == question) otherTarget = -1;
        if (q.multi) {
            q.selection.flip(option);
        } else {
            q.selection.clear();
            q.selection.set(option);
        }
    }

    /** The {@code answers} of the respond call: per question its option keys or its free text. */
    @NonNull
    JSONArray answersPayload() {
        JSONArray out = new JSONArray();
        try {
            for (int i = 0; i < questions.size(); i++) {
                Question q = questions.get(i);
                JSONObject a = new JSONObject().put("question", i);
                if (q.other != null) {
                    a.put("text", q.other);
                } else {
                    JSONArray keys = new JSONArray();
                    for (int k = q.selection.nextSetBit(0); k >= 0 && k < q.options.size();
                         k = q.selection.nextSetBit(k + 1)) {
                        keys.put(q.options.get(k).key);
                    }
                    a.put("options", keys);
                }
                out.put(a);
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return out;
    }

    /** The line left in the conversation: each answer, "Answered: Apply · Wait for reboots". */
    @NonNull
    String answersSummary() {
        StringBuilder sb = new StringBuilder("Answered: ");
        for (int i = 0; i < questions.size(); i++) {
            if (i > 0) sb.append(" · ");
            sb.append(questions.get(i).answerLine());
        }
        return clip(sb.toString(), 120);
    }

    /** The detail line the daemon wrote for an option, {@code "label: description"}, without its label. */
    @NonNull
    private static String describe(@NonNull List<String> detail, @NonNull String label) {
        String prefix = label + ": ";
        for (String line : detail) {
            if (line.startsWith(prefix)) return line.substring(prefix.length()).trim();
        }
        return "";
    }

    /** An approval offers to allow: its first option says yes or allow, and it is not a list of choices. */
    static boolean isApproval(@NonNull ChatModels.ApprovalDialog d) {
        if (d.multiSelect || d.modelChange || d.options.isEmpty() || !d.questions.isEmpty()) return false;
        return isAllow(d.options.get(0).label) || isAlways(d.options.get(0).label);
    }

    /** A plain yes: neither a refusal nor a permission for later requests too. */
    static boolean isOneTimeAllow(@NonNull String label) {
        return isAllow(label) && !isAlways(label);
    }

    private static boolean isAllow(@NonNull String label) {
        String l = label.toLowerCase(Locale.ROOT);
        return l.startsWith("yes") || l.startsWith("allow") || l.startsWith("approve") || l.startsWith("accept");
    }

    /** "No" on its own or before more words, not "Notes". */
    static boolean isNo(@NonNull String label) {
        return label.regionMatches(true, 0, "no", 0, 2)
            && (label.length() == 2 || !Character.isLetterOrDigit(label.charAt(2)));
    }

    static boolean isDeny(@NonNull String label) {
        String l = label.toLowerCase(Locale.ROOT);
        return l.startsWith("deny") || l.startsWith("reject") || l.startsWith("decline");
    }

    private static boolean isAlways(@NonNull String label) {
        String l = label.toLowerCase(Locale.ROOT);
        return l.contains("ask again") || l.contains("always") || l.contains("allow all")
            || l.contains("this session") || l.contains("for the session");
    }

    /** "Bash command" is the tool Bash; other headings ("Edit file", "Fetch") stand for themselves. */
    @NonNull
    static String toolName(@NonNull String title) {
        String t = title.trim();
        if (t.toLowerCase(Locale.ROOT).endsWith(" command")) t = t.substring(0, t.length() - " command".length());
        return t.isEmpty() ? title : t;
    }

    /** The label of the "always allow" button: the rule the dialog names, else the dialog's own label. */
    @NonNull
    String alwaysLabel() {
        if (always < 0) return "";
        String label = options.get(always).label;
        Matcher m = RULE.matcher(label);
        if (m.find()) return "Always allow “" + m.group(1) + "”";
        return label;
    }

    /** The keys of the ticked options, in list order. */
    @NonNull
    List<String> selectedKeys() {
        List<String> keys = new ArrayList<>();
        for (int i = selection.nextSetBit(0); i >= 0; i = selection.nextSetBit(i + 1)) {
            if (i < options.size()) keys.add(options.get(i).key);
        }
        return keys;
    }

    /** The labels of the ticked options, joined for the summary line. */
    @NonNull
    String selectedLabels() {
        StringBuilder sb = new StringBuilder();
        for (int i = selection.nextSetBit(0); i >= 0; i = selection.nextSetBit(i + 1)) {
            if (i >= options.size()) break;
            if (sb.length() > 0) sb.append(", ");
            sb.append(options.get(i).label);
        }
        return sb.toString();
    }

    /**
     * What a free-text answer sends, the way a normal send delivers a message: the paths of the uploaded images,
     * one per line, then the text.
     */
    @NonNull
    static String freeText(@NonNull String text, @NonNull List<String> imagePaths) {
        List<String> parts = new ArrayList<>(imagePaths);
        if (!text.trim().isEmpty()) parts.add(text.trim());
        return String.join("\n", parts);
    }

    /** The summary line left in the conversation after an answer. */
    @Nullable
    static String clip(@NonNull String s, int max) {
        String one = s.replaceAll("\\s+", " ").trim();
        return one.length() <= max ? one : one.substring(0, max - 1) + "…";
    }
}
