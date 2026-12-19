package com.termux.app.chat;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * In-app modal preview & download dialog for remote files referenced in Chat View
 * (e.g. {@code file:///path/to/file#L10-L20} or repo-relative paths).
 */
final class ChatFilePreviewDialog {
    private ChatFilePreviewDialog() { }

    /** Tint of the lines a link points at. */
    private static final int TARGET_TINT = 0x557AA2F7;

    /** Spans and text metrics for a large file take a while: they are built here, not on the main thread. */
    private static final ExecutorService BUILDER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "chat-code-build");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static boolean isDark(@NonNull Context context) {
        return (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
    }

    static void show(@NonNull Context context,
                     @NonNull ChatClient client,
                     @NonNull String sessionId,
                     @NonNull String rawPath) {
        show(context, client, ChatClient.FileScope.session(sessionId), rawPath, null);
    }

    /**
     * Preview a file of any tmux pane of the host that {@code client} talks to, not only of an agent
     * session. Relative paths are resolved against the pane's current directory.
     *
     * @param onDismiss Run when the dialog goes away, or null.
     */
    public static void showForPane(@NonNull Context context,
                                   @NonNull ChatClient client,
                                   @NonNull String paneId,
                                   @NonNull String rawPath,
                                   @Nullable Runnable onDismiss) {
        show(context, client, ChatClient.FileScope.pane(paneId), rawPath, onDismiss);
    }

    private static void show(@NonNull Context context,
                             @NonNull ChatClient client,
                             @NonNull ChatClient.FileScope scope,
                             @NonNull String rawPath,
                             @Nullable Runnable onDismiss) {
        int[] lineRange = ChatCode.parseTarget(rawPath);
        int startLine = lineRange[0];
        int endLine = lineRange[1];

        BottomSheetDialog dialog = ChatSheets.create(context);
        if (onDismiss != null) dialog.setOnDismissListener(d -> onDismiss.run());

        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        int shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable rootBg = new GradientDrawable();
        float r = dp(context, 18);
        rootBg.setCornerRadii(new float[] {r, r, r, r, 0f, 0f, 0f, 0f});
        rootBg.setColor(surface);
        rootBg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 32));
        root.setBackground(rootBg);

        // Header
        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(context, 14), dp(context, 12), dp(context, 10), dp(context, 10));

        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView nameView = new TextView(context);
        nameView.setText(shortName(rawPath));
        nameView.setTextColor(fg);
        nameView.setTextSize(15);
        nameView.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        nameView.setSingleLine();
        nameView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        titleCol.addView(nameView);

        // The language sits right under the file name, in front of the path
        LinearLayout pathRow = new LinearLayout(context);
        pathRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView languageView = new TextView(context);
        languageView.setTextColor(muted);
        languageView.setTextSize(11);
        languageView.setSingleLine();
        languageView.setPadding(dp(context, 7), dp(context, 1), dp(context, 7), dp(context, 1));
        GradientDrawable languageBg = new GradientDrawable();
        languageBg.setCornerRadius(dp(context, 8));
        languageBg.setColor(shelf);
        languageView.setBackground(languageBg);
        languageView.setVisibility(View.GONE);
        LinearLayout.LayoutParams languageLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        languageLp.setMarginEnd(dp(context, 6));
        pathRow.addView(languageView, languageLp);

        TextView pathView = new TextView(context);
        pathView.setText(rawPath);
        pathView.setTextColor(muted);
        pathView.setTextSize(11);
        pathView.setSingleLine();
        pathView.setEllipsize(TextUtils.TruncateAt.START);
        pathRow.addView(pathView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titleCol.addView(pathRow);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        TextView wrapBtn = makeHeaderChip(context, "Wrap", shelf, muted);
        wrapBtn.setVisibility(View.GONE);
        header.addView(wrapBtn, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView copyBtn = makeHeaderChip(context, "Copy", shelf, fg);
        copyBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        copyLp.setMarginStart(dp(context, 6));
        header.addView(copyBtn, copyLp);

        TextView downloadBtn = makeHeaderChip(context, "Download", shelf, fg);
        LinearLayout.LayoutParams dlLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlLp.setMarginStart(dp(context, 6));
        header.addView(downloadBtn, dlLp);

        TextView closeBtn = makeHeaderChip(context, "×", shelf, muted);
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        closeLp.setMarginStart(dp(context, 6));
        header.addView(closeBtn, closeLp);
        closeBtn.setOnClickListener(v -> dialog.dismiss());

        root.addView(header, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View divider = new View(context);
        divider.setBackgroundColor(ColorUtils.setAlphaComponent(muted, 32));
        root.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        // Body
        FrameLayout body = new FrameLayout(context);
        ProgressBar spinner = new ProgressBar(context);
        body.addView(spinner, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        int height = (int) (context.getResources().getDisplayMetrics().heightPixels * 0.72f);
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));

        final ChatClient.FilePreview[] loaded = {null};
        downloadBtn.setOnClickListener(v -> {
            String filename = loaded[0] != null ? loaded[0].name : shortName(rawPath);
            String mime = loaded[0] != null ? loaded[0].mimeType : "application/octet-stream";
            Toast.makeText(context, "Downloading " + filename + "…", Toast.LENGTH_SHORT).show();
            client.downloadFile(scope, rawPath, new ChatClient.Callback<byte[]>() {
                @Override
                public void onSuccess(byte[] bytes) {
                    boolean ok = ChatImageViewerDialog.saveToDownloads(context, filename, mime, bytes);
                    Toast.makeText(context,
                        ok ? "Saved to Downloads/" + filename : "Failed to save file",
                        Toast.LENGTH_SHORT).show();
                }

                @Override
                public void onError(@NonNull String message) {
                    Toast.makeText(context, "Download failed: " + message, Toast.LENGTH_SHORT).show();
                }
            });
        });

        ChatSheets.show(dialog, root, 0.55f, ViewGroup.LayoutParams.WRAP_CONTENT, false);

        client.fetchFilePreview(scope, rawPath, isDark(context) ? "dark" : "light", new ChatClient.Callback<ChatClient.FilePreview>() {
            @Override
            public void onSuccess(ChatClient.FilePreview preview) {
                loaded[0] = preview;
                nameView.setText(preview.name);
                if (preview.highlight != null && !preview.highlight.language.isEmpty()) {
                    languageView.setText(preview.highlight.language);
                    languageView.setVisibility(View.VISIBLE);
                }
                pathView.setText(preview.path + " · " + formatSize(preview.size)
                    + (preview.truncated ? " (truncated)" : ""));
                boolean textPreview = preview.imageUrl == null && preview.isText && preview.content != null;
                // The spinner stays until a text preview is built
                if (!textPreview) body.removeAllViews();

                if (preview.imageUrl != null) {
                    // Pinch and double tap zoom
                    ZoomImageView iv = new ZoomImageView(context);
                    body.addView(iv, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    client.loadBitmap(preview.imageUrl, 0, new ChatClient.Callback<Bitmap>() {
                        @Override
                        public void onSuccess(Bitmap result) { iv.setImageBitmap(result); }
                        @Override
                        public void onError(@NonNull String message) { }
                    });
                    return;
                }

                if (preview.isText && preview.content != null) {
                    copyBtn.setVisibility(View.VISIBLE);
                    copyBtn.setOnClickListener(v -> {
                        ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText(preview.name, preview.content));
                            Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show();
                        }
                    });
                    // The spans are built off the main thread; the spinner stays until they are ready.
                    final ChatCode.Highlight hl = preview.highlight;
                    final int codeFg = hl != null ? hl.foreground : fg;
                    final int codeBg = hl != null ? hl.background : surface;
                    // The text is measured there too (PrecomputedText), with the metrics of the code view
                    ChatCodeView codeView = new ChatCodeView(context);
                    final androidx.core.text.PrecomputedTextCompat.Params params = codeView.textParams();
                    BUILDER.execute(() -> {
                        ChatCode.Built built = ChatCode.build(preview.content, hl);
                        built.precompute(params);
                        MAIN.post(() -> {
                            if (!dialog.isShowing()) return;
                            codeView.setCode(built, codeFg, codeBg, TARGET_TINT, startLine, endLine);
                            body.removeAllViews();
                            body.addView(codeView, new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                            wrapBtn.setVisibility(View.VISIBLE);
                            wrapBtn.setOnClickListener(v -> {
                                boolean wrap = !codeView.isWrapping();
                                codeView.setWrap(wrap);
                                wrapBtn.setTextColor(wrap ? fg : muted);
                            });
                        });
                    });
                    return;
                }

                TextView info = new TextView(context);
                info.setText("Binary file (" + preview.mimeType + ", " + formatSize(preview.size)
                    + ")\n\nTap Download to save it to your device.");
                info.setTextColor(muted);
                info.setTextSize(14);
                info.setGravity(Gravity.CENTER);
                info.setPadding(dp(context, 24), dp(context, 24), dp(context, 24), dp(context, 24));
                body.addView(info, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }

            @Override
            public void onError(@NonNull String message) {
                body.removeAllViews();
                TextView err = new TextView(context);
                err.setText("Could not load file:\n" + message);
                err.setTextColor(0xFFBF616A);
                err.setTextSize(13.5f);
                err.setGravity(Gravity.CENTER);
                err.setPadding(dp(context, 24), dp(context, 24), dp(context, 24), dp(context, 24));
                body.addView(err, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
        });
    }

    private static String shortName(String raw) {
        String s = raw;
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash);
        s = s.replaceFirst(":\\d+(?:-\\d+)?(?::\\d+)?$", "");
        int slash = s.lastIndexOf('/');
        return slash >= 0 && slash + 1 < s.length() ? s.substring(slash + 1) : s;
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024.0));
    }

    private static TextView makeHeaderChip(Context context, String label, int bgColor, int fgColor) {
        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextColor(fgColor);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        tv.setPadding(dp(context, 10), dp(context, 5), dp(context, 10), dp(context, 5));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(context, 12));
        bg.setColor(bgColor);
        tv.setBackground(bg);
        return tv;
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
