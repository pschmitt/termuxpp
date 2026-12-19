package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** What the app sends for the composer: especially a draft the agent's pane already shows. */
public class ChatSendPlanTest {
    @Test
    public void paneDraftWithAnImageTokenGoesOutAsTheCaseIsAndWithoutClearFirst() {
        // The image was pasted into the pane earlier (no staged chip left); the rest was typed at the desktop
        ChatOverlayController.SendPlan plan = ChatOverlayController.planSend(
            "[Image #1] and the rest", "[Image #1] and the rest", false);
        assertEquals("[Image #1] and the rest", plan.text);
        assertFalse(plan.clearFirst);
        assertNull(plan.replaces);
    }

    @Test
    public void textIsExactlyThePanesEvenWithBlanksTheComposerTrims() {
        ChatOverlayController.SendPlan plan = ChatOverlayController.planSend(
            "[Image #1] and the rest ", "[Image #1] and the rest ", false);
        assertEquals("[Image #1] and the rest ", plan.text);
        assertFalse(plan.clearFirst);
    }

    @Test
    public void textTheUserChangedInTheAppClearsThePaneFirst() {
        ChatOverlayController.SendPlan plan = ChatOverlayController.planSend(
            "[Image #1] and more", "[Image #1] and the rest", false);
        assertEquals("[Image #1] and more", plan.text);
        assertTrue(plan.clearFirst);
        // The daemon may clear the pane's draft, which the user saw here, and puts the image back
        assertEquals("[Image #1] and the rest", plan.replaces);
    }

    @Test
    public void newFilesFromTheAppKeepTheOldBehaviour() {
        ChatOverlayController.SendPlan plan = ChatOverlayController.planSend("look", "look", true);
        assertEquals("look", plan.text);
        assertTrue(plan.clearFirst);
    }

    @Test
    public void noPaneDraftMeansNoClearFirst() {
        ChatOverlayController.SendPlan plan = ChatOverlayController.planSend("  hello \n", null, false);
        assertEquals("hello", plan.text);
        assertFalse(plan.clearFirst);
        assertNull(plan.replaces);
        assertFalse(ChatOverlayController.planSend("hello", "", false).clearFirst);
    }
}
