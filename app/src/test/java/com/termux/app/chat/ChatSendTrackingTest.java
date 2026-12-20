package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class ChatSendTrackingTest {

    private static ChatModels.Item item(String id, ChatModels.Kind kind, String text) {
        return new ChatModels.Item(id, kind, null, text, null, null, null, null, null, Collections.emptyList());
    }

    @Test
    public void aUserMessageConfirmsItsPrompt() {
        assertTrue(ChatSendTracking.matches("fix it", item("u1", ChatModels.Kind.USER, "fix it")));
        // Uploaded image paths come first
        assertTrue(ChatSendTracking.matches("fix it", item("u1", ChatModels.Kind.USER, "/up/a.png\nfix it")));
        assertFalse(ChatSendTracking.matches("fix it", item("u1", ChatModels.Kind.USER, "something else")));
        assertFalse(ChatSendTracking.matches("fix it", item("a1", ChatModels.Kind.ASSISTANT, "fix it")));
    }

    @Test
    public void imageMarkersAndLineBreaksDoNotCount() {
        // Claude records a pasted image as a marker and may join the paragraphs
        assertTrue(ChatSendTracking.matches("yes wrng chat.\n\nBut now I noticed",
            item("u1", ChatModels.Kind.USER, "[Image #32] yes wrng chat.\nBut now I noticed")));
        assertFalse(ChatSendTracking.matches("yes wrng chat.",
            item("u1", ChatModels.Kind.USER, "[Image #32] something else")));
    }

    @Test
    public void aShellItemConfirmsABangPrompt() {
        assertTrue(ChatSendTracking.matches("! ls -la", item("s1", ChatModels.Kind.SHELL, "ls -la")));
    }

    @Test
    public void onlyRecentUserMessagesConfirm() {
        List<ChatModels.Item> items = Arrays.asList(
            item("u1", ChatModels.Kind.USER, "first"),
            item("a1", ChatModels.Kind.ASSISTANT, "ok"),
            item("u2", ChatModels.Kind.USER, "second"));
        assertTrue(ChatSendTracking.confirmedIn(items, "second"));
        assertTrue(ChatSendTracking.confirmedIn(items, "first"));
        assertFalse(ChatSendTracking.confirmedIn(items, "third"));
    }

    @Test
    public void firstMatchPicksTheConfirmedPrompt() {
        List<String> pending = Arrays.asList("one", "two");
        assertEquals("two", ChatSendTracking.firstMatch(pending, item("u", ChatModels.Kind.USER, "two")));
        assertNull(ChatSendTracking.firstMatch(pending, item("u", ChatModels.Kind.USER, "three")));
    }
}
