package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.termux.R;

import org.json.JSONObject;
import org.junit.Before;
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
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Queued prompts taken back to edit them; pictures with {@code TPP_SCREENSHOTS}, made-up data. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h780dp-notnight-xxhdpi")
public class ChatTakeBackTest {
    private static final String EACH = "{\"scope\":\"each\",\"ids\":[\"q1\",null,\"q3\"]}";
    private static final String ALL = "{\"scope\":\"all\"}";

    private Context context;
    private ChatAdapter adapter;
    /** "queue id: bubble texts" of each press. */
    private final List<String> pressed = new ArrayList<>();
    private List<ChatModels.Item> waiting = new ArrayList<>();
    private final List<String> heard = Collections.synchronizedList(new ArrayList<>());

    @Before
    public void setUp() {
        context = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
        adapter = new ChatAdapter(context, (urls, i) -> { }, p -> { });
        adapter.useSummariesOf("claude:a");
        adapter.submitList(Arrays.asList(item("u1", ChatModels.Kind.USER, "Speed up the start page"),
            item("a1", ChatModels.Kind.ASSISTANT, "I am measuring what it loads first.")));
        adapter.setTakeBackListener((id, items) -> {
            waiting = items;
            List<String> texts = new ArrayList<>();
            for (ChatModels.Item i : items) texts.add(i.text);
            pressed.add(id + ": " + texts);
        });
    }

    private static ChatModels.Item item(String id, ChatModels.Kind kind, String text) {
        return new ChatModels.Item(id, kind, null, text, null, null, null, null, null, new ArrayList<>());
    }

    private void frame(String takeBack, String... texts) throws Exception {
        adapter.setQueueSize(texts.length);
        adapter.setTakeBack(takeBack == null ? null : ChatTakeBack.fromJson(new JSONObject(takeBack)));
        adapter.setQueue(texts.length == 0 ? null : Arrays.asList(texts), texts.length > 0);
        adapter.setQueued(texts.length > 0);
    }

