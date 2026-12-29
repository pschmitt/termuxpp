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
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How the agent's steps between two messages look: a plain line that sums them up ("Ran 5 commands, edited 2 files"),
 * and a row per step with what it was for. The same icons and words as tmux-harness's web page (lib/work.ts, Work.svelte, WorkStep.svelte).
 */
final class ChatToolLook {
    private ChatToolLook() { }

    /** What a step is, for its picture and for the sum of several. */
    enum Sort {
        COMMAND(R.drawable.ui_ic_tool_terminal, "bash|shell|exec_command|run_command|local_shell"),
        EDIT(R.drawable.ui_ic_tool_pencil, "edit|multiedit|write|write_file|write_to_file|create_file|notebookedit"
            + "|apply_patch|replace_file_content"),
        READ(R.drawable.ui_ic_tool_wrench, "read|read_file|view_file|view|cat"),
        SEARCH(R.drawable.ui_ic_search, "grep|glob|grep_search|find_by_name|list|ls|list_dir|toolsearch|codebase_search"),
        WEB(R.drawable.ui_ic_tool_wrench, "webfetch|websearch|web_search|web_fetch|search_web|read_url_content"),
        AGENT(R.drawable.ui_ic_tool_wrench, "agent|task|spawn_agent"),
        OTHER(R.drawable.ui_ic_tool_wrench, ""),
        THINKING(R.drawable.ui_ic_tool_brain, "");

        @DrawableRes final int icon;
        @NonNull private final Pattern names;

        Sort(@DrawableRes int icon, @NonNull String names) {
            this.icon = icon;
            this.names = Pattern.compile(names);
        }
    }

    @NonNull
    static Sort sort(@NonNull ChatModels.Item item) {
        if (item.kind == ChatModels.Kind.THINKING) return Sort.THINKING;
        if (item.kind == ChatModels.Kind.DIFF) return Sort.EDIT;
        String name = toolName(item).toLowerCase(Locale.ROOT);
        for (Sort sort : Sort.values()) if (sort.names.matcher(name).matches()) return sort;
        return isCommandTool(name) ? Sort.COMMAND : Sort.OTHER;
    }

    @NonNull
    private static String toolName(@NonNull ChatModels.Item item) {
        String name = item.name != null && !item.name.isEmpty() ? item.name : "tool";
        return name.startsWith("default_api:") ? name.substring("default_api:".length()) : name;
    }

    /**
     * Whether a step's images are what it was about: the agent looked at them, made them or sent them. A command, a
     * search or a question only has them where its text names a file.
     */
    static boolean pictured(@NonNull ChatModels.Item item) {
        if (item.kind != ChatModels.Kind.TOOL_CALL || item.images.isEmpty()) return false;
        Sort sort = sort(item);
        return sort != Sort.COMMAND && sort != Sort.SEARCH && !"AskUserQuestion".equals(toolName(item));
    }

    /** Images that stand together below the steps. */
    static final class Pictures {
        /** What the agent wrote to files that it sent, else empty. */
        @NonNull final String caption;
        @NonNull final List<ChatModels.ImageRef> images = new ArrayList<>();

        Pictures(@NonNull String caption) {
            this.caption = caption;
        }
    }

