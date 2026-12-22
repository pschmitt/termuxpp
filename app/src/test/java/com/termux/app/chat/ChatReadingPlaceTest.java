package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;

import androidx.appcompat.view.ContextThemeWrapper;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.termux.R;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A long answer is shown from its start and stays; everything else follows the end. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatReadingPlaceTest {
    private static final int W = 400;
    private static final int H = 700;

    private RecyclerView list;
    private LinearLayoutManager layout;
    private ChatAdapter adapter;
    private ChatReadingPlace reading;
    private boolean enabled = true;
    private int height = H;

    @Before
    public void setUp() {
        Context c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
        list = new RecyclerView(c);
        list.setItemAnimator(null);
        layout = new LinearLayoutManager(c);
        layout.setStackFromEnd(true);
        list.setLayoutManager(layout);
        adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        list.setAdapter(adapter);
        reading = new ChatReadingPlace(list, layout, adapter, () -> enabled, () -> { });
        open("s1", history());
    }

    private static List<ChatModels.Item> history() {
        List<ChatModels.Item> items = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            items.add(item("u" + i, ChatModels.Kind.USER, "Question " + i));
            items.add(item("a" + i, ChatModels.Kind.ASSISTANT, "Short answer " + i));
        }
        items.add(item("u8", ChatModels.Kind.USER, "Explain it all"));
        return items;
    }

    private static ChatModels.Item item(String id, ChatModels.Kind kind, String text) {
        return new ChatModels.Item(id, kind, null, text, null, null, null, null, null, Collections.emptyList());
    }

    private static ChatModels.Item answer(String id, int paragraphs) {
        StringBuilder sb = new StringBuilder("First line of the answer.");
        for (int i = 0; i < paragraphs; i++) sb.append("\n\nParagraph ").append(i).append(" says a bit more about it.");
        return item(id, ChatModels.Kind.ASSISTANT, sb.toString());
    }

    /** What a frame does: layout, then the pre-draw listeners, again when they ask for it. */
    private void frame() {
        for (int i = 0; i < 4; i++) {
            list.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            list.layout(0, 0, W, height);
            if (!list.getViewTreeObserver().dispatchOnPreDraw()) {
                reading.update();
                return;
            }
        }
        throw new AssertionError("The list never settles");
    }

    private void open(String session, List<ChatModels.Item> items) {
        reading.onReload(session, () -> adapter.submitList(items));
        frame();
    }

    private void arrives(ChatModels.Item item) {
        reading.onItem(item, () -> adapter.upsert(item));
        frame();
    }

    private void scrollToEnd() {
        for (int i = 0; i < 50 && list.canScrollVertically(1); i++) list.scrollBy(0, 200);
        reading.update();
    }

    private boolean atEnd() {
        return !list.canScrollVertically(1);
    }

    /** The top of a row, or null when it is not shown. */
    private Integer top(String id) {
        View v = layout.findViewByPosition(adapter.positionOfRow(id));
        return v == null ? null : v.getTop();
    }

    private void assertStartShown(String id) {
        Integer top = top(id);
        assertTrue("the start of " + id + " is not shown: " + top, top != null && top >= 0 && top < 60);
        assertFalse(atEnd());
    }

    private static List<ChatModels.Item> older() {
        List<ChatModels.Item> items = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            items.add(item("ou" + i, ChatModels.Kind.USER, "Older question " + i));
            items.add(item("oa" + i, ChatModels.Kind.ASSISTANT, "Older answer " + i));
        }
        return items;
    }

    private int loadsOlder(List<ChatModels.Item> items) {
        int added = reading.onOlder(() -> adapter.prepend(items));
        frame();
        return added;
    }

    @Test
    public void olderMessagesDoNotMoveWhatIsRead() {
        while (list.canScrollVertically(-1)) list.scrollBy(0, -200);
        list.scrollBy(0, 30);
        int top = top("a0");
        assertEquals(24, loadsOlder(older()));
        assertEquals(Integer.valueOf(top), top("a0"));
        assertTrue("the older messages are above", list.canScrollVertically(-1));
    }

    @Test
    public void theNoteAboveTheFirstMessageDoesNotMoveItEither() {
        ChatHistoryNote note = new ChatHistoryNote(0xff888888, 24, 10);
        list.addItemDecoration(note);
        note.set(list, ChatHistoryNote.LOADING);
        frame();
        while (list.canScrollVertically(-1)) list.scrollBy(0, -200);
        int top = top("u0");
        assertTrue("room for the note", top > 24);
        shoot("chat-history-note-loading");
        loadsOlder(older());
        assertEquals(Integer.valueOf(top), top("u0"));
        note.set(list, ChatHistoryNote.START);
        while (list.canScrollVertically(-1)) list.scrollBy(0, -200);
        frame();
        shoot("chat-history-note-start");
    }

    @Test
    public void olderToolCallsJoinTheFirstGroup() {
        List<ChatModels.Item> items = new ArrayList<>(history());
        items.add(0, item("t1", ChatModels.Kind.TOOL_CALL, ""));
        open("s2", items);
        while (list.canScrollVertically(-1)) list.scrollBy(0, -200);
        int top = top("u0");
        List<ChatModels.Item> before = older();
        before.add(item("t0", ChatModels.Kind.TOOL_CALL, ""));
        // The group is one row as before
        assertEquals(24, loadsOlder(before));
        assertEquals(Integer.valueOf(top), top("u0"));
    }

    @Test
    public void atTheEndItStaysAtTheEnd() {
        assertTrue(atEnd());
        loadsOlder(older());
        assertTrue(atEnd());
        assertTrue(reading.follows());
    }

    @Test
    public void aLongAnswerIsShownFromItsStart() {
        assertTrue(atEnd());
        arrives(answer("a8", 40));
        assertStartShown("a8");
        assertTrue(reading.showsStart());
        assertFalse(reading.follows());
    }

    @Test
    public void aShortAnswerFollowsTheEnd() {
        arrives(answer("a8", 2));
        assertTrue(atEnd());
        assertTrue(reading.follows());
    }

    @Test
    public void whatComesAfterDoesNotMoveIt() {
        arrives(answer("a8", 40));
        int top = top("a8");
        arrives(item("t1", ChatModels.Kind.TOOL_CALL, "ls"));
        arrives(item("t2", ChatModels.Kind.TOOL_CALL, "ls"));
        arrives(answer("a9", 40));
        assertEquals(top, (int) top("a8"));
    }

    @Test
    public void anAnswerThatGrowsKeepsItsStart() {
        arrives(answer("a8", 2));
        assertTrue(atEnd());
        arrives(answer("a8", 25));
        assertStartShown("a8");
        int top = top("a8");
        arrives(answer("a8", 60));
        assertEquals(top, (int) top("a8"));
        // Read half way: more text at its end does not move that either
        list.scrollBy(0, 150);
        int half = top("a8");
        arrives(answer("a8", 80));
        assertEquals(half, (int) top("a8"));
    }

    @Test
    public void itemsOfTheSameFrameDoNotHideIt() {
        ChatModels.Item long8 = answer("a8", 40);
        ChatModels.Item tool = item("t1", ChatModels.Kind.TOOL_CALL, "ls");
        reading.onItem(long8, () -> adapter.upsert(long8));
        reading.onItem(tool, () -> adapter.upsert(tool));
        frame();
        assertStartShown("a8");
    }

    @Test
    public void severalMessagesInARowAreOneAnswer() {
        arrives(answer("a8", 2));
        arrives(answer("a9", 40));
        assertStartShown("a8");
    }

    @Test
    public void onceReadToItsEndTheListFollowsAgain() {
        arrives(answer("a8", 40));
        scrollToEnd();
        assertTrue(reading.follows());
        arrives(answer("a8", 60));
        assertTrue("more of an answer that was read", atEnd());
        open("s1", with(history(), answer("a8", 60)));
        assertTrue("loaded again", atEnd());
        arrives(answer("a9", 40));
        assertStartShown("a9");
    }

    @Test
    public void openingAConversationShowsTheStartOfItsAnswer() {
        List<ChatModels.Item> other = with(history(), answer("b8", 40));
        open("s2", other);
        assertStartShown("b8");
        // The fresh page after the cached one, and a reload while reading
        list.scrollBy(0, 200);
        int top = top("b8");
        open("s2", other);
        assertEquals(top, (int) top("b8"));
        // Not read to its end: the start again
        open("s1", history());
        assertTrue(atEnd());
        open("s2", other);
        assertStartShown("b8");
    }

    @Test
    public void sendingGoesToTheEnd() {
        arrives(answer("a8", 40));
        adapter.addOptimisticUser("Thanks");
        reading.toEnd();
        frame();
        assertTrue(atEnd());
        assertTrue(reading.follows());
    }

    @Test
    public void lessHeightKeepsTheStart() {
        arrives(answer("a8", 40));
        height = 400;
        frame();
        assertStartShown("a8");
    }

    @Test
    public void aPromptJumpedToStays() {
        arrives(answer("a8", 40));
        scrollToEnd();
        reading.hold();
        layout.scrollToPositionWithOffset(adapter.positionOfRow("u8"), 8);
        frame();
        int top = top("u8");
        arrives(item("t1", ChatModels.Kind.TOOL_CALL, "ls"));
        assertEquals(top, (int) top("u8"));
    }

    @Test
    public void turnedOffItAlwaysFollows() {
        enabled = false;
        arrives(answer("a8", 40));
        assertTrue(atEnd());
        open("s2", with(history(), answer("b8", 40)));
        assertTrue(atEnd());
    }

    /** Made-up answer to PNGs in $TPP_SCREENSHOTS, on and off; skipped when unset. */
    @Test
    public void rendersScreenshots() throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        for (boolean on : new boolean[] {true, false}) {
            enabled = on;
            open("shot-" + on, history());
            arrives(answer("a8", 40));
            Bitmap bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            canvas.drawColor(ContextCompat.getColor(list.getContext(), R.color.ui_surface));
            list.draw(canvas);
            try (FileOutputStream out = new FileOutputStream(new File(dir, "long-answer-" + (on ? "on" : "off") + ".png"))) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
        }
    }

    /** Draws the list for the documentation and for looking at it. */
    private void shoot(String name) {
        File dir = new File("build/screenshots");
        dir.mkdirs();
        Bitmap bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        canvas.drawColor(ContextCompat.getColor(list.getContext(), R.color.ui_surface));
        list.draw(canvas);
        try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    private static List<ChatModels.Item> with(List<ChatModels.Item> items, ChatModels.Item more) {
        items.add(more);
        return items;
    }
}
