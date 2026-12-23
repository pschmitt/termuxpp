package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.os.Looper;
import android.view.ContextThemeWrapper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;

import androidx.appcompat.app.AppCompatDialog;
import com.termux.R;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowDrawable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The conversations sheet follows the session hub while it is open. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatLiveSheetTest {
    private static final String ENDPOINT = "unix:///tmp/tpp-chatd-test.sock";

    private static ChatModels.Session session(String id, int index, String state) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject("{\"id\":\"" + id + "\",\"agent\":\"claude\","
            + "\"tmuxSession\":\"$1\",\"windowId\":\"@" + index + "\",\"windowIndex\":" + index
            + ",\"windowName\":\"" + id + "\",\"paneId\":\"%" + index + "\",\"cwd\":\"/home/me/" + id
            + "\",\"state\":\"" + state + "\"}")).withEndpoint("h1", ENDPOINT);
    }

    private static final class Env implements ChatConversationsSheet.LiveSource {
        AppCompatDialog dialog;
        /** What the host does on Back in the list, and how often it was asked. */
        boolean backHandled;
        int backs;
        final Map<String, List<ChatModels.Session>> live = new LinkedHashMap<>();
        final List<Runnable> subscribers = new ArrayList<>();
        final List<ChatConversationsSheet.CloseCallback> closes = new ArrayList<>();

        @NonNull
        @Override
        public Map<String, List<ChatModels.Session>> snapshot() {
            return new LinkedHashMap<>(live);
        }

        @NonNull
        @Override
        public Runnable subscribe(@NonNull Runnable onChanged) {
            subscribers.add(onChanged);
            return () -> subscribers.remove(onChanged);
        }

        void set(ChatModels.Session... sessions) {
            live.put(ENDPOINT, new ArrayList<>(java.util.Arrays.asList(sessions)));
            for (Runnable r : new ArrayList<>(subscribers)) r.run();
            idle(1000);
        }

        List<ChatSwipeRow> rows() {
            List<ChatSwipeRow> rows = new ArrayList<>();
            collect(dialog.getWindow().getDecorView(), rows);
            return rows;
        }

        /** Titles of the rows that are not closing or gone. */
        String order() {
            StringBuilder out = new StringBuilder();
            for (ChatSwipeRow row : rows()) {
                if (row.isClosing() || row.getVisibility() != View.VISIBLE) continue;
                out.append(out.length() == 0 ? "" : ",").append(title(row));
            }
            return out.toString();
        }

        String count() {
            List<String> t = new ArrayList<>();
            texts(dialog.getWindow().getDecorView(), t);
            return t.get(1);
        }

        boolean emptyShown() {
            return find(dialog.getWindow().getDecorView(), "No active AI conversations found") != null;
        }
    }


    private static View find(View v, String text) {
        if (v instanceof TextView && ((TextView) v).getText().toString().equals(text)
            && v.getVisibility() == View.VISIBLE) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View f = find(g.getChildAt(i), text);
                if (f != null) return f;
            }
        }
        return null;
    }

    private static void collect(View v, List<ChatSwipeRow> out) {
        if (v instanceof ChatSwipeRow) {
            out.add((ChatSwipeRow) v);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), out);
        }
    }

    private static void texts(View v, List<String> out) {
        if (v instanceof TextView) out.add(((TextView) v).getText().toString());
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) texts(g.getChildAt(i), out);
        }
    }

    private static String title(ChatSwipeRow row) {
        List<String> t = new ArrayList<>();
        texts(row.contentView(), t);
        return t.get(0);
    }

    private static void images(View v, List<ImageView> out) {
        if (v instanceof ImageView) out.add((ImageView) v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) images(g.getChildAt(i), out);
        }
    }

    /** What the state badge (the last image of the row) looks like: its drawable and tint. */
    private static String badge(ChatSwipeRow row) {
        List<ImageView> images = new ArrayList<>();
        images(row.contentView(), images);
        ImageView badge = images.get(images.size() - 1);
        if (badge.getVisibility() != View.VISIBLE) return "none";
        return ShadowDrawable.class.cast(Shadows.shadowOf(badge.getDrawable())).getCreatedFromResId() + "/"
            + badge.getImageTintList().getDefaultColor();
    }

    private static void idle(long ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
    }

    private static Env open(String style, ChatModels.Session... sessions) {
        Context base = Robolectric.buildActivity(Activity.class).setup().get();
        Context activity = new ContextThemeWrapper(base, R.style.Theme_TermuxApp_DayNight_NoActionBar);
        Env env = new Env();
        env.live.put(ENDPOINT, new ArrayList<>(java.util.Arrays.asList(sessions)));
        ChatUndoStack<ChatConversationsSheet.UndoItem> stack = new ChatUndoStack<>();
        ChatConversationsSheet.show(activity, java.util.Arrays.asList(sessions), "a", null, false,
            Collections.emptyList(), null, style, new ChatConversationsSheet.Listener() {
                @Override public void onSelect(@NonNull ChatModels.Session s) { }
                @Override public void onNewSession() { }
                @Override public void onSelectTermuxSession(@NonNull String handle) { }
                @Override public void onSwitchSession() { }
                @Override public void onReturnToTerminal() { }
                @Override public boolean onBack() {
                    env.backs++;
                    return env.backHandled;
                }
                @Override public void onCloseSession(@NonNull ChatModels.Session s,
                                                     @NonNull ChatConversationsSheet.CloseCallback cb) {
                    env.closes.add(cb);
                }
                @Override public void onMoveSession(@NonNull ChatReorder.Result move,
                                                    @NonNull ChatConversationsSheet.MoveCallback cb) { }
                @NonNull @Override public ChatUndoStack<ChatConversationsSheet.UndoItem> undoStack() {
                    return stack;
                }
                @Override public void onUndoAll(@NonNull List<ChatConversationsSheet.UndoItem> items) { }
                @Override public void onUndoHandoff() { }
                @Override public ChatConversationsSheet.LiveSource liveSource() { return env; }
            });
        env.dialog = (AppCompatDialog) ShadowDialog.getLatestDialog();
        assertNotNull(env.dialog);
        idle(100);
        View decor = env.dialog.getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2200, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, 1080, 2200);
        return env;
    }

    private static void pressBack(Env env) {
        env.dialog.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
        env.dialog.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
        idle(1000);
    }

    @Test
    public void backAsksTheHostOnceAndClosesTheListEitherWay() throws Exception {
        for (String style : new String[] {"bottom", "dialog", "sidebar-left"}) {
            for (boolean handled : new boolean[] {true, false}) {
                Env env = open(style, session("a", 1, "idle"));
                env.backHandled = handled;
                pressBack(env);
                assertEquals(style, 1, env.backs);
                assertFalse(style, env.dialog.isShowing());
            }
        }
    }

    @Test
    public void aRemovedSessionLeavesTheListAndTheCountFollows() throws Exception {
        Env env = open("bottom", session("a", 1, "idle"), session("b", 2, "idle"), session("c", 3, "idle"));
        assertEquals("a,b,c", env.order());
        assertEquals("3", env.count());
        env.set(session("a", 1, "idle"), session("c", 3, "idle"));
        assertEquals("a,c", env.order());
        assertEquals("2", env.count());
        env.set();
        assertEquals("", env.order());
        assertTrue(env.emptyShown());
    }

    @Test
    public void anAddedSessionIsInsertedInOrder() throws Exception {
        Env env = open("bottom", session("a", 1, "idle"), session("c", 3, "idle"));
        env.set(session("a", 1, "idle"), session("c", 3, "idle"), session("b", 2, "working"));
        assertEquals("a,b,c", env.order());
        assertEquals("3", env.count());
        env.set(session("a", 1, "idle"), session("c", 3, "idle"), session("b", 2, "working"),
            session("d", 4, "idle"), session("z", 0, "idle"));
        assertEquals("z,a,b,c,d", env.order());
    }

    @Test
    public void anUpdateRebindsTheRowInPlace() throws Exception {
        Env env = open("sidebar-left", session("a", 1, "idle"), session("b", 2, "idle"));
        ChatSwipeRow row = env.rows().get(1);
        String before = badge(row);
        env.set(session("a", 1, "idle"), session("b", 2, "waiting"));
        assertTrue("the same row view", row == env.rows().get(1));
        assertNotEquals(before, badge(row));
    }

    @Test
    public void aSwipedRowIsNotBroughtBackByAStaleUpdate() throws Exception {
        Env env = open("dialog", session("a", 1, "idle"), session("b", 2, "idle"));
        ChatSwipeRow b = env.rows().get(1);
        // Swiped away: closing is pending on the host.
        b.performAccessibilityAction(accessibilityId(b, "Close conversation"), null);
        idle(1000);
        assertEquals("a", env.order());
        assertEquals(1, env.closes.size());
        // The hub still lists it (stale), or lists it again: no row comes back, none is added.
        env.set(session("a", 1, "idle"), session("b", 2, "working"));
        assertEquals("a", env.order());
        assertEquals(2, env.rows().size());
        env.set(session("a", 1, "idle"), session("b", 2, "idle"));
        assertEquals("a", env.order());
        assertEquals("1", env.count());
        // And the daemon removing it later changes nothing either.
        env.set(session("a", 1, "idle"));
        assertEquals("a", env.order());
    }

    @Test
    public void aFailedCloseBringsTheRowBackWithoutADuplicate() throws Exception {
        Env env = open("bottom", session("a", 1, "idle"), session("b", 2, "idle"));
        ChatSwipeRow b = env.rows().get(1);
        b.performAccessibilityAction(accessibilityId(b, "Close conversation"), null);
        idle(1000);
        env.closes.get(0).onFailed("nope");
        idle(1000);
        env.set(session("a", 1, "idle"), session("b", 2, "working"));
        assertEquals("a,b", env.order());
        assertEquals(2, env.rows().size());
        assertEquals("2", env.count());
    }

    @Test
    public void theListenerIsGoneWhenTheSheetIsDismissed() throws Exception {
        Env env = open("bottom", session("a", 1, "idle"));
        assertEquals(1, env.subscribers.size());
        env.dialog.dismiss();
        idle(500);
        assertFalse(env.dialog.isShowing());
        assertEquals(0, env.subscribers.size());
    }

    private static int accessibilityId(ChatSwipeRow row, String label) {
        android.view.accessibility.AccessibilityNodeInfo info = row.createAccessibilityNodeInfo();
        for (android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction a : info.getActionList()) {
            if (label.contentEquals(a.getLabel() == null ? "" : a.getLabel())) return a.getId();
        }
        return 0;
    }

    /** A slow host: the sheet is open with what is known, says it still looks, and takes the answer in place. */
    @Test
    public void opensBeforeTheHostsAnswered() throws Exception {
        Env hub = new Env();
        ChatModels.Session known = session("a", 1, "idle");
        ChatConversationsSource source = new ChatConversationsSource(hub);
        assertEquals(Collections.singletonList(known),
            ChatConversationsSource.initial(hub, Collections.singletonList(known)));
        assertTrue(source.isLoading());
        int[] changes = {0};
        Runnable stop = source.subscribe(() -> changes[0]++);
        assertTrue("A host that has not answered is not in the list", source.snapshot().isEmpty());

        ChatModels.Session b = session("b", 2, "working");
        source.onAnswer(new ChatClient.DiscoveryResult(Collections.singletonList(b),
            Collections.singletonMap("h1", ENDPOINT)));
        assertFalse(source.isLoading());
        assertEquals(1, changes[0]);
        assertEquals(Collections.singletonList(b), source.snapshot().get(ENDPOINT));

        // The stream of the host came up: it wins over the answer
        hub.live.put(ENDPOINT, Collections.singletonList(known));
        assertEquals(Collections.singletonList(known), source.snapshot().get(ENDPOINT));
        assertEquals(Collections.singletonList(known),
            ChatConversationsSource.initial(hub, Collections.singletonList(b)));
        stop.run();
        source.onFailed();
        assertEquals(1, changes[0]);
    }

    /** A host that answers without conversations clears its rows; one that does not answer keeps them. */
    @Test
    public void onlyAnAnswerRemovesRows() throws Exception {
        ChatConversationsSource source = new ChatConversationsSource(new Env());
        source.onFailed();
        assertTrue(source.snapshot().isEmpty());
        source.onAnswer(new ChatClient.DiscoveryResult(Collections.emptyList(),
            Collections.singletonMap("h1", ENDPOINT)));
        assertEquals(Collections.emptyList(), source.snapshot().get(ENDPOINT));
    }

    /** Agents in the same tmux window are told apart by their topics. */
    @Test
    public void namesAConversationByItsTopic() throws Exception {
        org.json.JSONObject json = new org.json.JSONObject().put("id", "a").put("agent", "codex");
        assertEquals("codex", ChatModels.Session.fromJson(json).displayName());
        ChatModels.Session window = ChatModels.Session.fromJson(json.put("windowName", "work"));
        assertEquals("work", window.displayName());
        ChatModels.Session topic = ChatModels.Session.fromJson(json.put("title", " Fix the\n login "));
        assertEquals("Fix the login", topic.displayName());
        assertFalse("A new topic redraws the row", ChatConversationsSheet.rowSame(window, topic));
    }
}
