package com.termux.app.chat;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.graphics.Typeface;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** The daemon's highlight runs, the span building and the line a link points at. */
@RunWith(RobolectricTestRunner.class)
public class ChatCodeTest {
    private static final String CONTENT = "class A {\n    int x;\n}\n";

    private static final String JSON = "{\"language\":\"Java\",\"theme\":\"base16-ocean.dark\","
        + "\"background\":\"#2b303b\",\"foreground\":\"#c0c5ce\",\"lines\":["
        + "[[\"class\",\"#b48ead\"],[\" A \"],[\"{\"]],"
        + "[[\"    \"],[\"int\",\"#b48ead\",3],[\" x;\",null,4]],"
        + "[[\"}\"]],[]]}";

    @Test
    public void targetsOfLinks() {
        assertArrayEquals(new int[] {690, 690}, ChatCode.parseTarget("/a/ChatAdapter.java:690"));
        assertArrayEquals(new int[] {12, 20}, ChatCode.parseTarget("src/a.rs:12-20"));
        assertArrayEquals(new int[] {12, 12}, ChatCode.parseTarget("foo.java:12:4"));
        assertArrayEquals(new int[] {10, 10}, ChatCode.parseTarget("file:///x/a.rs#L10"));
        assertArrayEquals(new int[] {10, 20}, ChatCode.parseTarget("a.rs#L10-L20"));
        assertArrayEquals(new int[] {10, 20}, ChatCode.parseTarget("a.rs#L10-20"));
        assertArrayEquals(new int[] {0, 0}, ChatCode.parseTarget("/a/b.txt"));
        assertArrayEquals(new int[] {0, 0}, ChatCode.parseTarget("/a/b.txt:0"));
        assertArrayEquals(new int[] {0, 0}, ChatCode.parseTarget("/a/dir:name/b.txt"));
        // a reversed range is a single line
        assertArrayEquals(new int[] {9, 9}, ChatCode.parseTarget("a.rs:9-3"));
    }

    @Test
    public void parsesTheRunsOfTheDaemon() throws Exception {
        ChatCode.Highlight hl = ChatCode.Highlight.parse(new JSONObject(JSON));
        assertNotNull(hl);
        assertEquals("Java", hl.language);
        assertEquals(0xFF2B303B, hl.background);
        assertEquals(0xFFC0C5CE, hl.foreground);
        assertEquals(4, hl.lines.length);
        assertEquals(0, hl.lines[3].length);
        assertEquals(0xFFB48EAD, hl.lines[0][0].color);
        assertEquals(ChatCode.NO_COLOR, hl.lines[0][1].color);
        assertEquals(3, hl.lines[1][1].flags);
        assertEquals(ChatCode.NO_COLOR, hl.lines[1][2].color);
        assertEquals(4, hl.lines[1][2].flags);
        assertNull(ChatCode.Highlight.parse(new JSONObject("{\"lines\":[]}")));
        assertNull(ChatCode.Highlight.parse(null));
    }

    @Test
    public void builtTextIsExactlyTheFileAndCarriesTheStyles() throws Exception {
        ChatCode.Highlight hl = ChatCode.Highlight.parse(new JSONObject(JSON));
        ChatCode.Built built = ChatCode.build(CONTENT, hl, 0, 0, 0);
        assertEquals(CONTENT, built.text.toString());
        assertArrayEquals(new int[] {0, 10, 21, 23}, built.lineStarts);

        ForegroundColorSpan[] fg = built.text.getSpans(0, built.text.length(), ForegroundColorSpan.class);
        assertEquals(2, fg.length);
        assertEquals(0xFFB48EAD, fg[0].getForegroundColor());
        assertEquals(0, built.text.getSpanStart(fg[0]));
        assertEquals(5, built.text.getSpanEnd(fg[0]));

        StyleSpan[] style = built.text.getSpans(0, built.text.length(), StyleSpan.class);
        assertEquals(1, style.length);
        assertEquals(Typeface.BOLD_ITALIC, style[0].getStyle());
        UnderlineSpan[] underline = built.text.getSpans(0, built.text.length(), UnderlineSpan.class);
        assertEquals(1, underline.length);
        assertEquals(" x;", built.text.subSequence(built.text.getSpanStart(underline[0]),
            built.text.getSpanEnd(underline[0])).toString());
    }

    @Test
    public void aHighlightThatDoesNotMatchTheFileIsIgnored() throws Exception {
        ChatCode.Highlight hl = ChatCode.Highlight.parse(new JSONObject(JSON));
        // same line count, other text
        String other = "class B {\n    int y;\n}\n";
        ChatCode.Built built = ChatCode.build(other, hl, 0, 0, 0);
        assertEquals(other, built.text.toString());
        assertEquals(0, built.text.getSpans(0, built.text.length(), ForegroundColorSpan.class).length);
        // other line count
        built = ChatCode.build("a\nb", hl, 0, 0, 0);
        assertEquals("a\nb", built.text.toString());
    }

    @Test
    public void targetLinesAreTintedWithOrWithoutHighlight() throws Exception {
        String text = "one\ntwo\nthree\nfour";
        for (ChatCode.Highlight hl : new ChatCode.Highlight[] {null}) {
            ChatCode.Built built = ChatCode.build(text, hl, 2, 3, 0x55112233);
            assertEquals(text, built.text.toString());
            BackgroundColorSpan[] bg = built.text.getSpans(0, text.length(), BackgroundColorSpan.class);
            assertEquals(1, bg.length);
            assertEquals("two\nthree", text.substring(built.text.getSpanStart(bg[0]), built.text.getSpanEnd(bg[0])));
            assertEquals(Spanned.SPAN_EXCLUSIVE_EXCLUSIVE, built.text.getSpanFlags(bg[0]));
        }
        // the last line, and a line past the end
        ChatCode.Built last = ChatCode.build(text, null, 4, 9, 0x55112233);
        BackgroundColorSpan[] bg = last.text.getSpans(0, text.length(), BackgroundColorSpan.class);
        assertEquals("four", text.substring(last.text.getSpanStart(bg[0]), last.text.getSpanEnd(bg[0])));
        ChatCode.Built none = ChatCode.build(text, null, 9, 9, 0x55112233);
        assertEquals(0, none.text.getSpans(0, text.length(), BackgroundColorSpan.class).length);
    }

    @Test
    public void lineStartsMatchSplit() {
        assertArrayEquals(new int[] {0}, ChatCode.lineStarts(""));
        assertArrayEquals(new int[] {0, 2, 3}, ChatCode.lineStarts("a\n\nb"));
        assertTrue("a\n".split("\n", -1).length == ChatCode.lineStarts("a\n").length);
    }
}
