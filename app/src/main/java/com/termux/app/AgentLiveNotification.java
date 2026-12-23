package com.termux.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.drawable.DrawableCompat;

import com.termux.R;
import com.termux.app.chat.ChatClient;
import com.termux.app.chat.ChatModels;
import com.termux.app.chat.ChatSessionHub;
import com.termux.app.terminal.TmuxProgramIcon;

import dev.pschmitt.termux.shared.notification.NotificationUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Manages the Android 16+ Live Update status-bar chip and rich interactive agent notification
 * (inline reply + quick-answer / approval buttons).
 */
final class AgentLiveNotification {
    static final String CHANNEL_ID = "termuxpp_agent_live_channel";
    static final int NOTIFICATION_ID = 1342;
    private static final String EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing";
    private static final long SUMMARY_FETCH_DEBOUNCE_MS = 1200L;

    static final class Snapshot {
        @NonNull final String terminal;
        @NonNull final String windowId;
        @NonNull final String windowName;
        @NonNull final String state;
        @Nullable final String prompt;
        @Nullable final String chatSessionId;
        @NonNull final String agent;
        @Nullable final String title;
        @Nullable final String snippet;
        /** What it says and which answers it takes; null for the feedback right after an answer. */
        @Nullable AgentNotificationContent content;
        /** The dialog that is open ({@link ChatModels.ApprovalDialog#id}). */
        @Nullable String dialogId;
        /** It needs the user: on the channel that alerts. */
        boolean loud;
        /** It is news, so that it alerts now. */
        boolean sound;
        /** The host the agent runs on, when the daemon said. */
        @Nullable String host;
        @NonNull final List<ChatModels.QuickOption> options;
        /** The question has no buttons that fit: an Answer button opens the Chat View on the conversation. */
        final boolean answerInChat;

        Snapshot(@NonNull String terminal, @NonNull String windowId, @NonNull String windowName,
                 @NonNull String state, @Nullable String prompt, @Nullable String chatSessionId,
                 @NonNull String agent, @Nullable String title, @Nullable String snippet,
                 @NonNull List<ChatModels.QuickOption> options) {
            this(terminal, windowId, windowName, state, prompt, chatSessionId, agent, title, snippet, options, false);
        }

        Snapshot(@NonNull String terminal, @NonNull String windowId, @NonNull String windowName,
                 @NonNull String state, @Nullable String prompt, @Nullable String chatSessionId,
                 @NonNull String agent, @Nullable String title, @Nullable String snippet,
                 @NonNull List<ChatModels.QuickOption> options, boolean answerInChat) {
            this.answerInChat = answerInChat;
            this.terminal = terminal;
            this.windowId = windowId;
            this.windowName = windowName;
            this.state = state;
            this.prompt = prompt;
            this.chatSessionId = chatSessionId;
            this.agent = agent;
            this.title = title;
            this.snippet = snippet;
            this.options = options;
        }
    }

    private final Context context;
    /** Dismissed state per "terminal:windowId" so a dismissed Done chip stays hidden until state changes. */
    private static final Map<String, String> dismissedStates = new HashMap<>();
    /** Last observed state per "terminal:windowId" for recency tracking. */
    private final Map<String, String> lastObservedStates = new HashMap<>();
    /** Monotonic timestamp when each "terminal:windowId" last changed state. */
    private final Map<String, Long> stateChangedAtMs = new HashMap<>();
    /** Cached summaries from tpp-chatd keyed by tmux windowId. */
    private final Map<String, ChatModels.Session> cachedSessions = new HashMap<>();
    @Nullable private ChatClient chatClient;
    @Nullable private String chatUrl;
    @Nullable private String chatToken;
    private long lastSummaryFetchMs;
    private boolean summaryFetchInFlight;
    @Nullable private Snapshot lastPosted;
    @Nullable private String lastPostedUrl;
    /** What the last {@link #update} was given, so a change on the event stream can re-post without a window report. */
    @Nullable private String lastTerminal;
    @Nullable private JSONArray lastWindows;
    @Nullable private String lastUrl;
    @Nullable private String lastToken;
    private boolean listeningToHub;
    /** Whether a window in a state may alert: the user's setting, and it is not on screen. */
    interface Attention {
        boolean wanted(@NonNull String terminal, @NonNull String windowId, @NonNull String state);

