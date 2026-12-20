package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the composer's completion needs without a view: where a word to complete starts ({@code @} for files of the
 * working directory, {@code /} for commands and skills), what the daemon's {@code /complete} answers look like,
 * the text a choice puts into the field and the translation between what the field shows ({@code /skill}) and what
 * Codex wants in its prompt ({@code $skill}).
 */
final class ChatCompletion {
    private ChatCompletion() { }

    static final int KIND_FILE = 0;
    static final int KIND_COMMAND = 1;

    /** The word under the caret that asks for a completion. */
    static final class Trigger {
        final int kind;
        /** Where the word starts (at its {@code @} or {@code /}). */
        final int start;
        /** Where the word ends: the end of the run of non-blanks that holds the caret. */
        final int end;
        /** What was typed after the sigil, up to the caret. */
        @NonNull final String query;
        /** A {@code /} word that is not at the very start of the prompt: only skills are offered. */
        final boolean skillsOnly;

        Trigger(int kind, int start, int end, @NonNull String query, boolean skillsOnly) {
            this.kind = kind;
            this.start = start;
            this.end = end;
            this.query = query;
            this.skillsOnly = skillsOnly;
        }

        boolean sameAs(@Nullable Trigger other) {
            return other != null && other.kind == kind && other.start == start && other.query.equals(query)
                && other.skillsOnly == skillsOnly;
        }
    }

