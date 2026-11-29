package com.termux.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import com.termux.R;
import java.io.File;
import java.util.Locale;
import dev.pschmitt.termux.shared.termux.nix.TermuxNix;

/** Icons for shortcut metadata. Image paths are relative to the shortcuts directory. */
public final class ShortcutIcon {
    private ShortcutIcon() {}

    @Nullable public static Drawable load(Context context, Shortcuts.Shortcut shortcut) {
        String icon = shortcut.icon;
        if (icon == null) return null;
        int resource;
        switch (icon) {
            case "rocket": resource = R.drawable.ui_ic_rocket; break;
            case "sync": case "refresh": resource = R.drawable.ui_ic_refresh; break;
            case "terminal": resource = R.drawable.ui_ic_terminal; break;
            case "folder": resource = R.drawable.ui_ic_program_files; break;
            case "download": resource = R.drawable.ui_ic_program_download; break;
            case "web": resource = R.drawable.ui_ic_program_web; break;
            case "git": resource = R.drawable.ui_ic_program_git; break;
            case "settings": resource = R.drawable.ui_ic_settings; break;
            default: resource = 0;
        }
        if (resource != 0) return ContextCompat.getDrawable(context, resource);
        String lower = icon.toLowerCase(Locale.ROOT);
        if (icon.startsWith("/") || icon.contains("..") || !(lower.endsWith(".png") || lower.endsWith(".webp")))
            return null;
        File file = TermuxNix.resolveGuestPath(new File(shortcut.directory, icon));
        if (!file.isFile() || file.length() > 4 * 1024 * 1024) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), options);
        if (options.outWidth <= 0 || options.outHeight <= 0) return null;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 256)
            options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        Bitmap bitmap = BitmapFactory.decodeFile(file.getPath(), options);
        return bitmap == null ? null : new BitmapDrawable(context.getResources(), bitmap);
    }
}
