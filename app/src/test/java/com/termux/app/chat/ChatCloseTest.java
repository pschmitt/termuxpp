package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;

public class ChatCloseTest {
    @Test
    public void resumableCloseCarriesTheToken() throws Exception {
        ChatClient.CloseResult r = ChatClient.parseCloseResult(
            new JSONObject("{\"resumable\":true,\"resume\":\"0a1b2c\",\"label\":\"Fix the login bug\",\"x\":1}"));
        assertTrue(r.resumable);
        assertEquals("0a1b2c", r.token);
        assertEquals("Fix the login bug", r.label);
    }

    @Test
    public void notResumableHasNoToken() throws Exception {
        ChatClient.CloseResult r = ChatClient.parseCloseResult(
            new JSONObject("{\"resumable\":false,\"label\":\"w\"}"));
        assertFalse(r.resumable);
        assertNull(r.token);
        assertEquals("w", r.label);
    }

    @Test
    public void tokenAloneMakesItResumableAndAnEmptyTokenDoesNot() throws Exception {
        assertTrue(ChatClient.parseCloseResult(new JSONObject("{\"resume\":\"t\"}")).resumable);
        ChatClient.CloseResult empty = ChatClient.parseCloseResult(new JSONObject("{\"resumable\":true,\"resume\":\"\"}"));
        assertFalse(empty.resumable);
        assertNull(empty.token);
        // The daemon says it is resumable but sent no token: nothing to undo with.
        assertFalse(ChatClient.parseCloseResult(new JSONObject("{\"resumable\":true}")).resumable);
    }

    @Test
    public void resumeBodyHoldsTheToken() throws Exception {
        assertEquals("{\"token\":\"abc\"}", ChatClient.resumeBody("abc").toString());
    }

    @Test
    public void errorsShowTheDaemonsReason() {
        assertEquals("a dialog is open", ChatClient.errorMessage(new ChatClient.HttpError(409, "a dialog is open")));
        assertEquals("unknown or expired resume token",
            ChatClient.errorMessage(new ChatClient.HttpError(404, "unknown or expired resume token")));
        assertTrue(ChatClient.errorMessage(new ChatClient.HttpError(404, "")).contains("HTTP 404"));
        assertEquals("boom", ChatClient.errorMessage(new IOException("boom")));
    }

    @Test
    public void rowTitleIsTheWindowNameElseTheAgent() throws Exception {
        ChatModels.Session named = ChatModels.Session.fromJson(new JSONObject(
            "{\"id\":\"a\",\"agent\":\"claude\",\"windowName\":\"proj\",\"paneId\":\"%1\",\"transcriptPath\":\"\"}"));
        assertEquals("proj", ChatConversationsSheet.rowTitle(named));
        ChatModels.Session unnamed = ChatModels.Session.fromJson(new JSONObject(
            "{\"id\":\"b\",\"agent\":\"claude\",\"windowName\":\"\",\"paneId\":\"%2\",\"transcriptPath\":\"\"}"));
        assertEquals(unnamed.agentLabel(), ChatConversationsSheet.rowTitle(unnamed));
    }
}
