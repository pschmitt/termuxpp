package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.termux.R;

import org.json.JSONObject;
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

/** What you can do with a message: copy its code, quote it, find text in it; and what other apps share. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatMessageActionsTest {
    private static final String ANSWER = "Run this:\n\n```sh\nmake test\n  make install\n```\n\nThen look at the log.";

    private final Context c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
        R.style.Theme_TermuxApp_DayNight_NoActionBar);

    private static ChatModels.Item item(String id, ChatModels.Kind kind, String text) {
        return new ChatModels.Item(id, kind, null, text, null, null, null, null, null, Collections.emptyList());
    }

    private ChatAdapter adapter(ChatModels.Item... items) {
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        adapter.setTypography(null, 16f);
        adapter.submitList(new ArrayList<>(Arrays.asList(items)));
        return adapter;
    }

    private View bind(ChatAdapter adapter, int position) {
        ChatAdapter.Holder holder = adapter.onCreateViewHolder(new FrameLayout(c), adapter.getItemViewType(position));
        adapter.onBindViewHolder(holder, position);
        return holder.itemView;
    }

    private static TextView textWith(View v, String text) {
        if (v instanceof TextView && ((TextView) v).getText().toString().contains(text)) return (TextView) v;
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                TextView found = textWith(((ViewGroup) v).getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    // ---- code blocks

    @Test
    public void aFenceIsABlockOfItsOwn() {
        List<ChatMarkdownTables.Block> blocks = ChatMarkdownTables.split(ANSWER);
        assertEquals(3, blocks.size());
        assertEquals("Run this:", blocks.get(0).source);
        assertTrue(blocks.get(1).isCode());
        assertEquals("sh", blocks.get(1).language);
        assertEquals("make test\n  make install", blocks.get(1).code);
        assertEquals("Then look at the log.", blocks.get(2).source);
    }

    @Test
    public void fencesThatAreOpenIndentedOrLonger() {
        // Still being written
        ChatMarkdownTables.Block open = ChatMarkdownTables.split("```\na\nb").get(0);
        assertEquals("a\nb", open.code);
        assertEquals("", ChatMarkdownTables.split("```").get(0).code);
        // In a list item: its indent is not the code's
        List<ChatMarkdownTables.Block> list = ChatMarkdownTables.split("1. Do\n   ```\n   x\n     y\n   ```\n2. Go");
        assertEquals("x\n  y", list.get(1).code);
        assertEquals("2. Go", list.get(2).source);
        // A longer fence holds a shorter one
        assertEquals("```\nx\n```", ChatMarkdownTables.split("````md\n```\nx\n```\n````").get(0).code);
        // Inline code of three backticks is no fence
        assertFalse(ChatMarkdownTables.split("```x``` is code").get(0).isCode());
        // A table after the code is still a table
        assertTrue(ChatMarkdownTables.split("```\nx\n```\n| a | b |\n|---|---|\n| 1 | 2 |").get(1).isTable());
    }

    @Test
    public void theCopyButtonOfACodeBlockCopiesTheCodeOnly() {
        View row = bind(adapter(item("a", ChatModels.Kind.ASSISTANT, ANSWER)), 0);
        ChatTableTest.byDescription(row, "Copy code").performClick();
        ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        assertEquals("make test\n  make install", cm.getPrimaryClip().getItemAt(0).getText().toString());
    }

    // ---- the buttons under an answer

    @Test
    public void onlyTheAnswerThatEndsATurnHasButtons() {
        ChatAdapter adapter = adapter(item("u", ChatModels.Kind.USER, "Do it"),
            item("a", ChatModels.Kind.ASSISTANT, "First I look"),
            item("b", ChatModels.Kind.ASSISTANT, "Done"),
            item("v", ChatModels.Kind.USER, "And now?"),
            item("w", ChatModels.Kind.ASSISTANT, "Now this"));
        assertNull(ChatTableTest.byDescription(bind(adapter, 1), "Quote in reply"));
        assertNotNull(ChatTableTest.byDescription(bind(adapter, 2), "Quote in reply"));
        assertNotNull(ChatTableTest.byDescription(bind(adapter, 4), "Quote in reply"));
        List<Integer> redrawn = new ArrayList<>();
        adapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override
            public void onItemRangeChanged(int position, int count) {
                redrawn.add(position);
            }
        });
        adapter.setAgentState("working", false);
        assertTrue("the last answer loses them while the agent writes", redrawn.contains(4));
        assertNull(ChatTableTest.byDescription(bind(adapter, 4), "Quote in reply"));
        redrawn.clear();
        adapter.setAgentState("idle", false);
        assertTrue(redrawn.contains(4));
        redrawn.clear();
        adapter.setAgentState("idle", false);
        assertTrue("nothing changed, nothing is drawn", redrawn.isEmpty());
        adapter.upsert(item("x", ChatModels.Kind.ASSISTANT, "One more thing"));
        assertTrue("an answer that follows takes them", redrawn.contains(4));
    }

    @Test
    public void quotingAndSharingGiveTheSource() {
        ChatAdapter adapter = adapter(item("a", ChatModels.Kind.ASSISTANT, "It is **done**"));
        List<String> got = new ArrayList<>();
        adapter.setMessageListener(new ChatAdapter.MessageListener() {
            @Override
            public void onQuote(@androidx.annotation.NonNull String text) {
                got.add("quote " + text);
            }

            @Override
            public void onShare(@androidx.annotation.NonNull String text) {
                got.add("share " + text);
            }

            @Override
            public void onEdit(@androidx.annotation.NonNull String itemId, @androidx.annotation.NonNull String text) {
                got.add("edit " + itemId);
            }
        });
        View row = bind(adapter, 0);
        ChatTableTest.byDescription(row, "Quote in reply").performClick();
        ChatTableTest.byDescription(row, "Share answer").performClick();
        assertEquals(Arrays.asList("quote It is **done**", "share It is **done**"), got);
    }

    @Test
    public void aQuoteGoesAfterTheDraft() {
        assertEquals("> a\n>\n> b\n\n", ChatQuote.into("", "\na\n\nb \n"));
        assertEquals("Look:\n\n> a\n\n", ChatQuote.into("Look:\n", "a"));
        assertEquals("draft", ChatQuote.into("draft", "  \n"));
        String cut = ChatQuote.quote(String.join(" ", Collections.nCopies(1000, "word")));
        assertTrue(cut.length() < ChatQuote.MOST_CHARS + 20);
        assertTrue(cut.endsWith("word\n> …"));
    }

    // ---- search

    @Test
    public void searchFindsMessagesAndMarksThem() {
        List<ChatModels.Item> items = Arrays.asList(item("u", ChatModels.Kind.USER, "Where is the LOG?"),
            item("t", ChatModels.Kind.TOOL_CALL, "log"), item("a", ChatModels.Kind.ASSISTANT, ANSWER));
        assertEquals(Arrays.asList("u", "a"), ChatSearch.matches(items, ChatSearch.pattern(" log ")));
        assertTrue(ChatSearch.matches(items, ChatSearch.pattern("  ")).isEmpty());
        assertTrue("a pattern is plain text", ChatSearch.matches(items, ChatSearch.pattern("l.g")).isEmpty());

        ChatAdapter adapter = adapter(items.get(2));
        adapter.setSearch(ChatSearch.pattern("INSTALL"), "a");
        View row = bind(adapter, 0);
        TextView code = textWith(row, "make install");
        Spanned text = (Spanned) code.getText();
        BackgroundColorSpan[] marks = text.getSpans(0, text.length(), BackgroundColorSpan.class);
        assertEquals(1, marks.length);
        assertEquals("install", text.subSequence(text.getSpanStart(marks[0]), text.getSpanEnd(marks[0])).toString());
        row.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY), 0);
        row.layout(0, 0, 900, row.getMeasuredHeight());
        assertTrue("below the first line", ChatSearch.offsetIn(row, ChatSearch.pattern("install")) > 40);

        adapter.setSearch(null, null);
        text = (Spanned) textWith(bind(adapter, 0), "make install").getText();
        assertEquals(0, text.getSpans(0, text.length(), BackgroundColorSpan.class).length);
    }

    @Test
    public void theConversationListFindsByEveryWord() throws Exception {
        ChatModels.Session s = session("a1", "Fix the login bug").withEndpoint("tower", "http://x");
        assertTrue(ChatConversationsSheet.matches(s, "LOGIN tower"));
        assertTrue(ChatConversationsSheet.matches(s, "repo"));
        assertFalse(ChatConversationsSheet.matches(s, "login laptop"));
    }

    private static ChatModels.Session session(String id, String title) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject().put("id", id).put("agent", "claude")
            .put("tmuxSession", "$1").put("windowId", "@1").put("windowIndex", 1).put("windowName", "w")
            .put("paneId", "%1").put("cwd", "/home/me/repo").put("title", title));
    }

    // ---- share

    @Test
    public void aShareIsTextWithItsTitleAndOtherAppsFiles() {
        String own = "dev.pschmitt.termux";
        Intent link = new Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "A page").putExtra(Intent.EXTRA_TEXT, "https://example.com");
        assertEquals("A page\nhttps://example.com", ChatShare.from(link, own).text);

        ArrayList<Uri> uris = new ArrayList<>(Arrays.asList(Uri.parse("content://media/1"),
            Uri.parse("file:///data/data/dev.pschmitt.termux/files/home/.ssh/id"),
            Uri.parse("content://dev.pschmitt.termux.files/x"), Uri.parse("content://0@dev.pschmitt.termux.files/x"),
            Uri.parse("content://dev.pschmitt.termuxother/2")));
        Intent many = new Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        assertEquals("never this app's own files", Arrays.asList(uris.get(0), uris.get(4)),
            ChatShare.from(many, own).files);

        assertNull(ChatShare.from(new Intent(Intent.ACTION_SEND), own));
        assertNull(ChatShare.from(new Intent(Intent.ACTION_VIEW).putExtra(Intent.EXTRA_TEXT, "x"), own));
        assertEquals("draft\n\nx", ChatShare.into("draft ", "x"));
    }

    // ---- shortcuts

    @Test
    public void theConversationsOpenedLastAreShortcuts() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        for (int i = 1; i <= 6; i++) {
            ChatModels.Session s = session("s" + i, "Topic " + i).withEndpoint("tower", "http://x");
            ChatShortcuts.publish(app, s, ChatShortcuts.idOf(s), s.displayName());
        }
        List<String> ids = new ArrayList<>();
        for (androidx.core.content.pm.ShortcutInfoCompat s
            : androidx.core.content.pm.ShortcutManagerCompat.getDynamicShortcuts(app)) ids.add(s.getId());
        assertTrue(ids.contains("chat:tower/s6"));
        assertTrue("no more than fit: " + ids, ids.size() <= ChatShortcuts.MOST);
        ChatModels.Session six = session("s6", "Topic 6").withEndpoint("tower", "http://x");
        assertEquals(six, ChatShortcuts.find("chat:tower/s6", Collections.singletonList(six)));
        assertNull(ChatShortcuts.find("chat:other/s6", Collections.singletonList(six)));
    }

    @Test
    public void aLongPressOnAPromptsTextSelectsAndTheMenuIsBesideIt() {
        android.app.Activity activity = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().get();
        ChatAdapter messages = adapter(item("u", ChatModels.Kind.USER, "Do it again"));
        List<String> quoted = new ArrayList<>();
        messages.setMessageListener(new ChatAdapter.MessageListener() {
            @Override public void onQuote(@androidx.annotation.NonNull String quote) { quoted.add(quote); }
            @Override public void onShare(@androidx.annotation.NonNull String shared) { }
            @Override public void onEdit(@androidx.annotation.NonNull String itemId, @androidx.annotation.NonNull String prompt) { }
        });
        View row = bind(messages, 0);
        activity.setContentView(row);
        TextView text = (TextView) textWith(row, "Do it again");
        assertTrue(text.isTextSelectable());
        assertNull("left to the system's selection", org.robolectric.Shadows.shadowOf(text).getOnLongClickListener());
        View bubble = (View) text.getParent();
        org.junit.Assert.assertNotNull(org.robolectric.Shadows.shadowOf(bubble).getOnLongClickListener());

        android.view.Menu menu = new android.widget.PopupMenu(activity, text).getMenu();
        text.getCustomSelectionActionModeCallback().onCreateActionMode(null, menu);
        assertEquals("Quote", String.valueOf(menu.findItem(com.termux.R.id.chat_quote_selection).getTitle()));
        assertEquals("Message menu", String.valueOf(menu.findItem(com.termux.R.id.chat_message_menu).getTitle()));
    }

    // ---- screenshots, made-up conversation, to $TPP_SCREENSHOTS

    @Test
    @Config(qualifiers = "w411dp-h800dp-notnight-420dpi")
    public void screenshotLight() throws Exception {
        shot("light");
    }

    @Test
    @Config(qualifiers = "w411dp-h800dp-night-420dpi")
    public void screenshotDark() throws Exception {
        shot("dark");
    }

    private void shot(String mode) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        ChatAdapter adapter = adapter(item("u", ChatModels.Kind.USER, "How do I run the tests?"),
            item("a", ChatModels.Kind.ASSISTANT, "The tests need a dev shell:\n\n```sh\nnix develop\n"
                + "./gradlew :app:testDebugUnitTest --tests 'com.example.settings.PersistenceTest'\n```\n\n"
                + "1. Open the report:\n   ```\n   app/build/reports/index.html\n   ```\n2. Look for red rows in the "
                + "tests table."));
        adapter.setSearch(ChatSearch.pattern("tests"), "a");
        android.widget.LinearLayout all = new android.widget.LinearLayout(c);
        all.setOrientation(android.widget.LinearLayout.VERTICAL);
        all.setBackgroundColor(ContextCompat.getColor(c, R.color.ui_surface));
        ChatSearchBar bar = new ChatSearchBar(c, null, new ChatSearchBar.Listener() {
            @Override public void onQuery(@androidx.annotation.NonNull String query) { }
            @Override public void onOlder() { }
            @Override public void onNewer() { }
            @Override public void onClose() { }
        });
        bar.view.setVisibility(View.VISIBLE);
        bar.input.setText("tests");
        bar.setCount("2 of 2+", true, false);
        all.addView(bar.view);
        RecyclerView rv = new RecyclerView(c);
        rv.setLayoutManager(new LinearLayoutManager(c));
        rv.setAdapter(adapter);
        all.addView(rv, new android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        FrameLayout menu = new FrameLayout(c);
        float d = c.getResources().getDisplayMetrics().density;
        menu.setPadding(Math.round(16 * d), 0, 0, Math.round(16 * d));
        menu.addView(ChatMessageMenu.build(c, () -> { }, () -> { }, () -> { }, () -> { }, () -> { }, () -> { },
            () -> { }),
            new FrameLayout.LayoutParams(Math.round(240 * d), ViewGroup.LayoutParams.WRAP_CONTENT));
        all.addView(menu);
        int w = Math.round(411 * d);
        int h = Math.round(800 * d);
        all.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        all.layout(0, 0, w, h);
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        all.draw(new Canvas(bitmap));
        try (FileOutputStream out = new FileOutputStream(new File(dir, "message-actions-" + mode + ".png"))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
