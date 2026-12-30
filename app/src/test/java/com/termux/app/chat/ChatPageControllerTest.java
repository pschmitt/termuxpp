package com.termux.app.chat;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** Which conversation the page opens, and what it is told of the settings. */
public class ChatPageControllerTest {
    private static ChatModels.Session session(String host, String id, String window, String pane) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject().put("id", id).put("agent", "claude").put("windowId", window)
            .put("paneId", pane)).withEndpoint(host, "gateway://" + host);
    }

    @Test
    public void namesConversationsAsThePageDoes() {
        assertEquals("claude:1", ChatPageController.pageId("", "claude:1"));
        assertEquals("lap/claude:1", ChatPageController.pageId("lap", "claude:1"));
        assertArrayEquals(new String[] {"", "claude:1"}, ChatPageController.split("claude:1"));
        assertArrayEquals(new String[] {"lap", "a/b"}, ChatPageController.split("lap/a/b"));
    }

    @Test
    public void findsTheConversationOfATerminal() throws Exception {
        ChatModels.Session desk = session("desk", "claude:1", "@1", "%1");
        ChatModels.Session lap = session("lap", "claude:2", "@1", "%1");
        ChatModels.Session other = session("lap", "claude:3", "@1", "%2");
        List<ChatModels.Session> all = Arrays.asList(desk, lap, other);
        assertSame(other, ChatPageController.find(all, "claude:3", null, null, null));
        assertNull("not another one instead", ChatPageController.find(all, "claude:9", "@1", "lap", "%1"));
        assertSame(lap, ChatPageController.find(all, null, "@1", "lap.example.org", null));
        assertSame(other, ChatPageController.find(all, null, "@1", "lap", "%2"));
        assertSame(other, ChatPageController.find(all, null, null, "lap", "%2"));
        assertNull("panes are only told apart with their host", ChatPageController.find(all, null, null, null, "%2"));
        assertNull(ChatPageController.find(all, null, "@7", "lap", null));
    }

    @Test
    public void readsTheVersionOfTheWebView() {
        assertEquals(144, ChatPageController.majorOf("144.0.7559.31"));
        assertEquals(0, ChatPageController.majorOf("dev"));
        assertEquals(0, ChatPageController.majorOf(null));
    }

    @Test
    public void goesRoundTheConversations() {
        assertEquals(0, ChatPageController.next(2, 3, true));
        assertEquals(2, ChatPageController.next(0, 3, false));
        assertEquals(0, ChatPageController.next(-1, 3, true));
        assertEquals(2, ChatPageController.next(-1, 3, false));
    }

    @Test
    public void tellsThePageTheSettings() throws Exception {
        JSONObject usual = new JSONObject(ChatPageController.wishes(null, 16, "traditional", null, null, null, true, true));
        assertEquals(100, usual.getInt("textSize"));
        assertEquals("sans", usual.getString("font"));
        assertEquals("traditional", usual.getString("promptBox"));
        assertTrue(usual.getBoolean("cleanPhotos") && usual.getBoolean("swipeSides"));
        assertTrue(usual.isNull("accent") && usual.isNull("bubble") && usual.isNull("bubbleText"));
        JSONObject own = new JSONObject(ChatPageController.wishes("terminal", 20, "compact", 0xffffcc00, null, 0xff000001, false, false));
        assertEquals(125, own.getInt("textSize"));
        assertEquals("mono", own.getString("font"));
        assertEquals("#ffcc00", own.getString("accent"));
        assertEquals("the bubble is the accent's, as in the native Chat View", "#ffcc00", own.getString("bubble"));
        assertEquals("#000001", own.getString("bubbleText"));
        assertFalse(own.getBoolean("cleanPhotos") || own.getBoolean("swipeSides"));
        assertEquals("a font of the phone is not the page's", "sans",
            new JSONObject(ChatPageController.wishes("~/x.ttf", 16, "compact", null, null, null, true, true)).getString("font"));
    }
}
