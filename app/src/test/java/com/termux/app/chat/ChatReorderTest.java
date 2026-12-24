package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class ChatReorderTest {
    /** A conversation in window {@code @index} of tmux session {@code tmux} on {@code host}, id {@code id}. */
    private static ChatModels.Session s(String id, String host, String tmux, int index) {
        return new ChatModels.Session(id, "claude", tmux, "@" + tmux + index, index, id, "%" + id, "/x", "idle", null,
            null, null, Collections.emptyList(), host, "unix:///" + host);
    }

    private static ChatModels.Session pane(String id, String host, String tmux, int index, String windowId) {
        return new ChatModels.Session(id, "claude", tmux, windowId, index, id, "%" + id, "/x", "idle", null,
            null, null, Collections.emptyList(), host, "unix:///" + host);
    }

    private static String ids(List<ChatModels.Session> list) {
        StringBuilder out = new StringBuilder();
        for (ChatModels.Session x : list) out.append(out.length() == 0 ? "" : ",").append(x.id);
        return out.toString();
    }

    private static String indices(List<ChatModels.Session> list) {
        StringBuilder out = new StringBuilder();
        for (ChatModels.Session x : list) out.append(out.length() == 0 ? "" : ",").append(x.windowIndex);
        return out.toString();
    }

    private static List<ChatModels.Session> one() {
        return Arrays.asList(s("a", "h1", "$1", 1), s("b", "h1", "$1", 2), s("c", "h1", "$1", 3), s("d", "h1", "$1", 4));
    }

    @Test
    public void dropInTheMiddleAsksForAMoveBeforeTheRowItLandedAbove() throws Exception {
        ChatReorder.Result r = ChatReorder.drop(one(), 3, 1);
        assertNotNull(r);
        assertEquals("a,d,b,c", ids(r.sessions));
        assertEquals("d", r.move.sessionId);
        assertEquals("b", r.move.anchorId);
        assertTrue(r.move.before);
        assertEquals("{\"before\":\"b\"}", r.move.body().toString());
    }

    @Test
    public void dropDownwardAsksForAMoveAfterTheRowItPassed() throws Exception {
        ChatReorder.Result r = ChatReorder.drop(one(), 0, 2);
        assertNotNull(r);
        assertEquals("b,c,a,d", ids(r.sessions));
        assertEquals("a", r.move.sessionId);
        assertEquals("c", r.move.anchorId);
        assertFalse(r.move.before);
        assertEquals("{\"after\":\"c\"}", r.move.body().toString());
    }

    @Test
    public void firstToLastAndBack() {
        ChatReorder.Result down = ChatReorder.drop(one(), 0, 3);
        assertEquals("b,c,d,a", ids(down.sessions));
        assertEquals("d", down.move.anchorId);
        assertFalse(down.move.before);
        ChatReorder.Result up = ChatReorder.drop(one(), 3, 0);
        assertEquals("d,a,b,c", ids(up.sessions));
        assertEquals("a", up.move.anchorId);
        assertTrue(up.move.before);
    }

    @Test
    public void theMovedRowsTakeTheWindowIndicesInTheNewOrder() {
        List<ChatModels.Session> gaps = Arrays.asList(
            s("a", "h1", "$1", 2), s("b", "h1", "$1", 5), s("c", "h1", "$1", 9));
        ChatReorder.Result r = ChatReorder.drop(gaps, 2, 0);
        assertEquals("c,a,b", ids(r.sessions));
        assertEquals("2,5,9", indices(r.sessions));
        // The input is not touched.
        assertEquals("2,5,9", indices(gaps));
        assertEquals("a,b,c", ids(gaps));
    }

    @Test
    public void noChangeIsNoMove() {
        assertNull(ChatReorder.drop(one(), 1, 1));
        assertNull(ChatReorder.drop(one(), -1, 1));
        assertNull(ChatReorder.drop(one(), 1, 4));
    }

    @Test
    public void rowsStayWithinTheirHost() {
        List<ChatModels.Session> two = Arrays.asList(
            s("a", "h1", "$1", 1), s("b", "h1", "$1", 2), s("x", "h2", "$1", 1), s("y", "h2", "$1", 2));
        assertNull(ChatReorder.drop(two, 0, 2));
        assertNull(ChatReorder.drop(two, 3, 1));
        ChatReorder.Result r = ChatReorder.drop(two, 2, 3);
        assertNotNull(r);
        assertEquals("a,b,y,x", ids(r.sessions));
        assertEquals("h2", r.move.host);
        assertEquals("y", r.move.anchorId);
        // The other host's rows are not touched.
        assertEquals("1,2,1,2", indices(r.sessions));
    }

    @Test
    public void conversationsInAnotherTmuxSessionAreNeverAnchors() {
        // Two tmux sessions interleave by window index; the daemon moves only within one.
        List<ChatModels.Session> mixed = Arrays.asList(
            s("a", "h1", "$1", 1), s("p", "h1", "$2", 1), s("b", "h1", "$1", 2), s("q", "h1", "$2", 2));
        ChatReorder.Result r = ChatReorder.drop(mixed, 0, 1);
        // Dropped just below "p", which is in another tmux session: nothing in "$1" was passed.
        assertNull(r);
        ChatReorder.Result passed = ChatReorder.drop(mixed, 0, 2);
        assertNotNull(passed);
        assertEquals("b", passed.move.anchorId);
        assertFalse(passed.move.before);
        // Window indices are exchanged among the windows of that tmux session only.
        assertEquals("p,b,a,q", ids(passed.sessions));
        assertEquals("1,1,2,2", indices(passed.sessions));
    }

    @Test
    public void conversationsOfOneWindowMoveTogether() {
        List<ChatModels.Session> shared = Arrays.asList(
            s("a", "h1", "$1", 1),
            pane("b1", "h1", "$1", 2, "@w2"), pane("b2", "h1", "$1", 2, "@w2"),
            s("c", "h1", "$1", 3));
        // Dragging one pane of the window past "c" moves the window, and its other pane with it.
        ChatReorder.Result r = ChatReorder.drop(shared, 1, 3);
        assertNotNull(r);
        assertEquals("a,c,b1,b2", ids(r.sessions));
        assertEquals("b1", r.move.sessionId);
        assertEquals("c", r.move.anchorId);
        assertEquals("1,2,3,3", indices(r.sessions));
        // Dropped between its own panes: no change.
        assertNull(ChatReorder.drop(shared, 1, 2));
        // Dropping "a" between the panes: the window goes before the first pane.
        ChatReorder.Result between = ChatReorder.drop(shared, 0, 1);
        assertNotNull(between);
        assertEquals("b1,b2,a,c", ids(between.sessions));
    }

    @Test
    public void moveByIsOneWindowUpOrDown() {
        ChatReorder.Result up = ChatReorder.moveBy(one(), 2, -1);
        assertEquals("a,c,b,d", ids(up.sessions));
        assertTrue(up.move.before);
        assertEquals("b", up.move.anchorId);
        ChatReorder.Result down = ChatReorder.moveBy(one(), 1, 1);
        assertEquals("a,c,b,d", ids(down.sessions));
        assertFalse(down.move.before);
        assertEquals("c", down.move.anchorId);
        assertEquals("c,a,b,d", ids(ChatReorder.moveBy(one(), 2, -2).sessions));
        assertNull(ChatReorder.moveBy(one(), 0, -1));
        assertNull(ChatReorder.moveBy(one(), 3, 1));
        assertNull(ChatReorder.moveBy(one(), 0, 0));
        assertFalse(ChatReorder.canMoveBy(one(), 0, -1));
        assertTrue(ChatReorder.canMoveBy(one(), 0, 1));
    }

    @Test
    public void moveByDoesNotLeaveTheHostOrCountOwnPanes() {
        List<ChatModels.Session> two = Arrays.asList(
            s("a", "h1", "$1", 1), s("x", "h2", "$1", 1));
        assertNull(ChatReorder.moveBy(two, 0, 1));
        assertNull(ChatReorder.moveBy(two, 1, -1));
        List<ChatModels.Session> shared = Arrays.asList(
            pane("a1", "h1", "$1", 1, "@w1"), pane("a2", "h1", "$1", 1, "@w1"), s("b", "h1", "$1", 2));
        // One window down from a pane passes the other pane without counting it.
        ChatReorder.Result r = ChatReorder.moveBy(shared, 0, 1);
        assertEquals("b,a1,a2", ids(r.sessions));
        assertEquals("b", r.move.anchorId);
        assertNull(ChatReorder.moveBy(shared, 1, -1));
        List<ChatModels.Session> copy = new ArrayList<>(shared);
        assertEquals(ids(copy), ids(shared));
    }

    @Test
    public void aPinnedRowStaysAmongThePinned() throws Exception {
        List<ChatModels.Session> list = one();
        list.get(0).pinned = true;
        list.get(1).pinned = true;
        assertNull("Not out of the pinned ones", ChatReorder.drop(list, 0, 2));
        assertNull("Nor into them", ChatReorder.drop(list, 3, 1));
        assertEquals("b,a,c,d", ids(ChatReorder.drop(list, 0, 1).sessions));
        assertEquals("a,b,d,c", ids(ChatReorder.drop(list, 3, 2).sessions));
    }
}
