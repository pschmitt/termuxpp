package com.termux.terminal;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

/** OSC 99 (kitty), OSC 9 (iTerm2) and OSC 777 (rxvt-unicode) desktop notifications. */
public class DesktopNotificationTest extends TerminalTestCase {

    private static String b64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private TerminalNotification only() {
        assertEquals(1, mOutput.notifications.size());
        return mOutput.notifications.get(0);
    }

    public void testKittyTitleOnly() {
        withTerminalSized(10, 2).enterString("\033]99;;Hello world\033\\");
        TerminalNotification n = only();
        assertNull(n.id);
        assertEquals("Hello world", n.title);
        assertEquals("", n.body);
        assertEquals(TerminalNotification.URGENCY_NORMAL, n.urgency);
        assertEquals(-1, n.expireMs);
        assertTrue(n.focus);
        assertFalse(n.report);
        // Nothing is drawn.
        assertLinesAre("          ", "          ");
    }

    public void testKittyChunksWithBelTerminator() {
        withTerminalSized(10, 2);
        enterString("\033]99;i=build:d=0:u=2:w=5000:f=" + b64("make") + ";Build\007");
        assertEquals(0, mOutput.notifications.size());
        enterString("\033]99;i=build:d=0:p=buttons;Retry\u2028Log\007");
        enterString("\033]99;i=build:p=body;failed with 2 errors\007");
        TerminalNotification n = only();
        assertEquals("build", n.id);
        assertEquals("Build", n.title);
        assertEquals("failed with 2 errors", n.body);
        assertEquals(TerminalNotification.URGENCY_CRITICAL, n.urgency);
        assertEquals(5000, n.expireMs);
        assertEquals("make", n.appName);
        assertEquals(Arrays.asList("Retry", "Log"), n.buttons);
    }

    public void testKittyBase64Payloads() {
        withTerminalSized(10, 2);
        enterString("\033]99;i=x:d=0:e=1;" + b64("Tïtle; with: colons") + "\033\\");
        enterString("\033]99;i=x:e=1:p=body;" + b64("bödy\nline two") + "\033\\");
        TerminalNotification n = only();
        assertEquals("Tïtle; with: colons", n.title);
        assertEquals("bödy\nline two", n.body);
    }

    public void testKittyBodyWithoutTitleBecomesTitle() {
        withTerminalSized(10, 2).enterString("\033]99;p=body;just a body\033\\");
        assertEquals("just a body", only().title);
    }

    public void testKittyEmptyIsIgnored() {
        withTerminalSized(10, 2).enterString("\033]99;;\033\\");
        assertEquals(0, mOutput.notifications.size());
    }

    public void testKittyActionsAndOccasion() {
        withTerminalSized(10, 2).enterString("\033]99;i=a:a=report,-focus:c=1:o=unfocused:u=0;Hi\033\\");
        TerminalNotification n = only();
        assertTrue(n.report);
        assertFalse(n.focus);
        assertTrue(n.closeReport);
        assertEquals(TerminalNotification.OCCASION_UNFOCUSED, n.occasion);
        assertEquals(TerminalNotification.URGENCY_LOW, n.urgency);
    }

    public void testKittyClose() {
        withTerminalSized(10, 2).enterString("\033]99;i=job:p=close;\033\\");
        TerminalNotification n = only();
        assertTrue(n.isClose());
        assertEquals("job", n.id);
        // Closing needs an id.
        mOutput.notifications.clear();
        enterString("\033]99;p=close;\033\\");
        assertEquals(0, mOutput.notifications.size());
    }

    public void testKittyQueryIsAnswered() {
        withTerminalSized(10, 2).enterString("\033]99;i=q1:p=?;\033\\");
        assertEquals(0, mOutput.notifications.size());
        String answer = mOutput.getOutputAndClear();
        assertTrue(answer, answer.startsWith("\033]99;i=q1:p=?;"));
        assertTrue(answer, answer.contains("p=title,body,buttons,icon,close,alive,?"));
        assertTrue(answer, answer.contains(":N=1:"));
        assertTrue(answer, answer.endsWith("\033\\"));
    }

    public void testKittyControlCharactersAreDropped() {
        withTerminalSized(10, 2).enterString("\033]99;e=1;" + b64("a\u0007b\u001bc") + "\033\\");
        assertEquals("abc", only().title);
    }

