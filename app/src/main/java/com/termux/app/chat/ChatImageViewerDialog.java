package com.termux.app.chat;

import android.content.ContentValues;
import android.content.Context;
import android.content.res.ColorStateList;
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
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDialog;

import com.termux.R;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.Collections;
import java.util.List;

/**
 * Modern full-screen media viewer with translucent gradient chrome, tap-to-hide controls,
 * swipe + chevron prev/next navigation, dot indicators, and Downloads saving.
 */
final class ChatImageViewerDialog {
    private ChatImageViewerDialog() { }

    static void show(@NonNull Context context, @NonNull ChatClient client, @NonNull String imageUrl) {
        show(context, client, Collections.singletonList(imageUrl), 0);
    }

    /** Where the viewer gets its images from: the daemon, or bytes already on the phone. */
    interface Source {
        int size();
        void loadBitmap(int index, @NonNull ChatClient.Callback<Bitmap> callback);
        void downloadBytes(int index, @NonNull ChatClient.Callback<byte[]> callback);
    }

    static void show(@NonNull Context context, @NonNull ChatClient client,
                     @NonNull List<String> imageUrls, int initialIndex) {
        show(context, new Source() {
            @Override public int size() { return imageUrls.size(); }
            @Override public void loadBitmap(int i, @NonNull ChatClient.Callback<Bitmap> cb) {
                client.loadBitmap(imageUrls.get(i), 0, cb);
            }
            @Override public void downloadBytes(int i, @NonNull ChatClient.Callback<byte[]> cb) {
                client.downloadBytes(imageUrls.get(i), cb);
            }
        }, initialIndex);
    }

    /** Shows images that are only local, such as the attachments staged for the next prompt. */
    @NonNull
    static AppCompatDialog showLocal(@NonNull Context context, @NonNull List<byte[]> images, int initialIndex) {
        return show(context, new Source() {
            @Override public int size() { return images.size(); }
            @Override public void loadBitmap(int i, @NonNull ChatClient.Callback<Bitmap> cb) {
                Bitmap bmp = ChatClient.decodeDownsampled(images.get(i), 2048);
                if (bmp != null) cb.onSuccess(bmp); else cb.onError("Invalid image data");
            }
            @Override public void downloadBytes(int i, @NonNull ChatClient.Callback<byte[]> cb) {
                cb.onSuccess(images.get(i));
            }
        }, initialIndex);
    }

