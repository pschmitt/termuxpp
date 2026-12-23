package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;

import com.termux.R;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * How the agent's steps between two messages look: a pill that sums them up ("3 tool calls, 2 edits"), and a row
 * per step with its icon. The same icons and words as tmux-harness's web page (Work.svelte, WorkStep.svelte).
 */
final class ChatToolLook {
    private ChatToolLook() { }

    /** A step's row in words: its bold name, and what follows it. */
    static final class Step {
        @DrawableRes final int icon;
        @NonNull final String name;
        @NonNull final String detail;

        Step(@DrawableRes int icon, @NonNull String name, @NonNull String detail) {
            this.icon = icon;
            this.name = name;
            this.detail = detail;
        }
    }

    @NonNull
    static Step step(@NonNull ChatModels.Item item) {
        if (item.kind == ChatModels.Kind.THINKING) {
            String start = item.text.length() > 160 ? item.text.substring(0, 160) : item.text;
            return new Step(R.drawable.ui_ic_tool_brain, "Thinking", oneLine(start));
        }
        if (item.kind == ChatModels.Kind.DIFF) {
            return new Step(R.drawable.ui_ic_tool_pencil, "Edit", item.name != null ? item.name : "file");
        }
        String name = item.name != null && !item.name.isEmpty() ? item.name : "tool";
        return new Step(isCommandTool(name) ? R.drawable.ui_ic_tool_terminal : R.drawable.ui_ic_tool_wrench,
            ChatAdapter.shortToolName(name), oneLine(brief(name, item.summary != null ? item.summary : "")));
    }

    static boolean isCommandTool(@Nullable String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.equals("bash") || lower.equals("shell") || lower.endsWith("run_command") || lower.contains("exec");
    }

    @NonNull
    private static String oneLine(@NonNull String text) {
        return text.replaceAll("\\s+", " ").trim();
    }

