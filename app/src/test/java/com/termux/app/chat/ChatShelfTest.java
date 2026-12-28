package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDialog;
import androidx.appcompat.view.ContextThemeWrapper;

import com.termux.R;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Conversations on the shelf: the data, the requests and the section in the conversation list. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w390dp-h844dp-night-xhdpi")
public class ChatShelfTest {
    private static final long NOW = System.currentTimeMillis();

    private static JSONObject item(String id, String agent, String title, String cwd, int hoursAgo) throws Exception {
        return new JSONObject().put("id", id).put("agent", agent).put("agentId", agent).put("title", title)
            .put("cwd", cwd).put("tmuxSession", "main").put("lastWords", "words of " + title)
            .put("shelvedAt", NOW / 1000 - hoursAgo * 3600L);
    }

    private static JSONArray items() throws Exception {
        return new JSONArray().put(item("claude-work:u1", "claude", "Rework the login page", "/home/me/projects/shop", 2))
            .put(item("codex:u2", "codex", "Import the old photos", "/home/me/photos", 30).put("pinned", true));
    }

    private static JSONObject snapshot(JSONArray shelf) throws Exception {
        return new JSONObject().put("type", "snapshot").put("host", "devbox").put("sessions", new JSONArray())
            .putOpt("shelf", shelf);
    }

    // ---- data

    @Test
    public void readsItemsAndSkipsWhatIsNone() throws Exception {
        List<ChatShelf.Item> list = ChatShelf.parse(items().put("x").put(new JSONObject().put("title", "no id"))
            .put(new JSONObject().put("id", "agy:u3").put("agent", "agy").put("title", JSONObject.NULL).put("cwd", "/srv/tool")));
        assertEquals(3, list.size());
        ChatShelf.Item first = list.get(0);
        assertEquals("Rework the login page", first.title);
        assertEquals("~/projects/shop", first.folder());
        assertEquals((NOW / 1000 - 7200) * 1000, first.shelvedAtMs);
        assertFalse(first.pinned);
        assertTrue(list.get(1).pinned);
        assertEquals("without a title it is called by its folder", "tool", list.get(2).title);
        assertEquals("/srv/tool", list.get(2).folder());
        assertTrue(ChatShelf.parse(null).isEmpty());
    }

    @Test
    public void theStreamCarriesTheShelfAndAnOlderDaemonHasNone() throws Exception {
        HostSessionList list = new HostSessionList();
        assertTrue(list.apply(snapshot(null)));
        assertNull("an older daemon: nothing is offered", list.shelf("e"));
        assertFalse("nothing changed", list.apply(snapshot(null)));
        assertTrue("the daemon was updated", list.apply(snapshot(new JSONArray())));
        assertEquals(Collections.emptyList(), list.shelf("e"));
        assertTrue(list.apply(new JSONObject().put("type", "shelf.changed").put("shelf", items())));
        assertFalse(list.apply(new JSONObject().put("type", "shelf.changed").put("shelf", items())));
        assertEquals(2, list.shelf("e").size());
        assertEquals("devbox", list.shelf("e").get(0).host);
        assertEquals("e", list.shelf("e").get(0).endpointUrl);
        list.reset();
        assertNull("a host that is away shows none", list.shelf("e"));
        assertFalse(list.apply(new JSONObject().put("type", "shelf.changed").put("shelf", items())));
    }

    @Test
    public void aGatewayTellsTheShelfWhenItChanged() throws Exception {
        ChatGatewayWorld world = new ChatGatewayWorld();
        world.apply(news("{'host':'','full':true,'label':'desk','link':'live','shelf':[]},"
            + "{'host':'old','full':true,'label':'old','link':'live'}"));
        assertEquals(0, world.get("").list.shelf("e").size());
        assertNull(world.get("old").list.shelf("e"));
        JSONObject told = new JSONObject().put("host", "").put("shelf", items());
        assertTrue(world.apply(new JSONObject().put("type", "news").put("hosts", new JSONArray().put(told))).sessions);
        assertEquals(2, world.get("").list.shelf("e").size());
        world.apply(news("{'host':'','label':'desktop','link':'live'}"));
        assertEquals("another label keeps it", 2, world.get("").list.shelf("e").size());
        assertEquals("desktop", world.get("").list.shelf("e").get(0).host);
        world.apply(news("{'host':'','full':true,'label':'desktop','link':'live'}"));
        assertNull("all of it, and no shelf: an older daemon", world.get("").list.shelf("e"));
    }

