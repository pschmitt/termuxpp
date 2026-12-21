package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

public class BackgroundSessionsTest {

    private static final class Fake implements BackgroundSessions.Pausable {
        boolean paused;

        @Override
        public void setOutputPaused(boolean p) {
            paused = p;
        }
    }

    @Test
    public void onlySshTmuxCommandsAreRegistered() {
        BackgroundSessions sessions = new BackgroundSessions();
        Fake tmux = new Fake(), bare = new Fake(), plainSsh = new Fake(), local = new Fake(), build = new Fake();
        assertTrue(sessions.register("a", "ssh::tmux fnuc", tmux));
        assertTrue(sessions.register("b", "  ssh::tmux", bare));
        assertFalse(sessions.register("c", "ssh fnuc", plainSsh));
        assertFalse(sessions.register("d", null, local));
        assertFalse(sessions.register("e", "ssh::tmuxy host", build));
        assertFalse(sessions.register("f", "ssh host ssh::tmux", build));

        sessions.setOutputPaused(true);
        assertTrue(tmux.paused);
        assertTrue(bare.paused);
        assertFalse(plainSsh.paused);
        assertFalse(local.paused);
        assertFalse(build.paused);
        sessions.setOutputPaused(false);
        assertFalse(tmux.paused);
    }

    @Test
    public void aSessionStartedWhilePausedJoinsThePause() {
        BackgroundSessions sessions = new BackgroundSessions();
        sessions.setOutputPaused(true);
        Fake late = new Fake();
        sessions.register("a", "ssh::tmux x", late);
        assertTrue(late.paused);
    }

    @Test
    public void hostsComeFromRegisteredSessionsOnly() {
        BackgroundSessions sessions = new BackgroundSessions();
        sessions.register("a", "ssh::tmux fnuc", new Fake());
        sessions.register("b", "ssh::tmux fnuc", new Fake());
        sessions.register("c", "ssh::tmux gk4", new Fake());
        sessions.setHost("a", "fnuc");
        sessions.setHost("b", "fnuc");
        sessions.setHost("c", "gk4");
        sessions.setHost("zz", "other");
        assertEquals(Arrays.asList("fnuc", "gk4"), sessions.hosts());
        sessions.unregister("c");
        assertEquals(Arrays.asList("fnuc"), sessions.hosts());
    }
}
