package dev.pschmitt.termux.tasker.utils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import dev.pschmitt.termux.shared.termux.TermuxConstants;
import dev.pschmitt.termux.shared.termux.nix.TermuxNix;

/**
 * Tasker scripts in the Nix guest: a relative executable name ({@code backup.sh}) is looked up in the guest's
 * {@code ~/.config/termuxpp/tasker} (and the legacy directories) before the native ones, and a script found there
 * runs in the guest through {@code nixpp login}, with the guest's login environment ({@code PATH}, {@code HOME},
 * the Nix profile) instead of the native app shell's. Arguments, stdin and the result to Tasker work as for native
 * scripts.
 */
public final class GuestTaskerScripts {

    /** A script in a guest Tasker directory. */
    public static final class Script {
        /** The script as the app reads it. */
        @NonNull public final File file;
        /** Its path relative to the guest home, like {@code .config/termuxpp/tasker/backup.sh}. */
        @NonNull public final String homePath;

        Script(@NonNull File file, @NonNull String homePath) {
            this.file = file;
            this.homePath = homePath;
        }
    }

    private GuestTaskerScripts() {}

    /** The guest script for a relative executable name, or {@code null} to run it natively. */
    @Nullable
    public static Script find(@Nullable String executable) {
        List<String> nativeDirs = TermuxConstants.TERMUX_TASKER_SCRIPTS_DIR_PATHS_LIST;
        return find(executable, TermuxNix.configPaths(nativeDirs), nativeDirs, TermuxConstants.TERMUX_HOME_DIR_PATH);
    }

    @VisibleForTesting
    @Nullable
    static Script find(@Nullable String executable, @NonNull List<String> dirs, @NonNull List<String> nativeDirs,
                       @NonNull String nativeHome) {
        if (!isRelativeName(executable)) return null;
        int guestDirs = dirs.size() - nativeDirs.size();
        for (int index = 0; index < guestDirs; index++) {
            File file = TermuxNix.resolveGuestPath(new File(dirs.get(index), executable));
            if (file.isFile()) return new Script(file, homeRelative(nativeDirs.get(index), nativeHome) + "/" + executable);
        }
        return null;
    }

    /** The guest scripts' names, for the plugin's executable suggestions. */
    @NonNull
    public static List<File> list() {
        List<String> nativeDirs = TermuxConstants.TERMUX_TASKER_SCRIPTS_DIR_PATHS_LIST;
        List<String> dirs = TermuxNix.configPaths(nativeDirs);
        List<File> scripts = new ArrayList<>();
        for (int index = 0; index < dirs.size() - nativeDirs.size(); index++) {
            File directory = TermuxNix.resolveGuestPath(new File(dirs.get(index)));
            String[] names = directory.list();
            if (names == null) continue;
            for (String name : names) {
                if (!name.startsWith(".")) scripts.add(new File(directory, name));
            }
        }
        return scripts;
    }

    /**
     * The arguments after {@link TermuxNix#NIXPP_PATH} that run {@code script} in the guest, in
     * {@code workingDirectory} (a guest path; {@code null} for the home) with {@code arguments}.
     */
    @NonNull
    public static String[] loginArguments(@NonNull Script script, @Nullable String workingDirectory,
                                          @NonNull String[] arguments) {
        String command = (workingDirectory == null || workingDirectory.isEmpty() ? ""
            : "cd -- " + quote(workingDirectory) + " || exit 1\n")
            + "exec \"$HOME\"/" + quote(script.homePath) + " \"$@\"";
        String[] login = new String[4 + arguments.length];
        login[0] = "login";
        login[1] = "-c";
        login[2] = command;
        login[3] = "tasker";
        System.arraycopy(arguments, 0, login, 4, arguments.length);
        return login;
    }

    /** A plain name or a relative path below a Tasker directory: no variables, no absolute or parent paths. */
    static boolean isRelativeName(@Nullable String executable) {
        if (executable == null || executable.isEmpty() || executable.startsWith("/") || executable.startsWith("~")
            || executable.contains("$") || executable.contains("%")) return false;
        for (String part : executable.split("/")) {
            if (part.isEmpty() || part.equals("..") || part.equals(".")) return false;
        }
        return true;
    }

    private static String homeRelative(String nativeDir, String nativeHome) {
        return nativeDir.startsWith(nativeHome + "/") ? nativeDir.substring(nativeHome.length() + 1) : nativeDir;
    }

    @NonNull
    static String quote(@NonNull String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