    private static JSONObject news(String hosts) throws Exception {
        return new JSONObject("{'type':'news','hosts':[" + hosts + "]}");
    }

    @Test
    public void severalShelvesAreOneListNewestFirst() throws Exception {
        List<ChatShelf.Item> a = new ArrayList<>();
        for (ChatShelf.Item i : ChatShelf.parse(items())) a.add(i.withEndpoint("devbox", "one"));
        List<ChatShelf.Item> again = new ArrayList<>();
        for (ChatShelf.Item i : a) again.add(i.withEndpoint("devbox", "two"));
        ChatShelf.Item other = ChatShelf.Item.parse(item("claude:u9", "claude", "Backup", "/srv", 5)).withEndpoint("pi", "three");
        List<ChatShelf.Item> all = ChatShelf.merge(Arrays.asList(a, again, Collections.singletonList(other)));
        assertEquals("a host reached in two ways counts once", 3, all.size());
        assertEquals("Backup", all.get(1).title);
        assertEquals("one", all.get(0).endpointUrl);
    }

    private static ChatModels.Session session(String id, String state, String task) throws Exception {
        JSONObject o = new JSONObject().put("id", id).put("agent", "claude").put("tmuxSession", "$1")
            .put("windowId", "@" + id).put("windowIndex", 1).put("windowName", id).put("paneId", "%" + id)
            .put("cwd", "/home/me/" + id).put("state", state).put("lastSnippet", "All links work")
            .put("since", NOW - 60_000);
        ChatModels.Session s = ChatModels.Session.fromJson(o).withEndpoint("devbox", "unix:///tmp/tpp-chatd-devbox.sock");
        if (task != null) {
            s.tasks = ChatModels.Session.fromJson(new JSONObject(o.toString()).put("tasks", new JSONArray()
                .put(new JSONObject().put("id", "t").put("kind", "command").put("title", "make").put("status", task)))).tasks;
            assertEquals(1, s.tasks.size());
        }
        return s;
    }

    @Test
    public void asksOnlyWhenShelvingStopsSomething() throws Exception {
        assertEquals(ChatShelf.Doubt.NONE, ChatShelf.doubt(session("a", "done", null)));
        assertEquals(ChatShelf.Doubt.NONE, ChatShelf.doubt(session("a", "idle", "completed")));
        assertEquals(ChatShelf.Doubt.WORKING, ChatShelf.doubt(session("a", "working", null)));
        assertEquals(ChatShelf.Doubt.WAITING, ChatShelf.doubt(session("a", "waiting", null)));
        assertEquals(ChatShelf.Doubt.TASKS, ChatShelf.doubt(session("a", "done", "running")));
    }

    @Test
    public void theUndoSaysWhatHappened() {
        ChatUndoStack<String> stack = new ChatUndoStack<>();
        stack.pushShelved("docs", "x");
        assertEquals("Shelved docs", stack.message());
        assertTrue(stack.hasUndoable());
        stack.pushShelved("api", "y");
        assertEquals("Shelved 2 conversations", stack.message());
        stack.push("web", "z");
        assertEquals("Closed or shelved 3 conversations", stack.message());
        assertEquals(Arrays.asList("z", "y", "x"), stack.undoAll());
    }

    // ---- requests

    private final List<String> answers = Collections.synchronizedList(new ArrayList<>());

    private <T> ChatClient.Callback<T> noting(java.util.function.Function<T, String> what) {
        return new ChatClient.Callback<T>() {
            @Override public void onSuccess(T result) { answers.add(what.apply(result)); }
            @Override public void onError(@NonNull String message) { answers.add("error " + message); }
        };
    }

