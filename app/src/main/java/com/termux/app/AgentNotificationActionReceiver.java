package com.termux.app;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.R;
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
    /** The labels and keys of the answers that a typed reply to a question can name. */
    public static final String EXTRA_CHOICES = "choices";
    public static final String EXTRA_CHOICE_KEYS = "choice_keys";
    /** Set by the notification of a daemon event: the tag to withdraw, instead of flipping the Live Update. */
    public static final String EXTRA_NOTIFICATION_TAG = "notification_tag";
    private static final int AGENT_NOTIFICATION_ID = 1341;
    private static final long SENT_SHOWN_MS = 1500;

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

        String kind;
        String value;
        String typed = "";
        if (ACTION_REPLY.equals(action)) {
            Bundle results = RemoteInput.getResultsFromIntent(intent);
            CharSequence raw = results != null ? results.getCharSequence(KEY_REPLY_TEXT) : null;
            value = raw != null ? raw.toString().trim() : "";
            if (value.isEmpty()) return;
            typed = value;
            String[] labels = intent.getStringArrayExtra(EXTRA_CHOICES);
            kind = labels != null ? AgentNotificationContent.ACTION_ANSWERS : "send";
            if (labels != null)
                value = AgentNotificationContent.answerFor(value, labels, intent.getStringArrayExtra(EXTRA_CHOICE_KEYS));
        } else if (ACTION_OPTION.equals(action)) {
            kind = intent.getStringExtra(EXTRA_OPTION_ACTION);
            if (kind == null) kind = "send";
            value = intent.getStringExtra(EXTRA_OPTION_VALUE);
            if (value == null || value.isEmpty()) return;
        } else {
            return;
        }
        String dialogId = intent.getStringExtra(EXTRA_OPTION_DIALOG);
        String notificationTag = intent.getStringExtra(EXTRA_NOTIFICATION_TAG);
        if (notificationTag == null) {
            deliverAndUpdate(context, terminal, windowId, windowName, sessionId, agent, title,
                chatUrl, chatToken, kind, value, dialogId);
            return;
        }
        if (sessionId == null || sessionId.isEmpty()) return;
        if (ACTION_REPLY.equals(action)) showSent(context, notificationTag, windowName, typed);
        else {
            NotificationManager manager = NotificationUtils.getNotificationManager(context);
            if (manager != null) manager.cancel(notificationTag, AGENT_NOTIFICATION_ID);
        }
        String url = (chatUrl == null || chatUrl.trim().isEmpty()) ? "http://127.0.0.1:7502" : chatUrl.trim();
        dispatchToSession(context, new ChatClient(url, chatToken), sessionId, kind, value, dialogId, goAsync());
    }

    /**
     * Android keeps a notification that was replied to, whatever cancels it, until the app posts it again. So
     * post what was sent, silently, and let that time out: unlike a delayed cancel, the timeout cannot hit a new
     * question that replaces it meanwhile. A cancel right after the post would still hit the old one, and Android
     * would bring that back: see {@link #isTimingOut}.
     */
    private static void showSent(@NonNull Context context, @NonNull String tag, @Nullable String title,
                                 @NonNull String typed) {
        NotificationManager manager = NotificationUtils.getNotificationManager(context);
        if (manager == null) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            manager.cancel(tag, AGENT_NOTIFICATION_ID);
            return;
        }
        TermuxService.setupAgentChannel(context);
        manager.notify(tag, AGENT_NOTIFICATION_ID,
            new Notification.Builder(context, TermuxService.AGENT_NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_service_notification)
                .setColor(0xFF607D8B)
                .setContentTitle(title)
                .setContentText(context.getString(R.string.notification_agent_sent, typed))
                .setOnlyAlertOnce(true)
                .setTimeoutAfter(SENT_SHOWN_MS)
                .build());
        sentTag = tag;
        sentAtMs = SystemClock.elapsedRealtime();
    }

    @Nullable private static String sentTag;
    private static long sentAtMs;

    /** Whether the notification {@code tag} shows what was sent and goes away by itself. Main thread. */
    static boolean isTimingOut(@NonNull String tag) {
        return tag.equals(sentTag) && SystemClock.elapsedRealtime() - sentAtMs < SENT_SHOWN_MS;
    }

    /** The notification {@code tag} is about to show something else. Main thread. */
    static void replaced(@NonNull String tag) {
        if (tag.equals(sentTag)) sentTag = null;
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
            dispatchToSession(context, client, sessionId, kind, value, dialogId, pendingResult);
        } else if (windowId != null && !windowId.isEmpty()) {
            client.locateSession(windowId, new ChatClient.Callback<ChatModels.Session>() {
                @Override
                public void onSuccess(ChatModels.Session session) {
                    dispatchToSession(context, client, session.id, kind, value, dialogId, pendingResult);
                }

                @Override
                public void onError(@NonNull String message) {
                    failed(context, null, message);
                    pendingResult.finish();
                }
            });
        } else {
            pendingResult.finish();
        }
    }

    private static void dispatchToSession(@NonNull Context context, @NonNull ChatClient client, @NonNull String sessionId,
                                          @NonNull String kind, @NonNull String value, @Nullable String dialogId,
                                          @NonNull PendingResult pendingResult) {
        send(client, sessionId, kind, value, dialogId, new ChatClient.Callback<Void>() {
            @Override public void onSuccess(Void result) { pendingResult.finish(); }
            @Override
            public void onError(@NonNull String message) {
                failed(context, sessionId, message);
                pendingResult.finish();
            }
        });
    }

    /** The answer did not reach the agent: say so, with the way to the conversation. */
    private static void failed(@NonNull Context context, @Nullable String sessionId, @NonNull String message) {
        AgentLiveNotification.restore();
        NotificationManager manager = NotificationUtils.getNotificationManager(context);
        if (manager == null) return;
        TermuxService.setupAgentChannel(context);
        String tag = "agent-failed:" + sessionId;
        Intent open = TermuxActivity.newInstance(context).putExtra(TermuxActivity.EXTRA_AGENT_OPEN_CHAT, true);
        if (sessionId != null) open.putExtra(TermuxActivity.EXTRA_AGENT_CHAT_ID, sessionId);
        String text = context.getString(R.string.notification_agent_not_delivered_text, message);
        Notification.Builder builder = NotificationUtils.geNotificationBuilder(context,
            TermuxService.AGENT_NOTIFICATION_CHANNEL_ID, Notification.PRIORITY_HIGH,
            context.getString(R.string.notification_agent_not_delivered), text, text,
            PendingIntent.getActivity(context, tag.hashCode(), open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT), null,
            NotificationUtils.NOTIFICATION_MODE_ALL);
        if (builder == null) return;
        manager.notify(tag, AGENT_NOTIFICATION_ID, builder.setSmallIcon(R.drawable.ic_service_notification)
            .setColor(0xFF607D8B).setAutoCancel(true).build());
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
