package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.widget.LinearLayout;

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

/** The notice for a daemon that speaks a newer protocol than the app: when it shows, and how (made-up data). */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatProtocolTest {
    private static JSONObject health(int protocol) throws Exception {
        return new JSONObject().put("ok", true).put("host", "devbox").put("protocol", protocol);
    }

    @Test
    public void onlyANewerDaemonIsReported() throws Exception {
        assertTrue(ChatProtocol.isNewer(health(ChatProtocol.KNOWN + 1)));
        assertFalse(ChatProtocol.isNewer(health(ChatProtocol.KNOWN)));
        assertFalse(ChatProtocol.isNewer(new JSONObject("{\"ok\":true}")));
    }

    @Test
    public void theNoticeIsAboutOneHostAndStaysClosed() throws Exception {
        ChatClient one = new ChatClient("http://localhost:1", null);
        ChatClient other = new ChatClient("http://localhost:2", null);
        ChatProtocol protocol = new ChatProtocol();
        assertFalse(protocol.shows(null));
        assertFalse(protocol.shows(one));
        protocol.onHealth(one, health(ChatProtocol.KNOWN + 1));
        assertTrue(protocol.shows(one));
        assertFalse(protocol.shows(other));
        // The answer of another host takes nothing back; one of the same host does
        protocol.onHealth(other, health(ChatProtocol.KNOWN));
        assertTrue(protocol.shows(one));
        protocol.onHealth(one, health(ChatProtocol.KNOWN));
        assertFalse(protocol.shows(one));
        // Closed: not again with the next connection
        protocol.onHealth(one, health(ChatProtocol.KNOWN + 1));
        protocol.dismiss(one);
        protocol.onHealth(one, health(ChatProtocol.KNOWN + 1));
        assertFalse(protocol.shows(one));
    }

    @Test
    public void rendersTheNotice() throws Exception {
        assertEquals("The harness on this host is newer than this app. Some things may be missing or wrong here.",
            ChatProtocol.body(""));
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        int[][] looks = {{0xFF17171C, 0xFFE6E6EA}, {0xFFF7F7FA, 0xFF1B1B1F}};
        for (int[] look : looks) {
            LinearLayout part = new LinearLayout(activity);
            part.setOrientation(LinearLayout.VERTICAL);
            part.setBackgroundColor(look[0]);
            part.setPadding(36, 36, 36, 36);
            ChatNoticeCard card = new ChatNoticeCard(activity, look[0], look[1], 0xFF8A7CFF);
            card.setFontSize(18f);
            card.show(ChatNoticeCard.Kind.INFO, ChatProtocol.TITLE, ChatProtocol.body("devbox"),
                Collections.emptyList(), () -> { });
            part.addView(card.root);
            column.addView(part);
        }
        column.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        column.layout(0, 0, 1080, column.getMeasuredHeight());
        Bitmap bmp = Bitmap.createBitmap(1080, column.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
        column.draw(new Canvas(bmp));
        File out = new File(System.getProperty("java.io.tmpdir"), "newer-daemon.png");
        try (FileOutputStream os = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
        }
        assertTrue(out.length() > 0);
    }
}
