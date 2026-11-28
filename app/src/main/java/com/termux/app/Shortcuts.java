package com.termux.app;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.pschmitt.termux.shared.termux.TermuxConstants;
import dev.pschmitt.termux.shared.termux.nix.TermuxNix;
import dev.pschmitt.termux.shared.termux.settings.properties.GestureCommandContext;

/**
 * Shortcuts: scripts in a {@code shortcuts} directory of the config directories, run by name in a new terminal
 * session from the shortcuts picker, the command palette or {@code tpp ui shortcuts}. The Nix guest's
 * {@code ~/.config/termuxpp/shortcuts} comes first and its scripts run in the guest; the native ones run in the
 * native shell. A name found in more than one directory is the first one's.
 */
public final class Shortcuts {

    /** The directory of the shortcuts in each config directory. */
    public static final String DIRECTORY = "shortcuts";

    public static final class Shortcut {
        @NonNull public final String name;
        @NonNull public final File file;
        /** Whether the script lives in the Nix guest's home and so runs there. */
        public final boolean guest;
        /** The script's path relative to its home, like {@code .config/termuxpp/shortcuts/deploy}. */
        @NonNull public final String homePath;

        Shortcut(@NonNull String name, @NonNull File file, boolean guest, @NonNull String homePath) {
            this.name = name;
            this.file = file;
            this.guest = guest;
            this.homePath = homePath;
        }

        /** The shell command that runs the script, from its home: names may hold spaces or quotes. */
        @NonNull
        public String command() {
            return "\"$HOME\"/'" + homePath.replace("'", "'\\''") + "'";
        }

        @NonNull
        public GestureCommandContext context() {
            return guest ? GestureCommandContext.NIX : GestureCommandContext.OUTER;
        }
    }

    private Shortcuts() {}

    /** The shortcuts of this moment, sorted by name. */
    @NonNull
    public static List<Shortcut> list() {
        return list(TermuxNix.configPaths(TermuxConstants.TERMUX_CONFIG_DIR_PATHS_LIST),
            TermuxConstants.TERMUX_CONFIG_DIR_PATHS_LIST, TermuxConstants.TERMUX_HOME_DIR_PATH);
    }

    /**
     * @param configDirs the config directories in lookup order: the guest's (if any) and then {@code nativeDirs}.
     * @param nativeDirs the native config directories, all under {@code nativeHome}.
     */
    @VisibleForTesting
    @NonNull
    static List<Shortcut> list(@NonNull List<String> configDirs, @NonNull List<String> nativeDirs,
                               @NonNull String nativeHome) {
        int guestDirs = configDirs.size() - nativeDirs.size();
        Map<String, Shortcut> byName = new LinkedHashMap<>();
        for (int index = 0; index < configDirs.size(); index++) {
            File directory = new File(configDirs.get(index), DIRECTORY);
            File[] files = directory.listFiles();
            if (files == null) continue;
            String nativeDir = nativeDirs.get(index < guestDirs ? index : index - guestDirs);
            String relativeDir = nativeDir.startsWith(nativeHome + "/")
                ? nativeDir.substring(nativeHome.length() + 1) : nativeDir;
            for (File file : files) {
                String name = file.getName();
                if (!file.isFile() || name.startsWith(".") || byName.containsKey(name)) continue;
                byName.put(name, new Shortcut(name, file, index < guestDirs,
                    relativeDir + "/" + DIRECTORY + "/" + name));
            }
        }
        List<Shortcut> shortcuts = new ArrayList<>(byName.values());
        Collections.sort(shortcuts, (first, second) -> first.name.compareToIgnoreCase(second.name));
        return shortcuts;
    }

    /** Make the script runnable, as boot scripts are, in case it was created without the executable bit. */
    @SuppressWarnings("ResultOfMethodCallIgnored")
    static void makeExecutable(@NonNull Shortcut shortcut) {
        if (!shortcut.file.canRead()) shortcut.file.setReadable(true);
        if (!shortcut.file.canExecute()) shortcut.file.setExecutable(true);
    }
}