    @Test
    public void asksTheDaemonAndShowsItsReasons() throws Exception {
        String[] answer = {null};
        try (FakeDaemon daemon = new FakeDaemon(request -> answer[0])) {
            ChatClient client = new ChatClient(daemon.url(), null);
            answer[0] = "200 " + items().getJSONObject(0);
            client.shelveSession("claude-work:u1", noting(i -> "shelved " + i.title));
            FakeDaemon.until(() -> answers.size() == 1);
            answer[0] = "200 {\"id\":\"claude-work:u1\",\"agent\":\"claude\",\"paneId\":\"%7\"}";
            client.resumeShelved("claude-work:u1", noting(s -> "opened " + s.paneId));
            FakeDaemon.until(() -> answers.size() == 2);
            answer[0] = "204 ";
            client.removeShelved("claude-work:u1", noting(v -> "removed"));
            FakeDaemon.until(() -> answers.size() == 3);
            answer[0] = "409 It is not certain which conversation this is";
            client.shelveSession("claude-work:u1", noting(i -> "?"));
            FakeDaemon.until(() -> answers.size() == 4);
            answer[0] = "404 ";
            client.shelveSession("claude-work:u1", noting(i -> "?"));
            FakeDaemon.until(() -> answers.size() == 5);
            assertEquals(Arrays.asList("shelved Rework the login page", "opened %7", "removed",
                "error It is not certain which conversation this is",
                "error this host's daemon does not support it yet (HTTP 404)"), answers);
            assertEquals("POST /v1/sessions/claude-work%3Au1/shelve {}", daemon.requests.get(0));
            assertEquals("POST /v1/shelf/claude-work%3Au1/resume {}", daemon.requests.get(1));
            assertEquals("DELETE /v1/shelf/claude-work%3Au1", daemon.requests.get(2));
        }
    }

    // ---- the list

    /** The sheet with a hub that the test changes. */
    private static final class Env implements ChatConversationsSheet.Listener, ChatConversationsSheet.LiveSource {
        final List<String> events = new ArrayList<>();
        final ChatUndoStack<ChatConversationsSheet.UndoItem> stack = new ChatUndoStack<>();
        List<ChatModels.Session> sessions = new ArrayList<>();
        List<ChatShelf.Item> shelf = new ArrayList<>();
        boolean canShelve = true;
        Runnable changed;
        java.util.function.Consumer<ChatShelf.Item> shelving;
        ChatConversationsSheet.ResumeCallback opening;
        AppCompatDialog dialog;

        void open(String style) {
            Context base = Robolectric.buildActivity(Activity.class).setup().get();
            Context context = new ContextThemeWrapper(base, R.style.Theme_TermuxApp_DayNight_NoActionBar);
            dialog = ChatConversationsSheet.show(context, sessions, "", "devbox", true,
                Arrays.asList(new ChatConversationsSheet.TermuxSessionEntry("t1", 1, "devbox", true),
                    new ChatConversationsSheet.TermuxSessionEntry("t2", 2, "~/projects", false)), null, style, this);
            idle();
            lay();
        }

        void lay() {
            View decor = decor();
            float d = decor.getResources().getDisplayMetrics().density;
            decor.measure(View.MeasureSpec.makeMeasureSpec(Math.round(390 * d), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(Math.round(844 * d), View.MeasureSpec.EXACTLY));
            decor.layout(0, 0, decor.getMeasuredWidth(), decor.getMeasuredHeight());
        }

        View decor() {
            return dialog.getWindow().getDecorView();
        }

        void change() {
            changed.run();
            idle();
            lay();
        }

        static void idle() {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(900));
        }

