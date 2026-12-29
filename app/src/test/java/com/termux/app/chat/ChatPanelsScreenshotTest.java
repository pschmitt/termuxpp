package com.termux.app.chat;

import static org.junit.Assert.assertNotNull;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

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

/** The chip row and the drawer in the composer (closed, open, the armed Close), light and dark, made-up data ({@code TPP_SCREENSHOTS} is the output). */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h740dp-xxhdpi")
public class ChatPanelsScreenshotTest {
    @Test public void light() throws Exception { render("light"); }

    @Test
    @Config(qualifiers = "w360dp-h740dp-night-xxhdpi")
    public void dark() throws Exception { render("dark"); }

    private static final String[] LOG = {
        "\u001b[90m> Task :app:compileDebugJavaWithJavac\u001b[0m",
        "\u001b[90m> Task :app:mergeDebugNativeLibs\u001b[0m",
        "> Task :app:testDebugUnitTest",
        "ChatAdapterTest > ownPromptSurvives \u001b[32mPASSED\u001b[0m",
        "ChatChipsTest > seedsOwnThumb \u001b[32mPASSED\u001b[0m",
        "ChatPanelsTest > floatsByDefault \u001b[32mPASSED\u001b[0m",
        "\u001b[33mw: ChatOverlayController.java:2468 deprecated\u001b[0m",
        "> Task :app:assembleDebug",
        "  packaging arm64-v8a, armeabi-v7a, x86, x86_64",
        "\u001b[1;32mBUILD SUCCESSFUL\u001b[0m in 4m 54s",
        "GRADLE_RC=0",
        "", ""};

    private static final String[] TABLE = {
        "\u001b[1mbuild of the phone app\u001b[0m",
        "\u250c\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u252c\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u252c\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2510",
        "\u2502 step           \u2502 state      \u2502 time     \u2502",
        "\u251c\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u253c\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u253c\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2524",
        "\u2502 unit tests     \u2502 \u001b[32mdone\u001b[0m       \u2502 4m 54s   \u2502",
        "\u2502 release build  \u2502 \u001b[33mrunning\u001b[0m    \u2502 1m 12s   \u2502",
        "\u2514\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2534\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2534\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2518"};

    private static final String[] WIDE = {
        "> Task :app:testDebugUnitTest",
        "ChatPanelsTest > linesMuchTooWideWrapAtTheFullSize \u001b[32mPASSED\u001b[0m in 0.214 s, 48 tests completed, 2 skipped",
        "\u001b[33mw: ChatOverlayController.java:2468:17 'getColor(int)' is deprecated, use the one that takes a theme\u001b[0m",
        "\u001b[1;32mBUILD SUCCESSFUL\u001b[0m in 4m 54s"};

    private String[] log = LOG;

    private String snapshot(boolean running, Integer exit) throws Exception {
        JSONObject o = new JSONObject();
        o.put("type", "snapshot");
        o.put("lines", new JSONArray(Arrays.asList(log)));
        o.put("running", running);
        o.put("exitStatus", exit == null ? JSONObject.NULL : exit);
        return o.toString();
    }