        /** The host of a terminal's tmux, known before the daemon says it. */
        @Nullable String host(@NonNull String terminal);

        /** Whether the notification of the daemon source is up for this window and state already. */
        default boolean shownElsewhere(@NonNull String terminal, @NonNull String windowId, @NonNull String state) {
            return false;
        }
    }

    private final AgentAlerts alerts;
    private final Attention attention;
    /** The window and state that alerted last; its updates stay on the alerting channel. */
    @Nullable private String loudKey;
    @Nullable private static java.lang.ref.WeakReference<AgentLiveNotification> current;

    /** Titles, snippets and quick options arrive on the daemon's event stream: re-post when they change. */
    private final ChatSessionHub.Listener hubListener = this::onHubChanged;

    AgentLiveNotification(@NonNull Context context, @NonNull AgentAlerts alerts, @NonNull Attention attention) {
        this.context = context.getApplicationContext();
        this.alerts = alerts;
        this.attention = attention;
        current = new java.lang.ref.WeakReference<>(this);
    }

    /** An answer did not arrive: shows what is open again instead of the feedback for it. Main thread. */
    static void restore() {
        AgentLiveNotification live = current == null ? null : current.get();
        if (live == null || live.lastPosted == null) return;
        live.lastPosted.sound = false;
        postNotification(live.context, live.lastPosted, live.lastPostedUrl, live.lastToken);
    }

    static void markDismissed(@Nullable String terminal, @Nullable String windowId, @Nullable String state) {
        if (terminal == null || windowId == null || state == null) return;
        synchronized (dismissedStates) {
            dismissedStates.put(terminal + ":" + windowId, state);
        }
    }

    static boolean isDismissed(@NonNull String terminal, @NonNull String windowId, @NonNull String state) {
        synchronized (dismissedStates) {
            return state.equals(dismissedStates.get(terminal + ":" + windowId));
        }
    }

    static void clearDismissed(@NonNull String terminal, @NonNull String windowId) {
        synchronized (dismissedStates) {
            dismissedStates.remove(terminal + ":" + windowId);
        }
    }

    void update(@NonNull String terminal, @NonNull JSONArray windows, boolean enabled,
                @Nullable String url, @Nullable String token) {
        if (!enabled || windows.length() == 0) {
            cancel();
            return;
        }
        ensureClient(url, token);
        recordStateTransitions(terminal, windows);
        lastTerminal = terminal;
        lastWindows = windows;
        lastUrl = url;
        lastToken = token;
        if (!listeningToHub) {
            listeningToHub = true;
            ChatSessionHub.get().addListener(hubListener);
        }

        JSONObject best = pickBestWindow(terminal, windows);
        if (best == null) {
            cancel();
            return;
        }

        String windowId = best.optString("id");
        String windowName = best.optString("name", windowId);
        String state = best.optString("agent");
        String prompt = best.optString("agentPrompt", null);
        if (prompt != null && prompt.trim().isEmpty()) prompt = null;
        String program = best.optString("program", "");

        // Clear any stale dismissal once the window transitions to a different state.
        synchronized (dismissedStates) {
            String dismissed = dismissedStates.get(terminal + ":" + windowId);
            if (dismissed != null && !dismissed.equals(state)) {
                dismissedStates.remove(terminal + ":" + windowId);
            }
        }

        // The daemons' event streams know the summaries already: no request, and the hub listener re-posts
        // when they change. Hosts without a live stream (older daemons) are polled below.
        boolean fromStream = refreshCacheFromHub();
        ChatModels.Session enriched = cachedSessions.get(windowId);
        Snapshot snap = buildSnapshot(terminal, windowId, windowName, state, prompt, program, enriched);
        post(snap, fromStream && enriched != null && enriched.endpointUrl != null ? enriched.endpointUrl : url, token);

        if (!fromStream) maybeRefreshSummaries(terminal, windows, url, token);
    }

    /** The window the notification shows now, or null when none is posted. Main thread. */
    @Nullable
    Snapshot posted() {
        return lastPosted;
    }

    void cancel() {
        lastPosted = null;
        loudKey = null;
        lastTerminal = null;
        lastWindows = null;
        if (listeningToHub) {
            listeningToHub = false;
            ChatSessionHub.get().removeListener(hubListener);
        }
        NotificationManager manager = NotificationUtils.getNotificationManager(context);
        if (manager != null) manager.cancel(NOTIFICATION_ID);
    }

