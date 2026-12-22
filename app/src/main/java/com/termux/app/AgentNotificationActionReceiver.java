package com.termux.app;

import android.app.NotificationManager;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.app.chat.ChatClient;
import com.termux.app.chat.ChatModels;

import dev.pschmitt.termux.shared.notification.NotificationUtils;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.Collections;

/**
 * Handles inline {@link RemoteInput} replies, quick-option buttons, and dismiss taps
 * from {@link AgentLiveNotification} without opening the app.
 */
public final class AgentNotificationActionReceiver extends BroadcastReceiver {
    public static final String ACTION_REPLY = "dev.pschmitt.termux.app.ACTION_AGENT_REPLY";
    public static final String ACTION_OPTION = "dev.pschmitt.termux.app.ACTION_AGENT_OPTION";
    public static final String ACTION_DISMISS = "dev.pschmitt.termux.app.ACTION_AGENT_DISMISS";

    public static final String KEY_REPLY_TEXT = "agent_reply_text";
    public static final String EXTRA_TERMINAL = "terminal";
    public static final String EXTRA_WINDOW_ID = "window_id";
    public static final String EXTRA_WINDOW_NAME = "window_name";
    public static final String EXTRA_SESSION_ID = "session_id";
    public static final String EXTRA_AGENT = "agent";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_STATE = "state";
    public static final String EXTRA_CHAT_URL = "chat_url";
    public static final String EXTRA_CHAT_TOKEN = "chat_token";
    public static final String EXTRA_OPTION_ACTION = "option_action";
    public static final String EXTRA_OPTION_VALUE = "option_value";
    /** The dialog the option answers ({@link ChatModels.QuickOption#dialogId}), if any. */
    public static final String EXTRA_OPTION_DIALOG = "option_dialog";
    /** Set by the notification of a daemon event: the tag to withdraw, instead of flipping the Live Update. */
    public static final String EXTRA_NOTIFICATION_TAG = "notification_tag";
    private static final int AGENT_NOTIFICATION_ID = 1341;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        String terminal = intent.getStringExtra(EXTRA_TERMINAL);
        String windowId = intent.getStringExtra(EXTRA_WINDOW_ID);
        String windowName = intent.getStringExtra(EXTRA_WINDOW_NAME);
        String sessionId = intent.getStringExtra(EXTRA_SESSION_ID);
        String agent = intent.getStringExtra(EXTRA_AGENT);
        String title = intent.getStringExtra(EXTRA_TITLE);
        String chatUrl = intent.getStringExtra(EXTRA_CHAT_URL);
        String chatToken = intent.getStringExtra(EXTRA_CHAT_TOKEN);

        if (ACTION_DISMISS.equals(action)) {
            AgentLiveNotification.markDismissed(terminal, windowId, intent.getStringExtra(EXTRA_STATE));
            NotificationManager manager = NotificationUtils.getNotificationManager(context);
            if (manager != null) manager.cancel(AgentLiveNotification.NOTIFICATION_ID);
            return;
        }

        String notificationTag = intent.getStringExtra(EXTRA_NOTIFICATION_TAG);
        if (ACTION_OPTION.equals(action) && notificationTag != null) {
            String optAction = intent.getStringExtra(EXTRA_OPTION_ACTION);
            String optValue = intent.getStringExtra(EXTRA_OPTION_VALUE);
            if (optValue == null || optValue.isEmpty() || sessionId == null || sessionId.isEmpty()) return;
            NotificationManager manager = NotificationUtils.getNotificationManager(context);
            if (manager != null) manager.cancel(notificationTag, AGENT_NOTIFICATION_ID);
            String url = (chatUrl == null || chatUrl.trim().isEmpty()) ? "http://127.0.0.1:7502" : chatUrl.trim();
            dispatchToSession(new ChatClient(url, chatToken), sessionId, optAction != null ? optAction : "send",
                optValue, intent.getStringExtra(EXTRA_OPTION_DIALOG), goAsync());
            return;
        }

