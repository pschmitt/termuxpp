package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDialog;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.google.android.material.color.MaterialColors;
import com.termux.R;
import com.termux.app.terminal.TmuxProgramIcon;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Bottom sheet for starting a brand-new coding agent session (Claude, Codex, Agy, or OpenCode)
 * in a chosen working directory on the remote/local host.
 */
final class ChatNewSessionSheet {
    interface Listener {
        void onCreate(@NonNull String agent, @NonNull String cwd);
    }

    private static final String[][] AGENTS = new String[][] {
        {"claude", "Claude"},
        {"codex", "Codex"},
        {"agy", "Agy"},
        {"opencode", "OpenCode"}
    };

    private ChatNewSessionSheet() { }

    static void show(@NonNull Context context,
                     @NonNull View themeAnchor,
                     @Nullable String defaultAgent,
                     @Nullable String defaultCwd,
                     @NonNull List<ChatModels.Session> existingSessions,
                     @Nullable Integer customAccent,
                     @NonNull Listener listener) {
        AppCompatDialog dialog = new AppCompatDialog(context);
        dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE);

        int surface = ContextCompat.getColor(context, R.color.ui_surface);
        int shelf = ContextCompat.getColor(context, R.color.ui_session_shelf);
        int fg = ContextCompat.getColor(context, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(context, R.color.ui_on_surface_variant);
        int accent = customAccent != null
            ? customAccent
            : MaterialColors.getColor(themeAnchor, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary);
        int onAccent = ColorUtils.calculateLuminance(accent) < 0.45 ? Color.WHITE : 0xFF141218;

        final String[] selectedAgent = {
            defaultAgent != null && !defaultAgent.isEmpty() ? defaultAgent : "claude"
        };

        LinearLayout sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sheetBg = new GradientDrawable();
        float r = dp(context, 22);
        sheetBg.setCornerRadii(new float[] {r, r, r, r, 0f, 0f, 0f, 0f});
        sheetBg.setColor(surface);
        sheetBg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 28));
        sheet.setBackground(sheetBg);
        sheet.setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 20));

        // Drag handle
        View handle = new View(context);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(dp(context, 2));
        handleBg.setColor(ColorUtils.setAlphaComponent(muted, 95));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(context, 36), dp(context, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(context, 12);
        sheet.addView(handle, handleLp);

        TextView title = new TextView(context);
        title.setText("New conversation");
        title.setTextColor(fg);
        title.setTextSize(16);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.bottomMargin = dp(context, 14);
        sheet.addView(title, titleLp);

        // Agent picker row (4 equal tiles)
        LinearLayout agentRow = new LinearLayout(context);
        agentRow.setOrientation(LinearLayout.HORIZONTAL);
        agentRow.setBaselineAligned(false);
        List<LinearLayout> tiles = new ArrayList<>();
        Runnable refreshTiles = () -> {
            for (int i = 0; i < tiles.size(); i++) {
                boolean active = AGENTS[i][0].equals(selectedAgent[0]);
                GradientDrawable tileBg = new GradientDrawable();
                tileBg.setCornerRadius(dp(context, 14));
                if (active) {
                    tileBg.setColor(ColorUtils.setAlphaComponent(accent, 34));
                    tileBg.setStroke(dp(context, 1), accent);
                } else {
                    tileBg.setColor(ColorUtils.setAlphaComponent(shelf, 200));
                    tileBg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 28));
                }
                tiles.get(i).setBackground(tileBg);
            }
        };

        for (int i = 0; i < AGENTS.length; i++) {
            final String agentKey = AGENTS[i][0];
            String agentLabel = AGENTS[i][1];
            LinearLayout tile = new LinearLayout(context);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setGravity(Gravity.CENTER);
            tile.setPadding(dp(context, 6), dp(context, 12), dp(context, 6), dp(context, 10));

            TmuxProgramIcon iconInfo = TmuxProgramIcon.forCommand(agentKey);
            ImageView iv = new ImageView(context);
            iv.setImageResource(iconInfo.drawable);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int tint = iconInfo.color != TmuxProgramIcon.TEXT_COLOR ? iconInfo.color : fg;
            iv.setImageTintList(ColorStateList.valueOf(tint));
            LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(context, 22), dp(context, 22));
            ivLp.bottomMargin = dp(context, 6);
            tile.addView(iv, ivLp);

            TextView tv = new TextView(context);
            tv.setText(agentLabel);
            tv.setTextColor(fg);
            tv.setTextSize(12);
            tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setGravity(Gravity.CENTER);
            tile.addView(tv);

            tile.setOnClickListener(v -> {
                selectedAgent[0] = agentKey;
                refreshTiles.run();
            });
            tiles.add(tile);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i < AGENTS.length - 1) lp.setMarginEnd(dp(context, 8));
            agentRow.addView(tile, lp);
        }
        refreshTiles.run();
        LinearLayout.LayoutParams agentRowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        agentRowLp.bottomMargin = dp(context, 14);
        sheet.addView(agentRow, agentRowLp);

        // Working directory input
        TextView dirLabel = new TextView(context);
        dirLabel.setText("Working directory");
        dirLabel.setTextColor(muted);
        dirLabel.setTextSize(12);
        dirLabel.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        LinearLayout.LayoutParams dirLabelLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dirLabelLp.bottomMargin = dp(context, 6);
        sheet.addView(dirLabel, dirLabelLp);

        EditText cwdInput = new EditText(context);
        cwdInput.setText(defaultCwd != null && !defaultCwd.isEmpty() ? defaultCwd : "~");
        cwdInput.setHint("~/path/to/project");
        cwdInput.setHintTextColor(muted);
        cwdInput.setTextColor(fg);
        cwdInput.setTextSize(14);
        cwdInput.setSingleLine(true);
        cwdInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        cwdInput.setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10));
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setCornerRadius(dp(context, 12));
        inputBg.setColor(shelf);
        inputBg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 42));
        cwdInput.setBackground(inputBg);
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inputLp.bottomMargin = dp(context, 10);
        sheet.addView(cwdInput, inputLp);

        // Quick directory chips from existing sessions
        Set<String> dirs = new LinkedHashSet<>();
        for (ChatModels.Session s : existingSessions) {
            if (!s.cwd.isEmpty()) dirs.add(s.cwd);
        }
        dirs.add("~");
        if (!dirs.isEmpty()) {
            HorizontalScrollView chipScroll = new HorizontalScrollView(context);
            chipScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout chipRow = new LinearLayout(context);
            chipRow.setOrientation(LinearLayout.HORIZONTAL);
            for (String dir : dirs) {
                TextView chip = new TextView(context);
                chip.setText(shortDirName(dir));
                chip.setTextColor(muted);
                chip.setTextSize(12);
                chip.setPadding(dp(context, 10), dp(context, 5), dp(context, 10), dp(context, 5));
                GradientDrawable chipBg = new GradientDrawable();
                chipBg.setCornerRadius(dp(context, 12));
                chipBg.setColor(shelf);
                chipBg.setStroke(dp(context, 1), ColorUtils.setAlphaComponent(muted, 32));
                chip.setBackground(chipBg);
                chip.setOnClickListener(v -> {
                    cwdInput.setText(dir);
                    cwdInput.setSelection(dir.length());
                });
                LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                chipLp.setMarginEnd(dp(context, 6));
                chipRow.addView(chip, chipLp);
            }
            chipScroll.addView(chipRow);
            LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            scrollLp.bottomMargin = dp(context, 16);
            sheet.addView(chipScroll, scrollLp);
        }

        // Start button
        TextView startBtn = new TextView(context);
        startBtn.setText("Start conversation");
        startBtn.setTextColor(onAccent);
        startBtn.setTextSize(14.5f);
        startBtn.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        startBtn.setGravity(Gravity.CENTER);
        startBtn.setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12));
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setCornerRadius(dp(context, 14));
        btnBg.setColor(accent);
        startBtn.setBackground(btnBg);
        startBtn.setOnClickListener(v -> {
            String dir = cwdInput.getText().toString().trim();
            dialog.dismiss();
            listener.onCreate(selectedAgent[0], dir.isEmpty() ? "~" : dir);
        });
        sheet.addView(startBtn, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog.setContentView(sheet);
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
    }

    private static String shortDirName(@NonNull String path) {
        if ("~".equals(path) || "/".equals(path)) return path;
        String trimmed = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        int slash = trimmed.lastIndexOf('/');
        return slash >= 0 && slash + 1 < trimmed.length() ? trimmed.substring(slash + 1) : trimmed;
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
