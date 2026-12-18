package com.termux.app.terminal;

import org.junit.Assert;
import org.junit.Test;

public class TerminalFilePathsTest {

    /** The path found at the first character of {@code needle} in {@code text}, or at its last one. */
    private static String at(String text, String needle) {
        return TerminalFilePaths.findPathAtOffset(text, text.indexOf(needle));
    }

    @Test
    public void findsAbsoluteHomeAndRelativePaths() {
        Assert.assertEquals("/var/log/syslog", at("see /var/log/syslog now", "/var"));
        Assert.assertEquals("/tmp/out.log", at("wrote /tmp/out.log", "out"));
        Assert.assertEquals("~/.config/app/config.yaml", at("edit ~/.config/app/config.yaml", "config.y"));
        Assert.assertEquals("src/main.rs", at("in src/main.rs here", "main"));
        Assert.assertEquals("./run.sh", at("run ./run.sh", "run.sh"));
        Assert.assertEquals("../x/y.txt", at("cat ../x/y.txt", "y.txt"));
        Assert.assertEquals("/etc/hosts", at("cat /etc/hosts", "hosts"));
        Assert.assertEquals("~/.config/a", at("~/.config/a", "~"));
    }

    @Test
    public void keepsLineSuffixes() {
        Assert.assertEquals("src/a.rs:42", at("src/a.rs:42", "src"));
        Assert.assertEquals("src/a.rs:42:7", at("error in src/a.rs:42:7: boom", "a.rs"));
        Assert.assertEquals("src/a.rs:10-20", at("src/a.rs:10-20", "10"));
        Assert.assertEquals("/tmp/a.txt#L10-L20", at("/tmp/a.txt#L10-L20", "#L"));
        Assert.assertEquals("/tmp/a.txt#L5", at("/tmp/a.txt#L5", "5"));
    }

    @Test
    public void stripsWhatSurroundsAPath() {
        Assert.assertEquals("src/a.rs", at("(src/a.rs)", "a.rs"));
        Assert.assertEquals("src/a.rs", at("`src/a.rs`", "src"));
        Assert.assertEquals("src/a.rs", at("\"src/a.rs\",", "a.rs"));
        Assert.assertEquals("src/a.rs", at("│ src/a.rs │", "src"));
        Assert.assertEquals("src/a.rs:3", at("see src/a.rs:3.", "src"));
        Assert.assertEquals("/tmp/a.txt", at("file:///tmp/a.txt", "tmp"));
    }

    @Test
    public void aTapOutsideThePathFindsNothing() {
        String text = "open src/a.rs please";
        Assert.assertNull(TerminalFilePaths.findPathAtOffset(text, 0));
        Assert.assertNull(TerminalFilePaths.findPathAtOffset(text, text.indexOf(' ')));
        Assert.assertNull(TerminalFilePaths.findPathAtOffset(text, text.indexOf("please")));
        Assert.assertNull(TerminalFilePaths.findPathAtOffset("(src/a.rs)", 0));
        Assert.assertNull(TerminalFilePaths.findPathAtOffset(text, -1));
        Assert.assertNull(TerminalFilePaths.findPathAtOffset(text, text.length()));
    }

    @Test
    public void textThatIsNotAPath() {
        for (String text : new String[] {
            "/clear", "/model", "and/or", "1/2", "10.0.0.1/24", "2026/12/18", "a/b", "foo.txt", "v1.2.3",
            "e.g.", "https://example.com/a/b.html", "http://x.org/index.html:80", "ssh://host/tmp/x.txt",
            "/", "~/", "//", "a//b.txt", "$HOME/a.txt", "src/*.rs", "key=value/", "user@host:/tmp/a.txt",
            "12:30", "->", "..", "../",
        }) {
            Assert.assertNull(text, at(text, text.substring(text.length() - 1)));
            Assert.assertNull(text, TerminalFilePaths.findPathAtOffset(text, 0));
        }
    }

    @Test
    public void isPathChecksTheWholeText() {
        Assert.assertTrue(TerminalFilePaths.isPath("docs/en/terminal-settings.md"));
        Assert.assertTrue(TerminalFilePaths.isPath("/usr/lib/libc.so.6"));
        Assert.assertFalse(TerminalFilePaths.isPath("src/a.rs extra"));
        Assert.assertFalse(TerminalFilePaths.isPath("src/a.rs:"));
        Assert.assertFalse(TerminalFilePaths.isPath(""));
    }
}
