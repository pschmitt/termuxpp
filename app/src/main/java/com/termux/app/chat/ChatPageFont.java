package com.termux.app.chat;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.app.terminal.TerminalAppearance;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

import dev.pschmitt.termux.shared.termux.TermuxConfigDirs;
import dev.pschmitt.termux.shared.termux.TermuxConstants;

/**
 * The file of a font setting that names one: a path, or the terminal's font. Only this goes to the page, which cannot
 * name a file itself.
 */
final class ChatPageFont {
    /** The page takes no larger one. */
    private static final long LARGEST = 24L * 1024 * 1024;

    final String name;
    /** Another one for another file. */
    final String tag;
    @Nullable private final File file;
    @Nullable private final String asset;

    private ChatPageFont(@NonNull String name, @NonNull String tag, @Nullable File file, @Nullable String asset) {
        this.name = name;
        this.tag = tag;
        this.file = file;
        this.asset = asset;
    }

    /** Null when the setting names no file, or none that can be used. */
    @Nullable
    static ChatPageFont of(@NonNull Context context, @Nullable String spec) {
        String font = spec == null ? "" : spec.trim();
        if (!font.equalsIgnoreCase("terminal")) return of(font);
        TerminalAppearance.Setting setting = TerminalAppearance.Setting.FONT;
        String choice = setting.selection(context);
        if (TerminalAppearance.DEFAULT.equals(choice)) return null;
        if (TerminalAppearance.CONFIG.equals(choice))
            return of(TermuxConfigDirs.resolveFile(TerminalAppearance.configPaths(), setting.configFile, true));
        return new ChatPageFont(choice, "asset " + choice, null, setting.assetDirectory + "/" + choice);
    }

    @Nullable
    static ChatPageFont of(@NonNull String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (!path.contains("/") || !lower.endsWith(".ttf") && !lower.endsWith(".otf")) return null;
        return of(new File(path.startsWith("~/") ? TermuxConstants.TERMUX_HOME_DIR_PATH + path.substring(1) : path));
    }

    @Nullable
    private static ChatPageFont of(@NonNull File file) {
        if (!file.isFile() || !file.canRead() || file.length() == 0 || file.length() > LARGEST) return null;
        String path;
        try {
            // Files of the Nix store all have the same time, but another one has another path behind the link
            path = file.getCanonicalPath();
        } catch (IOException e) {
            path = file.getAbsolutePath();
        }
        return new ChatPageFont(file.getName(), Integer.toHexString(path.hashCode()) + " " + file.length() + " "
            + file.lastModified(), file, null);
    }

    @NonNull
    byte[] read(@NonNull Context context) throws IOException {
        try (InputStream in = file != null ? new FileInputStream(file) : context.getAssets().open(asset)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] chunk = new byte[65536];
            for (int n; (n = in.read(chunk)) > 0; ) bytes.write(chunk, 0, n);
            return bytes.toByteArray();
        }
    }
}
