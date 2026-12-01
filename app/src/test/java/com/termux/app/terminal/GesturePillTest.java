package com.termux.app.terminal;

import androidx.annotation.NonNull;

import com.termux.R;

import dev.pschmitt.termux.shared.termux.settings.properties.GesturePillStyles;
import dev.pschmitt.termux.shared.termux.settings.properties.TerminalGestureAction;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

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
        assertEquals(java.util.Arrays.asList(R.drawable.ui_ic_program_tmux, R.drawable.ui_ic_add),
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
    public void configuredNamesAndIconsReplaceTheDefaults() {
        windows = 2;
        java.util.Map<String, GesturePillStyles.Style> styles = GesturePillStyles.parse(
            "{\"next-tmux-window\": {\"label\": \"Onward\", \"icon\": \"tmux ★\"},"
                + " \"previous-tmux-window\": {\"icon\": \"none\"}}");
        GesturePill next = pill(TerminalGestureAction.NEXT_TMUX_WINDOW).customized(styles);
        assertEquals("Onward", next.getLabel());
        assertEquals(java.util.Arrays.asList(R.drawable.ui_ic_program_tmux, "★"), next.icons);
        GesturePill previous = pill(TerminalGestureAction.PREVIOUS_TMUX_WINDOW).customized(styles);
        assertEquals("Previous tmux window", previous.getLabel());
        assertEquals(java.util.Collections.emptyList(), previous.icons);
        org.junit.Assert.assertNull(GesturePillStyles.getError(GesturePillStyles.toValue(styles)));
        org.junit.Assert.assertNotNull(GesturePillStyles.getError("{\"bogus\": {}}"));
    }

    @Test
    public void everyActionHasANameAndAnIcon() {
        windows = 2;
        for (TerminalGestureAction action : TerminalGestureAction.values()) {
            if (action == TerminalGestureAction.NONE) continue;
            GesturePill pill = pill(action);
            assertFalse(action.toString(), pill.getLabel().isEmpty());
            for (Object icon : pill.icons) assertFalse(action.toString(), Integer.valueOf(0).equals(icon));
        }
    }
}