    private static void find(View v, List<TextView> out) {
        if (v instanceof TextView && ((TextView) v).getText().toString().startsWith("Edit")) out.add((TextView) v);
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) find(((ViewGroup) v).getChildAt(i), out);
        }
    }

    /** The buttons of all rows, by row. */
    private List<TextView> buttons() {
        List<TextView> out = new ArrayList<>();
        for (int i = 0; adapter.rowId(i) != null; i++) {
            ChatAdapter.Holder holder = adapter.onCreateViewHolder(
                new FrameLayout(context), adapter.getItemViewType(i));
            adapter.onBindViewHolder(holder, i);
            find(holder.itemView, out);
        }
        return out;
    }

    private int rowCount() {
        int n = 0;
        while (adapter.rowId(n) != null) n++;
        return n;
    }

    @Test
    public void oneByOneEachHasItsButtonUnlessItCannotBeTaken() throws Exception {
        adapter.addOptimisticUser("second, from here");
        frame(EACH, "first", "second, from here", "third");
        List<TextView> buttons = buttons();
        assertEquals(2, buttons.size());
        assertEquals("Edit", buttons.get(1).getText().toString());
        buttons.get(1).performClick();
        buttons.get(0).performClick();
        assertEquals(Arrays.asList("q3: [third]", "q1: [first]"), pressed);
    }

    @Test
    public void togetherTheLastHasTheButtonForAll() throws Exception {
        frame(ALL, "first");
        assertEquals("Edit", buttons().get(0).getText().toString());
        frame(ALL, "first", "second");
        assertEquals(1, buttons().size());
        assertEquals("Edit all", buttons().get(0).getText().toString());
        buttons().get(0).performClick();
        assertEquals(Collections.singletonList("null: [first, second]"), pressed);
        adapter.setTaking(true);
        assertFalse(buttons().get(0).isEnabled());
    }

    @Test
    public void anOlderDaemonOrAnotherConversationHasNone() throws Exception {
        frame(null, "first");
        assertEquals(0, buttons().size());
        assertNull(ChatTakeBack.fromJson(new JSONObject("{\"scope\":\"some\"}")));
        frame(ALL, "first");
        assertEquals(1, buttons().size());
        adapter.useSummariesOf("claude:b");
        adapter.useSummariesOf("claude:a");
        assertEquals(0, buttons().size());
    }

    @Test
    public void whatWasTakenIsNotShownAgainByLateNews() throws Exception {
        frame(EACH, "first", "second", "third");
        buttons().get(0).performClick();
        adapter.takenBack(Collections.singletonList(waiting.get(0).id));
        assertEquals(4, rowCount());
        frame(EACH, "first", "second", "third");
        assertEquals(4, rowCount());
        frame("{\"scope\":\"each\",\"ids\":[null,\"q3\"]}", "second", "third");
        assertEquals(4, rowCount());
        // Edited, and sent again with the same words
        adapter.addOptimisticUser("first");
        frame("{\"scope\":\"each\",\"ids\":[null,\"q3\",\"q4\"]}", "second", "third", "first");
        assertEquals(5, rowCount());
        List<TextView> buttons = buttons();
        buttons.get(buttons.size() - 1).performClick();
        assertEquals("q4: [first]", pressed.get(pressed.size() - 1));
    }

    @Test
    public void ownPromptsComeBackAsWrittenWithTheirFiles() {
        ChatPromptFile file = new ChatPromptFile(new byte[] {1}, "image/png", "a.png", null);
        List<ChatTakeBack.Waiting> all = Arrays.asList(
            new ChatTakeBack.Waiting("b1", "look  at this", true, 1, Collections.singletonList(file)),
            new ChatTakeBack.Waiting("b2", "[Image #2] typed there", false, 0, Collections.emptyList()),
            new ChatTakeBack.Waiting("b3", "files are gone", true, 2, Collections.emptyList()));
        ChatTakeBack.Given given = ChatTakeBack.given(
            Arrays.asList("/tmp/up/a.png\nlook at this", "[Image #2] typed there", "files are gone"), all);
        assertEquals("look  at this\n\ntyped there\n\nfiles are gone", given.text);
        assertEquals(Collections.singletonList(file), given.files);
        assertEquals(3, given.lostImages);
        // The daemon showed only the beginning of a long one, and gives all of it back
        String whole = String.join(" ", Collections.nCopies(2000, "long"));
        given = ChatTakeBack.given(Collections.singletonList(whole), Collections.singletonList(
            new ChatTakeBack.Waiting("b4", whole.substring(0, 4000) + "\u2026", false, 0, Collections.emptyList())));
        assertEquals(whole, given.text);
    }

    @Test
    public void itGoesBelowADraft() {
        assertEquals("new", ChatTakeBack.below("  ", "new"));
        assertEquals("draft\n\nnew", ChatTakeBack.below("draft \n", "new"));
        assertEquals("draft ", ChatTakeBack.below("draft ", ""));
    }

    private void ask(ChatClient client, String queueId) {
        ChatTakeBack.request(() -> client, () -> "codex:a", queueId, new ChatTakeBack.Done() {
            @Override public void onGiven(@NonNull List<String> prompts) { heard.add("given " + prompts); }
            @Override public void onRefused(@NonNull String reason) { heard.add("refused " + reason); }
        });
    }

    private void untilHeard() throws Exception {
        FakeDaemon.until(() -> {
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
            return !heard.isEmpty();
        });
    }

    @Test
    public void aLostAnswerIsAskedForAgainWithTheSameId() throws Exception {
        AtomicInteger n = new AtomicInteger();
        try (FakeDaemon daemon = new FakeDaemon(r -> {
            switch (n.getAndIncrement()) {
                case 0: return null;
                case 1: return "502 <html>proxy</html>";
                case 2: return "503 {\"code\":\"host_unreachable\",\"message\":\"no\"}";
                default: return "200 {\"prompts\":[\"first\"]}";
            }
        })) {
            ask(new ChatClient(daemon.url(), null), "q1");
            untilHeard();
            assertEquals(Collections.singletonList("given [first]"), heard);
            List<String> asked = daemon.asked("POST /v1/sessions/codex%3Aa/queue/take ");
            assertEquals(4, asked.size());
            assertTrue(asked.get(0), asked.get(0).contains("\"id\":\"q1\"") && asked.get(0).contains("operationId"));
            for (String again : asked) assertEquals(asked.get(0), again);
        }
    }

    @Test
    public void refusalsAreReadableAndNotRepeated() throws Exception {
        String[][] cases = {
            {"409 {\"code\":\"nothing_queued\",\"message\":\"x\"}", "refused the agent has already taken it up"},
            {"409 {\"code\":\"foreign_draft\",\"message\":\"x\"}", "refused the terminal's composer holds other text"},
            {"409 {\"code\":\"modal_open\",\"message\":\"x\"}", "refused a question or menu is open in the terminal"},
            {"502 {\"code\":\"outcome_unknown\",\"message\":\"x\",\"duplicateRisk\":true}",
                "refused the agent did not say whether it gave the prompt back. Look into its terminal, it may stand there"},
            {"503 {\"code\":\"host_unreachable\",\"message\":\"x\"}", "refused there is no connection to the host"},
            {"409 {\"code\":\"moving\",\"message\":\"it is on the move\"}", "refused it is on the move"},
        };
        for (String[] c : cases) {
            heard.clear();
            try (FakeDaemon daemon = new FakeDaemon(r -> c[0])) {
                ask(new ChatClient(daemon.url(), null), null);
                untilHeard();
                shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.MINUTES);
                assertEquals(Collections.singletonList(c[1]), heard);
                assertEquals(1, daemon.requests.size());
                assertFalse(daemon.requests.get(0).contains("\"id\""));
            }
        }
    }

    /** The state is quiet words, what can be done a button that is easy to hit. */
    @Test
    public void statusAndActionsLookDifferent() throws Exception {
        frame(EACH, "Then the docs");
        TextView edit = buttons().get(0);
        float density = context.getResources().getDisplayMetrics().density;
        edit.measure(0, 0);
        assertTrue(edit.getMeasuredHeight() >= 40 * density);
        assertNotNull(edit.getBackground());
        assertTrue(edit.getPaddingLeft() >= 10 * density);
        TextView status = (TextView) ((ViewGroup) edit.getParent()).getChildAt(0);
        assertEquals("Queued", status.getText().toString());
        assertEquals(null, status.getBackground());
        assertEquals(ContextCompat.getColor(context, R.color.ui_on_surface_variant), status.getCurrentTextColor());
    }

    @Test
    public void rendersScreenshotsLight() throws Exception {
        render("light");
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-night-xxhdpi")
    public void rendersScreenshotsDark() throws Exception {
        render("dark");
    }

    /** Made-up conversation to PNGs in $TPP_SCREENSHOTS; skipped when unset. */
    private void render(String mode) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        for (String scope : new String[] {EACH, ALL}) {
            adapter.setTypography(null, 16f);
            frame(scope, "Then write down what you found in the docs, with the numbers before and after",
                "An image from the terminal", "And run the tests");
            assertNotNull(buttons().get(0));
            RecyclerView rv = new RecyclerView(context);
            rv.setLayoutManager(new LinearLayoutManager(context));
            rv.setAdapter(adapter);
            rv.setBackgroundColor(ContextCompat.getColor(context, R.color.ui_surface));
            int w = 1080;
            int h = 1500;
            rv.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
            rv.layout(0, 0, w, h);
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            rv.draw(new Canvas(bmp));
            try (FileOutputStream out = new FileOutputStream(new File(dir,
                "take-back-" + (scope.equals(ALL) ? "all" : "each") + "-" + mode + ".png"))) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
            rv.setAdapter(null);
        }
    }
}
