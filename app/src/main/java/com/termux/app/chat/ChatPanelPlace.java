package com.termux.app.chat;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

/**
 * Puts the panels' drawer where its {@link ChatPanels.Layout} wants it in the chat, and fits what is around it: a
 * sheet lies over the whole chat, which it dims and which stays as it is; with
 * a drawer that stands on the composer the status row is away and the composer runs from edge to edge; while
 * reading the composer is folded away until the message button, a draft or a staged file brings it back; a drawer
 * at the top has its name and maximize button in the chat's header. All of it follows how far the drawer is out
 * ({@link ChatPanels#openFraction}), so that it moves with the drawer, or with the finger that drags it.
 */
final class ChatPanelPlace {
    private final ChatOverlayLayout overlay;
    /** The layer of {@link ChatPanels.Layout#SHEET}: what dims the chat, and the drawer. */
    private final FrameLayout sheet;
    private final View scrim;
    private final ChatHeader header;
    private final View messages;
    private final LinearLayout composer;
    private final ChatComposerBar bar;
    private final ChatPanels panels;
    /** While reading: the input is shown under the panel. */
    private boolean writing;
    private boolean composing;
    /** How far the composer has become the drawer's base; -1: not laid out yet. */
    private float docked = -1f;
    private boolean dockSettled;
    /** While reading: 1 with the input folded away, 0 with it shown, between on the way. */
    private float away = 1f;
    @Nullable private ValueAnimator awayAnim;
    private float awayTarget = 1f;
    private boolean updating;

    /** {@code messages}: the chat's list; the drawer goes right below it (or below the header). */
    ChatPanelPlace(@NonNull ChatOverlayLayout overlay, @NonNull ChatHeader header, @NonNull View messages,
                   @NonNull LinearLayout composer, @NonNull ChatComposerBar bar, @NonNull ChatPanels panels) {
        this.overlay = overlay;
        this.header = header;
        this.messages = messages;
        this.composer = composer;
        this.bar = bar;
        this.panels = panels;
        sheet = new FrameLayout(overlay.getContext());
        // Over the pill's and the header's shadows, too
        sheet.setTranslationZ(dp(24));
        sheet.setVisibility(View.GONE);
        scrim = new View(overlay.getContext());
        scrim.setBackgroundColor(ColorUtils.setAlphaComponent(Color.BLACK, 140));
        scrim.setContentDescription("Hide the panel");
        scrim.setOnClickListener(v -> panels.close());
        sheet.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
        overlay.addSheet(sheet);
        bar.attachPanels(panels.chipRow());
        panels.setWriteAction(() -> {
            if (writing) fold();
            else write();
        });
        bar.runRow.setPull(panels.pull(true));
        header.setPull(panels.pull(false));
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
        int height = drawer.getLayoutParams().height;
        if (drawer.getParent() instanceof ViewGroup) ((ViewGroup) drawer.getParent()).removeView(drawer);
        if (panels.layout() == ChatPanels.Layout.SHEET) {
            sheet.addView(drawer, new FrameLayout.LayoutParams(-1, height, Gravity.BOTTOM));
            return;
        }
        View above = panels.layout() == ChatPanels.Layout.TOP ? header.view() : messages;
        overlay.addView(drawer, overlay.indexOfChild(above) + 1, new LinearLayout.LayoutParams(-1, height));
    }

    /** The composer has text or a staged file: it is shown while there is something in it. */
    void setComposing(boolean composing) {
        if (this.composing == composing) return;
        this.composing = composing;
        if (composing) writing = true;
        update();
    }

    /** Shows the input under the panel; a sheet lies over it and goes. */
    void showInput() {
        if (panels.hideSheet()) return;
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
        boolean settled = !panels.isMoving();
        boolean over = layout == ChatPanels.Layout.SHEET;
        showSheet(shown && over);
        dock(shown && !top && !over ? panels.openFraction() : 0f, settled);

        boolean reading = shown && layout == ChatPanels.Layout.READING;
        aimAway(writing ? 0f : 1f, reading && settled);
        float folded = reading ? docked * away : 0f;
        if (reading && awayTarget == 1f && bar.input.hasFocus()) {
            stopTyping();
        }
        fold(folded, settled && awayAnim == null);
        panels.setInputFold(reading ? away : 0f);
        header.setPanel(shown && top ? panels.headerLine() : null, shown && top ? panels.panelButtons() : null);
        updating = false;
        // The unfolded input may have left the drawer no room
        if (panels.isDrawerShown() != shown) update();
    }

    private void stopTyping() {
        InputMethodManager imm = (InputMethodManager) overlay.getContext()
            .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(bar.input.getWindowToken(), 0);
        bar.input.clearFocus();
    }

    /** The layer over the chat; while it is there, the chat is out of reach for the keyboard and screen readers. */
    private void showSheet(boolean on) {
        if (on) scrim.setAlpha(panels.openFraction());
        if (on == (sheet.getVisibility() == View.VISIBLE)) return;
        if (on && bar.input.hasFocus()) stopTyping();
        sheet.setVisibility(on ? View.VISIBLE : View.GONE);
        for (int i = 0; i < overlay.getChildCount(); i++) {
            View child = overlay.getChildAt(i);
            if (child != sheet) child.setImportantForAccessibility(on
                ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        }
    }

    /** Moves {@link #away} to {@code to}, at once unless {@code animate} (the drawer stands still and is seen). */
    private void aimAway(float to, boolean animate) {
        if (to == awayTarget && (animate || awayAnim == null)) return;
        awayTarget = to;
        if (awayAnim != null) awayAnim.cancel();
        awayAnim = null;
        if (!animate || !overlay.isAttachedToWindow()) {
            away = to;
            return;
        }
        ValueAnimator a = ValueAnimator.ofFloat(away, to);
        a.setDuration(220);
        a.setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f));
        a.addUpdateListener(x -> {
            if (awayAnim != x) return;
            away = (float) x.getAnimatedValue();
            update();
        });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                if (awayAnim != animation) return;
                awayAnim = null;
                away = to;
                update();
            }
        });
        awayAnim = a;
        a.start();
    }

    /** Lets the composer sink below the bottom edge by {@code part} of its height; all of it and settled: gone. */
    private void fold(float part, boolean settled) {
        int visibility = part >= 1f && settled ? View.GONE : View.VISIBLE;
        if (composer.getVisibility() != visibility) composer.setVisibility(visibility);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) composer.getLayoutParams();
        int margin = visibility == View.GONE ? 0 : -Math.round(part * composer.getMeasuredHeight());
        if (lp.bottomMargin != margin) {
            lp.bottomMargin = margin;
            composer.setLayoutParams(lp);
        }
    }

    /** From a pill over the messages (0) to the drawer's base from edge to edge (1). */
    private void dock(float f, boolean settled) {
        if (f == docked && settled == dockSettled) return;
        docked = f;
        dockSettled = settled;
        bar.setDocked(f, settled);
        // Around the pill the messages show; the drawer's base is solid
        composer.setBackgroundColor(ColorUtils.setAlphaComponent(bar.pillColor, Math.round(255 * f)));
        overlay.setMessagesBehind(f < 1f || !settled);
        int side = Math.round(dp(12) + (dp(6) - dp(12)) * f);
        composer.setPadding(side, Math.round(dp(8) * (1f - f)), side, dp(14));
    }

    private int dp(int v) {
        return Math.round(v * overlay.getResources().getDisplayMetrics().density);
    }
}
