package com.termux.app.chat;

import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.text.SpannableString;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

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
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The header in every state, narrow and wide, and the list behind its button; made-up data. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
public class ChatHeaderWebScreenshotTest {
    private static ChatModels.Session session(String agent, String name, String tmux, String host, String model,
                                              String effort) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject("{\"id\":\"s\",\"agent\":\"" + agent
            + "\",\"tmuxSession\":\"$0\",\"tmuxSessionName\":\"" + tmux + "\",\"windowId\":\"@1\",\"windowIndex\":7,"
            + "\"windowName\":\"" + name + "\",\"paneId\":\"%1\",\"cwd\":\"/x\",\"model\":\"" + model
            + "\",\"effort\":\"" + effort + "\"}")).withEndpoint(host, "http://h");
    }

    private static List<ChatModels.Panel> panels(boolean failed) {
        ChatModels.PanelProgress steps = new ChatModels.PanelProgress(Arrays.asList(
            new ChatModels.PanelProgress.Step("Copy", 1, 2), new ChatModels.PanelProgress.Step("Verify", 2, 0),
            new ChatModels.PanelProgress.Step("Switch over", 0, 0)), 1);
        ChatModels.Panel progress = new ChatModels.Panel("%3", "Deploy", true, null, "progress", null, steps);
        return failed ? Arrays.asList(progress, new ChatModels.Panel("%2", "nix flake check", false, 1))
            : Collections.singletonList(progress);
    }

    @org.junit.After
    public void forgetLooks() {
        com.termux.app.HostLooks.tell(new org.json.JSONObject());
    }

    private void headers(String night, String suffix, int widthDp) throws Exception {
        com.termux.app.HostLooks.tell(new org.json.JSONObject("{\"devbox\":{\"color\":\"#ff00af\",\"icon\":\"laptop\"},"
            + "\"pi\":{\"color\":\"#5c5cff\",\"icon\":\"board\"},\"nas\":{\"color\":\"#00cdcd\",\"icon\":\"nas\"}}"));
        RuntimeEnvironment.setQualifiers("w" + widthDp + "dp-h891dp-" + night + "-xxhdpi");
        Context c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
        int surface = ContextCompat.getColor(c, R.color.ui_surface);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(surface);
        ChatModels.Task task = new ChatModels.Task("t", "shell", "make", null, "running", 1, 0, null);
        ChatModels.Task ended = new ChatModels.Task("u", "shell", "make", null, "completed", 1,
            System.currentTimeMillis(), null);
        String longName = "Migrate the conversation list to the new sheet and keep every entry point";
        Object[][] cases = {
            {"claude", "Web header", "main", "devbox", "working", 12.0, "none", 0},
            {"codex", "Fix the flaky test", "main", "devbox", "waiting", -6.0, "failed", 2},
            {"claude", longName, "work", "a-rather-long-hostname", "working", 22.0, "progress", 12},
            {"opencode", "Release notes", "main", "devbox", "done", null, "ended", 0},
            {"claude", "Error case", "dev", "devbox", "error", null, "panel", 0},
            {"claude", "Idle", "main", "devbox", "idle", null, "none", 0},
            {"claude", "Compacting case", "main", "devbox", "compacting", null, "none", 0}};
        for (Object[] cs : cases) {
            ChatHeader h = new ChatHeader(c, surface, 0xFF5E81AC, new ChatHeader.Listener() {
                @Override public void onMenu() { }
                @Override public void onDetails() { }
                @Override public void onTerminal() { }
            });
            boolean compacting = "compacting".equals(cs[4]);
            h.bind(session((String) cs[0], (String) cs[1], (String) cs[2], (String) cs[3], "claude-opus-5-6",
                "xhigh"), compacting ? "working" : (String) cs[4]);
            h.setCompacting(compacting);
            h.setPace((Double) cs[5]);
            h.setAsking((Integer) cs[7]);
            String b = (String) cs[6];
            if (b.equals("failed")) {
                h.setBackground(panels(true), Arrays.asList(task, task));
            } else if (b.equals("progress")) {
                h.setBackground(panels(false), Collections.singletonList(task));
            } else if (b.equals("ended")) {
                h.setBackground(Collections.emptyList(), Collections.singletonList(ended));
            } else if (b.equals("panel")) {
                h.setPanel(new SpannableString("nix flake check  exit 1"), null);
            }
            col.addView(h.view());
        }
        float d = c.getResources().getDisplayMetrics().density;
        int w = Math.round(widthDp * d);
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        col.layout(0, 0, w, col.getMeasuredHeight());
        save(col, w, col.getMeasuredHeight(), "web-header-" + widthDp + "-" + suffix + ".png");
    }

    private static void save(View v, int w, int h, String name) throws Exception {
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(bmp));
        File out = new File(System.getProperty("java.io.tmpdir"), name);
        try (FileOutputStream os = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
        }
        assertTrue(out.length() > 0);
        System.out.println("SCREENSHOT=" + out);
    }

    private void list(String night, String suffix) throws Exception {
        RuntimeEnvironment.setQualifiers("w360dp-h780dp-" + night + "-xxhdpi");
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        long now = System.currentTimeMillis();
        ChatActivitySheet.show(activity, panels(true), Arrays.asList(
            new ChatModels.Task("a", "agent", "Review the auth middleware for session fixation", "Explore", "running",
                now - 133_000, 0, "t"),
            new ChatModels.Task("b", "shell", "cargo test --workspace", null, "completed", now - 600_000,
                now - 500_000, null)), 0xFF5E81AC, ChatActivitySheetScreenshotTest.NO_ACTIONS);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        View decor = ShadowDialog.getLatestDialog().getWindow().getDecorView();
        int w = activity.getResources().getDisplayMetrics().widthPixels;
        int h = activity.getResources().getDisplayMetrics().heightPixels;
        decor.findViewWithTag("%2").performLongClick();
        decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, w, h);
        save(decor, w, h, "web-list-" + suffix + ".png");
    }

    @Test public void narrowDark() throws Exception { headers("night", "dark", 340); }
    @Test public void narrowLight() throws Exception { headers("notnight", "light", 340); }
    @Test public void wideDark() throws Exception { headers("night", "dark", 411); }
    @Test public void wideLight() throws Exception { headers("notnight", "light", 411); }
    @Test public void listDark() throws Exception { list("night", "dark"); }
    @Test public void listLight() throws Exception { list("notnight", "light"); }
}
