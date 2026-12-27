package com.termux.terminal;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;

/** OSC 52 with the real {@link android.util.Base64}, which plain unit tests do not have. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class ClipboardSequenceTest {

    private final List<String> mCopied = new ArrayList<>();

    private final TerminalEmulator mTerminal = new TerminalEmulator(new TerminalOutput() {
        @Override public void write(byte[] data, int offset, int count) {}
        @Override public void titleChanged(String oldTitle, String newTitle) {}
        @Override public void onCopyTextToClipboard(String text) { mCopied.add(text); }
        @Override public void onPasteTextFromClipboard() {}
        @Override public void onBell() {}
        @Override public void onColorsChanged() {}
    }, 10, 5, 12, 24, 100, null);

    private void enter(String input) {
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        mTerminal.append(bytes, bytes.length);
    }

    @Test
    public void copiesText() {
        enter("\033]52;c;SGVsbG8=\007");
        enter("\033]52;;d29ybGQ=\033\\");
        assertEquals(Arrays.asList("Hello", "world"), mCopied);
    }

    @Test
    public void queryDoesNotClearTheClipboard() {
        enter("\033]52;c;?\007");
        enter("\033]52;;?\033\\");
        assertEquals(Collections.emptyList(), mCopied);
    }
}
