package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import com.termux.R;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowToast;

import java.io.File;
import java.io.FileOutputStream;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Saved resets of the usage limits: what is said of them, and that one press never uses two. Stubs only. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
public class ChatResetsTest {
    private static final String CODEX = "{\"agentId\":\"codex\",\"primaryPercent\":100,\"weeklyPercent\":63,"
        + "\"resets\":{\"available\":2,\"list\":["
        + "{\"id\":\"soon\",\"title\":\"Usage reset\",\"description\":\"Resets your Codex usage limits\",\"left\":1,"
        + "\"expiresAt\":\"2027-01-05T12:00:00Z\"},"
        + "{\"id\":\"later\",\"title\":\"Usage reset\",\"description\":\"Resets your Codex usage limits\",\"left\":1,"
        + "\"expiresAt\":\"2027-02-01T12:00:00Z\"}]}}";
    private static final String AGY = "{\"agentId\":\"agy\",\"primaryPercent\":41,\"weeklyPercent\":63,"
        + "\"resets\":{\"available\":3,\"list\":["
        + "{\"id\":\"five\",\"title\":\"5-hour reset\",\"left\":2,\"expiresAt\":\"2027-01-10T12:00:00Z\","
        + "\"refills\":[\"Gemini Models: 5 hours\"],\"keeps\":[\"Gemini Models: week\"]},"
        + "{\"id\":\"week\",\"title\":\"Weekly reset\",\"left\":1,\"usable\":false,"
        + "\"whyNot\":\"The weekly limit is not reached\"}]}}";

    private final Context context = RuntimeEnvironment.getApplication();
    private final List<ChatResetUse.Pending> sent = new ArrayList<>();
    private final List<Consumer<ChatResetUse.Answer>> open = new ArrayList<>();

    @Before
    public void forget() {
        context.getSharedPreferences("chat_reset_uses", 0).edit().clear().commit();
        ShadowToast.reset();
    }

    private ChatResetUse uses() {
        return new ChatResetUse(context, (account, use, answer) -> {
            sent.add(use);
            open.add(answer);
        });
    }

    private static ChatResetUse.Account account(String host, String endpoint) {
        return new ChatResetUse.Account(host, endpoint, "codex", "Codex");
    }

    private static final ChatResetUse.Account CODEX_THERE = account("build", "http://x");

