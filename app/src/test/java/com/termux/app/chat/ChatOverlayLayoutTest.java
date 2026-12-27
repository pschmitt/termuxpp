package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.view.ContextThemeWrapper;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.termux.R;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;

/** The messages run on behind the composer, and end above it; pictures with {@code TPP_SCREENSHOTS}, made-up data. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h740dp-xxhdpi")
public class ChatOverlayLayoutTest {
    private static final int ITEMS = 40;
    private static final int W = 1080;
    private static final int H = 2220;
    private static final int GAP = 42;

    private Context c;
    private ChatOverlayLayout chat;
    private FrameLayout messages;
    private RecyclerView list;
    private LinearLayoutManager lm;
    private LinearLayout composer;
    private ChatComposerBar bar;
    private ChatPanelPlace place;
    private ChatPanels panels;
    private View pill;

    @Before
    public void setUp() {
        c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_TermuxApp_DayNight_NoActionBar);
        int surface = ContextCompat.getColor(c, R.color.ui_surface);
        int fg = ContextCompat.getColor(c, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(c, R.color.ui_on_surface_variant);
        chat = new ChatOverlayLayout(c);
        chat.setBackgroundColor(surface);
        ChatHeader header = new ChatHeader(c, surface, 0xFFD97757, new ChatHeader.Listener() {
            @Override public void onMenu() { }
            @Override public void onDetails() { }
            @Override public void onTerminal() { }
        });
        chat.addView(header.view(), new LinearLayout.LayoutParams(-1, -2));
        messages = new FrameLayout(c);
        list = new RecyclerView(c);
        list.setClipToPadding(false);
        lm = new LinearLayoutManager(c);
        lm.setStackFromEnd(true);
        list.setLayoutManager(lm);
        list.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup p, int type) {
                TextView t = new TextView(c);
                t.setTextColor(fg);
                t.setTextSize(16f);
                t.setPadding(48, 18, 48, 18);
                t.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
                return new RecyclerView.ViewHolder(t) { };
            }

            @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder h, int i) {
                ((TextView) h.itemView).setText("Step " + (i + 1) + ": the build runs on a worker, and its log is in the "
                    + "panel. I install it on the phone once it is through.");
            }

            @Override public int getItemCount() { return ITEMS; }
        });
        messages.addView(list, new FrameLayout.LayoutParams(-1, -1));
        pill = new View(c);
        messages.addView(pill, new FrameLayout.LayoutParams(100, 50, android.view.Gravity.BOTTOM));
        chat.addView(messages, new LinearLayout.LayoutParams(-1, 0, 1f));
        chat.setMessages(messages, list, GAP);
        bar = new ChatComposerBar(c, surface, fg, muted, new ChatComposerBar.Listener() {
            @Override public void onAttach() { }
            @Override public void onVoice() { }
            @Override public void onSend() { }
            @Override public void onStop() { }
        });
        composer = new LinearLayout(c);
        composer.addView(bar.pill, new LinearLayout.LayoutParams(-1, -2));
        chat.addView(composer, new LinearLayout.LayoutParams(-1, -2));
        panels = new ChatPanels(c, surface, fg, muted, 0xFFD97757, () -> null);
        place = new ChatPanelPlace(chat, header, messages, composer, bar, panels);
        bar.update(false, false, 0xFFD97757);
        layout();
    }

    private void layout() {
        for (int i = 0; i < 2; i++) {
            chat.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY));
            chat.layout(0, 0, W, H);
        }
    }

    private void assertEndsAboveComposer() {
        assertEquals(H, composer.getBottom());
        assertEquals(H, messages.getBottom());
        assertEquals(messages.getHeight(), list.getHeight());
        View last = lm.findViewByPosition(ITEMS - 1);
        assertEquals(composer.getTop() - GAP, messages.getTop() + last.getBottom());
        assertEquals(composer.getTop(), messages.getTop() + pill.getBottom());
        assertFalse(list.canScrollVertically(1));
    }

    @Test
    public void theListRunsBehindTheComposerAndEndsAboveIt() {
        assertEndsAboveComposer();
        int before = composer.getHeight();
        // The composer grows and shrinks: the end stays right above it
        bar.setRunning("make", System.currentTimeMillis() - 1_000, true);
        layout();
        assertTrue(composer.getHeight() > before);
        assertEndsAboveComposer();
        bar.setRunning(null, 0, false);
        layout();
        assertEquals(before, composer.getHeight());
        assertEndsAboveComposer();
        // Scrolled up, a message shows below the composer's top edge
        list.scrollBy(0, -600);
        View lowest = list.getChildAt(list.getChildCount() - 1);
        assertTrue(messages.getTop() + lowest.getBottom() > composer.getTop());
    }

    @Test
    public void onlyThePillTakesTouches() {
        bar.setRunning("make", System.currentTimeMillis() - 1_000, true);
        layout();
        float inputY = bar.inputRow.getTop() + 5;
        assertTrue(bar.covers(5, inputY));
        assertTrue(bar.covers(bar.pill.getWidth() - 5, 5));
        assertFalse(bar.covers(5, 5));
        assertFalse(bar.covers(-1, inputY));
        assertFalse(bar.covers(5, bar.pill.getHeight() + 1));
    }

    @Test
    public void nothingIsDrawnBehindASolidBase() {
        chat.setMessagesBehind(false);
        layout();
        assertEquals(composer.getTop(), messages.getBottom());
        assertEquals(messages.getHeight(), list.getHeight());
        assertEquals(composer.getTop() - GAP, messages.getTop() + lm.findViewByPosition(ITEMS - 1).getBottom());
        chat.setMessagesBehind(true);
        layout();
        assertEndsAboveComposer();
    }

    @Test public void pictureLight() throws Exception { picture("light"); }

    @Test
    @Config(qualifiers = "w360dp-h740dp-night-xxhdpi")
    public void pictureDark() throws Exception { picture("dark"); }

    private void picture(String name) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null) return;
        bar.setRunning("make", System.currentTimeMillis() - 1_000, true);
        bar.setAgentLabel("Claude");
        layout();
        save(dir, "behind-end-" + name);
        list.scrollBy(0, -330);
        save(dir, "behind-scrolled-" + name);
    }

    private void save(String dir, String name) throws Exception {
        Bitmap bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        chat.draw(new Canvas(bmp));
        new File(dir).mkdirs();
        try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
