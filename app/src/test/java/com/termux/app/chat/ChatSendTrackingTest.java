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

    @Test
    public void anErrorOnTheWayIsNotTheDaemonsRefusal() {
        String unreachable = ChatSendTracking.httpError(502, "{\"code\":\"host_unreachable\",\"message\":\"x\"}", "HTTP 502");
        assertTrue(ChatSendTracking.neverLeft(unreachable));
        assertTrue(ChatSendTracking.neverLeft(ChatSendTracking.UPLOAD_FAILED + unreachable));
        assertEquals(unreachable, ChatSendTracking.httpError(503, "{\"code\":\"not_known_yet\",\"message\":\"x\"}", "HTTP 503"));
        for (String body : new String[] {"", "<html>Bad Gateway</html>", "{\"code\":\"daemon_unreachable\",\"message\":\"x\"}",
            "{\"code\":\"submit_unconfirmed\",\"message\":\"x\",\"duplicateRisk\":true}"}) {
            String said = ChatSendTracking.httpError(502, body, "HTTP 502");
            assertTrue(body, ChatSendTracking.mayHaveArrived(said));
            assertFalse(body, ChatSendTracking.neverLeft(said));
            assertTrue(body, ChatSendTracking.neverLeft(ChatSendTracking.UPLOAD_FAILED + said));
        }
        String refused = ChatSendTracking.httpError(409, "{\"code\":\"session_busy\",\"message\":\"Busy\"}", "HTTP 409");
        assertEquals("Busy", refused);
        assertFalse(ChatSendTracking.mayHaveArrived(refused));
        assertEquals("HTTP 500", ChatSendTracking.httpError(500, "", "HTTP 500"));
    }

    @Test
    public void withoutANetworkThePromptNeverLeft() {
        for (String said : new String[] {"Unable to resolve host \"chat.example.org\": No address associated with hostname",
            "failed to connect to chat.example.org/192.0.2.1 (port 443) from /10.0.0.2 (port 40000) after 10000ms",
            "Failed to connect to /127.0.0.1:7502", "Not connected to the gateway"}) {
            assertTrue(said, ChatSendTracking.neverLeft(said));
            assertFalse(said, ChatSendTracking.mayHaveArrived(said));
        }
    }
}
