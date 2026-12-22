package com.termux.app.chat;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.termux.R;

/**
 * The small card behind "Could not be sent" under a prompt: why, and Send again, Edit, Delete and Open terminal. It
 * opens next to the line, like the composer's "+" menu, and a tap outside closes it.
 */
final class ChatFailedPromptMenu {
    interface Listener {
        void onRetry();
        void onEdit();
        void onDelete();
        void onOpenTerminal();
    }

    private ChatFailedPromptMenu() { }

    @NonNull
    static LinearLayout build(@NonNull Context context, @NonNull ChatAdapter.SendFailure failure,
                              @NonNull Listener listener, @NonNull Runnable dismiss) {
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
        card.setPadding(0, ChatAttachMenu.dp(context, 12), 0, ChatAttachMenu.dp(context, 6));
        card.setElevation(ChatAttachMenu.dp(context, 8));

        TextView title = new TextView(context);
        title.setText(failure.label());
        title.setTextColor(failure.unsure || failure.waiting ? ChatAdapter.UNSURE_COLOR : ChatAdapter.FAILED_COLOR);
        title.setTextSize(15);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setPadding(ChatAttachMenu.dp(context, 18), 0, ChatAttachMenu.dp(context, 18), 0);
        card.addView(title);
        TextView why = new TextView(context);
        why.setText(failure.waiting ? failure.reason + ". It is sent when the connection is back." : failure.reason);
        why.setTextColor(muted);
        why.setTextSize(13.5f);
        why.setLineSpacing(0f, 1.2f);
        why.setPadding(ChatAttachMenu.dp(context, 18), ChatAttachMenu.dp(context, 3),
            ChatAttachMenu.dp(context, 18), ChatAttachMenu.dp(context, 8));
        card.addView(why);

        card.addView(ChatAttachMenu.row(context, R.drawable.ui_ic_refresh, failure.waiting ? "Send now" : "Send again", fg, muted, () -> {
            dismiss.run();
            listener.onRetry();
        }));
        card.addView(ChatAttachMenu.row(context, R.drawable.ui_ic_edit, "Edit", fg, muted, () -> {
            dismiss.run();
            listener.onEdit();
        }));
        card.addView(ChatAttachMenu.row(context, R.drawable.ui_ic_delete, "Delete", fg, muted, () -> {
            dismiss.run();
            listener.onDelete();
        }));
        card.addView(ChatAttachMenu.row(context, R.drawable.ui_ic_terminal, "Open terminal", fg, muted, () -> {
            dismiss.run();
            listener.onOpenTerminal();
        }));
        return card;
    }

    /** Opens the card above {@code anchor} (below when there is no room), its end edge on the anchor's. */
    static PopupWindow show(@NonNull Context context, @NonNull View anchor, @NonNull ChatAdapter.SendFailure failure,
                            @NonNull Listener listener) {
        PopupWindow[] holder = new PopupWindow[1];
        LinearLayout card = build(context, failure, listener, () -> holder[0].dismiss());
        int pad = ChatAttachMenu.dp(context, 12);
        LinearLayout wrap = new LinearLayout(context);
        wrap.setPadding(pad, ChatAttachMenu.dp(context, 8), pad, pad);
        wrap.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        PopupWindow popup = new PopupWindow(wrap, ChatAttachMenu.dp(context, 280) + 2 * pad,
            ViewGroup.LayoutParams.WRAP_CONTENT, false);
        holder[0] = popup;
        // Not focusable: the keyboard stays as it is; a tap outside still dismisses it
        popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        wrap.measure(View.MeasureSpec.makeMeasureSpec(popup.getWidth(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int[] at = new int[2];
        anchor.getLocationInWindow(at);
        boolean above = at[1] > wrap.getMeasuredHeight();
        int y = above ? -(anchor.getHeight() + wrap.getMeasuredHeight()) : 0;
        popup.showAsDropDown(anchor, pad, y, Gravity.END);
        return popup;
    }
}
