package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDialog;
import androidx.appcompat.view.ContextThemeWrapper;

import com.termux.R;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** What the conversation list shows, with made-up data; {@code TPP_SCREENSHOTS} is where the pictures go. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w390dp-h844dp-night-xhdpi")
public class ChatConversationsLookTest {
    private final List<String> events = new ArrayList<>();

    private static ChatModels.Session session(String host, String agent, String name, int index, String state,
                                              String snippet, int minutes) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject().put("id", name).put("agent", agent)
            .put("tmuxSession", "$1").put("windowId", "@" + index).put("windowIndex", index).put("windowName", name)
            .put("paneId", "%" + index).put("cwd", "/home/me/" + name).put("state", state).put("lastSnippet", snippet)
            .put("since", System.currentTimeMillis() - minutes * 60_000L - 1000))
            .withEndpoint(host, "unix:///tmp/tpp-chatd-" + host + ".sock");
    }

    private AppCompatDialog open(String style, List<ChatModels.Session> sessions) {
        Context base = Robolectric.buildActivity(Activity.class).setup().get();
        Context context = new ContextThemeWrapper(base, R.style.Theme_TermuxApp_DayNight_NoActionBar);
        AppCompatDialog dialog = ChatConversationsSheet.show(context, sessions, "chat-panels", "devbox", true,
            Arrays.asList(new ChatConversationsSheet.TermuxSessionEntry("t1", 1, "devbox", true),
                new ChatConversationsSheet.TermuxSessionEntry("t2", 2, "~/projects", false)), null, style,
            new ChatConversationsSheet.Listener() {
                @Override public void onSelect(@NonNull ChatModels.Session s) { events.add("chat " + s.id); }
                @Override public void onNewSession() { events.add("new"); }
                @Override public void onSelectTermuxSession(@NonNull String handle) { events.add("terminal " + handle); }
                @Override public void onSwitchSession() { }
                @Override public void onReturnToTerminal() { events.add("return"); }
                @Override public void onCloseSession(@NonNull ChatModels.Session s,
                                                     @NonNull ChatConversationsSheet.CloseCallback cb) { }
                @Override public void onMoveSession(@NonNull ChatReorder.Result move,
                                                    @NonNull ChatConversationsSheet.MoveCallback cb) { }
                @NonNull @Override public ChatUndoStack<ChatConversationsSheet.UndoItem> undoStack() {
                    return new ChatUndoStack<>();
                }
                @Override public void onUndoAll(@NonNull List<ChatConversationsSheet.UndoItem> items) { }
                @Override public void onUndoHandoff() { }
            });
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
        return dialog;
    }

    private static List<ChatModels.Session> sessions() throws Exception {
        return Arrays.asList(session("devbox", "claude", "chat-panels", 1, "working", "Running the tests", 3),
            session("devbox", "codex", "api-server", 2, "waiting", "Shall I push this to main?", 1),
            session("devbox", "opencode", "docs-site", 3, "done", "Finished, the links are fixed", 48),
            session("pi", "claude", "backup-check", 1, "idle", "Last night's backup is complete", 540));
    }

    private static View find(View root, String text) {
        if (root.getVisibility() != View.VISIBLE) return null;
        if (root instanceof TextView && text.contentEquals(((TextView) root).getText())) return root;
        if (root.getContentDescription() != null && root.getContentDescription().toString().startsWith(text)) return root;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) {
            View found = find(((ViewGroup) root).getChildAt(i), text);
            if (found != null) return found;
        }
        return null;
    }

    private static View decor(AppCompatDialog dialog) {
        return dialog.getWindow().getDecorView();
    }

    @Test
    public void rowsSayWhatTheAgentSaidAndWhichOneIsShown() throws Exception {
        AppCompatDialog dialog = open("bottom", sessions());
        View shown = find(decor(dialog), "chat-panels, Running the tests");
        assertTrue(shown.isSelected());
        View other = find(decor(dialog), "docs-site, Finished, the links are fixed");
        assertFalse(other.isSelected());
        assertNotNull(find(decor(dialog), "48 min"));
        other.performClick();
        assertEquals(Collections.singletonList("chat docs-site"), events);
        assertFalse(dialog.isShowing());
    }

    @Test
    public void terminalsAreFoldedWhileThereAreConversations() throws Exception {
        View decor = decor(open("bottom", sessions()));
        assertEquals(null, find(decor, "~/projects"));
        find(decor, "2 terminals").performClick();
        find(decor, "~/projects").performClick();
        assertEquals(Collections.singletonList("terminal t2"), events);
        assertNotNull("Nothing else to choose", find(decor(open("bottom", Collections.emptyList())), "~/projects"));
    }

    @Test
    public void theBarStartsAConversationAndReturnsToTheTerminal() throws Exception {
        for (String style : new String[] {"bottom", "dialog", "sidebar-left"}) {
            events.clear();
            find(decor(open(style, sessions())), "New conversation").performClick();
            find(decor(open(style, sessions())), "Terminal").performClick();
            AppCompatDialog dialog = open(style, sessions());
            find(decor(dialog), "Chat").performClick();
            assertFalse(dialog.isShowing());
            assertEquals(style, Arrays.asList("new", "return"), events);
        }
    }

    @Test public void screenshotsDark() throws Exception { screenshots("dark"); }

    @Test
    @Config(qualifiers = "w390dp-h844dp-notnight-xhdpi")
    public void screenshotsLight() throws Exception { screenshots("light"); }

    private void screenshots(String theme) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        draw(open("bottom", sessions()), dir, "bottom-" + theme, false);
        draw(open("bottom", sessions()), dir, "open-" + theme, true);
        draw(open("sidebar-left", sessions()), dir, "sidebar-" + theme, false);
    }

    private static void draw(AppCompatDialog dialog, String dir, String name, boolean unfold) throws Exception {
        View decor = decor(dialog);
        if (unfold) find(decor, "2 terminals").performClick();
        int w = name.startsWith("sidebar") ? 656 : 780;
        for (int i = 0; i < 2; i++) {
            decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1688, View.MeasureSpec.EXACTLY));
            decor.layout(0, 0, w, 1688);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
        }
        Bitmap bitmap = Bitmap.createBitmap(780, 1688, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(name.endsWith("dark") ? 0xFF0A080C : 0xFF9C98A0);
        decor.draw(canvas);
        try (FileOutputStream out = new FileOutputStream(new File(dir, "conversations-" + name + ".png"))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    @Test
    public void pinnedConversationsComeFirst() throws Exception {
        List<ChatModels.Session> all = sessions();
        all.get(2).pinned = true;
        List<ChatModels.Session> sorted = ChatConversationsSheet.sorted(all, null);
        assertEquals("docs-site", sorted.get(0).id);
        View decor = decor(open("bottom", all));
        assertNotNull(find(decor, "Pinned, docs-site"));
    }
}
