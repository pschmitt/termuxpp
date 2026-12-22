package com.termux.app.chat;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;
import androidx.recyclerview.widget.RecyclerView;

import java.util.Locale;

/**
 * The docked views of the panel kinds that are not a log: a colored unified diff, the steps of a progress
 * panel. (An image uses {@link ZoomImageView}, a file {@link ChatCodeView}.) Nothing here polls or ticks: a
 * view is built from the state it is given and drawn again when the daemon sends a new one; the diff is a
 * RecyclerView, so only the rows on screen exist.
 */
final class ChatPanelBodies {
    static final int ADD_FG_DARK = 0xFF8FC79A;
    static final int ADD_FG_LIGHT = 0xFF1E6B2E;
    static final int DEL_FG_DARK = 0xFFE88B8B;
    static final int DEL_FG_LIGHT = 0xFFB3261E;

    private ChatPanelBodies() { }

    /** The default text size of the log, diff and file drawers, in sp. */
    static final float CODE_SP = 12f;

    /** The height of a one-line row of code: 19/12 of the text size, or what a taller font needs. */
    static int rowHeight(@NonNull TextView t) {
        android.graphics.Paint.FontMetrics m = t.getPaint().getFontMetrics();
        return (int) Math.ceil(Math.max(t.getTextSize() * 19f / 12f, m.descent - m.ascent));
    }

    static int addColor(boolean dark) {
        return dark ? ADD_FG_DARK : ADD_FG_LIGHT;
    }

    static int delColor(boolean dark) {
        return dark ? DEL_FG_DARK : DEL_FG_LIGHT;
    }

    /** "+12 −3", the counts in the colors of the lines. */
    @NonNull
    static CharSequence diffCounts(int adds, int dels, boolean dark) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        int a = sb.length();
        sb.append('+').append(String.valueOf(adds));
        sb.setSpan(new ForegroundColorSpan(addColor(dark)), a, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.append(' ');
        int d = sb.length();
        sb.append('\u2212').append(String.valueOf(dels));
        sb.setSpan(new ForegroundColorSpan(delColor(dark)), d, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sb;
    }

    /** "2m 05s" style. */
    @NonNull
    static String duration(long secs) {
        if (secs < 60) return secs + "s";
        if (secs < 3600) return String.format(Locale.ROOT, "%dm %02ds", secs / 60, secs % 60);
        return String.format(Locale.ROOT, "%dh %02dm", secs / 3600, secs % 3600 / 60);
    }

    // ------------------------------------------------------------------ diff

    /** The rows of a diff; only the visible ones are laid out. */
    static final class DiffView extends SidewaysList {
        private final boolean dark;
        private final int fg;
        private final int muted;
        private final int surface;
        private final float density;
        @NonNull private Typeface face = Typeface.MONOSPACE;
        private float sizeSp = CODE_SP;
        @NonNull private ChatDiff diff = ChatDiff.parse("");

        DiffView(@NonNull Context context, boolean dark, int surface, int fg, int muted) {
            super(context);
            this.dark = dark;
            this.fg = fg;
            this.muted = muted;
            this.surface = surface;
            this.density = context.getResources().getDisplayMetrics().density;
            setAdapter(new Adapter());
        }

        void setDiff(@NonNull ChatDiff d) {
            diff = d;
            resetSideways();
            getAdapter().notifyDataSetChanged();
            scrollToPosition(0);
        }

        void setCodeFont(@NonNull Typeface face, float sizeSp) {
            if (face.equals(this.face) && sizeSp == this.sizeSp) return;
            this.face = face;
            this.sizeSp = sizeSp;
            resetSideways();
            // The rows are made with the font: drop them all
            setAdapter(new Adapter());
        }

        int rowCount() {
            return diff.rows.size();
        }

        private int dp(int v) {
            return Math.round(v * density);
        }

        private final class Adapter extends RecyclerView.Adapter<Holder> {
            @NonNull @Override public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
                TextView t = new TextView(parent.getContext());
                t.setTypeface(face);
                t.setTextSize(sizeSp);
                t.setSingleLine(true);
                t.setIncludeFontPadding(false);
                t.setGravity(Gravity.CENTER_VERTICAL);
                t.setPadding(dp(14), 0, dp(14), 0);
                int h = type == ChatDiff.FILE ? rowHeight(t) + dp(9) : rowHeight(t);
                t.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h));
                return new Holder(t);
            }

