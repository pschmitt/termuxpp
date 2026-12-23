package com.termux.app;

import static org.junit.Assert.assertEquals;

import android.view.View;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowLooper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
public class SidebarKeyboardTest {
    private final List<String> log = new ArrayList<>();
    private boolean shown;
    private SidebarKeyboard keyboard;

    @Before
    public void setUp() {
        android.app.Activity activity = Robolectric.buildActivity(android.app.Activity.class).setup().get();
        View view = new View(activity);
        activity.setContentView(view);
        ShadowLooper.idleMainLooper();
        keyboard = new SidebarKeyboard(view, new SidebarKeyboard.Keyboard() {
            @Override public boolean isInTheWay() { return shown; }
            @Override public void hide() { log.add("hide"); }
            @Override public void restore() { log.add("restore"); }
        });
    }

    private void open() {
        keyboard.thenOpen(() -> log.add("open"));
    }

    private static void idle(long ms) {
        ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS);
    }

    @Test
    public void withoutAKeyboardTheSidebarOpensAtOnceAndNothingComesBack() {
        open();
        keyboard.onSidebarGone();
        assertEquals(Arrays.asList("open"), log);
    }

    @Test
    public void theSidebarWaitsUntilTheKeyboardIsGone() {
        shown = true;
        open();
        idle(100);
        assertEquals(Arrays.asList("hide"), log);
        shown = false;
        idle(20);
        assertEquals(Arrays.asList("hide", "open"), log);
        keyboard.onSidebarGone();
        keyboard.onSidebarGone();
        assertEquals(Arrays.asList("hide", "open", "restore"), log);
    }

    @Test
    public void aKeyboardThatStaysDoesNotKeepTheSidebarClosed() {
        shown = true;
        open();
        idle(SidebarKeyboard.WAIT_MAX_MS + 50);
        assertEquals(Arrays.asList("hide", "open"), log);
    }

    @Test
    public void tappingTwiceOpensItOnce() {
        shown = true;
        open();
        open();
        shown = false;
        idle(100);
        assertEquals(Arrays.asList("hide", "hide", "open"), log);
    }

    @Test
    public void aPickedConversationKeepsTheKeyboardAway() {
        shown = true;
        keyboard.hide();
        shown = false;
        keyboard.forget();
        keyboard.onSidebarGone();
        assertEquals(Arrays.asList("hide"), log);
    }
}
