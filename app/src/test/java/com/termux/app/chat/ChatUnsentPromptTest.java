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
}
