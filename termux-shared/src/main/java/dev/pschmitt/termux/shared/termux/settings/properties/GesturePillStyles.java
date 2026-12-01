package dev.pschmitt.termux.shared.termux.settings.properties;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The custom names and icons of the gesture feedback pills, {@code gestures.feedback.pills}: a mapping of
 * pill IDs to a {@code label} and an {@code icon}, each optional. A pill ID is the value of a
 * {@link TerminalGestureAction} or one of the outcomes in {@link #OUTCOMES}.
 *
 * This is pure policy without any Android dependency besides JSON, so that it can be unit tested.
 */
public final class GesturePillStyles {

    /** The pill of a window switch that creates a window: also the {@code new-tmux-window} action's. */
    public static final String NEW_TMUX_WINDOW = "new-tmux-window";
    public static final String NOT_IN_TMUX = "not-in-tmux";
    public static final String ONLY_ONE_TMUX_WINDOW = "only-one-tmux-window";
    public static final String ONLY_ONE_SESSION = "only-one-session";
    public static final String FOCUS_SESSION = "focus-session";
    /** The pills that no action is named after. */
    public static final List<String> OUTCOMES = Collections.unmodifiableList(java.util.Arrays.asList(
        NOT_IN_TMUX, ONLY_ONE_TMUX_WINDOW, ONLY_ONE_SESSION, FOCUS_SESSION));

    /** The icon value for a pill without icons. */
    public static final String NO_ICON = "none";

    /** The changes to one pill; a null field keeps the default. */
    public static final class Style {
        /** The name, empty for none. */
        @Nullable public final String label;
        /** Space separated icon names and glyphs, or {@link #NO_ICON}. */
        @Nullable public final String icon;

        public Style(@Nullable String label, @Nullable String icon) {
            this.label = label;
            this.icon = icon;
        }
    }

    private GesturePillStyles() {}

    /** Every pill ID, actions first. */
    @NonNull
    public static List<String> ids() {
        List<String> ids = new ArrayList<>();
        for (TerminalGestureAction action : TerminalGestureAction.values())
            if (action != TerminalGestureAction.NONE) ids.add(action.getValue());
        ids.addAll(OUTCOMES);
        return ids;
    }

    /** The styles in a property value; what does not parse is left out. */
    @NonNull
    public static Map<String, Style> parse(@Nullable String value) {
        Map<String, Style> styles = new LinkedHashMap<>();
        if (value == null || value.trim().isEmpty()) return styles;
        try {
            JSONObject object = new JSONObject(value);
            for (Iterator<String> keys = object.keys(); keys.hasNext(); ) {
                String id = keys.next();
                JSONObject style = object.optJSONObject(id);
                if (style == null) continue;
                styles.put(id, new Style(style.has("label") ? style.optString("label") : null,
                    style.has("icon") && !style.optString("icon").trim().isEmpty()
                        ? style.optString("icon").trim() : null));
            }
        } catch (JSONException e) {
            styles.clear();
        }
        return styles;
    }

    /** @return Why a property value is invalid, or null if it is valid. */
    @Nullable
    public static String getError(@NonNull String value) {
        try {
            JSONObject object = new JSONObject(value);
            List<String> ids = ids();
            for (Iterator<String> keys = object.keys(); keys.hasNext(); ) {
                String id = keys.next();
                if (!ids.contains(id)) return "Unknown pill \"" + id + "\"";
                JSONObject style = object.optJSONObject(id);
                if (style == null) return "Expected label and icon for \"" + id + "\"";
                for (Iterator<String> fields = style.keys(); fields.hasNext(); ) {
                    String field = fields.next();
                    if (!field.equals("label") && !field.equals("icon"))
                        return "Unknown field \"" + field + "\" of \"" + id + "\"; use label and icon";
                }
            }
            return null;
        } catch (JSONException e) {
            return "Expected a mapping of pill names to label and icon";
        }
    }

    /** The property value of the styles, or null when nothing is changed. */
    @Nullable
    public static String toValue(@NonNull Map<String, Style> styles) {
        JSONObject object = new JSONObject();
        try {
            for (Map.Entry<String, Style> entry : styles.entrySet()) {
                Style style = entry.getValue();
                if (style.label == null && style.icon == null) continue;
                JSONObject fields = new JSONObject();
                if (style.label != null) fields.put("label", style.label);
                if (style.icon != null) fields.put("icon", style.icon);
                object.put(entry.getKey(), fields);
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return object.length() == 0 ? null : object.toString();
    }
}
