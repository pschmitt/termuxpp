package com.termux.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TerminalNotificationsAgentTest {
    @Test
    public void agentWordingIsRecognised() {
        assertTrue(TerminalNotifications.looksLikeAgentNotification("Claude Code", "Claude is waiting for your input"));
        assertTrue(TerminalNotifications.looksLikeAgentNotification("Codex", "done"));
        assertTrue(TerminalNotifications.looksLikeAgentNotification("OpenCode", ""));
        assertTrue(TerminalNotifications.looksLikeAgentNotification("Antigravity", ""));
        assertTrue(TerminalNotifications.looksLikeAgentNotification("", "Claude needs your permission to use Bash"));
        assertTrue(TerminalNotifications.looksLikeAgentNotification("agy", "x"));
    }

    @Test
    public void otherNotificationsAreKept() {
        assertFalse(TerminalNotifications.looksLikeAgentNotification("Build", "cargo build finished"));
        assertFalse(TerminalNotifications.looksLikeAgentNotification("backup", "done"));
        assertFalse(TerminalNotifications.looksLikeAgentNotification(null, null));
        assertFalse(TerminalNotifications.looksLikeAgentNotification("Agyness", "hi"));
    }
}
