package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.text.Spanned;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.termux.R;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Formulas and diagrams in answers, and what an empty conversation offers. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatRichAnswerTest {
    private final Context c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
        R.style.Theme_TermuxApp_DayNight_NoActionBar);
    private final ChatMermaid.Engine real = ChatMermaid.engine;

    @After
    public void restore() {
        ChatMermaid.engine = real;
        ChatMermaid.forgetAll();
    }

    private static List<String> formulas(String markdown) {
        return ChatMath.extract(markdown).sources;
    }

    // ---- what is a formula

    @Test
    public void formulasAreFound() {
        assertEquals(Collections.singletonList("$E = mc^2$"), formulas("Einstein: $E = mc^2$."));
        assertEquals(Arrays.asList("\\(a\\)", "$n$"), formulas("With \\(a\\) and $n$ items"));
        assertEquals(Collections.singletonList("$\\alpha$"), formulas("**$\\alpha$** is small"));
    }

    @Test
    public void pricesShellAndCodeStayText() {
        for (String text : new String[] {
            "It costs $5 and then $10 more", "Between $5-$10", "Set $HOME and $PATH", "echo $HOME/bin:$PATH",
            "Run `echo $a = $b` now", "`$x$`", "A \\$5 note and \\$6", "Only one $ here", "US$ 5 = 4 EUR, US$ 6"}) {
            assertEquals(text, Collections.emptyList(), formulas(text));
            assertEquals(text, ChatMath.extract(text).markdown);
        }
    }

    @Test
    public void displayFormulasAreBlocks() {
        List<ChatMarkdownTables.Block> blocks =
            ChatMarkdownTables.split("So:\n\n$$\n\\frac{a}{b}\n$$\n\nand\n\n\\[ x^2 \\]\n\n```math\ny_1\n```");
        List<String> math = new ArrayList<>();
        for (ChatMarkdownTables.Block b : blocks) if (b.isMath()) math.add(b.math.trim());
        assertEquals(Arrays.asList("\\frac{a}{b}", "x^2", "y_1"), math);
        // In a fence it is code
        assertFalse(ChatMarkdownTables.split("```sh\n$$\nx\n$$\n```").get(0).isMath());
    }

    // ---- drawing

    @Test
    public void aFormulaIsDrawnAndAnUnknownOrUnsafeOneIsNot() {
        ChatMath.Picture p = ChatMath.drawNow(c, "\\frac{\\sqrt{x}}{2}", true, 40, Color.BLACK);
        assertNotNull(p);
        assertTrue(p.bitmap.getHeight() > 40);
        assertNull(ChatMath.drawNow(c, "\\nosuchcommand{a}", true, 40, Color.BLACK));
        assertNull(ChatMath.drawNow(c, "\\newcommand{\\x}{\\x\\x}\\x", true, 40, Color.BLACK));
        assertNull(ChatMath.drawNow(c, "\\includegraphics{/etc/passwd}", true, 40, Color.BLACK));
    }

    private ChatAdapter adapter(String text) {
        ChatAdapter adapter = new ChatAdapter(c, (urls, i) -> { }, p -> { });
        adapter.submitList(new ArrayList<>(Collections.singletonList(new ChatModels.Item("a",
            ChatModels.Kind.ASSISTANT, null, text, null, null, null, null, null, Collections.emptyList()))));
        return adapter;
    }

    private View bind(ChatAdapter adapter) {
        ChatAdapter.Holder holder = adapter.onCreateViewHolder(new FrameLayout(c), adapter.getItemViewType(0));
        adapter.onBindViewHolder(holder, 0);
        return holder.itemView;
    }

    private static void settle() throws Exception {
        // The formulas are drawn on their own thread
        for (int i = 0; i < 40; i++) {
            Thread.sleep(25);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS);
        }
    }

    @Test
    public void anInlineFormulaBecomesAPictureAndKeepsItsText() throws Exception {
        View row = bind(adapter("Energy $E = mc^2$ is **it**"));
        settle();
        TextView prose = text(row, "$E = mc^2$");
        assertNotNull("Copying the text gives the LaTeX", prose);
        Spanned s = (Spanned) prose.getText();
        assertEquals(1, s.getSpans(0, s.length(), ChatMath.PictureSpan.class).length);
    }

    @Test
    public void aDisplayFormulaIsAPictureWithItsSourceSpoken() throws Exception {
        View row = bind(adapter("So\n\n$$\\sum_{i=1}^n i$$"));
        settle();
        assertNotNull(ChatTableTest.byDescription(row, "Formula: \\sum_{i=1}^n i"));
    }

    private static final String DIAGRAM = "```mermaid\ngraph TD\n  A --> B\n```";

    private static ChatMermaid.Diagram drawing() {
        Bitmap b = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(b);
        Paint paint = new Paint();
        paint.setColor(0xFF5E81AC);
        canvas.drawRect(20, 20, 130, 80, paint);
        canvas.drawRect(170, 120, 280, 180, paint);
        return new ChatMermaid.Diagram(b, new byte[] {1}, 150);
    }

    @Test
    public void aDiagramReplacesItsCodeOnceItIsDrawn() {
        List<ChatMermaid.Callback> asked = new ArrayList<>();
        ChatMermaid.engine = (context, source, night, background, callback) -> {
            assertEquals("graph TD\n  A --> B", source.trim());
            asked.add(callback);
        };
        View row = bind(adapter(DIAGRAM));
        assertNull(ChatTableTest.byDescription(row, "Diagram. Tap to zoom"));
        // The same one twice is drawn once
        bind(adapter(DIAGRAM));
        assertEquals(1, asked.size());
        asked.get(0).onDrawn(drawing(), null);
        assertNotNull(ChatTableTest.byDescription(row, "Diagram. Tap to zoom"));
        assertNotNull(ChatTableTest.byDescription(row, "Show the code"));
        assertNotNull(ChatTableTest.byDescription(row, "Copy code"));
        assertNotNull(ChatTableTest.byDescription(bind(adapter(DIAGRAM)), "Diagram. Tap to zoom"));
        assertEquals(1, asked.size());
    }

    @Test
    public void aDiagramThatCannotBeDrawnStaysCode() {
        ChatMermaid.engine = (context, source, night, background, callback) -> callback.onDrawn(null, "Parse error");
        View row = bind(adapter(DIAGRAM));
        assertNotNull(text(row, "not drawn: Parse error"));
        assertNotNull(text(row, "A --> B"));
    }

    @Test
    public void aDiagramThatIsStillWrittenIsNotDrawn() {
        ChatMermaid.engine = (context, source, night, background, callback) -> {
            throw new AssertionError("drawn too early");
        };
        assertNotNull(text(bind(adapter("```mermaid\ngraph TD\n  A -->")), "A -->"));
    }

    // ---- prompts to begin with

    @Test
    public void savedPromptsComeFirstAndCanGo() {
        assertEquals(ChatPrompts.SUGGESTED, ChatPrompts.offered(c));
        assertFalse(ChatPrompts.save(c, "  "));
        assertTrue(ChatPrompts.save(c, " Bump the inputs "));
        assertTrue(ChatPrompts.save(c, "Write the notes"));
        assertTrue(ChatPrompts.save(c, "Bump the inputs"));
        assertEquals(Arrays.asList("Bump the inputs", "Write the notes"), ChatPrompts.saved(c));
        assertEquals("Bump the inputs", ChatPrompts.offered(c).get(0));
        ChatPrompts.remove(c, "Bump the inputs");
        ChatPrompts.remove(c, ChatPrompts.SUGGESTED.get(0));
        List<String> left = new ArrayList<>(Collections.singletonList("Write the notes"));
        left.addAll(ChatPrompts.SUGGESTED.subList(1, ChatPrompts.SUGGESTED.size()));
        assertEquals(left, ChatPrompts.offered(c));
    }

    @Test
    public void aPromptOfTheStartViewIsHandedOn() {
        List<String> events = new ArrayList<>();
        ChatStartView view = start(events);
        text(view, "Review the uncommitted changes.").performClick();
        text(view, "Review the uncommitted changes.").performLongClick();
        assertEquals(Arrays.asList("use Review the uncommitted changes.", "remove Review the uncommitted changes."),
            events);
    }

    private ChatStartView start(List<String> events) {
        ChatStartView view = new ChatStartView(c, new ChatStartView.Listener() {
            @Override public void onPrompt(String prompt) { events.add("use " + prompt); }
            @Override public void onRemove(String prompt) { events.add("remove " + prompt); }
        });
        view.bind("Claude", "~/projects/example", ChatPrompts.SUGGESTED, 15);
        return view;
    }

    // ---- what a screen reader says

    @Test
    public void answersAreSpokenWithoutTheirMarks() {
        assertEquals("Codex is done", ChatFeel.answerSpoken("Codex", null));
        assertEquals("Claude answered: Fixed it. code block. Run make test",
            ChatFeel.answerSpoken("Claude", "**Fixed** it.\n```sh\nrm x\n```\nRun `make test`"));
        String spoken = ChatFeel.answerSpoken("Claude", String.join(" ", Collections.nCopies(200, "word")));
        assertTrue(spoken.endsWith("word…"));
        assertTrue(spoken.length() < 330);
    }

    private static TextView text(View v, String text) {
        if (v instanceof TextView && ((TextView) v).getText().toString().contains(text)) return (TextView) v;
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                TextView found = text(((ViewGroup) v).getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    // ---- screenshots, made-up conversation, to $TPP_SCREENSHOTS

    @Test
    @Config(qualifiers = "w411dp-h800dp-notnight-420dpi")
    public void screenshotLight() throws Exception {
        shots("light");
    }

    @Test
    @Config(qualifiers = "w411dp-h800dp-night-420dpi")
    public void screenshotDark() throws Exception {
        shots("dark");
    }

    private void shots(String mode) throws Exception {
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null || dir.isEmpty()) return;
        new File(dir).mkdirs();
        ChatMermaid.engine = (context, source, night, background, callback) -> callback.onDrawn(drawing(), null);
        RecyclerView rv = new RecyclerView(c);
        rv.setLayoutManager(new LinearLayoutManager(c));
        rv.setAdapter(adapter("The mean of $n$ samples is $\\bar{x} = \\frac{1}{n}\\sum_i x_i$, and the variance "
            + "$\\sigma^2$ follows from it:\n\n$$\\sigma^2 = \\frac{1}{n-1}\\sum_{i=1}^{n}(x_i - \\bar{x})^2$$\n\n"
            + "| Case | Cost |\n|---|---|\n| best | $O(n)$ |\n| worst | $O(n^2)$ |\n\nIt costs $5 or $10.\n\n"
            + DIAGRAM));
        draw(rv, dir, "math-" + mode);
        settle();
        draw(rv, dir, "math-" + mode);
        draw(start(new ArrayList<>()), dir, "start-" + mode);
    }

    private void draw(View view, String dir, String name) throws Exception {
        float d = c.getResources().getDisplayMetrics().density;
        int w = Math.round(411 * d);
        int h = Math.round(800 * d);
        view.setBackgroundColor(ContextCompat.getColor(c, R.color.ui_surface));
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, w, h);
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(bitmap));
        try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
