package com.termux.app.chat;

import static org.junit.Assert.assertEquals;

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
}
