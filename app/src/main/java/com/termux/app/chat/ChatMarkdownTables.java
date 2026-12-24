package com.termux.app.chat;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Splits an agent reply into prose, GitHub-flavoured Markdown tables, fenced code blocks and formulas with lines
 * of their own, so the Chat View can draw each table and formula in its own horizontal scroller and each code
 * block with a copy button. A table inside a fence stays code. A fence inside a quote or nested deep in a list stays in its prose.
 */
final class ChatMarkdownTables {
    private ChatMarkdownTables() { }

    /** Column alignment taken from the delimiter row. */
    static final int LEFT = 0, CENTER = 1, RIGHT = 2;

    /** One block of a reply: prose when {@link #header} is null, a table otherwise. */
    static final class Block {
        /** The Markdown source of the block, exactly as written (tables keep their pipes). */
        @NonNull final String source;
        final List<String> header;
        final int[] align;
        final List<List<String>> rows;
        /** The code between the fences, without them; null when the block is something else. */
        String code;
        /** What follows the opening fence ({@code kotlin}); empty when nothing does. */
        @NonNull String language = "";
        /** The fence has its end: the code is complete, not still being written. */
        boolean closed;
        /** The LaTeX of a formula that stands on its own ({@code $$…$$}, {@code \[…\]}); null otherwise. */
        String math;

        /** A fenced code block. */
        static Block code(@NonNull String source, @NonNull String language, @NonNull String code) {
            Block block = new Block(source, null, null, null);
            block.language = language;
            block.code = code;
            return block;
        }

        /** A formula on lines of its own. */
        static Block math(@NonNull String source, @NonNull String latex) {
            Block block = new Block(source, null, null, null);
            block.math = latex;
            return block;
        }

        Block(@NonNull String source, List<String> header, int[] align, List<List<String>> rows) {
            this.source = source;
            this.header = header;
            this.align = align;
            this.rows = rows;
        }

        boolean isTable() {
            return header != null;
        }

        boolean isCode() {
            return code != null;
        }

        boolean isMath() {
            return math != null;
        }

        boolean isMermaid() {
            return isCode() && closed && "mermaid".equalsIgnoreCase(language) && !code.trim().isEmpty();
        }
    }

    /** An opening fence that belongs to the reply itself or to a list item of the first level. */
    private static final Pattern FENCE = Pattern.compile("^( {0,3})(`{3,}|~{3,})\\s*([^`]*)$");
    private static final Pattern DELIMITER_CELL = Pattern.compile("^\\s*:?-+:?\\s*$");

