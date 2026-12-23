package com.termux.app;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.annotation.NonNull;

import com.termux.R;
import com.termux.app.chat.ChatModels;

/** The buttons of an agent notification, the same ones for the Live Update and the daemon's events. */
final class AgentNotificationActions {
    /** Android shows no more. */
    static final int MAX = 3;

    private AgentNotificationActions() {}

    /**
     * Adds the answers, and a field to type one where the agent takes text.
     *
     * @param base What every action needs to reach the agent; each action gets a copy.
     * @param request The first of ten request codes that are this notification's own.
     * @param open Opens the conversation.
     * @return How many were added.
     */
    static int add(@NonNull Context context, @NonNull Notification.Builder builder,
                   @NonNull AgentNotificationContent content, @NonNull Intent base, int request,
                   @NonNull PendingIntent open) {
        boolean typed = content.takesText() && content.options.size() < MAX
            && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N;
        // A reply goes first, the way out of the offered answers last
        boolean question = content.kind == AgentNotificationContent.Kind.QUESTION;
        int added = 0;
        if (typed && !question) {
            builder.addAction(reply(context, content, base, request));
            added++;
        }
        int room = typed ? MAX - 1 : MAX;
        for (int i = 0; i < content.options.size() && i < room; i++) {
            ChatModels.QuickOption option = content.options.get(i);
            Intent intent = new Intent(base).setAction(AgentNotificationActionReceiver.ACTION_OPTION)
                .putExtra(AgentNotificationActionReceiver.EXTRA_OPTION_ACTION, option.action)
                .putExtra(AgentNotificationActionReceiver.EXTRA_OPTION_VALUE, option.value)
                .putExtra(AgentNotificationActionReceiver.EXTRA_OPTION_DIALOG, option.dialogId);
            Notification.Action.Builder button = action(option.label,
                PendingIntent.getBroadcast(context, request + 1 + i, intent, flags(false)));
            // On the lock screen anybody could let the agent go ahead; refusing is harmless
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                button.setAuthenticationRequired(!question && !option.isDenial());
            }
            builder.addAction(button.build());
            added++;
        }
        if (typed && question) {
            builder.addAction(reply(context, content, base, request));
            added++;
        } else if (content.answerInChat || (question && content.options.isEmpty())) {
            builder.addAction(action(context.getString(R.string.notification_agent_answer), open).build());
            added++;
        }
        return added;
    }

    private static Notification.Action reply(Context context, AgentNotificationContent content, Intent base,
                                             int request) {
        boolean question = content.kind == AgentNotificationContent.Kind.QUESTION;
        Intent intent = new Intent(base).setAction(AgentNotificationActionReceiver.ACTION_REPLY);
        RemoteInput.Builder input = new RemoteInput.Builder(AgentNotificationActionReceiver.KEY_REPLY_TEXT)
            .setLabel(context.getString(R.string.notification_agent_type_answer));
        int label = R.string.notification_agent_reply;
        if (question) {
            String[] labels = content.choiceLabels();
            intent.putExtra(AgentNotificationActionReceiver.EXTRA_CHOICES, labels)
                .putExtra(AgentNotificationActionReceiver.EXTRA_CHOICE_KEYS, content.choiceKeys())
                .putExtra(AgentNotificationActionReceiver.EXTRA_OPTION_DIALOG, content.dialogId);
            // Android offers the choices of the field as chips below the notification
            if (content.options.isEmpty()) input.setChoices(labels);
            label = content.options.isEmpty() ? R.string.notification_agent_answer
                : R.string.notification_agent_other;
        }
        return action(context.getString(label),
            PendingIntent.getBroadcast(context, request, intent, flags(true)))
            .addRemoteInput(input.build())
            .setAllowGeneratedReplies(!question)
            .build();
    }

    private static Notification.Action.Builder action(CharSequence label, PendingIntent intent) {
        return new Notification.Action.Builder(R.drawable.ic_service_notification, label, intent);
    }

    /** The system writes the typed text into the intent, which therefore has to be mutable. */
    private static int flags(boolean mutable) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (mutable) return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? flags | PendingIntent.FLAG_MUTABLE : flags;
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? flags | PendingIntent.FLAG_IMMUTABLE : flags;
    }
}