    /**
     * The trigger at the caret, or null. A word is a run of non-blanks: {@code @} completes only as the first
     * character of a word ({@code me@host} does not), {@code /} only at the very start of the prompt (commands and
     * skills) or after blanks (skills only), and a path like {@code /usr/bin} gets the commands list too, which
     * simply has no match.
     */
    @Nullable
    static Trigger detect(@NonNull CharSequence text, int caret) {
        if (caret < 0 || caret > text.length()) return null;
        int start = caret;
        while (start > 0 && !Character.isWhitespace(text.charAt(start - 1))) start--;
        if (start >= caret) return null;
        char sigil = text.charAt(start);
        if (sigil != '@' && sigil != '/') return null;
        int end = caret;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end))) end++;
        String query = text.subSequence(start + 1, caret).toString();
        if (sigil == '@') return new Trigger(KIND_FILE, start, end, query, false);
        boolean atStart = isBlank(text, 0, start);
        return new Trigger(KIND_COMMAND, start, end, query, !atStart);
    }

    private static boolean isBlank(CharSequence text, int from, int to) {
        for (int i = from; i < to; i++) {
            if (!Character.isWhitespace(text.charAt(i))) return false;
        }
        return true;
    }

    /** A file or directory of the conversation's working directory. */
    static final class FileEntry {
        /** Relative to the working directory; directories end in {@code /}. */
        @NonNull final String path;
        final boolean dir;

        FileEntry(@NonNull String path, boolean dir) {
            this.path = path;
            this.dir = dir;
        }
    }

    /** A slash command or skill of the agent. */
    static final class CommandEntry {
        @NonNull final String name;
        @NonNull final String description;
        /** {@code skill}, {@code command} or {@code builtin}. */
        @NonNull final String kind;
        /** What the agent understands in a prompt: {@code /compact}, Codex's {@code $skill}. */
        @NonNull final String insert;

        CommandEntry(@NonNull String name, @NonNull String description, @NonNull String kind,
                     @NonNull String insert) {
            this.name = name;
            this.description = description;
            this.kind = kind;
            this.insert = insert;
        }

        boolean isSkill() {
            return "skill".equals(kind);
        }

        /** Codex's skills: a single word with a sigil other than the slash. */
        boolean isDollarSkill() {
            return insert.startsWith("$") && insert.indexOf(' ') < 0;
        }
    }

    @NonNull
    static List<FileEntry> parseFiles(@Nullable JSONArray array) {
        List<FileEntry> out = new ArrayList<>();
        if (array == null) return out;
        for (int i = 0; i < array.length(); i++) {
            JSONObject o = array.optJSONObject(i);
            if (o == null) continue;
            String path = o.optString("path", "");
            if (path.isEmpty()) continue;
            out.add(new FileEntry(path, o.optBoolean("dir", path.endsWith("/"))));
        }
        return out;
    }

    @NonNull
    static List<CommandEntry> parseCommands(@Nullable JSONArray array) {
        List<CommandEntry> out = new ArrayList<>();
        if (array == null) return out;
        for (int i = 0; i < array.length(); i++) {
            JSONObject o = array.optJSONObject(i);
            if (o == null) continue;
            String name = o.optString("name", "");
            if (name.isEmpty()) continue;
            String insert = o.optString("insert", "");
            if (insert.isEmpty()) insert = "/" + name;
            out.add(new CommandEntry(name, o.optString("description", ""), o.optString("kind", "command"),
                insert));
        }
        return out;
    }

    /** The result of choosing an entry: replace {@code [from, to)} with {@code insert}, caret at {@code caret}. */
    static final class Edit {
        final int from;
        final int to;
        @NonNull final String insert;
        final int caret;
        /** The completion goes on: a directory was chosen and its content is the next list. */
        final boolean drill;

        Edit(int from, int to, @NonNull String insert, int caret, boolean drill) {
            this.from = from;
            this.to = to;
            this.insert = insert;
            this.caret = caret;
            this.drill = drill;
        }

        /** The text after the edit. */
        @NonNull
        String applyTo(@NonNull CharSequence text) {
            return text.subSequence(0, from) + insert + text.subSequence(to, text.length());
        }
    }

    /**
     * Puts {@code replacement} where the trigger's word is. A blank follows it (the one in the text is reused)
     * unless {@code drill}: choosing a directory keeps the word open for the next level.
     */
    @NonNull
    static Edit replace(@NonNull CharSequence text, @NonNull Trigger trigger, @NonNull String replacement,
                        boolean drill) {
        if (drill) {
            return new Edit(trigger.start, trigger.end, replacement, trigger.start + replacement.length(), true);
        }
        boolean blank = trigger.end < text.length() && Character.isWhitespace(text.charAt(trigger.end));
        String insert = blank ? replacement : replacement + " ";
        return new Edit(trigger.start, trigger.end, insert, trigger.start + replacement.length() + 1, false);
    }

    /** What choosing a file puts into the field. */
    @NonNull
    static Edit chooseFile(@NonNull CharSequence text, @NonNull Trigger trigger, @NonNull FileEntry file) {
        return replace(text, trigger, "@" + file.path, file.dir);
    }

    /**
     * What choosing a command or skill puts into the field. The entry's {@code insert} goes in as is, except for
     * Codex's {@code $skill}: the field shows {@code /skill} (and {@link #toAgent} makes it {@code $skill} on the
     * way out) unless a command of the same name exists, where the slash word would mean the command.
     */
    @NonNull
    static Edit chooseCommand(@NonNull CharSequence text, @NonNull Trigger trigger, @NonNull CommandEntry entry,
                              boolean nameTaken) {
        String shown = entry.isDollarSkill() && !nameTaken ? "/" + entry.name : entry.insert;
        return replace(text, trigger, shown, false);
    }

    private static final Pattern SLASH_WORD = Pattern.compile("(^|\\s)/([A-Za-z0-9_.:-]+)(?=\\s|$)");
    private static final Pattern DOLLAR_WORD = Pattern.compile("(^|\\s)\\$([A-Za-z0-9_.:-]+)(?=\\s|$)");

    /**
     * The prompt in the agent's syntax: every {@code /name} word whose name is a Codex skill in {@code dollar}
     * (name to its insert text, only the unambiguous ones) becomes {@code $name}.
     */
    @NonNull
    static String toAgent(@NonNull String text, @NonNull Map<String, String> dollar) {
        if (dollar.isEmpty() || text.indexOf('/') < 0) return text;
        Matcher m = SLASH_WORD.matcher(text);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (m.find()) {
            String insert = dollar.get(m.group(2));
            if (insert == null) continue;
            out.append(text, last, m.start()).append(m.group(1)).append(insert);
            last = m.end();
        }
        return last == 0 ? text : out.append(text, last, text.length()).toString();
    }

    /** The reverse for what the pane shows: {@code $name} words of known Codex skills are shown as {@code /name}. */
    @NonNull
    static String fromAgent(@NonNull String text, @NonNull Map<String, String> dollar) {
        if (dollar.isEmpty() || text.indexOf('$') < 0) return text;
        Matcher m = DOLLAR_WORD.matcher(text);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (m.find()) {
            String insert = dollar.get(m.group(2));
            if (insert == null || !insert.equals("$" + m.group(2))) continue;
            out.append(text, last, m.start()).append(m.group(1)).append('/').append(m.group(2));
            last = m.end();
        }
        return last == 0 ? text : out.append(text, last, text.length()).toString();
    }
}
