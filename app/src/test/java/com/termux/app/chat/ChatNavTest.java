package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import androidx.appcompat.view.ContextThemeWrapper;

import com.termux.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The Chat View's "Your prompt" and "Latest" pills and the prompt rail: walk-back rules, counters, visibility. */
@RunWith(RobolectricTestRunner.class)
public class ChatNavTest {
    private static Context context() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    @Test
    public void firstTapGoesToTheLastPromptAbove() {
        int[] prompts = {0, 4, 9, 15};
        // Scrolled up somewhere below the last prompt: the last prompt
        assertEquals(3, ChatNav.nextTarget(prompts, 20, false));
        // Between prompts: the one above the first visible item
        assertEquals(1, ChatNav.nextTarget(prompts, 7, false));
    }

    @Test
    public void walksBackAndEndsOnTheFirstPrompt() {
        int[] prompts = {2, 5, 8};
        int first = 12;
        List<Integer> visited = new ArrayList<>();
        for (int guard = 0; guard < 10; guard++) {
            int target = ChatNav.nextTarget(prompts, first, false);
            if (target < 0) break;
            visited.add(target);
            first = prompts[target]; // the jump puts that prompt at the top
        }
        assertEquals(Arrays.asList(2, 1, 0), visited);
        assertEquals("at the first prompt there is nothing before it", -1, ChatNav.nextTarget(prompts, 2, false));
    }

    @Test
    public void manualScrollingInBetweenIsRespected() {
        int[] prompts = {2, 5, 8, 11};
        int target = ChatNav.nextTarget(prompts, 20, false);
        assertEquals(3, target);
        // The user scrolls up past two more prompts by hand: the next tap goes before where they are now
        assertEquals(0, ChatNav.nextTarget(prompts, 4, false));
        // ... or back down: the prompt shown at the top is "at", the next one is the one before it
        assertEquals(2, ChatNav.nextTarget(prompts, 11, false));
    }

    @Test
    public void aCutOffFirstItemCountsAsAbove() {
        int[] prompts = {2, 5, 8};
        // The prompt at 8 is only partly visible at the top: a tap brings it to the top
        assertEquals(2, ChatNav.nextTarget(prompts, 8, true));
        assertEquals(1, ChatNav.nextTarget(prompts, 8, false));
        assertEquals(-1, ChatNav.nextTarget(new int[0], 8, false));
        assertEquals(-1, ChatNav.nextTarget(prompts, -1, false));
    }

    @Test
    public void currentIndexIsThePromptTheListIsAt() {
        int[] prompts = {2, 5, 8};
        assertEquals(0, ChatNav.currentIndex(prompts, 0));
        assertEquals(1, ChatNav.currentIndex(prompts, 5));
        assertEquals(1, ChatNav.currentIndex(prompts, 7));
        assertEquals(2, ChatNav.currentIndex(prompts, 30));
        assertEquals(-1, ChatNav.currentIndex(new int[0], 3));
    }

    @Test
    public void counterNamesTheTargetAmongThePrompts() {
        assertEquals("5 of 7", ChatNav.counter(4, 7));
        assertEquals("1 of 1", ChatNav.counter(0, 1));
        assertEquals("5 / 7", ChatNav.railLabel(4, 7));
    }

