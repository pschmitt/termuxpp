package com.termux.app;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SshTerminalTest {
    @Test
    public void theDirectoryIsQuotedForBothShells() {
        String ssh = "ssh -t -o ClearAllForwardings=yes -o RemoteCommand=none devbox ";
        assertEquals(ssh + "'cd ~; exec \"$SHELL\" -l'", SshTerminal.command("devbox", "~"));
        assertEquals(ssh + "'cd '\\''/srv/a b'\\''; exec \"$SHELL\" -l'", SshTerminal.command("devbox", "/srv/a b"));
        assertEquals(ssh + "'cd ~/'\\''x;id'\\''; exec \"$SHELL\" -l'", SshTerminal.command("devbox", "~/x;id"));
    }
}
