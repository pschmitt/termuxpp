package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;

/**
 * What the traditional composer's action row says of the agent, between the attach button and the microphone: the
 * model and the reasoning effort, each a button to switch it. With too little room the model is cut off, and the
 * effort goes before the model gets unreadable. The permission mode is in the info sheet: its icon beside the model
 * (a pencil) read as a button to edit the model.
 */
final class ChatComposerInfo extends ViewGroup {
    final TextView model;
    final TextView effort;

    ChatComposerInfo(@NonNull Context context, int fg, int muted) {
        super(context);
        model = text(context, fg);
        model.setTypeface(Build.VERSION.SDK_INT >= 28 ? Typeface.create(Typeface.DEFAULT, 600, false)
            : Typeface.create("sans-serif-medium", Typeface.NORMAL));
        model.setPadding(dp(8), 0, dp(8), 0);
        ripple(model, fg, dp(16));
        asButton(model);
        effort = text(context, muted);
        effort.setPadding(dp(8), 0, dp(8), 0);
        ripple(effort, fg, dp(16));
        asButton(effort);
        setTextSize(16f);
    }

    /** Read as a button while it can be tapped. */
    private static void asButton(@NonNull TextView t) {
        ViewCompat.setAccessibilityDelegate(t, new AccessibilityDelegateCompat() {
            @Override
            public void onInitializeAccessibilityNodeInfo(@NonNull View host, @NonNull AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                if (host.isClickable()) info.setClassName(Button.class.getName());
            }
        });
    }

    @NonNull
    private TextView text(@NonNull Context context, int color) {
        TextView t = new TextView(context);
        t.setTextColor(color);
        t.setSingleLine();
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMinHeight(dp(48));
        t.setMinWidth(dp(48));
        t.setVisibility(GONE);
        addView(t);
        return t;
    }

    private void ripple(@NonNull View v, int color, int radius) {
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(radius);
        mask.setColor(Color.BLACK);
        // InsetDrawable's padding would replace the view's own
        int l = v.getPaddingLeft();
        int t = v.getPaddingTop();
        int r = v.getPaddingRight();
        int b = v.getPaddingBottom();
        v.setBackground(new InsetDrawable(new RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(color, 60)), null, mask), 0, dp(6), 0, dp(6)));
        v.setPadding(l, t, r, b);
    }

    /** Follows the chat font size: a little smaller than the field, and not without end. */
    void setTextSize(float sp) {
        float size = Math.min(20f, Math.max(12f, sp * 0.9f));
        model.setTextSize(size);
        effort.setTextSize(size);
    }

    /** {@code levels}: whether the model has efforts to choose from. */
    void bind(@Nullable String modelName, @Nullable String effortName, boolean levels) {
        set(model, modelName);
        model.setContentDescription(modelName == null ? null : "Model: " + modelName);
        set(effort, effortName);
        effort.setContentDescription(effortName == null ? null : "Reasoning effort: " + effortName);
        effort.setClickable(levels);
        effort.setFocusable(levels);
    }

    private static void set(@NonNull TextView t, @Nullable String text) {
        String next = text == null ? "" : text;
        if (!next.contentEquals(t.getText())) t.setText(next);
        int visibility = next.isEmpty() ? GONE : VISIBLE;
        if (t.getVisibility() != visibility) t.setVisibility(visibility);
    }

    /** Whether the effort has room beside the model: {@code least} is what the model keeps at any rate. */
    static boolean effortFits(int model, int effort, int room, int least) {
        return Math.min(model, least) + effort <= room;
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE / 2
            : MeasureSpec.getSize(widthSpec);
        int free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        int height = dp(48);
        model.measure(free, free);
        effort.measure(free, free);
        int modelW = model.getVisibility() == GONE ? 0 : model.getMeasuredWidth();
        int effortW = effort.getVisibility() == GONE ? 0 : effort.getMeasuredWidth();
        if (effortW > 0 && !effortFits(modelW, effortW, width, dp(88))) effortW = 0;
        modelW = Math.min(modelW, width - effortW);
        height = Math.max(height, Math.max(modelW > 0 ? model.getMeasuredHeight() : 0,
            effortW > 0 ? effort.getMeasuredHeight() : 0));
        int h = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
        model.measure(MeasureSpec.makeMeasureSpec(Math.max(0, modelW), MeasureSpec.EXACTLY), h);
        effort.measure(MeasureSpec.makeMeasureSpec(effortW, MeasureSpec.EXACTLY), h);
        setMeasuredDimension(resolveSize(modelW + effortW, widthSpec), resolveSize(height, heightSpec));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int x = 0;
        for (View child : new View[] {model, effort}) {
            int w = child.getVisibility() == GONE ? 0 : child.getMeasuredWidth();
            int top = (b - t - child.getMeasuredHeight()) / 2;
            int left = rtl ? r - l - x - w : x;
            child.layout(left, top, left + w, top + child.getMeasuredHeight());
            x += w;
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