    @NonNull
    static AppCompatDialog show(@NonNull Context context, @NonNull Source source, int initialIndex) {
        final int count = source.size();
        final int[] index = {Math.max(0, Math.min(initialIndex, Math.max(0, count - 1)))};
        final boolean[] chromeVisible = {true};

        AppCompatDialog dialog = new AppCompatDialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(Color.BLACK);

        ZoomImageView imageView = new ZoomImageView(context);
        root.addView(imageView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ProgressBar progress = new ProgressBar(context);
        root.addView(progress, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Top translucent gradient bar: ← Back on left, counter next to it, Download icon on right
        LinearLayout topBar = new LinearLayout(context);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(context, 8), dp(context, 34), dp(context, 12), dp(context, 18));
        GradientDrawable topScrim = new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[] {0xD8000000, 0x77000000, 0x00000000});
        topBar.setBackground(topScrim);

        ImageButton backBtn = makeChromeIconButton(context, R.drawable.ui_ic_arrow_back, "Close");
        backBtn.setOnClickListener(v -> dialog.dismiss());
        topBar.addView(backBtn, new LinearLayout.LayoutParams(dp(context, 44), dp(context, 44)));

        TextView counterView = new TextView(context);
        counterView.setTextColor(0xEEFFFFFF);
        counterView.setTextSize(15);
        counterView.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        LinearLayout.LayoutParams counterLp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        counterLp.setMarginStart(dp(context, 8));
        topBar.addView(counterView, counterLp);

        ImageButton downloadBtn = makeChromeIconButton(context, R.drawable.ui_ic_download, "Download image");
        topBar.addView(downloadBtn, new LinearLayout.LayoutParams(dp(context, 44), dp(context, 44)));

        root.addView(topBar, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Pixel-centered vector chevrons for Prev / Next
        ImageButton prevBtn = makeNavChevronButton(context, R.drawable.ui_ic_chevron_left, "Previous image");
        ImageButton nextBtn = makeNavChevronButton(context, R.drawable.ui_ic_chevron_right, "Next image");

        // Bottom dot indicator strip (when 2..8 images)
        LinearLayout dotsRow = new LinearLayout(context);
        dotsRow.setGravity(Gravity.CENTER);
        dotsRow.setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 28));
        GradientDrawable botScrim = new GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            new int[] {0xAA000000, 0x00000000});
        dotsRow.setBackground(botScrim);

        if (count > 1) {
            FrameLayout.LayoutParams prevLp = new FrameLayout.LayoutParams(
                dp(context, 42), dp(context, 42), Gravity.START | Gravity.CENTER_VERTICAL);
            prevLp.setMarginStart(dp(context, 10));
            root.addView(prevBtn, prevLp);

            FrameLayout.LayoutParams nextLp = new FrameLayout.LayoutParams(
                dp(context, 42), dp(context, 42), Gravity.END | Gravity.CENTER_VERTICAL);
            nextLp.setMarginEnd(dp(context, 10));
            root.addView(nextBtn, nextLp);

            if (count <= 10) {
                root.addView(dotsRow, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
            }
        }

        Runnable updateDots = () -> {
            if (count <= 1 || count > 10) return;
            dotsRow.removeAllViews();
            for (int i = 0; i < count; i++) {
                boolean active = i == index[0];
                View dot = new View(context);
                GradientDrawable d = new GradientDrawable();
                d.setShape(GradientDrawable.OVAL);
                d.setColor(active ? Color.WHITE : 0x55FFFFFF);
                dot.setBackground(d);
                int sz = dp(context, active ? 7 : 5);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(sz, sz);
                lp.setMarginStart(dp(context, 4));
                lp.setMarginEnd(dp(context, 4));
                dotsRow.addView(dot, lp);
            }
        };

        Runnable loadCurrent = () -> {
            int i = index[0];
            counterView.setText(count > 1 ? (i + 1) + " of " + count : "");
            prevBtn.setVisibility(count > 1 && i > 0 ? View.VISIBLE : View.GONE);
            nextBtn.setVisibility(count > 1 && i < count - 1 ? View.VISIBLE : View.GONE);
            updateDots.run();
            progress.setVisibility(View.VISIBLE);
            imageView.setImageDrawable(null);
            source.loadBitmap(i, new ChatClient.Callback<Bitmap>() {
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

        Runnable toggleChrome = () -> {
            chromeVisible[0] = !chromeVisible[0];
            float target = chromeVisible[0] ? 1f : 0f;
            topBar.animate().alpha(target).setDuration(180).start();
            prevBtn.animate().alpha(target).setDuration(180).start();
            nextBtn.animate().alpha(target).setDuration(180).start();
            dotsRow.animate().alpha(target).setDuration(180).start();
            topBar.setClickable(chromeVisible[0]);
            prevBtn.setEnabled(chromeVisible[0]);
            nextBtn.setEnabled(chromeVisible[0]);
        };

        // Pinch and double tap zoom; a tap toggles the chrome, a swipe at the
        // fitted size pages
        imageView.setListener(new ZoomImageView.Listener() {
            @Override
            public void onSingleTap() {
                toggleChrome.run();
            }

            @Override
            public void onFling(float dx) {
                if (dx < 0 && index[0] < count - 1) {
                    index[0]++;
                    loadCurrent.run();
                } else if (dx > 0 && index[0] > 0) {
                    index[0]--;
                    loadCurrent.run();
                }
            }
        });

        prevBtn.setOnClickListener(v -> {
            if (index[0] > 0) {
                index[0]--;
                loadCurrent.run();
            }
        });
        nextBtn.setOnClickListener(v -> {
            if (index[0] < count - 1) {
                index[0]++;
                loadCurrent.run();
            }
        });
        downloadBtn.setOnClickListener(v -> {
            String name = "chat-image-" + System.currentTimeMillis() + ".png";
            source.downloadBytes(index[0], new ChatClient.Callback<byte[]>() {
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
        return dialog;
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

    private static ImageButton makeChromeIconButton(Context context, @DrawableRes int iconRes, String desc) {
        ImageButton btn = new ImageButton(context);
        btn.setImageResource(iconRes);
        btn.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        btn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btn.setPadding(dp(context, 10), dp(context, 10), dp(context, 10), dp(context, 10));
        btn.setBackground(null);
        btn.setContentDescription(desc);
        return btn;
    }

    private static ImageButton makeNavChevronButton(Context context, @DrawableRes int iconRes, String desc) {
        ImageButton btn = new ImageButton(context);
        btn.setImageResource(iconRes);
        btn.setImageTintList(ColorStateList.valueOf(0xEEFFFFFF));
        btn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btn.setPadding(dp(context, 8), dp(context, 8), dp(context, 8), dp(context, 8));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x66121218);
        btn.setBackground(bg);
        btn.setContentDescription(desc);
        return btn;
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
