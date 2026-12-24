package com.termux.app.chat;

import android.content.Context;
import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.accessibility.AccessibilityManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * What the Chat View tells without showing it: a tick under the finger when a prompt is sent or a request
 * answered, and what a screen reader says when the agent is done or asks something.
 */
final class ChatFeel {
    private ChatFeel() { }

    /** Sent, or allowed. Follows the system's touch feedback setting. */
    static void confirm(@Nullable View view) {
        if (view != null) view.performHapticFeedback(constant(true));
    }

    /** Denied. */
    static void reject(@Nullable View view) {
        if (view != null) view.performHapticFeedback(constant(false));
    }

    static int constant(boolean yes) {
        if (Build.VERSION.SDK_INT >= 30) return yes ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.REJECT;
        return yes ? HapticFeedbackConstants.KEYBOARD_TAP : HapticFeedbackConstants.LONG_PRESS;
    }

    /** The feedback for a card's answer, by its summary line. */
    static void answered(@Nullable View view, @NonNull String summary) {
        if (summary.startsWith("Denied") || summary.startsWith("Dismissed")) reject(view);
        else confirm(view);
    }

    /** Longer answers are only begun: the reader can go on in the message itself. */
    static final int SPOKEN_CHARS = 300;

    /** What to say once an answer is complete. */
    @NonNull
    static String answerSpoken(@NonNull String agent, @Nullable String answer) {
        String text = answer == null ? "" : answer.replaceAll("(?s)```.*?(```|$)", " code block. ")
            .replaceAll("[`*_#>|]+", "").replaceAll("\\s+", " ").trim();
        if (text.isEmpty()) return agent + " is done";
        if (text.length() > SPOKEN_CHARS) {
            int end = text.lastIndexOf(' ', SPOKEN_CHARS);
            text = text.substring(0, end > SPOKEN_CHARS / 2 ? end : SPOKEN_CHARS) + "…";
        }
        return agent + " answered: " + text;
    }

    /** What to say when a question or an approval opens. */
    @NonNull
    static String dialogSpoken(@NonNull String agent, @NonNull ChatModels.ApprovalDialog dialog) {
        StringBuilder sb = new StringBuilder(agent);
        if (ChatQuestionModel.isApproval(dialog)) {
            sb.append(" needs your approval");
            if (dialog.title != null) sb.append(": ").append(dialog.title);
            if (dialog.warning != null) sb.append(". Warning: ").append(dialog.warning);
        } else {
            sb.append(" asks: ").append(dialog.question);
        }
        return sb.toString();
    }

    /** Says {@code text} when a screen reader runs; nothing is made or sent otherwise. */
    static void say(@Nullable View view, @NonNull java.util.function.Supplier<String> text) {
        if (view == null || !view.isShown()) return;
        AccessibilityManager manager =
            (AccessibilityManager) view.getContext().getSystemService(Context.ACCESSIBILITY_SERVICE);
        if (manager == null || !manager.isEnabled() || !manager.isTouchExplorationEnabled()) return;
        view.announceForAccessibility(text.get());
    }
}
