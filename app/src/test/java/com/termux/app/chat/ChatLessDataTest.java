package com.termux.app.chat;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Tagged answers are not sent twice, and shortened tool bodies are fetched when they are opened. */
@RunWith(RobolectricTestRunner.class)
public class ChatLessDataTest {

    private static ChatModels.Item item(String json) throws Exception {
        return ChatModels.Item.fromJson(new JSONObject(json));
    }

    private static ChatModels.Item preview(String output) throws Exception {
        return item("{\"id\":\"t-1\",\"kind\":\"tool_call\",\"name\":\"Read\",\"summary\":\"Read x\",\"status\":\"ok\","
            + "\"output\":\"" + output + "\",\"outputTruncated\":true}");
    }

    private static ChatModels.Item full(String output) throws Exception {
        return item("{\"id\":\"t-1\",\"kind\":\"tool_call\",\"name\":\"Read\",\"summary\":\"Read x\",\"status\":\"ok\","
            + "\"output\":\"" + output + "\"}");
    }

    @Test
    public void cacheKeepsTaggedAnswersWithinItsSize() {
        ChatResponseCache cache = new ChatResponseCache(100);
        cache.put("a", "\"1\"", new byte[25]);
        cache.put("b", "\"2\"", new byte[25]);
        cache.put("c", "\"3\"", new byte[25]);
        cache.put("d", "\"4\"", new byte[25]);
        assertNotNull(cache.get("a"));
        cache.put("e", "\"5\"", new byte[25]);
        assertNull("the least recently used goes", cache.get("b"));
        assertNotNull(cache.get("a"));
        cache.put("a", null, new byte[1]);
        assertNull("an answer without a tag replaces the old one", cache.get("a"));
        cache.put("big", "\"6\"", new byte[60]);
        assertNull(cache.get("big"));
    }

    @Test
    public void readsHeadersInAnyCase() {
        assertEquals("\"x\"", ChatClient.headerValue("ETag: \"x\"", "etag"));
        assertEquals("\"x:y\"", ChatClient.headerValue("etag:\"x:y\"", "etag"));
        assertNull(ChatClient.headerValue("x-etag: 1", "etag"));
        assertNull(ChatClient.headerValue("etag:", "etag"));
        assertNull(ChatClient.headerValue("nonsense", "etag"));
    }

