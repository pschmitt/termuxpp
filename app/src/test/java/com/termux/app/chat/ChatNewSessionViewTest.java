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
    private static class Daemon extends ChatClient {
        Daemon() {
            super("http://127.0.0.1:1", null);
        }

        private static ChatClient.HostAgent agent(String id, String kind, String label, String color, String... models) {
            List<ChatModels.ModelOption> options = new ArrayList<>();
            for (String m : models) options.add(new ChatModels.ModelOption(m.toLowerCase(java.util.Locale.ROOT), m));
            return new ChatClient.HostAgent(id, kind, label, null,
                color == null ? null : android.graphics.Color.parseColor(color), id, options,
                id.equals("claude") ? "opus 5.6" : null);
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
            usage.put("claude", new AgentUsage("claude", 42, 61, null, null, null, 3.0, "builtin", null));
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

    /** Answers of {@code /v1/history} as the daemon sends them. */
    private final class History extends Daemon {
        boolean openElsewhere;

        private org.json.JSONObject item(String agent, String kind, String title, String cwd, long minutes) throws Exception {
            return new org.json.JSONObject().put("agent", agent).put("kind", kind).put("id", "id-" + title.charAt(0))
                .put("title", title).put("cwd", "/home/me/projects/" + cwd)
                .put("updatedAt", System.currentTimeMillis() / 1000.0 - minutes * 60);
        }

        @Override
        void listHistory(@NonNull ChatRecorded.Query query, @NonNull Callback<ChatRecorded.Page> callback) {
            events.add("list " + query.text + " " + query.messages + " " + query.agent + " " + query.cwd + " " + query.before);
            try {
                org.json.JSONArray items = new org.json.JSONArray();
                if (query.text.isEmpty()) {
                    items.put(item("claude", "claude", "Keep the draft while a session starts", "termux-app", 12)
                        .put("session", "claude:id-K"));
                    items.put(item("codex", "codex", "Review the retry logic of the uploader", "api", 95));
                    items.put(item("claude-work", "claude", "Rotate the staging certificates", "infra", 60 * 26));
                    items.put(item("opencode", "opencode", "Compare the two search indexes", "docs", 60 * 50));
                    items.put(item("claude", "claude", "Old prototype of the importer", "importer", 60 * 24 * 9).put("missing", true));
                    items.put(item("claude", "claude", "Plan the release notes", "website", 60 * 24 * 12).put("remote", true));
                } else if (query.messages) {
                    items.put(item("codex", "codex", "Review the retry logic of the uploader", "api", 95).put("match",
                        new org.json.JSONObject().put("role", "assistant")
                            .put("text", "…waits 2, 4 and 8 seconds, so the backoff now stops after the third attempt and says why.")));
                }
                callback.onSuccess(new ChatRecorded.Page(new org.json.JSONObject().put("items", items)));
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }

        @Override
        void showHistory(@NonNull String agent, @NonNull String id, @NonNull Callback<List<ChatRecorded.Message>> callback) {
            try {
                callback.onSuccess(ChatRecorded.messages(new org.json.JSONObject("{\"messages\":["
                    + "{\"role\":\"user\",\"text\":\"The uploader gives up at once when the server is busy. Can it try again?\"},"
                    + "{\"role\":\"assistant\",\"text\":\"It retries now, up to three times, and waits longer each time. A refused file is not retried.\"},"
                    + "{\"role\":\"user\",\"text\":\"And if all three fail?\"},"
                    + "{\"role\":\"assistant\",\"text\":\"Then the row turns red with the server's reason and a Retry button. The tests cover all of it.\"}]}")));
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }

        @Override
        void resumeHistory(@NonNull String agent, @NonNull String id, @Nullable String tmuxSession, boolean force,
                           @NonNull ChatRecorded.Opened callback) {
            events.add("resume " + agent + " " + id + " " + tmuxSession + " " + force);
            if (openElsewhere && !force) {
                callback.onOpenElsewhere();
                return;
            }
            try {
                callback.onSuccess(ChatModels.Session.fromJson(new org.json.JSONObject().put("id", "s1").put("agent", "codex")));
            } catch (org.json.JSONException e) {
                throw new AssertionError(e);
            }
        }
    }

    private ChatNewSessionView view() {
        return view(new Daemon());
    }

    private ChatNewSessionView view(ChatClient daemon) {
        Context context = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
        List<ChatNewSessionSheet.HostOption> hosts = new ArrayList<>(Arrays.asList(
            new ChatNewSessionSheet.HostOption("devbox", "http://devbox", true),
            new ChatNewSessionSheet.HostOption("pi", "http://pi", true),
            new ChatNewSessionSheet.HostOption("nas", null, false)));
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
                public void onResumed(@NonNull ChatNewSessionSheet.HostOption host, @NonNull ChatModels.Session session) {
                    events.add("resumed " + host.name + " " + session.id);
                }

                @Override
                public String tmuxSession(@NonNull ChatNewSessionSheet.HostOption host) {
                    return host.name.equals("devbox") ? "work" : null;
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

    private static TextView textOf(View root, String text) {
        if (root.getVisibility() != View.VISIBLE) return null;
        if (root instanceof TextView && ((TextView) root).getText().toString().contains(text)) return (TextView) root;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) {
            TextView found = textOf(((ViewGroup) root).getChildAt(i), text);
            if (found != null) return found;
        }
        return null;
    }

    private static void search(ChatNewSessionView view, String text) {
        field(view).setText(text);
        org.robolectric.shadows.ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS);
        lay(view);
    }

    private static android.widget.EditText field(View root) {
        if (root.getVisibility() != View.VISIBLE) return null;
        if (root instanceof android.widget.EditText) return (android.widget.EditText) root;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) {
            android.widget.EditText found = field(((ViewGroup) root).getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    @Test
    public void aRecordedConversationIsShownAndThenResumed() {
        ChatNewSessionView view = view(new History());
        tap(view, "Resume a conversation");
        assertTrue("Back leads to the new conversation", view.back());
        lay(view);
        assertNotNull(find(view, "Start conversation"));
        assertFalse("And then closes the sheet", view.back());
        tap(view, "Terminal");
        assertNull("Terminals are not resumed", find(view, "Resume a conversation"));
        tap(view, "Conversation");
        events.clear();
        tap(view, "Resume a conversation");
        assertNull("Nothing to start in the list", find(view, "Start conversation"));
        assertNull(find(view, "Folder, "));
        tap(view, "Review the retry logic");
        assertNotNull(textOf(view, "And if all three fail?"));
        assertTrue("Back leads to the list", view.back());
        lay(view);
        tap(view, "Review the retry logic");
        tap(view, "Resume conversation");
        assertEquals(Arrays.asList("list  false null null null", "resume codex id-R work false", "dismiss",
            "resumed devbox s1"), events);
    }

    @Test
    public void anOpenOneIsOpenedAndOneWithoutItsFolderNot() {
        ChatNewSessionView view = view(new History());
        tap(view, "Resume a conversation");
        tap(view, "Keep the draft");
        assertNotNull(find(view, "Open conversation"));
        view.back();
        lay(view);
        tap(view, "Old prototype");
        assertNotNull(textOf(view, "no longer exists"));
        assertNull(find(view, "Resume conversation"));
    }

    @Test
    public void oneThatIsOpenOutsideTmuxAsksFirst() {
        History history = new History();
        history.openElsewhere = true;
        ChatNewSessionView view = view(history);
        tap(view, "Resume a conversation");
        tap(view, "Review the retry logic");
        tap(view, "Resume conversation");
        assertNotNull(textOf(view, "open in a terminal outside tmux"));
        assertFalse(events.contains("dismiss"));
        tap(view, "Resume anyway");
        assertTrue(events.contains("resumed devbox s1"));
    }

    @Test
    public void aSearchLooksAtTitlesFirstAndThenIntoTheMessages() {
        ChatNewSessionView view = view(new History());
        tap(view, "Resume a conversation");
        tap(view, "Codex");
        events.clear();
        search(view, "backoff");
        assertEquals(Arrays.asList("list backoff false codex null null", "list backoff true codex null null"), events);
        assertNotNull(textOf(view, "the backoff now stops"));
        events.clear();
        search(view, "ba");
        assertEquals("Two letters are in nearly every message", 1, events.size());
        assertNotNull(textOf(view, "No conversations found"));
    }

    @Test
    public void whatIsAskedOfTheDaemon() throws Exception {
        ChatRecorded.Query query = new ChatRecorded.Query();
        assertEquals("/v1/history?limit=30", ChatClient.historyPath(query));
        query.text = "a b&c";
        query.messages = true;
        query.agent = "claude-work";
        query.cwd = "/home/me";
        query.before = 1766480000.25;
        assertEquals("/v1/history?limit=30&q=a+b%26c&messages=true&agent=claude-work&cwd=%2Fhome%2Fme&before=1.76648000025E9",
            ChatClient.historyPath(query));
        ChatClient.HttpError error = new ChatClient.HttpError(409, "{\"code\":\"open_elsewhere\",\"message\":\"it is open\"}");
        assertEquals("open_elsewhere", ChatClient.historyError(error, "code"));
        assertEquals("it is open", ChatClient.historyError(error, "message"));
        assertEquals("busy", ChatClient.historyError(new ChatClient.HttpError(503, "busy"), "message"));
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

    /** Folders with more in them than the sheet can show; {@code /} has none above. */
    private static final class ManyFolders extends Daemon {
        @Override
        public void listDirs(@Nullable String path, @Nullable String query, @NonNull Callback<DirListing> callback) {
            boolean root = "/".equals(path);
            List<DirEntry> entries = new ArrayList<>();
            for (int i = 1; i <= 40; i++) {
                String name = "project-" + i;
                if (query == null || name.contains(query)) entries.add(new DirEntry(name, "/home/me/" + name, i % 3 == 0));
            }
            callback.onSuccess(new DirListing(root ? "/" : "/home/me", root ? "/" : "~", root ? null : "/", entries));
        }
    }

    private static androidx.core.widget.NestedScrollView listOf(View folder) {
        View v = folder;
        while (!(v instanceof androidx.core.widget.NestedScrollView)) v = (View) v.getParent();
        return (androidx.core.widget.NestedScrollView) v;
    }

    private static int topIn(View view, View root) {
        int[] at = new int[2];
        for (View v = view; v != root; v = (View) v.getParent()) at[1] += v.getTop() - ((View) v.getParent()).getScrollY();
        return at[1];
    }

    private static void layHigh(View view, int dp) {
        float d = view.getResources().getDisplayMetrics().density;
        view.measure(View.MeasureSpec.makeMeasureSpec(Math.round(390 * d), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(Math.round(dp * d), View.MeasureSpec.EXACTLY));
        view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
    }

    private void scrolledFolders(String suffix) throws Exception {
        ChatNewSessionView view = view(new ManyFolders());
        tap(view, "Folder, ");
        androidx.core.widget.NestedScrollView list = listOf(find(view, "project-1"));
        // The whole sheet, half of it, and what a keyboard leaves
        for (int height : new int[] {820, 480, 330}) {
            layHigh(view, height);
            list.scrollTo(0, 0);
            View up = find(view, "Up one folder");
            int before = topIn(up, view);
            list.scrollTo(0, 700);
            assertEquals(700, list.getScrollY());
            assertEquals("at " + height, before, topIn(up, view));
            assertEquals("right above the list", before + up.getHeight(), topIn(list, view));
            assertTrue("some of the list is left at " + height, list.getHeight() > 0);
        }
        assertTrue("a drag of the list still moves the sheet", list.isNestedScrollingEnabled());
        lay(view);
        list.scrollTo(0, 700);
        save(view, "chat-new-folder-scrolled" + suffix);

        // A filter keeps it. What waits a moment only runs in a window
        android.app.Activity window = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().get();
        window.setContentView(view);
        search(view, "project-1");
        lay(view);
        assertNull(find(view, "project-2"));
        assertNotNull(find(view, "Up one folder"));

        // The folder above begins at its top, and has none above
        list.scrollTo(0, 200);
        tap(view, "Up one folder");
        assertEquals(0, list.getScrollY());
        assertNotNull(find(view, "Use /"));
        assertNull(find(view, "Up one folder"));
    }

    @Test
    public void theWayUpStaysWhileTheFoldersScroll() throws Exception {
        scrolledFolders("");
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-notnight-xhdpi")
    public void theWayUpStaysInLight() throws Exception {
        scrolledFolders("-light");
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

    @org.junit.After
    public void forgetLooks() {
        com.termux.app.HostLooks.tell(new org.json.JSONObject());
    }

    private void pictures(String suffix) throws Exception {
        com.termux.app.HostLooks.tell(new org.json.JSONObject("{\"devbox\":{\"color\":\"#ff00af\",\"icon\":\"laptop\"},"
            + "\"pi\":{\"color\":\"#5c5cff\",\"icon\":\"board\"},\"nas\":{\"color\":\"#00cdcd\",\"icon\":\"nas\"}}"));
        ChatNewSessionView view = view();
        save(view, "chat-new" + suffix);
        tap(view, "Claude Auto, ");
        save(view, "chat-new-auto" + suffix);
        tap(view, "Folder, ");
        save(view, "chat-new-folder" + suffix);
        view.closeFolders();
        tap(view, "Terminal");
        save(view, "chat-new-terminal" + suffix);
        view = view(new History());
        tap(view, "Resume a conversation");
        save(view, "chat-resume" + suffix);
        search(view, "backoff");
        save(view, "chat-resume-search" + suffix);
        tap(view, "Review the retry logic");
        save(view, "chat-resume-preview" + suffix);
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

    private static String defaultName(String model, ChatModels.ModelOption... models) {
        return new ChatNewSessionSheet.AgentOption("a", "A", "claude", "a", "a", null, null, Arrays.asList(models), model)
            .defaultModelName();
    }

    @Test
    public void defaultSaysWhichModelItIs() throws Exception {
        ChatModels.ModelOption opus = new ChatModels.ModelOption("opus", "Opus", "claude-opus-5-6[1m]", java.util.Collections.emptyList());
        assertEquals("Opus 5.6, 1M", defaultName("opus", opus));
        assertEquals("Opus 5.6, 1M", defaultName("claude-opus-5-6[1m]", opus));
        assertEquals("GPT-6-Luna", defaultName("gpt-6-luna", new ChatModels.ModelOption("gpt-6-luna", "GPT-6-Luna")));
        assertEquals("Gemini 4 Hydrogen, medium", defaultName("gemini-4-hydrogen-medium",
            new ChatModels.ModelOption("gemini-4-hydrogen-medium", "Gemini Hydrogen (Medium)")));
        assertEquals("GPT-6.1 Terra", defaultName("subscriptions/gpt-6.1-terra",
            new ChatModels.ModelOption("subscriptions/gpt-6.1-terra", "subscriptions/gpt-6.1-terra")));
        assertNull(defaultName(null, opus));

        List<ChatClient.HostAgent> agents = ChatClient.HostAgent.listFromJson(new org.json.JSONObject(
            "{\"agents\":[{\"id\":\"claude\",\"kind\":\"claude\",\"command\":\"claude\",\"defaultModel\":\"opus\",\"models\":[{\"id\":\"opus\","
                + "\"label\":\"Opus 5.6\"}]},{\"id\":\"codex\",\"kind\":\"codex\",\"command\":\"codex\"}]}"));
        assertEquals("opus", agents.get(0).defaultModel);
        assertNull(agents.get(1).defaultModel);
    }
}