        @Override public boolean canShelve(@NonNull ChatModels.Session session) { return canShelve; }
        @Override public void onShelveSession(@NonNull ChatModels.Session s,
                                              @NonNull java.util.function.Consumer<ChatShelf.Item> done) {
            events.add("shelve " + s.id);
            shelving = done;
        }
        @Override public void onUnshelve(@NonNull ChatShelf.Item item,
                                         @NonNull ChatConversationsSheet.ResumeCallback callback) {
            events.add("unshelve " + item.id);
            opening = callback;
        }
        @Override public void onRemoveShelved(@NonNull ChatShelf.Item item) { events.add("remove " + item.id); }
        @Override public void onSelect(@NonNull ChatModels.Session s) { }
        @Override public void onNewSession() { }
        @Override public void onSelectTermuxSession(@NonNull String handle) { }
        @Override public void onSwitchSession() { }
        @Override public void onReturnToTerminal() { }
        @Override public void onCloseSession(@NonNull ChatModels.Session s,
                                             @NonNull ChatConversationsSheet.CloseCallback cb) {
            events.add("close " + s.id);
        }
        @Override public void onMoveSession(@NonNull ChatReorder.Result move,
                                            @NonNull ChatConversationsSheet.MoveCallback cb) { }
        @NonNull @Override public ChatUndoStack<ChatConversationsSheet.UndoItem> undoStack() { return stack; }
        @Override public void onUndoAll(@NonNull List<ChatConversationsSheet.UndoItem> items) {
            for (ChatConversationsSheet.UndoItem i : items) events.add("undo " + i.shelved.id);
        }
        @Override public void onUndoHandoff() { events.add("handoff"); }
        @Override public ChatConversationsSheet.LiveSource liveSource() { return this; }
        @NonNull @Override public Map<String, List<ChatModels.Session>> snapshot() {
            Map<String, List<ChatModels.Session>> all = new LinkedHashMap<>();
            all.put("unix:///tmp/tpp-chatd-devbox.sock", sessions);
            return all;
        }
        @NonNull @Override public List<ChatShelf.Item> shelf() { return shelf; }
        @NonNull @Override public Runnable subscribe(@NonNull Runnable onChanged) {
            changed = onChanged;
            return () -> changed = () -> { };
        }
    }

    private static Env env() throws Exception {
        Env env = new Env();
        env.sessions = new ArrayList<>(Arrays.asList(session("docs-site", "done", null), session("api-server", "working", null)));
        for (ChatShelf.Item i : ChatShelf.parse(items())) env.shelf.add(i.withEndpoint("devbox", "unix:///tmp/tpp-chatd-devbox.sock"));
        return env;
    }