    @Test
    public void unchangedAnswerComesFromTheCache() throws Exception {
        List<String> tags = Collections.synchronizedList(new ArrayList<>());
        try (ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket socket = server.accept()) {
                        BufferedReader in = new BufferedReader(
                            new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                        String line;
                        String tag = "";
                        while ((line = in.readLine()) != null && !line.isEmpty()) {
                            String value = ChatClient.headerValue(line, "if-none-match");
                            if (value != null) tag = value;
                        }
                        tags.add(tag);
                        String body = "{\"host\":\"one\"}";
                        String answer = tag.isEmpty()
                            ? "HTTP/1.1 200 OK\r\nETag: \"v1\"\r\nContent-Length: " + body.length()
                                + "\r\nConnection: close\r\n\r\n" + body
                            : "HTTP/1.1 304 Not Modified\r\nETag: \"v1\"\r\nConnection: close\r\n\r\n";
                        socket.getOutputStream().write(answer.getBytes(StandardCharsets.UTF_8));
                        socket.getOutputStream().flush();
                    } catch (Exception e) {
                        // closed at the end of the test
                    }
                }
            });
            t.setDaemon(true);
            t.start();
            ChatClient client = new ChatClient("http://127.0.0.1:" + server.getLocalPort(), null);
            assertEquals("one", client.fetchHealthHost());
            assertEquals("one", client.fetchHealthHost());
            assertArrayEquals(new Object[] {"", "\"v1\""}, tags.toArray());
            client.shutdown();
        }
    }

    @Test
    public void putsDeltasTogether() throws Exception {
        ChatDeltas d = new ChatDeltas();
        d.apply(new JSONObject("{\"type\":\"item\",\"item\":{\"id\":\"a\",\"kind\":\"assistant\",\"markdown\":\"Grüße\"}}"));
        // "from" counts UTF-8 bytes: 7 for the 5 characters
        JSONObject append = new JSONObject(
            "{\"type\":\"item.append\",\"id\":\"a\",\"field\":\"markdown\",\"from\":7,\"delta\":\" 👋\"}");
        assertEquals("Grüße 👋", ChatModels.Item.fromJson(d.apply(append)).text);
        assertNull("the same one again does not double the text", d.apply(append));
        assertNull("unknown item", d.apply(append.put("id", "b")));

        d.apply(new JSONObject("{\"type\":\"item\",\"item\":{\"id\":\"t\",\"kind\":\"tool_call\",\"name\":\"Bash\","
            + "\"input\":\"x…\",\"inputTruncated\":true,\"status\":\"running\"}}"));
        ChatModels.Item done = ChatModels.Item.fromJson(d.apply(new JSONObject("{\"type\":\"item.patch\",\"id\":\"t\","
            + "\"patch\":{\"status\":\"ok\",\"output\":\"done\",\"inputTruncated\":null,\"input\":\"x\"}}")));
        assertEquals("ok", done.status);
        assertEquals("done", done.output);
        assertEquals("Bash", done.name);
        assertFalse(done.shortened);
    }

    @Test
    public void marksPreviews() throws Exception {
        assertTrue(preview("abc…").shortened);
        assertFalse(full("abcdef").shortened);
        assertTrue(item("{\"id\":\"d\",\"kind\":\"diff\",\"path\":\"a\",\"diff\":\"+a…\",\"diffTruncated\":true}").shortened);
        assertTrue(item("{\"id\":\"s\",\"kind\":\"shell\",\"command\":\"ls\",\"output\":\"a…\",\"outputTruncated\":true}")
            .shortened);
    }

    @Test
    public void readsTheCommandOfAShortenedInput() throws Exception {
        for (String cut : new String[] {"ls -la…", "ls -la\\…", "ls -la\\u00…"}) {
            JSONObject o = new JSONObject().put("id", "t").put("kind", "tool_call").put("name", "Bash")
                .put("input", "{\"command\":\"" + cut).put("inputTruncated", true);
            assertEquals("ls -la…", ChatWorkingIndicator.commandOf(ChatModels.Item.fromJson(o)));
        }
    }

    private static final class Load {
        final ChatModels.Item preview;
        final ChatClient.Callback<ChatModels.Item> callback;

        Load(ChatModels.Item preview, ChatClient.Callback<ChatModels.Item> callback) {
            this.preview = preview;
            this.callback = callback;
        }
    }

    @Test
    public void fetchesOnceAndAgainWhenTheItemChanged() throws Exception {
        List<Load> loads = new ArrayList<>();
        List<String> changed = new ArrayList<>();
        ChatFullItems items = new ChatFullItems((p, cb) -> loads.add(new Load(p, cb)), changed::add);
        ChatModels.Item whole = full("abcdef");
        assertSame(whole, items.get(whole));

        items.want(preview("abc…"));
        items.want(preview("abc…"));
        assertEquals(1, loads.size());
        loads.get(0).callback.onSuccess(whole);
        assertSame(whole, items.get(preview("abc…")));
        assertEquals(Collections.singletonList("t-1"), changed);

        assertNull("another output under the same id", items.get(preview("xyz…")));
        items.want(preview("xyz…"));
        assertEquals(2, loads.size());
        ChatModels.Item newer = preview("new…");
        items.want(newer);
        loads.get(1).callback.onSuccess(whole);
        assertNull("the answer for an outdated preview is dropped", items.get(newer));

        loads.get(2).callback.onError("HTTP 500");
        assertTrue(items.hasFailed(newer));
        items.want(newer);
        assertEquals("no fetching in a loop", 3, loads.size());
        items.retry(newer);
        assertEquals(4, loads.size());
        assertFalse(items.hasFailed(newer));
    }

    private static void texts(View v, StringBuilder out) {
        if (v instanceof TextView) out.append(((TextView) v).getText()).append('\n');
        if (v instanceof ViewGroup)
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) texts(((ViewGroup) v).getChildAt(i), out);
    }

    private static String shown(RecyclerView rv) {
        shadowOf(Looper.getMainLooper()).idle();
        rv.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY));
        rv.layout(0, 0, 1080, 2000);
        StringBuilder out = new StringBuilder();
        texts(rv, out);
        return out.toString();
    }

    private static View withText(View v, String text) {
        if (v instanceof TextView && ((TextView) v).getText().toString().contains(text)) return v;
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
            View hit = withText(((ViewGroup) v).getChildAt(i), text);
            if (hit != null) return hit;
        }
        return null;
    }

    @Test
    public void openedShellShowsTheRest() throws Exception {
        Context c = new androidx.appcompat.view.ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            com.termux.R.style.Theme_TermuxApp_DayNight_NoActionBar);
        List<Load> loads = new ArrayList<>();
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        adapter.setFullItemLoader((p, cb) -> loads.add(new Load(p, cb)));
        RecyclerView rv = new RecyclerView(c);
        rv.setItemAnimator(null);
        rv.setLayoutManager(new LinearLayoutManager(c));
        rv.setAdapter(adapter);
        String json = "{\"id\":\"s\",\"kind\":\"shell\",\"command\":\"seq 9\",\"status\":\"ok\",\"output\":";
        adapter.submitList(new ArrayList<>(Collections.singletonList(
            item(json + "\"start…\",\"outputTruncated\":true}"))));
        String before = shown(rv);
        assertTrue(before, before.contains("start…") && before.contains("Show all"));
        assertEquals("nothing is fetched for a closed one", 0, loads.size());

        withText(rv, "Show all").performClick();
        assertTrue(shown(rv).contains("Loading the rest…"));
        assertEquals(1, loads.size());
        loads.get(0).callback.onError("HTTP 500");
        assertTrue(shown(rv).contains("Could not load the rest"));
        withText(rv, "Could not load").performClick();
        shown(rv);
        assertEquals(2, loads.size());
        loads.get(1).callback.onSuccess(item(json + "\"start and the end\"}"));
        String after = shown(rv);
        assertTrue(after, after.contains("start and the end") && !after.contains("Loading") && after.contains("Show less"));
    }
}
