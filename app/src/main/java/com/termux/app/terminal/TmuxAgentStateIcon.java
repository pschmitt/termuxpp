package com.termux.app.terminal;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.termux.R;

/**
 * The state icon of a coding agent in a tmux window or Zellij tab, matching the status bar glyphs:
 * bell for waiting (needs you), close circle for error, hourglass for working, check for done, and
 * nothing while idle.
 */
public final class TmuxAgentStateIcon {
    private static final TmuxAgentStateIcon WAITING = new TmuxAgentStateIcon(
        R.drawable.ui_ic_agent_waiting, 0xFFBF616A, R.string.ui_tmux_agent_waiting);
    private static final TmuxAgentStateIcon ERROR = new TmuxAgentStateIcon(
        R.drawable.ui_ic_agent_error, 0xFFBF616A, R.string.ui_tmux_agent_error);
    private static final TmuxAgentStateIcon WORKING = new TmuxAgentStateIcon(
        R.drawable.ui_ic_agent_working, 0xFFEBCB8B, R.string.ui_tmux_agent_working);
    private static final TmuxAgentStateIcon DONE = new TmuxAgentStateIcon(
        R.drawable.ui_ic_agent_done, 0xFFA3BE8C, R.string.ui_tmux_agent_done);
    private static final TmuxAgentStateIcon IDLE = new TmuxAgentStateIcon(
        R.drawable.ui_ic_agent_idle, 0xFF6C7086, R.string.ui_tmux_agent_idle);

    @DrawableRes public final int drawable;
    /** An ARGB colour for the state icon. */
    public final int color;
    @StringRes public final int label;

    private TmuxAgentStateIcon(@DrawableRes int drawable, int color, @StringRes int label) {
        this.drawable = drawable;
        this.color = color;
        this.label = label;
    }

    /** The icon for an agent state, or null when idle, absent or unrecognised. */
    @Nullable
    public static TmuxAgentStateIcon forState(@Nullable String state) {
        if (state == null || state.isEmpty()) return null;
        switch (state) {
            case "waiting": return WAITING;
            case "error": return ERROR;
            case "working": return WORKING;
            case "done": return DONE;
            case "idle": return IDLE;
            default: return null;
        }
    }

    /**
     * The colour to tint the icon with: its state colour, unless that is too close to the background
     * to see, then the text colour.
     */
    public static int tint(@NonNull TmuxAgentStateIcon icon, int text, int background) {
        return TmuxProgramIcon.contrast(icon.color, background) >= 2.5 ? icon.color : text;
    }
}
