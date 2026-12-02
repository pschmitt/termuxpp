package dev.pschmitt.termux.api.apis;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.graphics.ColorUtils;

import com.google.android.material.color.MaterialColors;

import dev.pschmitt.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxPropertyConstants;

import java.io.File;

/**
 * The pieces of the {@code tpp ui} pickers (the command palette and {@code tpp ui picker}) that the
 * {@code tpp dialog} widgets are built from, so a dialog looks like the rest of the app: the filled
 * search pill for text fields, the palette's rounded rows for choices, its round tonal icon
 * containers, and the picker position of {@code terminal-picker-position}.
 * <p>
 * The icons are the app's own {@code ui_ic_*} drawables, looked up by name: they live in the app,
 * which this component is merged into.
 */
final class DialogUi {

    private DialogUi() {}

    static int dp(@NonNull Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static int color(@NonNull Context context, int attr, int fallback) {
        return MaterialColors.getColor(context, attr, fallback);
    }

    static int primary(@NonNull Context context) {
        return color(context, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary, 0xFF6A3FB5);
    }

    /** The app icon {@code ui_ic_<name>} ({@code program-rust} is {@code ui_ic_program_rust}). */
    @Nullable
    static Drawable uiIcon(@NonNull Context context, @NonNull String name) {
        int id = uiIconId(context, name);
        if (id == 0) return null;
        Drawable drawable = AppCompatResources.getDrawable(context, id);
        return drawable == null ? null : drawable.mutate();
    }

    @SuppressWarnings("DiscouragedApi")
    static int uiIconId(@NonNull Context context, @NonNull String name) {
        if (name.isEmpty() || !name.matches("[a-z0-9-]+")) return 0;
        return context.getResources().getIdentifier("ui_ic_" + name.replace('-', '_'), "drawable",
            context.getPackageName());
    }

    /** The icon a call asked for, or null. */
    static final class Icon {
        final Drawable drawable;
        /** An app icon or a glyph, tinted like the palette icons; an image keeps its colours. */
        final boolean tint;

        Icon(Drawable drawable, boolean tint) {
            this.drawable = drawable;
            this.tint = tint;
        }
    }

    /**
     * The icon of a call: {@code input_icon} names an app icon, {@code input_icon_path} is an image
     * file, {@code input_icon_glyph} is text (an emoji, a Nerd Font glyph) drawn as an icon.
     *
     * @throws IllegalArgumentException when the icon cannot be shown, with the reason.
     */
    @Nullable
    static Icon icon(@NonNull Context context, @NonNull android.content.Intent intent) {
        String name = intent.getStringExtra("input_icon");
        if (name != null && !name.isEmpty()) {
            Drawable drawable = uiIcon(context, name);
            if (drawable == null) throw new IllegalArgumentException("Unknown icon: " + name);
            return new Icon(drawable, true);
        }
        String path = intent.getStringExtra("input_icon_path");
        if (path != null && !path.isEmpty()) {
            Bitmap bitmap = decode(path, dp(context, 80));
            if (bitmap == null) throw new IllegalArgumentException("Cannot read the icon image " + path);
            return new Icon(new BitmapDrawable(context.getResources(), bitmap), false);
        }
        String glyph = intent.getStringExtra("input_icon_glyph");
        if (glyph != null && !glyph.isEmpty()) return new Icon(new Glyph(glyph, dp(context, 20)), true);
        return null;
    }

    /** An image file scaled down to about {@code size} pixels, or null if it cannot be read. */
    @Nullable
    static Bitmap decode(@NonNull String path, int size) {
        if (!new File(path).canRead()) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        int sample = 1;
        while (Math.min(bounds.outWidth, bounds.outHeight) / (sample * 2) >= size) sample *= 2;
        options.inSampleSize = sample;
        return BitmapFactory.decodeFile(path, options);
    }

    /**
     * An icon in a round tonal container, like the palette rows and the Settings rows. An image fills
     * the circle; an app icon or a glyph sits in its middle, in the container's text colour.
     */
    @NonNull
    static View iconContainer(@NonNull Context context, @NonNull Icon icon, int size) {
        FrameLayout container = new FrameLayout(context);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(color(context, dev.pschmitt.termux.shared.R.attr.termuxUiContainer, 0xFFE9DDFF));
        container.setBackground(circle);
        ImageView image = new ImageView(context);
        image.setImageDrawable(icon.drawable);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (icon.tint) {
            image.setImageTintList(ColorStateList.valueOf(
                color(context, dev.pschmitt.termux.shared.R.attr.termuxUiOnContainer, 0xFF22005D)));
            int inner = size / 2;
            container.addView(image, new FrameLayout.LayoutParams(inner, inner, Gravity.CENTER));
        } else {
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            container.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            container.setClipToOutline(true);
            container.addView(image, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
        }
        return container;
    }

    /**
     * The title row of a dialog: the icon in its container, then the title in the dialog headline
     * style with the subtitle under it in the secondary text colour. The alert dialogs use it as
     * their custom title, the sheets put it on top.
     */
    @NonNull
    static View header(@NonNull Context context, @Nullable String title, @Nullable String subtitle,
                       @Nullable Icon icon) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPaddingRelative(dp(context, 24), dp(context, 24), dp(context, 24), dp(context, 8));
        boolean texts = title != null || subtitle != null;
        if (icon != null) {
            int size = dp(context, 40);
            LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(size, size);
            if (texts) layout.setMarginEnd(dp(context, 16));
            row.addView(iconContainer(context, icon, size), layout);
        }
        if (texts) {
            LinearLayout column = new LinearLayout(context);
            column.setOrientation(LinearLayout.VERTICAL);
            if (title != null) {
                TextView text = new TextView(context);
                text.setText(title);
                text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
                text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                text.setTextColor(color(context, android.R.attr.textColorPrimary, 0xFF1C1B1F));
                text.setMaxLines(2);
                text.setEllipsize(TextUtils.TruncateAt.END);
                column.addView(text);
            }
            if (subtitle != null) {
                TextView text = new TextView(context);
                text.setText(subtitle);
                text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                text.setTextColor(color(context, android.R.attr.textColorSecondary, 0xFF49454F));
                text.setMaxLines(3);
                text.setEllipsize(TextUtils.TruncateAt.END);
                if (title != null) text.setPadding(0, dp(context, 2), 0, 0);
                column.addView(text);
            }
            row.addView(column, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        return row;
    }

    @NonNull
    static View header(@NonNull Context context, @Nullable String title, @Nullable Icon icon) {
        return header(context, title, null, icon);
    }

    /** The message under the title: the dialog body text style. */
    @NonNull
    static TextView message(@NonNull Context context, @NonNull CharSequence value) {
        TextView text = new TextView(context);
        text.setText(value);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        text.setLineSpacing(0, 1.15f);
        text.setTextColor(color(context, android.R.attr.textColorSecondary, 0xFF49454F));
        text.setPaddingRelative(dp(context, 24), 0, dp(context, 24), dp(context, 8));
        return text;
    }

    /** A text field in the filled pill of the palette search: an optional leading icon and action button. */
    static final class Pill {
        final LinearLayout view;
        final EditText input;
        /** The trailing button (the password eye), hidden until it is given an icon. */
        final ImageButton action;

        Pill(@NonNull Context context, @Nullable String leadingIcon, @Nullable CharSequence hint) {
            view = new LinearLayout(context);
            view.setOrientation(LinearLayout.HORIZONTAL);
            view.setGravity(Gravity.CENTER_VERTICAL);
            view.setMinimumHeight(dp(context, 52));
            view.setPaddingRelative(dp(context, 16), 0, dp(context, 4), 0);
            GradientDrawable fill = new GradientDrawable();
            fill.setCornerRadius(dp(context, 30));
            fill.setColor(color(context, dev.pschmitt.termux.shared.R.attr.termuxUiSearch, 0xFFECE6F0));
            view.setBackground(fill);
            int muted = color(context, android.R.attr.textColorSecondary, 0xFF49454F);
            Drawable lead = leadingIcon == null ? null : uiIcon(context, leadingIcon);
            if (lead != null) {
                ImageView image = new ImageView(context);
                image.setImageDrawable(lead);
                image.setImageTintList(ColorStateList.valueOf(muted));
                image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(dp(context, 22), dp(context, 22));
                layout.setMarginEnd(dp(context, 12));
                view.addView(image, layout);
            }
            input = new EditText(context);
            input.setBackground(null);
            input.setPadding(0, dp(context, 14), 0, dp(context, 14));
            input.setMinHeight(dp(context, 52));
            input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            input.setTextColor(color(context, android.R.attr.textColorPrimary, 0xFF1C1B1F));
            input.setHintTextColor(muted);
            if (hint != null) input.setHint(hint);
            view.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            action = new ImageButton(context);
            action.setBackground(ripple(context, true));
            action.setImageTintList(ColorStateList.valueOf(muted));
            action.setVisibility(View.GONE);
            view.addView(action, new LinearLayout.LayoutParams(dp(context, 44), dp(context, 44)));
        }

        /** Margins that line the pill up with the palette's search bar. */
        LinearLayout.LayoutParams layout(@NonNull Context context) {
            LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            layout.setMarginStart(dp(context, 20));
            layout.setMarginEnd(dp(context, 20));
            layout.topMargin = dp(context, 4);
            layout.bottomMargin = dp(context, 8);
            return layout;
        }
    }

    /** A palette row: a leading icon in its container, then the text. */
    @NonNull
    static LinearLayout row(@NonNull Context context, @NonNull CharSequence label, @Nullable Icon icon) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPaddingRelative(dp(context, icon != null ? 12 : 16), dp(context, 8), dp(context, 16), dp(context, 8));
        row.setMinimumHeight(dp(context, icon != null ? 56 : 48));
        row.setClickable(true);
        row.setFocusable(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) row.setForeground(ripple(context, false));
        if (icon != null) {
            int size = dp(context, 40);
            LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(size, size);
            layout.setMarginEnd(dp(context, 14));
            row.addView(iconContainer(context, icon, size), layout);
        }
        TextView text = new TextView(context);
        text.setText(label);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        text.setTextColor(color(context, android.R.attr.textColorPrimary, 0xFF1C1B1F));
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return row;
    }

    /** The palette's selection: a rounded fill in the primary colour, or none. */
    static void highlight(@NonNull View row, boolean selected) {
        if (!selected) {
            row.setBackground(null);
            return;
        }
        GradientDrawable fill = new GradientDrawable();
        fill.setCornerRadius(dp(row.getContext(), 16));
        fill.setColor(ColorUtils.setAlphaComponent(primary(row.getContext()), 40));
        row.setBackground(fill);
    }

    /** A list of palette rows, padded like the palette's. */
    @NonNull
    static LinearLayout list(@NonNull Context context) {
        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPaddingRelative(dp(context, 8), dp(context, 4), dp(context, 8), dp(context, 8));
        return list;
    }

    @Nullable
    private static Drawable ripple(@NonNull Context context, boolean borderless) {
        TypedValue value = new TypedValue();
        context.getTheme().resolveAttribute(borderless ? android.R.attr.selectableItemBackgroundBorderless
            : android.R.attr.selectableItemBackground, value, true);
        return value.resourceId == 0 ? null : AppCompatResources.getDrawable(context, value.resourceId);
    }

    /** Whether dialogs go to the top of the screen ({@code terminal-picker-position}), like the pickers. */
    static boolean atTop() {
        TermuxAppSharedProperties properties = TermuxAppSharedProperties.getProperties();
        if (properties == null) return true;
        Object position = properties.getInternalPropertyValue(TermuxPropertyConstants.KEY_TERMINAL_PICKER_POSITION, true);
        // There is no terminal view behind a dialog of the API: "terminal" means the top as well.
        return !TermuxPropertyConstants.PICKER_POSITION_CENTER.equals(position);
    }

    /** Move a shown dialog to the top of the screen when the pickers go there. */
    static void place(@NonNull android.app.Dialog dialog) {
        if (!atTop()) return;
        Window window = dialog.getWindow();
        if (window == null) return;
        WindowManager.LayoutParams params = window.getAttributes();
        params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        params.y = 0;
        window.setAttributes(params);
    }

    /** Text drawn as an icon: an emoji or a Nerd Font glyph. */
    static final class Glyph extends Drawable {
        private final String text;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int size;

        Glyph(@NonNull String text, int size) {
            this.text = text;
            this.size = size;
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(size);
            File font = new File(dev.pschmitt.termux.shared.termux.TermuxConstants.TERMUX_FONT_FILE_PATH);
            if (font.canRead()) {
                try {
                    paint.setTypeface(Typeface.createFromFile(font));
                } catch (RuntimeException ignored) {
                    // The default font then.
                }
            }
        }

        @Override public void draw(@NonNull Canvas canvas) {
            Rect bounds = getBounds();
            Paint.FontMetrics metrics = paint.getFontMetrics();
            float baseline = bounds.exactCenterY() - (metrics.ascent + metrics.descent) / 2;
            canvas.drawText(text, bounds.exactCenterX(), baseline, paint);
        }

        @Override public void setTintList(@Nullable ColorStateList tint) {
            if (tint != null) paint.setColor(tint.getDefaultColor());
            invalidateSelf();
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(@Nullable ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
    }
}
