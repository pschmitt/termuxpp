package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.view.ContextThemeWrapper;

import com.termux.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The new conversation sheet with made-up hosts; {@code TPP_SCREENSHOTS} is where the pictures go. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w390dp-h844dp-night-xhdpi")
public class ChatNewSessionViewTest {
    private final List<String> events = new ArrayList<>();
    private ChatNewSessionSheet.HostConnector.Done connecting;

    /** Answers at once, on the calling thread. */
    private static final class Daemon extends ChatClient {
        Daemon() {
            super("http://127.0.0.1:1", null);
        }

        private static ChatClient.HostAgent agent(String id, String kind, String label, String color, String... models) {
            List<ChatModels.ModelOption> options = new ArrayList<>();
            for (String m : models) options.add(new ChatModels.ModelOption(m.toLowerCase(java.util.Locale.ROOT), m));
            return new ChatClient.HostAgent(id, kind, label, null,
                color == null ? null : android.graphics.Color.parseColor(color), id, options);
        }

        @Override
        public void listAgents(@NonNull Callback<List<HostAgent>> callback) {
            callback.onSuccess(Arrays.asList(
                agent("claude", "claude", "Claude", "#f5a582", "Opus 5.6", "Fable 5.2", "Sonnet 5.6", "Haiku 5.5"),
                agent("claude-work", "claude", "Claude Work", "#af87ff", "Opus 5.6"),
                agent("claude-auto", "claude", "Claude Auto", "#5f87d7", "Auto", "Sol or Opus", "Opus 5.5", "Qwen 3.8 27B"),
                agent("codex", "codex", "Codex", "#48cdb9"),
                agent("opencode", "opencode", "OpenCode", null)));
        }

        @Override
        public void fetchUsage(@Nullable Map<String, String> commands, @NonNull Callback<Map<String, AgentUsage>> callback) {
            Map<String, AgentUsage> usage = new LinkedHashMap<>();
            usage.put("claude", new AgentUsage("claude", 42, 61, null, null, null, 3.0, "builtin"));
            usage.put("claude-work", new AgentUsage("claude-work", 8, 23, null));
            usage.put("codex", new AgentUsage("codex", null, 88, null));
            callback.onSuccess(usage);
        }

        @Override
        public void listDirs(@Nullable String path, @Nullable String query, @NonNull Callback<DirListing> callback) {
            if ("/home/me/projects/api".equals(path)) {
                callback.onSuccess(new DirListing(path, "~/projects/api", "/home/me/projects", Collections.emptyList()));
                return;
            }
            List<DirEntry> entries = new ArrayList<>();
            for (String name : new String[] {"api", "docs", "dotfiles", "scratch", "website"})
                entries.add(new DirEntry(name, "/home/me/projects/" + name, !name.equals("scratch")));
            callback.onSuccess(new DirListing("/home/me/projects", "~/projects", "/home/me", entries));
        }
    }

    private ChatNewSessionView view() {
        Context context = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
        List<ChatNewSessionSheet.HostOption> hosts = new ArrayList<>(Arrays.asList(
            new ChatNewSessionSheet.HostOption("devbox", "http://devbox", true),
            new ChatNewSessionSheet.HostOption("pi", "http://pi", true),
            new ChatNewSessionSheet.HostOption("nas", null, false)));
        ChatClient daemon = new Daemon();
        ChatNewSessionView view = new ChatNewSessionView(context, hosts, "devbox", daemon, url -> daemon,
            (host, done) -> {
                events.add("connect " + host);
                connecting = done;
            }, null, "claude", "/home/me/projects/termux-app", Collections.emptyList(), null,
            new ChatNewSessionSheet.Listener() {
                @Override
                public void onCreate(@NonNull ChatNewSessionSheet.HostOption host,
                                     @NonNull ChatNewSessionSheet.AgentOption agent, @NonNull String cwd,
                                     @Nullable String model) {
                    events.add("create " + host.name + " " + agent.id + " " + cwd + " " + model);
                }

                @Override
                public void onTerminal(@Nullable ChatNewSessionSheet.HostOption host, @NonNull String cwd) {
                    events.add("terminal " + (host == null ? "phone" : host.name + " " + cwd));
                }
            }, () -> events.add("dismiss"));
        lay(view);
        return view;
    }

    private static void lay(View view) {
        float d = view.getResources().getDisplayMetrics().density;
        view.measure(View.MeasureSpec.makeMeasureSpec(Math.round(390 * d), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(Math.round(820 * d), View.MeasureSpec.AT_MOST));
        view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
    }

    private static View find(View root, String text) {
        if (root.getVisibility() != View.VISIBLE) return null;
        if (root.isClickable()) {
            if (root.getContentDescription() != null && root.getContentDescription().toString().startsWith(text)) return root;
            if (root instanceof TextView && text.contentEquals(((TextView) root).getText())) return root;
        }
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) {
            View child = ((ViewGroup) root).getChildAt(i);
            if (root.isClickable() && child instanceof TextView && text.contentEquals(((TextView) child).getText())) return root;
            View found = find(child, text);
            if (found != null) return found;
        }
        return null;
    }

