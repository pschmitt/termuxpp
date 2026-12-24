package com.termux.app.chat;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.LruCache;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Draws Mermaid diagrams: each one once, as a picture that is kept. Mermaid is a JavaScript library, so a WebView
 * that is never shown runs it, one for all diagrams, made for the first and gone a while after the last. The
 * diagram's text comes from an agent and is not trusted: the page has nothing but the library from the app's
 * assets, every other request is refused before it is made, and Mermaid runs with its strict security level.
 * UI thread only.
 */
final class ChatMermaid {
    /** A longer text is not drawn. */
    static final int MOST_CHARS = 20_000;
    private static final long TIMEOUT_MS = 20_000;
    private static final long IDLE_MS = 60_000;
    private static final String ORIGIN = "https://mermaid.invalid/";

    /** A drawn diagram: its picture, as a file too (for the image viewer). */
    static final class Diagram {
        @NonNull final Bitmap bitmap;
        @NonNull final byte[] png;
        /** The width it has at its natural size, in dp. */
        final int widthDp;

        Diagram(@NonNull Bitmap bitmap, @NonNull byte[] png, int widthDp) {
            this.bitmap = bitmap;
            this.png = png;
            this.widthDp = widthDp;
        }
    }

    interface Callback {
        /** The diagram, or null with the reason why there is none. */
        void onDrawn(@Nullable Diagram diagram, @Nullable String error);
    }

    /** What draws: the WebView, or something else in tests. */
    interface Engine {
        void draw(@NonNull Context context, @NonNull String source, boolean night, int background,
                  @NonNull Callback callback);
    }

    @NonNull static Engine engine = new WebEngine();

    private static final LruCache<String, Object> CACHE = new LruCache<String, Object>(16 * 1024) {
        @Override
        protected int sizeOf(@NonNull String key, @NonNull Object value) {
            if (!(value instanceof Diagram)) return 1;
            Diagram d = (Diagram) value;
            return 1 + (d.bitmap.getByteCount() + d.png.length) / 1024;
        }
    };
    /** Who waits for a diagram that is being drawn. */
    private static final Map<String, List<Callback>> WAITING = new HashMap<>();

    private ChatMermaid() { }

    /** Draws {@code source}; {@code callback} runs before this returns when it was drawn before. */
    static void render(@NonNull Context context, @NonNull String source, boolean night, int background,
                       @NonNull Callback callback) {
        String key = night + ":" + background + ":" + source;
        Object known = CACHE.get(key);
        if (known != null) {
            if (known instanceof Diagram) callback.onDrawn((Diagram) known, null);
            else callback.onDrawn(null, (String) known);
            return;
        }
        if (source.length() > MOST_CHARS) {
            callback.onDrawn(null, "too long to draw");
            return;
        }
        List<Callback> waiting = WAITING.get(key);
        if (waiting != null) {
            waiting.add(callback);
            return;
        }
        waiting = new ArrayList<>();
        waiting.add(callback);
        WAITING.put(key, waiting);
        engine.draw(context.getApplicationContext(), source, night, background, (diagram, error) -> {
            String reason = diagram != null ? null : error != null ? error : "could not be drawn";
            CACHE.put(key, diagram != null ? diagram : reason);
            List<Callback> all = WAITING.remove(key);
            if (all != null) for (Callback c : all) c.onDrawn(diagram, reason);
        });
    }

    static void forgetAll() {
        CACHE.evictAll();
        WAITING.clear();
    }

    /** Mermaid in a WebView, one diagram after the other. */
    static final class WebEngine implements Engine {
        private static final class Job {
            final int id;
            final String source;
            final boolean night;
            final int background;
            final Callback callback;

            Job(int id, String source, boolean night, int background, Callback callback) {
                this.id = id;
                this.source = source;
                this.night = night;
                this.background = background;
                this.callback = callback;
            }
        }

