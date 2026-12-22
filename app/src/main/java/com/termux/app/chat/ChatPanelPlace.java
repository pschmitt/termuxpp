package com.termux.app.chat;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;

/**
 * Puts the panels' drawer where its {@link ChatPanels.Layout} wants it in the chat, and fits what is around it: with
 * a drawer that stands on the composer the status row is away and the composer runs from edge to edge; while
 * reading the composer is folded away until the message button, a draft or a staged file brings it back; a drawer
 * at the top has its name and maximize button in the chat's header.
 */
final class ChatPanelPlace {
    private final LinearLayout overlay;
    private final ChatHeader header;
    private final View messages;
    private final LinearLayout composer;
    private final ChatComposerBar bar;
    private final ChatPanels panels;
    private final int surface;
    /** While reading: the input is shown under the panel. */
    private boolean writing;
    private boolean composing;
    private boolean docked;
    private boolean updating;

    /** {@code messages}: the chat's list; the drawer goes right below it (or below the header). */
    ChatPanelPlace(@NonNull LinearLayout overlay, @NonNull ChatHeader header, @NonNull View messages,
                   @NonNull LinearLayout composer, @NonNull ChatComposerBar bar, @NonNull ChatPanels panels,
                   int surface) {
        this.overlay = overlay;
        this.header = header;
        this.messages = messages;
        this.composer = composer;
        this.bar = bar;
        this.panels = panels;
        this.surface = surface;
        bar.attachPanels(panels.chipRow());
        panels.setWriteAction(() -> {
            if (writing) fold();
            else write();
        });
        styleComposer();
        place();
        panels.setStateListener(this::update);
        update();
    }

    void setLayout(@NonNull ChatPanels.Layout layout) {
        if (layout == panels.layout()) return;
        // The button goes back into the drawer's bar
        header.setPanel(null, null);
        panels.setLayout(layout);
        place();
        update();
    }

    private void place() {
        View drawer = panels.drawerView();
        ViewGroup.LayoutParams lp = drawer.getLayoutParams();
        if (drawer.getParent() instanceof ViewGroup) ((ViewGroup) drawer.getParent()).removeView(drawer);
        View above = panels.layout() == ChatPanels.Layout.TOP ? header.view() : messages;
        overlay.addView(drawer, overlay.indexOfChild(above) + 1, lp);
    }

    /** The composer has text or a staged file: it is shown while there is something in it. */
    void setComposing(boolean composing) {
        if (this.composing == composing) return;
        this.composing = composing;
        if (composing) writing = true;
        update();
    }

    /** Shows the input under the panel. */
    void showInput() {
        writing = true;
        update();
    }

    /** Shows the input and puts the caret into it, once it has its place. */
    private void write() {
        showInput();
        bar.input.post(this::startTyping);
    }

    private void startTyping() {
        EditText input = bar.input;
        if (!input.requestFocus()) return;
        InputMethodManager imm = (InputMethodManager) input.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
    }

    /** Folds the input away again (the message button, or the message was sent). */
    void fold() {
        if (!writing || composing) return;
        writing = false;
        update();
    }

    private void update() {
        // Folding changes the drawer's height, which may report back
        if (updating) return;
        updating = true;
        ChatPanels.Layout layout = panels.layout();
        if (panels.openPaneId() == null) writing = composing;
        boolean shown = panels.isDrawerShown();
        boolean top = layout == ChatPanels.Layout.TOP;
        if (docked != (shown && !top)) {
            docked = shown && !top;
            styleComposer();
        }
        boolean folded = shown && layout == ChatPanels.Layout.READING && !writing;
        int visibility = folded ? View.GONE : View.VISIBLE;
        if (composer.getVisibility() != visibility) {
            if (folded && bar.input.hasFocus()) {
                InputMethodManager imm = (InputMethodManager) overlay.getContext()
                    .getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(bar.input.getWindowToken(), 0);
                bar.input.clearFocus();
            }
            composer.setVisibility(visibility);
        }
        panels.setInputFolded(folded);
        header.setPanel(shown && top ? panels.headerLine() : null, shown && top ? panels.maximizeButton() : null);
        updating = false;
        // The unfolded input may have left the drawer no room
        if (panels.isDrawerShown() != shown) update();
    }

    private void styleComposer() {
        bar.setDocked(docked);
        composer.setBackgroundColor(docked ? bar.pillColor : surface);
        if (docked) composer.setPadding(dp(6), 0, dp(6), dp(14));
        else composer.setPadding(dp(12), dp(8), dp(12), dp(14));
    }

    private int dp(int v) {
        return Math.round(v * overlay.getResources().getDisplayMetrics().density);
    }
}
