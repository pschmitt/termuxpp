package com.termux.app.chat;

import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.coordinatorlayout.widget.CoordinatorLayout;

import com.google.android.material.snackbar.BaseTransientBottomBar;
import com.google.android.material.snackbar.Snackbar;

/**
 * The "Closed X" snackbar of the Chat View. It sits at the bottom of the window of whatever shows the
 * conversations, like a standard Material snackbar: no anchor, above the navigation bar, swipeable. A swipe or
 * the timeout drops the pending closes; a replacement by the next close or the Undo action does not.
 */
final class ChatUndoSnackbar {
    /** How long the snackbar stays; each close starts it again. */
    static final int DURATION_MS = 5000;

    private ChatUndoSnackbar() { }

    /**
     * Shows the snackbar for {@code stack} on {@code host}, replacing the one that shows. {@code undo} runs on the
     * Undo action.
     */
    @NonNull
    static Snackbar show(@NonNull CoordinatorLayout host, @NonNull ChatUndoStack<?> stack, @NonNull Runnable undo,
                         int fg, int accent, int surface) {
        Snackbar bar = Snackbar.make(host, stack.message(), DURATION_MS);
        bar.setBackgroundTint(surface);
        bar.setTextColor(fg);
        bar.setActionTextColor(accent);
        bar.setTextMaxLines(2);
        // A bottom sheet has an elevation of its own, and would draw over a snackbar with less.
        ViewCompat.setElevation(bar.getView(), host.getResources().getDisplayMetrics().density * 48f);
        if (stack.hasUndoable()) bar.setAction("Undo", v -> undo.run());
        bar.addCallback(new BaseTransientBottomBar.BaseCallback<Snackbar>() {
            @Override
            public void onShown(Snackbar bar) {
                clearNavigationBar(bar, host);
            }

            @Override
            public void onDismissed(Snackbar bar, int event) {
                if (event == DISMISS_EVENT_SWIPE || event == DISMISS_EVENT_TIMEOUT) stack.clear();
            }
        });
        bar.show();
        return bar;
    }

    /**
     * Material lifts a snackbar by the window's bottom inset itself when the window reports one to it. A dialog
     * window does not always, so when the bar still ends in the navigation bar, its bottom margin grows by the
     * rest.
     */
    private static void clearNavigationBar(@NonNull Snackbar bar, @NonNull View host) {
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(host);
        if (insets == null) return;
        Insets nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
        View view = bar.getView();
        int gap = host.getHeight() - view.getBottom();
        if (nav.bottom <= 0 || gap >= nav.bottom) return;
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ((ViewGroup.MarginLayoutParams) lp).bottomMargin += nav.bottom - gap;
            view.setLayoutParams(lp);
        }
    }
}
