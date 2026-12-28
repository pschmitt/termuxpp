package com.termux.app.chat;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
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

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Prompts that outlive the app's process and the conversation they were written in, against a stand-in daemon. */
@RunWith(RobolectricTestRunner.class)
public class ChatOutboxTest {
    private static final long MINUTE = 60_000L;
    private static final String SENT = "200 {\"delivered\":true}";
    private static final String UNKNOWN = "404 {\"code\":\"operation_unknown\"}";

    @Rule public final TemporaryFolder folder = new TemporaryFolder();
    private final Object view = new Object();
    private final List<String> heard = new ArrayList<>();
    private volatile String operation = UNKNOWN;
    private volatile String send = SENT;
    private long now = 1_000_000_000_000L;
    private boolean live = true;
    /** Where the host is reached instead, null while it is where it was. */
    @Nullable private String elsewhere;
    /** The conversation claude:a: the host it moves to, whether it left, and whether the app shows that host. */
    @Nullable private String moving;
    private boolean left;
    private boolean shown = true;
    @Nullable private String[] gone;
    private final List<String> used = new ArrayList<>();
    private boolean watched;
    private FakeDaemon daemon;
    private ChatClient client;
    private File root;
    private ChatOutbox outbox;
    /** Only the last one is alive: what the ones before still do in this JVM is not seen, and gets no connection. */
    private int processes;

    @Before
    public void setUp() throws Exception {
        root = new File(folder.getRoot(), "outbox");
        daemon = new FakeDaemon(request -> {
            if (request.startsWith("GET /v1/operations/")) return operation;
            if (request.contains("/upload")) return "200 {\"id\":\"f1\",\"path\":\"/u/f1\"}";
            return send;
        });
        client = new ChatClient(daemon.url(), null);
        outbox = open();
    }

    @After
    public void tearDown() throws Exception {
        daemon.close();
        client.shutdown();
    }