    @NonNull
    private static String bare(@NonNull String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    /** A tool call's summary without the tool's name, which stands before it anyway. */
    @NonNull
    static String brief(@NonNull String name, @NonNull String summary) {
        int colon = summary.indexOf(": ");
        if (colon > 0) {
            String prefix = summary.substring(0, colon);
            // The daemon shortens long names: "search/web/query" is "mcp__..._search__web__query"
            if (prefix.indexOf(' ') < 0 && prefix.indexOf(':') < 0 && !bare(prefix).isEmpty()
                && bare(name).endsWith(bare(prefix))) return summary.substring(colon + 2);
        }
        return bare(name).endsWith(bare(summary)) ? "" : summary;
    }

    /** What a shell tool was given: the command, and its other arguments one per line. */
    static final class Command {
        @NonNull final String text;
        @NonNull final String rest;

        Command(@NonNull String text, @NonNull String rest) {
            this.text = text;
            this.rest = rest;
        }
    }

    /** An open step is bound again whenever it scrolls in: its JSON is read once. */
    private static final LruCache<String, Command> COMMANDS = new LruCache<>(24);

    /** The input of a shell tool as the command it is, not as its JSON; any other input as it came. */
    @NonNull
    static Command command(@Nullable String name, @NonNull String input) {
        if (!isCommandTool(name)) return new Command(input, "");
        Command known = COMMANDS.get(input);
        if (known == null) COMMANDS.put(input, known = parse(input));
        return known;
    }

    @NonNull
    private static Command parse(@NonNull String input) {
        try {
            JSONObject json = new JSONObject(input);
            for (String key : new String[] {"command", "cmd", "CommandLine"}) {
                Object found = json.opt(key);
                String text = found instanceof String ? (String) found
                    : found instanceof JSONArray ? joined((JSONArray) found) : null;
                if (text == null) continue;
                StringBuilder rest = new StringBuilder();
                for (Iterator<String> it = json.keys(); it.hasNext(); ) {
                    String other = it.next();
                    if (other.equals(key) || json.isNull(other)) continue;
                    if (rest.length() > 0) rest.append('\n');
                    rest.append(other).append(": ").append(json.get(other));
                }
                return new Command(text, rest.toString());
            }
        } catch (JSONException e) {
            // Cut short, or no JSON at all
        }
        return new Command(input, "");
    }

    /** Codex gives the argument list, often of a shell around the command. */
    @NonNull
    private static String joined(@NonNull JSONArray args) {
        List<String> words = new ArrayList<>();
        for (int i = 0; i < args.length(); i++) words.add(args.optString(i));
        boolean shell = words.size() > 2 && words.get(0).endsWith("sh") && words.get(1).matches("-l?c");
        return TextUtils.join(" ", shell ? words.subList(2, words.size()) : words);
    }

    /** "3 tool calls, 2 edits, 1 failed" */
    @NonNull
    static String summary(@NonNull List<ChatModels.Item> items) {
        int calls = 0;
        int edits = 0;
        int failed = 0;
        for (ChatModels.Item item : items) {
            if (item.kind == ChatModels.Kind.TOOL_CALL) calls++;
            else if (item.kind == ChatModels.Kind.DIFF) edits++;
            if (item.kind != ChatModels.Kind.THINKING && "error".equals(item.status)) failed++;
        }
        List<String> parts = new ArrayList<>();
        if (calls > 0) parts.add(calls + (calls == 1 ? " tool call" : " tool calls"));
        if (edits > 0) parts.add(edits + (edits == 1 ? " edit" : " edits"));
        if (failed > 0) parts.add(failed + " failed");
        return parts.isEmpty() ? "Thinking" : TextUtils.join(", ", parts);
    }

    /** The newest step that still runs, or null. */
    @Nullable
    static ChatModels.Item running(@NonNull List<ChatModels.Item> items) {
        for (int i = items.size() - 1; i >= 0; i--) {
            ChatModels.Item item = items.get(i);
            if (item.kind != ChatModels.Kind.THINKING && "running".equals(item.status)) return item;
        }
        return null;
    }

    /** The colours and sizes of one bind. */
    static final class Style {
        @NonNull final Context context;
        final int text;
        final int quiet;
        final int edge;
        final int raised;
        final int working;
        final int failed;
        final int added;
        final float sp;
        @Nullable final Typeface face;

        Style(@NonNull Context context, int fg, int muted, int shelf, float fontSizeSp, @Nullable Typeface face) {
            this.context = context;
            boolean light = ColorUtils.calculateLuminance(ContextCompat.getColor(context, R.color.ui_surface)) > 0.5;
            text = fg;
            quiet = muted;
            edge = ColorUtils.setAlphaComponent(muted, light ? 60 : 56);
            raised = ColorUtils.setAlphaComponent(shelf, 150);
            working = light ? 0xFF7A5200 : 0xFFEBCB8B;
            failed = light ? 0xFFB3202C : ChatNoticeCard.ERROR_COLOR;
            added = light ? 0xFF3B6B22 : 0xFFA3BE8C;
            sp = Math.max(12f, fontSizeSp * 0.84f);
            this.face = face;
        }

        int dp(float v) {
            return Math.round(v * context.getResources().getDisplayMetrics().density);
        }

        /** Icons grow with the text. */
        int icon(float times) {
            return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp * times,
                context.getResources().getDisplayMetrics()));
        }

