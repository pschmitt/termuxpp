package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.view.ContextThemeWrapper;

import com.termux.R;
import com.termux.app.chat.ChatModels;
import com.termux.app.chat.ChatMovingTest;
import com.termux.app.chat.ChatShelf;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/** The list and rail sidebars, with made-up data; {@code TPP_SCREENSHOTS} is where the pictures go. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w390dp-h844dp-night-xhdpi")
public class SidebarViewTest {
    private final List<String> events = new ArrayList<>();
    private Runnable failed;

    private final SidebarView.Listener listener = new SidebarView.Listener() {
        @Override public void onRow(@NonNull SidebarModel.Row row) { events.add("row " + row.name); }
        @Override public void onAllow(@NonNull SidebarModel.Row row, @NonNull ChatModels.QuickOption option,
                                      @NonNull Runnable onFailed) {
            events.add("allow " + row.name + " " + option.value);
            failed = onFailed;
        }
        @Override public void onTerminal(@NonNull String handle) { events.add("terminal " + handle); }
        @Override public void onTerminalActions(@NonNull String handle) { events.add("actions " + handle); }
        @Override public void onNewSession(boolean named) { events.add("session"); }
        @Override public void onNewWindow(@NonNull String handle) { events.add("window " + handle); }
        @Override public void onNewConversation() { events.add("conversation"); }
        @Override public void onUnshelve(@NonNull ChatShelf.Item item, @NonNull Runnable onFailed) {
            events.add("unshelve " + item.title);
            failed = onFailed;
        }
        @Override public void onRemoveShelved(@NonNull ChatShelf.Item item) { events.add("remove " + item.title); }
        @Override public void onSettings() { events.add("settings"); }
        @Override public void onShowChat(boolean chat) { events.add("chat " + chat); }
    };

    private static Context context() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    private static final long NOW = System.currentTimeMillis();

    private static SidebarModel model(boolean chat, List<ChatModels.Session> agents) throws Exception {
        long[] minutes = {3, 1, 48, 60 * 9, 0};
        for (int i = 0; i < agents.size(); i++) agents.get(i).stateSinceMs = NOW - minutes[i] * 60_000;
        return SidebarModel.build(SidebarModelTest.terminals(), agents, java.util.Collections.emptySet(), chat, chat ? agents.get(0) : null, "Session %1$d");
    }

    private SidebarView view(boolean rail, boolean right, boolean chat) throws Exception {
        return view(rail, right, chat, null);
    }

    private SidebarView view(boolean rail, boolean right, boolean chat, Integer accent) throws Exception {
        SidebarView view = new SidebarView(context(), rail, right, accent, listener);
        view.bind(model(chat, SidebarModelTest.agents()));
        lay(view, rail);
        return view;
    }

    private static void lay(View view, boolean rail) {
        float d = view.getResources().getDisplayMetrics().density;
        view.measure(View.MeasureSpec.makeMeasureSpec(Math.round(SidebarView.widthDp(rail, 390) * d), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(Math.round(844 * d), View.MeasureSpec.EXACTLY));
        view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
    }

    private static View find(View root, String text) {
        if (root.getVisibility() != View.VISIBLE) return null;
        if (root instanceof TextView && (text.contentEquals(((TextView) root).getText())
            || text.endsWith(" · ") && ((TextView) root).getText().toString().startsWith(text))) return root;
        if (root.getContentDescription() != null && root.getContentDescription().toString().startsWith(text)) return root;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) {
            View found = find(((ViewGroup) root).getChildAt(i), text);
            if (found != null) return found;
        }
        return null;
    }

    @Test
    public void anAnswerIsSentOnceAndCanBeRepeatedWhenItFailed() throws Exception {
        SidebarView view = view(false, false, true);
        View allow = find(view, "Approve");
        assertNotNull(allow);
        allow.performClick();
        assertEquals(1, events.size());
        assertTrue(events.get(0), events.get(0).startsWith("allow api-server"));
        assertFalse(allow.isEnabled());
        assertEquals("Sent", ((TextView) allow).getText().toString());
        view.bind(model(true, SidebarModelTest.agents()));
        assertFalse("Still the same question", allow.isEnabled());
        failed.run();
        assertTrue(allow.isEnabled());
        find(view, "Open").performClick();
        assertEquals("row api-server", events.get(1));
    }

    @Test
    public void progressChangesTheRowInPlace() throws Exception {
        SidebarView view = view(false, false, true);
        View row = find(view, "chat-panels, ");
        assertNotNull(row);
        List<ChatModels.Session> agents = new ArrayList<>(SidebarModelTest.agents());
        agents.set(0, SidebarModelTest.agent("devbox", "@1", "claude", "chat-panels", "working", "412 tests passed", null));
        view.bind(model(true, agents));
        assertSame(row, find(view, "chat-panels, "));
        assertNotNull(find(view, "412 tests passed"));
        row.performClick();
        assertEquals("row chat-panels", events.get(0));
        row.performLongClick();
        assertEquals("actions t1", events.get(1));
    }

    @Test
    public void rowsStayWhileAFingerIsDown() throws Exception {
        SidebarView view = view(false, false, true);
        view.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 5, 5, 0));
        view.bind(model(true, SidebarModelTest.agents().subList(0, 1)));
        assertNotNull(find(view, "Finished, the links are fixed"));
        view.dispatchTouchEvent(MotionEvent.obtain(0, 9, MotionEvent.ACTION_CANCEL, 5, 5, 0));
        // Detached views keep posted work until they are attached
        FrameLayout root = new FrameLayout(context());
        org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().get().setContentView(root);
        root.addView(view);
        ShadowLooper.idleMainLooper();
        assertNull(find(view, "Finished, the links are fixed"));
    }

    @Test
    public void theRailShowsTheChosenTerminal() throws Exception {
        SidebarView view = view(true, false, false);
        assertNotNull(find(view, "dotfiles"));
        find(view, "pi").performClick();
        assertNull(find(view, "dotfiles"));
        assertNotNull(find(view, "backup-check"));
        find(view, "New window").performClick();
        assertEquals("window t2", events.get(0));
        find(view, "~/projects").performClick();
        assertEquals("A terminal without windows opens at once", "terminal t3", events.get(1));
        view.reset();
        view.bind(model(false, SidebarModelTest.agents()));
        assertNotNull(find(view, "dotfiles"));
    }

    @Test
    public void newMeansAConversationInChatAndASessionInTheTerminal() throws Exception {
        find(view(false, false, true), "New conversation").performClick();
        find(view(false, false, false), context().getString(R.string.action_new_session)).performClick();
        ArrayList<View> found = new ArrayList<>();
        view(false, false, true).findViewsWithText(found, "Terminal", View.FIND_VIEWS_WITH_TEXT);
        // The heading of the windows comes first
        assertEquals(2, found.size());
        found.get(1).performClick();
        assertEquals(java.util.Arrays.asList("conversation", "session", "chat false"), events);
    }

    @Test
    public void chatsAreGroupedByStateAndWindowsFolded() throws Exception {
        SidebarView view = view(false, false, true);
        String[] order = {"Needs you, 1", "api-server", "Working, 2", "chat-panels, devbox, ", "photo-import, nas, ",
            "Done, 1", "docs-site, devbox, ", "Idle, 1", "backup-check, pi, ", "On this device, 1", "~/projects", "Terminals, 3"};
        int last = -1;
        for (String text : order) {
            View at = find(view, text);
            assertNotNull(text, at);
            while (at.getParent() instanceof View && !(at.getParent().getParent() instanceof android.widget.ScrollView)) at = (View) at.getParent();
            assertTrue(text, at.getTop() >= last);
            last = at.getTop();
        }
        assertNull("no empty groups", find(view, "Failed"));
        assertNotNull(find(view, "9 h"));
        assertNotNull("The card names its host", find(view, "devbox"));
        assertNull(find(view, "dotfiles"));
        find(view, "Terminals, 3").performClick();
        assertNotNull(find(view, "dotfiles"));
        find(view, "Terminals, 3").performClick();
        assertNull(find(view, "dotfiles"));
    }

    @Test
    public void aStateFoldsWithItsCards() throws Exception {
        SidebarView view = view(false, false, true);
        find(view, "Needs you, 1").performClick();
        assertNull(find(view, "Approve"));
        find(view, "Working, 2").performClick();
        assertNull(find(view, "chat-panels, "));
        assertNotNull(find(view, "docs-site, "));
        SidebarView next = view(false, false, true);
        assertNull("remembered", find(next, "Approve"));
        find(next, "Needs you, 1").performClick();
        find(next, "Working, 2").performClick();
        assertNotNull(find(next, "Approve"));
    }

    @Test
    public void aRowGoesToItsNewStateAndTheOthersStay() throws Exception {
        SidebarView view = view(false, false, true);
        View panels = find(view, "chat-panels, ");
        View docs = find(view, "docs-site, ");
        View heading = find(view, "Working, 2");
        List<ChatModels.Session> agents = new ArrayList<>(SidebarModelTest.agents());
        agents.set(4, SidebarModelTest.agent("nas", "@7", "agy", "photo-import", "done", "Sorted 214 photos", null));
        view.bind(model(true, agents));
        lay(view, false);
        assertSame(panels, find(view, "chat-panels, "));
        assertSame(docs, find(view, "docs-site, "));
        assertSame(heading, find(view, "Working, 1"));
        assertTrue(find(view, "photo-import, ").getTop() > find(view, "Done, 2").getTop());
    }

    @Test
    public void theTerminalSidebarGroupsAgentsTooAndKeepsTheTerminals() throws Exception {
        SidebarView view = view(false, false, false);
        for (String text : new String[] {"Needs you, 1", "Working, 1", "Done, 1", "Idle, 1", "devbox, 2", "pi, 1", "Other terminals, 1"})
            assertNotNull(text, find(view, text));
        assertNotNull("an agent names its terminal", find(view, "backup-check, pi, "));
        assertTrue(find(view, "chat-panels, devbox, ").isSelected());
        assertNotNull(find(view, "dotfiles, "));
        find(view, "backup-check, pi, ").performClick();
        find(view, "devbox, 2").performLongClick();
        assertEquals(java.util.Arrays.asList("row backup-check", "actions t1"), events);
    }

    @Test
    public void aDarkAccentKeepsTheChosenButtonReadable() throws Exception {
        int text = context().getColor(R.color.ui_on_surface);
        SidebarView view = view(false, false, true, 0xFF6E48AA);
        assertTrue(view.hasAccent(0xFF6E48AA));
        assertFalse(view.hasAccent(null));
        assertEquals(text, ((TextView) find(view, "Chat")).getCurrentTextColor());
        assertEquals("A light accent is readable itself", 0xFFD8B4FE,
            ((TextView) find(view(false, false, true, 0xFFD8B4FE), "Chat")).getCurrentTextColor());
        // Not chosen, it is muted as usual
        view.bind(model(false, SidebarModelTest.agents()));
        assertEquals(context().getColor(R.color.ui_on_surface_variant),
            ((TextView) find(view, "Chat")).getCurrentTextColor());
    }

    private static List<ChatShelf.Item> shelf() throws Exception {
        List<ChatShelf.Item> items = new ArrayList<>();
        String[] hosts = {"devbox", "attic"};
        for (ChatShelf.Item item : ChatShelf.parse(new org.json.JSONArray("[{'id':'claude:s1','agent':'claude',"
            + "'title':'Rework the login page','cwd':'/home/me/projects/shop','shelvedAt':" + (NOW / 1000 - 7200) + "},"
            + "{'id':'codex:s2','agent':'codex','title':'Import the old photos','cwd':'/home/me/photos','shelvedAt':"
            + (NOW / 1000 - 200000) + "}]"))) {
            items.add(item.withEndpoint(hosts[items.size()], "e"));
        }
        return items;
    }

    @Test
    public void theShelfIsAfterTheConversationsAndFolded() throws Exception {
        SidebarView view = view(false, false, true);
        assertNull("empty: no section", find(view, "Shelf,"));
        view.bind(model(true, SidebarModelTest.agents()).withShelf(shelf()));
        lay(view, false);
        View header = find(view, "Shelf, 2 conversations");
        assertTrue(header.getTop() > find(view, "backup-check, pi, ").getTop());
        assertTrue(header.getTop() < find(view, "Terminals, 3").getTop());
        assertNull(find(view, "Rework the login page"));
        header.performClick();
        assertNotNull(find(view, "Rework the login page, devbox, ~/projects/shop"));
        find(view, "Rework the login page").performClick();
        find(view, "Rework the login page").performClick();
        assertEquals(java.util.Collections.singletonList("unshelve Rework the login page"), events);
        assertNotNull(find(view, "Rework the login page, devbox, Opening"));
        failed.run();
        assertNotNull(find(view, "Rework the login page, devbox, ~/projects/shop"));
        view.bind(model(false, SidebarModelTest.agents()).withShelf(shelf()));
        assertNull("not among the terminals", find(view, "Shelf,"));
    }

    @Test
    public void theRailShowsTheShelfOfTheChosenHost() throws Exception {
        ChatShelf.setOpen(RuntimeEnvironment.getApplication(), true);
        SidebarView view = new SidebarView(context(), true, false, null, listener);
        view.bind(model(true, SidebarModelTest.agents()).withShelf(shelf()));
        lay(view, true);
        assertNotNull(find(view, "Rework the login page"));
        assertNull(find(view, "Import the old photos"));
        find(view, "attic").performClick();
        assertNull(find(view, "Rework the login page"));
        assertNotNull("a host with nothing but a shelf", find(view, "Import the old photos"));
    }

    /** One conversation that copies, and one that still has a question open. */
    private static List<ChatModels.Session> movingAgents() throws Exception {
        List<ChatModels.Session> agents = new ArrayList<>(SidebarModelTest.agents());
        for (ChatModels.Session s : agents) {
            if (s.displayName().equals("chat-panels")) s.moving = ChatMovingTest.moving("copying");
            if (s.displayName().equals("api-server")) s.moving = ChatMovingTest.moving("waiting");
        }
        return agents;
    }

    @Test
    public void aRowTellsOfItsMove() throws Exception {
        SidebarView view = view(false, false, true);
        assertNull(find(view, "Moving to build, 25%"));
        view.bind(model(true, movingAgents()));
        assertNotNull(find(view, "Moving to build, 25%"));
        assertNotNull("the question can still be answered", find(view, "Approve"));
        assertNotNull(find(view, "Waiting for the agent to finish its turn"));
        List<ChatModels.Session> agents = movingAgents();
        for (ChatModels.Session s : agents) if (s.displayName().equals("api-server")) s.moving = ChatMovingTest.moving("starting");
        view.bind(model(true, agents));
        assertNull("not any more", find(view, "Approve"));
        assertNotNull(find(view, "Starting on build"));
        view.bind(model(true, SidebarModelTest.agents()));
        assertNull(find(view, "Moving to build, 25%"));
        assertNull(find(view, "Starting on build"));
        SidebarView windows = view(false, false, false);
        windows.bind(model(false, movingAgents()));
        assertNotNull("the windows of a terminal too", find(windows, "Moving to build, 25%"));
    }

    @Test
    public void aHeadingFoldsItsPartAndTheAppRemembersIt() throws Exception {
        SidebarView view = view(false, false, false);
        int rows = labels(view);
        View heading = find(view, "Other terminals");
        assertNotNull(heading);
        heading.performClick();
        assertTrue(labels(view) < rows);
        SidebarView again = view(false, false, false);
        assertEquals("remembered", labels(view), labels(again));
        find(again, "Other terminals").performClick();
        assertEquals(rows, labels(again));
        SidebarView chat = view(false, false, true);
        find(chat, "Terminals, 3").performClick();
        SidebarView next = view(false, false, true);
        assertEquals("the windows without an agent too", labels(chat), labels(next));
        find(next, "Terminals, 3").performClick();
    }

    private static int labels(View root) {
        if (root.getVisibility() != View.VISIBLE) return 0;
        int n = root instanceof TextView ? 1 : 0;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) n += labels(((ViewGroup) root).getChildAt(i));
        return n;
    }

    @Test public void screenshotsDark() throws Exception { screenshots("dark"); }

    @Test
    @Config(qualifiers = "w390dp-h844dp-notnight-xhdpi")
    public void screenshotsLight() throws Exception { screenshots("light"); }

    private void screenshots(String theme) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        for (boolean rail : new boolean[] {false, true}) for (boolean chat : new boolean[] {false, true})
            draw(view(rail, false, chat, chat ? 0xFF6E48AA : null), false, dir, (rail ? "rail" : "list") + (chat ? "-chat-" : "-terminal-") + theme);
        SidebarView open = view(false, false, true);
        find(open, "Terminals, 3").performClick();
        lay(open, false);
        draw(open, false, dir, "open-chat-" + theme);
        SidebarView shelved = view(false, false, true);
        for (boolean unfolded : new boolean[] {false, true}) {
            ChatShelf.setOpen(RuntimeEnvironment.getApplication(), unfolded);
            shelved.bind(model(true, SidebarModelTest.agents()).withShelf(shelf()));
            lay(shelved, false);
            draw(shelved, false, dir, "shelf-" + (unfolded ? "open-" : "folded-") + theme);
        }
        ChatShelf.setOpen(RuntimeEnvironment.getApplication(), false);
        SidebarView moving = view(false, false, true);
        List<ChatShelf.Item> items = new ArrayList<>(shelf());
        items.add(ChatMovingTest.shelved("Tidy the backups"));
        moving.bind(model(true, movingAgents()).withShelf(items));
        lay(moving, false);
        draw(moving, false, dir, "moving-chat-" + theme);
        SidebarView windows = view(false, false, false);
        windows.bind(model(false, movingAgents()));
        lay(windows, false);
        draw(windows, false, dir, "moving-terminal-" + theme);
        find(windows, "Other terminals").performClick();
        lay(windows, false);
        draw(windows, false, dir, "folded-terminal-" + theme);
        find(windows, "Other terminals").performClick();
        draw(view(true, true, true), true, dir, "rail-right-chat-" + theme);
    }

    private static void draw(View view, boolean right, String dir, String name) throws Exception {
        float d = view.getResources().getDisplayMetrics().density;
        Bitmap bitmap = Bitmap.createBitmap(Math.round(390 * d), Math.round(844 * d), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(name.endsWith("dark") ? 0xFF0A080C : 0xFF9C98A0);
        if (right) canvas.translate(bitmap.getWidth() - view.getWidth(), 0);
        view.draw(canvas);
        try (FileOutputStream out = new FileOutputStream(new File(dir, "sidebar-" + name + ".png"))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