    /** An outbox as a new process has it. */
    private ChatOutbox open() {
        heard.clear();
        int process = ++processes;
        long[] stopped = new long[1];
        ChatOutbox opened = new ChatOutbox(new ChatOutboxStore(root), new ChatOutbox.Hosts() {
            @Nullable
            @Override
            public List<ChatModels.Session> sessions(@NonNull String endpoint) {
                if (!live || process != processes) return null;
                if (elsewhere != null && !endpoint.equals(elsewhere)) return null;
                try {
                    List<ChatModels.Session> list = new ArrayList<>();
                    if (endpoint.equals("two")) {
                        list.add(ChatModels.Session.fromJson(new JSONObject().put("id", "claude:a2").put("paneId", "%1")));
                        return list;
                    }
                    for (String id : new String[] {"claude:a", "claude:b", "claude:c"}) {
                        if (left && id.equals("claude:a")) continue;
                        JSONObject session = new JSONObject().put("id", id).put("paneId", "%1");
                        if (moving != null && id.equals("claude:a")) session.put("moving",
                            new JSONObject().put("to", moving).put("phase", "closing").put("arrived", "claude:a2"));
                        list.add(ChatModels.Session.fromJson(session));
                    }
                    return list;
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }

            @NonNull
            @Override
            public ChatClient client(@NonNull String endpoint) {
                used.add(endpoint);
                return client;
            }

            @NonNull
            @Override
            public String reach(@NonNull String endpoint, @NonNull String host) {
                return elsewhere != null && host.equals("desk") ? elsewhere : endpoint;
            }

            @Nullable
            @Override
            public String endpointOf(@NonNull String host) {
                return shown && host.equals("build") ? "two" : null;
            }

            @Nullable
            @Override
            public String[] gone(@NonNull String endpoint, @NonNull String host, @NonNull String sessionId) {
                return sessionId.equals("claude:a") ? gone : null;
            }

            @Override
            public void keepWatch(boolean on) {
                if (process == processes) watched = on;
            }
        }, () -> {
            if (process == processes) stopped[0] = now;
            return stopped[0];
        });
        opened.addListener(new ChatOutbox.Listener() {
            @Override
            public void onPromptChanged(@NonNull ChatOutbox.Prompt p) {
                if (process == processes) heard.add(p.state + " " + p.shown);
            }

            @Override
            public void onPromptSent(@NonNull ChatOutbox.Prompt p) {
                if (process == processes) heard.add("sent " + p.shown);
            }
        });
        return opened;
    }

    private ChatOutbox.Prompt write(String session, String text, ChatPromptFile... files) {
        return outbox.add(null, daemon.url(), "desk", session, text, text, java.util.Arrays.asList(files), false, null, view);
    }

    private int stored() {
        String[] names = root.list();
        return names == null ? 0 : names.length;
    }

    /** The old process is gone without a word; what it had on disk is read by a new one. */
    private void restart(int prompts) throws Exception {
        FakeDaemon.until(() -> stored() == prompts);
        settle();
        // Everything asked for so far is on disk
        CountDown disk = new CountDown();
        new ChatOutboxStore(root).load(x -> disk.done = true);
        FakeDaemon.until(() -> disk.done);
        outbox = open();
    }

    private static final class CountDown {
        boolean done;
    }

    private void settle() throws Exception {
        for (int i = 0; i < 20; i++) {
            shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(5);
        }
    }

    @Test
    public void aPromptThatNeverLeftGoesOutAfterARestart() throws Exception {
        live = false;
        byte[] bytes = {1, 2, 3};
        ChatOutbox.Prompt p = write("claude:a", "look", new ChatPromptFile(bytes, "text/plain", "a.txt", null));
        restart(1);
        assertTrue(daemon.requests.isEmpty());
        FakeDaemon.until(() -> heard.contains("WAITING look"));
        ChatOutbox.Prompt again = outbox.of(daemon.url(), null, "claude:a").get(0);
        assertEquals(p.id, again.id);
        boolean[] read = new boolean[1];
        outbox.withFiles(again, () -> read[0] = true);
        FakeDaemon.until(() -> read[0]);
        assertArrayEquals(bytes, again.files.get(0).bytes);
        assertEquals("a.txt", again.files.get(0).filename);

        live = true;
        outbox.setShown(view, null, null, null);
        FakeDaemon.until(() -> heard.contains("sent look"));
        assertEquals(1, daemon.asked("POST /v1/sessions/claude%3Aa/upload").size());
        String body = daemon.asked("POST /v1/sessions/claude%3Aa/send").get(0);
        JSONObject sent = new JSONObject(body.substring(body.indexOf('{')));
        assertEquals(p.id, sent.getString("operationId"));
        assertEquals("[\"f1\"]", sent.getJSONArray("images").toString());
        FakeDaemon.until(() -> stored() == 0);
    }

    /** The conversation is on screen, so that its prompts wait for the view, which sends none while it moves. */
    private ChatOutbox.Prompt writeWhileItMoves(String text) throws Exception {
        moving = "build";
        outbox.setShown(view, daemon.url(), "desk", "claude:a");
        ChatOutbox.Prompt p = write("claude:a", text);
        outbox.release(p);
        settle();
        assertTrue("it can still be called off", daemon.requests.isEmpty());
        assertEquals(1, outbox.of(daemon.url(), "desk", "claude:a").size());
        return p;
    }

    @Test
    public void aWaitingPromptFollowsItsConversationToTheOtherHostOnce() throws Exception {
        ChatOutbox.Prompt p = writeWhileItMoves("go on");
        left = true;
        outbox.setShown(view, null, null, null);
        FakeDaemon.until(() -> heard.contains("sent go on"));
        settle();
        List<String> sent = daemon.asked("POST /v1/sessions/");
        assertEquals(1, sent.size());
        assertTrue(sent.get(0), sent.get(0).startsWith("POST /v1/sessions/claude%3Aa2/send"));
        assertEquals(p.id, new JSONObject(sent.get(0).substring(sent.get(0).indexOf('{'))).getString("operationId"));
        assertTrue(used.contains("two"));
        FakeDaemon.until(() -> stored() == 0);
    }

    @Test
    public void whereItGoesIsKnownAfterARestartToo() throws Exception {
        writeWhileItMoves("later");
        left = true;
        restart(1);
        FakeDaemon.until(() -> heard.contains("sent later"));
        assertEquals(1, daemon.asked("POST /v1/sessions/claude%3Aa2/send").size());
    }

    @Test
    public void theGatewaySaysWhereItWentWhenNobodyWatched() throws Exception {
        left = true;
        ChatOutbox.Prompt p = write("claude:a", "missed it");
        outbox.release(p);
        settle();
        assertTrue(daemon.requests.isEmpty());
        gone = new String[] {"build", "claude:a2"};
        outbox.setShown(view, null, null, null);
        FakeDaemon.until(() -> heard.contains("sent missed it"));
        assertEquals(1, daemon.asked("POST /v1/sessions/claude%3Aa2/send").size());
    }

    @Test
    public void aPromptThatMayHaveBeenTypedIsAskedForWhereItWent() throws Exception {
        operation = "200 {\"state\":\"sent\",\"result\":{\"delivered\":true}}";
        moving = "build";
        ChatOutbox.Prompt p = write("claude:a", "typed");
        settle();
        outbox.dispatch(p, () -> { });
        settle();
        left = true;
        outbox.release(p);
        FakeDaemon.until(() -> heard.contains("sent typed"));
        assertEquals(Collections.singletonList("GET /v1/operations/" + p.id), daemon.requests);
        assertFalse(used.contains("two"));
    }

    @Test
    public void onAHostThatIsNotShownItStaysAsNotSent() throws Exception {
        shown = false;
        ChatOutbox.Prompt p = writeWhileItMoves("lost?");
        left = true;
        outbox.setShown(view, null, null, null);
        settle();
        assertEquals("the host may come back", ChatOutbox.State.WAITING, p.state);
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ChatOutbox.FOLLOW_MS + 10));
        FakeDaemon.until(() -> heard.contains("FAILED lost?"));
        assertTrue(p.reason, p.reason.contains("moved to build"));
        assertTrue(daemon.requests.isEmpty());
        assertEquals("it shows there once the app has that host", 1, outbox.of("two", "build", "claude:a2").size());
    }

    @Test
    public void aMoveThatIsCalledOffKeepsThePromptHere() throws Exception {
        writeWhileItMoves("stay");
        moving = null;
        outbox.setShown(view, null, null, null);
        FakeDaemon.until(() -> heard.contains("sent stay"));
        assertEquals(1, daemon.asked("POST /v1/sessions/claude%3Aa/send").size());
    }

    @Test
    public void aPromptThatWasTypedIsNotSentAgainAfterARestart() throws Exception {
        operation = "200 {\"state\":\"sent\",\"result\":{\"delivered\":true}}";
        ChatOutbox.Prompt p = write("claude:a", "once");
        boolean[] sent = new boolean[1];
        outbox.dispatch(p, () -> sent[0] = true);
        FakeDaemon.until(() -> sent[0]);
        restart(1);
        FakeDaemon.until(() -> heard.contains("sent once"));
        assertEquals(Collections.singletonList("GET /v1/operations/" + p.id), daemon.requests);
        FakeDaemon.until(() -> stored() == 0);
    }

    @Test
    public void thatItIsOnItsWayIsOnDiskBeforeItLeaves() throws Exception {
        ChatOutbox.Prompt p = write("claude:a", "x");
        String[] seen = new String[1];
        outbox.dispatch(p, () -> {
            try {
                seen[0] = new String(Files.readAllBytes(new File(new File(root, p.id), "prompt.json").toPath()),
                    StandardCharsets.UTF_8);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        FakeDaemon.until(() -> seen[0] != null);
        assertEquals("DISPATCHED", new JSONObject(seen[0]).getString("state"));
    }

    @Test
    public void onlyADaemonThatStillRemembersIsBelievedThatItNeverCame() throws Exception {
        ChatOutbox.Prompt p = write("claude:a", "early");
        outbox.dispatch(p, () -> { });
        now += 5 * MINUTE;
        restart(1);
        FakeDaemon.until(() -> heard.contains("sent early"));
        assertEquals(1, daemon.asked("POST").size());

        ChatOutbox.Prompt late = write("claude:a", "late");
        outbox.dispatch(late, () -> { });
        now += 55 * MINUTE;
        restart(1);
        FakeDaemon.until(() -> heard.contains("UNSURE late"));
        settle();
        assertEquals(1, daemon.asked("POST").size());
        assertEquals(ChatOutbox.State.UNSURE, outbox.of(daemon.url(), null, "claude:a").get(0).state);
    }

    @Test
    public void anOlderDaemonLeavesItToTheConversation() throws Exception {
        operation = "404 ";
        ChatOutbox.Prompt p = write("claude:a", "old");
        outbox.dispatch(p, () -> { });
        restart(1);
        FakeDaemon.until(() -> heard.contains("UNSURE old"));
        settle();
        assertTrue(daemon.asked("POST").isEmpty());
    }

    @Test
    public void aClockSetBackIsNotTrusted() throws Exception {
        ChatOutbox.Prompt p = write("claude:a", "clock");
        outbox.dispatch(p, () -> { });
        now -= 10 * MINUTE;
        restart(1);
        FakeDaemon.until(() -> heard.contains("UNSURE clock"));
        assertTrue(daemon.asked("POST").isEmpty());
    }

    @Test
    public void whatWaitedTooLongIsKeptButNotSent() throws Exception {
        write("claude:a", "stale");
        now += 11 * MINUTE;
        restart(1);
        FakeDaemon.until(() -> heard.contains("FAILED stale"));
        settle();
        assertTrue(daemon.requests.isEmpty());
        assertEquals(1, stored());
        now += ChatOutbox.KEEP_MS;
        restart(1);
        FakeDaemon.until(() -> stored() == 0);
    }

    @Test
    public void theViewSendsWhatItShowsAndTheOutboxTheRestInOrder() throws Exception {
        live = false;
        ChatOutbox.Prompt shown = write("claude:a", "shown");
        ChatOutbox.Prompt first = write("claude:b", "first");
        ChatOutbox.Prompt second = write("claude:b", "second");
        outbox.setShown(view, daemon.url(), "desk", "claude:a");
        outbox.setWaiting(shown);
        outbox.setWaiting(second);
        settle();
        assertTrue(watched);
        live = true;
        outbox.setWaiting(first);
        FakeDaemon.until(() -> heard.contains("sent second"));
        settle();
        assertEquals(java.util.Arrays.asList("sent first", "sent second"), heard);
        // The conversation is left: now it is the outbox's
        outbox.setShown(view, null, null, null);
        FakeDaemon.until(() -> heard.contains("sent shown"));
        settle();
        assertEquals(3, daemon.asked("POST").size());
        assertFalse(watched);
    }

    @Test
    public void aPromptSomebodyElseSendsIsLeftAlone() throws Exception {
        ChatOutbox.Prompt mine = write("claude:b", "mine");
        ChatOutbox.Prompt behind = write("claude:b", "behind");
        outbox.setWaiting(behind);
        settle();
        assertTrue(daemon.requests.isEmpty());
        assertTrue(outbox.isBehindAnother(behind));
        outbox.remove(mine);
        FakeDaemon.until(() -> heard.contains("sent behind"));
        assertEquals(1, daemon.asked("POST").size());
    }

    @Test
    public void aLostAnswerIsAskedForAndNotSentTwice() throws Exception {
        send = null;
        operation = "200 {\"state\":\"sent\",\"result\":{\"delivered\":true}}";
        ChatOutbox.Prompt p = write("claude:b", "lost");
        daemon.handler = request -> request.startsWith("GET") ? operation : null;
        outbox.setWaiting(p);
        FakeDaemon.until(() -> daemon.asked("POST").size() >= 1);
        FakeDaemon.until(() -> !heard.isEmpty());
        for (int i = 0; i < 3 && !heard.contains("sent lost"); i++) {
            shadowOf(Looper.getMainLooper()).idleFor(4, TimeUnit.SECONDS);
            settle();
        }
        assertTrue(heard.toString(), heard.contains("sent lost"));
        for (String r : daemon.asked("POST")) assertTrue(r.contains(p.id));
    }

    @Test
    public void aRefusalIsKeptWithItsReason() throws Exception {
        send = "409 The terminal is gone";
        outbox.setWaiting(write("claude:b", "no"));
        FakeDaemon.until(() -> heard.contains("FAILED no"));
        restart(1);
        FakeDaemon.until(() -> !outbox.of(daemon.url(), null, "claude:b").isEmpty());
        ChatOutbox.Prompt p = outbox.of(daemon.url(), null, "claude:b").get(0);
        assertEquals("The terminal is gone", p.reason);
        settle();
        assertEquals(1, daemon.asked("POST").size());
    }

    @Test
    public void itFollowsAConversationThatGetsAnotherId() throws Exception {
        live = false;
        outbox.setWaiting(write("claude:new", "follow"));
        outbox.moveSession("claude:new", "claude:c");
        restart(1);
        FakeDaemon.until(() -> heard.contains("WAITING follow"));
        live = true;
        outbox.setShown(view, null, null, null);
        FakeDaemon.until(() -> heard.contains("sent follow"));
        assertNotNull(daemon.asked("POST /v1/sessions/claude%3Ac/send").get(0));
    }

    @Test
    public void whatWasTakenBackIsGoneFromTheDisk() throws Exception {
        ChatOutbox.Prompt p = write("claude:a", "never mind");
        FakeDaemon.until(() -> stored() == 1);
        boolean[] sent = new boolean[1];
        outbox.dispatch(p, () -> sent[0] = true);
        outbox.remove(p);
        FakeDaemon.until(() -> stored() == 0);
        settle();
        assertFalse(sent[0]);
        assertTrue(daemon.requests.isEmpty());
    }

    @Test
    public void aHalfWrittenPromptIsRemoved() throws Exception {
        settle();
        File partial = new File(root, "partial-x");
        assertTrue(partial.mkdirs());
        Files.write(new File(partial, "file-0").toPath(), new byte[] {1});
        outbox = open();
        FakeDaemon.until(() -> stored() == 0);
    }

    @Test
    public void itGoesTheOtherWayWhenItsHostIsReachedThere() throws Exception {
        live = false;
        ChatOutbox.Prompt p = write("claude:a", "moved");
        outbox.setWaiting(p);
        restart(1);
        FakeDaemon.until(() -> heard.contains("WAITING moved"));
        // Written over SSH, shown and sent through the gateway
        assertEquals(1, outbox.of("gateway://desk", "desk.lan", "claude:a").size());
        assertTrue(outbox.of("gateway://other", "other", "claude:a").isEmpty());
        assertTrue(outbox.of("gateway://", "", "claude:a").isEmpty());
        outbox.setShown(view, "gateway://desk", "desk", "claude:a");
        elsewhere = "gateway://desk";
        live = true;
        settle();
        assertTrue(daemon.requests.isEmpty());
        outbox.setShown(view, null, null, null);
        FakeDaemon.until(() -> heard.contains("sent moved"));
        assertEquals(Collections.singletonList("gateway://desk"), used);
        assertEquals(1, daemon.asked("POST").size());
    }

    @Test
    public void whatWentOutOneWayIsAskedForTheOtherWayAndNotSentAgain() throws Exception {
        operation = "200 {\"state\":\"sent\",\"result\":{\"delivered\":true}}";
        outbox.dispatch(write("claude:a", "asked"), () -> { });
        elsewhere = "gateway://desk";
        restart(1);
        FakeDaemon.until(() -> heard.contains("sent asked"));
        assertEquals(Collections.singletonList("gateway://desk"), used);
        assertTrue(daemon.asked("POST").isEmpty());
    }

    @Test
    public void aProxysErrorIsNoRefusal() throws Exception {
        // It was typed, but the answer came to nothing on its way back
        send = "504 <html>Gateway Time-out</html>";
        operation = "200 {\"state\":\"sent\",\"result\":{\"delivered\":true}}";
        outbox.setWaiting(write("claude:b", "slow"));
        FakeDaemon.until(() -> heard.contains("DISPATCHED slow"));
        for (int i = 0; i < 3 && !heard.contains("sent slow"); i++) {
            shadowOf(Looper.getMainLooper()).idleFor(4, TimeUnit.SECONDS);
            settle();
        }
        assertTrue(heard.toString(), heard.contains("sent slow"));
        assertEquals(1, daemon.asked("POST").size());
    }

    @Test
    public void aHostTheGatewayCannotReachIsWaitedFor() throws Exception {
        send = "502 {\"code\":\"host_unreachable\",\"message\":\"desk does not answer: timeout\"}";
        ChatOutbox.Prompt p = write("claude:b", "later");
        outbox.setWaiting(p);
        FakeDaemon.until(() -> heard.contains("WAITING later"));
        send = SENT;
        for (int i = 0; i < 3 && !heard.contains("sent later"); i++) {
            shadowOf(Looper.getMainLooper()).idleFor(4, TimeUnit.SECONDS);
            settle();
        }
        assertTrue(heard.toString(), heard.contains("sent later"));
        for (String r : daemon.asked("POST")) assertTrue(r.contains(p.id));
    }
}
