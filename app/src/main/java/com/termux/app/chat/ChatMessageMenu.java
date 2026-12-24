package com.termux.app.chat;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.PopupWindow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.termux.R;

/** The menu of a message (long press beside its text): copy, quote in reply, share, edit and save for a prompt. */
final class ChatMessageMenu {
    private ChatMessageMenu() { }

    /** The card; an action that is null has no row. {@code dismiss} runs before a row's action. */
    @NonNull
    static LinearLayout build(@NonNull Context context, @NonNull Runnable onCopy, @Nullable Runnable onSelect,
                              @Nullable Runnable onQuote,
                              @Nullable Runnable onShare, @Nullable Runnable onEdit, @Nullable Runnable onSave,
                              @NonNull Runnable dismiss) {
        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(ChatAttachMenu.dp(context, 18));
        bg.setColor(ColorUtils.blendARGB(surface, fg, ColorUtils.calculateLuminance(surface) < 0.5 ? 0.08f : 0.0f));
        bg.setStroke(ChatAttachMenu.dp(context, 1), ColorUtils.setAlphaComponent(muted, 50));
        card.setBackground(bg);
        card.setPadding(0, ChatAttachMenu.dp(context, 6), 0, ChatAttachMenu.dp(context, 6));
        card.setElevation(ChatAttachMenu.dp(context, 8));
        add(card, R.drawable.ui_ic_copy, "Copy", fg, muted, onCopy, dismiss);
        add(card, R.drawable.ui_ic_select_text, "Select text", fg, muted, onSelect, dismiss);
        add(card, R.drawable.ui_ic_quote, "Quote in reply", fg, muted, onQuote, dismiss);
        add(card, R.drawable.ui_ic_share, "Share", fg, muted, onShare, dismiss);
        add(card, R.drawable.ui_ic_edit, "Edit in a new chat", fg, muted, onEdit, dismiss);
        add(card, R.drawable.ui_ic_bookmark, "Save as a prompt", fg, muted, onSave, dismiss);
        return card;
    }

    private static void add(@NonNull LinearLayout card, int icon, @NonNull String label, int fg, int muted,
                            @Nullable Runnable action, @NonNull Runnable dismiss) {
        if (action == null) return;
        card.addView(ChatAttachMenu.row(card.getContext(), icon, label, fg, muted, () -> {
            dismiss.run();
            action.run();
        }));
    }

    /** Opens the card over the middle of what is visible of {@code anchor}, at the side the message is on. */
    static void show(@NonNull Context context, @NonNull View anchor, @NonNull Runnable onCopy,
                     @Nullable Runnable onSelect, @Nullable Runnable onQuote, @Nullable Runnable onShare,
                     @Nullable Runnable onEdit, @Nullable Runnable onSave) {
        Rect visible = new Rect();
        if (anchor.getWindowToken() == null || !anchor.getGlobalVisibleRect(visible)) return;
        PopupWindow[] holder = new PopupWindow[1];
        LinearLayout card = build(context, onCopy, onSelect, onQuote, onShare, onEdit, onSave, () -> holder[0].dismiss());
        int pad = ChatAttachMenu.dp(context, 12);
        LinearLayout wrap = new LinearLayout(context);
        wrap.setPadding(pad, pad, pad, pad);
        wrap.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        int width = ChatAttachMenu.dp(context, 240) + 2 * pad;
        // With the keyboard open it takes no focus, so the keyboard stays; a tap outside still dismisses it.
        // Without, it does: Back closes it instead of what is behind, and a screen reader lands in it
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(anchor);
        boolean keyboard = insets != null && insets.isVisible(WindowInsetsCompat.Type.ime());
        PopupWindow popup = new PopupWindow(wrap, width, ViewGroup.LayoutParams.WRAP_CONTENT, !keyboard);
        holder[0] = popup;
        popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        wrap.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int root = anchor.getRootView().getHeight();
        int y = visible.centerY() - wrap.getMeasuredHeight() / 2;
        y = Math.max(0, Math.min(y, root - wrap.getMeasuredHeight()));
        boolean end = visible.left > anchor.getRootView().getWidth() - visible.right;
        int x = end ? visible.right - width + pad : visible.left;
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, Math.max(0, x), y);
    }
}
