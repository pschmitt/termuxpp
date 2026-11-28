package com.termux.app.terminal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TitleChangeToastsTest {

    @Test
    public void spinnerFramesAreTheSameTitle() {
        assertEquals("t fnuc main Improve Circus login",
            TitleChangeToasts.normalize("t:fnuc:main:⠂ Improve Circus login"));
        // Any spinner: Braille, circle quarters, arcs, clocks, moons, ASCII, growing dots.
        String[][] frames = {
            {"⠋ Working", "⠙  Working"},
            {"◐ build", "◓ build"},
            {"◜ build", "◝ build"},
            {"🕐 build", "🕑 build"},
            {"🌑 build", "🌔 build"},
            {"| build", "/ build"},
            {"build.", "build..."},
        };
        for (String[] pair : frames)
            assertEquals(pair[0], TitleChangeToasts.normalize(pair[0]), TitleChangeToasts.normalize(pair[1]));
        assertEquals("", TitleChangeToasts.normalize(null));
        // A change in the words is a change.
        assertNotEquals(TitleChangeToasts.normalize("⠂ make"), TitleChangeToasts.normalize("⠂ make test"));
    }

    @Test
    public void codexSpinnerShowsOneToastThenNone() {
        TitleChangeToasts toasts = new TitleChangeToasts();
        long now = 1_000_000;
        assertTrue(toasts.shouldToast("1", "t:fnuc:main:⠂ Improve Circus", now));
        for (char frame : "⠐⠈⠁⠂⠄".toCharArray()) {
            now += 120;
            assertFalse(toasts.shouldToast("1", "t:fnuc:main:" + frame + " Improve Circus", now));
        }
    }

    @Test
    public void realChangesToastAtMostOncePerCooldown() {
        TitleChangeToasts toasts = new TitleChangeToasts();
        assertTrue(toasts.shouldToast("1", "make", 0));
        assertFalse("too soon", toasts.shouldToast("1", "make test", 1_000));
        assertTrue(toasts.shouldToast("1", "make install", TitleChangeToasts.COOLDOWN_MS + 1_000));
        // Sessions are separate.
        assertTrue(toasts.shouldToast("2", "vim", 1_000));
        // The session on screen is remembered, not toasted: switching away and back changes nothing.
        toasts.remember("3", "htop");
        assertFalse(toasts.shouldToast("3", "htop", 50_000));
        toasts.forget("1");
        assertTrue(toasts.shouldToast("1", "make install", TitleChangeToasts.COOLDOWN_MS + 2_000));
    }
}
