package com.termux.app.terminal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.termux.R;

import org.junit.Test;

public class TmuxAgentStateIconTest {
    private static final int WHITE = 0xFFFFFFFF;
    private static final int DARK = 0xFF291F33;
    private static final int LIGHT = 0xFFEFE6FA;

    @Test
    public void nonIdleStatesGetTheirStatusIcons() {
        assertEquals(R.drawable.ui_ic_agent_waiting, TmuxAgentStateIcon.forState("waiting").drawable);
        assertEquals(R.drawable.ui_ic_agent_error, TmuxAgentStateIcon.forState("error").drawable);
        assertEquals(R.drawable.ui_ic_agent_working, TmuxAgentStateIcon.forState("working").drawable);
        assertEquals(R.drawable.ui_ic_agent_done, TmuxAgentStateIcon.forState("done").drawable);
        assertEquals(R.drawable.ui_ic_agent_idle, TmuxAgentStateIcon.forState("idle").drawable);
    }

    @Test
    public void absentAndUnknownStatesHaveNoIcon() {
        assertNull(TmuxAgentStateIcon.forState(""));
        assertNull(TmuxAgentStateIcon.forState(null));
        assertNull(TmuxAgentStateIcon.forState("bogus"));
    }

    @Test
    public void stateColoursFallBackToTextWhenContrastIsTooLow() {
        TmuxAgentStateIcon waiting = TmuxAgentStateIcon.forState("waiting");
        assertEquals(waiting.color, TmuxAgentStateIcon.tint(waiting, WHITE, DARK));

        TmuxAgentStateIcon working = TmuxAgentStateIcon.forState("working");
        assertEquals(working.color, TmuxAgentStateIcon.tint(working, WHITE, DARK));
        assertTrue(TmuxProgramIcon.contrast(working.color, LIGHT) < 2.5
            ? TmuxAgentStateIcon.tint(working, DARK, LIGHT) == DARK
            : TmuxAgentStateIcon.tint(working, DARK, LIGHT) == working.color);
    }
}
