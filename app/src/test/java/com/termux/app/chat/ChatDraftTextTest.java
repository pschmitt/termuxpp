package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ChatDraftTextTest {

    @Test
    public void keepsTheSpacesTheUserTypedLast() {
        assertEquals("fix the ", ChatOverlayController.draftText("fix the "));
        assertEquals("fix the   ", ChatOverlayController.draftText("fix the   "));
    }

    @Test
    public void dropsLeadingBlanksAndTrailingLineBreaks() {
        assertEquals("fix the ", ChatOverlayController.draftText("  \nfix the \n"));
        assertEquals("a\nb ", ChatOverlayController.draftText("a\nb \r\n"));
    }

    @Test
    public void blankTextIsNoDraft() {
        assertEquals("", ChatOverlayController.draftText(""));
        assertEquals("", ChatOverlayController.draftText("  \n "));
    }

    @Test
    public void thePaneOnlyReplacesWhatTheUserDidNotWriteHere() {
        // A new agent's empty prompt, or somebody typing in the terminal, leaves the user's text alone
        assertFalse(ChatOverlayController.takesPaneDraft("fix the", ""));
        assertFalse(ChatOverlayController.takesPaneDraft("fix the tests", "fix the"));
        assertTrue(ChatOverlayController.takesPaneDraft("", "fix the"));
        assertTrue(ChatOverlayController.takesPaneDraft(" \n", ""));
        assertTrue(ChatOverlayController.takesPaneDraft("fix the ", "fix the"));
    }
}