    static View find(View root, String text) {
        if (root.getVisibility() != View.VISIBLE) return null;
        if (root instanceof TextView && text.contentEquals(((TextView) root).getText())) return root;
        if (root.getContentDescription() != null && root.getContentDescription().toString().startsWith(text)) return root;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) {
            View found = find(((ViewGroup) root).getChildAt(i), text);
            if (found != null) return found;
        }
        return null;
    }

    private static View swipeRow(View view) {
        while (!(view instanceof ChatSwipeRow)) view = (View) view.getParent();
        return view;
    }

    /** Holds a row and lets go after moving by {@code dy}. */
    private static void hold(View view, float dy) {
        View row = swipeRow(view);
        row.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 40, 20, 0));
        Env.idle();
        if (dy != 0) row.dispatchTouchEvent(MotionEvent.obtain(0, 600, MotionEvent.ACTION_MOVE, 40, 20 + dy, 0));
        row.dispatchTouchEvent(MotionEvent.obtain(0, 700, MotionEvent.ACTION_UP, 40, 20 + dy, 0));
        Env.idle();
    }

    private static PopupWindow popup() {
        return Shadows.shadowOf(RuntimeEnvironment.getApplication()).getLatestPopupWindow();
    }

    @Test
    public void theSectionIsFoldedAtFirstAndRemembersItsState() throws Exception {
        Env env = env();
        env.open("bottom");
        assertNull(find(env.decor(), "Rework the login page"));
        find(env.decor(), "Shelf, 2 conversations").performClick();
        assertNotNull(find(env.decor(), "Rework the login page, ~/projects/shop"));
        assertNotNull(find(env.decor(), "2 h"));
        assertNotNull(find(env.decor(), "Pinned, Import the old photos"));
        Env again = env();
        again.open("sidebar-left");
        assertNotNull(find(again.decor(), "Rework the login page"));
        again.shelf = new ArrayList<>();
        again.change();
        assertNull("nothing on it: no section", find(again.decor(), "Shelf,"));
        assertNull(find(again.decor(), "Rework the login page"));
    }

    @Test
    public void aTapOpensOnceAndAFailureGivesTheRowBack() throws Exception {
        ChatShelf.setOpen(RuntimeEnvironment.getApplication(), true);
        Env env = env();
        env.open("bottom");
        find(env.decor(), "Rework the login page").performClick();
        find(env.decor(), "Rework the login page").performClick();
        assertEquals(Collections.singletonList("unshelve claude-work:u1"), env.events);
        View row = find(env.decor(), "Rework the login page, Opening");
        assertNotNull(row);
        assertFalse(row.isEnabled());
        env.change();
        assertNotNull("a change of the list keeps it", find(env.decor(), "Rework the login page, Opening"));
        env.opening.onFailed("gone");
        assertNotNull(find(env.decor(), "Rework the login page, ~/projects/shop"));
        find(env.decor(), "Rework the login page").performClick();
        env.opening.onResumed(session("new", "idle", null));
        assertFalse(env.dialog.isShowing());
    }

    @Test
    public void aLongPressOnTheShelfOffersBoth() throws Exception {
        ChatShelf.setOpen(RuntimeEnvironment.getApplication(), true);
        Env env = env();
        env.open("bottom");
        find(env.decor(), "Import the old photos").getParent();
        View row = find(env.decor(), "Pinned, Import the old photos");
        row.performLongClick();
        find(popup().getContentView(), "Remove from the shelf").performClick();
        assertFalse(popup().isShowing());
        row.performLongClick();
        find(popup().getContentView(), "Unshelve").performClick();
        assertEquals(Arrays.asList("remove codex:u2", "unshelve codex:u2"), env.events);
    }

    @Test
    public void aHeldConversationIsShelvedAndCanComeBack() throws Exception {
        Env env = env();
        env.open("bottom");
        hold(find(env.decor(), "docs-site"), 0);
        find(popup().getContentView(), "Shelve").performClick();
        assertEquals(Collections.singletonList("shelve docs-site"), env.events);
        assertNotNull("it stays until the host closed it", find(env.decor(), "docs-site"));
        env.shelving.accept(env.shelf.get(0));
        Env.idle();
        env.lay();
        assertNull(find(env.decor(), "docs-site"));
        assertNotNull(find(env.decor(), "Shelved docs-site"));
        // The host's list says so too, and once more when it is opened again
        List<ChatModels.Session> before = env.sessions;
        env.sessions = Collections.singletonList(before.get(1));
        env.change();
        find(env.decor(), "Undo").performClick();
        assertEquals("undo claude-work:u1", env.events.get(1));
        env.sessions = before;
        env.change();
        assertNotNull(find(env.decor(), "docs-site"));
        assertNotNull(find(env.decor(), "2"));
    }

    @Test
    public void anOlderDaemonOffersOnlyClose() throws Exception {
        Env env = env();
        env.canShelve = false;
        env.open("bottom");
        hold(find(env.decor(), "docs-site"), 0);
        assertNull(find(popup().getContentView(), "Shelve"));
        find(popup().getContentView(), "Close").performClick();
        Env.idle();
        assertEquals(Collections.singletonList("close docs-site"), env.events);
    }

    @Test
    public void whatMovesStaysInSightAndIsLeftAlone() throws Exception {
        Env env = env();
        env.shelf.add(ChatMovingTest.shelved("Tidy the backups"));
        env.sessions.get(0).moving = ChatMovingTest.moving("copying");
        env.open("bottom");
        assertNull("the shelf is folded", find(env.decor(), "Rework the login page"));
        View row = find(env.decor(), "Tidy the backups, Moving to build, 25%");
        assertNotNull(row);
        row.performClick();
        row.performLongClick();
        assertTrue("it is not opened", env.events.isEmpty());
        assertNull("nothing to ask without the gateway", popup());
        assertNotNull(find(env.decor(), "docs-site, Moving to build, 25%"));
        hold(find(env.decor(), "docs-site"), 0);
        assertNull("its host would refuse both", popup());
        env.sessions = new ArrayList<>(Arrays.asList(session("docs-site", "done", null), env.sessions.get(1)));
        env.change();
        assertNull("the move is over", find(env.decor(), "docs-site, Moving"));
    }

    @Test
    public void aHeadingFoldsItsConversationsAndTheAppRemembersIt() throws Exception {
        Env env = env();
        env.sessions.add(session("photos", "done", null).withEndpoint("attic", "unix:///tmp/tpp-chatd-devbox.sock"));
        env.open("bottom");
        assertNotNull(find(env.decor(), "docs-site"));
        find(env.decor(), "devbox").performClick();
        env.lay();
        assertNull(find(env.decor(), "docs-site"));
        assertNotNull("the other host stays", find(env.decor(), "photos"));
        assertNotNull(find(env.decor(), "devbox · 2"));
        assertNotNull("all of them count", find(env.decor(), "3"));
        // A search looks into it
        find(env.decor(), "Search conversations").performClick();
        EditText search = env.decor().findViewWithTag("search");
        search.setText("docs");
        assertNotNull(find(env.decor(), "docs-site"));
        assertNull(find(env.decor(), "photos"));
        search.setText("");
        assertNull(find(env.decor(), "docs-site"));
        // A conversation that comes stays hidden with the others
        env.sessions.add(session("new-one", "done", null));
        env.change();
        assertNull(find(env.decor(), "new-one"));
        assertNotNull(find(env.decor(), "devbox · 3"));
        env.dialog.dismiss();
        Env again = env();
        again.sessions.add(session("photos", "done", null).withEndpoint("attic", "unix:///tmp/tpp-chatd-devbox.sock"));
        again.open("bottom");
        assertNull("remembered", find(again.decor(), "docs-site"));
        find(again.decor(), "devbox · 2").performClick();
        assertNotNull(find(again.decor(), "docs-site"));
    }

    @Test
    public void aRowThatWasMovedOpensNoMenu() throws Exception {
        Env env = env();
        env.open("bottom");
        hold(find(env.decor(), "docs-site"), 120);
        assertNull(popup());
    }

    @Test
    public void theSearchFindsWhatIsOnTheShelf() throws Exception {
        Env env = env();
        env.open("bottom");
        find(env.decor(), "Search conversations").performClick();
        EditText search = env.decor().findViewWithTag("search");
        search.setText("photos");
        assertNotNull(find(env.decor(), "Pinned, Import the old photos"));
        assertNull(find(env.decor(), "Rework the login page"));
        assertNull(find(env.decor(), "No conversation matches"));
        search.setText("nothing like it");
        assertNotNull(find(env.decor(), "No conversation matches"));
        search.setText("");
        assertNull("folded as before", find(env.decor(), "Import the old photos"));
    }

    @Test public void screenshotsDark() throws Exception { screenshots("dark"); }

    @Test
    @Config(qualifiers = "w390dp-h844dp-notnight-xhdpi")
    public void screenshotsLight() throws Exception { screenshots("light"); }

    private void screenshots(String theme) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        Env moving = env();
        moving.shelf.add(ChatMovingTest.shelved("Tidy the backups"));
        moving.sessions.get(0).moving = ChatMovingTest.moving("copying");
        moving.sessions.add(session("photos", "done", null).withEndpoint("attic", "unix:///tmp/tpp-chatd-devbox.sock"));
        moving.open("bottom");
        draw(moving, dir, "moving-" + theme);
        find(moving.decor(), "devbox").performClick();
        moving.lay();
        draw(moving, dir, "part-folded-" + theme);
        find(moving.decor(), "devbox · 2").performClick();
        moving.dialog.dismiss();
        Env env = env();
        env.open("bottom");
        draw(env, dir, "folded-" + theme);
        find(env.decor(), "Shelf, 2 conversations").performClick();
        env.lay();
        draw(env, dir, "open-" + theme);
        find(env.decor(), "Rework the login page").performClick();
        env.shelving = null;
        env.stack.pushShelved("docs-site", new ChatConversationsSheet.UndoItem(env.sessions.get(0), env.shelf.get(0), null));
        env.lay();
        draw(env, dir, "opening-" + theme);
        hold(find(env.decor(), "docs-site"), 0);
        View menu = popup().getContentView();
        Bitmap bitmap = Bitmap.createBitmap(Math.max(1, menu.getMeasuredWidth()), Math.max(1, menu.getMeasuredHeight()),
            Bitmap.Config.ARGB_8888);
        menu.layout(0, 0, menu.getMeasuredWidth(), menu.getMeasuredHeight());
        menu.draw(new Canvas(bitmap));
        save(bitmap, dir, "menu-" + theme);
    }

    private static void draw(Env env, String dir, String name) throws Exception {
        View decor = env.decor();
        Bitmap bitmap = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(name.endsWith("dark") ? 0xFF0A080C : 0xFF9C98A0);
        decor.draw(canvas);
        save(bitmap, dir, name);
    }

    private static void save(Bitmap bitmap, String dir, String name) throws Exception {
        try (FileOutputStream out = new FileOutputStream(new File(dir, "shelf-" + name + ".png"))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
