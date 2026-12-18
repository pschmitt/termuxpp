package com.termux.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.termux.app.chat.ChatModels;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class AgentLiveNotificationTest {
    private static AgentLiveNotification.Snapshot snapshot(String snippet, List<ChatModels.QuickOption> options) {
        return new AgentLiveNotification.Snapshot("t", "@1", "w", "waiting", "Allow?", "claude:a", "claude",
            "Fix it", snippet, options);
    }

    @Test
    public void unchangedSummaryIsNotARepost() {
        List<ChatModels.QuickOption> options = Arrays.asList(
            new ChatModels.QuickOption("Approve", "respond", "approve"),
            new ChatModels.QuickOption("Deny", "respond", "deny"));
        List<ChatModels.QuickOption> copy = Arrays.asList(
            new ChatModels.QuickOption("Approve", "respond", "approve"),
            new ChatModels.QuickOption("Deny", "respond", "deny"));
        assertTrue(AgentLiveNotification.sameContent(snapshot("Allow?", options), snapshot("Allow?", copy)));
    }

    @Test
    public void snippetOrOptionChangeIsARepost() {
        List<ChatModels.QuickOption> none = Collections.emptyList();
        assertFalse(AgentLiveNotification.sameContent(snapshot("Allow?", none), snapshot("Allow it?", none)));
        assertFalse(AgentLiveNotification.sameContent(snapshot("Allow?", none), snapshot("Allow?",
            Collections.singletonList(new ChatModels.QuickOption("Yes", "send", "yes")))));
    }
}
