package com.termux.app.chat;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The rows of a unified diff and the counts the diff panel's title bar shows. */
public class ChatDiffTest {
    private static final String DIFF = "diff --git a/src/A.java b/src/A.java\n"
        + "index 1111111..2222222 100644\n"
        + "--- a/src/A.java\n"
        + "+++ b/src/A.java\n"
        + "@@ -1,3 +1,4 @@ class A {\n"
        + " one\n"
        + "-two\n"
        + "+TWO\n"
        + "+three\n"
        + " four\n"
        + "diff --git a/new.txt b/new.txt\n"
        + "new file mode 100644\n"
        + "index 0000000..3333333\n"
        + "--- /dev/null\n"
        + "+++ b/new.txt\n"
        + "@@ -0,0 +1,2 @@\n"
        + "+a\n"
        + "+-- not a header\n"
        + "\\ No newline at end of file\n";

    @Test
    public void countsPerFileAndInTotal() {
        ChatDiff d = ChatDiff.parse(DIFF);
        assertEquals(2, d.files);
        assertEquals(4, d.adds);
        assertEquals(1, d.dels);
        ChatDiff.Row a = d.rows.get(0);
        assertEquals(ChatDiff.FILE, a.type);
        assertEquals("src/A.java", a.text);
        assertEquals(2, a.adds);
        assertEquals(1, a.dels);
        // file, hunk, 5 lines, file, hunk, 2 lines, note
        assertEquals(12, d.rows.size());
        assertEquals(ChatDiff.HUNK, d.rows.get(1).type);
        assertEquals(ChatDiff.CONTEXT, d.rows.get(2).type);
        assertEquals(ChatDiff.DEL, d.rows.get(3).type);
        assertEquals("two", d.rows.get(3).text);
        assertEquals(ChatDiff.ADD, d.rows.get(4).type);
        ChatDiff.Row b = d.rows.get(7);
        assertEquals("new.txt", b.text);
        assertEquals(2, b.adds);
        // A removed or added line that looks like a file header is still a line inside a hunk
        assertEquals("-- not a header", d.rows.get(10).text);
        assertEquals(ChatDiff.NOTE, d.rows.get(11).type);
    }

    @Test
    public void emptyDiffHasNoFiles() {
        ChatDiff d = ChatDiff.parse("");
        assertEquals(0, d.files);
        assertEquals(0, d.rows.size());
    }

    @Test
    public void aPlainUnifiedDiffIsOneFile() {
        ChatDiff d = ChatDiff.parse("--- a.txt\n+++ a.txt\n@@ -1 +1 @@\n-x\n+y\n");
        assertEquals(1, d.files);
        assertEquals("a.txt", d.rows.get(0).text);
        assertEquals(1, d.adds);
        assertEquals(1, d.dels);
    }
}
