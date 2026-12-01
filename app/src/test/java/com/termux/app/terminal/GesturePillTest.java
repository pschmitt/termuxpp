package com.termux.app.terminal;

import androidx.annotation.NonNull;

import com.termux.R;

import dev.pschmitt.termux.shared.termux.settings.properties.TerminalGestureAction;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

@RunWith(RobolectricTestRunner.class)
public class GesturePillTest {

    private int windows;
    private int sessions = 2;
    private boolean create = true;

    private final GesturePill.State state = new GesturePill.State() {
        @Override public int getTmuxWindowCount() { return windows; }
        @Override public int getSessionCount() { return sessions; }
        @Override public boolean createsSessionOnSingleSessionSwitch() { return create; }
        @Override public boolean createsTmuxWindowOnSingleWindowSwitch() { return create; }
        @NonNull @Override public TerminalGestureAction getTmuxWindowFallbackAction(boolean forward) {
            return forward ? TerminalGestureAction.NEXT_SESSION : TerminalGestureAction.NONE;
        }
    };

    private GesturePill pill(TerminalGestureAction action) {
        return GesturePill.of(action, state);
    }

    @Test
    public void namesWhatAWindowSwitchWillDo() {
        windows = 2;
        assertEquals("Next tmux window", pill(TerminalGestureAction.NEXT_TMUX_WINDOW).getLabel());
        windows = 1;
        assertArrayEquals(new int[] {R.drawable.ui_ic_program_tmux, R.drawable.ui_ic_add},
            pill(TerminalGestureAction.NEXT_TMUX_WINDOW).icons);
        windows = 0;
        assertEquals("Next session", pill(TerminalGestureAction.NEXT_TMUX_WINDOW).getLabel());
        assertFalse(pill(TerminalGestureAction.PREVIOUS_TMUX_WINDOW).runs);
        sessions = 1;
        assertEquals("New session", pill(TerminalGestureAction.NEXT_TMUX_WINDOW).getLabel());
    }

    @Test
    public void anActionWithNothingToDoIsNotAccepted() {
        create = false;
        sessions = 1;
        windows = 1;
        assertFalse(pill(TerminalGestureAction.NEXT_SESSION).runs);
        assertFalse(pill(TerminalGestureAction.NEXT_TMUX_WINDOW).runs);
    }

    @Test
    public void everyActionHasANameAndAnIcon() {
        windows = 2;
        for (TerminalGestureAction action : TerminalGestureAction.values()) {
            if (action == TerminalGestureAction.NONE) continue;
            GesturePill pill = pill(action);
            assertFalse(action.toString(), pill.getLabel().isEmpty());
            for (int icon : pill.icons) assertFalse(action.toString(), icon == 0);
        }
    }
}
