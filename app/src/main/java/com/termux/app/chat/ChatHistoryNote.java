package com.termux.app.chat;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

/** The muted line above the first loaded message: older ones are loading, could not be loaded, or there are none. */
final class ChatHistoryNote extends RecyclerView.ItemDecoration {
    static final String LOADING = "Loading earlier messages…";
    static final String FAILED = "Could not load earlier messages. Scroll up to try again.";
    static final String START = "Start of the conversation";

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int height;
    @Nullable private String text;

    ChatHistoryNote(int color, float textSizePx, int paddingPx) {
        paint.setColor(color);
        paint.setTextSize(textSizePx);
        paint.setTextAlign(Paint.Align.CENTER);
        height = Math.round(paint.descent() - paint.ascent()) + 2 * paddingPx;
    }

    /** Shows {@code next}, or nothing for null. */
    void set(@NonNull RecyclerView list, @Nullable String next) {
        if (java.util.Objects.equals(text, next)) return;
        boolean resize = (text == null) != (next == null);
        text = next;
        if (resize) list.invalidateItemDecorations();
        else list.invalidate();
    }

    @Nullable
    String text() {
        return text;
    }

    @Override
    public void getItemOffsets(@NonNull Rect out, @NonNull View view, @NonNull RecyclerView list,
                               @NonNull RecyclerView.State state) {
        out.set(0, text != null && list.getChildAdapterPosition(view) == 0 ? height : 0, 0, 0);
    }

    @Override
    public void onDraw(@NonNull Canvas canvas, @NonNull RecyclerView list, @NonNull RecyclerView.State state) {
        if (text == null || list.getChildCount() == 0) return;
        View first = list.getChildAt(0);
        if (list.getChildAdapterPosition(first) != 0) return;
        RecyclerView.LayoutParams lp = (RecyclerView.LayoutParams) first.getLayoutParams();
        float bottom = first.getTop() - lp.topMargin + first.getTranslationY();
        canvas.drawText(text, list.getWidth() / 2f, bottom - height / 2f - (paint.ascent() + paint.descent()) / 2f,
            paint);
    }
}
