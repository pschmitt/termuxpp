package com.termux.app.terminal;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.R;
import com.termux.app.CommandPalette;

import dev.pschmitt.termux.shared.termux.settings.properties.GesturePillStyles;
import dev.pschmitt.termux.shared.termux.settings.properties.TerminalGestureAction;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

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

    /** The names that {@code gestures.feedback.pills} can use for the app's own icons. */
    private static final Map<String, Integer> ICON_NAMES = new LinkedHashMap<>();

    static {
        ICON_NAMES.put("tmux", R.drawable.ui_ic_program_tmux);
        ICON_NAMES.put("terminal", R.drawable.ui_ic_terminal);
        ICON_NAMES.put("next", R.drawable.ui_ic_action_next);
        ICON_NAMES.put("previous", R.drawable.ui_ic_action_previous);
        ICON_NAMES.put("add", R.drawable.ui_ic_add);
        ICON_NAMES.put("switch", R.drawable.ui_ic_action_switch);
        ICON_NAMES.put("keyboard", R.drawable.ui_ic_keyboard);
        ICON_NAMES.put("sidebar", R.drawable.ui_ic_action_sidebar);
        ICON_NAMES.put("menu", R.drawable.ui_ic_menu_more);
        ICON_NAMES.put("search", R.drawable.ui_ic_search);
        ICON_NAMES.put("zoom-in", R.drawable.ui_ic_action_zoom_in);
        ICON_NAMES.put("zoom-out", R.drawable.ui_ic_action_zoom_out);
        ICON_NAMES.put("mic", R.drawable.ui_ic_mic);
        ICON_NAMES.put("bolt", R.drawable.ui_ic_bolt);
    }

    /** The ID under which {@code gestures.feedback.pills} changes this pill, or empty for a plain one. */
    @NonNull final String id;
    /** The name, empty for a pill of icons alone. */
    @NonNull final String label;
    /** Drawn before the label, in this order: drawable resources ({@link Integer}) and glyphs ({@link String}). */
    @NonNull final List<Object> icons;
    /** False when the gesture will not do anything, so the pill is not shown as accepted. */
    final boolean runs;

    private GesturePill(@NonNull String id, @NonNull String label, boolean runs, @NonNull List<Object> icons) {
        this.id = id;
        this.label = label;
        this.runs = runs;
        this.icons = icons;
    }

    private static GesturePill pill(String id, String label, @DrawableRes int... icons) {
        List<Object> list = new ArrayList<>();
        for (int icon : icons) list.add(icon);
        return new GesturePill(id, label, true, list);
    }

    /** A pill with a name and optional icons, which {@code gestures.feedback.pills} does not change. */
    @NonNull
    public static GesturePill of(@NonNull String label, @DrawableRes int... icons) {
        return pill("", label, icons);
    }

    /** The pill that confirms focusing a running session. */
    @NonNull
    public static GesturePill focusSession(@NonNull String label) {
        return pill(GesturePillStyles.FOCUS_SESSION, label, R.drawable.ui_ic_terminal, R.drawable.ui_ic_action_switch);
    }

    @NonNull
    public static Set<String> iconNames() {
        return ICON_NAMES.keySet();
    }

    /** The name of a pill without custom styles, for the settings. */
    @NonNull
    public static String defaultLabel(@NonNull String id) {
        switch (id) {
            case GesturePillStyles.NEW_TMUX_WINDOW: return "New tmux window";
            case GesturePillStyles.NOT_IN_TMUX: return "Not in tmux";
            case GesturePillStyles.ONLY_ONE_TMUX_WINDOW: return "Only one tmux window";
            case GesturePillStyles.ONLY_ONE_SESSION: return "Only one session";
            case GesturePillStyles.FOCUS_SESSION: return "Focus session";
            default:
                TerminalGestureAction action = TerminalGestureAction.parse(id);
                return action == null ? id : action.getLabel();
        }
    }

    /** This pill with the name and icons configured for it. */
    @NonNull
    public GesturePill customized(@NonNull Map<String, GesturePillStyles.Style> styles) {
        GesturePillStyles.Style style = styles.get(id);
        if (style == null) return this;
        List<Object> custom = icons;
        if (style.icon != null) {
            custom = new ArrayList<>();
            if (!GesturePillStyles.NO_ICON.equalsIgnoreCase(style.icon)) {
                for (String token : style.icon.split("\\s+")) {
                    Integer resource = ICON_NAMES.get(token.toLowerCase(Locale.ROOT));
                    custom.add(resource != null ? resource : token);
                }
            }
        }
        return new GesturePill(id, style.label != null ? style.label : label, runs, custom);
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
                        ? nothing(GesturePillStyles.NOT_IN_TMUX) : of(fallback, state);
                }
                if (windows == 1)
                    return state.createsTmuxWindowOnSingleWindowSwitch()
                        ? pill(GesturePillStyles.NEW_TMUX_WINDOW, defaultLabel(GesturePillStyles.NEW_TMUX_WINDOW),
                            R.drawable.ui_ic_program_tmux, R.drawable.ui_ic_add)
                        : nothing(GesturePillStyles.ONLY_ONE_TMUX_WINDOW, R.drawable.ui_ic_program_tmux);
                return pill(action.getValue(), action.getLabel(), R.drawable.ui_ic_program_tmux,
                    forward ? R.drawable.ui_ic_action_next : R.drawable.ui_ic_action_previous);
            }
            case NEXT_SESSION:
            case PREVIOUS_SESSION:
                if (state.getSessionCount() == 1)
                    return state.createsSessionOnSingleSessionSwitch()
                        ? of(TerminalGestureAction.NEW_SESSION, state)
                        : nothing(GesturePillStyles.ONLY_ONE_SESSION, R.drawable.ui_ic_terminal);
                return pill(action.getValue(), action.getLabel(), R.drawable.ui_ic_terminal,
                    action == TerminalGestureAction.NEXT_SESSION
                        ? R.drawable.ui_ic_action_next : R.drawable.ui_ic_action_previous);
            case NEW_TMUX_WINDOW:
                return state.getTmuxWindowCount() == 0 ? nothing(GesturePillStyles.NOT_IN_TMUX)
                    : pill(action.getValue(), action.getLabel(), R.drawable.ui_ic_program_tmux, R.drawable.ui_ic_add);
            case NEW_SESSION:
                return pill(action.getValue(), action.getLabel(), R.drawable.ui_ic_terminal, R.drawable.ui_ic_add);
            case OPEN_SESSION_SWITCHER:
                return pill(action.getValue(), action.getLabel(), R.drawable.ui_ic_terminal, R.drawable.ui_ic_action_switch);
            case OPEN_TMUX_SWITCHER:
                return pill(action.getValue(), action.getLabel(), R.drawable.ui_ic_program_tmux, R.drawable.ui_ic_action_switch);
            default:
                return pill(action.getValue(), action.getLabel(), CommandPalette.iconFor(action));
        }
    }

    private static GesturePill nothing(String id, @DrawableRes int... icons) {
        GesturePill pill = pill(id, defaultLabel(id), icons);
        return new GesturePill(id, pill.label, false, pill.icons);
    }

    @NonNull
    public String getLabel() {
        return label;
    }

    @Override
    public boolean equals(@Nullable Object other) {
        if (!(other instanceof GesturePill)) return false;
        GesturePill pill = (GesturePill) other;
        return runs == pill.runs && label.equals(pill.label) && icons.equals(pill.icons);
    }

    @Override
    public int hashCode() {
        return Objects.hash(label, runs, icons);
    }

    @NonNull
    @Override
    public String toString() {
        return label;
    }
}