    @NonNull
    static List<Block> split(@NonNull String markdown) {
        List<Block> blocks = new ArrayList<>();
        if (markdown.indexOf('|') < 0 && !markdown.contains("```") && !markdown.contains("~~~")
            && !markdown.contains("$$") && !markdown.contains("\\[")) {
            blocks.add(new Block(markdown, null, null, null));
            return blocks;
        }
        String[] lines = markdown.split("\n", -1);
        StringBuilder prose = new StringBuilder();
        boolean inFence = false;
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            String trimmed = line.trim();
            Matcher fence = inFence ? null : FENCE.matcher(line);
            if (fence != null && fence.matches()) {
                int indent = fence.group(1).length();
                String mark = fence.group(2);
                int end = i + 1;
                StringBuilder code = new StringBuilder();
                // A fence that is still being written goes on to the end
                while (end < lines.length && !closes(lines[end], mark)) {
                    if (end > i + 1) code.append('\n');
                    code.append(withoutIndent(lines[end], indent));
                    end++;
                }
                if (prose.length() > 0) {
                    String before = trimNewlines(prose.toString());
                    if (!before.isEmpty()) blocks.add(new Block(before, null, null, null));
                    prose.setLength(0);
                }
                StringBuilder src = new StringBuilder();
                for (int k = i; k <= end && k < lines.length; k++) src.append(k > i ? "\n" : "").append(lines[k]);
                String info = fence.group(3).trim();
                int space = info.indexOf(' ');
                String language = space < 0 ? info : info.substring(0, space);
                if (end < lines.length && "math".equalsIgnoreCase(language) && code.toString().trim().length() > 0) {
                    blocks.add(Block.math(src.toString(), code.toString().trim()));
                } else {
                    Block block = Block.code(src.toString(), language, code.toString());
                    block.closed = end < lines.length;
                    blocks.add(block);
                }
                i = end + 1;
                continue;
            }
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) inFence = !inFence;
            int mathEnd = inFence ? -1 : mathEnd(lines, i);
            if (mathEnd >= 0) {
                String before = trimNewlines(prose.toString());
                if (!before.isEmpty()) blocks.add(new Block(before, null, null, null));
                prose.setLength(0);
                StringBuilder src = new StringBuilder();
                for (int k = i; k <= mathEnd; k++) src.append(k > i ? "\n" : "").append(lines[k]);
                blocks.add(Block.math(src.toString(), ChatMath.body(src.toString())));
                i = mathEnd + 1;
                continue;
            }
            if (!inFence && i + 1 < lines.length && line.indexOf('|') >= 0 && isDelimiterRow(lines[i + 1])) {
                List<String> header = cells(line);
                List<String> delim = cells(lines[i + 1]);
                if (header.size() == delim.size() && !header.isEmpty()) {
                    int[] align = new int[delim.size()];
                    for (int c = 0; c < align.length; c++) {
                        String d = delim.get(c).trim();
                        boolean l = d.startsWith(":"), r = d.endsWith(":");
                        align[c] = l && r ? CENTER : r ? RIGHT : LEFT;
                    }
                    int end = i + 2;
                    List<List<String>> rows = new ArrayList<>();
                    while (end < lines.length && lines[end].trim().length() > 0 && lines[end].indexOf('|') >= 0) {
                        List<String> cells = cells(lines[end]);
                        List<String> fixed = new ArrayList<>(header.size());
                        for (int c = 0; c < header.size(); c++) fixed.add(c < cells.size() ? cells.get(c) : "");
                        rows.add(fixed);
                        end++;
                    }
                    if (prose.length() > 0) {
                        blocks.add(new Block(trimNewlines(prose.toString()), null, null, null));
                        prose.setLength(0);
                    }
                    StringBuilder src = new StringBuilder();
                    for (int k = i; k < end; k++) src.append(k > i ? "\n" : "").append(lines[k]);
                    blocks.add(new Block(src.toString(), header, align, rows));
                    i = end;
                    continue;
                }
            }
            if (prose.length() > 0 || i > 0) prose.append('\n');
            prose.append(line);
            i++;
        }
        if (prose.length() > 0 || blocks.isEmpty()) {
            String rest = trimNewlines(prose.toString());
            if (!rest.isEmpty() || blocks.isEmpty()) blocks.add(new Block(rest, null, null, null));
        }
        return blocks;
    }

    /**
     * The last line of the formula that begins with line {@code i} and has its lines for itself; -1 when none
     * does. One that is still being written is prose until its end is there.
     */
    private static int mathEnd(@NonNull String[] lines, int i) {
        String first = lines[i].trim();
        String close = first.startsWith("$$") ? "$$" : first.startsWith("\\[") ? "\\]" : null;
        if (close == null || lines[i].startsWith("    ")) return -1;
        int length = 0;
        for (int k = i; k < lines.length; k++) {
            String line = k == i ? first.substring(2) : lines[k].trim();
            length += line.length();
            if (k > i && line.isEmpty() || length > ChatMath.MOST_CHARS) return -1;
            int at = line.indexOf(close);
            if (at < 0) continue;
            // Text after it: the formula is part of a sentence
            boolean alone = at == line.length() - 2 && length > 2;
            if (!alone || "\\]".equals(close) && ChatMath.onlyWords(ChatMath.body(first))) return -1;
            return k;
        }
        return -1;
    }

    private static boolean closes(@NonNull String line, @NonNull String mark) {
        String t = line.trim();
        if (t.length() < mark.length()) return false;
        for (int i = 0; i < t.length(); i++) if (t.charAt(i) != mark.charAt(0)) return false;
        return true;
    }

    private static String withoutIndent(@NonNull String line, int indent) {
        int n = 0;
        while (n < indent && n < line.length() && line.charAt(n) == ' ') n++;
        return line.substring(n);
    }

    private static String trimNewlines(String s) {
        int a = 0, b = s.length();
        while (a < b && s.charAt(a) == '\n') a++;
        while (b > a && s.charAt(b - 1) == '\n') b--;
        return s.substring(a, b);
    }

    static boolean isDelimiterRow(@NonNull String line) {
        if (line.indexOf('-') < 0) return false;
        List<String> cells = cells(line);
        if (cells.isEmpty()) return false;
        for (String c : cells) {
            if (!DELIMITER_CELL.matcher(c).matches()) return false;
        }
        return line.indexOf('|') >= 0 || cells.size() > 1;
    }

    /** Splits a row on unescaped pipes outside inline code; outer pipes are optional. */
    @NonNull
    static List<String> cells(@NonNull String row) {
        String s = row.trim();
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean code = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\\' && i + 1 < s.length() && s.charAt(i + 1) == '|') {
                cur.append('|');
                i++;
            } else if (ch == '`') {
                code = !code;
                cur.append(ch);
            } else if (ch == '|' && !code) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        out.add(cur.toString());
        if (s.startsWith("|") && !out.isEmpty()) out.remove(0);
        if (s.endsWith("|") && !s.endsWith("\\|") && !out.isEmpty()) out.remove(out.size() - 1);
        for (int i = 0; i < out.size(); i++) out.set(i, out.get(i).trim());
        return out;
    }
}
