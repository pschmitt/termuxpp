package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;

import androidx.annotation.NonNull;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** What became of a prompt whose answer was lost, against a socket that stands in for the daemon. */
@RunWith(RobolectricTestRunner.class)
public class ChatUnansweredSendsTest {
    private final List<String> heard = new ArrayList<>();
    private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    /** Status and body of each answer in turn; the last one repeats. */
    private final List<String> answers = Collections.synchronizedList(new ArrayList<>());
    private ServerSocket server;
    private ChatClient client;

    private final ChatUnansweredSends<String> sends = new ChatUnansweredSends<>(new ChatUnansweredSends.Host<String>() {
        @Override
        public void onSent(@NonNull String send, @NonNull ChatClient.SendOutcome o) {
            heard.add("sent " + send + " " + o.delivered);
        }

        @Override
        public void onRefused(@NonNull String send, @NonNull ChatClient.SendOutcome o) {
            heard.add("refused " + send + " " + o.code + " " + o.mayHaveArrived);
        }

        @Override
        public void onNeverCame(@NonNull String send) {
            heard.add("never " + send);
        }
    });

    @Before
    public void setUp() throws Exception {
        server = new ServerSocket(0, 20, InetAddress.getLoopbackAddress());
        Thread acceptor = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    String line = in.readLine();
                    int length = 0;
                    String header;
                    while ((header = in.readLine()) != null && !header.isEmpty()) {
                        if (header.toLowerCase().startsWith("content-length:")) {
                            length = Integer.parseInt(header.substring(15).trim());
                        }
                    }
                    char[] body = new char[length];
                    for (int n = 0; n < length; ) n += in.read(body, n, length - n);
                    String answer = answers.size() > 1 ? answers.remove(0) : answers.get(0);
                    byte[] bytes = answer.substring(3).trim().getBytes(StandardCharsets.UTF_8);
                    requests.add(line + " " + new String(body));
                    socket.getOutputStream().write(("HTTP/1.1 " + answer.substring(0, 3) + " X\r\nContent-Length: "
                        + bytes.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                    socket.getOutputStream().write(bytes);
                } catch (Exception e) {
                    // closed by tearDown
                }
            }
        });
        acceptor.setDaemon(true);
        acceptor.start();
        client = new ChatClient("http://127.0.0.1:" + server.getLocalPort(), null);
    }

    @After
    public void tearDown() throws Exception {
        server.close();
    }

    private void until(BooleanSupplier done) throws Exception {
        for (int i = 0; i < 500 && !done.getAsBoolean(); i++) {
            shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS);
            Thread.sleep(10);
        }
        assertTrue(done.getAsBoolean());
    }

    private String ask(String... inTurn) throws Exception {
        heard.clear();
        answers.clear();
        answers.addAll(Arrays.asList(inTurn));
        sends.add("id", "claude:a", "hello");
        sends.ask(client, "claude:a");
        until(() -> !heard.isEmpty());
        assertFalse(sends.contains("id"));
        return String.join(",", heard);
    }

    @Test
    public void theDaemonTellsWhatBecameOfIt() throws Exception {
        assertEquals("sent hello true", ask("200 {\"state\":\"running\"}",
            "200 {\"state\":\"sent\",\"result\":{\"delivered\":true}}"));
        assertEquals(2, requests.size());
        assertTrue(requests.get(0).startsWith("GET /v1/operations/id "));
        assertEquals("refused hello outcome_unknown true", ask("200 {\"state\":\"failed\",\"error\":"
            + "{\"code\":\"outcome_unknown\",\"message\":\"m\",\"duplicateRisk\":true}}"));
        assertEquals("never hello", ask("404 {\"code\":\"operation_unknown\",\"message\":\"no such send\"}"));
    }

    @Test
    public void anOlderDaemonSaysNothing() throws Exception {
        answers.add("404 ");
        sends.add("id", "claude:a", "hello");
        sends.ask(client, "claude:a");
        until(() -> !sends.contains("id"));
        assertTrue(heard.isEmpty());
    }

    @Test
    public void onlyTheConversationsOwnAndNoneTakenBack() throws Exception {
        answers.add("404 {\"code\":\"operation_unknown\"}");
        sends.add("other", "codex:b", "other");
        sends.add("deleted", "claude:a", "deleted");
        sends.add("id", "claude:a", "hello");
        sends.ask(client, "claude:a");
        // Deleted while the question is on its way: it must not go out again
        assertEquals("deleted", sends.remove("deleted"));
        until(() -> requests.size() == 2 && !heard.isEmpty());
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(Collections.singletonList("never hello"), heard);
        assertTrue(sends.contains("other"));
        assertNull(sends.remove("id"));
    }

    @Test
    public void aPromptCarriesItsId() throws Exception {
        answers.add("200 {\"delivered\":true}");
        List<String> done = new ArrayList<>();
        client.sendMessage("claude:a", "hi", Collections.emptyList(), true, false, null, "id-1",
            new ChatClient.Callback<Void>() {
                @Override public void onSuccess(Void result) { done.add("ok"); }
                @Override public void onError(@NonNull String message) { done.add(message); }
            });
        until(() -> !done.isEmpty());
        assertEquals("ok", done.get(0));
        String body = requests.get(0).substring(requests.get(0).indexOf('{'));
        assertEquals("id-1", new JSONObject(body).getString("operationId"));
    }
}
