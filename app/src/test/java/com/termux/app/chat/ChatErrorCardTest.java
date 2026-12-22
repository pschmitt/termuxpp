package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.text.util.Linkify;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.termux.R;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Collections;

/** The error card of the conversation: its wording, the wire format it reads, and its rendering (made-up data). */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatErrorCardTest {

    private static final String CLAUDE_TEXT = "API Error: 500 Post \"http://127.0.0.1:18000/v1/chat/completions\": "
        + "read tcp 127.0.0.1:50000->127.0.0.1:18000: read: connection reset by peer. "
        + "See https://example.invalid/status for the provider's state.";

    @Test
    public void claudesApiErrorMovesItsStatusIntoTheTitle() {
        ChatErrorCard.Text t = ChatErrorCard.textOf("server_error", 500, CLAUDE_TEXT, false);
        assertEquals("Server error · 500", t.title);
        assertTrue(t.body.startsWith("Post \"http://127.0.0.1:18000"));
        // The status also comes from the text when the record has none
        assertEquals("Server error · 500", ChatErrorCard.textOf("server_error", 0, CLAUDE_TEXT, false).title);
    }

    @Test
    public void titlesFollowTheCode() {
        assertEquals("Rate limit", ChatErrorCard.textOf("rate_limit", 0, "Too many requests", false).title);
        // A used-up plan comes as a rate limit from Claude
        assertEquals("Usage limit reached", ChatErrorCard.textOf("rate_limit", 429,
            "You've hit your 5-hour limit · resets 7:40pm", false).title);
        assertEquals("Usage limit reached",
            ChatErrorCard.textOf("usage_limit_exceeded", 0, "You've hit your usage limit.", false).title);
        assertEquals("Free limit reached · 429",
            ChatErrorCard.textOf("provider.free-limit", 429, "Free limit reached", false).title);
        // A status below 400 says nothing (OpenCode records 200 for a broken transport)
        assertEquals("Connection error", ChatErrorCard.textOf("provider.transport", 200, "reset", false).title);
        assertEquals("Spend limit hit", ChatErrorCard.textOf("spend_limit.hit", 0, "x", false).title);
        // No code: "API error" for Claude's prefix, else "Error"
        assertEquals("API error · 529", ChatErrorCard.textOf(null, 0, "API Error: 529 overloaded", false).title);
        assertEquals("Error", ChatErrorCard.textOf(null, 0, "Something broke", false).title);
        assertEquals("API error", ChatErrorCard.textOf("unknown", 0, "API Error: boom", false).title);
        assertEquals("boom", ChatErrorCard.textOf("unknown", 0, "API Error: boom", false).body);
    }

    @Test
    public void aCodeAloneAsMessageLeavesNoBody() {
        assertEquals("", ChatErrorCard.textOf("server_error", 0, "server_error", false).body);
    }

    @Test
    public void retriesAreTitledRetrying() {
        ChatErrorCard.Text t = ChatErrorCard.textOf("response_stream_disconnected", 0, "Reconnecting... 2/5", true);
        assertEquals("Retrying", t.title);
        assertEquals("Reconnecting... 2/5", t.body);
        assertEquals("Retrying · attempt 3/10",
            ChatErrorCard.textOf(null, 0, "Retrying in 12s · attempt 3/10", true).title);
    }

    @Test
    public void theWireFormatIsRead() throws Exception {
        ChatModels.Item item = ChatModels.Item.fromJson(new JSONObject(
            "{\"id\":\"err-1\",\"kind\":\"system\",\"text\":\"API Error: 500 x\",\"status\":\"error\","
                + "\"code\":\"server_error\",\"httpStatus\":500}"));
        assertTrue(item.isAgentError());
        assertEquals("server_error", item.errorCode);
        assertEquals(500, item.httpStatus);
        // A notice of a background task is no error
        ChatModels.Item notice = ChatModels.Item.fromJson(new JSONObject(
            "{\"id\":\"s\",\"kind\":\"system\",\"text\":\"Done\",\"status\":\"ok\"}"));
        assertFalse(notice.isAgentError());
        // A change of code is a change of the item
        ChatModels.Item other = ChatModels.Item.fromJson(new JSONObject(
            "{\"id\":\"err-1\",\"kind\":\"system\",\"text\":\"API Error: 500 x\",\"status\":\"error\","
                + "\"code\":\"rate_limit\",\"httpStatus\":500}"));
        assertFalse(item.contentEquals(other));
    }

    @Test
    public void tapOpensTheFoldedMessage() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        LinearLayout root = new LinearLayout(activity);
        StringBuilder longText = new StringBuilder("API Error: ");
        for (int i = 0; i < 40; i++) longText.append("line ").append(i).append('\n');
        ChatModels.Item item = error("e", longText.toString(), "server_error", 500, "error");
        ChatErrorCard.bind(activity, root, item, 16f, 0xFF141118, 0xFFE6E6EA, null, t -> t);
        TextView body = findBody(root);
        assertEquals(ChatErrorCard.COLLAPSED_LINES, body.getMaxLines());
        body.performClick();
        assertEquals(Integer.MAX_VALUE, body.getMaxLines());
        body.performClick();
        assertEquals(ChatErrorCard.COLLAPSED_LINES, body.getMaxLines());
    }

    private static TextView findBody(View v) {
        if (v instanceof TextView && ((TextView) v).getMaxLines() != Integer.MAX_VALUE
            && ((TextView) v).isTextSelectable()) return (TextView) v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                TextView found = findBody(g.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static ChatModels.Item error(String id, String text, String code, int status, String state) {
        return new ChatModels.Item(id, ChatModels.Kind.SYSTEM, null, text, null, null, null, null, state,
            Collections.emptyList(), Collections.emptyList(), code, status);
    }

    @Test
    public void rendersReadableInDarkAndLight() throws Exception {
        render(0xFF141118, 0xFFE6E6EA, "dark");
        render(0xFFFCF8FF, 0xFF1B1B1F, "light");
    }

    private void render(int surface, int fg, String name) throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setBackgroundColor(surface);
        column.setPadding(54, 36, 54, 36);

        ChatModels.Item[] items = {
            error("e1", CLAUDE_TEXT, "server_error", 500, "error"),
            error("e2", "You've hit your usage limit. Try again at 5:00 PM.", "usage_limit_exceeded", 0, "error"),
            error("e3", "Reconnecting... 2/5", "response_stream_disconnected", 0, "retrying"),
        };
        for (ChatModels.Item item : items) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, 18, 0, 18);
            ChatErrorCard.bind(activity, row, item, 16f, surface, fg, null, text -> {
                android.text.SpannableString s = new android.text.SpannableString(text);
                Linkify.addLinks(s, Linkify.WEB_URLS);
                return s;
            });
            column.addView(row);
        }
        int w = 1080;
        column.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        column.layout(0, 0, w, column.getMeasuredHeight());
        Bitmap bmp = Bitmap.createBitmap(w, column.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
        column.draw(new Canvas(bmp));
        File dir = new File(System.getProperty("java.io.tmpdir"), "chat-screenshots");
        dir.mkdirs();
        try (FileOutputStream out = new FileOutputStream(new File(dir, "error-card-" + name + ".png"))) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
