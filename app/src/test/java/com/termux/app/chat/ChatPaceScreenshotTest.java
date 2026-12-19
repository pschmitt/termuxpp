package com.termux.app.chat;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;

import org.json.JSONObject;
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
import java.util.ArrayList;
import java.util.List;

/** Renders the pace sheet and the mode sheet with its hooks note, light and dark. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
public class ChatPaceScreenshotTest {
    private static ChatModels.Session session(String extra) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject("{\"id\":\"s\",\"agent\":\"claude\",\"tmuxSession\":\"m\","
            + "\"windowId\":\"@1\",\"windowIndex\":3,\"windowName\":\"refactor\",\"paneId\":\"%1\",\"cwd\":\"/x\","
            + "\"model\":\"claude-opus-4-7\"" + extra + "}"));
    }

    private static void save(Bitmap bmp, String name) throws Exception {
        File out = new File(System.getProperty("java.io.tmpdir"), name);
        try (FileOutputStream os = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
        }
        assertTrue(out.length() > 0);
        System.out.println("SCREENSHOT=" + out);
    }

    private void dialogShot(Activity activity, String name) throws Exception {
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
        save(bmp, name);
    }

    private static ChatClient.AgentUsage usage() throws Exception {
        java.time.Instant reset = java.time.Instant.now().plusSeconds(3L * 24 * 3600 + 5 * 3600);
        return ChatPaceSheetTest.usage("{\"agentId\":\"claude-work\",\"primaryPercent\":38,\"reset\":\"7:53 PM\","
            + "\"secondaryPercent\":61,\"weeklyPercent\":61,\"weeklyResetAt\":\"" + reset + "\","
            + "\"pace\":12,\"paceSource\":\"homeassistant\"}");
    }

    private void paceSheet(String night, String suffix) throws Exception {
        RuntimeEnvironment.setQualifiers(night);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        ChatPaceSheet.show(activity, cb -> { }, "claude-work", "Claude Work", usage(), m -> { });
        dialogShot(activity, "pace-sheet-" + suffix + ".png");
    }

    private void modeSheet(String night, String suffix) throws Exception {
        RuntimeEnvironment.setQualifiers(night);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        ChatModeSheet.show(activity, "acceptEdits", 0xFF5E81AC, true, (mode, cb) -> { });
        dialogShot(activity, "mode-sheet-hooks-" + suffix + ".png");
        List<String> t = ChatPaceSheetTest.texts(
            ShadowDialog.getLatestDialog().getWindow().getDecorView(), new ArrayList<>());
        assertTrue(t.toString(), t.contains(ChatModeSheet.HOOKS_NOTE));
    }

    @Test public void paceSheetLight() throws Exception { paceSheet("+notnight", "light"); }
    @Test public void paceSheetDark() throws Exception { paceSheet("+night", "dark"); }
    @Test public void modeSheetHooksLight() throws Exception { modeSheet("+notnight", "light"); }
    @Test public void modeSheetHooksDark() throws Exception { modeSheet("+night", "dark"); }
}
