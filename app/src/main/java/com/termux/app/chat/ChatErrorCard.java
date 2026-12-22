package com.termux.app.chat;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.termux.R;

import java.util.Locale;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An agent's API or provider error in the conversation: a red card with a warning icon, a short title ("Server
 * error · 500") and the message, or an amber one while the agent retries. The daemon sends such an error as a
 * system item with status {@code error} or {@code retrying} (see "Errors" in tmux-harness' design); the code and
 * the HTTP status are the agent's own words, the card only makes them readable.
 */
final class ChatErrorCard {

    /** The message shows this many lines until it is tapped. */
    static final int COLLAPSED_LINES = 6;

    private static final Pattern API_ERROR_PREFIX = Pattern.compile("^\\s*API Error:?\\s*", Pattern.CASE_INSENSITIVE);
    private static final Pattern LEADING_STATUS = Pattern.compile("^(\\d{3})\\b[:\\s-]*");

    private ChatErrorCard() {
    }

    /** The two lines of a card: its title and the message below it (empty when there is none). */
    static final class Text {
        @NonNull final String title;
        @NonNull final String body;

        Text(@NonNull String title, @NonNull String body) {
            this.title = title;
            this.body = body;
        }
    }

    /**
     * Derives the card's wording. An error says what class it is ("Server error", "Rate limit") from its code and
     * adds the HTTP status when it is an error status; a retry notice reads "Retrying" with its attempt. The
     * leading "API Error: 500" of Claude's text moves into the title.
     */
    @NonNull
    static Text textOf(@Nullable String code, int httpStatus, @NonNull String rawText, boolean retrying) {
        String text = rawText.trim();
        if (retrying) {
            String[] tb = ChatNoticeCard.retryTitleAndBody(text);
            if (tb != null) return new Text(tb[0], tb[1]);
            return new Text("Retrying", text);
        }
        boolean apiError = false;
        Matcher prefix = API_ERROR_PREFIX.matcher(text);
        if (prefix.find()) {
            apiError = true;
            text = text.substring(prefix.end());
        }
        int status = httpStatus;
        Matcher lead = LEADING_STATUS.matcher(text);
        if (lead.find()) {
            int fromText = Integer.parseInt(lead.group(1));
            if (fromText >= 400 && fromText < 600 && (status == 0 || status == fromText)) {
                status = fromText;
                text = text.substring(lead.end());
            }
        }
        if (isUsageLimit(code, text)) {
            // A used-up plan, not a burst of requests: the status says nothing the user can act on
            return new Text("Usage limit reached", code != null && text.trim().equalsIgnoreCase(code) ? "" : text.trim());
        }
        String base = baseTitle(code);
        if (base == null) base = apiError || code != null ? "API error" : "Error";
        String title = status >= 400 ? base + " · " + status : base;
        // A message that only repeats the code says nothing more than the title
        String body = text.trim();
        if (code != null && body.equalsIgnoreCase(code)) body = "";
        return new Text(title, body);
    }

    /** "You've hit your 5-hour limit", as opposed to a rate limit that is over in seconds. */
    private static final Pattern LIMIT_HIT =
        Pattern.compile("\\b(hit|reached)\\s+your\\b[^.\\n]*\\blimit\\b", Pattern.CASE_INSENSITIVE);

    /** Whether the error says that the agent's usage limit is reached. Claude reports that as a rate limit. */
    static boolean isUsageLimit(@Nullable String code, @NonNull String text) {
        if (code == null) return false;
        switch (code) {
            case "usage_limit_exceeded":
            case "session_budget_exceeded":
                return true;
            case "rate_limit":
            case "rate_limit_exceeded":
                return LIMIT_HIT.matcher(text).find();
            default:
                return false;
        }
    }

    /** What the code stands for, or null when it says nothing ("unknown", "other", none). */
    @Nullable
    static String baseTitle(@Nullable String code) {
        if (code == null) return null;
        switch (code) {
            case "server_error":
            case "internal_server_error":
            case "provider.internal":
                return "Server error";
            case "rate_limit":
            case "rate_limit_exceeded":
                return "Rate limit";
            case "authentication_failed":
            case "unauthorized":
                return "Authentication failed";
            case "oauth_org_not_allowed":
                return "Organization not allowed";
            case "billing_error":
                return "Billing error";
            case "invalid_request":
            case "bad_request":
                return "Invalid request";
            case "max_output_tokens":
                return "Output limit reached";
            case "model_not_found":
                return "Model not found";
            case "server_overloaded":
                return "Server overloaded";
            case "context_window_exceeded":
                return "Context window full";
            case "usage_limit_exceeded":
            case "session_budget_exceeded":
                return "Usage limit reached";
            case "provider.free-limit":
                return "Free limit reached";
            case "provider.transport":
            case "http_connection_failed":
            case "response_stream_connection_failed":
            case "response_stream_disconnected":
                return "Connection error";
            case "response_too_many_failed_attempts":
                return "Retries exhausted";
            case "unknown":
            case "other":
            case "api_error":
                return null;
            default:
                return humanize(code);
        }
    }

    /** "spend_limit.hit-today" as "Spend limit hit today". */
    @NonNull
    static String humanize(@NonNull String code) {
        String words = code.replaceAll("[._\\-]+", " ").trim();
        if (words.isEmpty()) return "API error";
        return words.substring(0, 1).toUpperCase(Locale.ROOT) + words.substring(1).toLowerCase(Locale.ROOT);
    }

    /**
     * Fills {@code root} (the row of the conversation) with the card of {@code item}.
     *
     * @param surface the chat's background, which the tint is blended into
     * @param fg      the text colour of the chat
     * @param linkify makes the links of the message tappable
     */
    static void bind(@NonNull Context context, @NonNull LinearLayout root, @NonNull ChatModels.Item item,
                     float fontSizeSp, int surface, int fg, @Nullable Typeface proseTypeface,
                     @NonNull Function<CharSequence, CharSequence> linkify) {
        boolean retrying = "retrying".equals(item.status);
        Text text = textOf(item.errorCode, item.httpStatus, item.text, retrying);
        int tone = retrying ? ChatNoticeCard.WARNING_COLOR : ChatNoticeCard.ERROR_COLOR;
        boolean dark = ColorUtils.calculateLuminance(surface) < 0.5;
        float density = context.getResources().getDisplayMetrics().density;

        root.setGravity(Gravity.START);
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.TOP);
        card.setPadding(dp(density, 14), dp(density, 12), dp(density, 14), dp(density, 12));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(density, 18));
        bg.setColor(ColorUtils.blendARGB(surface, tone, dark ? 0.16f : 0.12f));
        bg.setStroke(dp(density, 1), ColorUtils.setAlphaComponent(tone, dark ? 0x55 : 0x66));
        card.setBackground(bg);

        ImageView icon = new ImageView(context);
        icon.setImageResource(R.drawable.ui_ic_warning);
        icon.setImageTintList(ColorStateList.valueOf(tone));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(density, 22), dp(density, 22));
        iconLp.topMargin = dp(density, 1);
        iconLp.setMarginEnd(dp(density, 12));
        card.addView(icon, iconLp);

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(context);
        title.setText(text.title);
        title.setTextColor(fg);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setTextSize(Math.max(15f, fontSizeSp * 0.95f));
        texts.addView(title);

        if (!text.body.isEmpty()) {
            TextView body = new TextView(context);
            CharSequence shown = linkify.apply(text.body);
            body.setText(shown);
            body.setTextColor(ColorUtils.setAlphaComponent(fg, 0xCC));
            body.setTextSize(Math.max(14f, fontSizeSp * 0.85f));
            body.setLineSpacing(0f, 1.15f);
            if (proseTypeface != null) body.setTypeface(proseTypeface);
            body.setMaxLines(COLLAPSED_LINES);
            body.setEllipsize(TextUtils.TruncateAt.END);
            body.setTextIsSelectable(true);
            body.setMovementMethod(LinkMovementMethod.getInstance());
            // A tap folds the message open and shut; a link or a long press keeps its own meaning
            View.OnClickListener toggle = v -> {
                boolean open = body.getMaxLines() == Integer.MAX_VALUE;
                body.setMaxLines(open ? COLLAPSED_LINES : Integer.MAX_VALUE);
                body.setEllipsize(open ? TextUtils.TruncateAt.END : null);
            };
            body.setOnClickListener(toggle);
            card.setOnClickListener(toggle);
            LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bodyLp.topMargin = dp(density, 2);
            texts.addView(body, bodyLp);
        }
        card.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(card, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private static int dp(float density, int v) {
        return Math.round(v * density);
    }
}
