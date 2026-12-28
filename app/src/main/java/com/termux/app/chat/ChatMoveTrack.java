package com.termux.app.chat;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

/** The progress line of a conversation that moves to another host: how much is copied, or that something goes on. */
public final class ChatMoveTrack extends View {
    private static final long ROUND_MS = 1600;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    @Nullable private ChatMoving moving;

    public ChatMoveTrack(@NonNull Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setVisibility(GONE);
    }

    /** Null hides it. */
    public void bind(@Nullable ChatMoving next) {
        moving = next;
        int visibility = next == null ? GONE : VISIBLE;
        if (getVisibility() != visibility) setVisibility(visibility);
        invalidate();
    }

    /** The line of a conversation whose move failed, until the user has read why; else null. */
    @Nullable
    public static String lost(@NonNull Context context, @NonNull ChatModels.Session s) {
        return lost(context, s.host, s.endpointUrl, s.id);
    }

    @Nullable
    public static String lost(@NonNull Context context, @NonNull ChatShelf.Item item) {
        return lost(context, item.host, item.endpointUrl, item.id);
    }

    @Nullable
    private static String lost(@NonNull Context context, @Nullable String host, @Nullable String endpoint, @NonNull String id) {
        ChatGateway gateway = ChatGateway.get();
        ChatMove move = gateway.moveOf(host, endpoint, id);
        return move == null || !move.hasFailed() ? null
            : context.getString(com.termux.R.string.ui_move_failed, gateway.labelOf(move.to));
    }

    /** Red while the other host waits for an answer, else blue. */
    static int color(@NonNull Context context, @NonNull ChatMoving moving) {
        return moving.asks() ? ChatStateColors.failed(context) : ChatStateColors.running(context);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        if (moving == null) return;
        int color = color(getContext(), moving);
        float w = getWidth();
        paint.setColor(ColorUtils.setAlphaComponent(color, 56));
        bar(canvas, 0, w);
        int percent = moving.percent();
        if (percent >= 0) {
            paint.setColor(color);
            if (percent > 0) bar(canvas, 0, Math.max(getHeight(), w * percent / 100f));
        } else if (moving.isHeld() || !ChatWorkingIndicator.animationsEnabled()) {
            paint.setColor(ColorUtils.setAlphaComponent(color, moving.isHeld() ? 89 : 128));
            bar(canvas, 0, w);
        } else {
            paint.setColor(color);
            float at = (SystemClock.uptimeMillis() % ROUND_MS) / (float) ROUND_MS;
            float eased = at * at * (3 - 2 * at);
            float start = w * (1.3f * eased - 0.3f);
            bar(canvas, Math.max(0, start), Math.min(w, start + 0.3f * w));
            postInvalidateOnAnimation();
        }
    }

    private void bar(@NonNull Canvas canvas, float from, float to) {
        float r = getHeight() / 2f;
        if (to <= from) return;
        if (getLayoutDirection() == LAYOUT_DIRECTION_RTL) canvas.drawRoundRect(getWidth() - to, 0, getWidth() - from, getHeight(), r, r, paint);
        else canvas.drawRoundRect(from, 0, to, getHeight(), r, r, paint);
    }
}