    /** The images to show without opening a step, each once; those without a caption that follow each other in one row. */
    @NonNull
    static List<Pictures> pictures(@NonNull List<ChatModels.Item> items) {
        List<Pictures> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ChatModels.Item item : items) {
            if (!pictured(item)) continue;
            Pictures row = new Pictures("SendUserFile".equals(toolName(item)) && item.input != null
                ? cutText(CAPTION, item.input).trim() : "");
            for (ChatModels.ImageRef image : item.images) if (seen.add(image.url)) row.images.add(image);
            Pictures last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (row.caption.isEmpty() && last != null && last.caption.isEmpty()) last.images.addAll(row.images);
            else if (!row.caption.isEmpty() || !row.images.isEmpty()) out.add(row);
        }
        return out;
    }

    /** What a step did, in the agent's own words where it gave some; below it the command, folder or tool. */
    static final class Step {
        @NonNull final String title;
        /** The title is the command itself. */
        final boolean code;
        @NonNull final String detail;

        Step(@NonNull String title, boolean code, @NonNull String detail) {
            this.title = title;
            this.code = code;
            this.detail = detail;
        }
    }

    private static final Pattern MCP = Pattern.compile("^mcp__(?:plugin_[^_]+_|claude_ai_)?(.+?)__(.+)$");

    @NonNull
    static Step step(@NonNull ChatModels.Item item) {
        if (item.kind == ChatModels.Kind.THINKING) {
            String start = item.text.length() > 160 ? item.text.substring(0, 160) : item.text;
            return new Step("Thinking", false, oneLine(start));
        }
        if (item.kind == ChatModels.Kind.DIFF) {
            String path = item.name != null ? item.name : "file";
            return new Step("Edited " + base(path), false, folder(path));
        }
        String name = toolName(item);
        String said = oneLine(brief(name, item.summary != null ? item.summary : ""));
        Sort sort = sort(item);
        if (sort == Sort.COMMAND) {
            String run = firstLine(givenCommand(item));
            // Without a description the daemon's summary is the start of the command
            if (said.isEmpty() || (!run.isEmpty() && oneLine(run).startsWith(said.replaceFirst("(\u2026|\\.\\.\\.)$", "")))) {
                String title = !run.isEmpty() ? run : said;
                return title.isEmpty() ? new Step("Ran a command", false, "") : new Step(title, true, "");
            }
            return new Step(upper(said), false, run);
        }
        if (!said.isEmpty() && said.indexOf(' ') < 0 && (sort == Sort.READ || sort == Sort.EDIT)) {
            return new Step((sort == Sort.READ ? "Read " : "Wrote ") + base(said), false, folder(said));
        }
        Matcher mcp = MCP.matcher(name);
        if (mcp.matches()) {
            String server = server(mcp);
            String tool = mcp.group(2).replaceAll("_+", " ");
            return said.isEmpty() ? new Step(upper(tool), false, server) : new Step(upper(said), false, server + ": " + tool);
        }
        return said.isEmpty() ? new Step(name, false, "") : new Step(upper(said), false, name);
    }

    @NonNull
    private static String server(@NonNull Matcher mcp) {
        return upper(mcp.group(1).replaceAll("[_-]+", " "));
    }

    @NonNull
    private static String upper(@NonNull String text) {
        return text.isEmpty() ? text : text.substring(0, 1).toUpperCase(Locale.ROOT) + text.substring(1);
    }

    @NonNull
    private static String base(@NonNull String path) {
        String p = path.replaceFirst("/+$", "");
        String name = p.substring(p.lastIndexOf('/') + 1);
        return name.isEmpty() ? path : name;
    }

    @NonNull
    private static String folder(@NonNull String path) {
        String p = path.replaceFirst("/+$", "");
        int slash = p.lastIndexOf('/');
        return slash <= 0 ? "" : p.substring(0, slash).replaceFirst("^/(home|Users)/[^/]+(?=/|$)", "~");
    }

    @NonNull
    private static String firstLine(@NonNull String text) {
        for (String line : text.split("\n")) if (!line.trim().isEmpty()) return line.trim();
        return "";
    }

    private static final Pattern CUT_COMMAND = textOf("command|cmd|CommandLine");
    private static final Pattern CAPTION = textOf("caption");

    @NonNull
    private static Pattern textOf(@NonNull String keys) {
        return Pattern.compile("\"(?:" + keys + ")\":\\s*(\"(?:[^\"\\\\]|\\\\.)*)");
    }

    /** A text of a tool's JSON input, also when that was cut short; empty when it is not there. */
    @NonNull
    private static String cutText(@NonNull Pattern key, @NonNull String input) {
        Matcher cut = key.matcher(input);
        if (!cut.find()) return "";
        try {
            return new JSONArray("[" + cut.group(1) + "\"]").getString(0);
        } catch (JSONException e) {
            return "";
        }
    }

    /** The command of a step, also when its input came cut short. */
    @NonNull
    private static String givenCommand(@NonNull ChatModels.Item item) {
        if (item.input == null || item.input.isEmpty()) return "";
        String whole = command("shell", item.input).text;
        if (!whole.equals(item.input)) return whole;
        return cutText(CUT_COMMAND, item.input);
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
                    // (The description is the title of the step)
                    if (other.equals(key) || other.equals("description") || json.isNull(other)) continue;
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

    /** What the agent did between two messages, as one line. */
    static final class Summary {
        /** "Ran 5 commands, edited 2 files" */
        @NonNull final String text;
        /** The sort most of the steps are of. */
        @NonNull final Sort sort;
        final int failed;
        final int added;
        final int removed;

        Summary(@NonNull String text, @NonNull Sort sort, int failed, int added, int removed) {
            this.text = text;
            this.sort = sort;
            this.failed = failed;
            this.added = added;
            this.removed = removed;
        }
    }

    private static boolean failed(@NonNull ChatModels.Item item) {
        return item.kind != ChatModels.Kind.THINKING && "error".equals(item.status);
    }

    @NonNull
    static Summary summary(@NonNull List<ChatModels.Item> items) {
        Map<Sort, List<ChatModels.Item>> groups = new LinkedHashMap<>();
        int failed = 0;
        int added = 0;
        int removed = 0;
        for (ChatModels.Item item : items) {
            if (failed(item)) failed++;
            else {
                added += item.added;
                removed += item.removed;
            }
            Sort sort = sort(item);
            if (!groups.containsKey(sort)) groups.put(sort, new ArrayList<>());
            groups.get(sort).add(item);
        }
        // Thoughts are only worth a word when there is nothing else
        if (groups.size() > 1) groups.remove(Sort.THINKING);
        Sort most = null;
        List<String> parts = new ArrayList<>();
        for (Map.Entry<Sort, List<ChatModels.Item>> group : groups.entrySet()) {
            if (most == null || group.getValue().size() > groups.get(most).size()) most = group.getKey();
            parts.add(phrase(group.getKey(), group.getValue()));
        }
        String text = upper(TextUtils.join(", ", parts));
        List<ChatModels.Item> steps = most != null ? groups.get(most) : items;
        if (groups.size() == 1 && steps.size() == 1 && steps.get(0).kind == ChatModels.Kind.TOOL_CALL) {
            // A single step is told as what it was for
            Step only = step(steps.get(0));
            if (!only.code) text = only.title;
        }
        return new Summary(text, most != null ? most : Sort.THINKING, failed, added, removed);
    }

    @NonNull
    private static String some(int n, @NonNull String one, @NonNull String many) {
        return n == 1 ? one : many.replace("#", String.valueOf(n));
    }

    @NonNull
    private static String phrase(@NonNull Sort sort, @NonNull List<ChatModels.Item> items) {
        int n = items.size();
        Set<String> things = new LinkedHashSet<>();
        for (ChatModels.Item item : items) {
            Matcher mcp = MCP.matcher(toolName(item));
            things.add(sort != Sort.OTHER ? (item.kind == ChatModels.Kind.DIFF ? item.name
                : brief(toolName(item), item.summary != null ? item.summary : ""))
                : mcp.matches() ? server(mcp) : toolName(item));
        }
        switch (sort) {
            case COMMAND: return some(n, "ran a command", "ran # commands");
            case EDIT: return some(things.size(), "edited a file", "edited # files");
            case READ: return some(things.size(), "read a file", "read # files");
            case SEARCH: return some(n, "searched once", "searched # times");
            case WEB: return "looked on the web";
            case AGENT: return some(n, "started an agent", "started # agents");
            case THINKING: return "thought";
            default: return things.size() > 2 ? "used " + n + " tools" : "used " + TextUtils.join(" and ", things);
        }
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
    }

    /** The line over the steps between two messages, without a frame. It takes taps as high as a finger. */
    @NonNull
    static View over(@NonNull Style s, @NonNull List<ChatModels.Item> items, boolean open, @NonNull Runnable toggle) {
        Summary sum = summary(items);
        ChatModels.Item now = running(items);
        Step step = now != null ? step(now) : null;
        LinearLayout row = plain(s);
        row.addView(icon(s, now != null ? sort(now).icon : sum.sort.icon, now != null ? s.working : s.quiet, 1.25f));
        String text = step != null ? step.title : sum.text;
        row.addView(shrinking(s, text, now != null ? s.working : s.quiet, step != null && step.code), giving(s));
        StringBuilder spoken = new StringBuilder(now != null ? "Running: " + text : text);
        if (sum.failed > 0) {
            row.addView(mark(s, "(" + sum.failed + " failed)", s.failed), gap(s, 6));
            spoken.append(", ").append(sum.failed).append(" failed");
        }
        addLines(s, row, sum.added, sum.removed, spoken);
        row.addView(chevron(s, open), gap(s, 4));
        return framed(s, row, spoken.toString(), open, toggle);
    }

    /** A step: what it was for, and below it the command, folder or tool. {@code alone}: a line like {@link #over}. */
    @NonNull
    static View row(@NonNull Style s, @NonNull ChatModels.Item item, boolean open, boolean alone, @NonNull Runnable toggle) {
        Step step = step(item);
        boolean running = item.kind != ChatModels.Kind.THINKING && "running".equals(item.status);
        int tint = running ? s.working : failed(item) ? s.failed : s.quiet;
        LinearLayout row = plain(s);
        if (!alone) row.setPadding(s.dp(6), s.dp(4), s.dp(6), s.dp(4));
        row.addView(icon(s, sort(item).icon, tint, 1.25f));
        StringBuilder spoken = new StringBuilder(step.title);
        if (!step.detail.isEmpty()) spoken.append(", ").append(step.detail);
        if (alone) {
            row.addView(shrinking(s, step.title, running ? s.working : s.quiet, step.code), giving(s));
        } else {
            LinearLayout words = new LinearLayout(s.context);
            words.setOrientation(LinearLayout.VERTICAL);
            words.addView(shrinking(s, step.title, running ? s.working : s.text, step.code));
            if (!step.detail.isEmpty() && !open) {
                TextView detail = line(s, s.quiet);
                detail.setTextSize(s.sp * 0.87f);
                if (sort(item) == Sort.COMMAND) detail.setTypeface(Typeface.MONOSPACE);
                detail.setText(step.detail);
                words.addView(detail);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            lp.setMarginStart(s.dp(10));
            row.addView(words, lp);
        }
        addLines(s, row, item.added, item.removed, spoken);
        if (running) spoken.append(", running");
        if (failed(item)) {
            row.addView(mark(s, "failed", s.failed), gap(s, 6));
            spoken.append(", failed");
        }
        if (alone) {
            row.addView(chevron(s, open), gap(s, 4));
            return framed(s, row, spoken.toString(), open, toggle);
        }
        row.setMinimumHeight(s.dp(42));
        row.setBackground(ripple(s));
        button(row, spoken.toString(), open, toggle);
        return row;
    }

    @NonNull
    private static LinearLayout plain(@NonNull Style s) {
        LinearLayout row = new LinearLayout(s.context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    @NonNull
    private static RippleDrawable ripple(@NonNull Style s) {
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(s.dp(10));
        mask.setColor(0xFFFFFFFF);
        return new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(s.quiet, 50)), null, mask);
    }

    /** The line is as wide as its words, so that only its text gives way; the frame around it takes the taps. */
    @NonNull
    private static View framed(@NonNull Style s, @NonNull LinearLayout line, @NonNull String spoken, boolean open,
                               @NonNull Runnable toggle) {
        FrameLayout frame = new FrameLayout(s.context);
        frame.setMinimumHeight(s.dp(42));
        frame.setBackground(ripple(s));
        frame.addView(line, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL | Gravity.START));
        button(frame, spoken, open, toggle);
        return frame;
    }

    @NonNull
    private static LinearLayout.LayoutParams giving(@NonNull Style s) {
        LinearLayout.LayoutParams lp = gap(s, 9);
        lp.weight = 1;
        return lp;
    }

    private static void addLines(@NonNull Style s, @NonNull LinearLayout row, int added, int removed, @NonNull StringBuilder spoken) {
        if (added > 0) {
            row.addView(mark(s, "+" + added, s.added), gap(s, 6));
            spoken.append(", ").append(added).append(" lines added");
        }
        if (removed > 0) {
            row.addView(mark(s, "\u2212" + removed, s.failed), gap(s, 6));
            spoken.append(", ").append(removed).append(" removed");
        }
    }

    @NonNull
    private static TextView mark(@NonNull Style s, @NonNull String text, int color) {
        TextView tv = line(s, color);
        tv.setText(text);
        return tv;
    }

    @NonNull
    private static TextView shrinking(@NonNull Style s, @NonNull String text, int color, boolean code) {
        TextView tv = line(s, color);
        if (code) {
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setTextSize(s.sp * 0.93f);
        }
        tv.setText(text);
        return tv;
    }

    @NonNull
    private static ImageView chevron(@NonNull Style s, boolean open) {
        ImageView chevron = icon(s, R.drawable.ui_ic_tool_chevron, s.quiet, 1.1f);
        chevron.setRotation(open ? 90 : 0);
        return chevron;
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
