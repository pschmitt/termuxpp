package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.text.Spanned;
import android.text.style.ClickableSpan;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.TableLayout;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** GFM tables in agent replies: a grid in a horizontal scroller, copy gives the Markdown. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatTableTest {
    static final String REPLY = String.join("\n",
        "Here is the comparison:",
        "",
        "| Name | Status | Count | Notes |",
        "|:-----|:------:|------:|-------|",
        "| **alpha** | `ok` | 12 | See `/home/me/repo/README.md` for a long explanation that goes on and on and on to make this column really wide |",
        "| beta | failed | 7 | [docs](https://example.com) |",
        "",
        "That is all.");

    private ChatAdapter.Holder bind(Context c, List<String> opened, String text) {
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, opened::add);
        adapter.setTypography(null, 18f);
        adapter.submitList(Collections.singletonList(new ChatModels.Item("a", ChatModels.Kind.ASSISTANT, null,
            text, null, null, null, null, null, Collections.emptyList())));
        FrameLayout parent = new FrameLayout(c);
        ChatAdapter.Holder holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0));
        adapter.onBindViewHolder(holder, 0);
        return holder;
    }

    private Context ctx() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            com.termux.R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    @Test
    public void parserSplitsProseAndTable() {
        List<ChatMarkdownTables.Block> blocks = ChatMarkdownTables.split(REPLY);
        assertEquals(3, blocks.size());
        assertFalse(blocks.get(0).isTable());
        ChatMarkdownTables.Block t = blocks.get(1);
        assertTrue(t.isTable());
        assertEquals(4, t.header.size());
        assertEquals(2, t.rows.size());
        assertEquals(ChatMarkdownTables.CENTER, t.align[1]);
        assertEquals(ChatMarkdownTables.RIGHT, t.align[2]);
        assertEquals("That is all.", blocks.get(2).source);
    }

    @Test
    public void tableInFenceStaysCodeAndEscapedPipesStayInTheCell() {
        assertFalse(ChatMarkdownTables.split("```\n| a | b |\n|---|---|\n| 1 | 2 |\n```").get(0).isTable());
        List<String> cells = ChatMarkdownTables.cells("| a \\| b | `x|y` |");
        assertEquals(2, cells.size());
        assertEquals("a | b", cells.get(0));
        assertEquals("`x|y`", cells.get(1));
    }

    @Test
    public void aTableRendersAsAGridNotPipes() {
        Context c = ctx();
        ChatAdapter.Holder h = bind(c, new ArrayList<>(), REPLY);
        TableLayout table = find(h.itemView, TableLayout.class);
        assertNotNull("no table", table);
        assertTrue(table.getParent() instanceof HorizontalScrollView);
        List<TextView> texts = new ArrayList<>();
        collect(h.itemView, texts);
        for (TextView tv : texts) {
            assertFalse("raw pipes: " + tv.getText(), tv.getText().toString().contains("| "));
            assertTrue(tv.isTextSelectable());
        }
        // header is bold, inline markdown is rendered in the cells
        boolean sawAlpha = false;
        for (TextView tv : texts) {
            if (tv.getText().toString().equals("alpha")) sawAlpha = true;
        }
        assertTrue(sawAlpha);
        // font size follows the setting (18sp minus 1.5)
        List<TextView> cellTexts = new ArrayList<>();
        collect(table, cellTexts);
        TextView any = cellTexts.get(cellTexts.size() - 1);
        assertEquals(16.5f, any.getTextSize() / c.getResources().getDisplayMetrics().scaledDensity, 0.5f);
    }

    @Test
    public void fileLinksInCellsAreClickable() {
        Context c = ctx();
        List<String> opened = new ArrayList<>();
        ChatAdapter.Holder h = bind(c, opened, REPLY);
        TableLayout table = find(h.itemView, TableLayout.class);
        List<TextView> texts = new ArrayList<>();
        collect(table, texts);
        TextView link = null;
        for (TextView tv : texts) {
            if (tv.getText() instanceof Spanned && ((Spanned) tv.getText())
                .getSpans(0, tv.getText().length(), ClickableSpan.class).length > 0
                && tv.getText().toString().contains("README")) link = tv;
        }
        assertNotNull(link);
        assertTrue(link.getMovementMethod() instanceof android.text.method.LinkMovementMethod);
        ((Spanned) link.getText()).getSpans(0, link.getText().length(), ClickableSpan.class)[0].onClick(link);
        assertEquals(Collections.singletonList("file:///home/me/repo/README.md"), opened);
    }

    @Test
    public void copyingTheMessageGivesTheMarkdownSource() {
        Context c = ctx();
        ChatAdapter.Holder h = bind(c, new ArrayList<>(), REPLY);
        View root = ((ViewGroup) h.itemView).getChildAt(0) instanceof ViewGroup
            ? findLongClickable(h.itemView) : h.itemView;
        assertNotNull(root);
        android.widget.LinearLayout menu = ChatMessageMenu.build(c, () -> { }, null, null, null, null, null, () -> { });
        assertEquals("only copying without a composer to quote in", 1, menu.getChildCount());
        View copy = byDescription(h.itemView, "Copy answer");
        assertNotNull(copy);
        copy.performClick();
        ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        assertEquals(REPLY, cm.getPrimaryClip().getItemAt(0).getText().toString());
        TableLayout table = find(h.itemView, TableLayout.class);
        assertTrue(table.performLongClick());
        String tableSrc = cm.getPrimaryClip().getItemAt(0).getText().toString();
        assertTrue(tableSrc.startsWith("| Name | Status"));
    }

    static View byDescription(View v, String description) {
        if (description.contentEquals(String.valueOf(v.getContentDescription()))) return v;
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                View found = byDescription(((ViewGroup) v).getChildAt(i), description);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test
    @Config(qualifiers = "notnight")
    public void screenshotLight() throws Exception {
        shot("table-light.png", Color.parseColor("#FFFFFF"));
    }

    @Test
    @Config(qualifiers = "night")
    public void screenshotDark() throws Exception {
        shot("table-dark.png", Color.parseColor("#14161B"));
    }

    private void shot(String name, int bg) throws Exception {
        Context c = ctx();
        ChatAdapter.Holder h = bind(c, new ArrayList<>(), REPLY);
        FrameLayout frame = new FrameLayout(c);
        frame.setBackgroundColor(bg);
        frame.setPadding(32, 32, 32, 32);
        frame.addView(h.itemView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int w = 1080;
        frame.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        frame.layout(0, 0, w, frame.getMeasuredHeight());
        Bitmap bmp = Bitmap.createBitmap(w, frame.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
        frame.draw(new Canvas(bmp));
        File out = new File(System.getProperty("java.io.tmpdir"), name);
        try (FileOutputStream os = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
        }
        assertTrue(out.length() > 0);
        System.out.println("SCREENSHOT=" + out);
    }

    private static View findLongClickable(View v) {
        if (v.isLongClickable() && !(v instanceof TextView) && !(v instanceof TableLayout)) return v;
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                View f = findLongClickable(((ViewGroup) v).getChildAt(i));
                if (f != null) return f;
            }
        }
        return null;
    }

    private static <T extends View> T find(View v, Class<T> cls) {
        if (cls.isInstance(v)) return cls.cast(v);
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                T f = find(((ViewGroup) v).getChildAt(i), cls);
                if (f != null) return f;
            }
        }
        return null;
    }

    private static void collect(View v, List<TextView> out) {
        if (v instanceof TextView) out.add((TextView) v);
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) collect(((ViewGroup) v).getChildAt(i), out);
        }
    }
}
