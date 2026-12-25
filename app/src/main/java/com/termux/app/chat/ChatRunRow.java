package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.termux.R;

import java.util.List;

/**
 * The status row: the single row at the top of the Chat View's composer, inside the same rounded surface and
 * above the input row, 44dp high. It is only as wide as what it shows and sits at the right end, a tab on top of
 * the input row's surface ({@link #tabWidth}, drawn by {@link ChatComposerBar}); when that is nearly the whole
 * width it takes all of it, with a 1dp divider below. At its right it holds the
 * panels' compact chips ({@link #attachChips}), then the background pill. It is there while something runs or a
 * panel exists and gone (no space) otherwise:
 * <ul>
 *   <li>a foreground command: three dots, the command in a monospace font on one line (tapping it opens the
 *   command's entry in the conversation), its elapsed time and, while the daemon says the agent can, a "Send
 *   to background" button;</li>
 *   <li>background tasks (shells, monitors, agents): a pill with the stack icon and an accent count badge that
 *   opens the activity sheet. With no foreground command the row shows just that pill and a muted label.</li>
 * </ul>
 * The elapsed time is the only thing that changes every second: it ticks only while the row is shown, attached
 * and in a visible window, and writes the text only when it changed.
 */
final class ChatRunRow extends LinearLayout {
    /** The left text (command or label) keeps at least this much width next to the chips. */
    static final int MIN_LEFT_DP = 96;

    /** With less than this left over the row takes the whole width. */
    static final int FULL_WITHIN_DP = 48;

    interface Listener {
        /** "Send to background": the foreground command moves to the background. */
        void onSendToBackground();

        /** The pill: open the activity sheet. */
        void onOpenActivity();

        /** The running command's text: show its entry in the conversation. */
        void onOpenRunning();

        /** The current step of a progress panel: open that panel's drawer (like its chip). */
        default void onOpenStep(@NonNull String paneId) {
        }

        /** A long press on the current step: arm closing that panel (a tap then confirms, like its chip). */
        default boolean onCloseStep(@NonNull String paneId) {
            return false;
        }
    }

    /** The step line while its panel's Close is armed. */
    static final String CLOSE_STEP_TEXT = "Tap again to remove";

    /** The time left is shown from this many seconds. */
    static final long MIN_ETA_SECS = 5;
    /** While a step runs, the time left is refreshed this often (and when the panel changes). */
    static final long STEP_REFRESH_MS = 30_000;

    private final LinearLayout content;
    /** Between the command and the pill: holds the panels' compact chips (see {@link #attachChips}). */
    private final ChipHost chipHost;
    private final android.graphics.Paint divider = new android.graphics.Paint();
    @Nullable private ChatPanels.Pull pull;
    private boolean hasRun;
    private final ChatWorkingIndicator.Dots dots;
    private final TextView command;
    private final TextView time;
    private final TextView label;
    /** The current step of a progress panel: its label and time left over a thin bar (no command runs). */
    private final LinearLayout stepBox;
    @Nullable private StepSwipe stepSwipe;
    /** How the last finished panel ended, while nothing runs. */
    private final TextView done;
    @Nullable private String donePaneId;
    private final StepLine stepLine;
    private final TextView stepLabel;
    private final TextView stepEta;
    private final LinearLayout stepBar;
    private final View stepFill;
    private final View stepRest;
    @Nullable private String stepPaneId;
    @Nullable private ChatModels.PanelProgress stepProgress;
    @Nullable private String shownStepEta;
    /** The step's panel is armed to close: the line asks for the confirming tap. */
    private boolean stepArmed;
    private final int stepFg;
    private final boolean darkSurface;
    private int shownFinished = -1;
    private int shownTotal = -1;
    private boolean stepTicking;
    private final ImageButton backgroundBtn;
    private final LinearLayout pill;
    private final TextView badge;
    @Nullable private Listener listener;
    private long sinceMs;
    @Nullable private String shownTime;
    private boolean ticking;

    private final Runnable stepTick = new Runnable() {
        @Override
        public void run() {
            stepTicking = false;
            refreshStep();
            scheduleStep();
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            ticking = false;
            refreshTime();
            schedule();
        }
    };