        private static final String PAGE = "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
            + "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src " + ORIGIN
            + "mermaid.min.js; style-src 'unsafe-inline'; img-src data:\"></head><body>"
            + "<script src=\"" + ORIGIN + "mermaid.min.js\"></script></body></html>";

        /**
         * The picture is made from the SVG that Mermaid returns: it is parsed without being put into the page,
         * written as XML, loaded as an image (which runs no scripts) and drawn on a canvas.
         */
        private static final String DRAW = "(async function(id, source, dark, background, density) {"
            + "try {"
            + "mermaid.initialize({startOnLoad: false, securityLevel: 'strict', theme: dark ? 'dark' : 'default',"
            + " darkMode: dark, htmlLabels: false, flowchart: {htmlLabels: false, useMaxWidth: false},"
            + " class: {htmlLabels: false}, suppressErrorRendering: true, maxTextSize: 20000,"
            + " fontFamily: 'sans-serif'});"
            + "const svg = (await mermaid.render('d' + id, source)).svg;"
            + "const el = new DOMParser().parseFromString(svg, 'text/html').querySelector('svg');"
            + "const box = (el.getAttribute('viewBox') || '').split(/[\\s,]+/).map(Number);"
            + "const w = Math.ceil(box[2]), h = Math.ceil(box[3]);"
            + "if (!(w > 0 && h > 0)) throw new Error('it is empty');"
            + "el.setAttribute('width', w); el.setAttribute('height', h); el.style.maxWidth = 'none';"
            + "const img = new Image();"
            + "await new Promise((ok, no) => { img.onload = ok; img.onerror = () => no(new Error('no picture'));"
            + " img.src = 'data:image/svg+xml;charset=utf-8,'"
            + " + encodeURIComponent(new XMLSerializer().serializeToString(el)); });"
            + "const pad = 12;"
            + "const full = (w + 2 * pad) * (h + 2 * pad);"
            + "const scale = Math.min(density, 4000 / (w + 2 * pad), 4000 / (h + 2 * pad), Math.sqrt(5e6 / full));"
            + "const canvas = document.createElement('canvas');"
            + "canvas.width = Math.max(1, Math.round((w + 2 * pad) * scale));"
            + "canvas.height = Math.max(1, Math.round((h + 2 * pad) * scale));"
            + "const g = canvas.getContext('2d');"
            + "g.fillStyle = background; g.fillRect(0, 0, canvas.width, canvas.height);"
            + "g.scale(scale, scale); g.drawImage(img, pad, pad, w, h);"
            + "bridge.drawn(id, canvas.toDataURL('image/png').split(',')[1], w + 2 * pad);"
            + "} catch (e) { bridge.failed(id, String(e && e.message || e)); }"
            + "})";

        private final Handler main = new Handler(Looper.getMainLooper());
        private final ArrayDeque<Job> queue = new ArrayDeque<>();
        @Nullable private Job running;
        @Nullable private WebView web;
        private boolean loaded;
        private int lastId;
        private final Runnable onTimeout = () -> {
            // It may loop for ever: the next diagram gets a new page
            destroy();
            finish(null, "it took too long");
        };
        private final Runnable onIdle = this::destroy;

        @Override
        public void draw(@NonNull Context context, @NonNull String source, boolean night, int background,
                         @NonNull Callback callback) {
            queue.add(new Job(++lastId, source, night, background, callback));
            next(context);
        }

        private void next(@NonNull Context context) {
            if (running != null) return;
            running = queue.poll();
            main.removeCallbacks(onIdle);
            if (running == null) {
                if (web != null) main.postDelayed(onIdle, IDLE_MS);
                return;
            }
            main.postDelayed(onTimeout, TIMEOUT_MS);
            if (web == null) {
                try {
                    open(context);
                } catch (RuntimeException e) {
                    // No WebView on this device, or it is being updated
                    destroy();
                    app = context;
                    main.post(() -> finish(null, "this device has no WebView"));
                }
            } else if (loaded) {
                run();
            }
        }