    /** Immediately show optimistic feedback in the Live Update after a notification reply or option tap. */
    static void postOptimisticReply(@NonNull Context context, @NonNull String terminal, @NonNull String windowId,
                                    @NonNull String windowName, @Nullable String sessionId, @NonNull String agent,
                                    @Nullable String title, @NonNull String replyText,
                                    @Nullable String chatUrl, @Nullable String chatToken) {
        clearDismissed(terminal, windowId);
        Snapshot snap = new Snapshot(
            terminal, windowId, windowName, "working", null, sessionId, agent, title,
            "You: " + replyText, Collections.emptyList()
        );
        postNotification(context.getApplicationContext(), snap, chatUrl, chatToken);
    }

    private void ensureClient(@Nullable String url, @Nullable String token) {
        String resolvedUrl = (url == null || url.trim().isEmpty()) ? "http://127.0.0.1:7502" : url.trim();
        String resolvedToken = (token == null || token.trim().isEmpty()) ? null : token.trim();
        boolean sameUrl = resolvedUrl.equals(chatUrl);
        boolean sameToken = (resolvedToken == null ? chatToken == null : resolvedToken.equals(chatToken));
        if (chatClient != null && sameUrl && sameToken) return;
        chatUrl = resolvedUrl;
        chatToken = resolvedToken;
        chatClient = new ChatClient(resolvedUrl, resolvedToken);
    }

