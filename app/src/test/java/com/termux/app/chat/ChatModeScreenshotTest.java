package com.termux.app.chat;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.FrameLayout;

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

/** Renders the header with the mode chip and the mode sheet, light and dark. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
public class ChatModeScreenshotTest {
    private static final ChatHeader.Listener NONE = new ChatHeader.Listener() {
        @Override public void onMenu() { }
        @Override public void onConversations() { }
        @Override public void onModel() { }
        @Override public void onMode() { }
        @Override public void onHooks() { }
        @Override public void onActivity() { }
        @Override public void onTerminal() { }
    };

    private static ChatModels.Session session(String extra) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject("{\"id\":\"s\",\"agent\":\"claude\",\"tmuxSession\":\"m\","
            + "\"windowId\":\"@1\",\"windowIndex\":3,\"windowName\":\"refactor\",\"paneId\":\"%1\",\"cwd\":\"/x\","
            + "\"model\":\"claude-opus-4-7\"" + extra + "}"));
    }

    private static void save(View v, int w, int h, String name) throws Exception {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST));
        v.layout(0, 0, v.getMeasuredWidth(), v.getMeasuredHeight());
        Bitmap bmp = Bitmap.createBitmap(w, Math.max(1, v.getMeasuredHeight()), Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(bmp));
        File out = new File(System.getProperty("java.io.tmpdir"), name);
        try (FileOutputStream os = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
        }
        assertTrue(out.length() > 0);
        System.out.println("SCREENSHOT=" + out);
    }

    private void header(String night, String suffix) throws Exception {
        RuntimeEnvironment.setQualifiers(night);
        Context c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            com.termux.R.style.Theme_TermuxApp_DayNight_NoActionBar);
        int surface = androidx.core.content.ContextCompat.getColor(c, R.color.ui_surface);
        int w = c.getResources().getDisplayMetrics().widthPixels;
        FrameLayout stack = new FrameLayout(c);
        android.widget.LinearLayout col = new android.widget.LinearLayout(c);
        col.setOrientation(android.widget.LinearLayout.VERTICAL);
        col.setBackgroundColor(surface);
        String[][] cases = {
            {"false", ",\"permissionMode\":\"acceptEdits\""},
            {"false", ",\"permissionMode\":\"bypassPermissions\",\"hooks\":\"missing\""},
            {"false", ",\"permissionMode\":\"default\""},
            {"true", ",\"permissionMode\":\"plan\""},
            {"true", ",\"permissionMode\":\"auto\",\"hooks\":\"missing\""},
            {"true", ",\"permissionMode\":\"bypassPermissions\""}};
        for (String[] cs : cases) {
            ChatHeader h = new ChatHeader(c, Boolean.parseBoolean(cs[0]), surface, 0xFF5E81AC, NONE);
            h.bind(session(cs[1]), "idle", false);
            col.addView(h.view());
            View gap = new View(c);
            col.addView(gap, new android.widget.LinearLayout.LayoutParams(1, 24));
        }
        stack.addView(col);
        save(stack, w, 3000, "mode-header-" + suffix + ".png");
    }

    private void sheet(String night, String suffix) throws Exception {
        RuntimeEnvironment.setQualifiers(night);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        ChatModeSheet.show(activity, "acceptEdits", 0xFF5E81AC, (mode, cb) -> { });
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
        File out = new File(System.getProperty("java.io.tmpdir"), "mode-sheet-" + suffix + ".png");
        try (FileOutputStream os = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
        }
        System.out.println("SCREENSHOT=" + out);
    }

    @Test public void headerLight() throws Exception { header("+notnight", "light"); }
    @Test public void headerDark() throws Exception { header("+night", "dark"); }
    @Test public void sheetLight() throws Exception { sheet("+notnight", "light"); }
    @Test public void sheetDark() throws Exception { sheet("+night", "dark"); }
}
