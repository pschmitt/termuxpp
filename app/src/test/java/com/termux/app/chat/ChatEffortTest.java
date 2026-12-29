package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.view.ContextThemeWrapper;
import android.view.View;

import com.termux.R;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

/** Switching the reasoning effort: which levels there are, when it can be done, the sheet and the request. */
@RunWith(RobolectricTestRunner.class)
public class ChatEffortTest {
    private static List<ChatModels.ModelOption> models(String json) throws Exception {
        return ChatModels.ModelOption.listFromJson(new JSONArray(json));
    }

    @Test
    public void theLevelsAreThoseOfTheModelInUse() throws Exception {
        List<ChatModels.ModelOption> claude = models("[{\"id\":\"opus\",\"label\":\"Opus\","
            + "\"resolved\":\"claude-opus-5-6\",\"efforts\":[\"low\",\"high\",\"max\"]},"
            + "{\"id\":\"haiku\",\"efforts\":[\"low\"]},{\"id\":\"sonnet\"}]");
        List<String> opus = Arrays.asList("low", "high", "max");
        assertEquals(opus, ChatEffort.levels(claude, "claude-opus-5-6"));
        assertEquals(opus, ChatEffort.levels(claude, "claude-opus-5-6[1m]"));
        assertEquals(opus, ChatEffort.levels(claude, "opus"));
        // Another version than the alias stands for now
        assertEquals(opus, ChatEffort.levels(claude, "claude-opus-4-7"));
        assertEquals(Collections.singletonList("low"), ChatEffort.levels(claude, "claude-haiku-5-5"));
        assertTrue(ChatEffort.levels(claude, "claude-sonnet-5-6").isEmpty());
        assertTrue(ChatEffort.levels(claude, "claude-fable-5-2").isEmpty());
        assertTrue(ChatEffort.levels(claude, null).isEmpty());
        assertTrue(ChatEffort.levels(Collections.emptyList(), "opus").isEmpty());

        List<ChatModels.ModelOption> agy = models("[{\"id\":\"gemini-4-neon-high\",\"efforts\":[\"low\",\"high\"]}]");
        assertEquals(Arrays.asList("low", "high"), ChatEffort.levels(agy, "gemini-4-neon-high"));
        List<ChatModels.ModelOption> open = models("[{\"id\":\"openai/gpt-6\",\"efforts\":[\"default\",\"high\"]}]");
        assertEquals(Arrays.asList("default", "high"), ChatEffort.levels(open, "openai/gpt-6#high"));
        assertEquals(Arrays.asList("default", "high"), ChatEffort.levels(open, "gpt-6"));
    }

    @Test
    public void onlyWhatIsSwitchedByKeysHasToWait() {
        assertNull(ChatEffort.busy("claude", "working"));
        assertNotNull(ChatEffort.busy("claude", "waiting"));
        assertNotNull(ChatEffort.busy("claude", "error"));
        assertNull(ChatEffort.busy("claude", "idle"));
        assertNull(ChatEffort.busy("claude", null));
        assertNull(ChatEffort.busy("agy", "working"));
        assertNotNull(ChatEffort.busy("agy", "waiting"));
        for (String state : new String[] {"working", "waiting", "error", "idle"}) {
            assertNull(ChatEffort.busy("codex", state));
            assertNull(ChatEffort.busy("opencode", state));
        }
    }

    private final List<String> asked = new ArrayList<>();
    private final AtomicReference<ChatEffortSheet.Done> done = new AtomicReference<>();

    private ChatEffortSheet sheet(String agent, String now, String state) {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        return ChatEffortSheet.show(activity, agent, now, Arrays.asList("low", "medium", "xhigh"), state, 0xFFD97757,
            (level, d) -> {
                asked.add(level);
                done.set(d);
            });
    }

    @Test
    public void theButtonSendsTheLevelAndTheSheetGoesWhenItWasTaken() {
        ChatEffortSheet s = sheet("codex", "medium", "working");
        assertEquals("Medium", s.name.getText().toString());
        assertFalse("already at it", s.button.isEnabled());
        s.slider.setProgress(2);
        assertEquals("Extra high", s.name.getText().toString());
        assertEquals("Switch to extra high", s.button.getText().toString());
        assertTrue(s.button.isEnabled());
        s.button.performClick();
        assertEquals(Collections.singletonList("xhigh"), asked);
        assertFalse("not twice", s.button.isEnabled());
        assertFalse(s.slider.isEnabled());

        done.get().onDone("the composer holds a draft");
        assertTrue(s.dialog.isShowing());
        assertEquals("the composer holds a draft", s.problem.getText().toString());
        assertTrue(s.button.isEnabled());
        s.button.performClick();
        assertEquals(View.GONE, s.problem.getVisibility());
        done.get().onDone(null);
        assertFalse(s.dialog.isShowing());
    }

