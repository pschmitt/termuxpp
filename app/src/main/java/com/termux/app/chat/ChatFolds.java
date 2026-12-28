package com.termux.app.chat;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

/** Which parts of the conversation list and of the sidebars are folded: a tap on a heading, remembered by the app. */
public final class ChatFolds {
    /** The terminals at the end of the list, and the windows without an agent in the sidebars. */
    public static final String TERMINALS = "terminals";
    public static final String WINDOWS = "windows";

    private static final String PREFS = "chat_folds";

    private ChatFolds() { }

    private static SharedPreferences prefs(@NonNull Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** {@code otherwise}: how a part is that nobody folded or unfolded yet. */
    public static boolean isOpen(@NonNull Context context, @NonNull String part, boolean otherwise) {
        return prefs(context).getBoolean(part, otherwise);
    }

    public static void setOpen(@NonNull Context context, @NonNull String part, boolean open) {
        prefs(context).edit().putBoolean(part, open).apply();
    }
}
