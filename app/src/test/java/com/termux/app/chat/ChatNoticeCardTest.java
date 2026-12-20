package com.termux.app.chat;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.widget.LinearLayout;

import com.termux.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.Collections;

/** The notice card above the composer: its wording and its rendering (screenshots with made-up data). */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatNoticeCardTest {

    @Test
    public void agentErrorsSplitIntoTitleAndDetails() {
        assertArrayEquals(new String[]{"API error", "Connection lost mid-response. The response above may be incomplete."},
            ChatNoticeCard.titleAndBody(":: API Error: Connection lost mid-response. The response above may be incomplete.",
                "Agent error"));
        assertArrayEquals(new String[]{"Agent error", "Something broke"},
            ChatNoticeCard.titleAndBody("⎿ Something broke", "Agent error"));
        // A long text before the colon is no title
        String long_ = "The request to the upstream server failed after several retries: timeout";
        assertEquals("Agent error", ChatNoticeCard.titleAndBody(long_, "Agent error")[0]);
    }

    @Test
    public void retriesAreWarningsWithTheirAttempt() {
        assertArrayEquals(new String[]{"Retrying · attempt 8",
                "Provider request failed with HTTP 504 (POST https://llm.example.com/v1/chat/completions)"},
            ChatNoticeCard.retryTitleAndBody("Retry due · attempt 8 · Provider request failed with HTTP 504 "
                + "(POST https://llm.example.com/v1/chat/completions)"));
        assertArrayEquals(new String[]{"Retrying · attempt 3/10", "Retrying in 12s"},
            ChatNoticeCard.retryTitleAndBody("⎿ Retrying in 12s · attempt 3/10"));
        assertEquals(null, ChatNoticeCard.retryTitleAndBody("API Error: Connection lost"));
    }

    @Test
    public void rendersReadableInDarkAndLight() throws Exception {
        render(0xFF17171C, 0xFFE6E6EA, "dark");
        render(0xFFF7F7FA, 0xFF1B1B1F, "light");
    }

    private void render(int surface, int fg, String name) throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setBackgroundColor(surface);
        column.setPadding(36, 36, 36, 36);

        ChatNoticeCard error = new ChatNoticeCard(activity, surface, fg, 0xFF8A7CFF);
        error.setFontSize(18f);
        String[] tb = ChatNoticeCard.titleAndBody(
            ":: API Error: Connection lost mid-response. The response above may be incomplete.", "Agent error");
        error.show(ChatNoticeCard.Kind.ERROR, tb[0], tb[1],
            Collections.singletonList(new ChatNoticeCard.Action("Open terminal", false, () -> { })), null);
        column.addView(error.root);

        ChatNoticeCard menu = new ChatNoticeCard(activity, surface, fg, 0xFF8A7CFF);
        menu.setFontSize(18f);
        menu.show(ChatNoticeCard.Kind.WARNING, "Menu open in terminal", "Select model",
            Arrays.asList(new ChatNoticeCard.Action("Send Esc", true, () -> { }),
                new ChatNoticeCard.Action("Open terminal", false, () -> { })), null);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = 36;
        column.addView(menu.root, lp);

        int w = 1080;
        column.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        column.layout(0, 0, w, column.getMeasuredHeight());
        assertTrue(error.title.getTextSize() >= 15 * activity.getResources().getDisplayMetrics().scaledDensity);
        Bitmap bmp = Bitmap.createBitmap(w, column.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
        column.draw(new Canvas(bmp));
        File dir = new File(System.getProperty("java.io.tmpdir"), "chat-screenshots");
        dir.mkdirs();
        try (FileOutputStream out = new FileOutputStream(new File(dir, "notice-card-" + name + ".png"))) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