        int tint(@Nullable String status) {
            return "error".equals(status) ? failed : "running".equals(status) ? working : quiet;
        }
    }

    /** The pill over the steps between two messages. The row around it takes the taps: it is as high as a finger. */
    @NonNull
    static View pill(@NonNull Style s, @NonNull List<ChatModels.Item> items, boolean open, @NonNull Runnable toggle) {
        String summary = summary(items);
        ChatModels.Item now = running(items);
        LinearLayout pill = new LinearLayout(s.context);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(s.dp(8), s.dp(4), s.dp(13), s.dp(4));
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(s.dp(100));
        shape.setColor(s.raised);
        shape.setStroke(s.dp(1), s.edge);
        pill.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(s.quiet, 50)), shape, null));
        pill.setDuplicateParentStateEnabled(true);
        ImageView chevron = icon(s, R.drawable.ui_ic_tool_chevron, s.quiet, 1.2f);
        chevron.setRotation(open ? 90 : 0);
        pill.addView(chevron);

        TextView label = line(s, s.quiet);
        int failedAt = summary.lastIndexOf(", ") + 2;
        if (summary.endsWith(" failed")) {
            android.text.SpannableString styled = new android.text.SpannableString(summary);
            styled.setSpan(new android.text.style.ForegroundColorSpan(s.failed), failedAt, summary.length(), 0);
            styled.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), failedAt, summary.length(), 0);
            label.setText(styled);
        } else {
            label.setText(summary);
        }
        pill.addView(label, gap(s, 6));
        String what = "";
        if (now != null) {
            Step step = step(now);
            what = step.detail.isEmpty() ? step.name : step.detail;
            TextView running = line(s, s.working);
            running.setTypeface(Typeface.MONOSPACE);
            running.setTextSize(s.sp * 0.93f);
            running.setText(what);
            LinearLayout.LayoutParams lp = gap(s, 8);
            // Shrinks to what the summary leaves
            lp.weight = 1;
            pill.addView(running, lp);
        }
        FrameLayout row = new FrameLayout(s.context);
        row.setMinimumHeight(s.dp(42));
        row.addView(pill, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL | Gravity.START));
        button(row, now == null ? summary : summary + ", running " + what, open, toggle);
        return row;
    }

    /** A step: its icon, its name and what it is about. */
    @NonNull
    static View row(@NonNull Style s, @NonNull ChatModels.Item item, boolean open, @NonNull Runnable toggle) {
        Step step = step(item);
        boolean thinking = item.kind == ChatModels.Kind.THINKING;
        int tint = thinking ? s.quiet : s.tint(item.status);
        LinearLayout row = new LinearLayout(s.context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(s.dp(40));
        row.setPadding(s.dp(6), s.dp(4), s.dp(6), s.dp(4));
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(s.dp(10));
        mask.setColor(0xFFFFFFFF);
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(s.quiet, 50)), null, mask));
        row.addView(icon(s, step.icon, tint, 1.25f));
        TextView name = line(s, open && tint == s.quiet ? s.text : tint);
        name.setTypeface(s.face, Typeface.BOLD);
        name.setMaxWidth(s.dp(190));
        name.setText(step.name);
        row.addView(name, gap(s, 9));
        TextView detail = line(s, tint);
        if (!thinking) {
            detail.setTypeface(Typeface.MONOSPACE);
            detail.setTextSize(s.sp * 0.93f);
        }
        // The end of a path says more than its start
        if (item.kind == ChatModels.Kind.DIFF) detail.setEllipsize(TextUtils.TruncateAt.START);
        detail.setText(step.detail);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.setMarginStart(s.dp(8));
        row.addView(detail, lp);
        String spoken = step.detail.isEmpty() ? step.name : step.name + ", " + step.detail;
        if (!thinking && "running".equals(item.status)) spoken += ", running";
        if (!thinking && "error".equals(item.status)) spoken += ", failed";
        button(row, spoken, open, toggle);
        return row;
    }

    /** The well an open step's text lies in. */
    @NonNull
    static LinearLayout well(@NonNull Style s) {
        LinearLayout well = new LinearLayout(s.context);
        well.setOrientation(LinearLayout.VERTICAL);
        well.setPadding(s.dp(12), s.dp(9), s.dp(12), s.dp(9));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(s.dp(12));
        bg.setColor(s.raised);
        bg.setStroke(s.dp(1), s.edge);
        well.setBackground(bg);
        return well;
    }

    private static void button(@NonNull View view, @NonNull String text, boolean open, @NonNull Runnable toggle) {
        view.setOnClickListener(v -> toggle.run());
        view.setContentDescription(text);
        ViewCompat.setStateDescription(view, open ? "Open" : "Closed");
        ViewCompat.setAccessibilityDelegate(view, new AccessibilityDelegateCompat() {
            @Override
            public void onInitializeAccessibilityNodeInfo(@NonNull View host, @NonNull AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
            }
        });
    }

    @NonNull
    private static TextView line(@NonNull Style s, int color) {
        TextView tv = new TextView(s.context);
        tv.setTextColor(color);
        tv.setTextSize(s.sp);
        tv.setTypeface(s.face);
        tv.setSingleLine();
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return tv;
    }

    @NonNull
    private static ImageView icon(@NonNull Style s, @DrawableRes int drawable, int color, float times) {
        ImageView iv = new ImageView(s.context);
        iv.setImageResource(drawable);
        iv.setImageTintList(ColorStateList.valueOf(color));
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int size = s.icon(times);
        iv.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        return iv;
    }

    @NonNull
    private static LinearLayout.LayoutParams gap(@NonNull Style s, int before) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(s.dp(before));
        return lp;
    }
}
