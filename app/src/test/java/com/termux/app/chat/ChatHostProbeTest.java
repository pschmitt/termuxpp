package com.termux.app.chat;

import static com.termux.app.chat.ChatHostProbe.Action;
import static com.termux.app.chat.ChatHostProbe.Result;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;

public class ChatHostProbeTest {
    @Test
    public void anAnsweringSocketIsNeverReplacedNorDuplicated() {
        assertEquals(Action.CONNECTED, ChatHostProbe.decide(Result.ANSWERS, false));
        assertEquals(Action.CONNECTED, ChatHostProbe.decide(Result.ANSWERS, true));
    }

    @Test
    public void aRefusedSocketIsStaleUnlessASessionIsStillConnecting() {
        assertEquals(Action.DELETE_STALE_AND_START, ChatHostProbe.decide(Result.REFUSED, false));
        assertEquals(Action.WAIT, ChatHostProbe.decide(Result.REFUSED, true));
    }

    @Test
    public void noFileStartsASessionUnlessOneIsConnecting() {
        assertEquals(Action.START, ChatHostProbe.decide(Result.NO_FILE, false));
        assertEquals(Action.WAIT, ChatHostProbe.decide(Result.NO_FILE, true));
    }

    @Test
    public void anUnsureSocketIsNotTouched() {
        assertEquals(Action.WAIT, ChatHostProbe.decide(Result.UNSURE, false));
        assertEquals(Action.WAIT, ChatHostProbe.decide(Result.UNSURE, true));
    }

    @Test
    public void onlyAnAnsweringSocketCountsAsConnected() {
        assertTrue(ChatHostProbe.isConnected(Result.ANSWERS));
        assertFalse(ChatHostProbe.isConnected(Result.REFUSED));
        assertFalse(ChatHostProbe.isConnected(Result.NO_FILE));
        assertFalse(ChatHostProbe.isConnected(Result.UNSURE));
    }

    @Test
    public void failuresAreClassified() {
        assertEquals(Result.REFUSED, ChatHostProbe.classify(new IOException("Connection refused")));
        assertEquals(Result.REFUSED, ChatHostProbe.classify(new IOException("connect failed: ECONNREFUSED")));
        assertEquals(Result.NO_FILE, ChatHostProbe.classify(new IOException("No such file or directory")));
        assertEquals(Result.UNSURE, ChatHostProbe.classify(new SocketTimeoutException("Read timed out")));
        assertEquals(Result.UNSURE, ChatHostProbe.classify(new IOException("Broken pipe")));
    }
}
