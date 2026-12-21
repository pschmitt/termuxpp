package com.termux.app.chat;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;

/**
 * A unified diff (the text of {@code git diff}) split into the rows a diff panel shows: a header row per file
 * with its +/- counts, hunk headers, and the added, removed and context lines. The metadata before the first
 * hunk of a file ({@code index}, mode and similarity lines, {@code ---} and {@code +++}) is not shown.
 */
final class ChatDiff {
    static final int FILE = 0;
    static final int HUNK = 1;
    static final int ADD = 2;
    static final int DEL = 3;
    static final int CONTEXT = 4;
    static final int NOTE = 5;

    static final class Row {
        final int type;
        @NonNull final String text;
        /** A file row's counts. */
        final int adds;
        final int dels;

        Row(int type, @NonNull String text, int adds, int dels) {
            this.type = type;
            this.text = text;
            this.adds = adds;
            this.dels = dels;
        }
    }

    final List<Row> rows = new ArrayList<>();
    int files;
    int adds;
    int dels;

    private ChatDiff() { }

    @NonNull
    static ChatDiff parse(@NonNull String text) {
        ChatDiff d = new ChatDiff();
        String name = null;
        int fileRow = -1;
        int fileAdds = 0;
        int fileDels = 0;
        boolean inHunk = false;
        int start = 0;
        int n = text.length();
        while (start < n) {
            int end = text.indexOf('\n', start);
            if (end < 0) end = n;
            String line = text.substring(start, end);
            start = end + 1;
            if (line.startsWith("diff ")) {
                d.closeFile(fileRow, name, fileAdds, fileDels);
                name = nameOf(line);
                fileRow = d.rows.size();
                d.rows.add(new Row(FILE, name, 0, 0));
                d.files++;
                fileAdds = 0;
                fileDels = 0;
                inHunk = false;
            } else if (line.startsWith("@@")) {
                if (fileRow < 0) {
                    // A diff without "diff " headers (plain `diff -u`): one anonymous file
                    fileRow = d.rows.size();
                    d.rows.add(new Row(FILE, "", 0, 0));
                    d.files++;
                }
                inHunk = true;
                d.rows.add(new Row(HUNK, line, 0, 0));
            } else if (!inHunk) {
                if (line.startsWith("+++ ")) {
                    String f = line.substring(4);
                    if (!f.equals("/dev/null") && f.startsWith("b/")) name = f.substring(2);
                    else if (!f.equals("/dev/null")) name = f;
                    if (fileRow >= 0) d.rows.set(fileRow, new Row(FILE, name == null ? "" : name, 0, 0));
                } else if (line.startsWith("--- ") && name == null) {
                    name = line.substring(4);
                }
            } else if (line.startsWith("+")) {
                d.rows.add(new Row(ADD, line.substring(1), 0, 0));
                fileAdds++;
                d.adds++;
            } else if (line.startsWith("-")) {
                d.rows.add(new Row(DEL, line.substring(1), 0, 0));
                fileDels++;
                d.dels++;
            } else if (line.startsWith("\\")) {
                d.rows.add(new Row(NOTE, line, 0, 0));
            } else if (!(line.isEmpty() && end >= n)) {
                d.rows.add(new Row(CONTEXT, line.isEmpty() ? "" : line.substring(1), 0, 0));
            }
        }
        d.closeFile(fileRow, name, fileAdds, fileDels);
        return d;
    }

    private void closeFile(int row, String name, int fileAdds, int fileDels) {
        if (row >= 0) rows.set(row, new Row(FILE, name == null ? "" : name, fileAdds, fileDels));
    }

    /** {@code diff --git a/x b/x} gives {@code x}. */
    @NonNull
    private static String nameOf(@NonNull String header) {
        int b = header.lastIndexOf(" b/");
        if (b >= 0) return header.substring(b + 3);
        int sp = header.lastIndexOf(' ');
        return sp >= 0 ? header.substring(sp + 1) : header;
    }
}
