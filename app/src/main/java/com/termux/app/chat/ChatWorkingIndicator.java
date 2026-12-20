package com.termux.app.chat;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.TimeZone;

/**
 * The "agent is working" row at the end of a conversation in Chat View: three animated dots and a muted status
 * (the running tool, or "Thinking…") with the time since the turn started. {@link #compute} decides whether the
 * row shows and what it says; it is pure, so it is unit tested. {@link Row} draws it.
 */
final class ChatWorkingIndicator {
    private ChatWorkingIndicator() { }

    /** What the row shows. */
    static final class Model {
        /** "Thinking…" or, say, "Running Bash · cargo test". */
        @NonNull final String status;
        /** Unix milliseconds the turn started at, or 0 when no item says. */
        final long sinceMs;
        /** The command the running tool call runs ({@code cargo test --workspace}), or null. */
        @Nullable final String command;

        Model(@NonNull String status, long sinceMs) {
            this(status, sinceMs, null);
        }

        Model(@NonNull String status, long sinceMs, @Nullable String command) {
            this.status = status;
            this.sinceMs = sinceMs;
            this.command = command;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Model)) return false;
            Model other = (Model) o;
            return sinceMs == other.sinceMs && status.equals(other.status) && Objects.equals(command, other.command);
        }

        @Override
        public int hashCode() {
            return Objects.hash(status, sinceMs, command);
        }
    }

    /**
     * The row for a session in {@code state}, or null when there is none to show: only a working agent has one,
     * and not while its dialog is open (the approval bar covers that).
     */
    @Nullable
    static Model compute(@Nullable String state, boolean dialogOpen, @NonNull List<ChatModels.Item> items) {
        return compute(state, dialogOpen, items, 0, 0);
    }

    /**
     * Like {@link #compute(String, boolean, List)}; the time the row counts from is {@code stateSinceMs} (the
     * daemon's, 0 if none) or else the later of the last prompt and {@code seenWorkingMs} (when the app saw the
     * state become working, 0 if unknown): never the time of an old prompt alone.
     */
    @Nullable
    static Model compute(@Nullable String state, boolean dialogOpen, @NonNull List<ChatModels.Item> items,
                         long stateSinceMs, long seenWorkingMs) {
        return compute(state, dialogOpen, items, stateSinceMs, seenWorkingMs, 0);
    }

    /** The row's text while the agent compacts the conversation. */
    static final String COMPACTING_STATUS = "Compacting conversation…";

    /**
     * Like {@link #compute(String, boolean, List, long, long)}; with {@code compactingSinceMs} set (the daemon
     * says the agent compacts, the app saw it begin then) the row reads {@link #COMPACTING_STATUS} and counts
     * from that time, whatever the state says: a compaction is work, also with no turn running.
     */
    @Nullable
    static Model compute(@Nullable String state, boolean dialogOpen, @NonNull List<ChatModels.Item> items,
                         long stateSinceMs, long seenWorkingMs, long compactingSinceMs) {
        if (compactingSinceMs > 0) return dialogOpen ? null : new Model(COMPACTING_STATUS, compactingSinceMs);
        if (!"working".equals(state) || dialogOpen) return null;
        long since = 0;
        String status = null;
        String command = null;
        // The turn is everything after the last prompt; a running tool call in it is what the agent is doing.
        for (int i = items.size() - 1; i >= 0; i--) {
            ChatModels.Item item = items.get(i);
            if (item.kind == ChatModels.Kind.USER || item.kind == ChatModels.Kind.SHELL) {
                since = parseTimestamp(item.timestamp);
                break;
            }
            if (status == null && item.kind == ChatModels.Kind.TOOL_CALL && "running".equals(item.status)) {
                status = runningLabel(item);
                command = commandOf(item);
            }
        }
        long from = ChatSessionResolver.workingSinceMs(stateSinceMs, since, seenWorkingMs);
        return new Model(status != null ? status : "Thinking…", from, command);
    }

    /** The shell command of a tool call (its input's {@code command}), on one line, or null. */
    @Nullable
    static String commandOf(@NonNull ChatModels.Item item) {
        if (item.input == null || item.input.isEmpty()) return null;
        try {
            String cmd = new org.json.JSONObject(item.input).optString("command", "");
            cmd = cmd.replaceAll("\\s+", " ").trim();
            return cmd.isEmpty() ? null : cmd;
        } catch (org.json.JSONException e) {
            return null;
        }
    }

    /** {@code Running Bash · cargo test}, from a tool call's name and summary ({@code Bash: cargo test}). */
    @NonNull
    static String runningLabel(@NonNull ChatModels.Item item) {
        String name = ChatAdapter.shortToolName(item.name != null ? item.name : "tool");
        String summary = item.summary != null ? ChatAdapter.cleanSummary(item.summary) : name;
        String detail = null;
        if (summary.startsWith(name + ":")) {
            detail = summary.substring(name.length() + 1).trim();
        } else if (!summary.equals(name)) {
            // The summary has its own wording, for example "Read file.txt"
            return "Running " + summary.replaceAll("\\s+", " ").trim();
        }
        return detail == null || detail.isEmpty() ? "Running " + name
            : "Running " + name + " · " + detail.replaceAll("\\s+", " ");
    }

    /** {@code 0:08}, {@code 1:05}, {@code 2:03:09}. */
    @NonNull
    static String elapsed(long ms) {
        long s = Math.max(0, ms) / 1000;
        if (s < 3600) return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
        return String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }

    /** Unix milliseconds of an ISO-8601 instant ({@code 2026-01-02T03:04:05.678Z}) or of epoch milliseconds; 0 if neither. */
    static long parseTimestamp(@Nullable String ts) {
        if (ts == null) return 0;
        String t = ts.trim();
        if (t.isEmpty()) return 0;
        if (t.matches("\\d{10,}")) {
            try {
                long v = Long.parseLong(t);
                return t.length() <= 11 ? v * 1000 : v;
            } catch (NumberFormatException e) {
                return 0;
            }
        }
        // Keep the milliseconds, drop finer fractions, and turn Z or +hh:mm into +hhmm for the SimpleDateFormat
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2})[T ](\\d{2}:\\d{2}:\\d{2})(?:\\.(\\d+))?(Z|[+-]\\d{2}:?\\d{2})?$").matcher(t);
        if (!m.matches()) return 0;
        String frac = m.group(3) == null ? "000" : (m.group(3) + "000").substring(0, 3);
        String zone = m.group(4) == null || m.group(4).equals("Z") ? "+0000" : m.group(4).replace(":", "");
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        f.setLenient(false);
        java.util.Date d = f.parse(m.group(1) + "T" + m.group(2) + "." + frac + zone, new ParsePosition(0));
        return d == null ? 0 : d.getTime();
    }

    /** The label of the button under the working row. */
    static final String BACKGROUND_LABEL = "Run in background";
    /** The action's word on the strip, next to the command it moves. */
    static final String BACKGROUND_ACTION = "Background";

    /**
     * The compact tonal pill under the working row that moves the foreground command to the background
     * ({@code ctrl+b}). {@code fontSizeSp} is the chat's font size: the label is a notch smaller, and the pill
     * keeps a 40dp touch target.
     */
    @NonNull
    /**
     * The control under the working row that moves the running command to the background: an outlined strip
     * (not a bubble) naming the command it acts on, {@code >_ cargo test --workspace}, and the action,
     * "Background", in the accent colour. The whole strip is the touch target.
     */
    static LinearLayout backgroundButton(@NonNull Context context, float fontSizeSp, @Nullable String command,
                                         @NonNull Runnable onClick) {
        return backgroundButton(context, fontSizeSp, command, null, onClick);
    }

    /**
     * {@code accent} is the Chat View's accent (the colour of the user's bubbles); without it the
     * theme's {@code termuxUiPrimary}. Not the app theme's {@code colorPrimary}: that one is dark
     * in the terminal's theme and made "Background" unreadable on the dark chat.
     */
    static LinearLayout backgroundButton(@NonNull Context context, float fontSizeSp, @Nullable String command,
                                         @Nullable Integer accentColor, @NonNull Runnable onClick) {
        float d = context.getResources().getDisplayMetrics().density;
        int muted = androidx.core.content.ContextCompat.getColor(context, com.termux.R.color.ui_on_surface_variant);
        int fg = androidx.core.content.ContextCompat.getColor(context, com.termux.R.color.ui_on_surface);
        int accent = accentColor != null
            ? accentColor
            : com.google.android.material.color.MaterialColors.getColor(context,
                dev.pschmitt.termux.shared.R.attr.termuxUiPrimary, muted);
        int ripple = androidx.core.content.ContextCompat.getColor(context, com.termux.R.color.ui_ripple);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setCornerRadius(12 * d);
        bg.setColor(android.graphics.Color.TRANSPARENT);
        bg.setStroke(Math.round(d), androidx.core.graphics.ColorUtils.setAlphaComponent(muted, 90));
        android.graphics.drawable.GradientDrawable mask = new android.graphics.drawable.GradientDrawable();
        mask.setCornerRadius(12 * d);
        mask.setColor(android.graphics.Color.BLACK);

        LinearLayout bar = new LinearLayout(context);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(Math.round(44 * d));
        bar.setPadding(Math.round(12 * d), 0, Math.round(6 * d), 0);
        bar.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(ripple), bg, mask));

        TextView prompt = new TextView(context);
        prompt.setText(">_");
        prompt.setTextColor(accent);
        prompt.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        prompt.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, fontSizeSp * 0.8f);
        bar.addView(prompt);

        TextView target = new TextView(context);
        target.setText(command != null ? command : "the running command");
        target.setTextColor(fg);
        target.setTypeface(command != null ? android.graphics.Typeface.MONOSPACE : android.graphics.Typeface.DEFAULT);
        target.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, fontSizeSp * 0.8f);
        target.setSingleLine(true);
        target.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        target.setPadding(Math.round(8 * d), 0, Math.round(8 * d), 0);
        bar.addView(target, new LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView action = new TextView(context);
        action.setText(BACKGROUND_ACTION);
        action.setTextColor(accent);
        action.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        action.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, fontSizeSp * 0.875f);
        action.setPadding(Math.round(8 * d), Math.round(6 * d), Math.round(8 * d), Math.round(6 * d));
        android.graphics.drawable.Drawable icon = androidx.core.content.ContextCompat.getDrawable(context,
            com.termux.R.drawable.ui_ic_arrow_down);
        if (icon != null) {
            icon = icon.mutate();
            icon.setTint(accent);
            int size = Math.round(fontSizeSp * d);
            icon.setBounds(0, 0, size, size);
            action.setCompoundDrawablesRelative(icon, null, null, null);
            action.setCompoundDrawablePadding(Math.round(4 * d));
        }
        bar.addView(action);

        bar.setContentDescription(BACKGROUND_LABEL + (command != null ? ": " + command : ""));
        bar.setClickable(true);
        bar.setFocusable(true);
        bar.setOnClickListener(v -> onClick.run());
        return bar;
    }

    static boolean animationsEnabled() {
        return Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled();
    }

    /** Opacity of dot {@code index} (0..2) at {@code phase} (0..1 of the cycle): a staggered, smooth pulse. */
    static float dotWave(int index, float phase) {
        float p = phase - index * 0.18f;
        p -= (float) Math.floor(p);
        // One pulse over the first 60% of the cycle, then rest
        if (p > 0.6f) return 0f;
        return 0.5f - 0.5f * (float) Math.cos(2 * Math.PI * (p / 0.6f));
    }

    /** Three dots that pulse one after the other; static when the system's animations are off. */
    static final class Dots extends View {
        private static final float CYCLE_MS = 1200f;
        private static final float STATIC_ALPHA = 0.6f;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float radius;
        private final float gap;
        private float phase = 0.3f;
        @Nullable private ValueAnimator animator;

        Dots(@NonNull Context context, int color) {
            super(context);
            float d = context.getResources().getDisplayMetrics().density;
            radius = 3f * d;
            gap = 6f * d;
            paint.setColor(color);
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(Math.round(6 * radius + 2 * gap), Math.round(2 * radius));
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            boolean animated = animator != null;
            float cy = getHeight() / 2f;
            for (int i = 0; i < 3; i++) {
                // Only the opacity pulses; the dots keep their 6dp size
                float alpha = animated ? 0.25f + 0.75f * dotWave(i, phase) : STATIC_ALPHA;
                paint.setAlpha(Math.round(255 * alpha));
                canvas.drawCircle(radius + i * (2 * radius + gap), cy, radius, paint);
            }
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (!animationsEnabled()) return;
            animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration((long) CYCLE_MS);
            animator.setInterpolator(new LinearInterpolator());
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.addUpdateListener(a -> {
                phase = (float) a.getAnimatedValue();
                invalidate();
            });
            animator.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
            super.onDetachedFromWindow();
        }
    }

    /**
     * The row: no background, bubble or border. Three dots, a 10dp gap and the status with the elapsed time,
     * in muted colours, left-aligned with the assistant's text column (the adapter supplies the 18dp margin and
     * the vertical padding).
     */
    /** {@code · 2 queued}: prompts sent while the agent works, held until its turn ends. */
    @NonNull
    static String queuedLabel(int size) {
        return "\u00b7 " + size + " queued";
    }

    static final class Row extends LinearLayout {
        private final TextView text;
        /** "· 2 queued", next to the status; gone while nothing is queued. */
        @Nullable private TextView queued;
        @Nullable private Model model;
        @Nullable private String shown;
        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                refreshText();
                postDelayed(this, 1000);
            }
        };

        Row(@NonNull Context context, int mutedColor) {
            super(context);
            float d = context.getResources().getDisplayMetrics().density;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(null);
            addView(new Dots(context, mutedColor));
            text = new TextView(context);
            text.setTextColor(mutedColor);
            text.setTextSize(13f);
            text.setSingleLine(true);
            text.setEllipsize(TextUtils.TruncateAt.END);
            LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(Math.round(10 * d));
            addView(text, lp);
            // Read by TalkBack as one thing; the seconds ticking by are not announced
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        /** {@code next.sinceMs} must be set: the adapter falls back to when the row appeared. */
        void bind(@NonNull Model next) {
            model = next;
            setContentDescription("Agent is working. " + next.status);
            refreshText();
        }

        /** The prompts the agent holds in its queue ({@code queueSize}); 0 hides the note. */
        void setQueueSize(int size) {
            if (queued == null) {
                // Made on first use: a row that never has a queue stays two views
                if (size <= 0) return;
                float d = getResources().getDisplayMetrics().density;
                queued = new TextView(getContext());
                queued.setTextColor(text.getCurrentTextColor());
                queued.setTextSize(13f);
                queued.setSingleLine(true);
                LayoutParams qlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                qlp.setMarginStart(Math.round(6 * d));
                addView(queued, qlp);
            }
            queued.setVisibility(size > 0 ? VISIBLE : GONE);
            queued.setText(size > 0 ? queuedLabel(size) : "");
        }

        /** The queue note as shown ({@code · 2 queued}), empty while hidden. */
        @NonNull
        String queuedNote() {
            return queued == null ? "" : queued.getText().toString();
        }

        /** The label as shown: {@code Running Bash · cargo test · 0:42}. */
        @NonNull
        String label() {
            return text.getText().toString();
        }

        private void refreshText() {
            if (model == null) return;
            String next = model.status + " · " + elapsed(System.currentTimeMillis() - model.sinceMs);
            if (next.equals(shown)) return;
            shown = next;
            text.setText(next);
        }

        /** The timer ticks only while the row is on screen: not detached, not in a hidden window. */
        private void startTicking() {
            removeCallbacks(tick);
            if (isAttachedToWindow() && getWindowVisibility() == VISIBLE) {
                refreshText();
                postDelayed(tick, 1000);
            }
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            startTicking();
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            startTicking();
        }

        @Override
        protected void onDetachedFromWindow() {
            removeCallbacks(tick);
            super.onDetachedFromWindow();
        }
    }
}
