package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import dev.pschmitt.termux.shared.termux.settings.properties.TerminalGestureAction;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;

/** What the page is told of the settings. */
public class ChatPageWishesTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    private static JSONObject json(ChatPageWishes wishes) throws Exception {
        return new JSONObject(wishes.toString());
    }

    @Test
    public void tellsOfColoursAndSizes() throws Exception {
        JSONObject usual = json(ChatPageWishes.start().look(16, "traditional", null, null, null));
        assertEquals(100, usual.getInt("textSize"));
        assertEquals("traditional", usual.getString("promptBox"));
        assertTrue(usual.isNull("accent") && usual.isNull("bubble") && usual.isNull("bubbleText"));
        JSONObject own = json(ChatPageWishes.start().look(20, "compact", 0xffffcc00, null, 0xff000001));
        assertEquals(125, own.getInt("textSize"));
        assertEquals("#ffcc00", own.getString("accent"));
        assertEquals("the bubble is the accent's, as in the native Chat View", "#ffcc00", own.getString("bubble"));
        assertEquals("#000001", own.getString("bubbleText"));
    }

    @Test
    public void namesFontsAndTheirFiles() throws Exception {
        assertEquals("mono", json(ChatPageWishes.start().font("font", "terminal", null, "sans")).getString("font"));
        assertEquals("a file that is gone", "sans", json(ChatPageWishes.start().font("font", "~/x.ttf", null, "sans")).getString("font"));
        File file = folder.newFile("Mine.ttf");
        assertNull("empty", ChatPageFont.of(file.getPath()));
        Files.write(file.toPath(), new byte[] {1, 2, 3});
        ChatPageFont font = ChatPageFont.of(file.getPath());
        assertNotNull(font);
        assertEquals("Mine.ttf", font.name);
        assertFalse("the page learns no path", font.tag.contains("/"));
        JSONObject own = json(ChatPageWishes.start().font("panelFont", file.getPath(), font, "mono"));
        assertEquals("own", own.getString("panelFont"));
        assertEquals(font.tag, own.getString("panelFontTag"));
        Files.write(file.toPath(), new byte[] {1, 2, 3, 4});
        assertFalse(font.tag.equals(ChatPageFont.of(file.getPath()).tag));
        File link = new File(folder.getRoot(), "font.ttf"), next = folder.newFile("Next.ttf");
        Files.write(next.toPath(), new byte[] {4, 3, 2, 1});
        assertTrue(next.setLastModified(1000) && file.setLastModified(1000));
        Files.createSymbolicLink(link.toPath(), file.toPath());
        String before = ChatPageFont.of(link.getPath()).tag;
        Files.delete(link.toPath());
        Files.createSymbolicLink(link.toPath(), next.toPath());
        assertFalse("the link goes elsewhere", before.equals(ChatPageFont.of(link.getPath()).tag));
        File other = folder.newFile("notes.txt");
        Files.write(other.toPath(), new byte[] {1});
        assertNull("nothing but fonts", ChatPageFont.of(other.getPath()));
    }

    @Test
    public void givesPanelsAPlaceThatThePageHas() throws Exception {
        assertEquals("top", json(ChatPageWishes.start().panels("top", 12)).getString("panelPlace"));
        assertEquals("tabs", json(ChatPageWishes.start().panels("floating", 12)).getString("panelPlace"));
        assertEquals("sheet", json(ChatPageWishes.start().panels("reading", 12)).getString("panelPlace"));
        assertTrue("the page's own size", json(ChatPageWishes.start().panels("sheet", 12)).isNull("panelSize"));
        assertEquals(14, json(ChatPageWishes.start().panels("sheet", 14)).getInt("panelSize"));
    }

    @Test
    public void givesBackTheSwipesThatThePageDoesNotKnow() throws Exception {
        JSONObject usual = json(ChatPageWishes.start().swipes(TerminalGestureAction.NEXT_CONVERSATION, TerminalGestureAction.PREVIOUS_CONVERSATION));
        assertEquals("next previous", usual.getString("swipeLeft") + " " + usual.getString("swipeRight"));
        assertTrue(usual.getBoolean("swipeSides"));
        JSONObject own = json(ChatPageWishes.start().swipes(TerminalGestureAction.NONE, TerminalGestureAction.OPEN_SIDEBAR));
        assertEquals("off app", own.getString("swipeLeft") + " " + own.getString("swipeRight"));
        assertFalse(own.getBoolean("swipeSides"));
    }

    @Test
    public void namesTheAgents() throws Exception {
        assertEquals("[]", json(ChatPageWishes.start().agents(null)).getJSONArray("agents").toString());
        assertEquals("[]", json(ChatPageWishes.start().agents("{broken")).getJSONArray("agents").toString());
        assertEquals("codex", json(ChatPageWishes.start().agents("[{\"id\":\"codex\",\"enabled\":false}]"))
            .getJSONArray("agents").getJSONObject(0).getString("id"));
    }
}
