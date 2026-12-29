package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

import com.termux.R;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** A prompt the agent has not recorded: its images open, and what is said of the usage limit is said once. */
@RunWith(RobolectricTestRunner.class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
public class ChatUnsentPromptTest {

    private final Context context = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
        R.style.Theme_TermuxApp_DayNight_NoActionBar);
    private final ChatAdapter adapter = new ChatAdapter(context, (urls, i) -> { }, p -> { });

    private static ChatModels.Item item(String json) throws Exception {
        ChatModels.Item item = ChatModels.Item.fromJson(new JSONObject(json));
        assertNotNull(item);
        return item;
    }

    private static ChatModels.Item limit() throws Exception {
        return item("{\"id\":\"e\",\"kind\":\"system\",\"status\":\"error\",\"code\":\"rate_limit\","
            + "\"httpStatus\":429,\"text\":\"You've hit your 5-hour limit · resets 7:40pm\"}");
    }

    private static ChatModels.Item user(String id) {
        return new ChatModels.Item(id, ChatModels.Kind.USER, null, "go on", null, null, null, null, null,
            Collections.emptyList());
    }

    private static ImageView firstImage(View v) {
        if (v instanceof ImageView && "Image".contentEquals(String.valueOf(v.getContentDescription()))) {
            return (ImageView) v;
        }
        if (!(v instanceof ViewGroup)) return null;
        for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
            ImageView found = firstImage(((ViewGroup) v).getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    @Test
    public void anImageOfAFailedPromptOpens() {
        adapter.setClient(new ChatClient("http://127.0.0.1:1", null));
        Bitmap b = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        String id = adapter.addOptimisticUser("look at this", Collections.singletonList(b));
        assertEquals(id, adapter.markLastOptimisticFailed("look at this", "no", false));
        List<String> opened = new ArrayList<>();
        adapter.setOwnImageClickListener((item, index) -> opened.add(item + "#" + index));

        ChatAdapter.Holder holder = adapter.onCreateViewHolder(new FrameLayout(context), adapter.getItemViewType(0));
        adapter.onBindViewHolder(holder, 0);
        ImageView image = firstImage(holder.itemView);
        assertNotNull(image);
        assertTrue(image.performClick());
        assertEquals(Collections.singletonList(id + "#0"), opened);
    }

    @Test
    public void theConversationTellsOfTheLimitUntilItMovesOn() throws Exception {
        assertFalse(adapter.endsWithUsageLimit());
        adapter.submitList(Arrays.asList(user("1"), limit()));
        assertTrue(adapter.endsWithUsageLimit());
        // A prompt that did not arrive changes nothing
        adapter.addOptimisticUser("Resume");
        assertTrue(adapter.endsWithUsageLimit());
        adapter.upsert(user("2"));
        assertFalse(adapter.endsWithUsageLimit());
    }

    @Test
    public void otherErrorsAreNoUsageLimit() throws Exception {
        adapter.submitList(Collections.singletonList(item("{\"id\":\"e\",\"kind\":\"system\",\"status\":\"error\","
            + "\"code\":\"rate_limit\",\"httpStatus\":429,\"text\":\"Too many requests\"}")));
        assertFalse(adapter.endsWithUsageLimit());
        assertTrue(ChatErrorCard.isUsageLimit("usage_limit_exceeded", "x"));
        assertFalse(ChatErrorCard.isUsageLimit(null, "You've hit your limit"));
    }

    @Test
    public void aRetryReplacesWhatTheTerminalHoldsNow() {
        // "q" typed in the terminal since the first try: unnamed, the daemon refuses it as somebody's draft
        ChatOverlayController.SendPlan plan = ChatOverlayController.planSend("Resume", "q", false);
        assertEquals("Resume", plan.text);
        assertTrue(plan.clearFirst);
        assertEquals("q", plan.replaces);
        // The first try got as far as the composer: it only needs its Enter
        assertFalse(ChatOverlayController.planSend("Resume", "Resume", false).clearFirst);
    }

    private static View withText(View v, String text) {
        if (v instanceof android.widget.TextView && text.contentEquals(((android.widget.TextView) v).getText())) return v;
        if (!(v instanceof ViewGroup)) return null;
        for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
            View found = withText(((ViewGroup) v).getChildAt(i), text);
            if (found != null) return found;
        }
        return null;
    }

    private View bindFirst() {
        ChatAdapter.Holder holder = adapter.onCreateViewHolder(new FrameLayout(context), adapter.getItemViewType(0));
        adapter.onBindViewHolder(holder, 0);
        return holder.itemView;
    }

    @Test
    public void aFailedPromptHasItsRetryInPlainSight() throws Exception {
        List<String> retried = new ArrayList<>();
        adapter.setFailedPromptListener(new ChatAdapter.FailedPromptListener() {
            @Override
            public void onFailedPrompt(View anchor, String itemId, String text, ChatAdapter.SendFailure failure) { }

            @Override
            public void onRetryPrompt(String itemId, String text) {
                retried.add(itemId + ":" + text);
            }
        });
        String id = adapter.addOptimisticUser("Resume", Collections.emptyList());
        adapter.markLastOptimisticFailed("Resume", "no", true);
        // It may still arrive: no button that could send it twice
        assertEquals(null, withText(bindFirst(), "Send again"));
        adapter.markLastOptimisticFailed("Resume", "no", false);
        View root = bindFirst();
        View button = withText(root, "Send again");
        assertNotNull(button);
        assertTrue(button.performClick());
        assertEquals(Collections.singletonList(id + ":Resume"), retried);

        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        for (String mode : new String[] {"notnight", "night"}) {
            org.robolectric.RuntimeEnvironment.setQualifiers("+" + mode + "-xhdpi");
            Context c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
                R.style.Theme_TermuxApp_DayNight_NoActionBar);
            ChatAdapter shown = new ChatAdapter(c, (urls, i) -> { }, p -> { });
            android.widget.LinearLayout col = new android.widget.LinearLayout(c);
            col.setOrientation(android.widget.LinearLayout.VERTICAL);
            col.setBackgroundColor(androidx.core.content.ContextCompat.getColor(c, R.color.ui_surface));
            shown.setFailure(shown.addOptimisticUser("Please run the tests again", Collections.emptyList()),
                new ChatAdapter.SendFailure("no", false));
            shown.setFailure(shown.addOptimisticUser("And show me the log", Collections.emptyList()),
                new ChatAdapter.SendFailure("no", false, true));
            shown.setFailure(shown.addOptimisticUser("Thanks", Collections.emptyList()),
                new ChatAdapter.SendFailure("no", true));
            for (int i = 0; i < 3; i++) {
                ChatAdapter.Holder h = shown.onCreateViewHolder(col, shown.getItemViewType(i));
                shown.onBindViewHolder(h, i);
                col.addView(h.itemView);
            }
            col.measure(View.MeasureSpec.makeMeasureSpec(780, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            col.layout(0, 0, 780, col.getMeasuredHeight());
            Bitmap bmp = Bitmap.createBitmap(780, col.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
            col.draw(new android.graphics.Canvas(bmp));
            new java.io.File(dir).mkdirs();
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(
                new java.io.File(dir, "failed-prompt-" + mode + ".png"))) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
        }
    }

    private static View described(View v, String description) {
        if (description.contentEquals(String.valueOf(v.getContentDescription()))) return v;
        if (!(v instanceof ViewGroup)) return null;
        for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
            View found = described(((ViewGroup) v).getChildAt(i), description);
            if (found != null) return found;
        }
        return null;
    }

    @Test
    public void everyUndeliveredPromptHasItsDeleteInPlainSight() {
        List<String> deleted = new ArrayList<>();
        adapter.setFailedPromptListener(new ChatAdapter.FailedPromptListener() {
            @Override
            public void onFailedPrompt(View anchor, String itemId, String text, ChatAdapter.SendFailure failure) { }

            @Override
            public void onDeletePrompt(String itemId, String text) {
                deleted.add(itemId + ":" + text);
            }
        });
        String id = adapter.addOptimisticUser("Still?", Collections.emptyList());
        assertEquals(null, described(bindFirst(), "Delete prompt"));
        for (ChatAdapter.SendFailure failure : new ChatAdapter.SendFailure[] {
            new ChatAdapter.SendFailure("no", false), new ChatAdapter.SendFailure("no", false, true),
            new ChatAdapter.SendFailure("no", true)}) {
            deleted.clear();
            adapter.setFailure(id, failure);
            View button = described(bindFirst(), "Delete prompt");
            assertNotNull(failure.label(), button);
            assertTrue(button.performClick());
            assertEquals(Collections.singletonList(id + ":Still?"), deleted);
        }
    }

    @Test
    public void aLostConnectionIsSaidInWords() {
        assertEquals("File upload failed: the connection to the host timed out",
            ChatSendTracking.reasonOf("File upload failed: Try again"));
        assertEquals("there is no connection to the host", ChatSendTracking.reasonOf("Connection refused"));
        assertEquals("empty message", ChatSendTracking.reasonOf("empty message"));
        // Only a prompt that went out without an answer may have arrived; an upload comes before it
        assertTrue(ChatSendTracking.mayHaveArrived("Try again"));
        assertFalse(ChatSendTracking.mayHaveArrived("File upload failed: Try again"));
        assertFalse(ChatSendTracking.mayHaveArrived("Connection refused"));
    }

    @Test
    public void onlyAPromptThatNeverLeftThePhoneGoesOutByItself() {
        assertTrue(ChatSendTracking.neverLeft("File upload failed: Try again"));
        assertTrue(ChatSendTracking.neverLeft("File upload failed: Broken pipe"));
        assertTrue(ChatSendTracking.neverLeft("Connection refused"));
        // The daemon may have these: sent again they could arrive twice
        assertFalse(ChatSendTracking.neverLeft("Try again"));
        assertFalse(ChatSendTracking.neverLeft("Broken pipe"));
        assertTrue(ChatSendTracking.mayHaveArrived("Broken pipe"));
        // Closed without an answer: the host may have typed it before that
        assertTrue(ChatSendTracking.mayHaveArrived("The host did not answer"));
        assertTrue(ChatSendTracking.mayHaveArrived("Unexpected end of file from server"));
        assertFalse(ChatSendTracking.neverLeft("The host did not answer"));
        // And these are refusals
        assertFalse(ChatSendTracking.neverLeft("File upload failed: upload exceeds the 250 MiB limit"));
        assertFalse(ChatSendTracking.neverLeft("empty message"));
        assertEquals(3_000L, ChatSendTracking.waitDelayMs(0));
        assertEquals(30_000L, ChatSendTracking.waitDelayMs(50));
    }

    @Test
    public void aWaitingPictureSaysSoAndIsClearedWhenItGoes() {
        adapter.setClient(new ChatClient("http://127.0.0.1:1", null));
        String id = adapter.addOptimisticUser("", Collections.singletonList(
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)));
        adapter.setFailure(id, new ChatAdapter.SendFailure("x", false, true));
        View root = bindFirst();
        assertNotNull(withText(root, "Waiting for the connection"));
        assertNotNull(withText(root, "Send now"));
        adapter.setFailure(id, null);
        assertEquals(null, withText(bindFirst(), "Waiting for the connection"));
    }

    private static ChatModels.Item user(String id, String text, String at) throws Exception {
        return item(new JSONObject().put("id", id).put("kind", "user").put("text", text).put("timestamp", at).toString());
    }

    @Test
    public void aRestoredPromptIsNotTakenForAnOlderOneWithTheSameWords() throws Exception {
        long written = ChatWorkingIndicator.parseTimestamp("2026-12-01T12:00:00Z");
        List<String> recorded = new ArrayList<>();
        adapter.setRecordedListener(recorded::add);
        String id = adapter.restoreOptimistic("continue", Collections.emptyList(), Collections.emptyList(), written);
        adapter.submitList(Collections.singletonList(user("1", "continue", "2026-12-01T11:00:00Z")));
        assertTrue(adapter.holds(id));
        assertTrue(recorded.isEmpty());
        adapter.submitList(Arrays.asList(user("1", "continue", "2026-12-01T11:00:00Z"),
            user("2", "continue", "2026-12-01T12:00:05Z")));
        assertFalse(adapter.holds(id));
        assertEquals(Collections.singletonList(id), recorded);
    }
}
