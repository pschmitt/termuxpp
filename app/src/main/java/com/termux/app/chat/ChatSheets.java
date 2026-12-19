package com.termux.app.chat;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;

/**
 * The Chat View's bottom sheets. They are {@link BottomSheetDialog}s so that a downward drag closes them, like
 * the terminal's context menu; the look comes from the content view's own background.
 */
final class ChatSheets {
    private ChatSheets() { }

    /** A sheet to fill with {@link #show}. Dismissal callbacks are set on the returned dialog as usual. */
    @NonNull
    static BottomSheetDialog create(@NonNull Context context) {
        return new BottomSheetDialog(context);
    }

    /**
     * Shows {@code content} as a draggable sheet.
     *
     * @param dim dim amount behind the sheet
     * @param height {@link ViewGroup.LayoutParams#WRAP_CONTENT} or a height in pixels for the content
     * @param resizeForKeyboard true for sheets with text fields: the window shrinks to the space above the
     *     keyboard, which keeps the sheet and its focused field visible
     *
     * <p>A scrolling child must be a {@link androidx.core.widget.NestedScrollView} or a RecyclerView, so that it
     * scrolls without dragging the sheet.
     */
    static void show(@NonNull BottomSheetDialog dialog, @NonNull View content, float dim, int height,
                     boolean resizeForKeyboard) {
        dialog.setContentView(content, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));

        // Material paints its own surface and shape behind the content when the sheet is first laid out. The
        // content brings its background, so that one is removed again.
        FrameLayout container = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (container != null) {
            container.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (v.getBackground() != null) v.setBackground(null);
            });
        }

        Window window = dialog.getWindow();
        if (window != null) {
            window.setDimAmount(dim);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            if (resizeForKeyboard) {
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            }
        }

        // Configure the behavior before the first measure.
        BottomSheetBehavior<FrameLayout> behavior = dialog.getBehavior();
        behavior.setFitToContents(true);
        behavior.setDraggable(true);
        behavior.setHideable(true);
        // A downward drag dismisses, there is no collapsed state in between.
        behavior.setSkipCollapsed(true);
        // Material removes the rounded corners of an expanded sheet; the content draws its own.
        behavior.setShouldRemoveExpandedCorners(false);
        dialog.setOnShowListener(d -> behavior.setState(BottomSheetBehavior.STATE_EXPANDED));
        dialog.show();
    }
}
