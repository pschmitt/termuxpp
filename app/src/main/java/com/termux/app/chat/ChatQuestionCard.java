package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.DynamicDrawableSpan;
import android.text.style.ImageSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;
import androidx.core.util.Consumer;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;

import com.termux.R;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;

/**
 * The card of an open question or approval, the last item of the conversation: a chip, the text, then either a
 * radio (or checkbox) list with Esc / Answer, or the command with Deny / Allow and the extra choices as text
 * buttons. Text sizes follow the chat font size ({@code scale} is that size over the default 16).
 *
 * <p>The card is rebound only when the dialog changes. Choosing an option only swaps its icon.
 */
final class ChatQuestionCard extends LinearLayout {
    interface Listener {
        /** One option was chosen; {@code summary} is the line the conversation keeps. */
        void onOption(@NonNull String key, @NonNull String summary);

        /** A multi-select question was answered with these options. */
        void onOptions(@NonNull List<String> keys, @NonNull String summary);

        void onEscape();

        /** A structured dialog was answered: one answer per question ({@code answers} of the respond call). */
        default void onAnswers(@NonNull JSONArray answers, @NonNull String summary) { }

        /** The composer now answers question {@code question} (its "Other…" row was tapped), or none (-1). */
        default void onOther(int question) { }
    }

    /** Lines of a command shown before a tap expands it. */
    private static final int COMMAND_LINES = 14;

    private final float scale;
    private final int accent;
    private final int onAccent;
    private final int fg;
    private final int muted;
    private final Listener listener;
    private final boolean night;
    private final List<ImageView> radios = new ArrayList<>();
    private final List<View> rows = new ArrayList<>();
    @Nullable private ChatQuestionModel model;
    /** Structured card: per question the radio icons and rows of its options, the last one being "Other…". */
    private final List<List<ImageView>> qRadios = new ArrayList<>();
    private final List<List<View>> qRows = new ArrayList<>();
    private final List<TextView> otherLabels = new ArrayList<>();
    @Nullable private Button answerButton;

