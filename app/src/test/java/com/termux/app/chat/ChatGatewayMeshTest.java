package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.BooleanSupplier;
import java.util.zip.Deflater;

/**
 * Two gateways behind one address (docs/web.md of tmux-harness, "Two gateways"): "desk", whose host has no name, and
 * "build". A balancer sends everybody to the one that is there.
 */
@RunWith(RobolectricTestRunner.class)
@Config(shadows = ChatGatewayTest.NoWatch.class)
public class ChatGatewayMeshTest {
    private static final String NOT_KNOWN_YET = "503 {\"code\":\"not_known_yet\",\"message\":\"Cannot tell yet\"}";
    private static final String NOBODY = "502 <html>Bad Gateway</html>";

    @Rule public final TemporaryFolder folder = new TemporaryFolder();
    private final BlockingQueue<Stream> streams = new LinkedBlockingQueue<>();
    /** As the gateway that got it, method, path and body. */
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> outcomes = new CopyOnWriteArrayList<>();
    private ServerSocket server;
    /** Who answers, and what instead of an answer. */
    private volatile String serving = "desk";
    @Nullable private volatile String refusal;
    /** The host without a name cannot be reached. */
    private volatile boolean deskIsOff;
    @Nullable private ChatOutbox outbox;
    private final long sshGraceMs = ChatGateway.sshGraceMs;

    private static final class Stream {
        final String gateway;
        final String request;
        final Socket socket;
        final DataInputStream in;
        final Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);