    public void testKittyInvalidIdIsUnidentified() {
        withTerminalSized(10, 2).enterString("\033]99;i=bad id!;Hi\033\\");
        assertNull(only().id);
    }

    public void testResetDropsPendingChunks() {
        withTerminalSized(10, 2).enterString("\033]99;i=p:d=0;Pending\033\\");
        mTerminal.reset();
        enterString("\033]99;i=p:p=body;after\033\\");
        TerminalNotification n = only();
        assertEquals("after", n.title);
    }

    public void testIterm2() {
        withTerminalSized(10, 2).enterString("\033]9;Long job done\007");
        assertEquals("Long job done", only().title);
    }

    public void testConEmuSubCommandsAreNotNotifications() {
        withTerminalSized(10, 2).enterString("\033]9;4;1;50\007\033]9;9;/home\007");
        assertEquals(0, mOutput.notifications.size());
    }

    public void testUrxvtNotify() {
        withTerminalSized(10, 2).enterString("\033]777;notify;Title;Body; with semicolon\033\\");
        TerminalNotification n = only();
        assertEquals("Title", n.title);
        assertEquals("Body; with semicolon", n.body);
        mOutput.notifications.clear();
        enterString("\033]777;precmd\033\\");
        assertEquals(0, mOutput.notifications.size());
    }

    public void testIconsSoundsTypesAndAppIcon() {
        withTerminalSized(10, 2);
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3, 4, 5};
        String data = Base64.getEncoder().encodeToString(png);
        enterString("\033]99;i=ic:d=0:n=" + b64("dialog-warning") + ":n=" + b64("warn") + ":N=" + b64("org.example.app")
            + ":g=icon-1:s=" + b64("error") + ":t=" + b64("email.arrived") + ":t=" + b64("im") + ";Mail\033\\");
        // Icon data split anywhere in the encoded text, as "chunking after encoding" allows.
        enterString("\033]99;i=ic:d=0:p=icon:e=1;" + data.substring(0, 5) + "\033\\");
        enterString("\033]99;i=ic:p=icon:e=1;" + data.substring(5) + "\033\\");
        TerminalNotification n = only();
        assertEquals(Arrays.asList("dialog-warning", "warn"), n.iconNames);
        assertEquals(Arrays.asList("org.example.app"), n.appIconNames);
        assertEquals("icon-1", n.iconCacheKey);
        assertEquals("error", n.sound);
        assertEquals(Arrays.asList("email.arrived", "im"), n.types);
        assertTrue(Arrays.equals(png, n.iconData));
        assertEquals("Mail", n.title);
    }

    public void testBase64SplitAfterEncodingAndPaddedChunks() {
        withTerminalSized(10, 2);
        String encoded = b64("Hello, wörld");
        enterString("\033]99;i=s:d=0:e=1;" + encoded.substring(0, 7) + "\033\\");
        enterString("\033]99;i=s:d=0:e=1;" + encoded.substring(7) + "\033\\");
        // Chunked before encoding: each chunk carries its own padding.
        enterString("\033]99;i=s:e=1:p=body;" + b64("ab") + b64("cd") + "\033\\");
        TerminalNotification n = only();
        assertEquals("Hello, wörld", n.title);
        assertEquals("abcd", n.body);
    }

    public void testButtonsWithoutReport() {
        withTerminalSized(10, 2).enterString("\033]99;i=b:d=0;Choose\033\\\033]99;i=b:p=buttons;Yes\u2028No\033\\");
        TerminalNotification n = only();
        assertFalse(n.report);
        assertEquals(Arrays.asList("Yes", "No"), n.buttons);
    }

    public void testAliveQuery() {
        withTerminalSized(10, 2).enterString("\033]99;i=q:p=alive;\033\\");
        TerminalNotification n = only();
        assertEquals(TerminalNotification.Kind.ALIVE, n.kind);
        assertEquals("q", n.id);
    }

    public void testIconWithoutTextIsIgnored() {
        withTerminalSized(10, 2).enterString("\033]99;p=icon:e=1;iVBORw0KGgo=\033\\");
        assertEquals(0, mOutput.notifications.size());
    }

    public void testDecodeBase64() {
        assertEquals("hello", TerminalNotification.decodeBase64("aGVsbG8="));
        assertEquals("hello", TerminalNotification.decodeBase64("aGVsbG8"));
        assertNull(TerminalNotification.decodeBase64("not base64!"));
    }
}