        @Nullable private Context app;

        @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
        private void open(@NonNull Context context) {
            app = context;
            loaded = false;
            WebView view = new WebView(context);
            web = view;
            WebSettings settings = view.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setGeolocationEnabled(false);
            settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
            settings.setTextZoom(100);
            view.addJavascriptInterface(new Bridge(), "bridge");
            view.setWebViewClient(new WebViewClient() {
                @Nullable
                @Override
                public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest request) {
                    if ((ORIGIN + "mermaid.min.js").equals(request.getUrl().toString())) {
                        try {
                            return new WebResourceResponse("text/javascript", "utf-8",
                                context.getAssets().open("mermaid/mermaid.min.js"));
                        } catch (IOException e) {
                            // Refused like the rest; the drawing fails
                        }
                    }
                    // Nothing goes to the network
                    return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                }

                @Override
                public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                    return true;
                }

                @SuppressWarnings("deprecation")
                @Override
                public boolean shouldOverrideUrlLoading(WebView v, String url) {
                    return true;
                }

                @Override
                public void onPageFinished(WebView v, String url) {
                    if (v != web || loaded) return;
                    loaded = true;
                    run();
                }

                @Override
                public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail detail) {
                    if (v == web) {
                        destroy();
                        finish(null, "the drawing stopped");
                    }
                    return true;
                }
            });
            // It is never shown, but Mermaid measures texts in it
            view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
            view.layout(0, 0, 1080, 1920);
            view.loadDataWithBaseURL(ORIGIN, PAGE, "text/html", "utf-8", null);
        }

        private void run() {
            Job job = running;
            if (job == null || web == null) return;
            float density = web.getResources().getDisplayMetrics().density;
            web.evaluateJavascript(DRAW + "(" + job.id + "," + JSONObject.quote(job.source)
                .replace("\u2028", "\\u2028").replace("\u2029", "\\u2029") + "," + job.night + ",'"
                + String.format("#%06x", job.background & 0xFFFFFF) + "'," + Math.min(3f, density) + ")", null);
        }

        private void finish(@Nullable Diagram diagram, @Nullable String error) {
            main.removeCallbacks(onTimeout);
            Job job = running;
            running = null;
            if (job != null) job.callback.onDrawn(diagram, error);
            if (app != null) next(app);
        }

        private void destroy() {
            main.removeCallbacks(onIdle);
            WebView view = web;
            web = null;
            loaded = false;
            if (view != null) view.destroy();
        }

        private final class Bridge {
            /** On a thread of the WebView: the picture is decoded there. */
            @JavascriptInterface
            public void drawn(int id, String base64, int width) {
                Diagram diagram = null;
                try {
                    byte[] png = Base64.decode(base64, Base64.DEFAULT);
                    Bitmap bitmap = BitmapFactory.decodeByteArray(png, 0, png.length);
                    if (bitmap != null) diagram = new Diagram(bitmap, png, width);
                } catch (IllegalArgumentException | OutOfMemoryError e) {
                    // As if it had failed
                }
                Diagram drawn = diagram;
                main.post(() -> {
                    if (running != null && running.id == id) finish(drawn, "no picture");
                });
            }

            @JavascriptInterface
            public void failed(int id, String message) {
                main.post(() -> {
                    if (running != null && running.id == id) finish(null, firstLine(message));
                });
            }
        }

        /** Mermaid's parser goes on with the source and an arrow below its first line. */
        @NonNull
        static String firstLine(@Nullable String message) {
            String text = message == null ? "" : message.trim();
            int end = text.indexOf('\n');
            if (end >= 0) text = text.substring(0, end);
            if (text.endsWith(":")) text = text.substring(0, text.length() - 1);
            return text.isEmpty() ? "could not be drawn" : text.length() > 120 ? text.substring(0, 119) + "…" : text;
        }
    }
}