        if (ACTION_REPLY.equals(action)) {
            Bundle results = RemoteInput.getResultsFromIntent(intent);
            CharSequence raw = results != null ? results.getCharSequence(KEY_REPLY_TEXT) : null;
            String text = raw != null ? raw.toString().trim() : "";
            if (text.isEmpty()) return;
            deliverAndUpdate(context, terminal, windowId, windowName, sessionId, agent, title,
                chatUrl, chatToken, "send", text, null);
        } else if (ACTION_OPTION.equals(action)) {
            String optAction = intent.getStringExtra(EXTRA_OPTION_ACTION);
            String optValue = intent.getStringExtra(EXTRA_OPTION_VALUE);
            if (optValue == null || optValue.isEmpty()) return;
            deliverAndUpdate(context, terminal, windowId, windowName, sessionId, agent, title,
                chatUrl, chatToken, optAction != null ? optAction : "send", optValue,
                intent.getStringExtra(EXTRA_OPTION_DIALOG));
        }
    }

    private void deliverAndUpdate(@NonNull Context context, @Nullable String terminal, @Nullable String windowId,
                                  @Nullable String windowName, @Nullable String sessionId, @Nullable String agent,
                                  @Nullable String title, @Nullable String chatUrl, @Nullable String chatToken,
                                  @NonNull String kind, @NonNull String value, @Nullable String dialogId) {
        // Optimistically flip the Live Update chip to Working immediately (also clears RemoteInput spinner).
        AgentLiveNotification.postOptimisticReply(
            context,
            terminal != null ? terminal : "",
            windowId != null ? windowId : "",
            windowName != null ? windowName : "agent",
            sessionId,
            agent != null ? agent : "agent",
            title,
            AgentNotificationContent.ACTION_ANSWERS.equals(kind) ? "answered" : value,
            chatUrl,
            chatToken
        );

        PendingResult pendingResult = goAsync();
        String url = (chatUrl == null || chatUrl.trim().isEmpty()) ? "http://127.0.0.1:7502" : chatUrl.trim();
        ChatClient client = new ChatClient(url, chatToken);

        if (sessionId != null && !sessionId.isEmpty()) {
            dispatchToSession(client, sessionId, kind, value, dialogId, pendingResult);
        } else if (windowId != null && !windowId.isEmpty()) {
            client.locateSession(windowId, new ChatClient.Callback<ChatModels.Session>() {
                @Override
                public void onSuccess(ChatModels.Session session) {
                    dispatchToSession(client, session.id, kind, value, dialogId, pendingResult);
                }

                @Override
                public void onError(@NonNull String message) {
                    pendingResult.finish();
                }
            });
        } else {
            pendingResult.finish();
        }
    }

    private static void dispatchToSession(@NonNull ChatClient client, @NonNull String sessionId,
                                          @NonNull String kind, @NonNull String value, @Nullable String dialogId,
                                          @NonNull PendingResult pendingResult) {
        send(client, sessionId, kind, value, dialogId, new ChatClient.Callback<Void>() {
            @Override public void onSuccess(Void result) { pendingResult.finish(); }
            @Override public void onError(@NonNull String message) { pendingResult.finish(); }
        });
    }

    /** Send the answer of a quick option ({@link ChatModels.QuickOption}: its action and value) to an agent. */
    static void send(@NonNull ChatClient client, @NonNull String sessionId, @NonNull String kind,
                     @NonNull String value, @Nullable String dialogId, @NonNull ChatClient.Callback<Void> callback) {
        if (AgentNotificationContent.ACTION_ANSWERS.equals(kind)) {
            JSONArray answers;
            try {
                answers = new JSONArray(value);
            } catch (JSONException e) {
                callback.onError("Invalid answer");
                return;
            }
            client.sendAnswers(sessionId, answers, dialogId, callback);
        } else if ("respond".equals(kind)) {
            client.sendResponse(sessionId, value, null, dialogId, callback);
        } else {
            client.sendMessage(sessionId, value, Collections.emptyList(), callback);
        }
    }
}
