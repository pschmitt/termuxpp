package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.text.Spannable;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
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
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The file preview sheet against a local server that answers like tmux-harnessd: a highlighted Java file
 * opened at line 12, in the light and dark theme (screenshots), and what select-all would copy.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatFilePreviewScreenshotTest {
    private static final String JAVA = String.join("\n",
        "package com.example.chat;",
        "",
        "import java.util.List;",
        "",
        "/** Renders the rows of a conversation. */",
        "public class ChatAdapter {",
        "    private static final int LIMIT = 40;",
        "    private final List<String> rows;",
        "",
        "    // Keep the rows in the order they were sent",
        "    public ChatAdapter(List<String> rows) {",
        "        this.rows = rows;",
        "    }",
        "",
        "    public String describe(int position) {",
        "        if (position < 0 || position >= rows.size()) {",
        "            return \"none\";",
        "        }",
        "        return rows.get(position) + \" of \" + Math.min(rows.size(), LIMIT);",
        "    }",
        "}",
        "");

    private static final Pattern TOKEN = Pattern.compile(
        "(?<c>//.*|/\\*\\*.*\\*/)|(?<s>\"[^\"]*\")|(?<k>\\b(?:package|import|public|private|static|final|class|"
            + "return|if|int|this|new)\\b)|(?<n>\\b\\d+\\b)");

    private ServerSocket server;
    private final List<String> requests = new CopyOnWriteArrayList<>();

    /** Highlight runs like the daemon's, for the colours of the given theme. */
    private static JSONObject highlight(boolean dark) throws Exception {
        String kw = dark ? "#b48ead" : "#a71d5d";
        String str = dark ? "#a3be8c" : "#183691";
        String com = dark ? "#65737e" : "#969896";
        String num = dark ? "#d08770" : "#0086b3";
        JSONArray lines = new JSONArray();
        for (String line : JAVA.split("\n", -1)) {
            JSONArray runs = new JSONArray();
            Matcher m = TOKEN.matcher(line);
            int at = 0;
            while (m.find()) {
                if (m.start() > at) runs.put(new JSONArray().put(line.substring(at, m.start())));
                String color = m.group("c") != null ? com : m.group("s") != null ? str
                    : m.group("k") != null ? kw : num;
                JSONArray run = new JSONArray().put(m.group()).put(color);
                if (m.group("c") != null) run.put(2);
                runs.put(run);
                at = m.end();
            }
            if (at < line.length()) runs.put(new JSONArray().put(line.substring(at)));
            lines.put(runs);
        }
        return new JSONObject().put("language", "Java").put("theme", dark ? "base16-ocean.dark" : "InspiredGitHub")
            .put("background", dark ? "#2b303b" : "#ffffff").put("foreground", dark ? "#c0c5ce" : "#323232")
            .put("lines", lines);
    }

    @Before
    public void startServer() throws Exception {
        server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(),
                        StandardCharsets.UTF_8));
                    String requestLine = in.readLine();
                    String header;
                    while ((header = in.readLine()) != null && !header.isEmpty()) { /* skip */ }
                    String query = requestLine.split(" ")[1];
                    requests.add(query);
                    boolean dark = query.contains("highlight=dark");
                    JSONObject body = new JSONObject().put("path", "/repo/ChatAdapter.java")
                        .put("name", "ChatAdapter.java").put("size", JAVA.length())
                        .put("mimeType", "text/plain").put("isText", true).put("truncated", false)
                        .put("content", JAVA);
                    if (query.contains("highlight=")) body.put("highlight", highlight(dark));
                    byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                    OutputStream out = socket.getOutputStream();
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                        + bytes.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                    out.write(bytes);
                    out.flush();
                } catch (Exception e) {
                    // closed by stopServer
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    @After
    public void stopServer() throws Exception {
        server.close();
    }

    private static ChatCodeView find(View v) {
        if (v instanceof ChatCodeView) return (ChatCodeView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                ChatCodeView f = find(g.getChildAt(i));
                if (f != null) return f;
            }
        }
        return null;
    }

    private static void collectTexts(View v, List<CharSequence> out) {
        if (v instanceof TextView) out.add(((TextView) v).getText());
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectTexts(g.getChildAt(i), out);
        }
    }

    private void render(String shot, String expectedMode) throws Exception {
        Context context = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            com.termux.R.style.Theme_TermuxApp_DayNight_NoActionBar);
        ChatClient client = new ChatClient("http://127.0.0.1:" + server.getLocalPort(), null);
        ChatFilePreviewDialog.show(context, client, "s1", "app/src/main/java/ChatAdapter.java:12");
        BottomSheetDialog dialog = (BottomSheetDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);

        View decor = dialog.getWindow().getDecorView();
        ChatCodeView codeView = null;
        long end = System.currentTimeMillis() + 15000;
        while (codeView == null && System.currentTimeMillis() < end) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            codeView = find(decor);
            if (codeView == null) Thread.sleep(50);
        }
        assertNotNull("preview did not load", codeView);
        assertTrue(requests.get(0), requests.get(0).contains("highlight=" + expectedMode));

        int w = 1080;
        int h = 2200;
        decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, w, h);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        // Select-all and copy give the file's text: the numbers are not in it.
        assertEquals(JAVA, codeView.codeText().toString());
        assertFalse(codeView.codeText().toString().startsWith(" 1"));
        TextView code = codeView.codeView();
        assertTrue(code.isTextSelectable());
        // the tint is drawn, not a span: the text has no background span
        Spannable text = (Spannable) code.getText();
        assertEquals(0, text.getSpans(0, text.length(), android.text.style.BackgroundColorSpan.class).length);
        // the code scrolls itself: no scroll container around it, and it is as tall as the viewport
        for (android.view.ViewParent p = code.getParent(); p != null; p = p.getParent()) {
            assertFalse(p.getClass().getName(), p instanceof android.widget.ScrollView
                || p instanceof android.widget.HorizontalScrollView
                || p instanceof androidx.core.widget.NestedScrollView);
        }
        assertEquals(codeView.getHeight(), code.getHeight());
        assertTrue(code.getLayout().getHeight() > 0);
        // the gutter paints; it holds no text a selection or a copy could reach
        List<CharSequence> texts = new ArrayList<>();
        collectTexts(codeView, texts);
        assertEquals(1, texts.size());

        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        decor.draw(new Canvas(bmp));
        File out = new File(System.getProperty("java.io.tmpdir"), shot);
        try (FileOutputStream os = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
        }
        assertTrue(out.length() > 0);
        System.out.println("SCREENSHOT=" + out);
    }

    @Test
    @Config(qualifiers = "notnight")
    public void lightSheet() throws Exception {
        render("file-preview-light.png", "light");
    }

    @Test
    @Config(qualifiers = "night")
    public void darkSheet() throws Exception {
        render("file-preview-dark.png", "dark");
    }

    @Test
    @Config(qualifiers = "night")
    public void wrapToggleKeepsTheText() throws Exception {
        Context context = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            com.termux.R.style.Theme_TermuxApp_DayNight_NoActionBar);
        ChatCodeView view = new ChatCodeView(context);
        view.setCode(ChatCode.build(JAVA, null), 0xFFFFFFFF, 0xFF000000, 0x55112233, 12, 12);
        view.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 300, 600);
        assertFalse(view.isWrapping());
        int unwrapped = view.codeView().getLayout().getLineCount();
        assertEquals(JAVA.split("\n", -1).length, unwrapped);
        view.setWrap(true);
        view.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 300, 600);
        assertTrue(view.codeView().getLayout().getLineCount() > unwrapped);
        assertEquals(JAVA, view.codeText().toString());
    }
}
