package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.FileObserver;
import android.os.Looper;

import androidx.annotation.NonNull;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.BooleanSupplier;
import java.util.zip.Deflater;

/** Pairing, and the one connection for all hosts, against a server that stands in for the gateway. */
@RunWith(RobolectricTestRunner.class)
@Config(shadows = ChatGatewayTest.NoWatch.class)
public class ChatGatewayTest {
    /** There is no directory for the sockets that could be watched here. */
    @Implements(FileObserver.class)
    public static class NoWatch {
        @Implementation protected void startWatching() { }
        @Implementation protected void stopWatching() { }
    }

    private static final String OWNER = "test";
    private final BlockingQueue<Stream> streams = new LinkedBlockingQueue<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile String token = "thw_secret";
    private ServerSocket server;

    /** The gateway's end of a stream. */
    private final class Stream {
        final String request;
        final Socket socket;
        final DataInputStream in;
        final Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);

        Stream(String request, Socket socket, DataInputStream in) {
            this.request = request;
            this.socket = socket;
            this.in = in;
        }

        void tell(String json) throws IOException {
            deflater.setInput(json.replace('\'', '"').getBytes(StandardCharsets.UTF_8));
            byte[] buffer = new byte[65536];
            int n = deflater.deflate(buffer, 0, buffer.length, Deflater.SYNC_FLUSH);
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            frame.write(0x82);
            frame.write(126);
            frame.write(n >> 8);
            frame.write(n);
            frame.write(buffer, 0, n);
            socket.getOutputStream().write(frame.toByteArray());
        }

