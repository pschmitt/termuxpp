package com.termux.app.chat;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDialog;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.Collections;
import java.util.List;

/** Full-screen modal image viewer with prev/next navigation and download support. */
final class ChatImageViewerDialog {
    private ChatImageViewerDialog() { }

    static void show(@NonNull Context context, @NonNull ChatClient client, @NonNull String imageUrl) {
        show(context, client, Collections.singletonList(imageUrl), 0);
    }

    static void show(@NonNull Context context, @NonNull ChatClient client,
                     @NonNull List<String> imageUrls, int initialIndex) {
        if (imageUrls.isEmpty()) return;
        final int[] index = {Math.max(0, Math.min(initialIndex, imageUrls.size() - 1))};

        AppCompatDialog dialog = new AppCompatDialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(Color.BLACK);

        ImageView imageView = new ImageView(context);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        imageView.setOnClickListener(v -> dialog.dismiss());
        root.addView(imageView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ProgressBar progress = new ProgressBar(context);
        root.addView(progress, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Top-right action bar (Download + Close)
        LinearLayout topActions = new LinearLayout(context);
        topActions.setGravity(Gravity.CENTER_VERTICAL);
        TextView downloadBtn = makeCircleButton(context, "↓", 18);
        TextView closeBtn = makeCircleButton(context, "×", 22);
        LinearLayout.LayoutParams dlLp = new LinearLayout.LayoutParams(dp(context, 40), dp(context, 40));
        dlLp.setMarginEnd(dp(context, 10));
        topActions.addView(downloadBtn, dlLp);
        topActions.addView(closeBtn, new LinearLayout.LayoutParams(dp(context, 40), dp(context, 40)));
        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        topLp.topMargin = dp(context, 28);
        topLp.setMarginEnd(dp(context, 16));
        root.addView(topActions, topLp);
        closeBtn.setOnClickListener(v -> dialog.dismiss());

        // Left / Right navigation buttons + bottom counter (shown when >1 image)
        TextView prevBtn = makeCircleButton(context, "‹", 26);
        TextView nextBtn = makeCircleButton(context, "›", 26);
        TextView counter = new TextView(context);
        counter.setTextColor(Color.WHITE);
        counter.setTextSize(13);
        counter.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        counter.setPadding(dp(context, 12), dp(context, 5), dp(context, 12), dp(context, 5));
        GradientDrawable counterBg = new GradientDrawable();
        counterBg.setCornerRadius(dp(context, 14));
        counterBg.setColor(0x88000000);
        counter.setBackground(counterBg);

        if (imageUrls.size() > 1) {
            FrameLayout.LayoutParams prevLp = new FrameLayout.LayoutParams(
                dp(context, 44), dp(context, 44), Gravity.START | Gravity.CENTER_VERTICAL);
            prevLp.setMarginStart(dp(context, 12));
            root.addView(prevBtn, prevLp);

            FrameLayout.LayoutParams nextLp = new FrameLayout.LayoutParams(
                dp(context, 44), dp(context, 44), Gravity.END | Gravity.CENTER_VERTICAL);
            nextLp.setMarginEnd(dp(context, 12));
            root.addView(nextBtn, nextLp);

            FrameLayout.LayoutParams counterLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            counterLp.bottomMargin = dp(context, 28);
            root.addView(counter, counterLp);
        }

        Runnable loadCurrent = () -> {
            int i = index[0];
            String url = imageUrls.get(i);
            counter.setText((i + 1) + " / " + imageUrls.size());
            prevBtn.setAlpha(i > 0 ? 1f : 0.35f);
            nextBtn.setAlpha(i < imageUrls.size() - 1 ? 1f : 0.35f);
            progress.setVisibility(View.VISIBLE);
            imageView.setImageDrawable(null);
            client.loadBitmap(url, 0, new ChatClient.Callback<Bitmap>() {
                @Override
                public void onSuccess(Bitmap result) {
                    if (index[0] != i) return;
                    progress.setVisibility(View.GONE);
                    imageView.setImageBitmap(result);
                }

                @Override
                public void onError(@NonNull String message) {
                    if (index[0] != i) return;
                    progress.setVisibility(View.GONE);
                    Toast.makeText(context, "Failed to load image", Toast.LENGTH_SHORT).show();
                }
            });
        };

        prevBtn.setOnClickListener(v -> {
            if (index[0] > 0) {
                index[0]--;
                loadCurrent.run();
            }
        });
        nextBtn.setOnClickListener(v -> {
            if (index[0] < imageUrls.size() - 1) {
                index[0]++;
                loadCurrent.run();
            }
        });
        downloadBtn.setOnClickListener(v -> {
            String url = imageUrls.get(index[0]);
            String name = "chat-image-" + System.currentTimeMillis() + ".png";
            client.downloadBytes(url, new ChatClient.Callback<byte[]>() {
                @Override
                public void onSuccess(byte[] bytes) {
                    boolean ok = saveToDownloads(context, name, "image/png", bytes);
                    Toast.makeText(context, ok ? "Saved to Downloads/" + name : "Save failed", Toast.LENGTH_SHORT).show();
                }

                @Override
                public void onError(@NonNull String message) {
                    Toast.makeText(context, "Download failed: " + message, Toast.LENGTH_SHORT).show();
                }
            });
        });

        dialog.setContentView(root);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        }
        dialog.show();
        loadCurrent.run();
    }

    static boolean saveToDownloads(@NonNull Context context, @NonNull String filename,
                                   @NonNull String mimeType, @NonNull byte[] bytes) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, filename);
                values.put(MediaStore.Downloads.MIME_TYPE, mimeType);
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = context.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) return false;
                try (OutputStream out = context.getContentResolver().openOutputStream(uri)) {
                    if (out == null) return false;
                    out.write(bytes);
                }
                return true;
            } else {
                File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (!dir.exists()) dir.mkdirs();
                File outFile = new File(dir, filename);
                try (FileOutputStream out = new FileOutputStream(outFile)) {
                    out.write(bytes);
                }
                return true;
            }
        } catch (Exception e) {
            return false;
        }
    }

    private static TextView makeCircleButton(Context context, String label, float textSizeSp) {
        TextView btn = new TextView(context);
        btn.setText(label);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(textSizeSp);
        btn.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x99181820);
        bg.setStroke(dp(context, 1), 0x44FFFFFF);
        btn.setBackground(bg);
        return btn;
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
