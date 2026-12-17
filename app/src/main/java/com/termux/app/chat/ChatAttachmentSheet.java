package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDialog;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.google.android.material.color.MaterialColors;
import com.termux.R;

/**
 * Native Material-style bottom sheet for choosing what to attach in Chat View:
 * Take photo (camera), Choose photo (gallery), or Attach file (document picker).
 */
final class ChatAttachmentSheet {
    interface Listener {
        void onTakePhoto();
        void onChoosePhoto();
        void onAttachFile();
    }

    private ChatAttachmentSheet() { }

    static void show(@NonNull Context context, @NonNull View themeAnchor,
                     @androidx.annotation.Nullable Integer customAccent, @NonNull Listener listener) {
        AppCompatDialog dialog = new AppCompatDialog(context);
        dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE);

        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        int shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        int accent = customAccent != null
            ? customAccent
            : MaterialColors.getColor(themeAnchor, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary);

        LinearLayout sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        float r = dp(context, 22);
        bg.setCornerRadii(new float[] {r, r, r, r, 0f, 0f, 0f, 0f});
        bg.setColor(surface);
        bg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 28));
        sheet.setBackground(bg);
        sheet.setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 22));

        // Top drag handle
        View handle = new View(context);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(dp(context, 2));
        handleBg.setColor(ColorUtils.setAlphaComponent(muted, 95));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(context, 36), dp(context, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(context, 16);
        sheet.addView(handle, handleLp);

        // 3 equal-width modern tile buttons
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setBaselineAligned(false);

        row.addView(makeTile(context, R.drawable.ui_ic_camera, "Camera", 0xFF7AA2F7, shelf, fg, v -> {
            dialog.dismiss();
            listener.onTakePhoto();
        }), makeTileLp(context, false));

        row.addView(makeTile(context, R.drawable.ui_ic_photo_library, "Photos", accent, shelf, fg, v -> {
            dialog.dismiss();
            listener.onChoosePhoto();
        }), makeTileLp(context, false));

        row.addView(makeTile(context, R.drawable.ui_ic_program_files, "Files", 0xFFA3BE8C, shelf, fg, v -> {
            dialog.dismiss();
            listener.onAttachFile();
        }), makeTileLp(context, true));

        sheet.addView(row, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog.setContentView(sheet);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.dimAmount = 0.5f;
            window.setAttributes(lp);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        dialog.show();
    }

    private static LinearLayout.LayoutParams makeTileLp(Context context, boolean last) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        if (!last) lp.setMarginEnd(dp(context, 10));
        return lp;
    }

    private static View makeTile(Context context, @DrawableRes int iconRes, String label,
                                 int tint, int shelf, int fg, View.OnClickListener onClick) {
        LinearLayout tile = new LinearLayout(context);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(context, 10), dp(context, 16), dp(context, 10), dp(context, 14));
        GradientDrawable tileBg = new GradientDrawable();
        tileBg.setCornerRadius(dp(context, 16));
        tileBg.setColor(ColorUtils.setAlphaComponent(shelf, 200));
        tile.setBackground(tileBg);

        FrameLayout circle = new FrameLayout(context);
        GradientDrawable circleBg = new GradientDrawable();
        circleBg.setShape(GradientDrawable.OVAL);
        circleBg.setColor(ColorUtils.setAlphaComponent(tint, 38));
        circle.setBackground(circleBg);

        ImageView iv = new ImageView(context);
        iv.setImageResource(iconRes);
        iv.setImageTintList(ColorStateList.valueOf(tint));
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(dp(context, 22), dp(context, 22));
        ivLp.gravity = Gravity.CENTER;
        circle.addView(iv, ivLp);
        LinearLayout.LayoutParams circleLp = new LinearLayout.LayoutParams(dp(context, 48), dp(context, 48));
        circleLp.gravity = Gravity.CENTER_HORIZONTAL;
        circleLp.bottomMargin = dp(context, 8);
        tile.addView(circle, circleLp);

        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextColor(fg);
        tv.setTextSize(13);
        tv.setGravity(Gravity.CENTER);
        tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tile.addView(tv, tvLp);

        tile.setOnClickListener(onClick);
        return tile;
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
