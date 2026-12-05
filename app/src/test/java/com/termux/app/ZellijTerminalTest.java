package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalOutput;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

@RunWith(RobolectricTestRunner.class)
public class ZellijTerminalTest {
    @Test
    public void currentScreenControlsArePrivateAndSendMouseClicks() throws Exception {
        TmuxWindows windows = new TmuxWindows(new Handler(Looper.getMainLooper()), () -> {});
        ByteArrayOutputStream input = new ByteArrayOutputStream();
        TerminalEmulator terminal = new TerminalEmulator(new TerminalOutput() {
            @Override
            public void write(byte[] data, int offset, int count) {
                input.write(data, offset, count);
            }

            @Override
            public void onTmuxWindowsReport(String report) {
                windows.report("test", report);
            }

            @Override public void titleChanged(String oldTitle, String newTitle) {}
            @Override public void onCopyTextToClipboard(String text) {}
            @Override public void onPasteTextFromClipboard() {}
            @Override public void onBell() {}
            @Override public void onColorsChanged() {}
        }, 20, 6, 8, 16, 100, null);
        String alpha = "z10\t1\t1\tzsh\tAlpha";
        String beta = "z42\t2\t0\tvim\tBeta";
        append(terminal, "\033[?1049h\033[?1000h\033[?1006h\033[6;1H"
            + control("new", "+") + control(encoded(alpha), "a") + control(encoded(beta), "b"));

        assertTrue(windows.isZellij("test"));
        assertEquals("2  Beta", windows.get("test").getJSONObject(1).getString("label"));
        assertEquals("vim", windows.get("test").getJSONObject(1).getString("program"));
        assertTrue(terminal.getScreen().getHyperlinkSpans().isEmpty());

        assertTrue(terminal.hasZellijControl("z42"));
        terminal.clickZellijControl("z42");
        assertEquals("\033[<0;3;6M\033[<0;3;6m", input.toString("UTF-8"));

        append(terminal, "\033[6;1H\033[2K");
        assertFalse(terminal.hasZellijControl("z42"));
        assertEquals(0, windows.get("test").length());
    }

    private static void append(TerminalEmulator terminal, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        terminal.append(bytes, bytes.length);
    }

    private static String encoded(String line) {
        return Base64.encodeToString(line.getBytes(StandardCharsets.UTF_8),
            Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    private static String control(String payload, String label) {
        return "\033]8;;termuxpp://zellij/v1/" + payload + "\007" + label + "\033]8;;\007";
    }
}
