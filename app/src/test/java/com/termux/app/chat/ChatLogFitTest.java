package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.GraphicsMode;

import java.util.Collections;

/** How a log's lines are set in the width there is; the cases of tmux-harness's web page. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatLogFitTest {
    private static void assertSetting(float size, boolean wrap, ChatLogFit.Setting setting) {
        assertEquals(size, setting.size, 0.001f);
        assertEquals(wrap, setting.wrap);
    }

    private static ChatLogFit.Setting at(int columns, boolean drawn) {
        return ChatLogFit.setting(columns * 0.6f, drawn, 360, 13, 9.6f);
    }

    private static String chars(int n) {
        return String.join("", Collections.nCopies(n, "x"));
    }

    @Test
    public void linesAreMadeSmallerThenWrapUnlessTheyAreDrawn() {
        assertSetting(13, false, at(0, false));
        assertSetting(13, false, at(40, false));
        assertSetting(11.3f, false, at(53, false));
        assertSetting(13, true, at(160, false));
        assertSetting(9.6f, false, at(160, true));
    }

    @Test
    public void theWidestLineCountsWithoutEscapesAndTrailingBlanks() {
        ChatLogFit fit = new ChatLogFit();
        fit.measure("\u001b[1;32m" + chars(40) + "\u001b[0m      ");
        float room = 300;
        float size = fit.setting(room, 100, 1).size;
        assertTrue("fits at " + size, size > 10 && size < 15);
        // A shorter one changes nothing, a wider one does
        fit.measure(chars(20));
        assertEquals(size, fit.setting(room, 100, 1).size, 0);
        fit.measure(chars(80));
        assertEquals(size / 2, fit.setting(room, 100, 1).size, 0.06f);
        // Another log starts anew
        fit.reset();
        assertEquals(100, fit.setting(room, 100, 1).size, 0);
    }

    @Test
    public void aDrawnLineKeepsTheLogFromWrapping() {
        ChatLogFit fit = new ChatLogFit();
        fit.measure(chars(200));
        assertTrue(fit.setting(300, 12, 9).wrap);
        fit.measure("\u001b[90m\u251c\u2500\u2500\u001b[0m src");
        assertFalse(fit.setting(300, 12, 9).wrap);
        assertEquals(9, fit.setting(300, 12, 9).size, 0);
        // A size below the least is the user's own choice
        assertEquals(7, fit.setting(300, 7, 9).size, 0);
    }
}
