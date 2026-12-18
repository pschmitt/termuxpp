package com.termux.app.chat;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDialog;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.termux.R;

import java.util.List;

/** Small bottom sheet to switch the model of the shown conversation: the host's models plus a free-text entry. */
final class ChatModelSheet {
    interface Listener {
        void onPick(@NonNull String model);
    }

    private ChatModelSheet() { }

    static void show(@NonNull Context context, @Nullable String current,
                     @NonNull List<ChatModels.ModelOption> models, int accent, @NonNull Listener listener) {
        AppCompatDialog dialog = new AppCompatDialog(context);
        dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE);
        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        int shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);

        LinearLayout sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        float r = dp(context, 22);
        bg.setCornerRadii(new float[] {r, r, r, r, 0f, 0f, 0f, 0f});
        bg.setColor(surface);
        bg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 28));
        sheet.setBackground(bg);
        sheet.setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 22));

        View handle = new View(context);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(dp(context, 2));
        handleBg.setColor(ColorUtils.setAlphaComponent(muted, 95));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(context, 36), dp(context, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(context, 14);
        sheet.addView(handle, handleLp);

        TextView title = new TextView(context);
        title.setText("Model");
        title.setTextColor(fg);
        title.setTextSize(16);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        sheet.addView(title);
        TextView sub = new TextView(context);
        sub.setText(current != null ? "Now: " + current : "Takes effect with the agent's next answer.");
        sub.setTextColor(muted);
        sub.setTextSize(12);
        sub.setPadding(0, 0, 0, dp(context, 10));
        sheet.addView(sub);

        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        for (ChatModels.ModelOption m : models) {
            boolean active = ChatActivityFormat.isCurrent(current, m);
            TextView row = new TextView(context);
            row.setText(m.label.equals(m.id) ? m.label : m.label + "  ·  " + m.id);
            row.setTextColor(active ? accent : fg);
            row.setTextSize(14);
            row.setTypeface(Typeface.SANS_SERIF, active ? Typeface.BOLD : Typeface.NORMAL);
            row.setSingleLine();
            row.setPadding(dp(context, 12), dp(context, 11), dp(context, 12), dp(context, 11));
            GradientDrawable rowBg = new GradientDrawable();
            rowBg.setCornerRadius(dp(context, 12));
            rowBg.setColor(ColorUtils.setAlphaComponent(active ? accent : shelf, active ? 34 : 200));
            row.setBackground(rowBg);
            row.setOnClickListener(v -> {
                dialog.dismiss();
                listener.onPick(m.id);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(context, 6);
            list.addView(row, lp);
        }
        if (!models.isEmpty()) {
            ScrollView scroll = new ScrollView(context);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.addView(list);
            sheet.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        // Free text: any name the agent accepts.
        LinearLayout entry = new LinearLayout(context);
        entry.setGravity(Gravity.CENTER_VERTICAL);
        EditText input = new EditText(context);
        input.setHint("Other model name");
        input.setHintTextColor(muted);
        input.setTextColor(fg);
        input.setTextSize(14);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setCornerRadius(dp(context, 12));
        inputBg.setColor(ColorUtils.setAlphaComponent(shelf, 200));
        input.setBackground(inputBg);
        entry.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView set = new TextView(context);
        set.setText("Switch");
        set.setTextColor(ColorUtils.calculateLuminance(accent) > 0.5 ? Color.BLACK : Color.WHITE);
        set.setTextSize(13.5f);
        set.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        set.setPadding(dp(context, 14), dp(context, 9), dp(context, 14), dp(context, 9));
        GradientDrawable setBg = new GradientDrawable();
        setBg.setCornerRadius(dp(context, 12));
        setBg.setColor(accent);
        set.setBackground(setBg);
        Runnable submit = () -> {
            String text = input.getText().toString().trim();
            if (text.isEmpty()) return;
            dialog.dismiss();
            listener.onPick(text);
        };
        set.setOnClickListener(v -> submit.run());
        input.setOnEditorActionListener((v, actionId, event) -> {
            submit.run();
            return true;
        });
        LinearLayout.LayoutParams setLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        setLp.setMarginStart(dp(context, 8));
        entry.addView(set, setLp);
        LinearLayout.LayoutParams entryLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        entryLp.topMargin = dp(context, 6);
        sheet.addView(entry, entryLp);

        dialog.setContentView(sheet);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.dimAmount = 0.5f;
            window.setAttributes(lp);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        dialog.show();
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