    private void maybeRefreshSummaries(@NonNull String terminal, @NonNull JSONArray windows,
                                       @Nullable String url, @Nullable String token) {
        if (chatClient == null || summaryFetchInFlight) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastSummaryFetchMs < SUMMARY_FETCH_DEBOUNCE_MS) return;
        lastSummaryFetchMs = now;
        summaryFetchInFlight = true;
        String baseUrl = chatUrl != null ? chatUrl : "http://127.0.0.1:7502";
        ChatClient.listAllSessions(baseUrl, chatToken, true, new ChatClient.Callback<List<ChatModels.Session>>() {
            @Override
            public void onSuccess(List<ChatModels.Session> sessions) {
                summaryFetchInFlight = false;
                fillCache(sessions);
                repostEnriched(terminal, windows, url, token);
            }

            @Override
            public void onError(@NonNull String message) {
                summaryFetchInFlight = false;
            }
        });
    }

    private void fillCache(@NonNull List<ChatModels.Session> sessions) {
        cachedSessions.clear();
        for (ChatModels.Session s : sessions) {
            if (!s.windowId.isEmpty()) {
                ChatModels.Session existing = cachedSessions.get(s.windowId);
                if (existing == null || statePriority(s.state) > statePriority(existing.state)) {
                    cachedSessions.put(s.windowId, s);
                }
            }
        }
    }

    /** Fills the session cache from the live event streams; false when some host has none (poll instead). */
    private boolean refreshCacheFromHub() {
        List<ChatModels.Session> live = ChatSessionHub.get().allLiveSessions(true);
        if (live == null) return false;
        fillCache(live);
        return true;
    }

    /** Re-posts the best window with the cached title, snippet, session ID and quick options. */
    private void repostEnriched(@NonNull String terminal, @NonNull JSONArray windows,
                                @Nullable String url, @Nullable String token) {
        JSONObject best = pickBestWindow(terminal, windows);
        if (best == null) return;
        String wid = best.optString("id");
        String wname = best.optString("name", wid);
        String st = best.optString("agent");
        String pr = best.optString("agentPrompt", null);
        if (pr != null && pr.trim().isEmpty()) pr = null;
        String prog = best.optString("program", "");
        ChatModels.Session matched = cachedSessions.get(wid);
        Snapshot snap = buildSnapshot(terminal, wid, wname, st, pr, prog, matched);
        String targetUrl = (matched != null && matched.endpointUrl != null) ? matched.endpointUrl : url;
        post(snap, targetUrl, token);
    }

    /** The event stream changed (main thread): re-post if what the notification shows changed. */
    private void onHubChanged() {
        String terminal = lastTerminal;
        JSONArray windows = lastWindows;
        Snapshot previous = lastPosted;
        if (terminal == null || windows == null || previous == null || !refreshCacheFromHub()) return;
        JSONObject best = pickBestWindow(terminal, windows);
        if (best == null) return;
        String wid = best.optString("id");
        String pr = best.optString("agentPrompt", null);
        if (pr != null && pr.trim().isEmpty()) pr = null;
        Snapshot next = buildSnapshot(terminal, wid, best.optString("name", wid), best.optString("agent"), pr,
            best.optString("program", ""), cachedSessions.get(wid));
        if (sameContent(previous, next)) return;
        repostEnriched(terminal, windows, lastUrl, lastToken);
    }

    static boolean sameContent(@NonNull Snapshot a, @NonNull Snapshot b) {
        return a.terminal.equals(b.terminal) && a.windowId.equals(b.windowId)
            && a.windowName.equals(b.windowName) && a.state.equals(b.state)
            && java.util.Objects.equals(a.prompt, b.prompt)
            && java.util.Objects.equals(a.chatSessionId, b.chatSessionId) && a.agent.equals(b.agent)
            && java.util.Objects.equals(a.title, b.title) && java.util.Objects.equals(a.snippet, b.snippet)
            && a.options.equals(b.options) && a.answerInChat == b.answerInChat
            && java.util.Objects.equals(a.dialogId, b.dialogId)
            && (a.content == null ? b.content == null : a.content.sameAs(b.content));
    }

    private void recordStateTransitions(@NonNull String terminal, @NonNull JSONArray windows) {
        long now = SystemClock.elapsedRealtime();
        for (int i = 0; i < windows.length(); i++) {
            JSONObject w = windows.optJSONObject(i);
            if (w == null) continue;
            String wid = w.optString("id");
            String state = w.optString("agent");
            if (wid.isEmpty()) continue;
            String key = terminal + ":" + wid;
            alerts.observe(attention.host(terminal), wid, state);
            String prev = lastObservedStates.get(key);
            if (prev == null) {
                lastObservedStates.put(key, state);
                stateChangedAtMs.put(key, 0L);
            } else if (!prev.equals(state)) {
                lastObservedStates.put(key, state);
                stateChangedAtMs.put(key, now);
            }
        }
    }

    @Nullable
    private JSONObject pickBestWindow(@NonNull String terminal, @NonNull JSONArray windows) {
        JSONObject best = null;
        int bestScore = 0;
        long bestChangedAt = -1L;
        boolean bestActive = false;
        for (int i = 0; i < windows.length(); i++) {
            JSONObject w = windows.optJSONObject(i);
            if (w == null) continue;
            String wid = w.optString("id");
            String state = w.optString("agent");
            int score = statePriority(state);
            if (score <= 0) continue;
            if (isDismissed(terminal, wid, state) || attention.shownElsewhere(terminal, wid, state)) continue;
            Long changedBox = stateChangedAtMs.get(terminal + ":" + wid);
            long changedAt = changedBox != null ? changedBox : 0L;
            boolean active = w.optBoolean("active");
            boolean wins = false;
            if (score > bestScore) {
                wins = true;
            } else if (score == bestScore) {
                if (changedAt > bestChangedAt) {
                    wins = true;
                } else if (changedAt == bestChangedAt && active && !bestActive) {
                    wins = true;
                }
            }
            if (wins) {
                bestScore = score;
                bestChangedAt = changedAt;
                bestActive = active;
                best = w;
            }
        }
        return best;
    }

    private static int statePriority(@Nullable String state) {
        if ("waiting".equals(state)) return 4;
        if ("error".equals(state)) return 3;
        if ("working".equals(state)) return 2;
        if ("done".equals(state)) return 1;
        return 0;
    }

    @NonNull
    private Snapshot buildSnapshot(@NonNull String terminal, @NonNull String windowId, @NonNull String windowName,
                                   @NonNull String state, @Nullable String prompt, @NonNull String program,
                                   @Nullable ChatModels.Session enriched) {
        String agent = enriched != null && !enriched.agent.isEmpty() ? enriched.agent : guessAgent(program);
        // The window's name: the conversation's own title is its first prompt
        String title = windowName;
        AgentNotificationContent content = AgentNotificationContent.of(enriched, state, prompt);
        String snippet = content.text != null ? content.text : defaultSnippetForState(state, windowName);
        Snapshot snap = new Snapshot(
            terminal,
            windowId,
            windowName,
            state,
            prompt,
            enriched != null ? enriched.id : null,
            agent,
            AgentNotificationContent.ellipsize(title, AgentNotificationContent.MAX_TITLE),
            snippet,
            content.options,
            content.answerInChat
        );
        snap.host = enriched != null ? enriched.host : null;
        snap.content = content;
        snap.dialogId = enriched != null && enriched.dialog != null ? enriched.dialog.id : null;
        return snap;
    }

    @Nullable
    static String sanitizePrompt(@Nullable String raw) {
        return AgentNotificationContent.strip(raw);
    }

    @NonNull
    private static String guessAgent(@Nullable String program) {
        if (program == null) return "agent";
        String lower = program.toLowerCase();
        if (lower.contains("agy") || lower.contains("antigravity")) return "agy";
        if (lower.contains("codex")) return "codex";
        if (lower.contains("opencode")) return "opencode";
        if (lower.contains("claude") || lower.matches("[0-9]+\\.[0-9]+\\.[0-9]+")) return "claude";
        return lower.isEmpty() ? "agent" : lower;
    }

    @NonNull
    private static String defaultSnippetForState(@NonNull String state, @NonNull String windowName) {
        switch (state) {
            case "waiting": return "Waiting for your input in " + windowName;
            case "error": return "Hit an error in " + windowName;
            case "working": return "Working in " + windowName + "…";
            default: return "Finished in " + windowName;
        }
    }

    private void post(@NonNull Snapshot snap, @Nullable String url, @Nullable String token) {
        boolean news = alerts.claim(attention.host(snap.terminal), snap.windowId, snap.state, snap.dialogId);
        Long changed = stateChangedAtMs.get(snap.terminal + ":" + snap.windowId);
        String key = snap.terminal + ":" + snap.windowId + ":" + snap.state;
        // Not for a state from before the terminal attached
        snap.sound = news && changed != null && changed > 0 && attention.wanted(snap.terminal, snap.windowId, snap.state);
        if (snap.sound) loudKey = key;
        snap.loud = key.equals(loudKey);
        lastPosted = snap;
        lastPostedUrl = url;
        postNotification(context, snap, url, token);
    }

    private static void postNotification(@NonNull Context context, @NonNull Snapshot snap,
                                         @Nullable String url, @Nullable String token) {
        NotificationManager manager = NotificationUtils.getNotificationManager(context);
        if (manager == null) return;
        ensureChannel(context, manager);
        if (snap.loud) TermuxService.setupAgentChannel(context);

        String shortStatus = shortStatusText(snap.state);
        String subtitle = AgentNotificationContent.agentLabel(snap.agent)
            + (snap.host != null && !snap.host.isEmpty() ? " · " + snap.host : "");

        Intent open = TermuxActivity.newInstance(context)
            .putExtra(TermuxActivity.EXTRA_AGENT_SESSION, snap.terminal)
            .putExtra(TermuxActivity.EXTRA_AGENT_WINDOW, snap.windowId)
            .putExtra(TermuxActivity.EXTRA_AGENT_OPEN_CHAT, true);
        if (snap.chatSessionId != null) {
            open.putExtra(TermuxActivity.EXTRA_AGENT_CHAT_ID, snap.chatSessionId);
        }
        int immutableFlags = PendingIntent.FLAG_UPDATE_CURRENT
            | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent contentIntent = PendingIntent.getActivity(
            context, NOTIFICATION_ID, open, immutableFlags);

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? new Notification.Builder(context, snap.loud ? TermuxService.AGENT_NOTIFICATION_CHANNEL_ID : CHANNEL_ID)
            : new Notification.Builder(context);

        builder.setSmallIcon(R.drawable.ic_service_notification)
            .setLargeIcon(renderAgentBadge(context, snap.agent))
            .setContentTitle(snap.title != null ? snap.title : snap.windowName)
            .setContentText(snap.snippet)
            .setSubText(subtitle)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(!snap.sound)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC);

        if (Build.VERSION.SDK_INT >= 36) {
            builder.setShortCriticalText(shortStatus);
            Bundle extras = new Bundle();
            extras.putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true);
            builder.addExtras(extras);
        }
        String full = snap.content != null ? snap.content.fullText() : null;
        // A question or a command to approve must be readable in full; the progress style shows one line
        if (Build.VERSION.SDK_INT >= 36 && !"waiting".equals(snap.state)) {
            Notification.ProgressStyle progressStyle = new Notification.ProgressStyle();
            if ("working".equals(snap.state)) {
                progressStyle.addProgressSegment(new Notification.ProgressStyle.Segment(65).setColor(0xFF6FA8FF));
                progressStyle.addProgressSegment(new Notification.ProgressStyle.Segment(35).setColor(0xFF3A3F4B));
                progressStyle.setProgress(65);
            } else if ("error".equals(snap.state)) {
                progressStyle.addProgressSegment(new Notification.ProgressStyle.Segment(100).setColor(0xFFEF5350));
                progressStyle.setProgress(100);
            } else {
                progressStyle.addProgressSegment(new Notification.ProgressStyle.Segment(100).setColor(0xFF6FA8FF));
                progressStyle.setProgress(100);
            }
            builder.setStyle(progressStyle);
        } else {
            builder.setStyle(new Notification.BigTextStyle().bigText(full != null ? full : snap.snippet));
        }

        int added = snap.content == null ? 0 : AgentNotificationActions.add(context, builder, snap.content,
            baseActionIntent(context, snap, url, token), NOTIFICATION_ID + 1, contentIntent);

        if (added < AgentNotificationActions.MAX && ("done".equals(snap.state) || "error".equals(snap.state))) {
            Intent dismissIntent = baseActionIntent(context, snap, url, token)
                .setAction(AgentNotificationActionReceiver.ACTION_DISMISS)
                .putExtra(AgentNotificationActionReceiver.EXTRA_STATE, snap.state);
            PendingIntent dismissPi = PendingIntent.getBroadcast(
                context, NOTIFICATION_ID + 20, dismissIntent, immutableFlags);
            builder.addAction(new Notification.Action.Builder(
                R.drawable.ic_service_notification, "Dismiss", dismissPi).build());
        }

        manager.notify(NOTIFICATION_ID, builder.build());
    }

    @NonNull
    private static Intent baseActionIntent(@NonNull Context context, @NonNull Snapshot snap, @Nullable String url,
                                           @Nullable String token) {
        Intent intent = new Intent(context, AgentNotificationActionReceiver.class)
            .putExtra(AgentNotificationActionReceiver.EXTRA_TERMINAL, snap.terminal)
            .putExtra(AgentNotificationActionReceiver.EXTRA_WINDOW_ID, snap.windowId)
            .putExtra(AgentNotificationActionReceiver.EXTRA_WINDOW_NAME, snap.windowName)
            .putExtra(AgentNotificationActionReceiver.EXTRA_AGENT, snap.agent)
            .putExtra(AgentNotificationActionReceiver.EXTRA_TITLE, snap.title);
        if (snap.chatSessionId != null) {
            intent.putExtra(AgentNotificationActionReceiver.EXTRA_SESSION_ID, snap.chatSessionId);
        }
        if (url != null) intent.putExtra(AgentNotificationActionReceiver.EXTRA_CHAT_URL, url);
        if (token != null) intent.putExtra(AgentNotificationActionReceiver.EXTRA_CHAT_TOKEN, token);
        return intent;
    }

    @NonNull
    private static String shortStatusText(@NonNull String state) {
        switch (state) {
            case "working": return "Working";
            case "waiting": return "Waiting";
            case "error": return "Error";
            default: return "Done";
        }
    }

    private static void ensureChannel(@NonNull Context context, @NonNull NotificationManager manager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationChannel existing = manager.getNotificationChannel(CHANNEL_ID);
        if (existing != null) return;
        NotificationChannel ch = new NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel_agents_live),
            NotificationManager.IMPORTANCE_LOW
        );
        ch.setShowBadge(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        manager.createNotificationChannel(ch);
    }

    @Nullable
    private static Bitmap renderAgentBadge(@NonNull Context context, @NonNull String agent) {
        TmuxProgramIcon iconInfo = TmuxProgramIcon.forCommand(agent);
        Drawable drawable = ContextCompat.getDrawable(context, iconInfo.drawable);
        if (drawable == null) return null;
        int size = 128;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(0xFF1B1E28);
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, bg);

        Drawable wrapped = DrawableCompat.wrap(drawable.mutate());
        int tint = iconInfo.color != TmuxProgramIcon.TEXT_COLOR ? iconInfo.color : 0xFFE6EBF5;
        DrawableCompat.setTint(wrapped, tint);
        int pad = size / 4;
        wrapped.setBounds(pad, pad, size - pad, size - pad);
        wrapped.draw(canvas);
        return bmp;
    }
}
