package com.termux.app.chat;

import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.termux.R;

/**
 * The popup behind the composer's "+": a small rounded card above the button with Camera, Photos and Files. A tap
 * outside closes it. The intents it leads to are built here so that they are unit tested.
 */
public final class ChatAttachMenu {
    interface Listener {
        void onTakePhoto();
        void onChoosePhoto();
        void onAttachFile();
    }

    private ChatAttachMenu() { }

    /** The camera app, writing the photo to {@code output} (a FileProvider uri). */
    @NonNull
    public static Intent cameraIntent(@NonNull Uri output) {
        Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        intent.putExtra(MediaStore.EXTRA_OUTPUT, output);
        intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return intent;
    }

    /** The system photo picker (several photos), or a content picker for images before Android 13. */
    @NonNull
    public static Intent photosIntent(int sdk) {
        Intent intent;
        if (sdk >= Build.VERSION_CODES.TIRAMISU) {
            intent = new Intent(MediaStore.ACTION_PICK_IMAGES);
            intent.setType("image/*");
            intent.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit());
        } else {
            intent = new Intent(Intent.ACTION_GET_CONTENT);
            intent.setType("image/*");
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
        }
        return intent;
    }

    /** The document picker for files of any type (images among them are attached as images). */
    @NonNull
    public static Intent filesIntent() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        return intent;
    }

    /** The card with its three rows; {@code dismiss} runs before a row's action. */
    @NonNull
    static LinearLayout build(@NonNull Context context, @NonNull Listener listener, @NonNull Runnable dismiss) {
        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(context, 18));
        bg.setColor(ColorUtils.blendARGB(surface, fg, ColorUtils.calculateLuminance(surface) < 0.5 ? 0.08f : 0.0f));
        bg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 50));
        card.setBackground(bg);
        card.setPadding(0, dp(context, 6), 0, dp(context, 6));
        card.setElevation(dp(context, 8));
        card.addView(row(context, R.drawable.ui_ic_camera, "Camera", fg, muted, () -> {
            dismiss.run();
            listener.onTakePhoto();
        }));
        card.addView(row(context, R.drawable.ui_ic_photo_library, "Photos", fg, muted, () -> {
            dismiss.run();
            listener.onChoosePhoto();
        }));
        card.addView(row(context, R.drawable.ui_ic_program_files, "Files", fg, muted, () -> {
            dismiss.run();
            listener.onAttachFile();
        }));
        return card;
    }

    /** Shows the menu above {@code anchor}, its start edge on the anchor's. */
    static PopupWindow show(@NonNull Context context, @NonNull View anchor, @NonNull Listener listener) {
        PopupWindow[] holder = new PopupWindow[1];
        LinearLayout card = build(context, listener, () -> holder[0].dismiss());
        // The shadow needs room around the card
        FrameLayoutHolder wrap = new FrameLayoutHolder(context, card);
        PopupWindow popup = new PopupWindow(wrap.view, dp(context, 240) + 2 * dp(context, 12),
            ViewGroup.LayoutParams.WRAP_CONTENT, false);
        holder[0] = popup;
        // Not focusable: a focusable popup takes the window's focus and Android closes the keyboard; a tap
        // outside still dismisses it
        popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        wrap.view.measure(View.MeasureSpec.makeMeasureSpec(popup.getWidth(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int up = -(anchor.getHeight() + wrap.view.getMeasuredHeight() - dp(context, 4));
        popup.showAsDropDown(anchor, -dp(context, 12) + dp(context, 4), up, Gravity.START);
        return popup;
    }

    private static final class FrameLayoutHolder {
        final LinearLayout view;

        FrameLayoutHolder(Context context, View card) {
            view = new LinearLayout(context);
            view.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 12));
            view.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    @NonNull
    private static View row(Context context, @DrawableRes int icon, String label, int fg, int muted, Runnable action) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(context, 52));
        row.setPadding(dp(context, 18), 0, dp(context, 18), 0);
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.BLACK);
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(muted, 60)), null, mask));
        row.setClickable(true);
        row.setFocusable(true);
        row.setContentDescription(label);
        row.setOnClickListener(v -> action.run());
        ImageView iv = new ImageView(context);
        iv.setImageResource(icon);
        iv.setImageTintList(ColorStateList.valueOf(fg));
        LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(context, 22), dp(context, 22));
        ivLp.setMarginEnd(dp(context, 16));
        row.addView(iv, ivLp);
        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextColor(fg);
        tv.setTextSize(16);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 52)));
        return row;
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
