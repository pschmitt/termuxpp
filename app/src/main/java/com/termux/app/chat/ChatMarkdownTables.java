package com.termux.app.chat;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Splits an agent reply into prose and GitHub-flavoured Markdown table blocks, so the Chat View can
 * draw each table in its own horizontally scrollable grid instead of squeezing it into the bubble.
 * Fenced code blocks are skipped, so a table inside a fence stays code.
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

        Block(@NonNull String source, List<String> header, int[] align, List<List<String>> rows) {
            this.source = source;
            this.header = header;
            this.align = align;
            this.rows = rows;
        }

        boolean isTable() {
            return header != null;
        }
    }

    private static final Pattern DELIMITER_CELL = Pattern.compile("^\\s*:?-+:?\\s*$");

    @NonNull
    static List<Block> split(@NonNull String markdown) {
        List<Block> blocks = new ArrayList<>();
        if (markdown.indexOf('|') < 0) {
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
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) inFence = !inFence;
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
            blocks.add(new Block(trimNewlines(prose.toString()), null, null, null));
        }
        return blocks;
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
