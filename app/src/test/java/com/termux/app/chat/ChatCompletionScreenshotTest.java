package com.termux.app.chat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.termux.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.List;

/** The suggestion lists above the composer ({@code TPP_SCREENSHOTS} names the output directory). */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatCompletionScreenshotTest {
    @Test public void light() throws Exception { render("light"); }

    @Test
    @Config(qualifiers = "night")
    public void dark() throws Exception { render("dark"); }

    private void render(String mode) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        Context c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
        int surface = ContextCompat.getColor(c, R.color.ui_surface);
        int fg = ContextCompat.getColor(c, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(c, R.color.ui_on_surface_variant);
        int accent = 0xFFD97757;

        List<ChatCompletion.FileEntry> files = Arrays.asList(
            new ChatCompletion.FileEntry("app/src/main/java/com/termux/app/chat/", true),
            new ChatCompletion.FileEntry("app/src/main/res/", true),
            new ChatCompletion.FileEntry("app/src/main/AndroidManifest.xml", false),
            new ChatCompletion.FileEntry("app/src/test/java/com/termux/app/chat/ChatCompletionTest.java", false),
            new ChatCompletion.FileEntry("app/src/main/java/com/termux/app/TermuxActivity.java", false),
            new ChatCompletion.FileEntry("app/src/main/cpp/termux-bootstrap-zip.S", false),
            new ChatCompletion.FileEntry("app/src/main/java/Extra.java", false),
            new ChatCompletion.FileEntry("app/src/main/java/Another.java", false));
        List<ChatCompletion.CommandEntry> commands = Arrays.asList(
            new ChatCompletion.CommandEntry("compact", "Summarize the conversation to free context", "builtin",
                "/compact"),
            new ChatCompletion.CommandEntry("commit-push", "Commit the staged changes and push them", "skill",
                "/commit-push"),
            new ChatCompletion.CommandEntry("deploy", "Roll a pushed change out to the hosts, as fast as possible",
                "skill", "$deploy"),
            new ChatCompletion.CommandEntry("team:review", "Review the current diff with the team checklist",
                "command", "/team:review"),
            new ChatCompletion.CommandEntry("context", "Show the context usage", "builtin", "/context"),
            new ChatCompletion.CommandEntry("config", "Open the settings", "builtin", "/config"),
            new ChatCompletion.CommandEntry("cost", "Show the token usage and cost", "builtin", "/cost"));

        draw(c, dir, "complete-files-" + mode, surface, fg, muted, accent, "Fix the bug in @app/src/main/",
            popup -> popup.setFiles(files));
        draw(c, dir, "complete-commands-" + mode, surface, fg, muted, accent, "/co",
            popup -> popup.setCommands(commands, accent));
    }

    private interface Fill {
        void fill(ChatCompletionPopup popup);
    }

    private void draw(Context c, String dir, String name, int surface, int fg, int muted, int accent, String text,
                      Fill fill) throws Exception {
        float d = c.getResources().getDisplayMetrics().density;
        ChatCompletionPopup popup = new ChatCompletionPopup(c, surface, fg, muted,
            new ChatCompletionPopup.Listener() {
                @Override public void onFile(ChatCompletion.FileEntry file) { }
                @Override public void onCommand(ChatCompletion.CommandEntry command) { }
            });
        fill.fill(popup);
        ChatComposerBar bar = new ChatComposerBar(c, surface, fg, muted, new ChatComposerBar.Listener() {
            @Override public void onAttach() { }
            @Override public void onVoice() { }
            @Override public void onSend() { }
            @Override public void onStop() { }
        });
        bar.input.setText(text);
        bar.update(true, false, accent);

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(surface);
        col.setPadding(Math.round(12 * d), Math.round(12 * d), Math.round(12 * d), Math.round(14 * d));
        TextView chat = new TextView(c);
        chat.setText("Sure. I will look at that.");
        chat.setTextColor(fg);
        chat.setPadding(Math.round(4 * d), Math.round(8 * d), 0, Math.round(14 * d));
        col.addView(chat);
        col.addView(popup.contentView(), new LinearLayout.LayoutParams(-1, popup.contentHeight()));
        View gap = new View(c);
        col.addView(gap, new LinearLayout.LayoutParams(-1, Math.round(6 * d)));
        col.addView(bar.pill, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        int w = 1080;
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        col.layout(0, 0, w, col.getMeasuredHeight());
        Bitmap bmp = Bitmap.createBitmap(w, col.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
        col.draw(new Canvas(bmp));
        try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
