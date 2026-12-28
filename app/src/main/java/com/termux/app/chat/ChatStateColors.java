package com.termux.app.chat;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.termux.R;

/** The colours of the agents' states, as tmux-harness's web UI has them, readable in the light and the dark. */
final class ChatStateColors {
    private ChatStateColors() { }

    static boolean dark(@NonNull Context context) {
        return ColorUtils.calculateLuminance(ContextCompat.getColor(context, R.color.ui_surface)) < 0.5;
    }

    static int working(@NonNull Context context) {
        return dark(context) ? 0xFFEBCB8B : 0xFF8A6100;
    }

    static int failed(@NonNull Context context) {
        return ContextCompat.getColor(context, R.color.ui_danger);
    }

    static int done(@NonNull Context context) {
        return ContextCompat.getColor(context, R.color.ui_service_running);
    }

    static int quiet(@NonNull Context context) {
        return ContextCompat.getColor(context, R.color.ui_on_surface_variant);
    }

    /** Something that goes on beside the agent's work, like a move to another host. */
    static int running(@NonNull Context context) {
        return dark(context) ? 0xFF88C0D0 : 0xFF2F6F9F;
    }

    /** Yellow while it works, red when it needs you or failed, green when done, else quiet. */
    static int of(@NonNull Context context, @Nullable String state) {
        if ("working".equals(state)) return working(context);
        if ("waiting".equals(state) || "error".equals(state)) return failed(context);
        if ("done".equals(state)) return done(context);
        return quiet(context);
    }
}
