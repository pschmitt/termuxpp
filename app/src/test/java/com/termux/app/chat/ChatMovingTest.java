package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.appcompat.view.ContextThemeWrapper;
import androidx.core.content.ContextCompat;

import com.termux.R;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;

/** A conversation that moves to another host: what the daemon tells, the words, the banner and the composer. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w390dp-h844dp-night-xhdpi")
public class ChatMovingTest {
    private static final long MB = 1024 * 1024;

    private static JSONObject json(String phase) throws Exception {
        JSONObject o = new JSONObject().put("to", "build").put("phase", phase).put("bytes", 0);
        if ("copying".equals(phase)) o.put("bytes", 150 * MB).put("total", 600 * MB).put("rate", 15 * MB);
        if ("asking".equals(phase) || "closing".equals(phase)) o.put("arrived", "claude:u1");
        return o;
    }

    public static ChatMoving moving(String phase) throws Exception {
        return ChatMoving.fromJson(json(phase));
    }

    /** A conversation on the shelf that moves. */
    public static ChatShelf.Item shelved(String title) throws Exception {
        return ChatShelf.Item.parse(new JSONObject().put("id", "claude:" + title).put("agent", "claude")
            .put("title", title).put("cwd", "/home/me/backups").put("shelvedAt", System.currentTimeMillis() / 1000 - 7200)
            .put("moving", json("copying"))).withEndpoint("devbox", "unix:///tmp/tpp-chatd-devbox.sock");
    }

    // ---- the words, the same as on the web page

    @Test
    public void saysHowFarTheCopyIs() throws Exception {
        ChatMoving m = moving("copying");
        assertEquals(25, m.percent());
        assertEquals("Copying, 25%", m.stepAndPercent());
        assertEquals("Moving to build, 25%", m.line());
        assertEquals("150 MB of 600 MB, 15 MB/s, 30 s left", m.details());
        assertEquals("Read-only here until it runs on build.", m.rule());
        assertEquals("8 min left", ChatMoving.fromJson(json("copying").put("rate", MB)).left());
        assertEquals("1 h 15 min left", ChatMoving.fromJson(json("copying").put("rate", MB / 10.0)).left());
        ChatMoving unknown = ChatMoving.fromJson(new JSONObject().put("to", "build").put("phase", "copying").put("bytes", 150 * MB));
        assertEquals("150 MB", unknown.details());
        assertEquals("Moving to build", unknown.line());
        assertEquals("", ChatMoving.fromJson(json("copying").put("bytes", 0)).details());
        assertEquals("the copy can be a little more than was counted", 100,
            ChatMoving.fromJson(json("copying").put("bytes", 700 * MB)).percent());
    }

    @Test
    public void saysTheOtherSteps() throws Exception {
        assertEquals("Waiting for the agent to finish its turn", moving("waiting").line());
        assertEquals("Cloning the project on build", moving("cloning").line());
        assertEquals("Starting on build", moving("starting").line());
        assertEquals("Waiting for your answer on build", moving("asking").line());
        assertEquals("Closing the old one", moving("closing").line());
        assertEquals("a step of a newer daemon", "Moving to build", moving("polishing").line());
        assertEquals("", moving("starting").details());
        assertTrue(moving("waiting").takesAnswers());
        for (String phase : new String[] {"copying", "cloning", "starting", "asking", "closing", "polishing"}) {
            assertFalse(phase, moving(phase).takesAnswers());
        }
        assertEquals("It takes no new prompts. What it asks can still be answered.", moving("waiting").rule());
    }

    @Test
    public void writesSizesShort() {
        assertEquals("0 bytes", ChatMoving.size(0));
        assertEquals("999 bytes", ChatMoving.size(999));
        assertEquals("1.0 KB", ChatMoving.size(1000));
        assertEquals("9.5 MB", ChatMoving.size(Math.round(9.5 * MB)));
        assertEquals("1.2 GB", ChatMoving.size(Math.round(1.2 * 1024 * MB)));
    }

    // ---- the streams

    private static JSONObject session() throws Exception {
        return new JSONObject().put("id", "claude:u1").put("agent", "claude").put("paneId", "%1").put("state", "done");
    }

    @Test
    public void aHostsStreamCarriesTheProgress() throws Exception {
        HostSessionList list = new HostSessionList();
        list.apply(new JSONObject().put("type", "snapshot").put("host", "devbox").put("sessions", new JSONArray().put(session())));
        assertNull("does not move", list.sessionsFor("e", false).get(0).moving);
        JSONObject patch = new JSONObject().put("type", "session.patched").put("paneId", "%1");
        assertTrue(list.apply(patch.put("patch", new JSONObject().put("moving", json("waiting")))));
        assertTrue("every step is news", list.apply(patch.put("patch", new JSONObject().put("moving", json("copying")))));
        assertEquals(25, list.sessionsFor("e", false).get(0).moving.percent());
        assertFalse(list.apply(patch.put("patch", new JSONObject().put("moving", json("copying")))));
        assertTrue(list.apply(patch.put("patch", new JSONObject().put("moving", JSONObject.NULL))));
        assertNull("it is over", list.sessionsFor("e", false).get(0).moving);
    }

    @Test
    public void theGatewayCarriesTheProgress() throws Exception {
        ChatGatewayWorld world = new ChatGatewayWorld();
        world.apply(news(new JSONObject().put("host", "").put("full", true).put("label", "devbox").put("link", "live")
            .put("sessions", new JSONArray().put(new JSONObject().put("paneId", "%1").put("new", true).put("set", session())))));
        world.apply(news(new JSONObject().put("host", "").put("sessions", new JSONArray().put(
            new JSONObject().put("paneId", "%1").put("set", new JSONObject().put("moving", json("copying")))))));
        assertEquals(25, world.get("").list.sessionsFor("e", false).get(0).moving.percent());
        world.apply(news(new JSONObject().put("host", "").put("sessions", new JSONArray().put(
            new JSONObject().put("paneId", "%1").put("unset", new JSONArray().put("moving"))))));
        assertNull(world.get("").list.sessionsFor("e", false).get(0).moving);
    }

    private static JSONObject news(JSONObject host) throws Exception {
        return new JSONObject().put("type", "news").put("hosts", new JSONArray().put(host));
    }

    @Test
    public void theShelfCarriesTheProgress() throws Exception {
        ChatShelf.Item moves = shelved("Backup");
        assertEquals(25, moves.moving.percent());
        ChatShelf.Item rests = ChatShelf.Item.parse(new JSONObject().put("id", "claude:u3").put("agent", "claude"));
        assertNull(rests.moving);
        assertEquals("a folded shelf shows what moves", Arrays.asList(moves), ChatShelf.shown(Arrays.asList(rests, moves), false));
        assertEquals(2, ChatShelf.shown(Arrays.asList(rests, moves), true).size());
        assertFalse("progress is a change", moves.equals(ChatShelf.Item.parse(new JSONObject().put("id", moves.id)
            .put("agent", "claude").put("title", "Backup").put("cwd", moves.cwd).put("shelvedAt", moves.shelvedAtMs / 1000)
            .put("moving", json("closing"))).withEndpoint(moves.host, moves.endpointUrl)));
    }

    @Test
    public void findsTheConversationOnTheOtherHost() throws Exception {
        ChatModels.Session here = ChatModels.Session.fromJson(session()).withEndpoint("devbox", "one");
        ChatModels.Session there = here.withEndpoint("build.lan", "two");
        ChatModels.Session third = here.withEndpoint("attic", "three");
        assertSame("the same ID on both", there,
            ChatOverlayController.arrivedOf(here, moving("asking"), Arrays.asList(here, third, there)));
        assertNull("a host this app does not show",
            ChatOverlayController.arrivedOf(here, moving("asking"), Arrays.asList(here, third)));
        assertNull("not there yet", ChatOverlayController.arrivedOf(here, moving("copying"), Arrays.asList(here, there)));
    }

    // ---- the banner and the composer

    private static Context context() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    private static ChatMoveBanner banner(Context context, Runnable onAnswer) {
        return new ChatMoveBanner(context, ContextCompat.getColor(context, R.color.ui_surface),
            ContextCompat.getColor(context, R.color.ui_on_surface),
            ContextCompat.getColor(context, R.color.ui_on_surface_variant), onAnswer);
    }

    private static ChatComposerBar composer(Context context) {
        return new ChatComposerBar(context, ContextCompat.getColor(context, R.color.ui_surface),
            ContextCompat.getColor(context, R.color.ui_on_surface),
            ContextCompat.getColor(context, R.color.ui_on_surface_variant), new ChatComposerBar.Listener() {
            @Override public void onAttach() { }
            @Override public void onNewConversation() { }
            @Override public void onVoice() { }
            @Override public void onSend() { }
            @Override public void onStop() { }
        });
    }

    @Test
    public void theBannerFollowsTheMove() throws Exception {
        int[] answered = {0};
        ChatMoveBanner banner = banner(context(), () -> answered[0]++);
        assertEquals(View.GONE, banner.root.getVisibility());
        banner.bind(moving("copying"), "devbox", false);
        assertEquals(View.VISIBLE, banner.root.getVisibility());
        assertEquals("Moving from devbox to build", banner.title.getText().toString());
        assertEquals("Copying, 25%", banner.step.getText().toString());
        assertEquals("150 MB of 600 MB, 15 MB/s, 30 s left. Read-only here until it runs on build.",
            banner.note.getText().toString());
        assertEquals(View.GONE, banner.answer.getVisibility());
        banner.bind(moving("asking"), "devbox", true);
        assertEquals(View.VISIBLE, banner.answer.getVisibility());
        banner.answer.performClick();
        assertEquals(1, answered[0]);
        banner.bind(moving("asking"), "devbox", false);
        assertEquals("nowhere to go from here", View.GONE, banner.answer.getVisibility());
        assertEquals("Answer it on build, in tmux or on the web page. Read-only here until it runs on build.",
            banner.note.getText().toString());
        banner.bind(moving("waiting"), null, false);
        assertEquals("Moving from here to build", banner.title.getText().toString());
        banner.bind(null, "devbox", false);
        assertEquals(View.GONE, banner.root.getVisibility());
    }

    @Test
    public void theComposerTakesNothingAndKeepsWhatIsWritten() throws Exception {
        ChatComposerBar bar = composer(context());
        bar.setAgentLabel("Claude");
        bar.input.setText("half a thought");
        bar.setLocked(moving("copying").hint());
        assertTrue(bar.isLocked());
        assertFalse(bar.input.isEnabled());
        assertFalse(bar.attachBtn.isEnabled());
        assertFalse(bar.micBtn.isEnabled());
        assertEquals("half a thought", bar.input.getText().toString());
        assertEquals("Read-only: moving to build", bar.input.getHint().toString());
        bar.setAgentLabel("Claude");
        assertEquals("Read-only: moving to build", bar.input.getHint().toString());
        bar.setLocked(null);
        assertTrue(bar.input.isEnabled());
        assertTrue(bar.attachBtn.isEnabled());
        assertEquals("Message Claude…", bar.input.getHint().toString());
    }

    private static ChatMove move(String phase, JSONObject more) throws Exception {
        more.put("id", 3).put("from", "").put("to", "build").put("session", "claude:u1").put("title", "Fix it").put("phase", phase);
        return ChatMove.fromJson(more);
    }

    private static ChatMove failed() throws Exception {
        return move("failed", new JSONObject().put("message", "The agent there ended right after it started.")
            .put("said", new JSONArray().put("error: cannot read the settings").put("exit 1")));
    }

    @Test
    public void theBannerSaysWhyAMoveFailed() throws Exception {
        ChatMoveBanner banner = banner(context(), () -> { });
        banner.bind(moving("copying"), "devbox", false, move("copying", new JSONObject()), true);
        assertEquals(View.VISIBLE, banner.cancel.getVisibility());
        assertEquals(View.GONE, banner.again.getVisibility());
        banner.bind(moving("closing"), "devbox", false, move("closing", new JSONObject()), true);
        assertEquals("too late", View.GONE, banner.cancel.getVisibility());
        banner.bind(moving("copying"), "devbox", false, null, true);
        assertEquals("another gateway moves it", View.GONE, banner.cancel.getVisibility());
        banner.bind(null, "devbox", false, failed(), true);
        assertEquals("Not moved to build", banner.title.getText().toString());
        assertEquals("The agent there ended right after it started.", banner.step.getText().toString());
        assertEquals("error: cannot read the settings\nexit 1", banner.said.getText().toString());
        assertEquals(View.VISIBLE, banner.again.getVisibility());
        assertEquals(View.VISIBLE, banner.dismiss.getVisibility());
        assertEquals(View.GONE, banner.cancel.getVisibility());
        banner.bind(null, "devbox", false, null, true);
        assertEquals("read", View.GONE, banner.root.getVisibility());
        banner.bind(null, "devbox", false, move("copying", new JSONObject().put("copied",
            new JSONObject().put("bytes", 150 * MB).put("total", 600 * MB))), false);
        assertEquals(View.VISIBLE, banner.root.getVisibility());
        assertEquals("Copying, 25%", banner.step.getText().toString());
        assertEquals("150 MB of 600 MB. It cannot be opened here meanwhile.", banner.note.getText().toString());
        assertEquals(View.GONE, banner.said.getVisibility());
        banner.bind(null, "devbox", false, move("cancelled", new JSONObject()), false);
        assertEquals(View.GONE, banner.root.getVisibility());
    }

    // ---- the sheet

    private static final class Moves implements ChatMoveSheet.Moves {
        ChatMove current;
        ChatClient.Callback<ChatMove.Plan> planned;
        ChatClient.Callback<ChatMove> started;
        String accepted;
        boolean open;
        boolean left;

        @NonNull @Override public java.util.List<ChatMove.Place> places() {
            return Arrays.asList(new ChatMove.Place("build", "build", true), new ChatMove.Place("attic", "attic", false));
        }
        @Override public ChatMove current() { return current; }
        @Override public ChatMove byId(long id) { return current; }
        @Override public ChatMoving progress() { return null; }
        @Override public void plan(@NonNull String to, boolean leave, @NonNull ChatClient.Callback<ChatMove.Plan> callback) {
            planned = callback;
            left = leave;
        }
        @Override public void start(@NonNull String to, @NonNull JSONArray codes, boolean there, boolean leave,
                                    @NonNull ChatClient.Callback<ChatMove> callback) {
            accepted = codes.toString();
            open = there;
            left = leave;
            started = callback;
        }
    }

    private static ChatMove.Subject subject(ChatMove.Subject.Kind kind) {
        return new ChatMove.Subject(kind, "devbox", "unix:///x", "claude:u1", "Fix the login page");
    }

    private static ChatMove.Plan plan() throws Exception {
        return new ChatMove.Plan(new JSONObject().put("busy", "working").put("notes", new JSONArray()
            .put(new JSONObject().put("code", "tasks").put("text", "One background task stops.").put("items", new JSONArray().put("npm run watch")))
            .put(new JSONObject().put("code", "commit").put("text", "The project on build is at another commit."))
            .put(new JSONObject().put("code", "folders").put("text", "These folders go along:").put("items",
                new JSONArray().put("~/.cache/agents/website, 420 MB").put("/tmp/agent/scratch, 1.3 MB")))));
    }

    private static ChatMove.Plan withTree(boolean goes) throws Exception {
        JSONObject note = goes ? new JSONObject().put("code", "tree")
            .put("text", "1 commit that is not pushed and 2 files that are not committed go along.")
            .put("items", new JSONArray().put("src/login.rs").put("docs/login.md"))
            : new JSONObject().put("code", "dirty").put("text", "2 changed files are not committed and will stay here.");
        return new ChatMove.Plan(new JSONObject().put("tree", goes ? "goes" : "stays").put("notes", new JSONArray().put(note)));
    }

    @Test
    public void theProjectsChangesGoAlongUnlessSwitchedOff() throws Exception {
        Moves moves = new Moves();
        ChatMoveSheet sheet = ChatMoveSheet.show(themed(), 0xFFD97757, subject(ChatMove.Subject.Kind.OPEN), moves);
        ((View) find(sheet.body, "build").getParent()).performClick();
        assertFalse("they go along by default", moves.left);
        moves.planned.onSuccess(withTree(true));
        String label = "Take the project's changes along";
        assertTrue(((View) find(sheet.body, label).getParent()).isSelected());
        assertTrue(find(sheet.body, "Move").isEnabled());
        ((View) find(sheet.body, label).getParent()).performClick();
        assertTrue(moves.left);
        assertFalse(((View) find(sheet.body, label).getParent()).isSelected());
        assertFalse("what it shows is not what was chosen", find(sheet.body, "Move").isEnabled());
        // Quickly back: only the last answer counts
        ChatClient.Callback<ChatMove.Plan> late = moves.planned;
        ((View) find(sheet.body, label).getParent()).performClick();
        moves.planned.onSuccess(withTree(true));
        late.onSuccess(withTree(false));
        assertTrue(find(sheet.body, "Move").isEnabled());
        ((View) find(sheet.body, label).getParent()).performClick();
        moves.planned.onSuccess(withTree(false));
        assertNotNull(find(sheet.body, "2 changed files are not committed and will stay here."));
        moves.left = false;
        find(sheet.body, "Move").performClick();
        assertTrue(moves.left);
        assertEquals("[\"dirty\"]", moves.accepted);
    }

    @Test
    public void withNothingToChooseThereIsNoSwitch() throws Exception {
        Moves moves = new Moves();
        ChatMoveSheet sheet = ChatMoveSheet.show(themed(), 0xFFD97757, subject(ChatMove.Subject.Kind.OPEN), moves);
        ((View) find(sheet.body, "build").getParent()).performClick();
        moves.planned.onSuccess(plan());
        assertNull(find(sheet.body, "Take the project's changes along"));
    }

    private static View find(View in, String text) {
        if (in instanceof android.widget.TextView && text.contentEquals(((android.widget.TextView) in).getText())) return in;
        if (in instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) in).getChildCount(); i++) {
            View found = find(((ViewGroup) in).getChildAt(i), text);
            if (found != null) return found;
        }
        return null;
    }

    private static Context themed() {
        android.app.Activity activity = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().get();
        return new ContextThemeWrapper(activity, R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    @Test
    public void theSheetAsksWhereAndWhatMayStayBehind() throws Exception {
        Moves moves = new Moves();
        ChatMoveSheet sheet = ChatMoveSheet.show(themed(), 0xFFD97757, subject(ChatMove.Subject.Kind.OPEN), moves);
        assertNotNull("said before anything is moved", find(sheet.body,
            "What you typed in the agent's terminal and have not sent does not go along."));
        assertFalse(((View) find(sheet.body, "attic").getParent()).isEnabled());
        ((View) find(sheet.body, "build").getParent()).performClick();
        moves.planned.onSuccess(plan());
        assertNotNull(find(sheet.body, "The project on build is at another commit."));
        assertNotNull(find(sheet.body, "The agent finishes its turn first."));
        assertNull("nothing starts by itself", moves.started);
        find(sheet.body, "Move").performClick();
        assertEquals("[\"tasks\",\"commit\",\"folders\"]", moves.accepted);
        moves.started.onError("The agent is not there.");
        assertNotNull(find(sheet.body, "The agent is not there."));
        find(sheet.body, "Back").performClick();
        ((View) find(sheet.body, "build").getParent()).performClick();
        moves.planned.onSuccess(plan());
        find(sheet.body, "Move").performClick();
        moves.started.onSuccess(move("waiting", new JSONObject()));
        assertFalse(sheet.dialog.isShowing());
    }

    @Test
    public void aRecordedOneIsOpenedThereOnlyWhenAskedFor() throws Exception {
        Moves moves = new Moves();
        ChatMoveSheet sheet = ChatMoveSheet.show(themed(), 0xFFD97757, subject(ChatMove.Subject.Kind.RECORDED), moves);
        assertNull(find(sheet.body, "What you typed in the agent's terminal and have not sent does not go along."));
        ((View) find(sheet.body, "Open it there").getParent()).performClick();
        ((View) find(sheet.body, "build").getParent()).performClick();
        moves.planned.onSuccess(new ChatMove.Plan(new JSONObject()));
        assertEquals("nothing to agree to", "[]", moves.accepted);
        assertTrue(moves.open);
        moves.current = move("copying", new JSONObject());
        moves.started.onSuccess(moves.current);
        assertTrue("it has no row that tells", sheet.dialog.isShowing());
        assertNotNull(find(sheet.body, "Moving from devbox to build"));
    }

    // ---- pictures, to $TPP_SCREENSHOTS

    private void sheetPicture(File dir, String theme) throws Exception {
        String[] names = {"where", "plan", "tree", "failed", "recorded"};
        for (String name : names) {
            Moves moves = new Moves();
            if (name.equals("failed")) moves.current = failed();
            Context context = themed();
            ChatMoveSheet sheet = ChatMoveSheet.show(context, ContextCompat.getColor(context, R.color.ui_service_running),
                subject(name.equals("recorded") ? ChatMove.Subject.Kind.RECORDED : ChatMove.Subject.Kind.OPEN), moves);
            if (name.equals("plan")) {
                ((View) find(sheet.body, "build").getParent()).performClick();
                moves.planned.onSuccess(plan());
            }
            if (name.equals("tree")) {
                ((View) find(sheet.body, "build").getParent()).performClick();
                moves.planned.onSuccess(withTree(true));
            }
            View content = (View) sheet.body.getParent().getParent();
            content.measure(View.MeasureSpec.makeMeasureSpec(780, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            content.layout(0, 0, content.getMeasuredWidth(), content.getMeasuredHeight());
            Bitmap bitmap = Bitmap.createBitmap(content.getWidth(), content.getHeight(), Bitmap.Config.ARGB_8888);
            content.draw(new Canvas(bitmap));
            try (FileOutputStream out = new FileOutputStream(new File(dir, "move-" + name + "-" + theme + ".png"))) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
            sheet.dialog.dismiss();
        }
    }

    @Test public void screenshotsDark() throws Exception { screenshots("dark"); }

    @Test
    @Config(qualifiers = "w390dp-h844dp-notnight-xhdpi")
    public void screenshotsLight() throws Exception { screenshots("light"); }

    private void screenshots(@NonNull String theme) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        sheetPicture(new File(dir), theme);
        Context context = context();
        float d = context.getResources().getDisplayMetrics().density;
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setBackgroundColor(ContextCompat.getColor(context, R.color.ui_surface));
        for (String phase : new String[] {"waiting", "copying", "starting", "asking", "asking-elsewhere", "failed"}) {
            ChatMoveBanner banner = banner(context, () -> { });
            String real = phase.replace("-elsewhere", "");
            banner.bind("failed".equals(phase) ? null : moving(real), "devbox", "asking".equals(phase),
                "failed".equals(phase) ? failed() : move(real, new JSONObject()), true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Math.round(12 * d);
            column.addView(banner.root, lp);
        }
        for (boolean written : new boolean[] {false, true}) {
            ChatComposerBar bar = composer(context);
            bar.setLayout(ChatComposerBar.Layout.TRADITIONAL);
            bar.bindAgent(ChatModels.Session.fromJson(session().put("model", "claude-opus-4-7").put("effort", "high")), true);
            if (written) bar.input.setText("And then update the changelog");
            bar.setLocked(moving("copying").hint());
            bar.update(false, false, 0xFFD97757);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(Math.round(8 * d), 0, Math.round(8 * d), Math.round(12 * d));
            column.addView(bar.pill, lp);
        }
        column.measure(View.MeasureSpec.makeMeasureSpec(Math.round(390 * d), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        column.layout(0, 0, column.getMeasuredWidth(), column.getMeasuredHeight());
        Bitmap bitmap = Bitmap.createBitmap(column.getWidth(), column.getHeight(), Bitmap.Config.ARGB_8888);
        column.draw(new Canvas(bitmap));
        try (FileOutputStream out = new FileOutputStream(new File(dir, "moving-banner-" + theme + ".png"))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        assertNotNull(bitmap);
    }
}