    ChatRunRow(@NonNull Context context, int surface, int fg, int muted, int accent) {
        super(context);
        setOrientation(VERTICAL);
        setVisibility(GONE);

        content = new LinearLayout(context) {
            private boolean full;

            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                limitChips(MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE
                    : MeasureSpec.getSize(widthSpec));
                super.onMeasure(widthSpec, heightSpec);
                // Nearly the whole width: all of it, rather than a notch at the left
                int max = MeasureSpec.getSize(widthSpec);
                if (MeasureSpec.getMode(widthSpec) != MeasureSpec.AT_MOST) return;
                // It stays so while the row grows a little, as it does when a drawer comes out
                full = getMeasuredWidth() > max - dp(full ? FULL_WITHIN_DP + 16 : FULL_WITHIN_DP);
                if (full && getMeasuredWidth() < max) {
                    super.onMeasure(MeasureSpec.makeMeasureSpec(max, MeasureSpec.EXACTLY), heightSpec);
                }
            }
        };
        content.setOrientation(HORIZONTAL);
        content.setGravity(Gravity.CENTER_VERTICAL);
        content.setMinimumHeight(dp(44));
        // The end clears the composer's 24dp corner, so the buttons' fills stay inside the rounded surface
        content.setPadding(dp(14), 0, dp(8), 0);
        LayoutParams contentLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        contentLp.gravity = Gravity.END;
        addView(content, contentLp);

        boolean dark = ColorUtils.calculateLuminance(surface) < 0.5;
        stepFg = fg;
        darkSurface = dark;
        int tonal = ColorUtils.blendARGB(surface, accent, dark ? 0.24f : 0.14f);