    @Test
    public void pillShowsTheCounterAndTheBadge() {
        Context c = context();
        ChatNavPill prompt = new ChatNavPill(c, R.drawable.ui_ic_arrow_up, "Your prompt", "Jump to your previous prompt",
            16f, 0xFFEFE6FA, 0xFFE3DCEB, 0xFF000000, 0xFF666666, 0xFF6750A4);
        prompt.setCounter(ChatNav.counter(4, 7));
        assertEquals(" · 5 of 7", prompt.counterText());
        assertTrue(prompt.getContentDescription().toString().endsWith("5 of 7"));
        assertTrue("a button", prompt.isClickable() && prompt.isFocusable());
        float density = c.getResources().getDisplayMetrics().density;
        prompt.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST));
        assertTrue("a touch target of 44dp", prompt.getMeasuredHeight() >= Math.round(44 * density));

        ChatNavPill latest = new ChatNavPill(c, R.drawable.ui_ic_arrow_down, "Latest", "Scroll to the latest message",
            16f, 0xFFEFE6FA, 0xFFE3DCEB, 0xFF000000, 0xFF666666, 0xFF6750A4);
        assertEquals("no badge at 0", "", latest.badgeText());
        latest.setBadge(3);
        assertEquals("3", latest.badgeText());
        latest.setBadge(250);
        assertEquals("99+", latest.badgeText());
        latest.setBadge(0);
        assertEquals("", latest.badgeText());
        assertEquals("Scroll to the latest message", latest.getContentDescription().toString());
    }

    @Test
    public void badgeCountsWhatCameAfterScrollingUp() {
        assertEquals(0, ChatNav.newItems(10, 10));
        assertEquals(4, ChatNav.newItems(14, 10));
        assertEquals("a shorter list is nothing new", 0, ChatNav.newItems(3, 10));
    }

    @Test
    public void railShowsOnlyAfterATapWhileScrolledUpWithPrompts() {
        assertFalse("not asked for", ChatNav.railVisible(false, 5, true));
        assertTrue(ChatNav.railVisible(true, 5, true));
        assertFalse("back at the bottom", ChatNav.railVisible(true, 5, false));
        assertFalse("no prompts", ChatNav.railVisible(true, 0, true));
    }

    @Test
    public void ticksFollowTheConversationAndTouchPicksTheNearest() {
        float top = 10f;
        float bottom = 110f;
        assertEquals(10f, ChatNav.tickY(0, 101, top, bottom), 0.01f);
        assertEquals(60f, ChatNav.tickY(50, 101, top, bottom), 0.01f);
        assertEquals(110f, ChatNav.tickY(100, 101, top, bottom), 0.01f);
        assertEquals(10f, ChatNav.tickY(0, 1, top, bottom), 0.01f);
        float[] ys = {10f, 40f, 90f};
        assertEquals(0, ChatNav.nearest(ys, -50f));
        assertEquals(1, ChatNav.nearest(ys, 50f));
        assertEquals(2, ChatNav.nearest(ys, 70f));
        assertEquals(-1, ChatNav.nearest(new float[0], 5f));
    }

    private static MotionEvent touch(int action, float x, float y) {
        long t = SystemClock.uptimeMillis();
        return MotionEvent.obtain(t, t, action, x, y, 0);
    }

    @Test
    public void railTapAndDragPickPrompts() {
        Context c = context();
        float density = c.getResources().getDisplayMetrics().density;
        PromptRailView rail = new PromptRailView(c, 0xFF6750A4, 0xFF666666, 16f);
        int w = Math.round(96 * density);
        int h = Math.round(400 * density);
        rail.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        rail.layout(0, 0, w, h);
        rail.setPrompts(new int[] {0, 10, 20, 30, 40}, 41);
        List<Integer> picked = new ArrayList<>();
        int[] touches = {0};
        rail.setListener(new PromptRailView.Listener() {
            @Override public void onRailTouched() {
                touches[0]++;
            }

            @Override public void onPromptPicked(int index) {
                picked.add(index);
            }
        });
        float x = w - 10 * density;
        // A touch outside the strip is the list's
        assertFalse(rail.onTouchEvent(touch(MotionEvent.ACTION_DOWN, 5 * density, h / 2f)));
        assertTrue(picked.isEmpty());
        // Tap near the bottom: the last tick
        assertTrue(rail.onTouchEvent(touch(MotionEvent.ACTION_DOWN, x, h - 4 * density)));
        assertEquals(Collections.singletonList(4), picked);
        // Drag up to the middle and the top: scrubs over the ticks in between, each picked once
        rail.onTouchEvent(touch(MotionEvent.ACTION_MOVE, x, h / 2f));
        rail.onTouchEvent(touch(MotionEvent.ACTION_MOVE, x, h / 2f + 1));
        rail.onTouchEvent(touch(MotionEvent.ACTION_MOVE, x, 2 * density));
        rail.onTouchEvent(touch(MotionEvent.ACTION_UP, x, 2 * density));
        assertEquals(Arrays.asList(4, 2, 0), picked);
        assertEquals(0, rail.currentIndex());
        assertTrue("every touch re-arms the idle timer", touches[0] >= 5);
    }

    @Test
    public void adapterListsYourPromptsByPosition() {
        Context c = context();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        List<ChatModels.Item> items = new ArrayList<>();
        String[] kinds = {"u", "a", "t", "a", "u", "a", "u"};
        for (int i = 0; i < kinds.length; i++) {
            ChatModels.Kind kind = kinds[i].equals("u") ? ChatModels.Kind.USER
                : kinds[i].equals("t") ? ChatModels.Kind.TOOL_CALL : ChatModels.Kind.ASSISTANT;
            items.add(new ChatModels.Item("i" + i, kind, null, "text " + i, null, null, null, null, null,
                Collections.emptyList()));
        }
        adapter.submitList(items);
        // The tool call is a row of its own run; positions are rows, not raw items
        int[] prompts = adapter.userPositions();
        assertEquals(3, prompts.length);
        assertEquals(adapter.lastUserPosition(), prompts[2]);
        assertEquals(0, prompts[0]);
        assertEquals(7, adapter.messageCount());
    }
}
