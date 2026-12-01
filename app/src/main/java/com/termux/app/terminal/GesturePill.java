package com.termux.app.terminal;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.R;
import com.termux.app.CommandPalette;

import dev.pschmitt.termux.shared.termux.settings.properties.TerminalGestureAction;

import java.util.Arrays;
import java.util.Objects;

/**
 * What a gesture feedback pill shows: icons, a name, and whether the gesture does anything. An action
 * that ends up doing something else, like a window switch that falls back to a session switch, is named
 * after what it will do.
 */
public final class GesturePill {

    /** What the outcome of an action depends on. */
    public interface State {
        int getTmuxWindowCount();
        int getSessionCount();
        boolean createsSessionOnSingleSessionSwitch();
        boolean createsTmuxWindowOnSingleWindowSwitch();
        @NonNull TerminalGestureAction getTmuxWindowFallbackAction(boolean forward);
    }

    @NonNull final String label;
    /** Drawn before the label, in this order. */
    @NonNull final int[] icons;
    /** False when the gesture will not do anything, so the pill is not shown as accepted. */
    final boolean runs;

    private GesturePill(@NonNull String label, boolean runs, @NonNull @DrawableRes int... icons) {
        this.label = label;
        this.runs = runs;
        this.icons = icons;
    }

    /** A pill with a name and optional icons. */
    @NonNull
    public static GesturePill of(@NonNull String label, @DrawableRes int... icons) {
        return new GesturePill(label, true, icons);
    }

    /** The pill of an action in the current state. */
    @NonNull
    public static GesturePill of(@NonNull TerminalGestureAction action, @NonNull State state) {
        switch (action) {
            case NEXT_TMUX_WINDOW:
            case PREVIOUS_TMUX_WINDOW: {
                boolean forward = action == TerminalGestureAction.NEXT_TMUX_WINDOW;
                int windows = state.getTmuxWindowCount();
                if (windows == 0) {
                    TerminalGestureAction fallback = state.getTmuxWindowFallbackAction(forward);
                    return fallback == TerminalGestureAction.NONE || !fallback.isTmuxWindowFallback()
                        ? nothing("Not in tmux") : of(fallback, state);
                }
                if (windows == 1)
                    return state.createsTmuxWindowOnSingleWindowSwitch()
                        ? of("New tmux window", R.drawable.ui_ic_program_tmux, R.drawable.ui_ic_add)
                        : nothing("Only one tmux window", R.drawable.ui_ic_program_tmux);
                return of(action.getLabel(), R.drawable.ui_ic_program_tmux,
                    forward ? R.drawable.ui_ic_action_next : R.drawable.ui_ic_action_previous);
            }
            case NEXT_SESSION:
            case PREVIOUS_SESSION:
                if (state.getSessionCount() == 1)
                    return state.createsSessionOnSingleSessionSwitch()
                        ? of(TerminalGestureAction.NEW_SESSION, state)
                        : nothing("Only one session", R.drawable.ui_ic_terminal);
                return of(action.getLabel(), R.drawable.ui_ic_terminal,
                    action == TerminalGestureAction.NEXT_SESSION
                        ? R.drawable.ui_ic_action_next : R.drawable.ui_ic_action_previous);
            case NEW_SESSION:
                return of(action.getLabel(), R.drawable.ui_ic_terminal, R.drawable.ui_ic_add);
            case OPEN_SESSION_SWITCHER:
                return of(action.getLabel(), R.drawable.ui_ic_terminal, R.drawable.ui_ic_action_switch);
            case OPEN_TMUX_SWITCHER:
                return of(action.getLabel(), R.drawable.ui_ic_program_tmux, R.drawable.ui_ic_action_switch);
            default:
                return of(action.getLabel(), CommandPalette.iconFor(action));
        }
    }

    private static GesturePill nothing(String label, @DrawableRes int... icons) {
        return new GesturePill(label, false, icons);
    }

    @NonNull
    public String getLabel() {
        return label;
    }

    @Override
    public boolean equals(@Nullable Object other) {
        if (!(other instanceof GesturePill)) return false;
        GesturePill pill = (GesturePill) other;
        return runs == pill.runs && label.equals(pill.label) && Arrays.equals(icons, pill.icons);
    }

    @Override
    public int hashCode() {
        return Objects.hash(label, runs, Arrays.hashCode(icons));
    }

    @NonNull
    @Override
    public String toString() {
        return label;
    }
}
