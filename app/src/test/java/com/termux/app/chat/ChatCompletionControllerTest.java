package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.os.Looper;
import android.view.ContextThemeWrapper;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.termux.R;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** The completion flow against a real HTTP server standing in for the daemon. */
@RunWith(RobolectricTestRunner.class)
public class ChatCompletionControllerTest {
    private ServerSocket server;
    private final List<String> requests = new ArrayList<>();
    private volatile int status = 200;
    private volatile String body = "[]";
    private Activity activity;
    private ChatComposerBar bar;
    private ChatCompletionController controller;
    private String agent = "claude";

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
                    String target = line.split(" ")[1];
                    synchronized (requests) {
                        requests.add(target.substring(target.indexOf('?') + 1));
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
        activity = Robolectric.buildActivity(Activity.class).create().start().resume().visible().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        ContextThemeWrapper themed = new ContextThemeWrapper(activity, R.style.Theme_TermuxApp_DayNight_NoActionBar);
        bar = new ChatComposerBar(themed, 0xFFFFFFFF, 0xFF000000, 0xFF888888, new ChatComposerBar.Listener() {
            @Override public void onAttach() { }
            @Override public void onVoice() { }
            @Override public void onSend() { }
            @Override public void onStop() { }
        });
        FrameLayout root = new FrameLayout(themed);
        root.addView(bar.pill, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        activity.setContentView(root, new ViewGroup.LayoutParams(1000, 1000));
        ChatClient client = new ChatClient("http://127.0.0.1:" + server.getLocalPort(), null);
        controller = new ChatCompletionController(themed, bar, 0xFFFFFFFF, 0xFF000000, 0xFF888888,
            new ChatCompletionController.Host() {
                @Override public ChatClient client() { return client; }
                @Override public ChatModels.Session session() { return sessionFor(agent); }
                @Override public int accentColor() { return 0xFFD97757; }
            });
        bar.setSelectionListener(controller::onChanged);
        bar.input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) { controller.onChanged(); }
        });
    }

    private static ChatModels.Session sessionFor(String agent) {
        return new ChatModels.Session(agent + ":%1", agent, "main", "@1", 0, "w", "%1", "/work", "idle", null);
    }

    @After
    public void tearDown() {
        controller.dismiss();
        try {
            server.close();
        } catch (Exception ignored) {
        }
    }

    private void type(String text) {
        bar.input.setText(text);
        bar.input.setSelection(text.length());
    }

    /** Lets the debounce pass and the answer arrive. */
    private void settle(BooleanSupplier done) throws Exception {
        for (int i = 0; i < 150 && !done.getAsBoolean(); i++) {
            shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS);
            Thread.sleep(10);
        }
    }

    private int requestCount() {
        synchronized (requests) {
            return requests.size();
        }
    }

    @Test
    public void atOpensTheFileListAndNothingAsksBeforeTheDebounce() throws Exception {
        body = "[{\"path\":\"src/\",\"dir\":true},{\"path\":\"README.md\",\"dir\":false}]";
        type("look at @sr");
        shadowOf(Looper.getMainLooper()).idleFor(ChatCompletionController.DEBOUNCE_MS - 20, TimeUnit.MILLISECONDS);
        assertEquals(0, requestCount());
        settle(controller::isShowing);
        assertTrue(controller.isShowing());
        assertEquals(1, requestCount());
        assertTrue(requests.get(0).contains("kind=file"));
        assertTrue(requests.get(0).contains("q=sr"));
    }

    @Test
    public void keystrokesInsideTheDebounceMakeOneRequest() throws Exception {
        body = "[{\"path\":\"src/\",\"dir\":true}]";
        type("@s");
        type("@sr");
        type("@src");
        settle(controller::isShowing);
        Thread.sleep(100);
        assertEquals(1, requestCount());
        assertTrue(requests.get(0).contains("q=src"));
    }

    @Test
    public void anAtInsideAWordAsksNothing() throws Exception {
        type("me@host");
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS);
        Thread.sleep(50);
        assertEquals(0, requestCount());
        assertFalse(controller.isShowing());
    }

    @Test
    public void anOldDaemonAnswers404AndThereIsNoPopupAndNoSecondRequest() throws Exception {
        status = 404;
        body = "not found";
        type("@a");
        settle(() -> requestCount() > 0);
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS);
        Thread.sleep(100);
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS);
        assertFalse(controller.isShowing());
        type("@ab");
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS);
        Thread.sleep(100);
        assertEquals(1, requestCount());
        assertFalse(controller.isShowing());
    }

    @Test
    public void anEmptyAnswerShowsNothing() throws Exception {
        body = "[]";
        type("@zzz");
        settle(() -> requestCount() > 0);
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS);
        assertFalse(controller.isShowing());
    }

    @Test
    public void tappingAFileInsertsItAndAdirectoryKeepsTheListOpen() throws Exception {
        body = "[{\"path\":\"src/\",\"dir\":true},{\"path\":\"a.rs\",\"dir\":false}]";
        type("see @");
        settle(controller::isShowing);
        android.view.ViewGroup col = (android.view.ViewGroup) ((android.view.ViewGroup) popupView()).getChildAt(0);
        assertEquals(2, col.getChildCount());
        col.getChildAt(0).performClick();
        assertEquals("see @src/", bar.input.getText().toString());
        // The directory's content is the next list
        body = "[{\"path\":\"src/main.rs\",\"dir\":false}]";
        settle(() -> requestCount() >= 2 && rows() == 1);
        assertTrue(controller.isShowing());
        assertTrue(requests.get(1).contains("q=src%2F"));
        col = (android.view.ViewGroup) ((android.view.ViewGroup) popupView()).getChildAt(0);
        col.getChildAt(0).performClick();
        assertEquals("see @src/main.rs ", bar.input.getText().toString());
        assertFalse(controller.isShowing());
        assertEquals(bar.input.getText().length(), bar.input.getSelectionStart());
    }

    @Test
    public void slashAtTheStartListsCommandsAndLaterWordsOnlySkills() throws Exception {
        body = "[{\"name\":\"compact\",\"description\":\"c\",\"kind\":\"builtin\",\"insert\":\"/compact\"},"
            + "{\"name\":\"deploy\",\"description\":\"d\",\"kind\":\"skill\",\"insert\":\"/deploy\"}]";
        type("/");
        settle(controller::isShowing);
        assertEquals(2, rows());
        controller.dismiss();
        type("run the /");
        settle(() -> requestCount() >= 2);
        settle(controller::isShowing);
        assertEquals(1, rows());
        assertTrue(requests.get(1).contains("kind=command"));
    }

    @Test
    public void spaceAndBackCloseTheList() throws Exception {
        body = "[{\"path\":\"a.rs\",\"dir\":false}]";
        type("@a");
        settle(controller::isShowing);
        assertTrue(controller.isShowing());
        type("@a ");
        assertFalse(controller.isShowing());
        type("@a");
        settle(controller::isShowing);
        assertTrue(controller.dismiss());
        assertFalse(controller.isShowing());
        assertFalse(controller.dismiss());
    }

    @Test
    public void theListDoesNotTakeTheFocusFromTheField() throws Exception {
        body = "[{\"path\":\"a.rs\",\"dir\":false}]";
        bar.input.requestFocus();
        type("@a");
        settle(controller::isShowing);
        assertTrue(bar.input.hasFocus());
    }

    @Test
    public void codexSkillsAreSlashInTheFieldAndDollarInThePane() throws Exception {
        agent = "codex";
        body = "[{\"name\":\"deploy\",\"description\":\"d\",\"kind\":\"skill\",\"insert\":\"$deploy\"},"
            + "{\"name\":\"review\",\"description\":\"r\",\"kind\":\"skill\",\"insert\":\"$review\"},"
            + "{\"name\":\"review\",\"description\":\"r\",\"kind\":\"builtin\",\"insert\":\"/review\"}]";
        controller.onSessionChanged();
        settle(() -> !controller.toAgent("/deploy").equals("/deploy"));
        assertEquals("$deploy go", controller.toAgent("/deploy go"));
        // /review is also a command: no translation either way
        assertEquals("/review", controller.toAgent("/review"));
        assertEquals("$review", controller.fromAgent("$review"));
        assertEquals("/deploy go", controller.fromAgent("$deploy go"));
        // Choosing the skill from the list shows /deploy
        type("/de");
        settle(controller::isShowing);
        android.view.ViewGroup col = (android.view.ViewGroup) ((android.view.ViewGroup) popupView()).getChildAt(0);
        col.getChildAt(0).performClick();
        assertEquals("/deploy ", bar.input.getText().toString());
        assertEquals("$deploy ", controller.toAgent(bar.input.getText().toString()));
    }

    private int rows() {
        return ((android.view.ViewGroup) ((android.view.ViewGroup) popupView()).getChildAt(0)).getChildCount();
    }

    private android.view.View popupView() {
        try {
            java.lang.reflect.Field f = ChatCompletionController.class.getDeclaredField("popup");
            f.setAccessible(true);
            return ((ChatCompletionPopup) f.get(controller)).contentView();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
