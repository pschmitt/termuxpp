package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;

import androidx.annotation.NonNull;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
public class ChatClientClientsTest {
    private ServerSocket server;
    private final List<String> requests = new ArrayList<>();
    private volatile int status = 200;
    private volatile String body = "{}";

    @Before
    public void setUp() throws Exception {
        server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread acceptor = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    String line = in.readLine();
                    String header;
                    while ((header = in.readLine()) != null && !header.isEmpty()) { /* skip */ }
                    if (line == null) continue;
                    synchronized (requests) {
                        requests.add(line.split(" ")[0] + " " + line.split(" ")[1]);
                    }
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    String head = "HTTP/1.1 " + status + (status == 200 ? " OK" : " Not Found")
                        + "\r\nContent-Type: application/json\r\nContent-Length: " + bytes.length
                        + "\r\nConnection: close\r\n\r\n";
                    OutputStream out = socket.getOutputStream();
                    out.write(head.getBytes(StandardCharsets.UTF_8));
                    out.write(bytes);
                    out.flush();
                } catch (Exception e) {
                    // closed by tearDown
                }
            }
        });
        acceptor.setDaemon(true);
        acceptor.start();
    }

    @After
    public void tearDown() throws Exception {
        server.close();
    }

    private ChatClient client() {
        return new ChatClient("http://127.0.0.1:" + server.getLocalPort(), null);
    }

    private static final class Result implements ChatClient.Callback<List<String>> {
        volatile List<String> ok;
        volatile String error;
        volatile boolean notFound;

        @Override public void onSuccess(List<String> result) { ok = result; }
        @Override public void onError(@NonNull String message) { error = message; }
        @Override public void onNotFound(@NonNull String b, @NonNull String message) { notFound = true; }

        boolean done() { return ok != null || error != null || notFound; }
    }

    private void await(Result r) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!r.done() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS);
            Thread.sleep(20);
        }
        assertTrue("no answer", r.done());
    }

    @Test
    public void suspendPostsAndReturnsTheTtys() throws Exception {
        body = "{\"suspended\":[\"/dev/pts/3\",\"/dev/pts/4\"]}";
        Result r = new Result();
        client().suspendClients(r);
        await(r);
        assertEquals(Arrays.asList("/dev/pts/3", "/dev/pts/4"), r.ok);
        assertEquals("POST /v1/clients/suspend", requests.get(0));
    }

    @Test
    public void resumePosts() throws Exception {
        Result r = new Result();
        client().resumeClients(r);
        await(r);
        assertTrue(r.ok.isEmpty());
        assertEquals("POST /v1/clients/resume", requests.get(0));
    }

    @Test
    public void anOlderDaemonAnswers404AsNotFound() throws Exception {
        status = 404;
        body = "not found";
        Result r = new Result();
        client().suspendClients(r);
        await(r);
        assertTrue(r.notFound);
    }

    private static final class Alive implements ChatClient.Callback<Boolean> {
        volatile Boolean alive;
        @Override public void onSuccess(Boolean result) { alive = result; }
        @Override public void onError(@NonNull String message) { alive = null; }
    }

    private void await(Alive r) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (r.alive == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS);
            Thread.sleep(20);
        }
        assertTrue("no answer", r.alive != null);
    }

    @Test
    public void aProbeThatGetsAnAnswerIsAlive() throws Exception {
        body = "[]";
        Alive r = new Alive();
        client().probe(false, r);
        await(r);
        assertTrue(r.alive);
        assertEquals("GET /v1/sessions?summary=1", requests.get(0));
    }

    @Test
    public void anHttp404IsNotADeadConnection() throws Exception {
        status = 404;
        Alive r = new Alive();
        client().probe(true, r);
        await(r);
        assertTrue(r.alive);
        assertEquals("POST /v1/clients/resume", requests.get(0));
    }

    @Test
    public void aRefusedConnectionIsDead() throws Exception {
        int port = server.getLocalPort();
        server.close();
        Alive r = new Alive();
        new ChatClient("http://127.0.0.1:" + port, null).setReadTimeoutMs(500).probe(false, r);
        await(r);
        assertFalse(r.alive);
    }

    @Test
    public void aSilentDaemonTimesOutAndIsDead() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Alive r = new Alive();
            new ChatClient("http://127.0.0.1:" + silent.getLocalPort(), null).setReadTimeoutMs(300).probe(false, r);
            await(r);
            assertFalse(r.alive);
        }
    }
}
