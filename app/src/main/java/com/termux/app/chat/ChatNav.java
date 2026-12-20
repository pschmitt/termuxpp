package com.termux.app.chat;

import android.view.View;

import androidx.annotation.NonNull;

/**
 * The Chat View's navigation helpers: the pure rules of the "Your prompt" pill (which prompt a tap goes to), the
 * prompt rail (when it shows, which tick a touch picks) and the "Latest" badge, and {@link Fader}, the short
 * fade the pills and the rail share.
 */
final class ChatNav {
    /** The rail hides this long after the last touch of the rail or the pill. */
    static final long RAIL_IDLE_MS = 4000;

    private ChatNav() {
    }

    /**
     * The index (into {@code prompts}, ascending adapter positions) of the prompt a tap on the pill goes to: the
     * last prompt above the first visible item. A first visible item that is cut off at the top counts as
     * above. -1 when there is none, that is, at or above the first prompt.
     */
    static int nextTarget(@NonNull int[] prompts, int firstVisible, boolean firstCutOff) {
        if (firstVisible < 0) return -1;
        int ref = firstVisible + (firstCutOff ? 1 : 0);
        int target = -1;
        for (int i = 0; i < prompts.length; i++) {
            if (prompts[i] < ref) target = i;
            else break;
        }
        return target;
    }

    /** The prompt the list is at: the last one at or above the first visible item (the first one before any). */
    static int currentIndex(@NonNull int[] prompts, int firstVisible) {
        if (prompts.length == 0) return -1;
        int current = 0;
        for (int i = 0; i < prompts.length; i++) {
            if (prompts[i] <= firstVisible) current = i;
            else break;
        }
        return current;
    }

    /** "5 of 7" for the pill: the target's place among the prompts. */
    static String counter(int index, int total) {
        return (index + 1) + " of " + total;
    }

    /** "5 / 7" for the rail. */
    static String railLabel(int index, int total) {
        return (index + 1) + " / " + total;
    }

    /** Whether the rail shows: it was asked for by a tap on the pill, there are prompts and the list is not at the bottom. */
    static boolean railVisible(boolean armed, int promptCount, boolean canScrollDown) {
        return armed && promptCount > 0 && canScrollDown;
    }

    /** New items since the baseline (the count when the list was last at the bottom). */
    static int newItems(int count, int baseline) {
        return Math.max(0, count - baseline);
    }

    /** The tick nearest to {@code y}, given the ticks' y positions; -1 without ticks. */
    static int nearest(@NonNull float[] ys, float y) {
        int best = -1;
        float bestDist = Float.MAX_VALUE;
        for (int i = 0; i < ys.length; i++) {
            float d = Math.abs(ys[i] - y);
            if (d < bestDist) {
                bestDist = d;
                best = i;
            }
        }
        return best;
    }

    /** A tick's y: the item's place in the list, spread over {@code top} to {@code bottom}. */
    static float tickY(int position, int itemCount, float top, float bottom) {
        if (itemCount <= 1) return top;
        float fraction = Math.max(0f, Math.min(1f, position / (float) (itemCount - 1)));
        return top + fraction * (bottom - top);
    }

    /** Shows and hides a view with a short fade; without animation when the system has them off. */
    static final class Fader {
        private final View view;
        private boolean shown;

        Fader(@NonNull View view) {
            this.view = view;
            this.shown = view.getVisibility() == View.VISIBLE;
        }

        boolean isShown() {
            return shown;
        }

        void set(boolean show) {
            if (show == shown) return;
            shown = show;
            view.animate().cancel();
            if (!ChatWorkingIndicator.animationsEnabled() || !view.isAttachedToWindow()) {
                view.setAlpha(1f);
                view.setVisibility(show ? View.VISIBLE : View.GONE);
                return;
            }
            if (show) {
                view.setAlpha(0f);
                view.setVisibility(View.VISIBLE);
                view.animate().alpha(1f).setDuration(150).start();
            } else {
                view.animate().alpha(0f).setDuration(150).withEndAction(() -> {
                    if (!shown) view.setVisibility(View.GONE);
                }).start();
            }
        }
    }
}