        dots = new ChatWorkingIndicator.Dots(context, muted);
        content.addView(dots, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));

        command = new TextView(context);
        command.setTextColor(fg);
        command.setTypeface(Typeface.MONOSPACE);
        command.setSingleLine(true);
        command.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LayoutParams cmdLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cmdLp.setMarginStart(dp(10));
        cmdLp.setMarginEnd(dp(8));
        command.setMinHeight(dp(44));
        command.setMinWidth(dp(MIN_LEFT_DP));
        command.setGravity(Gravity.CENTER_VERTICAL);
        command.setClickable(true);
        command.setFocusable(true);
        command.setContentDescription(null);
        TypedValue cmdRipple = new TypedValue();
        if (context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, cmdRipple, true)) {
            command.setBackgroundResource(cmdRipple.resourceId);
        }
        command.setOnClickListener(v -> {
            if (listener != null) listener.onOpenRunning();
        });
        content.addView(command, cmdLp);

        label = new TextView(context);
        label.setTextColor(muted);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        // The label opens the activity sheet like the pill: it is the bigger target
        label.setMinHeight(dp(44));
        label.setMinWidth(dp(MIN_LEFT_DP));
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setClickable(true);
        label.setFocusable(true);
        label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        android.util.TypedValue ripple = new android.util.TypedValue();
        if (context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
            label.setBackgroundResource(ripple.resourceId);
        }
        label.setOnClickListener(v -> {
            if (listener != null) listener.onOpenActivity();
        });
        LayoutParams labelLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        labelLp.setMarginEnd(dp(8));
        content.addView(label, labelLp);

        stepBox = new LinearLayout(context);
        stepBox.setOrientation(VERTICAL);
        stepBox.setGravity(Gravity.CENTER_VERTICAL);
        stepBox.setMinimumHeight(dp(44));
        stepBox.setMinimumWidth(dp(MIN_LEFT_DP));
        stepBox.setVisibility(GONE);
        stepBox.setClickable(true);
        stepBox.setFocusable(true);
        TypedValue stepRipple = new TypedValue();
        if (context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, stepRipple, true)) {
            stepBox.setBackgroundResource(stepRipple.resourceId);
        }
        stepBox.setOnClickListener(v -> {
            if (listener != null && stepPaneId != null) listener.onOpenStep(stepPaneId);
        });
        stepBox.setOnLongClickListener(v -> listener != null && stepPaneId != null
            && listener.onCloseStep(stepPaneId));
        stepBox.setOnTouchListener(stepSwipe = new StepSwipe());
        stepLine = new StepLine(context);
        stepLabel = new TextView(context);
        stepLabel.setTextColor(fg);
        stepLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        stepLabel.setSingleLine(true);
        stepLabel.setEllipsize(TextUtils.TruncateAt.END);
        stepLabel.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        stepLine.addView(stepLabel, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        stepEta = new TextView(context);
        stepEta.setTextColor(muted);
        stepEta.setSingleLine(true);
        stepEta.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        LayoutParams etaLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        etaLp.setMarginStart(dp(8));
        stepLine.addView(stepEta, etaLp);
        stepLine.label = stepLabel;
        stepLine.eta = stepEta;
        stepBox.addView(stepLine, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        stepBar = new LinearLayout(context) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                // As wide as the line above it, which decides the width
                super.onMeasure(MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY ? widthSpec
                    : MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY), heightSpec);
            }
        };
        stepBar.setOrientation(HORIZONTAL);
        GradientDrawable stepTrack = new GradientDrawable();
        stepTrack.setCornerRadius(dp(4));
        stepTrack.setColor(ColorUtils.setAlphaComponent(fg, dark ? 36 : 28));
        stepBar.setBackground(stepTrack);
        stepFill = new View(context);
        GradientDrawable stepFillBg = new GradientDrawable();
        stepFillBg.setCornerRadius(dp(4));
        stepFillBg.setColor(accent);
        stepFill.setBackground(stepFillBg);
        stepBar.addView(stepFill, new LayoutParams(0, dp(4), 0f));
        stepRest = new View(context);
        stepBar.addView(stepRest, new LayoutParams(0, dp(4), 1f));
        LayoutParams barLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
        barLp.topMargin = dp(3);
        stepBox.addView(stepBar, barLp);
        LayoutParams stepLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        stepLp.setMarginEnd(dp(8));
        content.addView(stepBox, stepLp);

        done = new TextView(context);
        done.setTextColor(fg);
        done.setSingleLine(true);
        // The end says how it went
        done.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        done.setMinHeight(dp(44));
        done.setMinWidth(dp(MIN_LEFT_DP));
        done.setGravity(Gravity.CENTER_VERTICAL);
        done.setVisibility(GONE);
        TypedValue doneRipple = new TypedValue();
        if (context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, doneRipple, true)) {
            done.setBackgroundResource(doneRipple.resourceId);
        }
        done.setOnClickListener(v -> {
            if (listener != null && donePaneId != null) listener.onOpenStep(donePaneId);
        });
        done.setOnLongClickListener(v -> listener != null && donePaneId != null && listener.onCloseStep(donePaneId));
        LayoutParams doneLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        doneLp.setMarginEnd(dp(8));
        content.addView(done, doneLp);

        time = new TextView(context);
        time.setTextColor(muted);
        time.setSingleLine(true);
        LayoutParams timeLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        timeLp.setMarginEnd(dp(4));
        content.addView(time, timeLp);

        // 40dp of button inside a 44dp touch area
        backgroundBtn = new ImageButton(context);
        backgroundBtn.setImageResource(R.drawable.ui_ic_arrow_down);
        backgroundBtn.setImageTintList(ColorStateList.valueOf(accent));
        backgroundBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        backgroundBtn.setPadding(dp(12), dp(12), dp(12), dp(12));
        backgroundBtn.setBackground(tonalBackground(tonal, accent, 12));
        backgroundBtn.setContentDescription("Send to background");
        backgroundBtn.setOnClickListener(v -> {
            if (listener != null) listener.onSendToBackground();
        });
        LayoutParams btnLp = new LayoutParams(dp(44), dp(44));
        btnLp.setMarginStart(dp(4));
        content.addView(backgroundBtn, btnLp);

        chipHost = new ChipHost(context);
        LayoutParams hostLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        hostLp.setMarginStart(dp(4));
        content.addView(chipHost, hostLp);

        pill = new LinearLayout(context);
        pill.setOrientation(HORIZONTAL);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(12), dp(4), dp(10), dp(4));
        pill.setClickable(true);
        pill.setFocusable(true);
        pill.setBackground(tonalBackground(tonal, accent, 100));
        pill.setOnClickListener(v -> {
            if (listener != null) listener.onOpenActivity();
        });
        ImageView stack = new ImageView(context);
        stack.setImageResource(R.drawable.ui_ic_layers);
        stack.setImageTintList(ColorStateList.valueOf(accent));
        stack.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        pill.addView(stack, new LayoutParams(dp(20), dp(20)));
        badge = new TextView(context);
        badge.setTextColor(Color.WHITE);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        badge.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setIncludeFontPadding(false);
        badge.setMinWidth(dp(20));
        badge.setMinHeight(dp(20));
        badge.setPadding(dp(6), dp(2), dp(6), dp(2));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(dp(100));
        badgeBg.setColor(accent);
        badge.setBackground(badgeBg);
        badge.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        LayoutParams badgeLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.setMarginStart(dp(8));
        pill.addView(badge, badgeLp);
        pill.setMinimumHeight(dp(44));
        LayoutParams pillLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.setMarginStart(dp(4));
        content.addView(pill, pillLp);

        divider.setColor(ColorUtils.setAlphaComponent(fg, dark ? 36 : 28));
        setPadding(0, 0, 0, Math.max(1, dp(1)));

        setTypography(15f);
        showFlags(false, false, false);
    }

    /** The tonal fill of the row's buttons; the 2dp inset leaves a 44dp touch area around a 40dp button. */
    @NonNull
    private InsetDrawable tonalBackground(int fill, int accent, int radiusDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(radiusDp));
        bg.setColor(fill);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(radiusDp));
        mask.setColor(Color.BLACK);
        return new InsetDrawable(new RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 70)), bg, mask), 0, dp(2), 0, dp(2));
    }

    /**
     * Puts the panels' chip row at the right of the status row, before the background pill. The row keeps its
     * own visibility; call {@link #refreshVisibility} when it changes.
     */
    void attachChips(@NonNull View chipRow) {
        chipHost.removeAllViews();
        chipHost.addView(chipRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        refreshVisibility();
    }

    /** The swipe up on the row that brings out a panel. */
    void setPull(@Nullable ChatPanels.Pull pull) {
        this.pull = pull;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        return pull != null && pull.onIntercept(e);
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        return pull != null && pull.onTouch(e) || super.onTouchEvent(e);
    }

    /** The width of what the row shows, at its right end; its own width when that fills it. */
    int tabWidth() {
        return content.getWidth();
    }

    @Override
    protected void dispatchDraw(@NonNull android.graphics.Canvas canvas) {
        super.dispatchDraw(canvas);
        if (content.getWidth() >= getWidth()) {
            canvas.drawRect(0, getHeight() - getPaddingBottom(), getWidth(), getHeight(), divider);
        }
    }

    /** The row is shown while a command or a background task runs or a panel chip is shown. */
    void refreshVisibility() {
        boolean chips = chipsShown();
        boolean shown = !suppressed && (hasRun || chips || stepBox.getVisibility() == VISIBLE);
        if (!shown) {
            if (getVisibility() != GONE) setVisibility(GONE);
            stopTicking();
            return;
        }
        if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
        if (command.getVisibility() == VISIBLE) startTicking();
        if (stepBox.getVisibility() == VISIBLE) startStepTicking();
    }

    /** The open drawer has the panels' tabs in place of this row: it is away until the drawer closes. */
    private boolean suppressed;

    void setSuppressed(boolean suppressed) {
        if (this.suppressed == suppressed) return;
        this.suppressed = suppressed;
        refreshVisibility();
    }

    private boolean chipsShown() {
        for (int i = 0; i < chipHost.getChildCount(); i++) {
            if (chipHost.getChildAt(i).getVisibility() != GONE) return true;
        }
        return false;
    }

    /** The chip area never pushes the left text below {@link #MIN_LEFT_DP}: it gets what the left side leaves. */
    private void limitChips(int totalWidth) {
        if (totalWidth == Integer.MAX_VALUE) {
            chipHost.maxWidthPx = Integer.MAX_VALUE;
            return;
        }
        int reserve = dp(MIN_LEFT_DP);
        if (dots.getVisibility() == VISIBLE) reserve += dp(30);
        if (time.getVisibility() == VISIBLE) reserve += dp(48);
        if (backgroundBtn.getVisibility() == VISIBLE) reserve += dp(48);
        if (pill.getVisibility() == VISIBLE) reserve += dp(80);
        if (command.getVisibility() != VISIBLE && label.getVisibility() != VISIBLE
            && stepBox.getVisibility() != VISIBLE && done.getVisibility() != VISIBLE) {
            reserve -= dp(MIN_LEFT_DP);
        }
        chipHost.maxWidthPx = Math.max(0, totalWidth - content.getPaddingLeft() - content.getPaddingRight()
            - reserve - dp(8));
    }

    /** At most {@link #maxWidthPx} wide: its chips scroll inside. */
    private static final class ChipHost extends FrameLayout {
        int maxWidthPx = Integer.MAX_VALUE;

        ChipHost(@NonNull Context context) {
            super(context);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int mode = MeasureSpec.getMode(widthSpec);
            int size = MeasureSpec.getSize(widthSpec);
            if (maxWidthPx != Integer.MAX_VALUE && (mode == MeasureSpec.UNSPECIFIED || size > maxWidthPx)) {
                widthSpec = MeasureSpec.makeMeasureSpec(maxWidthPx, MeasureSpec.AT_MOST);
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }

    void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    /** The row's text follows the chat font size ({@code sessions.chat.font-size}, 11 to 28) like the composer. */
    void setTypography(float sizeSp) {
        float sp = Math.max(11f, Math.min(28f, sizeSp));
        command.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * 0.8f);
        time.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * 0.8f);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * 0.875f);
        stepLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * 0.875f);
        done.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * 0.875f);
        stepEta.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * 0.75f);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(11f, sp * 0.7f));
        // The time column keeps its width while the digits change: no relayout per second
        time.setMinWidth((int) Math.ceil(time.getPaint().measureText("0:00")));
    }

    /**
     * Shows what runs. {@code commandText}: the foreground command (or its status), null with none;
     * {@code sinceMs}: when it started, 0 if unknown; {@code canBackground}: the daemon says it can move to the
     * background; {@code backgroundCount}: running background tasks.
     */
    void bind(@Nullable String commandText, long sinceMs, boolean canBackground, int backgroundCount) {
        bind(commandText, true, sinceMs, canBackground, backgroundCount);
    }

    /** Like {@link #bind(String, long, boolean, int)}; {@code code}: the text is the command (monospace), else a title. */
    void bind(@Nullable String commandText, boolean code, long sinceMs, boolean canBackground, int backgroundCount) {
        Typeface face = code ? Typeface.MONOSPACE : Typeface.DEFAULT;
        if (command.getTypeface() != face) command.setTypeface(face);
        command.setEllipsize(code ? TextUtils.TruncateAt.MIDDLE : TextUtils.TruncateAt.END);
        boolean foreground = commandText != null;
        boolean background = backgroundCount > 0;
        hasRun = foreground || background;
        if (!hasRun) {
            showFlags(false, false, false);
            refreshStep();
            refreshVisibility();
            return;
        }
        this.sinceMs = sinceMs;
        if (foreground && !commandText.contentEquals(command.getText())) command.setText(commandText);
        if (background) {
            String count = String.valueOf(backgroundCount);
            if (!count.contentEquals(badge.getText())) badge.setText(count);
            String desc = backgroundDescription(backgroundCount);
            if (!desc.contentEquals(pill.getContentDescription() == null ? "" : pill.getContentDescription())) {
                pill.setContentDescription(desc);
            }
            String shortText = backgroundLabel(backgroundCount);
            if (!foreground && !shortText.contentEquals(label.getText())) label.setText(shortText);
        }
        showFlags(foreground, foreground && canBackground, background);
        refreshStep();
        if (!suppressed && getVisibility() != VISIBLE) setVisibility(VISIBLE);
        if (foreground) {
            refreshTime();
            startTicking();
        } else {
            stopTicking();
        }
    }

    /** {@code 3 running in the background}. */
    @NonNull
    static String backgroundDescription(int count) {
        return count + " running in the background";
    }

    /** {@code 3 in background}: the muted label of the status row. */
    @NonNull
    static String backgroundLabel(int count) {
        return count + " in background";
    }

    /** The running background tasks: shells, monitors and agents together. */
    static int count(@NonNull List<ChatModels.Task> tasks) {
        return ChatActivityFormat.running(tasks);
    }

    private boolean foregroundShown;

    private void showFlags(boolean foreground, boolean canBackground, boolean background) {
        foregroundShown = foreground;
        backgroundShown = background;
        setShown(dots, foreground);
        setShown(command, foreground);
        setShown(time, foreground && sinceMs > 0);
        setShown(done, !foreground && stepProgress == null && donePaneId != null);
        // The pill says how many run; how a panel ended is said nowhere else
        setShown(label, !foreground && background && stepProgress == null && donePaneId == null);
        setShown(backgroundBtn, canBackground);
        setShown(pill, background);
    }

    private static void setShown(@NonNull View v, boolean shown) {
        int visibility = shown ? VISIBLE : GONE;
        if (v.getVisibility() != visibility) v.setVisibility(visibility);
    }

    private boolean backgroundShown;

    // ---- The current step of a progress panel

    /**
     * The progress panel whose running step the left part shows while no command runs: its pane id and steps.
     * Null, or a panel without a running step, shows nothing. Cheap when nothing changed.
     */
    void bindStep(@Nullable String paneId, @Nullable ChatModels.PanelProgress progress) {
        bindStep(paneId, progress, false);
    }

    /** As above; {@code armed}: a long press armed closing the step's panel. */
    void bindStep(@Nullable String paneId, @Nullable ChatModels.PanelProgress progress, boolean armed) {
        ChatModels.PanelProgress p = progress != null && progress.current >= 0
            && progress.current < progress.steps.size() ? progress : null;
        String id = p == null ? null : paneId;
        boolean arm = id != null && armed;
        boolean same = java.util.Objects.equals(id, stepPaneId) && java.util.Objects.equals(p, stepProgress)
            && arm == stepArmed;
        if (same) return;
        stepPaneId = id;
        stepProgress = p;
        stepArmed = arm;
        showFlags(foregroundShown, backButtonShown(), backgroundShown);
        refreshStep();
        refreshVisibility();
    }

    /**
     * The finished panel the left part names while no command and no step runs; null with none. {@code armed}: a
     * long press armed closing it.
     */
    void bindDone(@Nullable ChatModels.Panel p, boolean armed) {
        String text = p == null ? "" : armed ? CLOSE_STEP_TEXT : ChatPanels.doneText(p);
        boolean bad = armed || p != null && ChatPanels.isFailed(p);
        String shown = p == null ? "" : armed ? text : (bad ? "\u2717 " : "\u2713 ") + text;
        String id = p == null ? null : p.paneId;
        if (java.util.Objects.equals(id, donePaneId) && shown.contentEquals(done.getText())) return;
        donePaneId = id;
        if (p != null) {
            android.text.SpannableString line = new android.text.SpannableString(shown);
            int color = bad ? (darkSurface ? 0xFFFF8A8A : 0xFFB3261E) : darkSurface ? 0xFF8FC79A : 0xFF2E7D3A;
            line.setSpan(new android.text.style.ForegroundColorSpan(color), 0, armed ? shown.length() : 1,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            done.setText(line);
            done.setContentDescription(armed ? "Remove panel " + p.title + ", tap again to confirm" : text);
        }
        showFlags(foregroundShown, backButtonShown(), backgroundShown);
        refreshVisibility();
    }

    /** The finished panel's line as shown, empty while hidden. */
    @NonNull
    String doneText() {
        return done.getVisibility() == VISIBLE ? done.getText().toString() : "";
    }

    @NonNull
    View doneView() {
        return done;
    }

    private boolean backButtonShown() {
        return backgroundBtn.getVisibility() == VISIBLE;
    }

    /** Fills the step line, its time left and the bar from the bound progress; writes only what changed. */
    private void refreshStep() {
        ChatModels.PanelProgress p = stepProgress;
        boolean show = p != null && !foregroundShown;
        setShown(stepBox, show);
        if (!show) {
            stopStepTicking();
            return;
        }
        ChatModels.PanelProgress.Step cur = p.steps.get(p.current);
        String name = cur.label.isEmpty() ? "Step " + (p.current + 1) : cur.label;
        String shown = stepArmed ? CLOSE_STEP_TEXT : name;
        if (!shown.contentEquals(stepLabel.getText())) stepLabel.setText(shown);
        stepLabel.setTextColor(stepArmed ? (darkSurface ? 0xFFFF8A8A : 0xFFB3261E) : stepFg);
        long eta = p.etaSeconds(System.currentTimeMillis() / 1000);
        String etaText = !stepArmed && eta >= MIN_ETA_SECS ? etaShort(eta) : "";
        if (!etaText.equals(shownStepEta)) {
            shownStepEta = etaText;
            stepEta.setText(etaText);
            setShown(stepEta, !etaText.isEmpty());
        }
        int total = p.steps.size();
        int finished = p.finishedCount();
        if (finished != shownFinished || total != shownTotal) {
            shownFinished = finished;
            shownTotal = total;
            stepBar.setWeightSum(Math.max(1, total));
            ((LinearLayout.LayoutParams) stepFill.getLayoutParams()).weight = finished;
            ((LinearLayout.LayoutParams) stepRest.getLayoutParams()).weight = Math.max(0, total - finished);
            stepBar.requestLayout();
        }
        String desc = stepArmed ? "Remove the progress panel, tap again to confirm"
            : stepDescription(p.current + 1, total, name, eta >= MIN_ETA_SECS ? eta : -1);
        if (!desc.contentEquals(stepBox.getContentDescription() == null ? "" : stepBox.getContentDescription())) {
            stepBox.setContentDescription(desc);
        }
        startStepTicking();
    }

    /** {@code ~5 min left}: the muted time left of the step line. */
    @NonNull
    static String etaShort(long secs) {
        if (secs < 60) return "~" + secs + " s left";
        if (secs < 3600) return "~" + Math.max(1, (secs + 30) / 60) + " min left";
        long mins = (secs + 30) / 60;
        return "~" + mins / 60 + " h " + mins % 60 + " min left";
    }

    /** {@code Step 3 of 5, Evaluate importer, about 5 minutes left}: what a screen reader says. */
    @NonNull
    static String stepDescription(int step, int total, @NonNull String label, long etaSecs) {
        StringBuilder b = new StringBuilder("Step ").append(step).append(" of ").append(total);
        if (!label.isEmpty()) b.append(", ").append(label);
        if (etaSecs >= 0) {
            b.append(", about ");
            if (etaSecs < 60) {
                b.append(etaSecs).append(etaSecs == 1 ? " second" : " seconds");
            } else if (etaSecs < 3600) {
                long m = Math.max(1, (etaSecs + 30) / 60);
                b.append(m).append(m == 1 ? " minute" : " minutes");
            } else {
                long m = (etaSecs + 30) / 60;
                b.append(m / 60).append(m / 60 == 1 ? " hour " : " hours ").append(m % 60).append(" minutes");
            }
            b.append(" left");
        }
        return b.toString();
    }

    private boolean mayStepTick() {
        return stepBox.getVisibility() == VISIBLE && isShown() && isAttachedToWindow()
            && getWindowVisibility() == VISIBLE;
    }

    private void scheduleStep() {
        if (stepTicking || !mayStepTick()) return;
        stepTicking = true;
        postDelayed(stepTick, STEP_REFRESH_MS);
    }

    private void startStepTicking() {
        stopStepTicking();
        scheduleStep();
    }

    private void stopStepTicking() {
        removeCallbacks(stepTick);
        stepTicking = false;
    }

    /** The step line: the label ellipsizes first, the time left always stays whole at its end. */
    private static final class StepLine extends LinearLayout {
        TextView label;
        TextView eta;

        StepLine(@NonNull Context context) {
            super(context);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED && label != null && eta != null) {
                int used = 0;
                if (eta.getVisibility() != GONE) {
                    eta.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                    used = eta.getMeasuredWidth() + ((MarginLayoutParams) eta.getLayoutParams()).getMarginStart();
                }
                int max = Math.max(0, MeasureSpec.getSize(widthSpec) - used);
                if (label.getMaxWidth() != max) label.setMaxWidth(max);
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }

    // ---- State for tests

    /** The current step's label as shown, empty while the step line is hidden. */
    @NonNull
    String stepText() {
        return stepBox.getVisibility() == VISIBLE ? stepLabel.getText().toString() : "";
    }

    /** The time left as shown ({@code ~5 min left}), empty while hidden. */
    @NonNull
    String stepEtaText() {
        return stepBox.getVisibility() == VISIBLE && stepEta.getVisibility() == VISIBLE
            ? stepEta.getText().toString() : "";
    }

    boolean showsStep() {
        return stepBox.getVisibility() == VISIBLE;
    }

    /** The bar's fill: finished steps over all, 0 while hidden. */
    float stepBarFraction() {
        if (stepBox.getVisibility() != VISIBLE || shownTotal <= 0) return 0f;
        return shownFinished / (float) shownTotal;
    }

    @NonNull
    View stepView() {
        return stepBox;
    }

    boolean isStepTicking() {
        return stepTicking;
    }

    /** The foreground command as shown. */
    @NonNull
    String commandText() {
        return command.getText().toString();
    }

    /** The elapsed time as shown ({@code 1:43}), empty while there is none. */
    @NonNull
    String timeText() {
        return time.getVisibility() == VISIBLE ? time.getText().toString() : "";
    }

    boolean showsBackgroundButton() {
        return backgroundBtn.getVisibility() == VISIBLE;
    }

    boolean showsPill() {
        return pill.getVisibility() == VISIBLE;
    }

    @NonNull
    TextView timeView() {
        return time;
    }

    boolean isTicking() {
        return ticking;
    }

    @NonNull
    View backgroundButton() {
        return backgroundBtn;
    }

    @NonNull
    View pill() {
        return pill;
    }

    View label() {
        return label;
    }

    View commandView() {
        return command;
    }

    @NonNull
    String badgeText() {
        return badge.getText().toString();
    }

    @NonNull
    String labelText() {
        return label.getVisibility() == VISIBLE ? label.getText().toString() : "";
    }

    // ---- The once-a-second time

    private void refreshTime() {
        if (sinceMs <= 0) {
            setShown(time, false);
            return;
        }
        setShown(time, command.getVisibility() == VISIBLE);
        String next = ChatWorkingIndicator.elapsed(System.currentTimeMillis() - sinceMs);
        if (next.equals(shownTime)) return;
        shownTime = next;
        time.setText(next);
    }

    private boolean mayTick() {
        return isShown() && isAttachedToWindow() && getWindowVisibility() == VISIBLE
            && command.getVisibility() == VISIBLE && sinceMs > 0;
    }

    private void schedule() {
        if (ticking || !mayTick()) return;
        ticking = true;
        postDelayed(tick, 1000);
    }

    private void startTicking() {
        stopTicking();
        schedule();
    }

    private void stopTicking() {
        removeCallbacks(tick);
        ticking = false;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (command.getVisibility() == VISIBLE) {
            refreshTime();
            startTicking();
        }
        if (stepBox.getVisibility() == VISIBLE) {
            refreshStep();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopTicking();
        stopStepTicking();
        if (stepSwipe != null) stepSwipe.reset(stepBox);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE && command.getVisibility() == VISIBLE) {
            refreshTime();
            startTicking();
        } else {
            stopTicking();
        }
        if (visibility == VISIBLE && stepBox.getVisibility() == VISIBLE) {
            refreshStep();
        } else {
            stopStepTicking();
        }
    }

    @Override
    protected void onVisibilityChanged(@NonNull View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (visibility != VISIBLE) {
            stopTicking();
            stopStepTicking();
        } else {
            if (command.getVisibility() == VISIBLE) startTicking();
            if (stepBox.getVisibility() == VISIBLE) startStepTicking();
        }
    }

    /**
     * A horizontal swipe on the step line (either way) moves it with the finger and fades it; released past
     * {@link #SWIPE_FRACTION} of its width, or flung, it springs back and arms closing the panel exactly like the
     * long press ({@link Listener#onCloseStep}). A shorter swipe only springs back. The gesture is claimed once
     * horizontal movement clearly dominates and passes the touch slop, so the tap, the long press and the
     * conversation's vertical scrolling are untouched.
     */
    private final class StepSwipe implements View.OnTouchListener {
        private final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        private final float flingPx = 600f * getResources().getDisplayMetrics().density;
        private float downX;
        private float downY;
        private boolean swiping;
        @Nullable private VelocityTracker tracker;

        @Override public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    swiping = false;
                    downX = e.getX();
                    downY = e.getY();
                    recycle();
                    tracker = VelocityTracker.obtain();
                    tracker.addMovement(e);
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    if (tracker != null) tracker.addMovement(e);
                    float dx = e.getX() - downX;
                    float dy = e.getY() - downY;
                    if (!swiping) {
                        if (Math.abs(dx) <= slop || Math.abs(dx) < 2f * Math.abs(dy)) return false;
                        swiping = true;
                        v.cancelLongPress();
                        v.setPressed(false);
                        if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    v.animate().cancel();
                    v.setTranslationX(dx);
                    v.setAlpha(1f - 0.7f * Math.min(1f, Math.abs(dx) / Math.max(1f, v.getWidth())));
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    boolean was = swiping;
                    swiping = false;
                    if (!was) {
                        recycle();
                        return false;
                    }
                    float dx = e.getX() - downX;
                    float vx = 0f;
                    if (tracker != null) {
                        tracker.addMovement(e);
                        tracker.computeCurrentVelocity(1000);
                        vx = tracker.getXVelocity();
                    }
                    recycle();
                    boolean arm = e.getActionMasked() == MotionEvent.ACTION_UP
                        && (Math.abs(dx) >= SWIPE_FRACTION * v.getWidth()
                            || (Math.abs(vx) >= flingPx && vx * dx > 0f));
                    springBack(v);
                    if (arm && listener != null && stepPaneId != null) listener.onCloseStep(stepPaneId);
                    return true;
                }
                default:
                    return false;
            }
        }

        private void recycle() {
            if (tracker != null) {
                tracker.recycle();
                tracker = null;
            }
        }

        void reset(View v) {
            swiping = false;
            recycle();
            v.animate().cancel();
            v.setTranslationX(0f);
            v.setAlpha(1f);
        }
    }

    private static final float SWIPE_FRACTION = 0.35f;

    private void springBack(@NonNull View v) {
        v.animate().translationX(0f).alpha(1f).setDuration(160).start();
    }

    private int dp(int v) {
        return Math.round(v * getContext().getResources().getDisplayMetrics().density);
    }
}
