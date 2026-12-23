package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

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
import java.util.List;
import java.util.function.BooleanSupplier;

/** The stream of a conversation against a socket that stands in for the daemon. */
@RunWith(RobolectricTestRunner.class)
public class ChatStreamTest {
    private static final String WORKING = "{\"type\":\"state\",\"state\":\"working\"}";
    private final int idleTimeoutMs = ChatWebSocket.idleTimeoutMs;
    private final List<String> states = new ArrayList<>();
    private final List<String> ends = new ArrayList<>();
    private final List<String> answers = new ArrayList<>();
    private final List<String> queues = new ArrayList<>();
    private ServerSocket server;
    private volatile Socket peer;

    private final ChatClient.StreamListener listener = new ChatClient.StreamListener() {
        @Override public void onOpen() { }
        @Override public void onReady(long byteOffset) { }
        @Override public void onItem(@NonNull ChatModels.Item item, long byteOffset) { }
        @Override
        public void onState(@Nullable String state, @Nullable String prompt, @Nullable String modal,
                            @Nullable String paneError, @Nullable ChatModels.ApprovalDialog dialog,
                            boolean queued, boolean canBackground) {
            states.add(state);
        }
        @Override public void onQueue(@Nullable List<String> queue, boolean holds) { queues.add(queue + " " + holds); }
        @Override public void onAnswered(@NonNull String operationId) { answers.add(operationId); }
        @Override
        public void onSent(boolean delivered, boolean queued, boolean steered, boolean verified) {
            answers.add("sent");
        }
        @Override public void onDisconnected(@NonNull String reason) { ends.add(reason); }
    };

    @Before
    public void setUp() throws Exception {
        server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        Thread acceptor = new Thread(() -> {
            try {
                Socket socket = server.accept();
                BufferedReader in = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                String header;
                while ((header = in.readLine()) != null && !header.isEmpty()) { /* skip */ }
                socket.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\n\r\n"
                    .getBytes(StandardCharsets.UTF_8));
                peer = socket;
            } catch (Exception ignored) {
                // closed by tearDown
            }
        });
        acceptor.setDaemon(true);
        acceptor.start();
    }

    @After
    public void tearDown() throws Exception {
        ChatWebSocket.idleTimeoutMs = idleTimeoutMs;
        server.close();
        if (peer != null) peer.close();
    }

    private ChatClient.SessionSocket connect() throws Exception {
        ChatClient client = new ChatClient("http://127.0.0.1:" + server.getLocalPort(), null);
        ChatClient.SessionSocket socket = client.connectSessionSocket("claude:a", 0, listener);
        until(() -> peer != null && socket.isOpen(), false);
        return socket;
    }

    private void send(String text) throws Exception {
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        OutputStream out = peer.getOutputStream();
        out.write(new byte[] {(byte) 0x81, (byte) payload.length});
        out.write(payload);
        out.flush();
    }

    private void until(BooleanSupplier done, boolean runMain) throws Exception {
        for (int i = 0; i < 500 && !done.getAsBoolean(); i++) {
            if (runMain) shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(10);
        }
        assertTrue(done.getAsBoolean());
    }

    @Test
    public void aClosedStreamSaysNothingMore() throws Exception {
        ChatClient.SessionSocket socket = connect();
        send(WORKING);
        until(() -> states.size() == 1, true);

        // The state is on its way to the main thread when the user opens another conversation
        send(WORKING);
        until(() -> !shadowOf(Looper.getMainLooper()).isIdle(), false);
        socket.close();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, states.size());
        assertTrue(ends.isEmpty());
    }

    @Test
    public void theStateSaysWhatIsQueued() throws Exception {
        connect();
        send("{\"type\":\"state\",\"queueSize\":2,\"queue\":[\"a\",\"\"]}");
        send("{\"type\":\"state\",\"queued\":true}");
        send("{\"type\":\"state\"}");
        until(() -> queues.size() == 3, true);
        assertEquals(java.util.Arrays.asList("[a, ] true", "null true", "null false"), queues);
    }

    @Test
    public void anAnswerNamesItsPromptFirst() throws Exception {
        connect();
        send("{\"type\":\"sent\",\"delivered\":true,\"operationId\":\"id-1\"}");
        until(() -> answers.size() == 2, true);
        assertEquals(java.util.Arrays.asList("id-1", "sent"), answers);
    }

    @Test
    public void aSilentConnectionIsGivenUp() throws Exception {
        ChatWebSocket.idleTimeoutMs = 300;
        connect();
        until(() -> ends.size() == 1, true);
    }
}