        Stream(String gateway, String request, Socket socket, DataInputStream in) {
            this.gateway = gateway;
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

        /** The next text message of the app of this type. */
        JSONObject heard(String type) throws Exception {
            while (true) {
                // The app writes from its main thread
                until(() -> {
                    try {
                        return in.available() > 0;
                    } catch (IOException e) {
                        throw new AssertionError(e);
                    }
                });
                int opcode = in.readUnsignedByte() & 0xF;
                int length = in.readUnsignedByte() & 0x7F;
                if (length == 126) length = in.readUnsignedShort();
                byte[] mask = new byte[4];
                in.readFully(mask);
                byte[] payload = new byte[length];
                in.readFully(payload);
                for (int i = 0; i < length; i++) payload[i] ^= mask[i & 3];
                if (opcode != 1) continue;
                JSONObject message = new JSONObject(new String(payload, StandardCharsets.UTF_8));
                if (type.equals(message.optString("type"))) return message;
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
            int length = 0;
            while (!(header = line(in)).isEmpty()) {
                if (header.toLowerCase().startsWith("content-length:")) length = Integer.parseInt(header.substring(15).trim());
            }
            byte[] body = new byte[length];
            in.readFully(body);
            String gateway = serving;
            String refused = refusal;
            requests.add(gateway + " " + request.replace(" HTTP/1.1", "") + " " + new String(body, StandardCharsets.UTF_8));
            String answer;
            if (request.contains("/app/v1/pair")) {
                answer = "200 {\"id\":\"1\",\"name\":\"x\",\"token\":\"thw_secret\"}";
            } else if (refused != null) {
                answer = refused;
            } else if (request.contains("/app/v1/stream")) {
                socket.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\n\r\n".getBytes(StandardCharsets.UTF_8));
                streams.add(new Stream(gateway, request, socket, in));
                return;
            } else if (request.contains(" /v1/") && deskIsOff) {
                answer = "502 {\"code\":\"host_unreachable\",\"message\":\"desk does not answer\"}";
            } else if (request.contains("/v1/operations/")) {
                answer = "404 {\"code\":\"operation_unknown\"}";
            } else {
                answer = "200 {\"delivered\":true}";
            }
            String text = answer.substring(4);
            socket.getOutputStream().write(("HTTP/1.1 " + answer.substring(0, 3) + " X\r\nContent-Type: application/json\r\n"
                + "Connection: close\r\nContent-Length: " + text.length() + "\r\n\r\n" + text).getBytes(StandardCharsets.UTF_8));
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
        boolean[] paired = new boolean[1];
        ChatGateway.get().pair("http://127.0.0.1:" + server.getLocalPort(), "code", new ChatClient.Callback<Void>() {
            @Override public void onSuccess(Void nothing) { paired[0] = true; }
            @Override public void onError(@NonNull String message) { throw new AssertionError(message); }
        });
        until(() -> paired[0]);
        ChatSessionHub.get().start(ChatSessionHub.ON_SCREEN, "", null);
    }

    @After
    public void tearDown() throws Exception {
        if (outbox != null) ChatSessionHub.get().removeListener(pump);
        ChatGateway.sshGraceMs = sshGraceMs;
        ChatSessionHub.get().stop(ChatSessionHub.ON_SCREEN);
        ChatSessionHub.get().stop("outbox");
        ChatGateway.get().unpair();
        server.close();
    }

    /** Time goes on by itself, ten times as fast. */
    private static void until(BooleanSupplier done) throws Exception {
        for (int i = 0; i < 500 && !done.getAsBoolean(); i++) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100));
            Thread.sleep(10);
        }
        assertTrue(done.getAsBoolean());
    }

    /** How long that takes on the app's clock, in ms. */
    private static long after(BooleanSupplier done) throws Exception {
        long since = android.os.SystemClock.uptimeMillis();
        until(done);
        return android.os.SystemClock.uptimeMillis() - since;
    }

    private Stream stream(String gateway) throws Exception {
        until(() -> !streams.isEmpty());
        Stream stream = streams.take();
        assertEquals(gateway, stream.gateway);
        return stream;
    }

    /** The other gateway serves the address from now on, and the connection to this one breaks. */
    private void changeTo(String gateway, Stream old) throws IOException {
        serving = gateway;
        old.socket.close();
    }

    private static String host(String name, String label, String link, String... ids) {
        StringBuilder sessions = new StringBuilder();
        for (int i = 0; i < ids.length; i++) {
            sessions.append(i > 0 ? "," : "").append("{'paneId':'%").append(i + 1).append("','new':true,'set':{'id':'")
                .append(ids[i]).append("','agent':'claude','windowId':'@").append(i + 1).append("','state':'done'}}");
        }
        return "{'host':'" + name + "','label':'" + label + "','link':'" + link + "'"
            + (link.equals("lost") ? ",'problem':'No route'" : "") + ",'full':true,'sessions':[" + sessions + "]}";
    }

    private static String news(String at, String moves, String... hosts) {
        return "{'type':'news','at':'" + at + "','moves':[" + moves + "],'hosts':[" + String.join(",", hosts) + "]}";
    }

    private static final String DESK = host("", "desk", "live", "claude:a", "claude:b");
    private static final String DESK_LOST = host("", "desk", "lost");
    private static final String BUILD = host("build", "build", "live", "claude:c");

    private static List<String> ids(String endpoint) {
        List<ChatModels.Session> live = ChatSessionHub.get().liveSessions(endpoint);
        if (live == null) return null;
        List<String> ids = new ArrayList<>();
        for (ChatModels.Session s : live) ids.add(s.id);
        return ids;
    }

    private static boolean isLive(String host) {
        return ChatSessionHub.get().isLive("gateway://" + host);
    }

    private final ChatSessionHub.Listener pump = new ChatSessionHub.Listener() {
        @Override
        public void onSessionsChanged() {
            // As the outbox of the app hears of it
            outbox.moveSession("none", "nothing");
        }
    };

    private ChatOutbox outbox() {
        outbox = new ChatOutbox(new ChatOutboxStore(new File(folder.getRoot(), "outbox")), new ChatOutbox.HubHosts(),
            System::currentTimeMillis);
        outbox.addListener(new ChatOutbox.Listener() {
            @Override
            public void onPromptChanged(@NonNull ChatOutbox.Prompt p) {
                outcomes.add(p.state + " " + p.text + (p.reason.isEmpty() ? "" : ": " + p.reason));
            }

            @Override
            public void onPromptSent(@NonNull ChatOutbox.Prompt p) {
                outcomes.add("sent " + p.text);
            }
        });
        ChatSessionHub.get().addListener(pump);
        return outbox;
    }

    private void write(String host, String label, String session, String text) {
        ChatOutbox o = outbox;
        o.setWaiting(o.add(null, "gateway://" + host, label, session, text, text, Collections.emptyList(), false, null, this));
    }

    /** The gateways and paths a prompt with this text was sent to. */
    private List<String> sent(String text) {
        List<String> sent = new ArrayList<>();
        for (String r : requests) if (r.contains(" POST ") && r.contains(text)) sent.add(r.replaceAll(" \\{.*", ""));
        return sent;
    }

    @Test
    public void anOpenConversationGoesOnAtTheOtherGateway() throws Exception {
        Stream desk = stream("desk");
        desk.tell(news("d.7", "", DESK, BUILD));
        until(() -> isLive("build"));
        ChatClient client = new ChatClient("gateway://build", null);
        List<String> got = new CopyOnWriteArrayList<>();
        // As the Chat View does it: on after the last item, a moment later
        long[] offset = {5};
        ChatClient.StreamListener[] listener = new ChatClient.StreamListener[1];
        listener[0] = new ChatClient.StreamListener() {
            @Override public void onOpen() { }
            @Override public void onReady(long at) { got.add("ready " + at); }
            @Override public void onItem(@NonNull ChatModels.Item item, long at) {
                offset[0] = at;
                got.add(item.id);
            }
            @Override public void onState(@Nullable String state, @Nullable String prompt, @Nullable String modal,
                                          @Nullable String paneError, @Nullable ChatModels.ApprovalDialog dialog,
                                          boolean queued, boolean canBackground) { }
            @Override public void onDisconnected(@NonNull String reason) {
                new android.os.Handler(Looper.getMainLooper()).postDelayed(
                    () -> client.connectSessionSocket("claude:c", offset[0], listener[0]), 500);
            }
        };
        client.connectSessionSocket("claude:c", offset[0], listener[0]);
        JSONObject open = desk.heard("open");
        assertTrue(open.getString("path"), open.getString("path").startsWith("/h/build/v1/sessions/claude%3Ac/ws?"));
        String item = "{'ch':%d,'data':{'type':'item','byteOffset':%d,'item':{'id':'%s','kind':'assistant','text':'x'}}}";
        desk.tell(String.format(item, open.getInt("ch"), 9, "one"));
        until(() -> got.contains("one"));

        changeTo("build", desk);
        Stream build = stream("build");
        // It says where it was; the other one does not know that and tells everything
        assertTrue(build.request, build.request.contains("since=d.7"));
        open = build.heard("open");
        assertTrue(open.getString("path"), open.getString("path").endsWith("offset=9"));
        build.tell(news("b.1", "", DESK_LOST, BUILD));
        build.tell(String.format(item, open.getInt("ch"), 12, "two"));
        until(() -> got.contains("two"));
        assertEquals(Arrays.asList("one", "two"), got);
        assertEquals(Collections.singletonList("claude:c"), ids("gateway://build"));
        client.shutdown();
    }

    @Test
    public void aHostThatOnlyOneOfThemReachesGoesAndComesBackOnce() throws Exception {
        Stream desk = stream("desk");
        desk.tell(news("d.7", "", DESK, BUILD));
        until(() -> isLive("") && isLive("build"));

        changeTo("build", desk);
        Stream build = stream("build");
        // Nothing is hidden until it is known that the host is gone
        assertEquals(Arrays.asList("claude:a", "claude:b"), ids("gateway://"));
        build.tell(news("b.1", "", DESK_LOST, BUILD));
        until(() -> !isLive(""));
        assertEquals(1, ChatSessionHub.get().liveSessions().size());
        assertTrue(ChatGateway.get().status(), ChatGateway.get().status().contains("desk: No route"));
        assertEquals(1, ChatSessionHub.get().endpoints().size());

        // The host is back while this gateway goes on, with one conversation less
        build.tell(news("b.2", "", host("", "desk", "live", "claude:b")));
        until(() -> isLive(""));
        assertEquals(Collections.singletonList("claude:b"), ids("gateway://"));
        assertEquals("desk", ChatSessionHub.get().liveSessions("gateway://").get(0).host);

        changeTo("desk", build);
        desk = stream("desk");
        assertTrue(desk.request, desk.request.contains("since=b.2"));
        desk.tell(news("e.1", "", DESK, BUILD));
        until(() -> ids("gateway://").size() == 2);
        assertEquals(3, ChatSessionHub.get().liveSessions().size());
    }

    @Test
    public void neitherAGapNorAGatewayThatDoesNotKnowItYetEndsThePairing() throws Exception {
        Stream desk = stream("desk");
        desk.tell(news("d.7", "", DESK, BUILD));
        until(() -> isLive("build"));

        int before = requests.size();
        refusal = NOBODY;
        changeTo("build", desk);
        until(() -> requests.size() >= before + 2);
        refusal = NOT_KNOWN_YET;
        until(() -> requests.size() >= before + 4);
        assertNotNull(ChatGateway.get().address());
        assertFalse(ChatGateway.get().status(), ChatGateway.get().status().contains("HTTP"));
        refusal = null;
        assertTrue(after(() -> !streams.isEmpty()) < 20_000);
        Stream build = stream("build");
        build.tell(news("b.1", "", DESK_LOST, BUILD));
        until(() -> isLive("build") && ChatGateway.get().status().startsWith("Connected"));

        // The next change starts with short waits again
        changeTo("desk", build);
        assertTrue(after(() -> !streams.isEmpty()) < 3000);
        stream("desk");
    }

    @Test
    public void aPromptWaitsForItsHostAndGoesOutOnce() throws Exception {
        Stream desk = stream("desk");
        desk.tell(news("d.7", "", DESK, BUILD));
        until(() -> isLive(""));
        outbox();
        deskIsOff = true;
        changeTo("build", desk);
        write("", "desk", "claude:a", "for the desk");
        Stream build = stream("build");
        build.tell(news("b.1", "", DESK_LOST, BUILD));
        until(() -> !isLive(""));
        write("build", "build", "claude:c", "for the build");
        until(() -> outcomes.contains("sent for the build"));
        int tries = sent("for the desk").size();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(40));
        assertEquals("nobody is asked while the host is away", tries, sent("for the desk").size());

        deskIsOff = false;
        changeTo("desk", build);
        stream("desk").tell(news("e.1", "", DESK, BUILD));
        until(() -> outcomes.contains("sent for the desk"));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(40));
        assertEquals(tries + 1, sent("for the desk").size());
        assertEquals(1, Collections.frequency(outcomes, "sent for the desk"));
        assertEquals(Collections.singletonList("build POST /h/build/v1/sessions/claude%3Ac/send"), sent("for the build"));
        assertFalse(outcomes.toString(), outcomes.toString().contains("FAILED"));
    }

    @Test
    public void aPromptIsNotRefusedByAGatewayThatDoesNotKnowTheAppYet() throws Exception {
        Stream desk = stream("desk");
        desk.tell(news("d.7", "", DESK, BUILD));
        until(() -> isLive("build"));
        outbox();
        refusal = NOT_KNOWN_YET;
        write("build", "build", "claude:c", "patience");
        until(() -> !sent("patience").isEmpty() && !outcomes.isEmpty());
        assertEquals("WAITING patience", outcomes.get(0));
        refusal = null;
        until(() -> outcomes.contains("sent patience"));
        assertFalse(outcomes.toString(), outcomes.toString().contains("FAILED"));
    }

    private static final String MOVE = "{'id':%d,'from':'','to':'build','session':'claude:a','title':'Fix it','phase':'%s'%s}";

    @Test
    public void aMoveIsStillKnownAtTheOtherGatewayAndTakesThePromptsAlong() throws Exception {
        long id = 9_007_199_254_740_990L;
        Stream desk = stream("desk");
        desk.tell(news("d.7", String.format(MOVE, id, "copying", ",'copied':{'bytes':5,'total':10}"), DESK, BUILD));
        until(() -> ChatGateway.get().moveOf("desk", null, "claude:a") != null);

        changeTo("build", desk);
        Stream build = stream("build");
        build.tell(news("b.1", String.format(MOVE, id, "copying", ",'copied':{'bytes':7,'total':10}"), DESK, BUILD));
        until(() -> isLive("build"));
        ChatMove move = ChatGateway.get().moveOf("desk", "gateway://", "claude:a");
        assertEquals(id, move.id);
        assertTrue(ChatGateway.get().canMove("desk", "gateway://"));
        String[] refused = new String[1];
        refusal = "409 {\"code\":\"not_movable\",\"message\":\"desk runs it and is away\"}";
        ChatGateway.get().cancelMove(move, new ChatClient.Callback<Void>() {
            @Override public void onSuccess(Void nothing) { }
            @Override public void onError(@NonNull String message) { refused[0] = message; }
        });
        until(() -> refused[0] != null);
        assertEquals("desk runs it and is away", refused[0]);
        assertTrue(requests.stream().anyMatch(r -> r.startsWith("build POST /app/v1/moves/" + id + "/cancel")));
        refusal = null;

        // Nobody here saw it leave: only the gateway says where it went
        outbox();
        build.tell(news("b.2", String.format(MOVE, id, "done", ",'arrived':'claude:a2'"),
            host("", "desk", "live", "claude:b"), host("build", "build", "live", "claude:c", "claude:a2")));
        until(() -> ids("gateway://").size() == 1);
        write("", "desk", "claude:a", "go on there");
        until(() -> outcomes.contains("sent go on there"));
        assertEquals(Collections.singletonList("build POST /h/build/v1/sessions/claude%3Aa2/send"), sent("go on there"));
    }

    @Test
    public void whatSshReachesStaysLeftOutAtTheOtherGateway() throws Exception {
        Stream desk = stream("desk");
        desk.tell(news("d.7", "", DESK, BUILD));
        until(() -> isLive(""));
        // There is no real SSH connection here, which the list of the hosts would tell of after a while
        ChatGateway.sshGraceMs = 3_600_000;
        ChatGateway.get().setReached(Collections.singleton("desk"));
        assertEquals("[\"\"]", desk.heard("skip").getJSONArray("hosts").toString());
        until(() -> !isLive(""));

        changeTo("build", desk);
        Stream build = stream("build");
        // It is asked for without the host that has no name
        assertTrue(build.request, build.request.matches(".*&skip=( .*)?"));
        // And would be left out here as well
        build.tell(news("b.1", "", DESK, BUILD));
        until(() -> ChatGateway.get().status().startsWith("Connected"));
        assertNull(ids("gateway://"));
        assertTrue(ChatGateway.get().status(), ChatGateway.get().status().contains("desk: over SSH"));
        assertEquals(1, ChatSessionHub.get().liveSessions().size());
    }
}