            @Override public void onBindViewHolder(@NonNull Holder h, int position) {
                ChatDiff.Row r = diff.rows.get(position);
                TextView t = h.text;
                switch (r.type) {
                    case ChatDiff.FILE: {
                        SpannableStringBuilder sb = new SpannableStringBuilder(r.text.isEmpty() ? "(diff)" : r.text);
                        sb.append("   ").append(diffCounts(r.adds, r.dels, dark));
                        t.setText(sb);
                        t.setTextColor(fg);
                        t.setTypeface(face, Typeface.BOLD);
                        t.setBackgroundColor(ColorUtils.blendARGB(surface, fg, dark ? 0.14f : 0.08f));
                        break;
                    }
                    case ChatDiff.HUNK:
                        t.setText(r.text);
                        t.setTextColor(muted);
                        t.setTypeface(face);
                        t.setBackgroundColor(ColorUtils.setAlphaComponent(muted, 30));
                        break;
                    case ChatDiff.ADD:
                        t.setText("+" + r.text);
                        t.setTextColor(addColor(dark));
                        t.setTypeface(face);
                        t.setBackgroundColor(ColorUtils.setAlphaComponent(addColor(dark), dark ? 40 : 34));
                        break;
                    case ChatDiff.DEL:
                        t.setText("\u2212" + r.text);
                        t.setTextColor(delColor(dark));
                        t.setTypeface(face);
                        t.setBackgroundColor(ColorUtils.setAlphaComponent(delColor(dark), dark ? 40 : 34));
                        break;
                    case ChatDiff.NOTE:
                        t.setText(r.text);
                        t.setTextColor(muted);
                        t.setTypeface(face, Typeface.ITALIC);
                        t.setBackgroundColor(Color.TRANSPARENT);
                        break;
                    default:
                        t.setText(" " + r.text);
                        t.setTextColor(fg);
                        t.setTypeface(face);
                        t.setBackgroundColor(Color.TRANSPARENT);
                        break;
                }
                fit(t);
            }

            @Override public int getItemViewType(int position) {
                return diff.rows.get(position).type == ChatDiff.FILE ? ChatDiff.FILE : ChatDiff.CONTEXT;
            }

