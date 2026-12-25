package com.termux.app.terminal;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import dev.pschmitt.termux.shared.termux.settings.properties.GestureCommandContext;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Explicit executable and argv for a configured gesture command. */
public final class GestureCommandLaunch {

    public final String executable;
    public final String[] arguments;

    private GestureCommandLaunch(String executable, String[] arguments) {
        this.executable = executable;
        this.arguments = arguments;
    }

    /**
     * Build argv without tokenizing or concatenating the configured command with executable names.
     * The command is one {@code -c} argument, so shell syntax and quoted spaces are preserved.
     */
    @Nullable
    public static GestureCommandLaunch create(@NonNull String command,
                                       @NonNull GestureCommandContext context,
                                       boolean sessionStartsInNix,
                                       boolean nixIsProvisioned,
                                       @NonNull String nixppPath,
                                       @NonNull String prefixPath,
                                       @NonNull String nixUser) {
        return createWithShell(command, context, sessionStartsInNix, nixIsProvisioned, nixppPath,
            prefixPath, nixUser, "gesture command");
    }

    @Nullable
    private static GestureCommandLaunch createWithShell(@NonNull String command,
                                       @NonNull GestureCommandContext context,
                                       boolean sessionStartsInNix, boolean nixIsProvisioned,
                                       @NonNull String nixppPath, @NonNull String prefixPath,
                                       @NonNull String nixUser, @NonNull String label) {
        if (command.trim().isEmpty()) return null;
        boolean enterNix = context.shouldEnterNix(sessionStartsInNix);
        // Outside the guest there is no /bin/sh; the slim prefix's bin/sh is Android's shell.
        String fallbackShell = enterNix ? "/bin/sh" : prefixPath + "/bin/sh";
        String shellCommand = command + (command.endsWith("\n") ? "" : "\n")
            + "__termuxpp_command_status=$?\n"
            + "printf '\\n[" + label + " exited with status %s]\\n' \"$__termuxpp_command_status\"\n"
            + "exec \"${SHELL:-" + fallbackShell + "}\" -l\n";
        return launch(shellCommand, enterNix, nixIsProvisioned, nixppPath, prefixPath, nixUser);
    }

    /**
     * The same launch for a command without a terminal (a background shortcut): the command alone, in a login
     * shell of the guest or in the native shell, with its exit status as the task's.
     */
    @Nullable
    public static GestureCommandLaunch createBackground(@NonNull String command,
                                                 @NonNull GestureCommandContext context,
                                                 boolean sessionStartsInNix,
                                                 boolean nixIsProvisioned,
                                                 @NonNull String nixppPath,
                                                 @NonNull String prefixPath,
                                                 @NonNull String nixUser) {
        if (command.trim().isEmpty()) return null;
        return launch(command, context.shouldEnterNix(sessionStartsInNix), nixIsProvisioned, nixppPath,
            prefixPath, nixUser);
    }

    /** A shortcut session normally ends with the command; optionally start a shell afterward. */
    @Nullable
    public static GestureCommandLaunch createShortcut(@NonNull String command, @NonNull GestureCommandContext context,
                                                       boolean sessionStartsInNix, boolean nixIsProvisioned,
                                                       @NonNull String nixppPath, @NonNull String prefixPath,
                                                       @NonNull String nixUser, boolean shellAfter) {
        return shellAfter
            ? createWithShell(command, context, sessionStartsInNix, nixIsProvisioned, nixppPath,
                prefixPath, nixUser, "shortcut")
            : createBackground(command, context, sessionStartsInNix, nixIsProvisioned, nixppPath, prefixPath, nixUser);
    }

    /**
     * The launch of the startup command ({@code sessions.startup-command}): the user's interactive login shell
     * runs it, so shell functions work, as a child of a small wrapper that then always starts a login shell.
     * However the command ends (an error, an unknown command, an {@code exit} in it, Ctrl+C), the session goes
     * on: a broken startup command cannot leave the app without a usable terminal.
     */
    @Nullable
    public static GestureCommandLaunch createStartup(@NonNull String command,
                                              @NonNull GestureCommandContext context,
                                              boolean sessionStartsInNix,
                                              boolean nixIsProvisioned,
                                              @NonNull String nixppPath,
                                              @NonNull String prefixPath,
                                              @NonNull String nixUser) {
        if (command.trim().isEmpty()) return null;
        boolean enterNix = context.shouldEnterNix(sessionStartsInNix);
        return launch(startupScript(command, enterNix ? "/bin/sh" : prefixPath + "/bin/sh"), enterNix,
            nixIsProvisioned, nixppPath, prefixPath, nixUser);
    }

    /** In the environment of the login shell that took over from a startup command that failed. */
    public static final String STARTUP_FAILED_ENV = "TPP_STARTUP_COMMAND_FAILED=1";

    /**
     * The wrapper of {@link #createStartup}: the shell a plain session would get (the Nix profile's zsh, else
     * {@code SHELL}, else {@code fallbackShell}). After a command that failed, but not one that ended normally or
     * with Ctrl+C, that shell has {@link #STARTUP_FAILED_ENV}.
     */
    @NonNull
    static String startupScript(@NonNull String command, @NonNull String fallbackShell) {
        // The shell of a plain session: like nixpp's login.sh, the profile's zsh when there is one.
        return "shell=\"${SHELL:-" + fallbackShell + "}\"\n"
            + "if [ -x \"$HOME/.nix-profile/bin/zsh\" ]; then shell=\"$HOME/.nix-profile/bin/zsh\"; fi\n"
            + "export SHELL=\"$shell\"\n"
            // A trap, not an ignored signal: Ctrl+C still reaches the command, and the wrapper goes on.
            + "trap : INT\n"
            + "\"$shell\" -l -i -c '" + command.replace("'", "'\\''") + "'\n"
            + "status=$?\n"
            + "trap - INT\n"
            + "case \"$status\" in 0|130) ;; *) export " + STARTUP_FAILED_ENV + " ;; esac\n"
            + "exec \"$shell\" -l\n";
    }

    @Nullable
    private static GestureCommandLaunch launch(@NonNull String shellCommand, boolean enterNix,
                                               boolean nixIsProvisioned, @NonNull String nixppPath,
                                               @NonNull String prefixPath, @NonNull String nixUser) {
        if (enterNix && !nixIsProvisioned) return null;

        List<String> arguments = new ArrayList<>();
        String executable;
        if (enterNix) {
            executable = nixppPath;
            arguments.add("login");
            arguments.add("--user");
            arguments.add(nixUser);
            arguments.add("--");
            arguments.add("bash");
            arguments.add("-lc");
        } else if (new File(prefixPath, "bin/bash").canExecute()) {
            executable = prefixPath + "/bin/bash";
            arguments.add("--noprofile");
            arguments.add("--norc");
            arguments.add("-lc");
        } else {
            // The slim outer prefix has no bash: bin/sh links to Android's shell.
            executable = prefixPath + "/bin/sh";
            arguments.add("-c");
        }
        arguments.add(shellCommand);
        return new GestureCommandLaunch(executable, arguments.toArray(new String[0]));
    }
}
