package com.termux.app.chat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDialog;

/** Full-screen modal image viewer for inspecting screenshots and images from Chat View. */
final class ChatImageViewerDialog {
    private ChatImageViewerDialog() { }

    static void show(@NonNull Context context, @NonNull ChatClient client, @NonNull String imageUrl) {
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
        FrameLayout.LayoutParams progressLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(progress, progressLp);

        dialog.setContentView(root);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        }
        dialog.show();

        client.loadBitmap(imageUrl, 0, new ChatClient.Callback<Bitmap>() {
            @Override
            public void onSuccess(Bitmap result) {
                progress.setVisibility(android.view.View.GONE);
                imageView.setImageBitmap(result);
            }

            @Override
            public void onError(@NonNull String message) {
                dialog.dismiss();
            }
        });
    }
}