    ChatQuestionCard(@NonNull Context context, float scale, int surface, int accent, int onAccent, int fg, int muted,
                     @NonNull Listener listener) {
        super(context);
        this.scale = scale;
        this.accent = accent;
        this.onAccent = onAccent;
        this.fg = fg;
        this.muted = muted;
        this.listener = listener;
        this.night = ColorUtils.calculateLuminance(surface) < 0.5;
        setOrientation(VERTICAL);
        setPadding(dp(16), dp(16), dp(16), dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(22));
        bg.setColor(surface);
        setBackground(bg);
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
            getResources().getDisplayMetrics()));
    }

    private float sp(float base) {
        return base * scale;
    }

    private static Typeface semibold() {
        return Build.VERSION.SDK_INT >= 28 ? Typeface.create(Typeface.DEFAULT, 600, false) : Typeface.DEFAULT_BOLD;
    }

    private TextView text(@NonNull CharSequence s, float baseSp, boolean bold, int color) {
        TextView tv = new TextView(getContext());
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(baseSp));
        tv.setTextColor(color);
        if (bold) tv.setTypeface(semibold());
        return tv;
    }

    /** Shows the dialog; the views of a previous one are dropped. */
    void bind(@NonNull ChatQuestionModel next) {
        model = next;
        removeAllViews();
        radios.clear();
        rows.clear();
        qRadios.clear();
        qRows.clear();
        otherLabels.clear();
        answerButton = null;
        if (!next.questions.isEmpty()) {
            bindStructured(next);
            return;
        }
        addView(chip(next));
        TextView question = text(next.text, 17, true, fg);
        question.setLineSpacing(0, 1.1f);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qlp.topMargin = dp(12);
        addView(question, qlp);
        if (next.approval) {
            bindApproval(next);
        } else {
            bindQuestion(next);
        }
    }

    /**
     * An approval of which only the agent's message is known (the daemon read no dialog): Deny and Allow, and Esc
     * for a question that is neither. {@code respond} gets the action for the daemon.
     */
    void bindUnread(@NonNull String message, @NonNull Consumer<String> respond) {
        model = null;
        removeAllViews();
        addView(chip("Approval", true));
        TextView text = text(message, 17, true, fg);
        text.setLineSpacing(0, 1.1f);
        text.setMaxLines(6);
        text.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams tlp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(12);
        addView(text, tlp);
        LinearLayout buttons = new LinearLayout(getContext());
        buttons.setOrientation(HORIZONTAL);
        buttons.addView(button("Deny", false, R.drawable.ui_ic_close, v -> respond.accept("deny")),
            new LayoutParams(0, dp(52), 1f));
        buttons.addView(new View(getContext()), new LayoutParams(dp(12), 1));
        buttons.addView(button("Allow", true, R.drawable.ui_ic_check, v -> respond.accept("approve")),
            new LayoutParams(0, dp(52), 1f));
        LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(16);
        addView(buttons, blp);
        Button esc = textButton("Esc", v -> respond.accept("escape"));
        esc.setContentDescription("Dismiss (Escape)");
        addView(esc, textButtonParams());
    }

    private View chip(@NonNull ChatQuestionModel m) {
        return chip(m.chip, m.approval);
    }

    private View chip(@NonNull String chipText, boolean approval) {
        LinearLayout chip = new LinearLayout(getContext());
        chip.setOrientation(HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(dp(10), dp(5), dp(12), dp(5));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(40));
        bg.setColor(ColorUtils.setAlphaComponent(accent, night ? 56 : 38));
        chip.setBackground(bg);
        ImageView icon = new ImageView(getContext());
        icon.setImageResource(approval ? R.drawable.ui_ic_shield : R.drawable.ui_ic_help);
        icon.setImageTintList(ColorStateList.valueOf(accent));
        icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        chip.addView(icon, new LayoutParams(dp(16), dp(16)));
        TextView label = text(chipText, 13, true, accent);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setPadding(dp(6), 0, 0, 0);
        chip.addView(label, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout holder = new LinearLayout(getContext());
        holder.addView(chip, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        return holder;
    }

    // ---- Questions ----

    private void bindQuestion(@NonNull ChatQuestionModel m) {
        LinearLayout list = new LinearLayout(getContext());
        list.setOrientation(VERTICAL);
        for (int i = 0; i < m.options.size(); i++) {
            if (i > 0) {
                View divider = new View(getContext());
                divider.setBackgroundColor(ColorUtils.setAlphaComponent(muted, 60));
                list.addView(divider, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
            }
            list.addView(optionRow(m, i), new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        LayoutParams llp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = dp(8);
        addView(list, llp);

        LinearLayout buttons = new LinearLayout(getContext());
        buttons.setOrientation(HORIZONTAL);
        Button esc = button("Esc", false, 0, v -> listener.onEscape());
        esc.setContentDescription("Dismiss the question (Escape)");
        buttons.addView(esc, new LayoutParams(0, dp(52), 1f));
        View gap = new View(getContext());
        buttons.addView(gap, new LayoutParams(dp(12), 1));
        Button answer = button("Answer", true, 0, v -> answerQuestion());
        buttons.addView(answer, new LayoutParams(0, dp(52), 1f));
        LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(16);
        addView(buttons, blp);
    }

    private View optionRow(@NonNull ChatQuestionModel m, int index) {
        ChatQuestionModel.Option option = m.options.get(index);
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setMinimumHeight(dp(48));
        row.setPadding(0, dp(12), 0, dp(12));
        row.setClickable(true);
        row.setFocusable(true);
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 40)),
            null, null));

        ImageView radio = new ImageView(getContext());
        radio.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        radios.add(radio);
        rows.add(row);
        LayoutParams rlp = new LayoutParams(dp(24), dp(24));
        rlp.topMargin = Math.round(dp(1) * scale);
        row.addView(radio, rlp);

        LinearLayout column = new LinearLayout(getContext());
        column.setOrientation(VERTICAL);
        LinearLayout labelRow = new LinearLayout(getContext());
        labelRow.setOrientation(HORIZONTAL);
        labelRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = text(option.label, 17, true, fg);
        labelRow.addView(label, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        if (option.recommended) {
            TextView badge = text("Recommended", 12, true, night ? 0xFF81C784 : 0xFF1B6E2D);
            badge.setPadding(dp(8), dp(2), dp(8), dp(2));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(40));
            bg.setColor(night ? 0x3381C784 : 0x2E2E9E48);
            badge.setBackground(bg);
            LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.setMarginStart(dp(8));
            labelRow.addView(badge, blp);
        }
        column.addView(labelRow);
        if (!option.description.isEmpty()) {
            TextView desc = text(option.description, 15, false, muted);
            desc.setLineSpacing(0, 1.05f);
            LayoutParams dlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = dp(3);
            column.addView(desc, dlp);
        }
        LayoutParams clp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.setMarginStart(dp(14));
        row.addView(column, clp);

        row.setOnClickListener(v -> choose(index));
        ViewCompat.setAccessibilityDelegate(row, new AccessibilityDelegateCompat() {
            @Override
            public void onInitializeAccessibilityNodeInfo(@NonNull View host,
                                                          @NonNull AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(m.multi ? "android.widget.CheckBox" : "android.widget.RadioButton");
                info.setCheckable(true);
                info.setChecked(m.selection.get(index));
                StringBuilder sb = new StringBuilder(option.label);
                if (option.recommended) sb.append(", recommended");
                if (!option.description.isEmpty()) sb.append(". ").append(option.description);
                info.setContentDescription(sb);
            }
        });
        paintRow(m, index);
        return row;
    }

    private void paintRow(@NonNull ChatQuestionModel m, int index) {
        boolean on = m.selection.get(index);
        int res = m.multi
            ? (on ? R.drawable.ui_ic_checkbox_on : R.drawable.ui_ic_checkbox_off)
            : (on ? R.drawable.ui_ic_radio_on : R.drawable.ui_ic_circle_outline);
        radios.get(index).setImageResource(res);
        radios.get(index).setImageTintList(ColorStateList.valueOf(on ? accent : muted));
        rows.get(index).setSelected(on);
    }

    private void choose(int index) {
        ChatQuestionModel m = model;
        if (m == null) return;
        if (m.multi) {
            m.selection.flip(index);
        } else {
            m.selection.clear();
            m.selection.set(index);
        }
        for (int i = 0; i < m.options.size(); i++) paintRow(m, i);
        rows.get(index).sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SELECTED);
    }

    private void answerQuestion() {
        ChatQuestionModel m = model;
        if (m == null) return;
        List<String> keys = m.selectedKeys();
        if (keys.isEmpty()) return;
        String summary = "Answered: " + ChatQuestionModel.clip(m.selectedLabels(), 80);
        if (m.multi) {
            listener.onOptions(keys, summary);
        } else {
            listener.onOption(keys.get(0), summary);
        }
    }

    // ---- Structured questions: all of them in one card ----

    private void bindStructured(@NonNull ChatQuestionModel m) {
        for (int qi = 0; qi < m.questions.size(); qi++) {
            ChatQuestionModel.Question q = m.questions.get(qi);
            View chip = chip(q.header.isEmpty() ? "Question" : q.header, false);
            LayoutParams chipLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            chipLp.topMargin = qi == 0 ? 0 : dp(24);
            addView(chip, chipLp);
            TextView question = text(q.text, 17, true, fg);
            question.setLineSpacing(0, 1.1f);
            LayoutParams qlp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            qlp.topMargin = dp(12);
            addView(question, qlp);
            if (q.multi) {
                TextView hint = text("Select all that apply", 13, false, muted);
                LayoutParams hlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
                hlp.topMargin = dp(2);
                addView(hint, hlp);
            }
            LinearLayout list = new LinearLayout(getContext());
            list.setOrientation(VERTICAL);
            List<ImageView> radiosOf = new ArrayList<>();
            List<View> rowsOf = new ArrayList<>();
            qRadios.add(radiosOf);
            qRows.add(rowsOf);
            for (int i = 0; i <= q.options.size(); i++) {
                if (i > 0) {
                    View divider = new View(getContext());
                    divider.setBackgroundColor(ColorUtils.setAlphaComponent(muted, 60));
                    list.addView(divider, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
                }
                list.addView(i < q.options.size() ? structuredRow(m, qi, i) : otherRow(m, qi),
                    new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            LayoutParams llp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = dp(8);
            addView(list, llp);
        }
        LinearLayout buttons = new LinearLayout(getContext());
        buttons.setOrientation(HORIZONTAL);
        Button esc = button("Esc", false, 0, v -> listener.onEscape());
        esc.setContentDescription("Dismiss the questions (Escape)");
        buttons.addView(esc, new LayoutParams(0, dp(52), 1f));
        buttons.addView(new View(getContext()), new LayoutParams(dp(12), 1));
        Button answer = button("Answer", true, 0, v -> answerStructured());
        answerButton = answer;
        buttons.addView(answer, new LayoutParams(0, dp(52), 1f));
        LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(20);
        addView(buttons, blp);
        paintStructured(m);
    }

    /** A row with a radio or checkbox icon; the caller fills the column. */
    private LinearLayout baseRow(int question, @NonNull LinearLayout column) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setMinimumHeight(dp(48));
        row.setPadding(0, dp(12), 0, dp(12));
        row.setClickable(true);
        row.setFocusable(true);
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 40)),
            null, null));
        ImageView radio = new ImageView(getContext());
        radio.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        qRadios.get(question).add(radio);
        qRows.get(question).add(row);
        LayoutParams rlp = new LayoutParams(dp(24), dp(24));
        rlp.topMargin = Math.round(dp(1) * scale);
        row.addView(radio, rlp);
        LayoutParams clp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.setMarginStart(dp(14));
        row.addView(column, clp);
        return row;
    }

    private View structuredRow(@NonNull ChatQuestionModel m, int question, int index) {
        ChatQuestionModel.Question q = m.questions.get(question);
        ChatQuestionModel.Option option = q.options.get(index);
        LinearLayout column = new LinearLayout(getContext());
        column.setOrientation(VERTICAL);
        LinearLayout labelRow = new LinearLayout(getContext());
        labelRow.setOrientation(HORIZONTAL);
        labelRow.setGravity(Gravity.CENTER_VERTICAL);
        labelRow.addView(text(option.label, 17, true, fg), new LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (option.recommended) labelRow.addView(recommendedBadge());
        column.addView(labelRow);
        if (!option.description.isEmpty()) {
            TextView desc = text(option.description, 15, false, muted);
            desc.setLineSpacing(0, 1.05f);
            LayoutParams dlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = dp(3);
            column.addView(desc, dlp);
        }
        LinearLayout row = baseRow(question, column);
        row.setOnClickListener(v -> chooseStructured(question, index));
        ViewCompat.setAccessibilityDelegate(row, new AccessibilityDelegateCompat() {
            @Override
            public void onInitializeAccessibilityNodeInfo(@NonNull View host,
                                                          @NonNull AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(q.multi ? "android.widget.CheckBox" : "android.widget.RadioButton");
                info.setCheckable(true);
                info.setChecked(q.selection.get(index));
                StringBuilder sb = new StringBuilder(option.label);
                if (option.recommended) sb.append(", recommended");
                if (!option.description.isEmpty()) sb.append(". ").append(option.description);
                info.setContentDescription(sb);
            }
        });
        return row;
    }

    /** The row that makes the composer answer this question; it shows the typed answer once there is one. */
    private View otherRow(@NonNull ChatQuestionModel m, int question) {
        LinearLayout column = new LinearLayout(getContext());
        column.setOrientation(VERTICAL);
        TextView label = text("Other…", 17, true, fg);
        otherLabels.add(label);
        column.addView(label);
        LinearLayout row = baseRow(question, column);
        row.setOnClickListener(v -> {
            ChatQuestionModel cur = model;
            if (cur == null) return;
            cur.otherTarget = question;
            paintStructured(cur);
            listener.onOther(question);
        });
        row.setContentDescription("Other: answer in the message box");
        return row;
    }

    private View recommendedBadge() {
        TextView badge = text("Recommended", 12, true, night ? 0xFF81C784 : 0xFF1B6E2D);
        badge.setPadding(dp(8), dp(2), dp(8), dp(2));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(40));
        bg.setColor(night ? 0x3381C784 : 0x2E2E9E48);
        badge.setBackground(bg);
        LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMarginStart(dp(8));
        badge.setLayoutParams(blp);
        return badge;
    }

    private void paintStructured(@NonNull ChatQuestionModel m) {
        for (int qi = 0; qi < m.questions.size(); qi++) {
            ChatQuestionModel.Question q = m.questions.get(qi);
            for (int i = 0; i <= q.options.size(); i++) {
                boolean other = i == q.options.size();
                boolean on = other ? q.other != null : q.selection.get(i);
                int res = q.multi
                    ? (on ? R.drawable.ui_ic_checkbox_on : R.drawable.ui_ic_checkbox_off)
                    : (on ? R.drawable.ui_ic_radio_on : R.drawable.ui_ic_circle_outline);
                ImageView radio = qRadios.get(qi).get(i);
                radio.setImageResource(res);
                boolean waiting = other && !on && m.otherTarget == qi;
                radio.setImageTintList(ColorStateList.valueOf(on || waiting ? accent : muted));
                qRows.get(qi).get(i).setSelected(on);
            }
            TextView label = otherLabels.get(qi);
            if (q.other != null) {
                label.setText(ChatQuestionModel.clip(q.other, 80));
            } else if (m.otherTarget == qi) {
                label.setText("Type your answer below…");
            } else {
                label.setText("Other…");
            }
            label.setTextColor(q.other != null || m.otherTarget == qi ? accent : fg);
        }
        Button answer = answerButton;
        if (answer != null) {
            boolean ready = m.allAnswered();
            answer.setEnabled(ready);
            answer.setAlpha(ready ? 1f : 0.4f);
        }
    }

    private void chooseStructured(int question, int option) {
        ChatQuestionModel m = model;
        if (m == null) return;
        m.choose(question, option);
        paintStructured(m);
        qRows.get(question).get(option).sendAccessibilityEvent(
            android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SELECTED);
        // The composer was aimed at this question: its hint returns to the default
        listener.onOther(m.otherTarget);
    }

    private void answerStructured() {
        ChatQuestionModel m = model;
        if (m == null || !m.allAnswered()) return;
        listener.onAnswers(m.answersPayload(), m.answersSummary());
    }

    // ---- Approvals ----

    private void bindApproval(@NonNull ChatQuestionModel m) {
        if (!m.command.isEmpty()) {
            TextView code = text(TextUtils.join("\n", m.command), 14, false, fg);
            code.setTypeface(Typeface.MONOSPACE);
            code.setTextIsSelectable(false);
            code.setPadding(dp(12), dp(10), dp(12), dp(10));
            code.setMaxLines(COMMAND_LINES);
            code.setEllipsize(TextUtils.TruncateAt.END);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(12));
            bg.setColor(ColorUtils.setAlphaComponent(night ? Color.BLACK : Color.WHITE, night ? 70 : 150));
            bg.setStroke(dp(1), ColorUtils.setAlphaComponent(muted, 80));
            code.setBackground(bg);
            code.setOnClickListener(v -> {
                TextView tv = (TextView) v;
                boolean expanded = tv.getMaxLines() != COMMAND_LINES;
                tv.setMaxLines(expanded ? COMMAND_LINES : Integer.MAX_VALUE);
            });
            code.setContentDescription("Command: " + TextUtils.join(" ", m.command));
            LayoutParams clp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.topMargin = dp(12);
            addView(code, clp);
        }
        if (m.warning != null) {
            int color = night ? 0xFFFFB74D : 0xFF9A5B00;
            TextView warning = text(m.warning, 14, false, color);
            android.graphics.drawable.Drawable icon =
                androidx.core.content.ContextCompat.getDrawable(getContext(), R.drawable.ui_ic_warning);
            if (icon != null) {
                icon = icon.mutate();
                icon.setTint(color);
                icon.setBounds(0, 0, dp(18), dp(18));
                warning.setCompoundDrawablesRelative(icon, null, null, null);
                warning.setCompoundDrawablePadding(dp(10));
            }
            warning.setContentDescription("Warning: " + m.warning);
            LayoutParams wlp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            wlp.topMargin = dp(12);
            addView(warning, wlp);
        }
        LinearLayout buttons = new LinearLayout(getContext());
        buttons.setOrientation(HORIZONTAL);
        if (m.deny >= 0) {
            ChatQuestionModel.Option o = m.options.get(m.deny);
            buttons.addView(button("Deny", false, R.drawable.ui_ic_close,
                v -> listener.onOption(o.key, "Denied")), new LayoutParams(0, dp(52), 1f));
            buttons.addView(new View(getContext()), new LayoutParams(dp(12), 1));
        }
        ChatQuestionModel.Option allow = m.options.get(m.allow);
        buttons.addView(button("Allow", true, R.drawable.ui_ic_check,
            v -> listener.onOption(allow.key, "Allowed")), new LayoutParams(0, dp(52), 1f));
        LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(16);
        addView(buttons, blp);
        if (m.always >= 0) {
            ChatQuestionModel.Option o = m.options.get(m.always);
            String label = m.alwaysLabel();
            addView(textButton(label, v -> listener.onOption(o.key, "Allowed (always)")), textButtonParams());
        }
        for (int i : m.extras) {
            ChatQuestionModel.Option o = m.options.get(i);
            addView(textButton(o.label, v -> listener.onOption(o.key,
                "Answered: " + ChatQuestionModel.clip(o.label, 80))), textButtonParams());
        }
    }

    private LayoutParams textButtonParams() {
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        return lp;
    }

    private Button textButton(@NonNull String label, @NonNull OnClickListener click) {
        Button b = new Button(getContext());
        b.setAllCaps(false);
        b.setText(label);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(15));
        b.setTypeface(semibold());
        b.setTextColor(accent);
        b.setMinHeight(dp(48));
        b.setMinimumHeight(dp(48));
        b.setStateListAnimator(null);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 40)),
            null, roundedMask(dp(14))));
        b.setOnClickListener(click);
        return b;
    }

    private Button button(@NonNull String label, boolean filled, @DrawableRes int icon,
                          @NonNull OnClickListener click) {
        Button b = new Button(getContext());
        b.setAllCaps(false);
        b.setText(label);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(16));
        b.setTypeface(semibold());
        int color = filled ? onAccent : fg;
        b.setTextColor(color);
        b.setGravity(Gravity.CENTER);
        b.setStateListAnimator(null);
        b.setMinHeight(dp(52));
        b.setMinimumHeight(dp(52));
        b.setPadding(dp(14), 0, dp(14), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        if (filled) {
            bg.setColor(accent);
        } else {
            bg.setColor(Color.TRANSPARENT);
            bg.setStroke(dp(1), ColorUtils.setAlphaComponent(muted, 120));
        }
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(color, 50)), bg,
            roundedMask(dp(16))));
        if (icon != 0) {
            Drawable d = getContext().getDrawable(icon);
            if (d != null) {
                // An inline span, so that icon and label are centered together
                d = d.mutate();
                d.setTint(color);
                int size = dp(20);
                d.setBounds(0, 0, size, size);
                SpannableString text = new SpannableString("\uFFFC " + label);
                text.setSpan(new ImageSpan(d, Build.VERSION.SDK_INT >= 29
                    ? DynamicDrawableSpan.ALIGN_CENTER : DynamicDrawableSpan.ALIGN_BOTTOM),
                    0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                b.setText(text);
                b.setContentDescription(label);
            }
        }
        b.setOnClickListener(click);
        return b;
    }

    private static Drawable roundedMask(int radius) {
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(radius);
        mask.setColor(Color.WHITE);
        return mask;
    }
}
