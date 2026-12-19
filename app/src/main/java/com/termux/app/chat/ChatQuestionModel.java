package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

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

    private static final Pattern RECOMMENDED = Pattern.compile("(?i)\\s*[(\\[]\\s*recommended\\s*[)\\]]\\s*$");
    private static final Pattern RULE = Pattern.compile("(?i)(?:don'?t|do not) ask again for\\s+(.+?)\\s*$");

    final boolean approval;
    /** The chip above the text: the question's header, or "Bash · needs approval". */
    @NonNull final String chip;
    @NonNull final String text;
    /** The command or diff of an approval, one entry per line. */
    @NonNull final List<String> command;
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

    private ChatQuestionModel(boolean approval, @NonNull String chip, @NonNull String text,
                              @NonNull List<String> command, @NonNull List<Option> options, boolean multi,
                              int allow, int deny, int always, @NonNull List<Integer> extras,
                              @NonNull String signature, @Nullable String otherKey) {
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
        boolean approval = isApproval(d);
        StringBuilder sig = new StringBuilder(approval ? "A" : "Q").append(d.multiSelect ? "m" : "s")
            .append('\u0001').append(d.title).append('\u0001').append(d.question);
        for (String line : d.detail) sig.append('\u0002').append(line);
        for (ChatModels.ApprovalOption o : d.options) {
            sig.append('\u0003').append(o.key).append('\u0004').append(o.label);
        }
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
            return new ChatQuestionModel(true, chip, d.question, new ArrayList<>(d.detail), options, false,
                allow, deny, always, extras, signature, null);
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
            d.title == null || d.title.isEmpty() ? "Question" : d.title, d.question,
            Collections.emptyList(), options, d.multiSelect, -1, -1, -1, Collections.emptyList(), signature,
            otherKey);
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
        if (d.multiSelect || d.options.isEmpty()) return false;
        return isAllow(d.options.get(0).label) || isAlways(d.options.get(0).label);
    }

    private static boolean isAllow(@NonNull String label) {
        String l = label.toLowerCase(Locale.ROOT);
        return l.startsWith("yes") || l.startsWith("allow") || l.startsWith("approve") || l.startsWith("accept");
    }

    private static boolean isDeny(@NonNull String label) {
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
