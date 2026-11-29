package com.termux.app;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;
import dev.pschmitt.termux.shared.logger.Logger;

import dev.pschmitt.termux.shared.termux.TermuxConstants;
import dev.pschmitt.termux.shared.termux.nix.TermuxNix;
import dev.pschmitt.termux.shared.termux.settings.properties.GestureCommandContext;

/**
 * Shortcuts: scripts in a {@code shortcuts} directory of the config directories, run by name in a new terminal
 * session from the shortcuts picker, the command palette or {@code tpp ui shortcuts}. The Nix guest's
 * {@code ~/.config/termuxpp/shortcuts} comes first and its scripts run in the guest; the native ones run in the
 * native shell. A name found in more than one directory is the first one's. Scripts in {@code shortcuts/tasks/},
 * or with a {@code # termuxpp: background} comment near the top, run in the background without a session;
 * {@code # termuxpp: foreground} keeps one of {@code tasks/} in a session.
 */
public final class Shortcuts {

    /** The directory of the shortcuts in each config directory. */
    public static final String DIRECTORY = "shortcuts";
    /** The subdirectory of the shortcuts that run in the background, without a session, like Termux:Widget's. */
    public static final String TASKS = "tasks";
    public static final String METADATA = "metadata.yaml";

    public static final class Shortcut {
        @NonNull public final String name;
        @NonNull public final String displayName;
        @Nullable public final String description;
        @Nullable public final String icon;
        @NonNull public final File directory;
        @NonNull public final File file;
        /** Whether the script lives in the Nix guest's home and so runs there. */
        public final boolean guest;
        /** Whether it runs in the background without a session ({@code shortcuts/tasks/}). */
        public final boolean background;
        /** Whether to open an interactive shell after a session shortcut finishes. */
        public final boolean shellAfter;
        /** The script's path relative to its home, like {@code .config/termuxpp/shortcuts/deploy}. */
        @NonNull public final String homePath;

        Shortcut(@NonNull String name, @NonNull File file, boolean guest, boolean background, @NonNull String homePath,
                 @NonNull File directory, @Nullable Map<?, ?> metadata) {
            this.name = name;
            String label = field(metadata, "name");
            this.displayName = label == null ? name : label;
            this.description = field(metadata, "description");
            this.icon = field(metadata, "icon");
            this.directory = directory;
            this.file = file;
            this.guest = guest;
            this.background = background;
            this.shellAfter = metadata != null && Boolean.TRUE.equals(metadata.get("shell-after"));
            this.homePath = homePath;
        }

        /** The shell command that runs the script, from its home: names may hold spaces or quotes. */
        @NonNull
        public String command() {
            return quote("\"$HOME\"/", homePath);
        }

        /** The command with {@code arguments} for the script, each quoted. */
        @NonNull
        public String command(@NonNull List<String> arguments) {
            StringBuilder command = new StringBuilder(command());
            for (String argument : arguments) command.append(' ').append(quote("", argument));
            return command.toString();
        }

        /** Native shortcuts can use Android's standard tools after the Termux prefix. */
        @NonNull
        public String launchCommand(@NonNull List<String> arguments) {
            String command = command(arguments);
            return guest ? command : "PATH=\"${PATH:+$PATH:}/system/bin\"; export PATH\n" + command;
        }

        private static String quote(String prefix, String value) {
            return prefix + "'" + value.replace("'", "'\\''") + "'";
        }

        @NonNull
        public GestureCommandContext context() {
            return guest ? GestureCommandContext.NIX : GestureCommandContext.OUTER;
        }
    }

    private Shortcuts() {}