    private static void tap(View view, String text) {
        View found = find(view, text);
        assertNotNull(text, found);
        found.performClick();
        lay(view);
    }

    @Test
    public void everyAgentRowHasTheSameSizeAndALine() {
        ChatNewSessionView view = view();
        int height = find(view, "Claude, ").getHeight();
        for (String name : new String[] {"Claude, 5 h 42%, week 61%, +3% pace", "Claude Work, 5 h 8%, week 23%",
            "Claude Auto, Auto, Sol or Opus, Opus 5.5, Qwen 3.8 27B", "Codex, Week 88%", "OpenCode, No quota reported"}) {
            View row = find(view, name);
            assertNotNull(name, row);
            assertEquals(height, row.getHeight());
        }
    }

    @Test
    public void aConversationStartsWithTheChosenModel() {
        ChatNewSessionView view = view();
        tap(view, "Claude Auto, ");
        assertNull("The models of the other agent are gone", find(view, "Haiku 5.5"));
        tap(view, "Qwen 3.8 27B");
        tap(view, "Start conversation");
        assertEquals(Arrays.asList("dismiss", "create devbox claude-auto /home/me/projects/termux-app qwen 3.8 27b"), events);
    }

    @Test
    public void aTerminalNeedsNoAgent() {
        ChatNewSessionView view = view();
        tap(view, "Terminal");
        assertNull(find(view, "Claude, "));
        assertNull(find(view, "Default"));
        tap(view, "pi");
        tap(view, "Open terminal");
        assertEquals(Arrays.asList("dismiss", "terminal pi /home/me/projects/termux-app"), events);
    }

    @Test
    public void aTerminalOnThePhone() {
        ChatNewSessionView view = view();
        assertNull(find(view, "This phone"));
        tap(view, "Terminal");
        tap(view, "This phone");
        assertNull("It starts in the configured folder", find(view, "Folder, "));
        tap(view, "Open terminal");
        assertEquals(Arrays.asList("dismiss", "terminal phone"), events);
    }

    @Test
    public void itStartsOnceTheHostIsConnected() {
        ChatNewSessionView view = view();
        tap(view, "nas");
        assertNotNull(find(view, "Claude, Usage shows once connected"));
        tap(view, "Start conversation");
        assertNotNull(find(view, "Connecting to nas…"));
        assertEquals(Collections.singletonList("connect nas"), events);
        connecting.onResult("http://nas");
        assertEquals("create nas claude /home/me/projects/termux-app null", events.get(2));
    }

    @Test
    public void aFailedConnectionStartsNothing() {
        ChatNewSessionView view = view();
        tap(view, "nas");
        tap(view, "Start conversation");
        connecting.onResult(null);
        lay(view);
        assertNotNull(find(view, "Start conversation"));
        assertEquals(Collections.singletonList("connect nas"), events);
    }

    @Test
    public void theFolderChangesOnlyWhenItIsUsed() {
        ChatNewSessionView view = view();
        tap(view, "Folder, ");
        tap(view, "api");
        assertNotNull(find(view, "Use ~/projects/api"));
        assertTrue(view.closeFolders());
        assertFalse(view.closeFolders());
        assertNotNull(find(view, "Folder, ~/projects/termux-app"));
        tap(view, "Folder, ");
        tap(view, "api");
        tap(view, "Use ~/projects/api");
        assertNotNull(find(view, "Folder, ~/projects/api"));
    }

    @Test
    public void folderNames() {
        assertEquals("~", ChatNewSessionView.shortName("/home/me"));
        assertEquals("api", ChatNewSessionView.shortName("/home/me/api/"));
        assertEquals("/", ChatNewSessionView.shortName("/"));
        assertEquals("/rootfs/x", ChatNewSessionView.shortHome("/rootfs/x"));
    }

    private static void save(View view, String name) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null) return;
        lay(view);
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(bitmap));
        new File(dir).mkdirs();
        try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    private void pictures(String suffix) throws Exception {
        ChatNewSessionView view = view();
        save(view, "chat-new" + suffix);
        tap(view, "Claude Auto, ");
        save(view, "chat-new-auto" + suffix);
        tap(view, "Folder, ");
        save(view, "chat-new-folder" + suffix);
        view.closeFolders();
        tap(view, "Terminal");
        save(view, "chat-new-terminal" + suffix);
    }

    @Test
    public void screenshots() throws Exception {
        pictures("");
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-notnight-xhdpi")
    public void screenshotsInLight() throws Exception {
        pictures("-light");
    }
}
