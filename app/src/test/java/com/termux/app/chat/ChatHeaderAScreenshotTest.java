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

import androidx.core.content.ContextCompat;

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

/** Renders the quiet-line header, the conversation sheet and the composer, light and dark. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
public class ChatHeaderAScreenshotTest {
    private static final ChatHeader.Listener NONE = new ChatHeader.Listener() {
        @Override public void onMenu() { }
        @Override public void onDetails() { }
        @Override public void onTerminal() { }
    };

    private static ChatModels.Session session(String title, String extra) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject("{\"id\":\"s\",\"agent\":\"claude\",\"tmuxSession\":\"m\","
            + "\"windowId\":\"@1\",\"windowIndex\":3,\"windowName\":\"" + title + "\",\"paneId\":\"%1\","
            + "\"cwd\":\"/x\",\"model\":\"claude-opus-4-7\"" + extra + "}")).withEndpoint("fnuc", "http://fnuc");
    }

    private static void save(View v, int w, int maxH, String name) throws Exception {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST));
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

    private Context themed(String night) {
        RuntimeEnvironment.setQualifiers(night);
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    private void header(String night, String suffix) throws Exception {
        Context c = themed(night);
        int surface = ContextCompat.getColor(c, R.color.ui_surface);
        int w = c.getResources().getDisplayMetrics().widthPixels;
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(surface);
        Object[][] cases = {
            {"refactor", 12.0, "working", ""},
            {"refactor", -6.0, "idle", ""},
            {"refactor", 22.0, "waiting", ""},
            {"refactor", null, "done", ""},
            {"Migrate the conversation list to the new sheet and keep every old entry point working", 12.0, "working", ""},
            {"refactor", 12.0, "working", ",\"tasks\":[{\"id\":\"t\",\"kind\":\"shell\",\"title\":\"x\",\"status\":\"running\"}]"}};
        for (Object[] cs : cases) {
            ChatHeader h = new ChatHeader(c, surface, 0xFF5E81AC, NONE);
            h.bind(session((String) cs[0], (String) cs[3]), (String) cs[2]);
            h.setPace((Double) cs[1]);
            col.addView(h.view());
            col.addView(new View(c), new LinearLayout.LayoutParams(1, 24));
        }
        FrameLayout stack = new FrameLayout(c);
        stack.addView(col);
        save(stack, w, 4000, "headerA-header-" + suffix + ".png");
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
        File out = new File(System.getProperty("java.io.tmpdir"), name);
        try (FileOutputStream os = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
        }
        assertTrue(out.length() > 0);
        System.out.println("SCREENSHOT=" + out);
    }

    private void sheetWithArtifacts(String night, String suffix) throws Exception {
        RuntimeEnvironment.setQualifiers(night);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        long now = System.currentTimeMillis();
        String artifacts = ",\"permissionMode\":\"acceptEdits\",\"artifacts\":["
            + "{\"url\":\"https://claude.ai/artifact/a\",\"slug\":\"a\",\"kind\":\"Design\","
            + "\"title\":\"Chat View question dialog directions\",\"created\":true,\"updatedAt\":" + (now - 4 * 60_000L) + "},"
            + "{\"url\":\"https://claude.ai/artifact/b\",\"slug\":\"b\",\"kind\":\"Design\","
            + "\"title\":\"Chat View header directions\",\"created\":true,\"updatedAt\":" + (now - 5 * 3_600_000L) + "},"
            + "{\"url\":\"https://claude.ai/artifact/c\",\"slug\":\"c\",\"title\":\"Release notes\","
            + "\"created\":true,\"updatedAt\":" + (now - 26 * 3_600_000L) + "}]";
        java.time.Instant reset = java.time.Instant.now().plusSeconds(3L * 24 * 3600 + 5 * 3600);
        ChatClient.AgentUsage usage = ChatPaceSheetTest.usage("{\"agentId\":\"claude\",\"primaryPercent\":38,"
            + "\"reset\":\"7:53 PM\",\"secondaryPercent\":61,\"weeklyPercent\":61,\"weeklyResetAt\":\"" + reset
            + "\",\"pace\":12,\"paceSource\":\"homeassistant\"}");
        ChatConversationSheet.show(activity, session("fnuc", artifacts), 0xFF5E81AC, usage,
            cb -> { }, m -> { }, () -> { }, () -> { });
        dialogShot(activity, "artifacts-sheet-" + suffix + ".png");
    }

    private void sheet(String night, String suffix) throws Exception {
        RuntimeEnvironment.setQualifiers(night);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        java.time.Instant reset = java.time.Instant.now().plusSeconds(3L * 24 * 3600 + 5 * 3600);
        ChatClient.AgentUsage usage = ChatPaceSheetTest.usage("{\"agentId\":\"claude\",\"primaryPercent\":38,"
            + "\"reset\":\"7:53 PM\",\"secondaryPercent\":61,\"weeklyPercent\":61,\"weeklyResetAt\":\"" + reset
            + "\",\"pace\":12,\"paceSource\":\"homeassistant\"}");
        ChatConversationSheet.show(activity,
            session("refactor", ",\"effort\":\"xhigh\",\"permissionMode\":\"acceptEdits\",\"hooks\":\"missing\""), 0xFF5E81AC, usage,
            cb -> { }, m -> { }, () -> { }, () -> { }, null, null, null, new ChatConversationSheet.Labels() {
                @Override public void onRename() { }
                @Override public void onPin(boolean pin) { }
                @Override public boolean hasEfforts() { return true; }
            });
        dialogShot(activity, "headerA-sheet-" + suffix + ".png");
    }

    private void composer(String night, String suffix, ChatComposerBar.Layout layout, float sp) throws Exception {
        Context c = themed(night);
        int surface = ContextCompat.getColor(c, R.color.ui_surface);
        int fg = ContextCompat.getColor(c, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(c, R.color.ui_on_surface_variant);
        int w = c.getResources().getDisplayMetrics().widthPixels;
        float d = c.getResources().getDisplayMetrics().density;
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(surface);
        String[] texts = {"", "Can you run the tests again?",
            "A longer message that does not fit one line: please rebase the branch on main, rerun the whole suite and"
                + " tell me which tests failed\nand why."};
        boolean[] working = {false, false, false};
        for (int i = 0; i < texts.length + 1; i++) {
            ChatComposerBar bar = new ChatComposerBar(c, surface, fg, muted, new ChatComposerBar.Listener() {
                @Override public void onAttach() { }
                @Override public void onVoice() { }
                @Override public void onSend() { }
                @Override public void onStop() { }
            });
            bar.setAgentLabel("Claude");
            bar.setLayout(layout);
            bar.setTypography(null, sp);
            bar.bindAgent(session("refactor", i == 1 ? ",\"effort\":\"medium\",\"permissionMode\":\"bypassPermissions\""
                : ",\"effort\":\"xhigh\",\"permissionMode\":\"acceptEdits\""), true);
            boolean stop = i == texts.length;
            if (!stop) bar.input.setText(texts[i]);
            bar.update(!stop && !texts[i].isEmpty(), stop, 0xFFD97757);
            LinearLayout wrap = new LinearLayout(c);
            wrap.setPadding(Math.round(12 * d), Math.round(8 * d), Math.round(12 * d), Math.round(14 * d));
            wrap.addView(bar.pill, new LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
            col.addView(wrap);
        }
        FrameLayout stack = new FrameLayout(c);
        stack.addView(col);
        save(stack, w, 4000, "headerA-composer-" + layout + "-" + suffix + ".png");
    }

    private void effort(String night, String suffix, String state, String problem) throws Exception {
        RuntimeEnvironment.setQualifiers(night);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        ChatEffortSheet sheet = ChatEffortSheet.show(activity, "claude", "medium",
            java.util.Arrays.asList("low", "medium", "high", "xhigh", "max"), state, 0xFFD97757,
            (level, done) -> done.onDone(problem));
        if (!"working".equals(state)) sheet.slider.setProgress(3);
        if (problem != null) sheet.button.performClick();
        dialogShot(activity, "effort-" + suffix + ".png");
    }

    @Test public void effortLight() throws Exception { effort("+notnight", "light", "idle", null); }
    @Test public void effortDark() throws Exception { effort("+night", "dark", "idle", null); }
    @Test public void effortBusy() throws Exception { effort("+night", "busy", "working", null); }
    @Test public void effortRefused() throws Exception { effort("+notnight", "refused", "idle", "the composer holds a draft"); }
    @Test public void effortLarge() throws Exception {
        RuntimeEnvironment.setFontScale(1.8f);
        effort("+night", "large", "idle", null);
    }

    private void menu(String night, String suffix) throws Exception {
        Context c = themed(night);
        int surface = ContextCompat.getColor(c, R.color.ui_surface);
        FrameLayout bg = new FrameLayout(c);
        bg.setBackgroundColor(surface);
        float d = c.getResources().getDisplayMetrics().density;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.round(264 * d),
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Math.round(12 * d), Math.round(12 * d), 0, Math.round(12 * d));
        bg.addView(ChatAttachMenu.build(c, new ChatAttachMenu.Listener() {
            @Override public void onTakePhoto() { }
            @Override public void onChoosePhoto() { }
            @Override public void onAttachFile() { }
        }, () -> { }), lp);
        save(bg, Math.round(300 * d), 2000, "headerA-menu-" + suffix + ".png");
    }

    @Test public void menuLight() throws Exception { menu("+notnight", "light"); }
    @Test public void menuDark() throws Exception { menu("+night", "dark"); }
    @Test public void headerLight() throws Exception { header("+notnight", "light"); }
    @Test public void headerDark() throws Exception { header("+night", "dark"); }
    @Test public void sheetLight() throws Exception { sheet("+notnight", "light"); }
    @Test public void sheetDark() throws Exception { sheet("+night", "dark"); }
    @Test public void artifactsSheetLight() throws Exception { sheetWithArtifacts("+notnight", "light"); }
    @Test public void artifactsSheetDark() throws Exception { sheetWithArtifacts("+night", "dark"); }
    @Test public void composerLight() throws Exception { composer("+notnight", "light", ChatComposerBar.Layout.TRADITIONAL, 16f); }
    @Test public void composerDark() throws Exception { composer("+night", "dark", ChatComposerBar.Layout.TRADITIONAL, 16f); }
    @Test public void composerLarge() throws Exception { composer("+night", "large", ChatComposerBar.Layout.TRADITIONAL, 28f); }
    @Test public void composerCompactLight() throws Exception { composer("+notnight", "light", ChatComposerBar.Layout.COMPACT, 16f); }
    @Test public void composerCompactDark() throws Exception { composer("+night", "dark", ChatComposerBar.Layout.COMPACT, 16f); }
}
