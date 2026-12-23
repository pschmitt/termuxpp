package com.termux.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.google.android.material.color.MaterialColors;
import com.termux.R;

/** The colours and building blocks that the sidebars and the new conversation sheet share. */
public final class PanelLook {
    public final int fg;
    public final int muted;
    public final int dim;
    /** The background of a panel, and of a field or button on it. */
    public final int panel;
    public final int raised;
    public final int selected;
    private final int chosen;
    public final int accent;
    public final int onAccent;
    public final int danger;
    private final int ripple;
    private final Context context;
    private final float density;

    /** {@code customAccent} replaces the theme's accent. */
    public PanelLook(@NonNull Context context, @Nullable Integer customAccent) {
        this.context = context;
        density = context.getResources().getDisplayMetrics().density;
        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        accent = customAccent != null ? customAccent
            : MaterialColors.getColor(context, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary, fg);
        onAccent = customAccent != null
            ? ColorUtils.calculateLuminance(customAccent) < 0.45 ? Color.WHITE : 0xFF141218
            : MaterialColors.getColor(context, dev.pschmitt.termux.shared.R.attr.termuxUiOnPrimary, surface);
        ripple = MaterialColors.getColor(context, dev.pschmitt.termux.shared.R.attr.termuxUiRipple,
            ColorUtils.setAlphaComponent(fg, 40));
        danger = ContextCompat.getColor(context, R.color.ui_danger);
        dim = ColorUtils.blendARGB(muted, surface, 0.18f);
        panel = ColorUtils.blendARGB(surface, fg, 0.035f);
        raised = ColorUtils.blendARGB(surface, fg, 0.09f);
        selected = ColorUtils.blendARGB(surface, accent, 0.18f);
        chosen = ColorUtils.blendARGB(surface, accent, 0.24f);
    }

    public int dp(float value) {
        return Math.round(value * density);
    }

    @NonNull
    public static Typeface medium() {
        return Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    @NonNull
    public LinearLayout column() {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    @NonNull
    public TextView text(int sp, int color, boolean strong) {
        TextView view = new TextView(context);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setTypeface(strong ? medium() : Typeface.SANS_SERIF);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        // Lay the text out in the width it has: a centred one would otherwise be scrolled into place on each draw
        view.setHorizontallyScrolling(false);
        return view;
    }

    /** One side of a switch, icon and label; {@link #bindSegment} shows whether it is on. */
    @NonNull
    public TextView segment(@DrawableRes int icon, @NonNull String label) {
        TextView view = text(14, muted, true);
        view.setText(label);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(dp(14), 0, dp(14), 0);
        Drawable drawable = ContextCompat.getDrawable(context, icon);
        if (drawable != null) {
            drawable = drawable.mutate();
            drawable.setBounds(0, 0, dp(17), dp(17));
            view.setCompoundDrawablesRelative(drawable, null, null, null);
            view.setCompoundDrawablePadding(dp(7));
        }
        return view;
    }

    public void bindSegment(@NonNull TextView view, boolean on) {
        if (view.isSelected() == on && view.getBackground() != null) return;
        view.setSelected(on);
        view.setTextColor(on ? accent : muted);
        view.setCompoundDrawableTintList(ColorStateList.valueOf(on ? accent : muted));
        view.setBackground(choice(on, Color.TRANSPARENT, dp(22)));
    }

    /** An icon that says nothing by itself. */
    @NonNull
    public ImageView icon(int size) {
        ImageView view = new ImageView(context);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        return view;
    }

    @NonNull
    public ImageView iconButton(@DrawableRes int icon, @NonNull String label, int color, int background) {
        ImageView view = new ImageView(context);
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setPadding(dp(12), dp(12), dp(12), dp(12));
        view.setImageResource(icon);
        view.setImageTintList(ColorStateList.valueOf(color));
        view.setContentDescription(label);
        view.setBackground(pressable(background, dp(24)));
        return view;
    }

    @NonNull
    public Drawable pressable(int color, float radius) {
        return new RippleDrawable(ColorStateList.valueOf(ripple), shape(color, radius), shape(Color.WHITE, radius));
    }

    /** The background of something that can be chosen: the chosen one has a tint and an outline in the accent. */
    @NonNull
    public Drawable choice(boolean on, int offColor, float radius) {
        if (!on) return pressable(offColor, radius);
        GradientDrawable fill = shape(chosen, radius);
        fill.setStroke(dp(1.5f), accent);
        return new RippleDrawable(ColorStateList.valueOf(ripple), fill, shape(Color.WHITE, radius));
    }

    @NonNull
    public static GradientDrawable shape(int color, float radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        return drawable;
    }

    /** {@code radii}: x and y for each corner, from the top left clockwise. */
    @NonNull
    public static GradientDrawable shape(int color, @NonNull float[] radii) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadii(radii);
        return drawable;
    }

    public static void show(@NonNull View view, boolean shown) {
        int visibility = shown ? View.VISIBLE : View.GONE;
        if (view.getVisibility() != visibility) view.setVisibility(visibility);
    }

    public static void setText(@NonNull TextView view, @Nullable String text) {
        String next = text == null ? "" : text;
        if (!next.contentEquals(view.getText())) view.setText(next);
    }
}
