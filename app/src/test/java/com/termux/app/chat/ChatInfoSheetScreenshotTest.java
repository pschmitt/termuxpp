package com.termux.app.chat;

import static org.junit.Assert.assertNotNull;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;

import java.io.File;
import java.io.FileOutputStream;

/** The conversation info sheet with its "Close conversation" action, made-up data, to $TPP_SCREENSHOTS. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
public class ChatInfoSheetScreenshotTest {
    private void shot(String night, String suffix) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        RuntimeEnvironment.setQualifiers(night);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        java.time.Instant weekly = java.time.Instant.now().plusSeconds(3L * 24 * 3600 + 5 * 3600);
        java.time.Instant five = java.time.Instant.now().plusSeconds(2 * 3600);
        ChatClient.AgentUsage usage = ChatPaceSheetTest.usage(
            "{\"agentId\":\"claude-work\",\"primaryPercent\":38,\"reset\":\"" + five + "\","
            + "\"secondaryPercent\":61,\"weeklyPercent\":61,\"weeklyResetAt\":\"" + weekly + "\","
            + "\"pace\":12,\"paceSource\":\"homeassistant\"}");
        ChatModels.Session s = ChatConversationSheetTest.session("claude",
            ",\"model\":\"claude-opus-4-7\",\"permissionMode\":\"acceptEdits\"");
        ChatConversationSheet.show(activity, s, 0xFF5E81AC, usage, cb -> { }, m -> { }, () -> { }, () -> { },
            null, closed -> { });
        BottomSheetDialog dialog = (BottomSheetDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        View decor = dialog.getWindow().getDecorView();
        int w = activity.getResources().getDisplayMetrics().widthPixels;
        int h = activity.getResources().getDisplayMetrics().heightPixels;
        decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, w, h);
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        decor.draw(new Canvas(bmp));
        File out = new File(dir, "info-sheet-close-" + suffix + ".png");
        try (FileOutputStream os = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
        }
        System.out.println("SCREENSHOT=" + out);
    }

    @Test public void infoSheetLight() throws Exception { shot("+notnight", "light"); }
    @Test public void infoSheetDark() throws Exception { shot("+night", "dark"); }
}
