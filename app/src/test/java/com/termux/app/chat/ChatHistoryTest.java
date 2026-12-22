package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** What is loaded of a conversation: older pages, reloads, gaps and rewritten transcripts. */
public class ChatHistoryTest {
    private static ChatModels.Item item(int n, String time) {
        return new ChatModels.Item("a-" + n, ChatModels.Kind.ASSISTANT, time + n, "text " + n, null, null, null,
            null, null, Collections.emptyList());
    }

    private static List<ChatModels.Item> items(int from, int to) {
        List<ChatModels.Item> out = new ArrayList<>();
        for (int i = from; i < to; i++) out.add(item(i, "t"));
        return out;
    }

    /** The daemon's cursor of a page that starts at {@code from}. */
    private static Integer cursor(int from) {
        return from > 0 ? from : null;
    }

    private static void assertHolds(ChatHistory h, int from, int to) {
        List<ChatModels.Item> got = h.items();
        assertEquals(to - from, got.size());
        for (int i = 0; i < got.size(); i++) assertEquals("a-" + (from + i), got.get(i).id);
        assertEquals(from, h.cursor());
        assertEquals(from > 0, h.hasOlder());
    }

    private static ChatHistory loaded(int from, int to) {
        ChatHistory h = new ChatHistory();
        assertTrue(h.mergeNewest(items(from, to), cursor(from)));
        return h;
    }

    @Test
    public void olderPagesGoInFrontUntilTheStart() {
        ChatHistory h = loaded(100, 160);
        assertTrue(h.addOlder("a-100", items(40, 100), 40));
        assertHolds(h, 40, 160);
        assertEquals(60, h.freshFrom());
        assertTrue(h.addOlder("a-40", items(0, 40), null));
        assertHolds(h, 0, 160);
    }

    @Test
    public void aPageAskedForBeforeAnotherItemIsDropped() {
        ChatHistory h = loaded(100, 160);
        assertTrue(h.addOlder("a-100", items(40, 100), 40));
        assertFalse(h.addOlder("a-100", items(40, 100), 40));
        assertHolds(h, 40, 160);
    }

    @Test
    public void aReloadKeepsTheOlderPages() {
        ChatHistory h = loaded(100, 160);
        h.addOlder("a-100", items(40, 100), 40);
        assertTrue(h.mergeNewest(items(110, 170), 110));
        assertHolds(h, 40, 170);
        assertEquals("a prompt just sent is looked for in the new page", 70, h.freshFrom());
        assertEquals(60, h.freshItems().size());
    }

    @Test
    public void theStreamsItemsCount() {
        ChatHistory h = loaded(100, 160);
        h.upsert(item(160, "t"));
        h.upsert(item(159, "t"));
        assertHolds(h, 100, 161);
        // Without the item of the stream this page would leave a gap
        assertTrue(h.mergeNewest(items(160, 220), 160));
        assertHolds(h, 100, 220);
    }

    @Test
    public void aGapIsNotHidden() {
        ChatHistory h = loaded(100, 160);
        assertFalse(h.mergeNewest(items(200, 260), 200));
        assertHolds(h, 100, 160);
        assertTrue(h.mergeNewest(ChatHistory.joined(items(150, 200), items(200, 260)), 150));
        assertHolds(h, 100, 260);
    }

    @Test
    public void aLargerPageReplacesWhatIsLoaded() {
        ChatHistory h = loaded(100, 160);
        assertTrue(h.mergeNewest(items(90, 170), 90));
        assertHolds(h, 90, 170);
        assertTrue(h.mergeNewest(items(0, 5), null));
        assertHolds(h, 0, 5);
        assertTrue(h.mergeNewest(Collections.emptyList(), null));
        assertTrue(h.isEmpty());
        assertFalse(h.hasOlder());
    }

    @Test
    public void theSameIdInARewrittenTranscriptIsAnotherItem() {
        ChatHistory h = loaded(100, 160);
        List<ChatModels.Item> other = new ArrayList<>();
        for (int i = 110; i < 170; i++) other.add(item(i, "later"));
        assertFalse(h.mergeNewest(other, 110));
        h.startOver(other, 110);
        assertEquals(60, h.items().size());
        assertEquals("later110", h.items().get(0).timestamp);
    }

    @Test
    public void trimmingLetsGoOfTheOldest() {
        ChatHistory h = loaded(0, 60);
        h.trim(100);
        assertHolds(h, 0, 60);
        h.trim(20);
        assertHolds(h, 40, 60);
        assertTrue(h.addOlder("a-40", items(0, 40), null));
        assertHolds(h, 0, 60);
    }
}