    @Test
    public void claudeThatAsksIsWaitedForAndClaudeAtWorkIsNot() {
        ChatEffortSheet s = sheet("claude", "low", "waiting");
        s.slider.setProgress(1);
        assertFalse(s.button.isEnabled());
        assertEquals(View.VISIBLE, s.problem.getVisibility());
        s.update("low", "working");
        assertTrue(s.button.isEnabled());
        assertEquals(View.GONE, s.problem.getVisibility());
        // Switched in the terminal meanwhile
        s.update("medium", "done");
        assertFalse(s.button.isEnabled());
    }

    @Test
    public void theComposersEffortCanBeTappedWhenThereAreLevels() throws Exception {
        Context c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
        int[] taps = {0};
        ChatComposerBar bar = new ChatComposerBar(c, 0xFFFFFFFF, 0xFF000000, 0xFF777777, new ChatComposerBar.Listener() {
            @Override public void onAttach() { }
            @Override public void onVoice() { }
            @Override public void onSend() { }
            @Override public void onStop() { }
            @Override public void onEffort() { taps[0]++; }
        });
        ChatModels.Session high = session("\"agent\":\"codex\",\"effort\":\"high\"");
        bar.bindAgent(high);
        assertFalse(bar.info.effort.isClickable());
        bar.bindAgent(high, true);
        assertTrue(bar.info.effort.isClickable());
        bar.info.effort.performClick();
        assertEquals(1, taps[0]);
        bar.bindAgent(session("\"agent\":\"opencode\""), true);
        assertEquals("Default", bar.info.effort.getText().toString());
        bar.bindAgent(session("\"agent\":\"agy\""), true);
        assertEquals("Effort", bar.info.effort.getText().toString());
        bar.bindAgent(session("\"agent\":\"agy\""), false);
        assertEquals(View.GONE, bar.info.effort.getVisibility());
    }

    private static ChatModels.Session session(String more) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject("{\"id\":\"s\",\"tmuxSession\":\"m\",\"windowId\":\"@1\","
            + "\"paneId\":\"%1\",\"cwd\":\"/x\"," + more + "}"));
    }

    /** What a daemon answers on each path; the answer the client reports, "ok" when it worked. */
    private String switchAgainst(List<String> seen, String... answers) throws Exception {
        ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread host = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    String path = in.readLine().split(" ")[1];
                    int length = 0;
                    for (String line = in.readLine(); line != null && !line.isEmpty(); line = in.readLine()) {
                        if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                            length = Integer.parseInt(line.substring(15).trim());
                        }
                    }
                    StringBuilder body = new StringBuilder();
                    while (body.length() < length) body.append((char) in.read());
                    String answer = answers[Math.min(seen.size(), answers.length - 1)];
                    seen.add(path + " " + body);
                    String out = answer.substring(3);
                    socket.getOutputStream().write(("HTTP/1.1 " + answer.substring(0, 3) + " X\r\nConnection: close\r\n"
                        + (answer.startsWith("204") ? "" : "Content-Length: " + out.length() + "\r\n") + "\r\n" + out)
                        .getBytes(StandardCharsets.UTF_8));
                } catch (IOException e) {
                    return;
                }
            }
        });
        host.setDaemon(true);
        host.start();
        try {
            AtomicReference<String> result = new AtomicReference<>();
            ChatClient client = new ChatClient("http://127.0.0.1:" + server.getLocalPort(), null);
            client.setEffort("agy:pane-1", "high", new ChatClient.Callback<Void>() {
                @Override public void onSuccess(Void v) { result.set("ok"); }
                @Override public void onError(@androidx.annotation.NonNull String message) { result.set(message); }
            });
            for (int i = 0; i < 200 && result.get() == null; i++) {
                Thread.sleep(10);
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            }
            return result.get();
        } finally {
            server.close();
        }
    }

    @Test
    public void theRequestFollowsAReplacedSessionAndSaysWhyItFailed() throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        assertEquals("ok", switchAgainst(seen, "404{\"error\":\"replaced\",\"replacedBy\":\"agy:abc\"}", "204"));
        assertEquals(Arrays.asList("/v1/sessions/agy%3Apane-1/effort {\"effort\":\"high\"}",
            "/v1/sessions/agy%3Aabc/effort {\"effort\":\"high\"}"), seen);

        assertEquals("a dialog is open in the terminal",
            switchAgainst(new CopyOnWriteArrayList<>(), "409a dialog is open in the terminal"));
        assertEquals("not supported without the Codex app-server",
            switchAgainst(new CopyOnWriteArrayList<>(), "501not supported without the Codex app-server"));
        assertTrue(switchAgainst(new CopyOnWriteArrayList<>(), "404").contains("too old"));
        // It does not go round in circles
        List<String> round = new CopyOnWriteArrayList<>();
        assertNotNull(switchAgainst(round, "404{\"error\":\"replaced\",\"replacedBy\":\"agy:abc\"}",
            "404{\"error\":\"replaced\",\"replacedBy\":\"agy:pane-1\"}", "404{\"error\":\"replaced\",\"replacedBy\":\"agy:abc\"}"));
        assertTrue(round.size() <= 4);
    }
}
