package com.termux.view;

import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalOutput;
import com.termux.terminal.TerminalSession;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;

/** When {@link TerminalView} tells a program that asked for it (DECSET 1004) about its focus. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class TerminalViewFocusTest {

    private static final String IN = "\033[I", OUT = "\033[O";

    private final StringBuilder mOutput = new StringBuilder();
    private TerminalView mView;

    @Before
    public void setUp() {
        mView = new TerminalView(RuntimeEnvironment.getApplication(), null);
        mView.mEmulator = new TerminalEmulator(new TerminalOutput() {
            @Override public void write(byte[] data, int offset, int count) {
                mOutput.append(new String(data, offset, count, StandardCharsets.UTF_8));
            }
            @Override public void titleChanged(String oldTitle, String newTitle) {}
            @Override public void onCopyTextToClipboard(String text) {}
            @Override public void onPasteTextFromClipboard() {}
            @Override public void onBell() {}
            @Override public void onColorsChanged() {}
        }, 20, 6, 12, 24, 100, null);
        byte[] enable = "\033[?1004h".getBytes(StandardCharsets.UTF_8);
        mView.mEmulator.append(enable, enable.length);
    }

    private void assertReported(String expected) {
        assertEquals(expected, mOutput.toString());
        mOutput.setLength(0);
    }

    @Test
    public void followsTheWindowFocus() {
        mView.onWindowFocusChanged(true);
        assertReported(IN);
        mView.onWindowFocusChanged(true);
        assertReported("");
        mView.onWindowFocusChanged(false);
        assertReported(OUT);
    }

    @Test
    public void hasNoFocusWhileCovered() {
        mView.onWindowFocusChanged(true);
        assertReported(IN);
        mView.setCovered(true);
        assertReported(OUT);
        // Leaving the app and coming back to the Chat View
        mView.onWindowFocusChanged(false);
        mView.onWindowFocusChanged(true);
        assertReported("");
        mView.setCovered(false);
        assertReported(IN);
    }

    @Test
    public void switchingSessionsTakesTheFocusFromTheOldOne() {
        mView.onWindowFocusChanged(true);
        assertReported(IN);
        mView.attachSession(new TerminalSession("/bin/sh", "/", new String[0], new String[0], null, null));
        assertReported(OUT);
    }

    @Test
    public void detachingTakesTheFocus() {
        mView.onWindowFocusChanged(true);
        assertReported(IN);
        mView.onDetachedFromWindow();
        assertReported(OUT);
    }
}