        /** The next text message of the app. */
        JSONObject heard() throws Exception {
            while (true) {
                int opcode = in.readUnsignedByte() & 0xF;
                int length = in.readUnsignedByte() & 0x7F;
                if (length == 126) length = in.readUnsignedShort();
                byte[] mask = new byte[4];
                in.readFully(mask);
                byte[] payload = new byte[length];
                in.readFully(payload);
                for (int i = 0; i < length; i++) payload[i] ^= mask[i & 3];
                if (opcode == 1) return new JSONObject(new String(payload, StandardCharsets.UTF_8));
            }
        }
    }

    private static String line(DataInputStream in) throws IOException {
        StringBuilder line = new StringBuilder();
        int b;
        while ((b = in.read()) >= 0 && b != '\n') if (b != '\r') line.append((char) b);
        return line.toString();
    }

    private void serve(Socket socket) {
        try {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            String request = line(in);
            String header;
            String sent = "";
            int length = 0;
            while (!(header = line(in)).isEmpty()) {
                String lower = header.toLowerCase();
                if (lower.startsWith("authorization:")) sent = header.substring(14).trim();
                if (lower.startsWith("content-length:")) length = Integer.parseInt(header.substring(15).trim());
            }
            byte[] body = new byte[length];
            in.readFully(body);
            requests.add(request.replace(" HTTP/1.1", "") + (length > 2 ? " " + new String(body, StandardCharsets.UTF_8) : ""));
            boolean known = sent.equals("Bearer " + token);
            String answer = "{}";
            String status = "200 OK";
            if (request.contains("/app/v1/pair")) {
                boolean right = new String(body, StandardCharsets.UTF_8).contains("\"right\"");
                status = right ? "200 OK" : "403 Forbidden";
                answer = right ? "{\"id\":\"1\",\"name\":\"x\",\"token\":\"" + token + "\"}" : "{\"message\":\"Too old\"}";
            } else if (!known) {
                status = "401 Unauthorized";
            } else if (request.contains("/app/v1/stream")) {
                socket.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\n\r\n".getBytes(StandardCharsets.UTF_8));
                streams.add(new Stream(request, socket, in));
                return;
            } else if (request.contains("/app/v1/moves/plan")) {
                answer = "{\"title\":\"Fix it\",\"busy\":\"working\",\"bytes\":5,\"notes\":[{\"code\":\"tasks\",\"text\":\"Stops\"}]}";
            } else if (request.contains("/app/v1/moves ")) {
                boolean agreed = new String(body, StandardCharsets.UTF_8).contains("\"accepted\":[\"tasks\"]");
                status = agreed ? "200 OK" : "409 Conflict";
                answer = agreed ? "{\"id\":7,\"from\":\"\",\"to\":\"far\",\"session\":\"claude:a\",\"phase\":\"waiting\"}"
                    : "{\"code\":\"not_movable\",\"message\":\"Stops\"}";
            } else if (request.startsWith("GET /app/v1 ")) {
                answer = "{\"version\":1,\"hosts\":[\"far\"],\"looks\":{\"desk\":{\"color\":\"#ff00af\",\"icon\":\"laptop\"}}}";
            } else if (request.contains("/agents")) {
                answer = "{\"agents\":[{\"id\":\"claude\",\"kind\":\"claude\",\"command\":\"claude\"}]}";
            }
            socket.getOutputStream().write(("HTTP/1.1 " + status + "\r\nContent-Type: application/json\r\nConnection: close\r\n"
                + "Content-Length: " + answer.length() + "\r\n\r\n" + answer).getBytes(StandardCharsets.UTF_8));
            socket.close();
        } catch (IOException ignored) {
            // The test ended
        }
    }

    @Before
    public void setUp() throws Exception {
        server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        Thread acceptor = new Thread(() -> {
            try {
                while (true) {
                    Socket socket = server.accept();
                    Thread one = new Thread(() -> serve(socket));
                    one.setDaemon(true);
                    one.start();
                }
            } catch (IOException ignored) {
                // closed by tearDown
            }
        });
        acceptor.setDaemon(true);
        acceptor.start();
        ChatGateway.get().init(RuntimeEnvironment.getApplication());
    }

    @After
    public void tearDown() throws Exception {
        ChatSessionHub.get().stop(OWNER);
        ChatSessionHub.get().stop(ChatSessionHub.ON_SCREEN);
        ChatGateway.get().unpair();
        server.close();
    }

    private static void until(BooleanSupplier done) throws Exception {
        for (int i = 0; i < 500 && !done.getAsBoolean(); i++) {
            shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(10);
        }
        assertTrue(done.getAsBoolean());
    }

    private Stream stream() throws Exception {
        until(() -> !streams.isEmpty());
        return streams.take();
    }

    /** What {@code ask} was answered. */
    private static final class Heard<T> implements ChatClient.Callback<T> {
        T result;
        String refused;

        @Override public void onSuccess(T value) { result = value; }
        @Override public void onError(@NonNull String message) { refused = message; }
    }

    private static final String TWO_HOSTS = "{'type':'news','at':'1','moves':[],'hosts':["
        + "{'host':'','label':'desk','link':'live','full':true,'sessions':[{'paneId':'%1','new':true,'set':{'id':'claude:a','agent':'claude'}}]},"
        + "{'host':'far','label':'far','link':'live','full':true,'sessions':[]}]}";

    @Test
    public void movesAConversationAndHearsHowItGoes() throws Exception {
        ChatGateway gateway = ChatGateway.get();
        assertEquals("paired", pair("right"));
        ChatSessionHub.get().start(ChatSessionHub.ON_SCREEN, "", null);
        Stream stream = stream();
        stream.tell(TWO_HOSTS);
        until(() -> gateway.canMove("desk", "gateway://"));
        List<ChatMove.Place> places = gateway.places("desk", "gateway://");
        assertEquals(1, places.size());
        assertEquals("far", places.get(0).name);
        assertTrue(places.get(0).connected);

        ChatMove.Subject subject = new ChatMove.Subject(ChatMove.Subject.Kind.OPEN, "desk", "gateway://", "claude:a", "Fix it");
        Heard<ChatMove.Plan> plan = new Heard<>();
        gateway.planMove(subject, "far", true, plan);
        until(() -> plan.result != null);
        assertTrue(plan.result.busy);
        assertTrue(requests.stream().anyMatch(r -> r.contains("/moves/plan") && r.contains("\"leave\":true")));
        assertEquals("[\"tasks\"]", plan.result.codes().toString());
        Heard<ChatMove> refused = new Heard<>();
        gateway.startMove(subject, "far", new org.json.JSONArray(), false, false, refused);
        until(() -> refused.refused != null);
        assertEquals("Stops", refused.refused);
        Heard<ChatMove> begun = new Heard<>();
        gateway.startMove(subject, "far", plan.result.codes(), false, true, begun);
        until(() -> begun.result != null);
        assertEquals(7, gateway.moveOf("desk", null, "claude:a").id);
        assertTrue(requests.stream().anyMatch(r -> r.startsWith("POST /app/v1/moves {") && r.contains("\"leave\":true")));
        Heard<Void> cancelled = new Heard<>();
        gateway.cancelMove(begun.result, cancelled);
        until(() -> requests.stream().anyMatch(r -> r.startsWith("POST /app/v1/moves/7/cancel")));

        String move = "{'type':'news','at':'2','hosts':[],'moves':[{'id':7,'from':'','to':'far','session':'claude:a','phase':'%s'}]}";
        stream.tell(String.format(move, "failed','message':'Why.','said':['bye'],'x':'"));
        until(() -> gateway.moveOf("desk", null, "claude:a").hasFailed());
        assertEquals("Why.", gateway.moveOf("desk", null, "claude:a").message);
        gateway.dismissMove(gateway.move(7));
        assertNull(gateway.moveOf("desk", null, "claude:a"));
        until(() -> requests.stream().anyMatch(r -> r.startsWith("POST /app/v1/moves/7/dismiss")));
        stream.tell(String.format(move, "done','arrived':'claude:b','x':'"));
        until(() -> gateway.gone("desk", "gateway://", "claude:a") != null);
        assertNull(gateway.moveOf("desk", null, "claude:a"));
    }

    @Test
    public void learnsTheIconsOfTheHostsOnce() throws Exception {
        com.termux.app.HostLooks.tell(new JSONObject());
        int before = com.termux.app.HostLooks.version();
        assertEquals("paired", pair("right"));
        ChatSessionHub.get().start(ChatSessionHub.ON_SCREEN, "", null);
        Stream stream = stream();
        until(() -> com.termux.app.HostLooks.version() != before);
        // The next connection does not ask again
        stream.socket.close();
        until(() -> {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200));
            return !streams.isEmpty();
        });
        assertEquals(1, requests.stream().filter(r -> r.equals("GET /app/v1")).count());
    }

    @Test
    public void aGatewayThatLetsNoAppMoveAnythingOffersNothing() throws Exception {
        assertEquals("paired", pair("right"));
        ChatSessionHub.get().start(ChatSessionHub.ON_SCREEN, "", null);
        stream().tell(TWO_HOSTS.replace("'moves':[],", ""));
        until(() -> ChatSessionHub.get().isLive("gateway://"));
        assertFalse(ChatGateway.get().canMove("desk", "gateway://"));
        assertNull(ChatMoveSheet.choice(RuntimeEnvironment.getApplication(), 0,
            new ChatMove.Subject(ChatMove.Subject.Kind.OPEN, "desk", "gateway://", "claude:a", "Fix it")));
    }

    private String pair(String code) throws Exception {
        String[] result = new String[1];
        ChatGateway.get().pair("http://127.0.0.1:" + server.getLocalPort(), code, new ChatClient.Callback<Void>() {
            @Override public void onSuccess(Void nothing) { result[0] = "paired"; }
            @Override public void onError(@NonNull String message) { result[0] = message; }
        });
        until(() -> result[0] != null);
        return result[0];
    }

    private static ChatModels.Session session(String endpoint) {
        List<ChatModels.Session> live = ChatSessionHub.get().liveSessions(endpoint);
        return live == null || live.isEmpty() ? null : live.get(0);
    }

    @Test
    public void pairsShowsAllHostsAndGoesOnWhereItWas() throws Exception {
        assertEquals("Too old", pair("wrong"));
        assertNull(ChatGateway.get().address());
        assertEquals("paired", pair("right"));
        // The next start of the app
        ChatGateway.get().init(RuntimeEnvironment.getApplication());
        assertEquals("127.0.0.1:" + server.getLocalPort(), ChatGateway.get().address());

        ChatSessionHub.get().start(OWNER, "", null);
        Stream stream = stream();
        assertTrue(stream.request, stream.request.contains("pace=60&ping=600"));
        assertFalse(stream.request, stream.request.contains("since") || stream.request.contains(token));
        stream.tell(ChatGatewayWorldTest.FULL);
        until(() -> session("gateway://far") != null);
        assertEquals("One", session("gateway://").title);
        assertEquals(2, ChatSessionHub.get().endpoints().size());
        assertEquals(3, ChatSessionHub.get().allLiveSessions(true).size());
        assertEquals(Integer.valueOf(40), Integer.valueOf(
            (int) Math.round(ChatSessionHub.get().usage("gateway://").get("claude").weeklyPercent.doubleValue())));
        assertTrue(ChatClient.discoverEndpoints("").contains("gateway://far"));

        // Somebody looks: news come at once again
        ChatSessionHub.get().start(ChatSessionHub.ON_SCREEN, "", null);
        JSONObject rhythm = stream.heard();
        assertEquals("rhythm 1 45", rhythm.getString("type") + " " + rhythm.getInt("pace") + " " + rhythm.getInt("ping"));
        stream.tell("{'type':'news','at':'e.6','hosts':[{'host':'far','sessions':[{'paneId':'%1','set':{'state':'waiting'}}]}]}");
        until(() -> "waiting".equals(session("gateway://far").state));

        // A short interruption hides nothing and costs only what is new
        stream.socket.close();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1200));
        until(() -> {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100));
            return !streams.isEmpty();
        });
        assertEquals("waiting", session("gateway://far").state);
        stream = streams.take();
        assertTrue(stream.request, stream.request.contains("since=e.6"));

        // The page ends it
        token = "thw_other";
        stream.socket.close();
        until(() -> {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200));
            return ChatGateway.get().address() == null;
        });
        assertTrue(ChatGateway.get().status(), ChatGateway.get().status().contains("was ended there"));
        assertTrue(ChatSessionHub.get().endpoints().isEmpty());
    }

    @Test
    public void requestsAndConversationsGoToTheirHost() throws Exception {
        pair("right");
        ChatSessionHub.get().start(ChatSessionHub.ON_SCREEN, "", null);
        Stream stream = stream();
        stream.tell(ChatGatewayWorldTest.FULL);
        until(() -> session("gateway://far") != null);

        ChatClient client = new ChatClient("gateway://far", "a token for the daemons");
        int[] agents = {0};
        client.listAgents(new ChatClient.Callback<List<ChatClient.HostAgent>>() {
            @Override public void onSuccess(List<ChatClient.HostAgent> result) { agents[0] = result.size(); }
            @Override public void onError(@NonNull String message) { throw new AssertionError(message); }
        });
        until(() -> agents[0] == 1);
        assertTrue(requests.toString(), requests.contains("GET /h/far/v1/agents"));

        List<String> got = new CopyOnWriteArrayList<>();
        ChatClient.PanelSocket panel = client.openPanelStream("%7", new ChatClient.PanelListener() {
            @Override public void onMessage(@NonNull String json) { got.add(json); }
            @Override public void onClosed(@NonNull String reason) { got.add("closed: " + reason); }
        });
        JSONObject open = stream.heard();
        assertEquals("/h/far/v1/panels/%257/stream", open.getString("path"));
        int ch = open.getInt("ch");
        stream.tell("{'ch':" + ch + ",'data':{'lines':['a']}}");
        until(() -> got.size() == 1);
        assertEquals("{\"lines\":[\"a\"]}", got.get(0));
        panel.close();
        assertEquals("close", stream.heard().getString("type"));

        ChatClient.PanelSocket other = client.openPanelStream("%8", new ChatClient.PanelListener() {
            @Override public void onMessage(@NonNull String json) { got.add(json); }
            @Override public void onClosed(@NonNull String reason) { got.add("closed: " + reason); }
        });
        ch = stream.heard().getInt("ch");
        stream.tell("{'ch':" + ch + ",'closed':'The panel is gone'}");
        until(() -> got.contains("closed: The panel is gone"));
        other.close();

        // What SSH reaches is not told twice; after a moment without SSH it is wanted again
        ChatGateway.get().setReached(java.util.Collections.singleton("desk"));
        assertEquals("[\"\"]", stream.heard().getJSONArray("hosts").toString());
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(ChatSessionHub.get().liveSessions("gateway://"));
        ChatGateway.get().setReached(java.util.Collections.emptySet());
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ChatGateway.sshGraceMs - 500));
        assertNull(ChatSessionHub.get().liveSessions("gateway://"));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600));
        assertEquals("[]", stream.heard().getJSONArray("hosts").toString());

        // SSH reaches them all: only what is still open keeps the connection
        ChatClient.PanelSocket last = client.openPanelStream("%9", new ChatClient.PanelListener() {
            @Override public void onMessage(@NonNull String json) { got.add(json); }
            @Override public void onClosed(@NonNull String reason) { got.add("closed: " + reason); }
        });
        ch = stream.heard().getInt("ch");
        ChatGateway.get().setReached(new java.util.HashSet<>(java.util.Arrays.asList("desk", "far", "asleep")));
        assertEquals(3, stream.heard().getJSONArray("hosts").length());
        stream.tell("{'ch':" + ch + ",'data':{'lines':['b']}}");
        until(() -> got.contains("{\"lines\":[\"b\"]}"));
        last.close();
        assertEquals("close", stream.heard().getString("type"));
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(ChatGateway.get().status(), ChatGateway.get().status().startsWith("Not needed"));

        // Disconnecting ends the token as well
        ChatGateway.get().unpair();
        until(() -> requests.contains("POST /app/v1/unpair"));
        assertTrue(ChatSessionHub.get().endpoints().isEmpty());
    }
}
