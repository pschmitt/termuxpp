package com.termux.app;

import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** Puts the soft keyboard away before a sidebar slides in, and brings it back once the sidebar is gone. */
final class SidebarKeyboard {
    interface Keyboard {
        /** Whether it is on screen and the user wants it hidden for a sidebar. */
        boolean isInTheWay();
        void hide();
        void restore();
    }

    /** A keyboard that does not report itself gone by then does not keep the sidebar closed. */
    static final long WAIT_MAX_MS = 400;
    private static final long CHECK_MS = 16;

    private final View view;
    private final Keyboard keyboard;
    private boolean restore;
    @Nullable private Runnable waiting;

    SidebarKeyboard(@NonNull View view, @NonNull Keyboard keyboard) {
        this.view = view;
        this.keyboard = keyboard;
    }

    /** Runs {@code open} once the keyboard is gone, at once when there is none. */
    void thenOpen(@NonNull Runnable open) {
        if (waiting != null) view.removeCallbacks(waiting);
        waiting = null;
        if (!hide()) {
            open.run();
            return;
        }
        waiting = new Runnable() {
            private long left = WAIT_MAX_MS;

            @Override
            public void run() {
                left -= CHECK_MS;
                if (left > 0 && keyboard.isInTheWay()) {
                    view.postDelayed(this, CHECK_MS);
                    return;
                }
                waiting = null;
                open.run();
            }
        };
        view.postDelayed(waiting, CHECK_MS);
    }

    /** @return whether there was a keyboard to hide. */
    boolean hide() {
        if (!keyboard.isInTheWay()) return false;
        restore = true;
        keyboard.hide();
        return true;
    }

    /** No sidebar is on screen any more. */
    void onSidebarGone() {
        if (!restore || waiting != null) return;
        restore = false;
        keyboard.restore();
    }

    /** What was picked in the sidebar takes the focus: the keyboard stays away. */
    void forget() {
        restore = false;
    }
}
