package com.termux.app.chat;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.core.graphics.Insets;
import androidx.annotation.Nullable;

/** The Chat View as the rest of the app sees it, whichever {@code sessions.chat.engine} draws it. */
public interface ChatSurface {
    boolean isVisible();

    /** Its background, for what is around it: the system's bars. */
    @ColorInt
    int background();

    /** Whether it goes on under the system's bars; {@link #setBars} says how large they are. */
    default boolean reachesUnderBars() {
        return false;
    }

    default void setBars(@NonNull Insets bars) {
    }

    /** Whether it is on screen with the conversation of a pane of a host. */
    boolean shows(@Nullable String host, @NonNull String paneId);

    void toggle(@NonNull String url, @Nullable String token, @Nullable String activeWindowId);

    void showForSession(@NonNull String url, @Nullable String token, @Nullable String sessionId,
                        @Nullable String activeWindowId);

    void switchConversation(@NonNull String url, @Nullable String token, @Nullable String activeWindowId,
                            boolean forward);

    /** The Back button or gesture; {@code action}: what the setting says. */
    void back(@NonNull String action);

    void hideWithoutFocusing();

    /** A host connected, or lost its connection. */
    void onHostsChanged();

    void onHostConnected();

    /** The current terminal's host and pane became known. */
    void onCurrentPaneContextKnown();

    /** The user picked a tmux window. */
    void onWindowSelected(@NonNull String windowId);

    /** The terminal shows another session. */
    void onWindowChanged(@Nullable String activeWindowId);

    /** The conversation it is on, also while it is hidden. */
    @Nullable
    ChatModels.Session shownSession();

    void openConversation(@NonNull ChatModels.Session session);

    void newConversation();

    void openConversationsSheet(@Nullable String styleOverride);

    void receiveShare(@NonNull ChatShare share, @NonNull String url, @Nullable String token);

    void showNewConversation(@NonNull String url, @Nullable String token);

    void unshelve(@NonNull ChatShelf.Item item, @NonNull Runnable opened, @NonNull Runnable failed);

    void removeFromShelf(@NonNull ChatShelf.Item item);

    void destroy();
}
