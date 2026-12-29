package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Looper;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.termux.R;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** The prompts in the agent's queue: shown at the end, whoever sent them, once each, until they are recorded. */
@RunWith(RobolectricTestRunner.class)
public class ChatQueueTest {
    private Context context;
    private ChatAdapter adapter;

    @Before
    public void setUp() {
        context = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
        adapter = new ChatAdapter(context, (urls, i) -> { }, p -> { });
        adapter.useSummariesOf("claude:a");
        adapter.submitList(Arrays.asList(user("u1", "go"), item("a1", ChatModels.Kind.ASSISTANT, "On it")));
    }

    private static ChatModels.Item item(String id, ChatModels.Kind kind, String text) {
        return new ChatModels.Item(id, kind, null, text, null, null, null, null, null, new ArrayList<>());
    }

    private static ChatModels.Item user(String id, String text) {
        return item(id, ChatModels.Kind.USER, text);
    }

    private void queue(String... texts) {
        adapter.setQueueSize(texts.length);
        adapter.setQueue(texts.length == 0 ? null : Arrays.asList(texts), texts.length > 0);
        adapter.setQueued(texts.length > 0);
    }

    private static void texts(View v, List<String> out) {
        if (v instanceof TextView) out.add(((TextView) v).getText().toString());
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) texts(((ViewGroup) v).getChildAt(i), out);
        }
    }

    /** The rows by what they say, those marked as queued with a star. */
    private List<String> shown() {
        List<String> out = new ArrayList<>();
        for (int i = 0; adapter.rowId(i) != null; i++) {
            ChatAdapter.Holder holder = adapter.onCreateViewHolder(
                new FrameLayout(context), adapter.getItemViewType(i));
            adapter.onBindViewHolder(holder, i);
            List<String> all = new ArrayList<>();
            texts(holder.itemView, all);
            boolean waits = all.remove("Queued");
            out.add((waits ? "*" : "") + (all.isEmpty() ? "" : all.get(0)));
        }
        return out;
    }

    private void pass(long ms) {
        shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);
    }

    @Test
    public void aPromptFromElsewhereIsShownUntilItIsRecorded() {
        queue("and the docs", "");
        assertEquals(Arrays.asList("go", "On it", "*and the docs", "*An image"), shown());
        // The same frame again changes nothing
        assertFalse(adapter.setQueue(Arrays.asList("and the docs", ""), true));
        queue("");
        assertEquals(Arrays.asList("go", "On it", "and the docs", "*An image"), shown());
        adapter.upsert(user("u2", "and the docs"));
        assertEquals(Arrays.asList("go", "On it", "and the docs", "*An image"), shown());
        assertEquals("u2", adapter.rowId(2));
        pass(ChatAdapter.QUEUE_GRACE_MS + 1);
        assertEquals(4, shown().size());
    }

    @Test
    public void ownPromptsAreNotShownTwiceAndStayLast() {
        adapter.addOptimisticUser("first");
        adapter.addOptimisticUser("!ls");
        queue("first", "ls", "[Image #1] from the terminal");
        assertEquals(5, shown().size());
        adapter.upsert(item("a2", ChatModels.Kind.ASSISTANT, "Still busy"));
        adapter.upsert(item("a3", ChatModels.Kind.ASSISTANT, "And more"));
        List<String> now = shown();
        assertEquals(Arrays.asList("go", "On it", "Still busy", "And more", "*first", "*!ls"), now.subList(0, 6));
        assertTrue(now.get(6), now.get(6).startsWith("*") && now.get(6).contains("from the terminal"));
        // The agent takes the second first: its record goes above those that wait
        queue("first", "[Image #1] from the terminal");
        adapter.upsert(item("s1", ChatModels.Kind.SHELL, "ls"));
        assertEquals("s1", adapter.rowId(4));
        assertEquals("*first", shown().get(5));
    }

    @Test
    public void anOlderMessageWithTheSameWordsIsNotTheAnswer() {
        List<ChatModels.Item> page = Arrays.asList(user("u1", "go"), item("a1", ChatModels.Kind.ASSISTANT, "On it"));
        adapter.addOptimisticUser("go");
        queue("go");
        adapter.submitList(page);
        assertEquals(Arrays.asList("go", "On it", "*go"), shown());
        List<ChatModels.Item> later = new ArrayList<>(page);
        later.add(user("u2", "go"));
        adapter.submitList(later);
        assertEquals(Arrays.asList("go", "On it", "go"), shown());
    }

    @Test
    public void aRecordedPromptIsNotShownAgainByOldNewsOfTheQueue() {
        queue("and the docs", "then rest");
        adapter.upsert(user("u2", "and the docs"));
        List<String> once = Arrays.asList("go", "On it", "and the docs", "*then rest");
        assertEquals(once, shown());
        // Still from before the agent took it
        queue("and the docs", "then rest");
        queue("and the docs", "then rest");
        assertEquals(once, shown());
        queue("then rest");
        assertEquals(once, shown());
        // The same words once more are another prompt
        queue("then rest", "and the docs");
        assertEquals(Arrays.asList("go", "On it", "and the docs", "*then rest", "*and the docs"), shown());
    }

    @Test
    public void wholePromptsMatchBeforeEndings() {
        adapter.addOptimisticUser("go");
        queue("let's go", "go");
        assertEquals(Arrays.asList("go", "On it", "*let's go", "*go"), shown());
    }

    @Test
    public void picturesOfAnOwnPromptStay() {
        Bitmap picture = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        String id = adapter.addOptimisticUser("", Collections.singletonList(picture));
        queue("/home/me/.cache/uploads/a b.png".replace(" ", "_"));
        assertEquals(3, shown().size());
        assertEquals(id, adapter.rowId(2));
        assertEquals(1, adapter.ownImagesOf(id).size());
    }

    @Test
    public void whatLeavesTheQueueUnrecordedGoesAfterAWhile() {
        adapter.addOptimisticUser("/compact");
        queue("/compact", "taken back");
        queue();
        pass(ChatAdapter.QUEUE_GRACE_MS - 1000);
        assertEquals(4, shown().size());
        // Back in the queue: the old time does not count
        queue("taken back");
        pass(2000);
        assertEquals(Arrays.asList("go", "On it", "*taken back"), shown());
        queue();
        pass(ChatAdapter.QUEUE_GRACE_MS + 1);
        assertEquals(Arrays.asList("go", "On it"), shown());
    }

    @Test
    public void aRecordBeforeTheQueueChangesLeavesNoSecondBubble() {
        queue("one", "two");
        adapter.upsert(user("u2", "one"));
        queue("one", "two", "three");
        queue("two", "three");
        assertEquals(Arrays.asList("go", "On it", "one", "*two", "*three"), shown());
    }

    @Test
    public void aCutTextIsTheWholePrompt() {
        String whole = String.join(" ", Collections.nCopies(1500, "word"));
        adapter.addOptimisticUser(whole);
        queue(whole.substring(0, 4000) + "\u2026");
        assertEquals(3, shown().size());
        queue();
        adapter.upsert(user("u2", whole));
        assertEquals(3, shown().size());

        queue(whole.substring(0, 4000) + "\u2026");
        adapter.upsert(user("u3", whole));
        assertEquals("u3", adapter.rowId(3));
        assertEquals(4, shown().size());
    }

    @Test
    public void withoutTheTextsOwnPromptsAreMarkedAndKept() {
        adapter.addOptimisticUser("later");
        // agy says that it holds some, not how many
        adapter.setQueue(null, true);
        adapter.setQueued(true);
        adapter.upsert(item("a2", ChatModels.Kind.ASSISTANT, "Busy"));
        assertEquals(Arrays.asList("go", "On it", "Busy", "*later"), shown());
        queue();
        pass(60_000);
        assertEquals(Arrays.asList("go", "On it", "Busy", "later"), shown());
    }

    @Test
    public void eachConversationHasItsOwnQueue() {
        queue("for a");
        adapter.useSummariesOf("claude:b");
        adapter.submitList(Collections.singletonList(user("b1", "hello")));
        queue();
        assertEquals(Collections.singletonList("hello"), shown());
        adapter.useSummariesOf("claude:a");
        adapter.submitList(Collections.singletonList(user("u1", "go")));
        assertEquals("for a", shown().get(1));
        queue("for a");
        assertEquals(Arrays.asList("go", "*for a"), shown());
    }

    private static final String UPLOADS = "/home/me/.cache/tmux-harness/uploads/0123456789abcdef01234567_";

    /** All texts of the row at {@code i}. */
    private List<String> row(int i) {
        ChatAdapter.Holder holder = adapter.onCreateViewHolder(new FrameLayout(context), adapter.getItemViewType(i));
        adapter.onBindViewHolder(holder, i);
        List<String> all = new ArrayList<>();
        texts(holder.itemView, all);
        return all;
    }

    @Test
    public void aFileIsShownByItsNameAndItsPromptOnce() {
        adapter.addOptimisticUser("Look at this", Collections.emptyList(), Collections.singletonList("screen.mp4"));
        assertEquals(Arrays.asList("screen.mp4", "Look at this"), row(2));
        queue(UPLOADS + "screen.mp4\nLook at this");
        assertEquals(3, shown().size());
        assertEquals(Arrays.asList("screen.mp4", "Look at this"), row(2).subList(0, 2));
        adapter.upsert(user("u2", UPLOADS + "screen.mp4\nLook at this"));
        queue();
        assertEquals(3, shown().size());
        assertEquals("u2", adapter.rowId(2));
        assertEquals(Arrays.asList("screen.mp4", "Look at this"), row(2));
    }

    @Test
    public void aFileAloneIsShownOnce() {
        adapter.addOptimisticUser("", Collections.emptyList(), Collections.singletonList("notes.pdf"));
        queue(UPLOADS + "notes.pdf");
        assertEquals(3, shown().size());
        adapter.upsert(user("u2", UPLOADS + "notes.pdf"));
        queue();
        assertEquals(Arrays.asList("go", "On it", "notes.pdf"), shown());
    }

    @Test
    public void onlyUploadsBeforeTheTextAreFiles() {
        ChatUploadPaths two = ChatUploadPaths.of("[Image #1] '" + UPLOADS + "a.png' " + UPLOADS + "b.txt  Read  both");
        assertEquals(Arrays.asList("a.png", "b.txt"), two.names);
        assertEquals("[Image #1] Read  both", two.text);
        String quoted = "What is " + UPLOADS + "a.png for?";
        assertEquals(quoted, ChatUploadPaths.of(quoted).text);
        assertEquals("a.png", ChatUploadPaths.words(UPLOADS + "a.png"));
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "w411dp-h800dp-notnight-420dpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void screenshotFiles() throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new java.io.File(dir).mkdirs();
        adapter.upsert(user("u2", UPLOADS + "screen-recording.mp4\nWhy does the list jump here?"));
        adapter.addOptimisticUser("", Collections.emptyList(), Collections.singletonList("notes.pdf"));
        adapter.addOptimisticUser("And these two", Collections.emptyList(),
            Arrays.asList("report.csv", "a-file-with-a-very-long-name-that-does-not-fit-the-bubble-of-a-phone.tar.gz"));
        queue(UPLOADS + "notes.pdf", UPLOADS + "report.csv And these two");
        androidx.recyclerview.widget.RecyclerView rv = new androidx.recyclerview.widget.RecyclerView(context);
        rv.setBackgroundColor(androidx.core.content.ContextCompat.getColor(context, R.color.ui_surface));
        rv.setLayoutManager(new androidx.recyclerview.widget.LinearLayoutManager(context));
        rv.setAdapter(adapter);
        float d = context.getResources().getDisplayMetrics().density;
        int w = Math.round(411 * d);
        int h = Math.round(520 * d);
        rv.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        rv.layout(0, 0, w, h);
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        rv.draw(new android.graphics.Canvas(bitmap));
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(dir, "prompt-files.png"))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