    private void answer(ChatResetUse.Answer answer) {
        open.remove(0).accept(answer);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private static ChatResetUse.Answer refused(String code) {
        return ChatResetUse.Answer.of(409, "{\"code\":\"" + code + "\",\"message\":\"no\",\"duplicateRisk\":false}");
    }

    private static ChatResetUse.Answer done(String outcome) throws Exception {
        return ChatResetUse.Answer.of(new JSONObject("{\"outcome\":\"" + outcome + "\",\"resets\":{\"available\":1}}"));
    }

    private static ChatClient.AgentUsage usage(String json) throws Exception {
        return ChatPaceSheetTest.usage(json);
    }

    // ---- What is told

    @Test
    public void nothingKnownIsNotNone() throws Exception {
        assertNull(usage("{\"agentId\":\"codex\",\"primaryPercent\":1}").resets);
        assertNull(usage("{\"agentId\":\"codex\",\"resets\":null}").resets);
        assertEquals(0, usage("{\"agentId\":\"codex\",\"resets\":{\"available\":0}}").resets.available);
    }

    @Test
    public void summaryAndFacts() throws Exception {
        ZoneId utc = ZoneId.of("UTC");
        ChatSavedResets codex = usage(CODEX).resets;
        assertEquals("2 saved resets, the first until 5 Jan", codex.summary(utc, Locale.ENGLISH));
        // Alike but for their end: one choice, the one that ends first goes first
        assertEquals(1, codex.kinds().size());
        assertEquals("soon", codex.kinds().get(0).id);
        assertEquals(2, codex.kinds().get(0).left);
        assertEquals("Refills=Resets your Codex usage limits;Usable until=5 Jan;Left after it=1;",
            facts(codex.facts(codex.kinds().get(0), utc, Locale.ENGLISH)));
        ChatSavedResets agy = usage(AGY).resets;
        assertEquals("Refills=Gemini Models: 5 hours;Stays as it is=Gemini Models: week;Usable until=10 Jan;"
            + "Left after it=2;", facts(agy.facts(agy.kinds().get(0), utc, Locale.ENGLISH)));
        ChatSavedResets bare = usage("{\"agentId\":\"codex\",\"resets\":{\"available\":1}}").resets;
        assertEquals("1 saved reset", bare.summary(utc, Locale.ENGLISH));
        assertTrue(facts(bare.facts(null, utc, Locale.ENGLISH)).contains("does not say which"));
        assertTrue(facts(bare.facts(null, utc, Locale.ENGLISH)).contains("Left after it=None"));
    }

    private static String facts(List<ChatSavedResets.Fact> facts) {
        StringBuilder all = new StringBuilder();
        for (ChatSavedResets.Fact f : facts) all.append(f.what).append('=').append(f.value).append(';');
        return all.toString();
    }

    @Test
    public void warnsWhileThereIsRoom() throws Exception {
        assertNull(ChatSavedResets.room(usage(CODEX)));
        assertEquals("No limit is reached yet: at most 63% is used (week).", ChatSavedResets.room(usage(AGY)));
        assertNull(ChatSavedResets.room(usage("{\"agentId\":\"codex\"}")));
    }

    @Test
    public void whatALimitOffers() throws Exception {
        assertEquals(ChatLimit.Way.RESET, ChatLimit.way("codex", usage(CODEX).resets, false));
        assertEquals(ChatLimit.Way.OPEN, ChatLimit.way("codex", null, true));
        assertEquals(ChatLimit.Way.TERMINAL, ChatLimit.way("claude", null, false));
        assertNull(ChatLimit.way("codex", null, false));
        assertNull(ChatLimit.way("opencode", null, false));
        ChatModels.LimitHit limit = new ChatModels.LimitHit(1, 0, "5-hour limit", null);
        assertEquals("5-hour limit", ChatLimit.body(limit, null));
        assertTrue(ChatLimit.body(limit, ChatLimit.Way.TERMINAL).contains("/limit-reset"));
    }

    // ---- Never two

    @Test
    public void pressedTwiceSendsOnce() throws Exception {
        ChatResetUse uses = uses();
        assertTrue(uses.use(CODEX_THERE, 2, "soon"));
        assertFalse(uses.use(CODEX_THERE, 2, "soon"));
        // The same host by its other way
        assertFalse(uses.use(account("Build.example.org", "gateway://build"), 2, "soon"));
        assertEquals(1, sent.size());
        answer(done("reset"));
        assertEquals("Codex’s limits were reset, 1 saved reset left", ShadowToast.getTextOfLatestToast());
        assertNull(uses.pending(CODEX_THERE));
        assertTrue(uses.use(CODEX_THERE, 1, "later"));
        assertNotEquals(sent.get(0).operationId, sent.get(1).operationId);
    }

    @Test
    public void aLostAnswerIsAskedForWithTheSameId() throws Exception {
        ChatResetUse uses = uses();
        uses.use(CODEX_THERE, 2, "soon");
        for (int i = 0; i < 4; i++) {
            answer(ChatResetUse.Answer.lost());
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11));
        }
        assertEquals(5, sent.size());
        answer(ChatResetUse.Answer.lost());
        assertFalse(uses.isRunning(CODEX_THERE));
        assertEquals(ChatResetUse.UNKNOWN, ShadowToast.getTextOfLatestToast());
        // Not a new one, only the same again
        assertFalse(uses.use(CODEX_THERE, 1, "later"));
        assertTrue(uses.askAgain(CODEX_THERE));
        for (ChatResetUse.Pending p : sent) {
            assertEquals(sent.get(0).operationId, p.operationId);
            assertEquals(2, p.available);
            assertEquals("soon", p.kind);
        }
        answer(done("reset"));
        assertNull(uses.pending(CODEX_THERE));
    }

    @Test
    public void theAppRestartsBeforeTheAnswer() throws Exception {
        uses().use(CODEX_THERE, 2, "soon");
        ChatResetUse after = uses();
        assertNotNull(after.pending(CODEX_THERE));
        assertFalse(after.use(CODEX_THERE, 2, "soon"));
        assertEquals(1, sent.size());
        assertTrue(after.askAgain(CODEX_THERE));
        assertEquals(sent.get(0).operationId, sent.get(1).operationId);
        open.remove(0);
        // The daemon restarted too, and the count tells that it was done
        answer(refused("resets_changed"));
        assertTrue(ShadowToast.getTextOfLatestToast().contains("probably carried out"));
        assertNull(after.pending(CODEX_THERE));
    }

    @Test
    public void itIsOnDiskBeforeItIsSent() {
        ChatResetUse[] uses = new ChatResetUse[1];
        uses[0] = new ChatResetUse(context, (account, use, answer) ->
            assertEquals(use.operationId, uses[0].pending(account).operationId));
        uses[0].use(CODEX_THERE, 2, null);
    }

    @Test
    public void refusalsEndIt() {
        ChatResetUse uses = uses();
        for (String code : new String[] {"resets_changed", "reset_refused", "unsupported"}) {
            assertTrue(uses.use(CODEX_THERE, 2, "soon"));
            answer(refused(code));
            assertNull(uses.pending(CODEX_THERE));
        }
        assertEquals("No. No reset was used.", ShadowToast.getTextOfLatestToast());
        // Nothing went out
        assertTrue(uses.use(CODEX_THERE, 2, "soon"));
        answer(ChatResetUse.Answer.of(new java.io.IOException("Connection refused")));
        assertNull(uses.pending(CODEX_THERE));
        assertEquals("There is no connection to the host. No reset was used.", ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void whatAnAnswerMeans() {
        assertEquals(ChatResetUse.Answer.Is.LOST, ChatResetUse.Answer.of(502,
            "{\"code\":\"outcome_unknown\",\"message\":\"x\",\"duplicateRisk\":true}").is);
        assertEquals(ChatResetUse.Answer.Is.LOST, ChatResetUse.Answer.of(504, "<html>").is);
        assertEquals(ChatResetUse.Answer.Is.LOST, ChatResetUse.Answer.of(502, "{\"code\":\"daemon_unreachable\"}").is);
        assertEquals(ChatResetUse.Answer.Is.NEVER_LEFT, ChatResetUse.Answer.of(502, "{\"code\":\"host_unreachable\"}").is);
        assertEquals(ChatResetUse.Answer.Is.REFUSED, ChatResetUse.Answer.of(404, "").is);
        assertEquals(ChatResetUse.Answer.Is.LOST, ChatResetUse.Answer.of(new java.io.IOException("timeout")).is);
        assertEquals(ChatResetUse.Answer.Is.LOST, ChatResetUse.Answer.of(new java.io.IOException("Connection reset")).is);
    }

    /** Over HTTP: the first answer breaks off, the second request has the same body. */
    @Test
    public void overTheWire() throws Exception {
        AtomicInteger asked = new AtomicInteger();
        try (FakeDaemon daemon = new FakeDaemon(r -> !r.startsWith("POST") ? "200 {\"usage\":[" + CODEX + "]}"
            : asked.getAndIncrement() == 0 ? null : "200 {\"outcome\":\"reset\",\"resets\":{\"available\":1}}")) {
            ChatResetUse.Account there = account(null, daemon.url());
            ChatResetUse uses = ChatResetUse.get(context);
            assertTrue(uses.use(there, 2, "soon"));
            long end = System.nanoTime() + 10_000_000_000L;
            while (uses.isRunning(there) && System.nanoTime() < end) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100));
                Thread.sleep(5);
            }
            assertFalse(uses.isRunning(there));
            List<String> posts = daemon.asked("POST /v1/usage/codex/reset ");
            assertTrue(posts.size() >= 2);
            for (String p : posts) assertEquals(posts.get(0), p);
            JSONObject body = new JSONObject(posts.get(0).substring(posts.get(0).indexOf('{')));
            assertEquals(2, body.getInt("available"));
            assertEquals("soon", body.getString("id"));
            assertTrue(body.getString("operationId").matches("[A-Za-z0-9_-]{1,64}"));
            // The numbers are read anew
            FakeDaemon.until(() -> ChatSessionHub.get().usage(daemon.url()) != null);
        }
    }

    // ---- The question

    private static Activity activity(String night) {
        RuntimeEnvironment.setQualifiers(night);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        return activity;
    }

    private ChatResetSheet sheet(Activity activity, String usage, ChatResetUse uses) throws Exception {
        ChatClient.AgentUsage known = usage(usage);
        return new ChatResetSheet(activity, 0xFF5E81AC, new ChatResetUse.Account("build", "http://x", known.agentId,
            known.agentId.equals("agy") ? "Antigravity" : "Codex"), known, false, () -> { }, uses, () -> null);
    }

    private static String said(View view) {
        return ChatPaceSheetTest.texts(view, new ArrayList<>()).toString();
    }

    @Test
    public void asksFirst() throws Exception {
        ChatResetUse uses = uses();
        ChatResetSheet sheet = sheet(activity("+notnight"), AGY, uses);
        assertTrue(sent.isEmpty());
        assertTrue(said(sheet.body), said(sheet.body).contains("No limit is reached yet"));
        assertTrue(said(sheet.body).contains("The weekly limit is not reached"));
        View use = sheet.go;
        use.performClick();
        use.performClick();
        sheet.go.performClick();
        assertEquals(1, sent.size());
        assertEquals("five", sent.get(0).kind);
        assertEquals(3, sent.get(0).available);
        assertFalse(sheet.go.isEnabled());
        answer(refused("resets_changed"));
        assertTrue(said(sheet.body).contains("None was used; look at them again."));
        assertNull(ShadowToast.getLatestToast());
        assertTrue(sheet.go.isEnabled());
        sheet.go.performClick();
        answer(done("reset"));
        assertFalse(sheet.dialog.isShowing());
    }

    @Test
    public void anOpenUseIsAskedAboutFirst() throws Exception {
        uses().use(CODEX_THERE, 2, "soon");
        ChatResetSheet sheet = sheet(activity("+notnight"), CODEX, uses());
        assertTrue(said(sheet.body).contains(ChatResetUse.UNKNOWN));
        sheet.go.performClick();
        assertEquals(sent.get(0).operationId, sent.get(1).operationId);
    }

    @Test
    public void noLineWithoutResets() throws Exception {
        Activity activity = activity("+notnight");
        ChatResetSheet.Line line = new ChatResetSheet.Line(activity, 0xFF5E81AC);
        line.bind(null, CODEX_THERE, () -> { });
        assertEquals(View.GONE, line.view.getVisibility());
        line.bind(usage(CODEX).resets, CODEX_THERE, () -> { });
        assertEquals(View.VISIBLE, line.view.getVisibility());
        line.bind(usage("{\"agentId\":\"codex\",\"resets\":{\"available\":0}}").resets, CODEX_THERE, () -> { });
        assertEquals(View.GONE, line.view.getVisibility());
        ChatResetUse.get(activity);
        uses().use(CODEX_THERE, 2, "soon");
        line.bind(null, CODEX_THERE, () -> { });
        assertEquals(View.VISIBLE, line.view.getVisibility());
    }

    // ---- Pictures, to $TPP_SCREENSHOTS

    private static Bitmap draw(View view, int w, int h) {
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), h > 0
            ? View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
            : View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        view.layout(0, 0, w, view.getMeasuredHeight());
        Bitmap bmp = Bitmap.createBitmap(w, view.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(bmp));
        return bmp;
    }

    private static void save(Bitmap bmp, String name) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        try (FileOutputStream os = new FileOutputStream(new File(dir, name))) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
        }
    }

    private static void saveDialog(Activity activity, String name) throws Exception {
        shadowOf(Looper.getMainLooper()).idle();
        save(draw(ShadowDialog.getLatestDialog().getWindow().getDecorView(),
            activity.getResources().getDisplayMetrics().widthPixels,
            activity.getResources().getDisplayMetrics().heightPixels), name);
    }

    private void pictures(String night, String suffix) throws Exception {
        Activity activity = activity(night);
        sheet(activity, CODEX, uses());
        saveDialog(activity, "resets-codex-" + suffix + ".png");
        ChatResetSheet agy = sheet(activity, AGY, uses());
        saveDialog(activity, "resets-agy-" + suffix + ".png");
        agy.go.performClick();
        saveDialog(activity, "resets-running-" + suffix + ".png");
        uses().use(CODEX_THERE, 2, "soon");
        sheet(activity, CODEX, uses());
        saveDialog(activity, "resets-open-" + suffix + ".png");
        forget();

        ChatConversationSheet.show(activity, ChatConversationSheetTest.session("codex", ",\"model\":\"gpt-6\""),
            0xFF5E81AC, usage(CODEX), cb -> { }, m -> { }, () -> { }, () -> { }, null, closed -> { }, null,
            new ChatConversationSheet.Labels() {
                @Override public void onRename() { }
                @Override public void onPin(boolean pin) { }
                @Override public ChatResetUse.Account account() { return CODEX_THERE; }
            });
        saveDialog(activity, "resets-info-" + suffix + ".png");

        int surface = androidx.core.content.ContextCompat.getColor(activity, R.color.ui_surface);
        int fg = androidx.core.content.ContextCompat.getColor(activity, R.color.ui_on_surface);
        LinearLayout cards = new LinearLayout(activity);
        cards.setOrientation(LinearLayout.VERTICAL);
        cards.setBackgroundColor(surface);
        cards.setPadding(30, 30, 30, 30);
        ChatModels.LimitHit limit = new ChatModels.LimitHit(1, 0, "You've hit your session limit", null);
        for (ChatLimit.Way way : new ChatLimit.Way[] {ChatLimit.Way.RESET, ChatLimit.Way.TERMINAL}) {
            ChatNoticeCard card = new ChatNoticeCard(activity, surface, fg, 0xFF5E81AC);
            List<ChatNoticeCard.Action> actions = new ArrayList<>();
            actions.add(new ChatNoticeCard.Action(way == ChatLimit.Way.TERMINAL ? "Open terminal"
                : activity.getString(R.string.ui_reset_saved), way != ChatLimit.Way.TERMINAL, () -> { }));
            card.show(ChatNoticeCard.Kind.WARNING, "Usage limit reached · resets 14:30", ChatLimit.body(limit, way),
                actions, null);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = 30;
            cards.addView(card.root, lp);
        }
        FrameLayout frame = new FrameLayout(activity);
        frame.addView(cards);
        save(draw(frame, activity.getResources().getDisplayMetrics().widthPixels, 0), "resets-cards-" + suffix + ".png");
    }

    @Test public void picturesLight() throws Exception { pictures("+notnight", "light"); }
    @Test public void picturesDark() throws Exception { pictures("+night", "dark"); }
}
