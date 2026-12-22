package com.termux.app;

import androidx.annotation.NonNull;

/** The command of a terminal session that is a shell in a directory of another host. */
final class SshTerminal {
    private SshTerminal() { }

    /**
     * {@code host} must be a safe ssh name. The forwards of the ssh configuration are left out: this session must
     * not take the Chat View's socket from the one that connected the host.
     */
    @NonNull
    static String command(@NonNull String host, @NonNull String directory) {
        String remote = "cd " + path(directory) + "; exec \"$SHELL\" -l";
        return "ssh -t -o ClearAllForwardings=yes -o RemoteCommand=none " + host + " " + quote(remote);
    }

    /** {@code ~} stays outside the quotes, for the remote shell to expand. */
    @NonNull
    private static String path(@NonNull String directory) {
        if (directory.isEmpty() || directory.equals("~")) return "~";
        if (directory.startsWith("~/")) return "~/" + quote(directory.substring(2));
        return quote(directory);
    }

    @NonNull
    private static String quote(@NonNull String text) {
        return "'" + text.replace("'", "'\\''") + "'";
    }
}
