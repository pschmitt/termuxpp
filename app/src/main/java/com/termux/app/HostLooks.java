package com.termux.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.termux.R;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * What stands before a computer's name: its own icon in its own colour, as tmux-harness's web UI shows it. The
 * gateway tells of them ({@code looks}, docs/app-api.md there); what it told last is kept for when there is no
 * connection. A computer it says nothing of is a server in the colour of the text around it.
 *
 * <p>Main thread.
 */
public final class HostLooks {
    private static final class Look {
        @Nullable final Integer color;
        @NonNull final String icon;

        Look(@Nullable Integer color, @NonNull String icon) {
            this.color = color;
            this.icon = icon;
        }
    }

    private static Map<String, Look> looks = Collections.emptyMap();
    @NonNull private static String told = "{}";
    @Nullable private static File file;
    /** Changes with the looks and the font. */
    private static int version;
    /** The font of the terminal, which may have the characters of a Nerd Font. */
    @Nullable private static Typeface font;

    private HostLooks() { }

    /** Reads what was kept. Once, when the app starts. */
    public static void init(@NonNull Context context) {
        file = new File(context.getNoBackupFilesDir(), "host-looks.json");
        JSONObject kept = new JSONObject();
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            kept = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException | JSONException ignored) {
            // Nothing was told yet
        }
        set(kept);
    }

    /** Takes {@code looks} as the gateway sends them, and keeps them. Returns whether they are others than before. */
    public static boolean tell(@NonNull JSONObject next) {
        if (next.toString().equals(told)) return false;
        set(next);
        if (file == null) return true;
        File fresh = new File(file.getPath() + ".new");
        try (OutputStream out = new FileOutputStream(fresh)) {
            out.write(told.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            return true;
        }
        // Else they are told again after the next start
        fresh.renameTo(file);
        return true;
    }

    private static void set(@NonNull JSONObject next) {
        Map<String, Look> all = new HashMap<>();
        for (Iterator<String> hosts = next.keys(); hosts.hasNext(); ) {
            String host = hosts.next();
            JSONObject look = next.optJSONObject(host);
            if (look == null) continue;
            Integer color = null;
            try {
                if (look.has("color")) color = Color.parseColor(look.optString("color")) | 0xFF000000;
            } catch (IllegalArgumentException ignored) {
                // A way to write colours that came later
            }
            all.put(key(host), new Look(color, look.optString("icon", "")));
        }
        looks = all;
        told = next.toString();
        version++;
    }

    public static void setFont(@Nullable Typeface next) {
        if (Objects.equals(font, next)) return;
        font = next;
        version++;
    }

    /** Another one means that icons have to be drawn anew. */
    public static int version() {
        return version;
    }

    /** One daemon tells the short name of its host, another one the long one. */
    @NonNull
    private static String key(@NonNull String host) {
        return host.trim().split("\\.", 2)[0].toLowerCase(Locale.ROOT);
    }

    /** Puts the icon of {@code host}, {@code dp} wide, before the text of {@code view}; null takes it away. */
    public static void before(@NonNull TextView view, @Nullable String host, int plain, int dp) {
        Drawable[] around = view.getCompoundDrawablesRelative();
        if (host == null) {
            if (around[0] instanceof Icon) view.setCompoundDrawablesRelative(null, around[1], around[2], around[3]);
            return;
        }
        if (around[0] instanceof Icon && ((Icon) around[0]).is(host, plain)) return;
        Drawable icon = icon(view.getContext(), host, plain);
        float density = view.getResources().getDisplayMetrics().density;
        icon.setBounds(0, 0, Math.round(dp * density), Math.round(dp * density));
        view.setCompoundDrawablesRelative(icon, around[1], around[2], around[3]);
        view.setCompoundDrawablePadding(Math.round((dp > 16 ? 8 : 5) * density));
    }

    /** {@code plain}: the colour of a computer that has none. */
    @NonNull
    public static Drawable icon(@NonNull Context context, @NonNull String host, int plain) {
        Look look = looks.get(key(host));
        int color = plain;
        if (look != null && look.color != null) {
            boolean dark = ColorUtils.calculateLuminance(ContextCompat.getColor(context, R.color.ui_surface)) < 0.5;
            color = visible(look.color, dark);
        }
        String name = look == null ? "" : look.icon;
        if (!name.isEmpty() && !name.matches("[a-z0-9-]+") && font != null) {
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setTypeface(font);
            if (paint.hasGlyph(name)) {
                paint.setColor(color);
                return new Icon(host, plain, null, name, paint);
            }
        }
        Drawable drawable = ContextCompat.getDrawable(context, drawable(name)).mutate();
        drawable.setTintList(ColorStateList.valueOf(color));
        return new Icon(host, plain, drawable, null, null);
    }

    @DrawableRes
    static int drawable(@NonNull String icon) {
        switch (icon) {
            case "laptop": return R.drawable.ui_ic_host_laptop;
            case "desktop": return R.drawable.ui_ic_host_desktop;
            case "monitor": return R.drawable.ui_ic_host_monitor;
            case "home": return R.drawable.ui_ic_host_home;
            case "cloud": return R.drawable.ui_ic_host_cloud;
            // Both a flat box with two lights
            case "mini":
            case "nas": return R.drawable.ui_ic_host_nas;
            case "board": return R.drawable.ui_ic_host_board;
            case "router": return R.drawable.ui_ic_host_router;
            case "phone": return R.drawable.ui_ic_host_phone;
            case "tablet": return R.drawable.ui_ic_host_tablet;
            default: return R.drawable.ui_ic_computer;
        }
    }

    /**
     * The colours are those of a prompt in a dark terminal: as light or dark as it takes to be seen, by the
     * lightness of OKLCH and the limits of the web UI.
     */
    static int visible(int color, boolean dark) {
        double r = linear(Color.red(color)), g = linear(Color.green(color)), b = linear(Color.blue(color));
        double l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
        double m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
        double s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
        double light = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s;
        double wanted = dark ? Math.max(light, 0.7) : Math.min(light, 0.58);
        if (wanted == light) return color;
        // Another lightness moves the three by the same amount
        l += wanted - light;
        m += wanted - light;
        s += wanted - light;
        l = l * l * l;
        m = m * m * m;
        s = s * s * s;
        return Color.rgb(coded(4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s),
            coded(-1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s),
            coded(-0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s));
    }

    private static double linear(int part) {
        double c = part / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static int coded(double c) {
        c = Math.max(0, Math.min(1, c));
        return (int) Math.round(255 * (c <= 0.0031308 ? 12.92 * c : 1.055 * Math.pow(c, 1 / 2.4) - 0.055));
    }

    /** Knows whose icon it is, so that a row that is bound again keeps it. */
    private static final class Icon extends Drawable {
        private final String host;
        private final int plain;
        private final int drawnAt = version;
        @Nullable private final Drawable drawable;
        @Nullable private final String glyph;
        @Nullable private final Paint paint;

        Icon(@NonNull String host, int plain, @Nullable Drawable drawable, @Nullable String glyph, @Nullable Paint paint) {
            this.host = host;
            this.plain = plain;
            this.drawable = drawable;
            this.glyph = glyph;
            this.paint = paint;
        }

        boolean is(@NonNull String other, int otherPlain) {
            return drawnAt == version && plain == otherPlain && host.equals(other);
        }

        @Override
        protected void onBoundsChange(@NonNull Rect bounds) {
            if (drawable != null) {
                drawable.setBounds(bounds);
                return;
            }
            // As large as fits: the characters are of many sizes
            Rect ink = new Rect();
            paint.setTextSize(100);
            paint.getTextBounds(glyph, 0, glyph.length(), ink);
            int size = Math.max(1, Math.max(ink.width(), ink.height()));
            paint.setTextSize(100f * Math.min(bounds.width(), bounds.height()) / size);
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            if (drawable != null) {
                drawable.draw(canvas);
                return;
            }
            Rect ink = new Rect();
            paint.getTextBounds(glyph, 0, glyph.length(), ink);
            canvas.drawText(glyph, getBounds().exactCenterX() - ink.exactCenterX(),
                getBounds().exactCenterY() - ink.exactCenterY(), paint);
        }

        @Override
        public void setAlpha(int alpha) {
            if (drawable != null) drawable.setAlpha(alpha);
            else paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter filter) {
            if (drawable != null) drawable.setColorFilter(filter);
            else paint.setColorFilter(filter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
