package com.termux.app.chat;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDialog;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.termux.R;

import java.util.Locale;

/**
 * In-app modal preview & download dialog for remote files referenced in Chat View
 * (e.g. {@code file:///path/to/file#L10-L20} or repo-relative paths).
 */
final class ChatFilePreviewDialog {
    private ChatFilePreviewDialog() { }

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
        int[] lineRange = parseLineRange(rawPath);
        int startLine = lineRange[0];
        int endLine = lineRange[1];

        AppCompatDialog dialog = new AppCompatDialog(context);
        dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE);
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

        TextView pathView = new TextView(context);
        pathView.setText(rawPath);
        pathView.setTextColor(muted);
        pathView.setTextSize(11);
        pathView.setSingleLine();
        pathView.setEllipsize(TextUtils.TruncateAt.START);
        titleCol.addView(pathView);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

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

        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.dimAmount = 0.55f;
            window.setAttributes(lp);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        dialog.show();

        client.fetchFilePreview(scope, rawPath, new ChatClient.Callback<ChatClient.FilePreview>() {
            @Override
            public void onSuccess(ChatClient.FilePreview preview) {
                loaded[0] = preview;
                nameView.setText(preview.name);
                pathView.setText(preview.path + " · " + formatSize(preview.size)
                    + (preview.truncated ? " (truncated)" : ""));
                body.removeAllViews();

                if (preview.imageUrl != null) {
                    ImageView iv = new ImageView(context);
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    iv.setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12));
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
                    ScrollView vScroll = new ScrollView(context);
                    HorizontalScrollView hScroll = new HorizontalScrollView(context);
                    TextView code = new TextView(context);
                    code.setTypeface(Typeface.MONOSPACE);
                    code.setTextSize(12);
                    code.setLineSpacing(0f, 1.28f);
                    code.setTextIsSelectable(true);
                    code.setPadding(dp(context, 12), dp(context, 10), dp(context, 16), dp(context, 24));
                    code.setText(formatWithLineNumbers(preview.content, fg, muted, startLine, endLine));
                    hScroll.addView(code);
                    vScroll.addView(hScroll);
                    body.addView(vScroll, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    if (startLine > 1) {
                        vScroll.post(() -> {
                            if (code.getLayout() != null && startLine - 1 < code.getLayout().getLineCount()) {
                                int y = code.getLayout().getLineTop(Math.max(0, startLine - 3));
                                vScroll.scrollTo(0, y);
                            }
                        });
                    }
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

    private static CharSequence formatWithLineNumbers(String content, int fg, int muted, int hlStart, int hlEnd) {
        String[] lines = content.split("\n", -1);
        int width = Math.max(2, String.valueOf(lines.length).length());
        int numColor = ColorUtils.setAlphaComponent(muted, 150);
        int hlBg = 0x337AA2F7;
        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (int i = 0; i < lines.length; i++) {
            int lineNo = i + 1;
            int rowStart = sb.length();
            String prefix = String.format(Locale.ROOT, "%" + width + "d  ", lineNo);
            sb.append(prefix);
            sb.setSpan(new ForegroundColorSpan(numColor), rowStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            int textStart = sb.length();
            sb.append(lines[i]).append('\n');
            sb.setSpan(new ForegroundColorSpan(fg), textStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (hlStart > 0 && lineNo >= hlStart && lineNo <= Math.max(hlStart, hlEnd)) {
                sb.setSpan(new BackgroundColorSpan(hlBg), rowStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return sb;
    }

    private static int[] parseLineRange(String raw) {
        int hash = raw.indexOf('#');
        if (hash < 0) return new int[] {0, 0};
        String frag = raw.substring(hash + 1).trim();
        if (!frag.startsWith("L")) return new int[] {0, 0};
        try {
            String rest = frag.substring(1);
            int dash = rest.indexOf('-');
            if (dash > 0) {
                int s = Integer.parseInt(rest.substring(0, dash));
                String ePart = rest.substring(dash + 1);
                if (ePart.startsWith("L")) ePart = ePart.substring(1);
                int e = Integer.parseInt(ePart);
                return new int[] {s, e};
            }
            int s = Integer.parseInt(rest);
            return new int[] {s, s};
        } catch (NumberFormatException ignored) {
            return new int[] {0, 0};
        }
    }

    private static String shortName(String raw) {
        String s = raw;
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash);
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
