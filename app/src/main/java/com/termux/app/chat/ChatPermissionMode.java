package com.termux.app.chat;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.R;

import org.json.JSONObject;

/**
 * The permission modes of a Claude session ({@code permissionMode} of the daemon's session JSON, the body of
 * {@code POST /v1/sessions/ID/mode}) with their chip labels, descriptions and icons, and the text of a refusal.
 * Pure apart from the icon ids, so it is unit tested.
 */
enum ChatPermissionMode {
    DEFAULT("default", "Default", "Default", "Asks before edits and commands.", R.drawable.ui_ic_lock, false),
    ACCEPT_EDITS("acceptEdits", "Accept edits", "Accept edits",
        "Edits files without asking, still asks for commands.", R.drawable.ui_ic_menu_edit, false),
    PLAN("plan", "Plan", "Plan mode", "Only reads and plans, changes nothing until you approve the plan.",
        R.drawable.ui_ic_menu_transcript, false),
    AUTO("auto", "Auto", "Auto", "A classifier approves safe actions, asks for the rest.",
        R.drawable.ui_ic_bolt, false),
    BYPASS("bypassPermissions", "Bypass", "Bypass permissions",
        "Skips every permission prompt. Use with care.", R.drawable.ui_ic_warning, true);

    /** The daemon's name of the mode. */
    @NonNull final String id;
    /** The chip's text. */
    @NonNull final String chipLabel;
    /** The sheet row's title. */
    @NonNull final String title;
    @NonNull final String description;
    @DrawableRes final int icon;
    /** Shown with a warning tint. */
    final boolean warning;

    ChatPermissionMode(@NonNull String id, @NonNull String chipLabel, @NonNull String title,
                       @NonNull String description, int icon, boolean warning) {
        this.id = id;
        this.chipLabel = chipLabel;
        this.title = title;
        this.description = description;
        this.icon = icon;
        this.warning = warning;
    }

    /** The mode the daemon calls {@code id}; null for null, empty or an unknown name. */
    @Nullable
    static ChatPermissionMode fromId(@Nullable String id) {
        if (id == null) return null;
        for (ChatPermissionMode m : values()) {
            if (m.id.equals(id)) return m;
        }
        return null;
    }

    /** The label for a daemon mode name, falling back to the raw name for a mode this app does not know. */
    @NonNull
    static String labelFor(@Nullable String id) {
        ChatPermissionMode m = fromId(id);
        return m != null ? m.chipLabel : id != null ? id : "";
    }

    /** The reason shown for a refused switch: {@code HTTP code} and the daemon's JSON (or plain) body. */
    static final class Refusal {
        @NonNull final String message;
        /** The mode the agent is in after the attempt (it may have moved part of the way), or null. */
        @Nullable final String reachedMode;

        Refusal(@NonNull String message, @Nullable String reachedMode) {
            this.message = message;
            this.reachedMode = reachedMode;
        }
    }

    /**
     * What to tell the user for the status {@code code} and {@code body} of a failed
     * {@code POST /v1/sessions/ID/mode}. 409 is "busy" unless the daemon sent a reason; it may name the mode reached.
     */
    @NonNull
    static Refusal refusal(int code, @Nullable String body) {
        String error = null;
        String mode = null;
        String text = body != null ? body.trim() : "";
        if (text.startsWith("{")) {
            try {
                JSONObject obj = new JSONObject(text);
                error = obj.optString("error", "").trim();
                mode = obj.optString("mode", "").trim();
            } catch (Exception ignored) {
                // Not JSON after all: the plain text below
            }
        } else if (!text.isEmpty()) {
            error = text;
        }
        if (error != null && error.isEmpty()) error = null;
        if (mode != null && mode.isEmpty()) mode = null;
        String message;
        switch (code) {
            case 409:
                message = error != null ? error : "Agent is busy — try when it's idle";
                break;
            case 501:
                message = "This agent does not support permission modes";
                break;
            case 404:
                message = "The conversation is gone";
                break;
            case 400:
                message = error != null ? error : "The host does not know this mode";
                break;
            default:
                message = error != null ? error : "HTTP " + code;
        }
        if (code == 409 && mode != null) message += ". Now in " + labelFor(mode);
        return new Refusal(message, mode);
    }

    /** The {@code mode} of a success body ({@code {"mode": "plan"}}); null when the body has none. */
    @Nullable
    static String reachedMode(@Nullable String body) {
        if (body == null || body.trim().isEmpty()) return null;
        try {
            String mode = new JSONObject(body).optString("mode", "").trim();
            return mode.isEmpty() ? null : mode;
        } catch (Exception e) {
            return null;
        }
    }

    /** The daemon's body of the request: {@code {"mode": "plan"}}. */
    @NonNull
    static JSONObject body(@NonNull String modeId) throws org.json.JSONException {
        return new JSONObject().put("mode", modeId);
    }
}