    /** The shortcut named {@code name} (the first one when a session and a background one share it). */
    @Nullable
    public static Shortcut find(@NonNull String name) {
        for (Shortcut shortcut : list()) if (shortcut.name.equals(name)) return shortcut;
        return null;
    }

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
        Map<String, Shortcut> byPath = new LinkedHashMap<>();
        for (int index = 0; index < configDirs.size(); index++) {
            String nativeDir = nativeDirs.get(index < guestDirs ? index : index - guestDirs);
            String relativeDir = nativeDir.startsWith(nativeHome + "/")
                ? nativeDir.substring(nativeHome.length() + 1) : nativeDir;
            File root = TermuxNix.resolveGuestPath(new File(configDirs.get(index), DIRECTORY));
            Map<?, ?> metadata = readMetadata(root);
            for (boolean background : new boolean[] {false, true}) {
                String subdirectory = DIRECTORY + (background ? "/" + TASKS : "");
                // Home Manager links the directory or its scripts into /nix/store, inside the guest.
                File directory = TermuxNix.resolveGuestPath(new File(configDirs.get(index), subdirectory));
                String[] names = directory.list();
                if (names == null) continue;
                for (String name : names) {
                    File file = TermuxNix.resolveGuestPath(new File(directory, name));
                    String key = subdirectory + "/" + name;
                    if (!file.isFile() || name.startsWith(".") || (!background && name.equals(METADATA))
                        || byPath.containsKey(key)) continue;
                    Boolean declared = declaredBackground(file);
                    Object entry = metadata.get((background ? TASKS + "/" : "") + name);
                    byPath.put(key, new Shortcut(name, file, index < guestDirs,
                        declared != null ? declared : background, relativeDir + "/" + key, root,
                        entry instanceof Map ? (Map<?, ?>) entry : null));
                }
            }
        }
        List<Shortcut> shortcuts = new ArrayList<>(byPath.values());
        Collections.sort(shortcuts, (first, second) -> first.name.compareToIgnoreCase(second.name));
        return shortcuts;
    }

    @Nullable
    private static String field(@Nullable Map<?, ?> entry, String key) {
        Object value = entry == null ? null : entry.get(key);
        return value instanceof String && !((String) value).trim().isEmpty() ? (String) value : null;
    }

    private static Map<?, ?> readMetadata(File directory) {
        File file = TermuxNix.resolveGuestPath(new File(directory, METADATA));
        if (!file.isFile()) return Collections.emptyMap();
        try (InputStreamReader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            if (file.length() > 256 * 1024) throw new IOException("file exceeds 256 KiB");
            Object data = new Load(LoadSettings.builder().setAllowDuplicateKeys(false).build()).loadFromReader(reader);
            if (data == null) return Collections.emptyMap();
            if (!(data instanceof Map)) throw new IllegalArgumentException("expected a mapping");
            return (Map<?, ?>) data;
        } catch (IOException | RuntimeException e) {
            Logger.logWarn("Shortcuts", "Cannot read " + file + ": " + e.getMessage());
            return Collections.emptyMap();
        }
    }

    /** How far into a script {@link #declaredBackground} looks: the header comments. */
    private static final int HEADER_LINES = 10;
    private static final Pattern DIRECTIVE = Pattern.compile(
        "^\\s*(?:#|//|--)\\s*(?:termuxpp|tpp)\\s*:\\s*(background|foreground)\\s*$", Pattern.CASE_INSENSITIVE);

    /**
     * Where a script asks to run, from a comment in its first lines: {@code # termuxpp: background} or
     * {@code # termuxpp: foreground}; {@code null} when it does not say, and its directory decides.
     */
    @Nullable
    static Boolean declaredBackground(@NonNull File script) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(script),
                StandardCharsets.UTF_8), 4096)) {
            for (int line = 0; line < HEADER_LINES; line++) {
                String text = reader.readLine();
                if (text == null) break;
                Matcher matcher = DIRECTIVE.matcher(text);
                if (matcher.matches()) return "background".equalsIgnoreCase(matcher.group(1));
            }
        } catch (IOException | RuntimeException ignored) {
            // An unreadable script runs as its directory says.
        }
        return null;
    }

    /** Make the script runnable, as boot scripts are, in case it was created without the executable bit. */
    @SuppressWarnings("ResultOfMethodCallIgnored")
    static void makeExecutable(@NonNull Shortcut shortcut) {
        if (!shortcut.file.canRead()) shortcut.file.setReadable(true);
        if (!shortcut.file.canExecute()) shortcut.file.setExecutable(true);
    }
}
