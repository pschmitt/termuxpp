package com.termux.app.chat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.termux.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The question and approval cards in the conversation, above the composer; set TPP_SCREENSHOTS to get PNGs. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatQuestionScreenshotTest {
    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    public void questionLight() throws Exception { render("question", "light", false); }

    @Test
    @Config(qualifiers = "w360dp-h800dp-night-xxhdpi")
    public void questionDark() throws Exception { render("question", "dark", false); }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    public void approvalLight() throws Exception { render("approval", "light", true); }

    @Test
    @Config(qualifiers = "w360dp-h800dp-night-xxhdpi")
    public void approvalDark() throws Exception { render("approval", "dark", true); }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    public void structuredLight() throws Exception { render("structured", "light", false); }

    @Test
    @Config(qualifiers = "w360dp-h800dp-night-xxhdpi")
    public void structuredDark() throws Exception { render("structured", "dark", false); }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    public void unreadLight() throws Exception { render("unread", "light", true); }

    @Test
    @Config(qualifiers = "w360dp-h800dp-night-xxhdpi")
    public void unreadDark() throws Exception { render("unread", "dark", true); }

    private void render(String name, String mode, boolean approval) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        Context c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
        float d = c.getResources().getDisplayMetrics().density;
        int surface = ContextCompat.getColor(c, R.color.ui_surface);
        int fg = ContextCompat.getColor(c, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(c, R.color.ui_on_surface_variant);

        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        adapter.setTypography(null, 16f);
        List<ChatModels.Item> items = new ArrayList<>(Arrays.asList(
            new ChatModels.Item("u", ChatModels.Kind.USER, "2026-01-02T03:04:05Z",
                "Apply the saved plan for the healthchecks", null, null, null, null, null,
                Collections.emptyList()),
            new ChatModels.Item("a", ChatModels.Kind.ASSISTANT, null,
                "I checked the plan. Before I apply it I need one decision.", null, null, null, null, null,
                Collections.emptyList())));
        adapter.submitList(items);
        adapter.addSummary("Answered: Run the plan check");
        ChatModels.ApprovalDialog dialog = name.equals("structured") ? ChatStructuredQuestionTest.twoQuestions()
            : approval ? ChatQuestionTest.bashApproval() : ChatQuestionTest.tofuQuestion();
        boolean unread = name.equals("unread");
        if (!unread) adapter.setQuestionCard(ChatQuestionModel.from(dialog));

        RecyclerView rv = new RecyclerView(c);
        LinearLayoutManager lm = new LinearLayoutManager(c);
        lm.setStackFromEnd(true);
        rv.setLayoutManager(lm);
        rv.setAdapter(adapter);
        rv.setClipToPadding(false);
        rv.setPadding(0, 0, 0, Math.round(14 * d));
        FrameLayout listFrame = new FrameLayout(c);
        listFrame.addView(rv, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(surface);
        int h = Math.round(760 * d);
        int w = Math.round(360 * d);
        ChatComposerBar bar = new ChatComposerBar(c, surface, fg, muted, new ChatComposerBar.Listener() {
            @Override public void onAttach() { }
            @Override public void onVoice() { }
            @Override public void onSend() { }
            @Override public void onStop() { }
        });
        bar.setQuestionOpen(!approval);
        if (name.equals("structured")) bar.setQuestionTarget("Hosts");
        bar.setAgentLabel("Claude");
        bar.update(false, false, 0xFFD97757);
        LinearLayout composer = new LinearLayout(c);
        composer.setPadding(Math.round(12 * d), Math.round(8 * d), Math.round(12 * d), Math.round(14 * d));
        composer.addView(bar.pill, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        composer.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        col.addView(listFrame, new LinearLayout.LayoutParams(-1, 0, 1));
        if (unread) {
            ChatQuestionCard card = adapter.newQuestionCard(col);
            card.bindUnread("Claude needs your permission to use Bash", action -> { });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(Math.round(12 * d), Math.round(6 * d), Math.round(12 * d), Math.round(6 * d));
            col.addView(card, lp);
        }
        col.addView(composer);
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        col.layout(0, 0, w, h);
        // Second pass: the adapter's rows exist after the first layout
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        col.layout(0, 0, w, h);
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        col.draw(new Canvas(bmp));
        try (FileOutputStream out = new FileOutputStream(new File(dir, "qcard-" + name + "-" + mode + ".png"))) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