            @Override public int getItemCount() {
                return diff.rows.size();
            }
        }
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        final TextView text;

        Holder(@NonNull TextView t) {
            super(t);
            text = t;
        }
    }

    // ------------------------------------------------------------------ progress

    /** A bar of the finished steps, "Step N of M · label", the time left, and the steps with their durations. */
    static final class ProgressBody extends ScrollView {
        private final boolean dark;
        private final int fg;
        private final int muted;
        private final int accent;
        private final int done;
        private final float density;
        private final LinearLayout content;

        ProgressBody(@NonNull Context context, boolean dark, int fg, int muted, int accent, int done) {
            super(context);
            this.dark = dark;
            this.fg = fg;
            this.muted = muted;
            this.accent = accent;
            this.done = done;
            this.density = context.getResources().getDisplayMetrics().density;
            content = new LinearLayout(context);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(dp(16), dp(14), dp(16), dp(14));
            addView(content, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        private int dp(int v) {
            return Math.round(v * density);
        }

        /** Builds the views for {@code p}; {@code nowSeconds} is the time the estimate is made at. */
        void bind(@Nullable ChatModels.PanelProgress p, long nowSeconds) {
            content.removeAllViews();
            if (p == null) {
                content.addView(text("Waiting for the steps\u2026", 14f, muted, false));
                return;
            }
            int total = p.steps.size();
            int finished = p.finishedCount();
            // The bar: finished steps over all steps (no percentage)
            LinearLayout bar = new LinearLayout(getContext());
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setWeightSum(Math.max(1, total));
            GradientDrawable track = new GradientDrawable();
            track.setCornerRadius(dp(4));
            track.setColor(ColorUtils.setAlphaComponent(muted, 60));
            bar.setBackground(track);
            View fill = new View(getContext());
            GradientDrawable fb = new GradientDrawable();
            fb.setCornerRadius(dp(4));
            fb.setColor(p.current < 0 ? done : accent);
            fill.setBackground(fb);
            bar.addView(fill, new LinearLayout.LayoutParams(0, dp(8), finished));
            bar.addView(new View(getContext()), new LinearLayout.LayoutParams(0, dp(8), Math.max(1, total) - finished));
            content.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)));

            String head;
            if (p.current >= 0) {
                String label = p.steps.get(p.current).label;
                head = "Step " + (p.current + 1) + " of " + total + (label.isEmpty() ? "" : " \u00b7 " + label);
            } else {
                head = total == 0 ? "No steps" : "All " + total + " steps done";
            }
            TextView h = text(head, 16f, fg, true);
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
            hlp.topMargin = dp(12);
            content.addView(h, hlp);
            long eta = p.etaSeconds(nowSeconds);
            if (eta >= 0) {
                content.addView(text("about " + duration(eta) + " left", 13f, muted, false));
            }
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-1, dp(14));
            content.addView(new View(getContext()), glp);
            for (int i = 0; i < total; i++) {
                ChatModels.PanelProgress.Step s = p.steps.get(i);
                boolean running = i == p.current;
                content.addView(stepRow(s, running));
            }
        }

        private View stepRow(ChatModels.PanelProgress.Step s, boolean running) {
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(32));
            String mark = s.finished() ? "\u2713" : running ? "\u25cf" : "\u25cb";
            int markColor = s.finished() ? done : running ? accent : muted;
            TextView m = text(mark, 14f, markColor, true);
            m.setGravity(Gravity.CENTER);
            row.addView(m, new LinearLayout.LayoutParams(dp(24), ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView label = text(s.label, 14f, s.finished() || running ? fg : muted, running);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            llp.setMarginStart(dp(8));
            row.addView(label, llp);
            String right = s.finished() ? duration(Math.max(0, s.endedAt - s.startedAt)) : running ? "running" : "";
            if (!right.isEmpty()) row.addView(text(right, 12f, running ? accent : muted, false));
            return row;
        }

        private TextView text(String s, float size, int color, boolean bold) {
            TextView t = new TextView(getContext());
            t.setText(s);
            t.setTextSize(size);
            t.setTextColor(color);
            if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
            return t;
        }
    }

    // ------------------------------------------------------------------ the floating progress ring

    /** The floating button of a progress panel: a ring filled by the finished steps, "3/4" in it. */
    static final class ProgressRing extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arc = new RectF();
        private final int fill;
        private final int track;
        private final int accent;
        private final int fg;
        private final float density;
        private float fraction;
        @NonNull private String label = "";
        private boolean finished;

        ProgressRing(@NonNull Context context, int fill, int track, int accent, int fg) {
            super(context);
            this.fill = fill;
            this.track = track;
            this.accent = accent;
            this.fg = fg;
            this.density = context.getResources().getDisplayMetrics().density;
            paint.setStrokeCap(Paint.Cap.ROUND);
            setElevation(3 * density);
        }

        void setProgress(@Nullable ChatModels.PanelProgress p, int doneColor) {
            int total = p == null ? 0 : p.steps.size();
            int done = p == null ? 0 : p.finishedCount();
            fraction = p == null ? 0f : p.fraction();
            finished = p != null && p.current < 0 && total > 0;
            label = done + "/" + total;
            ringColor = finished ? doneColor : accent;
            invalidate();
        }

        private int ringColor;

        @NonNull String label() {
            return label;
        }

        float fraction() {
            return fraction;
        }

        @Override protected void onDraw(@NonNull Canvas c) {
            float w = getWidth();
            float h = getHeight();
            float stroke = 4 * density;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(fill);
            c.drawCircle(w / 2f, h / 2f, Math.min(w, h) / 2f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(stroke);
            float inset = stroke / 2f + 3 * density;
            arc.set(inset, inset, w - inset, h - inset);
            paint.setColor(track);
            c.drawArc(arc, 0, 360, false, paint);
            if (fraction > 0f) {
                paint.setColor(ringColor == 0 ? accent : ringColor);
                c.drawArc(arc, -90, 360f * fraction, false, paint);
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(fg);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            paint.setTextSize(12 * density);
            float y = h / 2f - (paint.descent() + paint.ascent()) / 2f;
            c.drawText(label, w / 2f, y, paint);
            paint.setTypeface(Typeface.DEFAULT);
        }
    }
}
