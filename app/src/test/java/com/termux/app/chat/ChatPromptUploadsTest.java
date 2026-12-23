package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The files of a prompt on their way to a host that loses the connection, or its memory. */
@RunWith(RobolectricTestRunner.class)
public class ChatPromptUploadsTest {
    private final Set<String> onHost = Collections.synchronizedSet(new HashSet<>());
    private final List<String> heard = new ArrayList<>();
    private volatile String refused = "";
    private boolean goesOn = true;
    private FakeDaemon daemon;
    private ChatClient client;
    private final List<ChatPromptFile> files = Arrays.asList(file("one"), file("two"), file("three"));

    private static ChatPromptFile file(String content) {
        return new ChatPromptFile(content.getBytes(StandardCharsets.UTF_8), "text/plain", content + ".txt", null);
    }

    @Before
    public void setUp() throws Exception {
        daemon = new FakeDaemon(request -> {
            if (request.startsWith("GET /v1/images/")) {
                return onHost.contains(request.substring(15)) ? "304" : "404";
            }
            String content = request.substring(request.lastIndexOf(' ') + 1);
            if (content.equals(refused)) return null;
            onHost.add("id-" + content);
            return "200 {\"id\":\"id-" + content + "\",\"path\":\"/u/" + content + "\"}";
        });
        client = new ChatClient(daemon.url(), null);
    }

    @After
    public void tearDown() throws Exception {
        daemon.close();
        client.shutdown();
    }

    private void run() throws Exception {
        heard.clear();
        ChatPromptUploads.run(client, "claude:a", files, new ChatPromptUploads.Listener() {
            @Override public boolean goesOn() { return goesOn; }
            @Override public void onProgress(long sent, long all) { assertTrue(sent <= all && all == 11); }
            @Override public void onDone(@NonNull List<String> ids) { heard.add("done " + ids); }
            @Override public void onFailed(@NonNull String message) { heard.add("failed"); }
        });
        FakeDaemon.until(() -> !heard.isEmpty());
    }

    @Test
    public void theNextTryGoesOnWithTheFileThatFailed() throws Exception {
        refused = "two";
        run();
        assertEquals(Collections.singletonList("failed"), heard);
        refused = "";
        daemon.requests.clear();
        run();
        assertEquals(Collections.singletonList("done [id-one, id-two, id-three]"), heard);
        assertEquals(2, daemon.asked("POST").size());
        assertEquals(Collections.singletonList("GET /v1/images/id-one"), daemon.asked("GET"));
    }

    @Test
    public void aFileTheDaemonForgotIsSentAgain() throws Exception {
        refused = "three";
        run();
        refused = "";
        onHost.remove("id-one");
        daemon.requests.clear();
        run();
        assertEquals(Collections.singletonList("done [id-one, id-two, id-three]"), heard);
        assertEquals(2, daemon.asked("POST").size());
        assertTrue(onHost.contains("id-one"));
    }

    @Test
    public void anotherHostGetsAllFiles() throws Exception {
        run();
        try (FakeDaemon other = new FakeDaemon(daemon.handler)) {
            client.shutdown();
            client = new ChatClient(other.url(), null);
            run();
            assertEquals(3, other.asked("POST").size());
        }
    }

    @Test
    public void aPromptTakenBackSendsNothing() throws Exception {
        goesOn = false;
        ChatPromptUploads.run(client, "claude:a", files, new ChatPromptUploads.Listener() {
            @Override public boolean goesOn() { return false; }
            @Override public void onProgress(long sent, long all) { heard.add("progress"); }
            @Override public void onDone(@NonNull List<String> ids) { heard.add("done"); }
            @Override public void onFailed(@NonNull String message) { heard.add("failed"); }
        });
        assertTrue(heard.isEmpty());
        assertTrue(daemon.requests.isEmpty());
    }
}
