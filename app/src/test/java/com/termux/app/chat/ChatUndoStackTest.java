package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class ChatUndoStackTest {
    @Test
    public void oneCloseNamesTheConversation() {
        ChatUndoStack<String> stack = new ChatUndoStack<>();
        assertTrue(stack.isEmpty());
        stack.push("proj", "t1");
        assertEquals("Closed proj", stack.message());
        assertEquals(1, stack.size());
        assertTrue(stack.hasUndoable());
    }

    @Test
    public void severalClosesAreCounted() {
        ChatUndoStack<String> stack = new ChatUndoStack<>();
        stack.push("a", "t1");
        stack.push("b", "t2");
        assertEquals("Closed 2 conversations", stack.message());
        stack.push("c", null);
        assertEquals("Closed 3 conversations", stack.message());
    }

    @Test
    public void undoAllGivesTheLastCloseFirstAndEmptiesTheStack() {
        ChatUndoStack<String> stack = new ChatUndoStack<>();
        stack.push("a", "t1");
        stack.push("b", null);
        stack.push("c", "t3");
        assertEquals(Arrays.asList("t3", "t1"), stack.items());
        assertEquals(Arrays.asList("t3", "t1"), stack.undoAll());
        assertTrue(stack.isEmpty());
        assertEquals(Collections.emptyList(), stack.undoAll());
    }

    @Test
    public void closesThatCannotBeResumedHaveNoUndo() {
        ChatUndoStack<String> stack = new ChatUndoStack<>();
        stack.push("a", null);
        assertFalse(stack.hasUndoable());
        assertEquals("Closed a", stack.message());
        stack.push("b", "t");
        assertTrue(stack.hasUndoable());
    }

    @Test
    public void clearDropsEverything() {
        ChatUndoStack<String> stack = new ChatUndoStack<>();
        stack.push("a", "t1");
        stack.push("b", "t2");
        stack.clear();
        assertTrue(stack.isEmpty());
        assertFalse(stack.hasUndoable());
        assertEquals(Collections.emptyList(), stack.items());
        // The timeout clears the stack; the next close starts a new count.
        stack.push("c", "t3");
        assertEquals("Closed c", stack.message());
    }

    @Test
    public void failureMessageNamesTheConversations() {
        assertEquals("Could not reopen a: expired",
            ChatUndoStack.failureMessage(Collections.singletonList("a"), "expired"));
        assertEquals("Could not reopen a", ChatUndoStack.failureMessage(Collections.singletonList("a"), null));
        assertEquals("Could not reopen a, b", ChatUndoStack.failureMessage(Arrays.asList("a", "b"), "expired"));
    }
}
