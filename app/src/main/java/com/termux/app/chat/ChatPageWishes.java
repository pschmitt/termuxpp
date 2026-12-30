package com.termux.app.chat;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;

import dev.pschmitt.termux.shared.termux.settings.properties.TerminalGestureAction;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxSharedProperties;

/**
 * What the settings say of the page's look and ways, for {@code lib/wishes.svelte.ts}. The page ignores what it does
 * not know, and keeps what the user changed in it until one of these changes.
 */
final class ChatPageWishes {
    private final JSONObject all = new JSONObject();

    private ChatPageWishes() {
    }

    @NonNull
    static String of(@NonNull Context context, @NonNull TermuxSharedProperties settings) {
        try {
            return new ChatPageWishes()
                .look(settings.getChatFontSize(), settings.getChatComposerLayout(), settings.getChatAccentColor(),
                    settings.getChatUserBubbleColor(), settings.getChatUserTextColor())
                .font("font", settings.getChatFont(), ChatPageFont.of(context, settings.getChatFont()), "sans")
                .font("panelFont", settings.getChatPanelFont(), ChatPageFont.of(context, settings.getChatPanelFont()), "mono")
                .panels(settings.getChatPanelLayout(), settings.getChatPanelFontSize())
                .reading(settings.isChatLongAnswersFromStart(), settings.getChatScrollToBottomButton(),
                    settings.getChatLastPromptButton())
                .swipes(settings.getChatSwipeAction(false), settings.getChatSwipeAction(true))
                .cleanPhotos(settings.isChatUploadsStripLocation())
                .agents(settings.getChatAgentsJson())
                .toString();
        } catch (JSONException e) {
            return "{}";
        }
    }

    static ChatPageWishes start() throws JSONException {
        return new ChatPageWishes();
    }

    ChatPageWishes look(float fontSizeSp, @NonNull String composer, @Nullable Integer accent, @Nullable Integer bubble,
                        @Nullable Integer bubbleText) throws JSONException {
        all.put("theme", "termuxpp");
        all.put("textSize", Math.round(fontSizeSp / TermuxPropertyConstants.DEFAULT_CHAT_FONT_SIZE * 100));
        all.put("promptBox", composer);
        all.put("accent", color(accent));
        all.put("bubble", color(bubble != null ? bubble : accent));
        all.put("bubbleText", color(bubbleText));
        return this;
    }

    /** With a file of the phone the page asks for it, see {@link ChatPageFont}. */
    ChatPageWishes font(@NonNull String key, @Nullable String spec, @Nullable ChatPageFont file, @NonNull String usual)
        throws JSONException {
        String kind = spec == null ? "" : spec.trim().toLowerCase(Locale.ROOT);
        if (file != null) all.put(key, "own").put(key + "Tag", file.tag);
        else if (kind.equals("serif")) all.put(key, "serif");
        else if (kind.equals("mono") || kind.equals("monospace") || kind.equals("terminal")) all.put(key, "mono");
        else if (kind.equals("sans") || kind.equals("sans-serif") || kind.equals("default")) all.put(key, "sans");
        else all.put(key, usual);
        return this;
    }

    ChatPageWishes panels(@NonNull String layout, float fontSizeSp) throws JSONException {
        // The two others differ in their controls only: one is a pill over the panel, one a sheet that is pulled up
        all.put("panelPlace", layout.equals(TermuxPropertyConstants.CHAT_PANEL_LAYOUT_FLOATING) ? "tabs"
            : layout.equals(TermuxPropertyConstants.CHAT_PANEL_LAYOUT_READING) ? "sheet" : layout);
        all.put("panelSize", fontSizeSp == TermuxPropertyConstants.DEFAULT_CHAT_PANEL_FONT_SIZE ? JSONObject.NULL : fontSizeSp);
        return this;
    }

    ChatPageWishes reading(boolean answersFromStart, @NonNull String latestButton, @NonNull String promptButton)
        throws JSONException {
        all.put("answersFromStart", answersFromStart);
        all.put("latestButton", latestButton);
        all.put("promptButton", promptButton);
        return this;
    }

    ChatPageWishes swipes(@NonNull TerminalGestureAction left, @NonNull TerminalGestureAction right) throws JSONException {
        all.put("swipeLeft", swipe(left));
        all.put("swipeRight", swipe(right));
        // For pages from before these two
        all.put("swipeSides", left == TerminalGestureAction.NEXT_CONVERSATION
            || right == TerminalGestureAction.PREVIOUS_CONVERSATION);
        return this;
    }

    /** What the page does not do itself comes back to the app. */
    @NonNull
    private static String swipe(@NonNull TerminalGestureAction action) {
        switch (action) {
            case NEXT_CONVERSATION:
                return "next";
            case PREVIOUS_CONVERSATION:
                return "previous";
            case NONE:
                return "off";
            default:
                return "app";
        }
    }

    ChatPageWishes cleanPhotos(boolean strip) throws JSONException {
        all.put("cleanPhotos", strip);
        return this;
    }

    ChatPageWishes agents(@Nullable String json) throws JSONException {
        JSONArray agents;
        try {
            agents = json == null ? new JSONArray() : new JSONArray(json);
        } catch (JSONException e) {
            agents = new JSONArray();
        }
        all.put("agents", agents);
        return this;
    }

    @NonNull
    private static Object color(@Nullable Integer color) {
        return color == null ? JSONObject.NULL : String.format(Locale.ROOT, "#%06x", color & 0xffffff);
    }

    @NonNull
    @Override
    public String toString() {
        return all.toString();
    }
}
