package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Color;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.termux.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
public class ChatActivityChipTest {
    private static ChatModels.Task task(String id, String kind, String status) {
        return new ChatModels.Task(id, kind, id, null, status, 1L, 0L, null);
    }

    private static List<ChatModels.Task> tasks() {
        List<ChatModels.Task> l = new ArrayList<>();
        l.add(task("a", "shell", "running"));
        l.add(task("b", "shell", "running"));
        l.add(task("c", "agent", "running"));
        l.add(task("d", "shell", "done"));
        return l;
    }

    @Test
    public void descriptionAndCountOfTheRunningTasks() {
        assertEquals(3, ChatActivityChip.count(tasks()));
        assertEquals("Background activity: 2 commands, 1 agent", ChatActivityChip.description(tasks()));
        assertEquals("Background activity: 1 command",
            ChatActivityChip.description(Collections.singletonList(task("a", "shell", "running"))));
    }

    @Test
    public void onlyShownWhileSomethingRunsAndTapOpensTheSheet() {
        Context c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
        AtomicInteger taps = new AtomicInteger();
        ChatActivityChip chip = new ChatActivityChip(c, Color.WHITE, Color.GRAY, Color.BLUE, taps::incrementAndGet);
        assertFalse(chip.isShown());
        chip.bind(tasks());
        assertTrue(chip.isShown());
        FrameLayout root = (FrameLayout) chip.view();
        assertEquals("Background activity: 2 commands, 1 agent", root.getContentDescription().toString());
        assertEquals("3", ((TextView) root.getChildAt(1)).getText().toString());
        root.performClick();
        assertEquals(1, taps.get());
        chip.bind(Collections.singletonList(task("d", "shell", "done")));
        assertFalse(chip.isShown());
    }
}
