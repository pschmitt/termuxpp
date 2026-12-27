package com.termux.app.chat;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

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
import java.util.Arrays;
import java.util.List;

/** Renders the activity sheet, light and dark, made-up data. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
public class ChatActivitySheetScreenshotTest {
    private static ChatModels.Task task(String label, String kind, String status, long ago, long took,
                                        String detail, String transcript) {
        long now = System.currentTimeMillis();
        long start = now - ago;
        return new ChatModels.Task(label, kind, label, detail, status, start,
            "running".equals(status) ? 0 : start + took, transcript);
    }

    private static List<ChatModels.Task> data() {
        return Arrays.asList(
            task("Review the auth middleware for session fixation", "agent", "running", 133_000, 0,
                "Explore", "t-1"),
            task("Find all callers of the legacy tokenizer", "agent", "completed", 600_000, 41_000,
                "general-purpose", "t-2"),
            task("./gradlew --no-daemon :app:assembleDebug", "shell", "running", 75_000, 0, null, null),
            task("cargo test --workspace --all-features", "shell", "failed", 900_000, 52_000, "exit 101", null),
            task("rsync -a build/ host:/srv/www/", "shell", "completed", 1_200_000, 18_000, "exit 0", null),
            task("tail -f /var/log/app.log | grep ERROR", "monitor", "completed", 2_000_000, 600_000, null, null));
    }

    static final ChatActivitySheet.Actions NO_ACTIONS = new ChatActivitySheet.Actions() {
        @Override public void openPanel(String paneId) { }
        @Override public void openTask(ChatModels.Task task) { }
        @Override public void stopPanel(String paneId) { }
        @Override public void removePanel(String paneId) { }
    };

    private static List<ChatModels.Panel> panels() {
        ChatModels.PanelProgress steps = new ChatModels.PanelProgress(Arrays.asList(
            new ChatModels.PanelProgress.Step("Copy", 1, 2), new ChatModels.PanelProgress.Step("Verify", 2, 0),
            new ChatModels.PanelProgress.Step("Switch over", 0, 0)), 1);
        return Arrays.asList(
            new ChatModels.Panel("%1", "gradle tests and the debug build", true, null),
            new ChatModels.Panel("%2", "nix flake check", false, 1),
            new ChatModels.Panel("%3", "Deploy", true, null, "progress", null, steps),
            new ChatModels.Panel("%4", "git diff", true, null, "diff", "/s/a.diff", null),
            new ChatModels.Panel("%5", "Release notes with a very long title that does not fit on one line", false,
                0));
    }

    private void render(String name, String night, boolean expandCommands) throws Exception {
        RuntimeEnvironment.setQualifiers(night);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        ChatActivitySheet.show(activity, panels(), data(), 0xFF5E81AC, NO_ACTIONS);
        BottomSheetDialog dialog = (BottomSheetDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        if (expandCommands) {
            TextView toggle = find(dialog.getWindow().getDecorView(), "Show 4 finished");
            assertNotNull(toggle);
            ((View) toggle.getParent()).performClick();
        }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        View decor = dialog.getWindow().getDecorView();
        int w = activity.getResources().getDisplayMetrics().widthPixels;
        int h = activity.getResources().getDisplayMetrics().heightPixels;
        decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, w, h);
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        decor.draw(new Canvas(bmp));
        File out = new File(System.getProperty("java.io.tmpdir"), name);
        try (FileOutputStream os = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
        }
        assertTrue(out.length() > 0);
        System.out.println("SCREENSHOT=" + out);
    }

    private static TextView find(View v, String text) {
        if (v instanceof TextView && text.contentEquals(((TextView) v).getText())) return (TextView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                TextView t = find(g.getChildAt(i), text);
                if (t != null) return t;
            }
        }
        return null;
    }

    @Test
    public void light() throws Exception {
        render("activity-light.png", "+notnight", false);
    }

    @Test
    public void dark() throws Exception {
        render("activity-dark.png", "+night", false);
    }

    @Test
    public void lightExpanded() throws Exception {
        render("activity-light-expanded.png", "+notnight", true);
    }

    @Test
    public void aLongPressOnAPanelOffersStopAndRemove() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        java.util.List<String> done = new java.util.ArrayList<>();
        ChatActivitySheet.show(activity, panels(), data(), 0xFF5E81AC, new ChatActivitySheet.Actions() {
            @Override public void openPanel(String paneId) { done.add("open " + paneId); }
            @Override public void openTask(ChatModels.Task task) { }
            @Override public void stopPanel(String paneId) { done.add("stop " + paneId); }
            @Override public void removePanel(String paneId) { done.add("remove " + paneId); }
        });
        View decor = ShadowDialog.getLatestDialog().getWindow().getDecorView();
        decor.findViewWithTag("%1").performLongClick();
        TextView stop = find(decor, "Stop");
        assertNotNull(stop);
        ((View) stop.getParent()).performClick();
        decor.findViewWithTag("%2").performLongClick();
        TextView remove = find(decor, "Remove");
        assertNotNull(remove);
        ((View) remove.getParent()).performClick();
        decor.findViewWithTag("%4").performClick();
        assertTrue(done.toString(), done.equals(Arrays.asList("stop %1", "remove %2", "open %4")));
    }
}