    private void render(String mode) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        draw(dir, "panels-closed-" + mode, 0);
        draw(dir, "panels-close-" + mode, 2);
        draw(dir, "panels-one-running-" + mode, 5);
        for (int i = 1; i < 4; i++) {
            pulledOut = i / 4f;
            draw(dir, "panels-out-" + i + "-" + mode, 6);
        }
        log = TABLE;
        draw(dir, "panels-log-table-" + mode, 7);
        log = WIDE;
        draw(dir, "panels-log-wide-" + mode, 7);
        log = LOG;
        for (ChatPanels.Layout l : ChatPanels.Layout.values()) {
            layout = l;
            String name = l.name().toLowerCase(java.util.Locale.ROOT);
            draw(dir, "panels-" + name + "-" + mode, 1);
            draw(dir, "panels-" + name + "-maximized-" + mode, 4);
            draw(dir, "panels-" + name + "-running-" + mode, 7);
            draw(dir, "panels-" + name + "-stop-" + mode, 8);
        }
    }

    private ChatPanels.Layout layout = ChatPanels.Layout.TABS;
    private float pulledOut;

    private void draw(String dir, String name, int scene) throws Exception {
        Context c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
        int surface = ContextCompat.getColor(c, R.color.ui_surface);
        int fg = ContextCompat.getColor(c, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(c, R.color.ui_on_surface_variant);
        float d = c.getResources().getDisplayMetrics().density;
        ChatPanels panels = new ChatPanels(c, surface, fg, muted, 0xFFD97757, () -> null);

        ChatOverlayLayout root = new ChatOverlayLayout(c);
        root.setBackgroundColor(surface);
        ChatHeader header = new ChatHeader(c, surface, 0xFFD97757, new ChatHeader.Listener() {
            @Override public void onMenu() { }
            @Override public void onDetails() { }
            @Override public void onTerminal() { }
        });
        root.addView(header.view(), new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout list = new FrameLayout(c);
        TextView chat = new TextView(c);
        chat.setText("The tests and the debug build run on a worker now. The log is in the panel; I will install it "
            + "on p11 once it is through.");
        chat.setTextColor(fg);
        chat.setTextSize(16f);
        chat.setPadding(Math.round(16 * d), Math.round(16 * d), Math.round(16 * d), 0);
        list.addView(chat, new FrameLayout.LayoutParams(-1, -2));
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));

        ChatComposerBar bar = new ChatComposerBar(c, surface, fg, muted, new ChatComposerBar.Listener() {
            @Override public void onAttach() { }
            @Override public void onVoice() { }
            @Override public void onSend() { }
            @Override public void onStop() { }
        });
        panels.setPanelsListener(() -> header.setBackground(panels.panels(), java.util.Collections.emptyList()));
        panels.setBackAction(() -> { });
        bar.update(false, false, 0xFFD97757);
        LinearLayout composer = new LinearLayout(c);
        composer.addView(bar.pill, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(composer, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        ChatPanelPlace place = new ChatPanelPlace(root, header, list, composer, bar, panels);
        place.setLayout(layout);
        panels.setOverlayHeightPx(Math.round(740 * d));

        ChatModels.Panel build = new ChatModels.Panel("%31", "gradle tests+build", scene != 1 && scene != 4, scene == 1 || scene == 4 ? 0 : null);
        ChatModels.Panel deploy = new ChatModels.Panel("%32", "deploy fnuc", false, 0);
        ChatModels.Panel failed = new ChatModels.Panel("%33", "nix flake check", false, 1);
        if (scene == 7 || scene == 8) {
            panels.bind(Arrays.asList(failed, deploy, build), "a@x");
            panels.open("%31");
            panels.onStreamMessage(snapshot(true, null));
            if (scene == 8) panels.endForTest().performClick();
        } else if (scene == 1 || scene == 4) {
            panels.bind(Arrays.asList(failed, deploy, build), "a@x");
            panels.open("%31");
            panels.onStreamMessage(snapshot(false, 0));
            if (scene == 4) panels.maximizeForTest();
        } else {
            panels.bind(scene == 5 ? java.util.Collections.singletonList(build) : Arrays.asList(failed, deploy, build),
                "a@x");
            if (scene == 6) {
                // Closed and laid out first, as when a finger pulls it out
                root.measure(View.MeasureSpec.makeMeasureSpec(Math.round(360 * d), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(Math.round(740 * d), View.MeasureSpec.EXACTLY));
                root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
                panels.open("%32");
                panels.setOpenForTest(pulledOut);
            }
            if (scene == 2) panels.onChipLongPressed("%31");
        }

        int w = Math.round(360 * d);
        int h = Math.round(740 * d);
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, w, h);
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(bmp));
        assertNotNull(bmp);
        try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
