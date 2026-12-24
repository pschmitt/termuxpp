package com.termux.app.chat;

import androidx.annotation.NonNull;

import org.json.JSONObject;

/** A stream to a daemon: a WebSocket of its own, or a channel of the one connection to a gateway. */
interface ChatSocket {
    interface Listener {
        void onOpen();
        void onText(@NonNull String text);
        void onClosed(@NonNull String reason);

        /** A message that was read already. */
        default void onObject(@NonNull JSONObject message) {
            onText(message.toString());
        }

        /** A binary message. */
        default void onBinary(@NonNull byte[] bytes) throws java.io.IOException { }
    }

    boolean isOpen();

    void sendText(@NonNull String text);

    void close();
}
