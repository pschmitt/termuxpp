package com.termux.app.chat;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import dev.pschmitt.termux.shared.termux.TermuxConstants;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** HTTP + WebSocket client for {@code tpp-chatd}, using built-in {@link HttpURLConnection} and an in-memory bitmap cache. */
public class ChatClient {
    private static final int CONNECT_TIMEOUT_MS = 6000;
    private static final int READ_TIMEOUT_MS = 15000;

    public interface Callback<T> {
        void onSuccess(T result);
        void onError(@NonNull String message);

        /**
         * The daemon answered 404: the id is unknown, or replaced ({@code {"error":"replaced","replacedBy":ID}}).
         * {@code body} is the daemon's answer, possibly empty. Defaults to {@link #onError}.
         */
        default void onNotFound(@NonNull String body, @NonNull String message) {
            onError(message);
        }

        /** The daemon answered 410: what the request builds on is not there any more. */
        default void onGone(@NonNull String message) {
            onError(message);
        }
    }

    public interface StreamListener {
        void onOpen();
        void onReady(long byteOffset);
        void onItem(@NonNull ChatModels.Item item, long byteOffset);
        /**
         * {@code queued}: the agent holds prompts sent while it works. {@code canBackground}: a foreground
         * command can be moved to the background (the daemon's {@code canBackground}, absent when false).
         */
        void onState(@Nullable String state, @Nullable String prompt, @Nullable String modal,
                     @Nullable String paneError, @Nullable ChatModels.ApprovalDialog dialog,
                     boolean queued, boolean canBackground);
        /**
         * The agent compacts the conversation (the daemon's {@code compacting} of the state frame, absent when
         * false). Called right before {@link #onState} of the same frame.
         */
        default void onCompacting(boolean compacting) { }
        /**
         * How many prompts the agent holds in its queue (the daemon's {@code queueSize} of the state frame, absent
         * when none or from an older daemon: 0). Called right before {@link #onState} of the same frame.
         */
        default void onQueueSize(int queueSize) { }
        /**
         * What the prompts in the agent's queue say, oldest first (the state frame's {@code queue}); one that is
         * only an image is empty. Null when the frame has none: nothing is queued, or, when the agent
         * {@code holds} some, the daemon or the agent does not tell which. Called right before {@link #onState} of the same frame.
         */
        default void onQueue(@Nullable List<String> queue, boolean holds) { }
        /**
         * Which of the queued prompts can be taken back to edit them (the state frame's {@code takeBack}); null for
         * none, or from an older daemon. Called right before {@link #onQueue} of the same frame.
         */
        default void onTakeBack(@Nullable ChatTakeBack takeBack) { }
        default void onDraft(@NonNull String text, @NonNull List<ChatModels.PendingAttachment> attachments) { }
        /** The draft with the {@code [Image #N]} chips of its text (none from an older daemon). */
        default void onDraft(@NonNull String text, @NonNull List<ChatModels.PendingAttachment> attachments,
                             @NonNull List<ChatModels.ImageChip> chips) {
            onDraft(text, attachments);
        }
        /**
         * The daemon answered the send with this id ({@code operationId} of the frame). Called right before
         * {@link #onSent} or {@link #onError} of the same frame; not at all by an older daemon.
         */
        default void onAnswered(@NonNull String operationId) { }
        default void onError(@Nullable String code, @NonNull String message) { }
        /**
         * The daemon's report on a send over this socket (its {@code sent} frame): {@code delivered} when the
         * transcript, a hook or the agent's API shows the prompt; {@code queued}/{@code steered} when the agent took
         * it while working; {@code verified} when the composer was seen taking it.
         */
        default void onSent(boolean delivered, boolean queued, boolean steered, boolean verified) { }
        void onDisconnected(@NonNull String reason);
    }

    private final String baseUrl;
    @Nullable private final String unixSocketPath;
    /** The host behind the {@link ChatGateway}, empty for its own; null for every other endpoint. */
    @Nullable private final String gatewayHost;
    @Nullable private final String token;
    /** Read timeout of this client's requests; {@link #READ_TIMEOUT_MS} unless {@link #setReadTimeoutMs}. */
    private volatile int readTimeoutMs = READ_TIMEOUT_MS;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final LruCache<String, Bitmap> imageCache;

    public ChatClient(@NonNull String baseUrl, @Nullable String token) {
        String trimmed = baseUrl.trim();
        this.gatewayHost = trimmed.startsWith(ChatGateway.ENDPOINT)
            ? trimmed.substring(ChatGateway.ENDPOINT.length()) : null;
        if (gatewayHost != null) {
            this.unixSocketPath = null;
            this.baseUrl = trimmed;
        } else if (trimmed.startsWith("unix://")) {
            this.unixSocketPath = trimmed.substring("unix://".length());
            this.baseUrl = trimmed;
        } else {
            this.unixSocketPath = null;
            this.baseUrl = trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        }
        this.token = (token == null || token.trim().isEmpty()) ? null : token.trim();
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024 / 8);
        this.imageCache = new LruCache<String, Bitmap>(Math.max(4096, maxKb)) {
            @Override
            protected int sizeOf(@NonNull String key, @NonNull Bitmap bitmap) {
                return Math.max(1, bitmap.getByteCount() / 1024);
            }
        };
    }

    @NonNull
    public String getBaseUrl() {
        return baseUrl;
    }

    /**
     * Discovers all active {@code tpp-chatd} endpoints: per-host Unix sockets forwarded by SSH into
     * {@code $PREFIX/tmp/tpp-chatd-*.sock}, the hosts of the {@link ChatGateway}, plus the configured fallback URL (e.g. {@code http://127.0.0.1:7502}).
     * Unix sockets come first so host-pinned sockets win over the shared TCP port when deduplicating.
     */
    @NonNull
    public static List<String> discoverEndpoints(@NonNull String defaultUrl) {
        Set<String> urls = new LinkedHashSet<>();
        File tmpDir = new File(TermuxConstants.TERMUX_TMP_PREFIX_DIR_PATH);
        File[] files = tmpDir.listFiles((dir, name) -> name.startsWith("tpp-chatd-") && name.endsWith(".sock"));
        if (files != null && files.length > 0) {
            Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
            for (File f : files) {
                urls.add("unix://" + f.getAbsolutePath());
            }
        }
        urls.addAll(ChatGateway.get().endpoints());
        String trimmed = defaultUrl.trim();
        if (!trimmed.isEmpty()) {
            urls.add(trimmed);
        }
        return new ArrayList<>(urls);
    }

    public static final class DiscoveryResult {
        @NonNull public final List<ChatModels.Session> sessions;
        @NonNull public final Map<String, String> connectedHosts;

        DiscoveryResult(@NonNull List<ChatModels.Session> sessions,
                        @NonNull Map<String, String> connectedHosts) {
            this.sessions = sessions;
            this.connectedHosts = connectedHosts;
        }
    }

    /**
     * Queries all discovered {@code tpp-chatd} endpoints in parallel and returns both the merged,
     * host-tagged and deduplicated session list AND the map of live responsive hosts (even those
     * with 0 active sessions). Dead/stale sockets are ignored.
     */
    public static void discoverAllSessions(@NonNull String defaultUrl,
                                           @Nullable String token,
                                           boolean includeSummary,
                                           @NonNull Callback<DiscoveryResult> callback) {
        List<String> endpoints = discoverEndpoints(defaultUrl);
        Handler main = new Handler(Looper.getMainLooper());
        if (endpoints.isEmpty()) {
            main.post(() -> callback.onSuccess(new DiscoveryResult(Collections.emptyList(), Collections.emptyMap())));
            return;
        }
        // Hosts with a live /v1/events stream answer from memory, summaries (title, snippet, quick options)
        // included when their daemon keeps them current. Older daemons, and hosts whose stream is not up, are
        // polled; the legacy fallback URL is not asked while a host socket is live.
        Map<String, List<ChatModels.Session>> perEndpoint = Collections.synchronizedMap(new LinkedHashMap<>());
        Map<String, String> endpointToHost = Collections.synchronizedMap(new LinkedHashMap<>());
        ChatSessionHub hub = ChatSessionHub.get();
        for (String url : endpoints) {
            List<ChatModels.Session> live = hub.liveSessions(url, includeSummary);
            if (live == null) continue;
            perEndpoint.put(url, live);
            String liveHost = hub.liveHost(url);
            if (liveHost != null) endpointToHost.put(url, liveHost);
        }
        List<String> remote = new ArrayList<>();
        for (String url : endpoints) {
            if (perEndpoint.containsKey(url) || hub.isReplaced(url)) continue;
            if (!perEndpoint.isEmpty() && !url.startsWith("unix://") && !url.startsWith(ChatGateway.ENDPOINT)) continue;
            remote.add(url);
        }
        if (remote.isEmpty()) {
            Map<String, String> hosts = new LinkedHashMap<>();
            Map<String, ChatModels.Session> deduped = new LinkedHashMap<>();
            mergeEndpoints(endpoints, perEndpoint, endpointToHost, hosts, deduped);
            main.post(() -> callback.onSuccess(new DiscoveryResult(new ArrayList<>(deduped.values()), hosts)));
            return;
        }
        ExecutorService exec = Executors.newCachedThreadPool();
        exec.execute(() -> {
            CountDownLatch latch = new CountDownLatch(remote.size());
            AtomicBoolean anySuccess = new AtomicBoolean(!perEndpoint.isEmpty());
            AtomicReference<String> lastError = new AtomicReference<>("No tpp-chatd endpoint reachable");

            for (String url : remote) {
                exec.execute(() -> {
                    ChatClient c = new ChatClient(url, token);
                    try {
                        JSONObject obj = c.getJson(includeSummary ? "/v1/sessions?summary=1" : "/v1/sessions");
                        String host = obj.optString("host", "").trim();
                        if (host.isEmpty()) host = null;
                        if (host != null) {
                            endpointToHost.put(url, host);
                        }
                        JSONArray arr = obj.optJSONArray("sessions");
                        List<ChatModels.Session> list = new ArrayList<>();
                        if (arr != null) {
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject s = arr.optJSONObject(i);
                                if (s != null) {
                                    list.add(ChatModels.Session.fromJson(s).withEndpoint(host, url));
                                }
                            }
                        }
                        perEndpoint.put(url, list);
                        anySuccess.set(true);
                    } catch (Exception e) {
                        String msg = e.getMessage();
                        if (msg != null && !msg.isEmpty()) lastError.set(msg);
                    } finally {
                        c.shutdown();
                        latch.countDown();
                    }
                });
            }

            try {
                latch.await();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                exec.shutdownNow();
            }

            if (!anySuccess.get()) {
                String err = lastError.get();
                main.post(() -> callback.onError(err));
                return;
            }

            Map<String, String> connectedHosts = new LinkedHashMap<>();
            Map<String, ChatModels.Session> deduped = new LinkedHashMap<>();
            mergeEndpoints(endpoints, perEndpoint, endpointToHost, connectedHosts, deduped);
            List<ChatModels.Session> merged = new ArrayList<>(deduped.values());
            main.post(() -> callback.onSuccess(new DiscoveryResult(merged, connectedHosts)));
        });
    }

    /**
     * Preserves endpoint order (unix:// sockets before the TCP fallback) and deduplicates by host and session ID.
     */
    private static void mergeEndpoints(@NonNull List<String> endpoints,
                                       @NonNull Map<String, List<ChatModels.Session>> perEndpoint,
                                       @NonNull Map<String, String> endpointToHost,
                                       @NonNull Map<String, String> connectedHosts,
                                       @NonNull Map<String, ChatModels.Session> deduped) {
        for (String url : endpoints) {
            String host = endpointToHost.get(url);
            if (host != null && !connectedHosts.containsKey(host)) {
                connectedHosts.put(host, url);
            }
            List<ChatModels.Session> list = perEndpoint.get(url);
            if (list == null) continue;
            for (ChatModels.Session s : list) {
                String hostKey = s.host != null ? s.host : "";
                String key = hostKey + "\0" + s.id;
                if (!deduped.containsKey(key)) {
                    deduped.put(key, s);
                }
            }
        }
    }

    public static void listAllSessions(@NonNull String defaultUrl,
                                       @Nullable String token,
                                       boolean includeSummary,
                                       @NonNull Callback<List<ChatModels.Session>> callback) {
        discoverAllSessions(defaultUrl, token, includeSummary, new Callback<DiscoveryResult>() {
            @Override
            public void onSuccess(DiscoveryResult result) {
                callback.onSuccess(result.sessions);
            }

            @Override
            public void onError(@NonNull String message) {
                callback.onError(message);
            }
        });
    }

    /** One agent of the host's config that the daemon can start ({@code GET /v1/agents}). */
    public static final class HostAgent {
        @NonNull public final String id;
        @NonNull public final String kind;
        @NonNull public final String label;
        @Nullable public final String icon;
        @Nullable public final Integer color;
        @NonNull public final String command;
        /** The models the host's config offers for the agent; empty when none or from an older daemon. */
        @NonNull public final List<ChatModels.ModelOption> models;
        /** The model it starts with when none is chosen (an id of {@link #models}); null when the host does not know. */
        @Nullable public final String defaultModel;

        public HostAgent(@NonNull String id, @NonNull String kind, @NonNull String label, @Nullable String icon,
                         @Nullable Integer color, @NonNull String command) {
            this(id, kind, label, icon, color, command, java.util.Collections.emptyList());
        }

        public HostAgent(@NonNull String id, @NonNull String kind, @NonNull String label, @Nullable String icon,
                         @Nullable Integer color, @NonNull String command,
                         @NonNull List<ChatModels.ModelOption> models) {
            this(id, kind, label, icon, color, command, models, null);
        }

        public HostAgent(@NonNull String id, @NonNull String kind, @NonNull String label, @Nullable String icon,
                         @Nullable Integer color, @NonNull String command,
                         @NonNull List<ChatModels.ModelOption> models, @Nullable String defaultModel) {
            this.models = models;
            this.defaultModel = defaultModel;
            this.id = id;
            this.kind = kind;
            this.label = label;
            this.icon = icon;
            this.color = color;
            this.command = command;
        }

        /** The agents of a {@code /v1/agents} body; entries without an id, kind or command are skipped. */
        @NonNull
        public static List<HostAgent> listFromJson(@Nullable JSONObject obj) {
            List<HostAgent> list = new ArrayList<>();
            JSONArray arr = obj != null ? obj.optJSONArray("agents") : null;
            if (arr == null) return list;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "").trim();
                String kind = o.optString("kind", "").trim().toLowerCase();
                String command = o.optString("command", "").trim();
                if (id.isEmpty() || kind.isEmpty() || command.isEmpty()) continue;
                String label = o.optString("label", "").trim();
                String icon = o.optString("icon", "").trim();
                list.add(new HostAgent(id, kind, label.isEmpty() ? id : label, icon.isEmpty() ? null : icon,
                    ChatModels.AgentLook.parseColor(o.optString("color", "").trim()), command,
                    ChatModels.ModelOption.listFromJson(o.optJSONArray("models")),
                    o.isNull("defaultModel") ? null : o.optString("defaultModel", "")));
            }
            return list;
        }
    }

    /** The agent entry of a session: the one its {@code agentId} names, else the first of its kind. */
    @Nullable
    public static HostAgent agentFor(@NonNull List<HostAgent> agents, @NonNull String agentId, @NonNull String kind) {
        HostAgent byKind = null;
        for (HostAgent a : agents) {
            if (a.id.equals(agentId)) return a;
            if (byKind == null && a.kind.equals(kind)) byKind = a;
        }
        return byKind;
    }

    /** The agents the host's daemon can start; an error (404) for daemons that predate {@code /v1/agents}. */
    public void listAgents(@NonNull Callback<List<HostAgent>> callback) {
        pool.execute(() -> {
            try {
                List<HostAgent> agents = HostAgent.listFromJson(getJson("/v1/agents"));
                main.post(() -> callback.onSuccess(agents));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    public void listSessions(@NonNull Callback<List<ChatModels.Session>> callback) {
        listSessions(false, callback);
    }

    public void listSessions(boolean includeSummary, @NonNull Callback<List<ChatModels.Session>> callback) {
        pool.execute(() -> {
            try {
                JSONObject obj = getJson(includeSummary ? "/v1/sessions?summary=1" : "/v1/sessions");
                String host = obj.optString("host", "").trim();
                if (host.isEmpty()) host = null;
                JSONArray arr = obj.optJSONArray("sessions");
                List<ChatModels.Session> sessions = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject s = arr.optJSONObject(i);
                        if (s != null) sessions.add(ChatModels.Session.fromJson(s).withEndpoint(host, baseUrl));
                    }
                }
                main.post(() -> callback.onSuccess(sessions));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /** The session of a tmux window (id such as {@code @3}, or its index): found in the host's session list. */
    public void locateSession(@Nullable String windowId, @NonNull Callback<ChatModels.Session> callback) {
        listSessions(false, new Callback<List<ChatModels.Session>>() {
            @Override
            public void onSuccess(List<ChatModels.Session> sessions) {
                for (ChatModels.Session s : sessions) {
                    if (windowId == null || windowId.isEmpty() || s.windowId.equals(windowId)
                        || String.valueOf(s.windowIndex).equals(windowId)) {
                        callback.onSuccess(s);
                        return;
                    }
                }
                callback.onError("No session for window " + windowId);
            }

            @Override
            public void onError(@NonNull String message) {
                callback.onError(message);
            }
        });
    }

    /** One page of a subagent's transcript: its items and the cursor of the older page, if any. */
    public static final class ItemsPage {
        @NonNull public final List<ChatModels.Item> items;
        @Nullable public final Integer nextCursor;

        public ItemsPage(@NonNull List<ChatModels.Item> items, @Nullable Integer nextCursor) {
            this.items = items;
            this.nextCursor = nextCursor;
        }

        @NonNull
        public static ItemsPage fromJson(@NonNull JSONObject obj) {
            return new ItemsPage(ChatModels.Item.listFromJson(obj.optJSONArray("items")),
                obj.isNull("nextCursor") ? null : obj.optInt("nextCursor"));
        }
    }

    /** The read-only transcript of a subagent task ({@link ChatModels.Task#transcript}), newest page first. */
    public void fetchTaskItems(@NonNull String sessionId, @NonNull String transcript, int limit,
                               @Nullable Integer before, @NonNull Callback<ItemsPage> callback) {
        pool.execute(() -> {
            try {
                StringBuilder path = new StringBuilder("/v1/sessions/")
                    .append(URLEncoder.encode(sessionId, "UTF-8")).append("/tasks/")
                    .append(URLEncoder.encode(transcript, "UTF-8")).append("/items?limit=").append(limit);
                if (before != null) path.append("&before=").append(before);
                ItemsPage page = ItemsPage.fromJson(getJson(path.toString()));
                main.post(() -> callback.onSuccess(page));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /** The body of {@code POST /v1/sessions/ID/model}. */
    @NonNull
    static JSONObject modelBody(@NonNull String model) throws JSONException {
        return new JSONObject().put("model", model.trim());
    }

    /**
     * Asks the agent to switch model. The session's {@code model} changes when its next answer arrives. A refusal
     * (409 busy, 501 unsupported) comes back as the daemon's own reason.
     */
    public void setModel(@NonNull String sessionId, @NonNull String model, @NonNull Callback<Void> callback) {
        pool.execute(() -> {
            try {
                postFollowing(sessionId, "/model", modelBody(model));
                main.post(() -> callback.onSuccess(null));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /**
     * Asks the agent for another reasoning effort. The session's {@code effort} changes when the agent reports it. A
     * refusal (409 busy, 501 unsupported) comes back as the daemon's own reason.
     */
    void setEffort(@NonNull String sessionId, @NonNull String effort, @NonNull Callback<Void> callback) {
        pool.execute(() -> {
            try {
                postFollowing(sessionId, "/effort", new JSONObject().put("effort", effort));
                main.post(() -> callback.onSuccess(null));
            } catch (HttpError e) {
                if (e.code == 404 && e.body.isEmpty()) {
                    main.post(() -> callback.onError("The tmux-harness on that host is too old to switch the effort."));
                } else {
                    postError(callback, e);
                }
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /**
     * Posts to the session, and to the one that replaced it when the daemon says so: agy names its conversation
     * only with the first thing it is told.
     */
    private void postFollowing(@NonNull String sessionId, @NonNull String action, @NonNull JSONObject body)
        throws Exception {
        String id = sessionId;
        for (int n = 0; ; n++) {
            try {
                postJson("/v1/sessions/" + URLEncoder.encode(id, "UTF-8") + action, body);
                return;
            } catch (HttpError e) {
                String next = e.code == 404 && n < 3 ? ChatSessionResolver.replacedBy(e.body) : null;
                if (next == null || next.equals(id)) throw e;
                id = next;
            }
        }
    }

    /** The outcome of {@link #setPermissionMode}. */
    interface ModeCallback {
        /** The agent is in {@code mode} now. */
        void onSwitched(@NonNull String mode);

        /** The switch did not happen; {@code reachedMode} is where the agent ended up when the daemon says. */
        void onRefused(@NonNull String message, @Nullable String reachedMode);
    }

    /**
     * Asks a Claude session for a permission mode ({@code POST /v1/sessions/ID/mode}). The daemon only does it
     * while the agent is idle: 409 (busy, a dialog open, or the cycle did not reach the mode) comes back as a
     * refusal with its reason and the mode reached.
     */
    void setPermissionMode(@NonNull String sessionId, @NonNull String mode, @NonNull ModeCallback callback) {
        pool.execute(() -> {
            try {
                byte[] bytes = requestBytes("/v1/sessions/" + URLEncoder.encode(sessionId, "UTF-8") + "/mode", "POST",
                    "application/json", ChatPermissionMode.body(mode).toString().getBytes(StandardCharsets.UTF_8));
                String reached = ChatPermissionMode.reachedMode(new String(bytes, StandardCharsets.UTF_8));
                String result = reached != null ? reached : mode;
                main.post(() -> callback.onSwitched(result));
            } catch (HttpError e) {
                ChatPermissionMode.Refusal r = ChatPermissionMode.refusal(e.code, e.body);
                main.post(() -> callback.onRefused(r.message, r.reachedMode));
            } catch (Exception e) {
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                main.post(() -> callback.onRefused(msg, null));
            }
        });
    }

    /**
     * Completions for the composer ({@code GET /v1/sessions/ID/complete}): {@code kind} is {@code file} (the
     * {@code @} words) or {@code command} ({@code /}). The array is what the daemon sends; a daemon without the
     * endpoint answers 404, which arrives as {@link Callback#onNotFound}.
     */
    void complete(@NonNull String sessionId, @NonNull String kind, @NonNull String query, int limit,
                  @NonNull Callback<org.json.JSONArray> callback) {
        pool.execute(() -> {
            try {
                String path = "/v1/sessions/" + URLEncoder.encode(sessionId, "UTF-8") + "/complete?kind=" + kind
                    + "&limit=" + limit + "&q=" + URLEncoder.encode(query, "UTF-8");
                byte[] bytes = requestBytes(path, "GET", null, null);
                org.json.JSONArray array = new org.json.JSONArray(new String(bytes, StandardCharsets.UTF_8));
                main.post(() -> callback.onSuccess(array));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /** The newest page: {@code limit} items, more until it holds {@code turns} prompts (0: not asked for). */
    public void fetchMessages(@NonNull String sessionId, int limit, int turns,
                              @NonNull Callback<ChatModels.MessagesPage> callback) {
        fetchMessages(sessionId, limit, turns, null, null, callback);
    }

    /**
     * The page before the item {@code beforeId}, which is at the cursor {@code before}. The daemon answers 410
     * ({@link Callback#onGone}) when the conversation does not have that item any more.
     */
    public void fetchMessages(@NonNull String sessionId, int limit, int turns, @Nullable Integer before,
                              @Nullable String beforeId, @NonNull Callback<ChatModels.MessagesPage> callback) {
        pool.execute(() -> {
            try {
                StringBuilder path = new StringBuilder("/v1/sessions/")
                    .append(URLEncoder.encode(sessionId, "UTF-8"))
                    // Long tool bodies as previews; an opened row fetches the rest (fetchItem)
                    .append("/messages?compact=1&limit=").append(limit);
                if (turns > 0) path.append("&turns=").append(turns);
                if (before != null) path.append("&before=").append(before);
                if (beforeId != null) path.append("&beforeId=").append(URLEncoder.encode(beforeId, "UTF-8"));
                JSONObject obj = getJson(path.toString());
                ChatModels.Session session = ChatModels.Session.fromJson(obj.getJSONObject("session"));
                JSONArray arr = obj.optJSONArray("items");
                List<ChatModels.Item> items = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject itemJson = arr.optJSONObject(i);
                        if (itemJson != null) {
                            ChatModels.Item item = ChatModels.Item.fromJson(itemJson);
                            if (item != null) items.add(item);
                        }
                    }
                }
                Integer nextCursor = obj.isNull("nextCursor") ? null : obj.optInt("nextCursor");
                long byteOffset = obj.optLong("byteOffset", 0);
                String pendingPrompt = obj.isNull("pendingPrompt") ? null : obj.optString("pendingPrompt", "");
                if (pendingPrompt != null && pendingPrompt.isEmpty()) pendingPrompt = null;
                List<ChatModels.PendingAttachment> pendingAttachments =
                    ChatModels.PendingAttachment.listFromJson(obj.optJSONArray("pendingAttachments"));
                ChatModels.MessagesPage page = new ChatModels.MessagesPage(
                    session, items, nextCursor, byteOffset, pendingPrompt, pendingAttachments,
                    ChatModels.ImageChip.listFromJson(obj.optJSONArray("pendingChips")));
                main.post(() -> callback.onSuccess(page));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /** One item in full, for a preview ({@link ChatModels.Item#shortened}) that is opened. */
    void fetchItem(@NonNull String sessionId, @NonNull String itemId, @NonNull Callback<ChatModels.Item> callback) {
        pool.execute(() -> {
            try {
                ChatModels.Item item = ChatModels.Item.fromJson(getJson("/v1/sessions/"
                    + URLEncoder.encode(sessionId, "UTF-8") + "/items/"
                    + URLEncoder.encode(itemId, "UTF-8").replace("+", "%20")));
                if (item == null) throw new IOException("The host sent no such item");
                main.post(() -> callback.onSuccess(item));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    public static final class SessionSocket {
        private final ChatSocket ws;
        private final AtomicBoolean closed;

        SessionSocket(ChatSocket ws, @NonNull AtomicBoolean closed) {
            this.closed = closed;
            this.ws = ws;
        }

        public boolean isOpen() {
            return ws.isOpen();
        }

        public void sendDraft(@NonNull String text, boolean clearFirst) {
            sendDraft(text, clearFirst, null);
        }

        /** {@code replaces}: the pane's draft the user saw and edited, which the daemon may then clear. */
        public void sendDraft(@NonNull String text, boolean clearFirst, @Nullable String replaces) {
            try {
                JSONObject obj = new JSONObject();
                obj.put("type", "draft");
                obj.put("text", text);
                obj.put("clearFirst", clearFirst);
                if (replaces != null) obj.put("replaces", replaces);
                ws.sendText(obj.toString());
            } catch (Exception ignored) { }
        }

        /** {@code operationId}: this prompt's own id; the daemon types a prompt with the same id only once. */
        public void sendMessage(@NonNull String text, @NonNull List<String> imageIds, boolean clearFirst,
                                @Nullable String replaces, @Nullable String operationId) {
            try {
                JSONObject obj = new JSONObject();
                obj.put("type", "send");
                obj.put("text", text);
                JSONArray imgs = new JSONArray();
                for (String id : imageIds) imgs.put(id);
                obj.put("images", imgs);
                obj.put("clearFirst", clearFirst);
                if (replaces != null) obj.put("replaces", replaces);
                if (operationId != null) obj.put("operationId", operationId);
                ws.sendText(obj.toString());
            } catch (Exception ignored) { }
        }

        /** Answers all questions of an {@code AskUserQuestion} at once; {@code dialogId} as in {@link #sendResponse}. */
        public void sendAnswers(@NonNull JSONArray answers, @Nullable String dialogId) {
            try {
                JSONObject obj = new JSONObject();
                obj.put("type", "respond");
                obj.put("action", "answers");
                obj.put("answers", answers);
                if (dialogId != null) obj.put("dialogId", dialogId);
                ws.sendText(obj.toString());
            } catch (Exception ignored) { }
        }

        /** {@code dialogId}: the dialog the user saw ({@link ChatModels.ApprovalDialog#id}), or null. */
        public void sendResponse(@NonNull String action, @Nullable String text, @Nullable String dialogId) {
            try {
                JSONObject obj = new JSONObject();
                obj.put("type", "respond");
                obj.put("action", action);
                if (text != null) obj.put("text", text);
                if (dialogId != null) obj.put("dialogId", dialogId);
                ws.sendText(obj.toString());
            } catch (Exception ignored) { }
        }

        /** Closes the stream; its listener hears nothing more. Call it on the main thread, as the listener is. */
        public void close() {
            closed.set(true);
            ws.close();
        }
    }

    /** What {@code GET /v1/panels/PANE/stream} sends: JSON text frames, then the close when the pane is gone. */
    public interface PanelListener {
        void onMessage(@NonNull String json);
        void onClosed(@NonNull String reason);
    }

    /** The open stream of one panel; {@link #close} ends it. */
    public static final class PanelSocket {
        private final ChatSocket ws;

        PanelSocket(ChatSocket ws) {
            this.ws = ws;
        }

        public void close() {
            ws.close();
        }
    }

    /** Streams a panel's lines ({@code GET /v1/panels/PANE/stream}); callbacks run on the main thread. */
    @NonNull
    public PanelSocket openPanelStream(@NonNull String paneId, @NonNull PanelListener listener) {
        ChatSocket ws = openSocket(panelPath(paneId, "stream"),
            new ChatSocket.Listener() {
                @Override public void onOpen() { }

                @Override public void onText(@NonNull String text) {
                    main.post(() -> listener.onMessage(text));
                }

                @Override public void onClosed(@NonNull String reason) {
                    main.post(() -> listener.onClosed(reason));
                }
            });
        return new PanelSocket(ws);
    }

    @NonNull
    private ChatSocket openSocket(@NonNull String path, @NonNull ChatSocket.Listener listener) {
        return gatewayHost != null ? ChatGateway.get().open(gatewayHost, path, listener)
            : new ChatWebSocket(baseUrl, unixSocketPath, token, path, listener);
    }

    /** Kills a panel's pane, running or not ({@code POST /v1/panels/PANE/close}). */
    public void closePanel(@NonNull String paneId, @NonNull Callback<Void> callback) {
        pool.execute(() -> {
            try {
                postJson(panelPath(paneId, "close"), new JSONObject());
                main.post(() -> callback.onSuccess(null));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /** Sends Ctrl-C to a panel's running command ({@code POST /v1/panels/PANE/stop}); the pane stays. */
    public void stopPanel(@NonNull String paneId, @NonNull Callback<Void> callback) {
        pool.execute(() -> {
            try {
                postJson(panelPath(paneId, "stop"), new JSONObject());
                main.post(() -> callback.onSuccess(null));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /** {@code /v1/panels/PANE/ACTION} with the pane id URL-encoded like the other pane routes. */
    @NonNull
    static String panelPath(@NonNull String paneId, @NonNull String action) {
        try {
            return "/v1/panels/" + URLEncoder.encode(paneId, "UTF-8") + "/" + action;
        } catch (Exception e) {
            return "/v1/panels/" + paneId + "/" + action;
        }
    }

    @NonNull
    public SessionSocket connectSessionSocket(@NonNull String sessionId, long byteOffset,
                                              @NonNull StreamListener listener) {
        String path;
        try {
            path = "/v1/sessions/" + URLEncoder.encode(sessionId, "UTF-8") + "/ws?compact=1&deltas=1&offset=" + byteOffset;
        } catch (Exception e) {
            path = "/v1/sessions/" + sessionId + "/ws?compact=1&deltas=1&offset=" + byteOffset;
        }
        // What is on its way when the caller closes the socket belongs to a conversation no longer shown
        AtomicBoolean closed = new AtomicBoolean();
        Consumer<Runnable> deliver = call -> main.post(() -> {
            if (!closed.get()) call.run();
        });
        ChatDeltas deltas = new ChatDeltas();
        ChatSocket ws = openSocket(path, new ChatSocket.Listener() {
            @Override
            public void onOpen() {
                deliver.accept(listener::onOpen);
            }

            @Override
            public void onText(@NonNull String payload) {
                try {
                    onObject(new JSONObject(payload));
                } catch (JSONException ignored) { }
            }

            @Override
            public void onObject(@NonNull JSONObject obj) {
                try {
                    String type = obj.optString("type", "");
                    String answered = obj.isNull("operationId") ? null : obj.optString("operationId", null);
                    if (answered != null) deliver.accept(() -> listener.onAnswered(answered));
                    if ("ready".equals(type)) {
                        long offset = obj.optLong("byteOffset", -1);
                        deliver.accept(() -> listener.onReady(offset));
                    } else if ("item".equals(type) || "item.append".equals(type) || "item.patch".equals(type)) {
                        JSONObject itemObj = deltas.apply(obj);
                        long offset = obj.optLong("byteOffset", -1);
                        if (itemObj == null && !"item".equals(type)) {
                            // The version it builds on is not here any more
                            fetchItem(sessionId, obj.optString("id"), new Callback<ChatModels.Item>() {
                                @Override
                                public void onSuccess(ChatModels.Item item) {
                                    if (!closed.get()) listener.onItem(item, offset);
                                }

                                @Override
                                public void onError(@NonNull String message) { }
                            });
                        } else if (itemObj != null) {
                            ChatModels.Item item = ChatModels.Item.fromJson(itemObj);
                            if (item != null) deliver.accept(() -> listener.onItem(item, offset));
                        }
                    } else if ("state".equals(type)) {
                        String state = obj.isNull("state") ? null : obj.optString("state", null);
                        String prompt = obj.isNull("prompt") ? null : obj.optString("prompt", null);
                        String modal = obj.isNull("modal") ? null : obj.optString("modal", null);
                        String paneError = obj.isNull("paneError") ? null : obj.optString("paneError", null);
                        ChatModels.ApprovalDialog dialog = ChatModels.ApprovalDialog.fromJson(obj.optJSONObject("dialog"));
                        boolean queued = obj.optBoolean("queued", false);
                        boolean canBackground = obj.optBoolean("canBackground", false);
                        boolean compacting = obj.optBoolean("compacting", false);
                        int queueSize = Math.max(0, obj.optInt("queueSize", 0));
                        org.json.JSONArray texts = obj.optJSONArray("queue");
                        List<String> queue = texts != null ? new ArrayList<>() : null;
                        for (int i = 0; texts != null && i < texts.length(); i++) queue.add(texts.optString(i, ""));
                        ChatTakeBack takeBack = ChatTakeBack.fromJson(obj.optJSONObject("takeBack"));
                        deliver.accept(() -> {
                            listener.onCompacting(compacting);
                            listener.onQueueSize(queueSize);
                            listener.onTakeBack(takeBack);
                            listener.onQueue(queue, queued || queueSize > 0);
                            listener.onState(state, prompt, modal, paneError, dialog, queued, canBackground);
                        });
                    } else if ("draft".equals(type)) {
                        String text = obj.isNull("text") ? "" : obj.optString("text", "");
                        List<ChatModels.PendingAttachment> attachments =
                            ChatModels.PendingAttachment.listFromJson(obj.optJSONArray("attachments"));
                        List<ChatModels.ImageChip> chips =
                            ChatModels.ImageChip.listFromJson(obj.optJSONArray("chips"));
                        deliver.accept(() -> listener.onDraft(text, attachments, chips));
                    } else if ("sent".equals(type)) {
                        boolean delivered = obj.optBoolean("delivered", false);
                        boolean queued = obj.optBoolean("queued", false);
                        boolean steered = obj.optBoolean("steered", false);
                        boolean verified = obj.optBoolean("verified", false);
                        deliver.accept(() -> listener.onSent(delivered, queued, steered, verified));
                    } else if ("error".equals(type)) {
                        String code = obj.isNull("code") ? null : obj.optString("code", null);
                        String msg = obj.optString("message", "Unknown error");
                        deliver.accept(() -> listener.onError(code, msg));
                    }
                } catch (Exception ignored) { }
            }

            @Override
            public void onClosed(@NonNull String reason) {
                deliver.accept(() -> listener.onDisconnected(reason));
            }
        });
        return new SessionSocket(ws, closed);
    }

    /** Makes {@code bitmap} the thumbnail of {@code relativeUrl}: an image the phone already has needs no fetch. */
    public void seedBitmap(@NonNull String relativeUrl, int maxWidth, @NonNull Bitmap bitmap) {
        imageCache.put(relativeUrl + "?w=" + maxWidth, bitmap);
    }

    public void loadBitmap(@NonNull String relativeUrl, int maxWidth, @NonNull Callback<Bitmap> callback) {
        String key = relativeUrl + "?w=" + maxWidth;
        Bitmap cached = imageCache.get(key);
        if (cached != null) {
            callback.onSuccess(cached);
            return;
        }
        pool.execute(() -> {
            try {
                String path = maxWidth > 0 ? relativeUrl + "?w=" + maxWidth : relativeUrl;
                byte[] bytes = requestBytes(path, "GET", null, null);
                int targetMax = maxWidth > 0 ? Math.min(maxWidth, 2048) : 2048;
                Bitmap bitmap = decodeDownsampled(bytes, targetMax);
                if (bitmap == null) throw new IOException("Invalid image data");
                imageCache.put(key, bitmap);
                main.post(() -> callback.onSuccess(bitmap));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    @Nullable
    static Bitmap decodeDownsampled(@NonNull byte[] bytes, int maxDimPx) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        int w = bounds.outWidth;
        int h = bounds.outHeight;
        if (w <= 0 || h <= 0) return null;
        int sample = 1;
        int limit = Math.max(64, maxDimPx);
        while ((w / sample) > limit || (h / sample) > limit) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
    }

    public void uploadFile(@NonNull String sessionId, @NonNull String mimeType,
                           @Nullable String filename, @NonNull byte[] bytes,
                           @NonNull Callback<String> callback) {
        uploadFileWithPath(sessionId, mimeType, filename, bytes, new Callback<String[]>() {
            @Override
            public void onSuccess(String[] result) {
                callback.onSuccess(result[0]);
            }

            @Override
            public void onError(@NonNull String message) {
                callback.onError(message);
            }
        });
    }

    /** Bytes of a request body written so far, reported on the main thread as they go out. */
    public interface UploadProgress {
        void onProgress(long sent);
    }

    /** Like {@link #uploadFile}, reporting the bytes sent; {@code progress} may be null. */
    public void uploadFile(@NonNull String sessionId, @NonNull String mimeType,
                           @Nullable String filename, @NonNull byte[] bytes,
                           @Nullable UploadProgress progress, @NonNull Callback<String> callback) {
        uploadFileWithPath(sessionId, mimeType, filename, bytes, progress, new Callback<String[]>() {
            @Override
            public void onSuccess(String[] result) {
                callback.onSuccess(result[0]);
            }

            @Override
            public void onError(@NonNull String message) {
                callback.onError(message);
            }
        });
    }

    /** Like {@link #uploadFile}; the result is {@code {id, path}}, the path being the file on the host. */
    public void uploadFileWithPath(@NonNull String sessionId, @NonNull String mimeType,
                                   @Nullable String filename, @NonNull byte[] bytes,
                                   @NonNull Callback<String[]> callback) {
        uploadFileWithPath(sessionId, mimeType, filename, bytes, null, callback);
    }

    public void uploadFileWithPath(@NonNull String sessionId, @NonNull String mimeType,
                                   @Nullable String filename, @NonNull byte[] bytes,
                                   @Nullable UploadProgress progress, @NonNull Callback<String[]> callback) {
        pool.execute(() -> {
            try {
                String path = "/v1/sessions/" + URLEncoder.encode(sessionId, "UTF-8") + "/upload";
                byte[] resp = requestBytes(path, "POST", mimeType, filename, bytes, progress);
                JSONObject obj = new JSONObject(new String(resp, StandardCharsets.UTF_8));
                String[] result = {obj.getString("id"), obj.optString("path", "")};
                main.post(() -> callback.onSuccess(result));
            } catch (Exception e) {
                postSendError(callback, e);
            }
        });
    }

    /** The daemon this client talks to. */
    @NonNull
    String endpoint() {
        return baseUrl;
    }

    /** Whether the daemon still has the uploaded file {@code id}. Asks for it by its tag, so nothing is downloaded. */
    void hasUpload(@NonNull String id, @NonNull Callback<Boolean> callback) {
        pool.execute(() -> {
            try {
                boolean has;
                try {
                    requestBytes("/v1/images/" + URLEncoder.encode(id, "UTF-8"), "GET", null, null, null, null,
                        new Tags("\"" + id + "\""));
                    has = true;
                } catch (HttpError e) {
                    if (e.code != 404) throw e;
                    has = false;
                }
                boolean found = has;
                main.post(() -> callback.onSuccess(found));
            } catch (Exception e) {
                postSendError(callback, e);
            }
        });
    }

    /** The daemon's report on a send: see {@link StreamListener#onSent}. */
    public interface SendReportListener {
        void onSent(boolean delivered, boolean queued, boolean steered, boolean verified);
    }

    /** Receives the daemon's report on an HTTP send; null: none. */
    @Nullable
    public SendReportListener sendReportListener;

    public void sendMessage(@NonNull String sessionId, @NonNull String text, @NonNull List<String> imageIds,
                            @NonNull Callback<Void> callback) {
        sendMessage(sessionId, text, imageIds, true, false, callback);
    }

    public void sendMessage(@NonNull String sessionId, @NonNull String text, @NonNull List<String> imageIds,
                            boolean submit, boolean clearFirst, @NonNull Callback<Void> callback) {
        sendMessage(sessionId, text, imageIds, submit, clearFirst, null, null, callback);
    }

    /**
     * {@code replaces}: the pane's draft the user saw and edited, which the daemon may then clear.
     * {@code operationId}: the prompt's own id, see {@link #fetchSendOutcome}; null for a draft.
     */
    public void sendMessage(@NonNull String sessionId, @NonNull String text, @NonNull List<String> imageIds,
                            boolean submit, boolean clearFirst, @Nullable String replaces,
                            @Nullable String operationId, @NonNull Callback<Void> callback) {
        pool.execute(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("text", text);
                JSONArray imgs = new JSONArray();
                for (String id : imageIds) imgs.put(id);
                body.put("images", imgs);
                body.put("submit", submit);
                body.put("clearFirst", clearFirst);
                if (replaces != null) body.put("replaces", replaces);
                if (operationId != null) body.put("operationId", operationId);
                byte[] reply = requestBytes("/v1/sessions/" + URLEncoder.encode(sessionId, "UTF-8") + "/send", "POST",
                    "application/json", body.toString().getBytes(StandardCharsets.UTF_8));
                JSONObject report = null;
                try {
                    if (reply != null && reply.length > 0) report = new JSONObject(new String(reply, StandardCharsets.UTF_8));
                } catch (Exception ignored) { }
                JSONObject r = report;
                main.post(() -> {
                    if (r != null && sendReportListener != null) {
                        sendReportListener.onSent(r.optBoolean("delivered", false), r.optBoolean("queued", false),
                            r.optBoolean("steered", false), r.optBoolean("verified", false));
                    }
                    callback.onSuccess(null);
                });
            } catch (Exception e) {
                postSendError(callback, e);
            }
        });
    }

    /** Hears the prompts that were taken back, or why not. */
    interface TakenListener {
        void onAnswer(@Nullable List<String> prompts, @Nullable ChatTakeBack.Refusal refusal);
    }

    /**
     * Takes prompts out of the agent's queue: {@code queueId}, or all for null. Asked again with the same
     * {@code operationId} the daemon gives the same answer, see {@link ChatTakeBack#request}.
     */
    void takeQueued(@NonNull String sessionId, @Nullable String queueId, @NonNull String operationId,
                    @NonNull TakenListener listener) {
        pool.execute(() -> {
            List<String> prompts = null;
            ChatTakeBack.Refusal refusal = null;
            try {
                JSONObject body = new JSONObject().put("operationId", operationId);
                if (queueId != null) body.put("id", queueId);
                byte[] reply = requestBytes("/v1/sessions/" + URLEncoder.encode(sessionId, "UTF-8") + "/queue/take",
                    "POST", "application/json", body.toString().getBytes(StandardCharsets.UTF_8));
                JSONArray given = new JSONObject(new String(reply, StandardCharsets.UTF_8)).getJSONArray("prompts");
                prompts = new ArrayList<>();
                for (int i = 0; i < given.length(); i++) prompts.add(given.getString(i));
            } catch (HttpError e) {
                refusal = ChatTakeBack.Refusal.of(e.code, e.body);
            } catch (org.json.JSONException e) {
                // Cut off on the way
                prompts = null;
                refusal = new ChatTakeBack.Refusal(ChatSendTracking.NO_ANSWER, true, false);
            } catch (Exception e) {
                refusal = ChatTakeBack.Refusal.of(e);
            }
            List<String> taken = prompts;
            ChatTakeBack.Refusal why = refusal;
            main.post(() -> listener.onAnswer(taken, why));
        });
    }

    /** What became of a send ({@code GET /v1/operations/ID}). */
    public static final class SendOutcome {
        enum State {
            RUNNING, SENT, FAILED,
            /** The daemon knows of no such send. */
            NEVER_CAME,
            /** An older daemon, which does not know what an id is. */
            UNSUPPORTED
        }

        @NonNull final State state;
        /** SENT: the daemon's report, see {@link StreamListener#onSent}. */
        final boolean delivered, queued, steered, verified;
        /** FAILED: why, and whether the agent may have the prompt all the same. */
        @Nullable final String code;
        @NonNull final String message;
        final boolean mayHaveArrived;

        private SendOutcome(@NonNull State state, @NonNull JSONObject detail) {
            this.state = state;
            delivered = detail.optBoolean("delivered", false);
            queued = detail.optBoolean("queued", false);
            steered = detail.optBoolean("steered", false);
            verified = detail.optBoolean("verified", false);
            code = detail.isNull("code") ? null : detail.optString("code", null);
            message = detail.optString("message", "Unknown error");
            mayHaveArrived = detail.optBoolean("duplicateRisk", false);
        }
    }

    /** Asks what became of the send with this id, after its answer was lost with the connection. */
    public void fetchSendOutcome(@NonNull String operationId, @NonNull Callback<SendOutcome> callback) {
        pool.execute(() -> {
            try {
                SendOutcome outcome;
                try {
                    byte[] reply = requestBytes("/v1/operations/" + URLEncoder.encode(operationId, "UTF-8"), "GET",
                        null, null);
                    JSONObject obj = new JSONObject(new String(reply, StandardCharsets.UTF_8));
                    String state = obj.optString("state", "");
                    JSONObject detail = obj.optJSONObject("sent".equals(state) ? "result" : "error");
                    outcome = new SendOutcome("sent".equals(state) ? SendOutcome.State.SENT
                        : "failed".equals(state) ? SendOutcome.State.FAILED : SendOutcome.State.RUNNING,
                        detail != null ? detail : new JSONObject());
                } catch (HttpError e) {
                    if (e.code != 404) throw e;
                    outcome = new SendOutcome(e.body.contains("operation_unknown")
                        ? SendOutcome.State.NEVER_CAME : SendOutcome.State.UNSUPPORTED, new JSONObject());
                }
                SendOutcome found = outcome;
                main.post(() -> callback.onSuccess(found));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /**
     * {@code dialogId}: the dialog the user saw ({@link ChatModels.ApprovalDialog#id}), or null. The daemon answers
     * 409 when it is not open any more, instead of answering the next one.
     */
    public void sendResponse(@NonNull String sessionId, @NonNull String action, @Nullable String text,
                             @Nullable String dialogId, @NonNull Callback<Void> callback) {
        pool.execute(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("action", action);
                if (text != null) body.put("text", text);
                if (dialogId != null) body.put("dialogId", dialogId);
                postJson("/v1/sessions/" + URLEncoder.encode(sessionId, "UTF-8") + "/respond", body);
                main.post(() -> callback.onSuccess(null));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /** Answers all questions of an {@code AskUserQuestion} at once ({@code action: "answers"}). */
    public void sendAnswers(@NonNull String sessionId, @NonNull JSONArray answers, @Nullable String dialogId,
                            @NonNull Callback<Void> callback) {
        pool.execute(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("action", "answers");
                body.put("answers", answers);
                if (dialogId != null) body.put("dialogId", dialogId);
                postJson("/v1/sessions/" + URLEncoder.encode(sessionId, "UTF-8") + "/respond", body);
                main.post(() -> callback.onSuccess(null));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /**
     * Suspends the tmux clients of this connection ({@code POST /v1/clients/suspend}); the daemon only touches the
     * clients on the caller's own ssh connection. Answers with the ttys it suspended. An older daemon answers 404,
     * which arrives as {@link Callback#onNotFound}.
     */
    public void suspendClients(@NonNull Callback<List<String>> callback) {
        clientsRequest("/v1/clients/suspend", "suspended", callback);
    }

    /** A shorter (or longer) read timeout for this client's requests, for the liveness probe. */
    public ChatClient setReadTimeoutMs(int timeoutMs) {
        readTimeoutMs = timeoutMs;
        return this;
    }

    /**
     * Whether the connection to the daemon is alive: it answered, with anything. {@code resume} probes with
     * {@code POST /v1/clients/resume} (what the app calls anyway for a suspended host), else with a cheap
     * {@code GET /v1/sessions?summary=1}. An HTTP error (also 404) is an answer; only a connection error or a
     * timeout is false, which means the ssh connection that forwards the socket is dead. Always
     * {@link Callback#onSuccess}.
     */
    public void probe(boolean resume, @NonNull Callback<Boolean> callback) {
        pool.execute(() -> {
            boolean alive;
            try {
                if (resume) requestBytes("/v1/clients/resume", "POST", "application/json",
                    new JSONObject().toString().getBytes(StandardCharsets.UTF_8));
                else requestBytes("/v1/sessions?summary=1", "GET", null, null);
                alive = true;
            } catch (HttpError e) {
                alive = true;
            } catch (Exception e) {
                alive = false;
            }
            final boolean result = alive;
            main.post(() -> callback.onSuccess(result));
        });
    }

    /** Resumes what {@link #suspendClients} suspended ({@code POST /v1/clients/resume}). */
    public void resumeClients(@NonNull Callback<List<String>> callback) {
        clientsRequest("/v1/clients/resume", "resumed", callback);
    }

    /**
     * Whether tmux ignores the size of this connection's clients ({@code POST /v1/clients/ignore-size} and
     * {@code /use-size}). Answers with the ttys that are now in that state; empty when no client is attached yet. An
     * older daemon answers 404.
     */
    public void setIgnoreClientSize(boolean ignore, @NonNull Callback<List<String>> callback) {
        clientsRequest(ignore ? "/v1/clients/ignore-size" : "/v1/clients/use-size", "clients", callback);
    }

    private void clientsRequest(@NonNull String path, @NonNull String key, @NonNull Callback<List<String>> callback) {
        pool.execute(() -> {
            try {
                byte[] bytes = requestBytes(path, "POST", "application/json",
                    new JSONObject().toString().getBytes(StandardCharsets.UTF_8));
                List<String> ttys = parseTtys(bytes, key);
                main.post(() -> callback.onSuccess(ttys));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /** The strings of {@code key} in the daemon's answer; empty for an empty or unexpected body. */
    @NonNull
    static List<String> parseTtys(@Nullable byte[] body, @NonNull String key) {
        List<String> ttys = new ArrayList<>();
        if (body == null || body.length == 0) return ttys;
        try {
            JSONArray array = new JSONObject(new String(body, StandardCharsets.UTF_8)).optJSONArray(key);
            if (array != null)
                for (int i = 0; i < array.length(); i++) ttys.add(array.optString(i));
        } catch (JSONException ignored) { }
        return ttys;
    }

    public void focusSession(@NonNull String sessionId, @NonNull Callback<Void> callback) {
        pool.execute(() -> {
            try {
                postJson("/v1/sessions/" + URLEncoder.encode(sessionId, "UTF-8") + "/focus", new JSONObject());
                main.post(() -> callback.onSuccess(null));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    public static final class DirEntry {
        @NonNull public final String name;
        @NonNull public final String path;
        public final boolean isGitRepo;

        DirEntry(@NonNull String name, @NonNull String path, boolean isGitRepo) {
            this.name = name;
            this.path = path;
            this.isGitRepo = isGitRepo;
        }
    }

    public static final class DirListing {
        @NonNull public final String current;
        @NonNull public final String displayPath;
        @Nullable public final String parent;
        @NonNull public final List<DirEntry> entries;

        DirListing(@NonNull String current, @NonNull String displayPath,
                   @Nullable String parent, @NonNull List<DirEntry> entries) {
            this.current = current;
            this.displayPath = displayPath;
            this.parent = parent;
            this.entries = entries;
        }
    }

    public void listDirs(@Nullable String path, @Nullable String query, @NonNull Callback<DirListing> callback) {
        pool.execute(() -> {
            try {
                StringBuilder url = new StringBuilder("/v1/dirs?");
                boolean needAmp = false;
                if (path != null && !path.trim().isEmpty()) {
                    url.append("path=").append(URLEncoder.encode(path.trim(), "UTF-8"));
                    needAmp = true;
                }
                if (query != null && !query.trim().isEmpty()) {
                    if (needAmp) url.append('&');
                    url.append("q=").append(URLEncoder.encode(query.trim(), "UTF-8"));
                }
                JSONObject obj = getJson(url.toString());
                JSONArray arr = obj.optJSONArray("entries");
                List<DirEntry> entries = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject e = arr.optJSONObject(i);
                        if (e == null) continue;
                        entries.add(new DirEntry(
                            e.optString("name", ""),
                            e.optString("path", ""),
                            e.optBoolean("isGitRepo", false)
                        ));
                    }
                }
                DirListing listing = new DirListing(
                    obj.optString("current", "~"),
                    obj.optString("displayPath", "~"),
                    obj.isNull("parent") ? null : obj.optString("parent", null),
                    entries
                );
                main.post(() -> callback.onSuccess(listing));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /**
     * One agent's usage as {@code GET /v1/usage} and the {@code usage.updated} event send it. The pace fields come
     * from daemons that know the weekly pace; older ones leave them null.
     */
    public static final class AgentUsage {
        @NonNull public final String agentId;
        @Nullable public final Integer primaryPercent;
        @Nullable public final Integer secondaryPercent;
        @Nullable public final String reset;
        /** Weekly usage in percent, when the daemon knows which window is the weekly one. */
        @Nullable public final Double weeklyPercent;
        /** When the weekly window resets, ISO 8601 UTC. */
        @Nullable public final String weeklyResetAt;
        /** Weekly usage minus the share of the week gone, in percentage points; null when unknown. */
        @Nullable public final Double pace;
        /** {@code builtin} or {@code homeassistant}; null without a pace. */
        @Nullable public final String paceSource;
        /** The resets the account has saved up; null when nothing is known of them. */
        @Nullable final ChatSavedResets resets;

        AgentUsage(@NonNull String agentId, @Nullable Integer primaryPercent,
                   @Nullable Integer secondaryPercent, @Nullable String reset) {
            this(agentId, primaryPercent, secondaryPercent, reset, null, null, null, null, null);
        }

        AgentUsage(@NonNull String agentId, @Nullable Integer primaryPercent, @Nullable Integer secondaryPercent,
                   @Nullable String reset, @Nullable Double weeklyPercent, @Nullable String weeklyResetAt,
                   @Nullable Double pace, @Nullable String paceSource, @Nullable ChatSavedResets resets) {
            this.agentId = agentId;
            this.primaryPercent = primaryPercent;
            this.secondaryPercent = secondaryPercent;
            this.reset = reset;
            this.weeklyPercent = weeklyPercent;
            this.weeklyResetAt = weeklyResetAt;
            this.pace = pace;
            this.paceSource = paceSource;
            this.resets = resets;
        }

        /** One entry of the {@code usage} array; null without an {@code agentId}. */
        @Nullable
        static AgentUsage fromJson(@Nullable JSONObject o) {
            if (o == null) return null;
            String id = o.optString("agentId", "");
            if (id.isEmpty()) return null;
            Integer p = o.isNull("primaryPercent") ? null : o.optInt("primaryPercent");
            Integer s = o.isNull("secondaryPercent") ? null : o.optInt("secondaryPercent");
            String reset = o.isNull("reset") ? null : o.optString("reset", null);
            Double pace = number(o, "pace");
            String source = o.isNull("paceSource") ? null : o.optString("paceSource", null);
            // A pace without a source is not trusted
            if (pace == null || source == null || source.isEmpty()) {
                pace = null;
                source = null;
            }
            String weeklyReset = o.isNull("weeklyResetAt") ? null : o.optString("weeklyResetAt", null);
            return new AgentUsage(id, p, s, reset, number(o, "weeklyPercent"), weeklyReset, pace, source,
                ChatSavedResets.fromJson(o.optJSONObject("resets")));
        }

        @Nullable
        private static Double number(@NonNull JSONObject o, @NonNull String key) {
            if (o.isNull(key) || !o.has(key)) return null;
            double v = o.optDouble(key, Double.NaN);
            return Double.isNaN(v) || Double.isInfinite(v) ? null : v;
        }

        /** The entries of a {@code usage} array by agent id. */
        @NonNull
        static java.util.Map<String, AgentUsage> parseList(@Nullable JSONArray arr) {
            java.util.Map<String, AgentUsage> map = new java.util.HashMap<>();
            if (arr == null) return map;
            for (int i = 0; i < arr.length(); i++) {
                AgentUsage u = fromJson(arr.optJSONObject(i));
                if (u != null) map.put(u.agentId, u);
            }
            return map;
        }
    }

    /** Uses a saved reset of an account's limits, see {@link ChatResetUse}, which is the only one to call this. */
    void useReset(@NonNull String agentId, @NonNull ChatResetUse.Pending use,
                  @NonNull java.util.function.Consumer<ChatResetUse.Answer> listener) {
        pool.execute(() -> {
            ChatResetUse.Answer answer;
            try {
                JSONObject body = new JSONObject().put("operationId", use.operationId).put("available", use.available);
                if (use.kind != null) body.put("id", use.kind);
                answer = ChatResetUse.Answer.of(postJsonForObject(
                    "/v1/usage/" + URLEncoder.encode(agentId, "UTF-8") + "/reset", body));
            } catch (HttpError e) {
                answer = ChatResetUse.Answer.of(e.code, e.body);
            } catch (JSONException e) {
                // Cut off on the way
                answer = ChatResetUse.Answer.lost();
            } catch (Exception e) {
                answer = ChatResetUse.Answer.of(e);
            }
            ChatResetUse.Answer told = answer;
            main.post(() -> listener.accept(told));
        });
    }

    public void fetchUsage(@NonNull Callback<java.util.Map<String, AgentUsage>> callback) {
        fetchUsage(null, callback);
    }

    public void fetchUsage(@Nullable java.util.Map<String, String> customCommands,
                           @NonNull Callback<java.util.Map<String, AgentUsage>> callback) {
        pool.execute(() -> {
            try {
                JSONObject obj;
                if (customCommands != null && !customCommands.isEmpty()) {
                    JSONObject body = new JSONObject();
                    JSONObject cmds = new JSONObject();
                    for (Map.Entry<String, String> e : customCommands.entrySet()) {
                        if (e.getKey() != null && e.getValue() != null && !e.getValue().trim().isEmpty()) {
                            cmds.put(e.getKey(), e.getValue().trim());
                        }
                    }
                    body.put("commands", cmds);
                    obj = postJsonForObject("/v1/usage", body);
                } else {
                    obj = getJson("/v1/usage");
                }
                java.util.Map<String, AgentUsage> map = AgentUsage.parseList(obj.optJSONArray("usage"));
                main.post(() -> callback.onSuccess(map));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    public void createSession(@NonNull String agent, @Nullable String command, @Nullable String cwd,
                              @Nullable String tmuxSession, @NonNull Callback<ChatModels.Session> callback) {
        createSession(agent, command, cwd, tmuxSession, null, null, callback);
    }

    public void createSession(@NonNull String agent, @Nullable String command, @Nullable String cwd,
                              @Nullable String tmuxSession, @Nullable String agentId,
                              @NonNull Callback<ChatModels.Session> callback) {
        createSession(agent, command, cwd, tmuxSession, agentId, null, callback);
    }

    /**
     * Starts an agent in a new tmux window. {@code agentId} names a configured agent of the host's daemon (from
     * {@link #listAgents}); an older daemon ignores it.
     */
    public void createSession(@NonNull String agent, @Nullable String command, @Nullable String cwd,
                              @Nullable String tmuxSession, @Nullable String agentId, @Nullable String model,
                              @NonNull Callback<ChatModels.Session> callback) {
        pool.execute(() -> {
            try {
                JSONObject body = createBody(agent, command, cwd, tmuxSession, agentId, model);
                JSONObject resp = postJsonForObject("/v1/sessions/new", body);
                ChatModels.Session created = ChatModels.Session.fromJson(resp);
                main.post(() -> callback.onSuccess(created));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /** The body of {@code POST /v1/sessions/new}; {@code model} is left out unless given. */
    @NonNull
    static JSONObject createBody(@NonNull String agent, @Nullable String command, @Nullable String cwd,
                                 @Nullable String tmuxSession, @Nullable String agentId, @Nullable String model)
        throws JSONException {
        JSONObject body = new JSONObject();
        body.put("agent", agent);
        if (agentId != null && !agentId.trim().isEmpty()) body.put("agentId", agentId.trim());
        if (command != null && !command.trim().isEmpty()) body.put("command", command.trim());
        if (cwd != null && !cwd.trim().isEmpty()) body.put("cwd", cwd.trim());
        if (tmuxSession != null && !tmuxSession.trim().isEmpty()) body.put("tmuxSession", tmuxSession.trim());
        if (model != null && !model.trim().isEmpty()) body.put("model", model.trim());
        return body;
    }

    /**
     * Opens a window with the user's shell in {@code cwd}, in the tmux session of {@code pane}, and makes it the
     * current one there. Answers its window ID. A daemon without the endpoint answers {@link Callback#onNotFound}.
     */
    public void createWindow(@NonNull String cwd, @NonNull String pane, @NonNull Callback<String> callback) {
        pool.execute(() -> {
            try {
                String window = postJsonForObject("/v1/windows/new",
                    new JSONObject().put("cwd", cwd).put("pane", pane)).getString("windowId");
                main.post(() -> callback.onSuccess(window));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /** What closing a conversation returns: the token that reopens it, when it can be reopened. */
    public static final class CloseResult {
        /** Whether {@link #token} can reopen the conversation. */
        public final boolean resumable;
        /** For {@link #resumeSession}; null when the conversation cannot be resumed. */
        @Nullable public final String token;
        /** The daemon's name for the conversation: its title, else its window name. */
        @NonNull public final String label;

        CloseResult(boolean resumable, @Nullable String token, @NonNull String label) {
            this.resumable = resumable && token != null;
            this.token = token;
            this.label = label;
        }
    }

    /** The answer of {@code POST /v1/sessions/{id}/close}. */
    @NonNull
    static CloseResult parseCloseResult(@NonNull JSONObject obj) {
        String token = obj.isNull("resume") ? null : obj.optString("resume", "");
        if (token != null && token.isEmpty()) token = null;
        return new CloseResult(obj.optBoolean("resumable", token != null), token, obj.optString("label", ""));
    }

    /** The body of {@code POST /v1/sessions/resume}. */
    @NonNull
    static JSONObject resumeBody(@NonNull String token) throws JSONException {
        return new JSONObject().put("token", token);
    }

    /**
     * Closes a conversation: the daemon kills its tmux pane and, when the agent can continue the conversation,
     * returns a token for {@link #resumeSession}. An older daemon answers 404.
     */
    public void closeSession(@NonNull String sessionId, @NonNull Callback<CloseResult> callback) {
        pool.execute(() -> {
            try {
                JSONObject resp = postJsonForObject(
                    "/v1/sessions/" + URLEncoder.encode(sessionId, "UTF-8") + "/close", new JSONObject());
                CloseResult result = parseCloseResult(resp);
                main.post(() -> callback.onSuccess(result));
            } catch (Exception e) {
                postReason(callback, e);
            }
        });
    }

    /**
     * Moves the tmux window of a conversation next to the window of another one on the same host, which is what
     * orders the conversations list. The daemon answers 409 for a window of another tmux session.
     */
    public void moveSession(@NonNull String sessionId, @NonNull String body, @NonNull Callback<Boolean> callback) {
        pool.execute(() -> {
            try {
                JSONObject resp = postJsonForObject(
                    "/v1/sessions/" + URLEncoder.encode(sessionId, "UTF-8") + "/move", new JSONObject(body));
                boolean moved = resp.optBoolean("moved", true);
                main.post(() -> callback.onSuccess(moved));
            } catch (Exception e) {
                postReason(callback, e);
            }
        });
    }

    /**
     * Closes a conversation and puts it on the host's shelf. The daemon answers 409 when it is not certain which
     * conversation the pane shows: nothing is closed then.
     */
    void shelveSession(@NonNull String sessionId, @NonNull Callback<ChatShelf.Item> callback) {
        pool.execute(() -> {
            try {
                ChatShelf.Item item = ChatShelf.Item.parse(postJsonForObject(
                    "/v1/sessions/" + URLEncoder.encode(sessionId, "UTF-8") + "/shelve", new JSONObject()));
                if (item == null) throw new IOException("unexpected answer");
                main.post(() -> callback.onSuccess(item));
            } catch (Exception e) {
                postReason(callback, e);
            }
        });
    }

    /** Opens a conversation of the shelf in a new tmux window, which takes it off the shelf. */
    void resumeShelved(@NonNull String id, @NonNull Callback<ChatModels.Session> callback) {
        pool.execute(() -> {
            try {
                ChatModels.Session resumed = ChatModels.Session.fromJson(postJsonForObject(
                    "/v1/shelf/" + URLEncoder.encode(id, "UTF-8") + "/resume", new JSONObject()));
                main.post(() -> callback.onSuccess(resumed));
            } catch (Exception e) {
                postReason(callback, e);
            }
        });
    }

    /** Takes a conversation off the shelf without opening it; it stays among the recorded ones. */
    void removeShelved(@NonNull String id, @NonNull Callback<Void> callback) {
        pool.execute(() -> {
            try {
                requestBytes("/v1/shelf/" + URLEncoder.encode(id, "UTF-8"), "DELETE", null, null);
                main.post(() -> callback.onSuccess(null));
            } catch (Exception e) {
                postReason(callback, e);
            }
        });
    }

    /** The recorded conversations of the host, the latest first; {@link Callback#onNotFound}: an older daemon. */
    void listHistory(@NonNull ChatRecorded.Query query, @NonNull Callback<ChatRecorded.Page> callback) {
        pool.execute(() -> {
            try {
                ChatRecorded.Page page = new ChatRecorded.Page(getJson(historyPath(query)));
                main.post(() -> callback.onSuccess(page));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    @NonNull
    static String historyPath(@NonNull ChatRecorded.Query query) throws java.io.UnsupportedEncodingException {
        StringBuilder path = new StringBuilder("/v1/history?limit=30");
        if (!query.text.isEmpty()) path.append("&q=").append(URLEncoder.encode(query.text, "UTF-8"));
        if (query.messages) path.append("&messages=true");
        if (query.agent != null) path.append("&agent=").append(URLEncoder.encode(query.agent, "UTF-8"));
        if (query.cwd != null) path.append("&cwd=").append(URLEncoder.encode(query.cwd, "UTF-8"));
        if (query.before != null) path.append("&before=").append(query.before);
        return path.toString();
    }

    /** The last messages of a recorded conversation, oldest first. */
    void showHistory(@NonNull String agent, @NonNull String id, @NonNull Callback<List<ChatRecorded.Message>> callback) {
        pool.execute(() -> {
            try {
                List<ChatRecorded.Message> messages = ChatRecorded.messages(getJson("/v1/history/"
                    + URLEncoder.encode(agent, "UTF-8") + "/" + URLEncoder.encode(id, "UTF-8")));
                main.post(() -> callback.onSuccess(messages));
            } catch (Exception e) {
                String reason = historyError(e, "message");
                main.post(() -> callback.onError(reason));
            }
        });
    }

    /** Opens a recorded conversation in a new tmux window, or finds the window that shows it already. */
    void resumeHistory(@NonNull String agent, @NonNull String id, @Nullable String tmuxSession, boolean force,
                       @NonNull ChatRecorded.Opened callback) {
        pool.execute(() -> {
            try {
                JSONObject body = new JSONObject().put("agent", agent).put("id", id).put("force", force);
                if (tmuxSession != null && !tmuxSession.isEmpty()) body.put("tmuxSession", tmuxSession);
                ChatModels.Session session = ChatModels.Session.fromJson(postJsonForObject("/v1/history/resume", body));
                main.post(() -> callback.onSuccess(session));
            } catch (Exception e) {
                boolean elsewhere = "open_elsewhere".equals(historyError(e, "code"));
                String reason = historyError(e, "message");
                main.post(() -> {
                    if (elsewhere) callback.onOpenElsewhere();
                    else callback.onError(reason);
                });
            }
        });
    }

    /** A field of the daemon's {@code {"code":…,"message":…}}, else what the exception says. */
    @NonNull
    static String historyError(@NonNull Exception e, @NonNull String field) {
        if (e instanceof HttpError) try {
            String value = new JSONObject(((HttpError) e).body).optString(field, "");
            if (!value.isEmpty()) return value;
        } catch (JSONException ignored) { }
        return errorMessage(e);
    }

    /**
     * Opens a second conversation with everything before the prompt {@code itemId}, beside the first, which stays.
     * An agent that cannot do it, and an older daemon, answer with an error to show.
     */
    void branchSession(@NonNull String sessionId, @NonNull String itemId,
                       @NonNull Callback<ChatModels.Session> callback) {
        pool.execute(() -> {
            try {
                JSONObject resp = postJsonForObject("/v1/sessions/" + URLEncoder.encode(sessionId, "UTF-8")
                    + "/branch", new JSONObject().put("item", itemId));
                ChatModels.Session opened = ChatModels.Session.fromJson(resp);
                main.post(() -> callback.onSuccess(opened));
            } catch (Exception e) {
                postReason(callback, e);
            }
        });
    }

    /** Names the conversation ({@code title}; empty takes the name away) or pins it; what is null stays. */
    void labelSession(@NonNull String sessionId, @Nullable String title, @Nullable Boolean pinned,
                      @NonNull Callback<ChatModels.Session> callback) {
        pool.execute(() -> {
            try {
                JSONObject body = new JSONObject();
                if (title != null) body.put("title", title);
                if (pinned != null) body.put("pinned", pinned.booleanValue());
                ChatModels.Session labelled = ChatModels.Session.fromJson(postJsonForObject(
                    "/v1/sessions/" + URLEncoder.encode(sessionId, "UTF-8") + "/label", body));
                main.post(() -> callback.onSuccess(labelled));
            } catch (Exception e) {
                postReason(callback, e);
            }
        });
    }

    /** Reopens a closed conversation in a new tmux window with the agent's resume command. */
    public void resumeSession(@NonNull String token, @NonNull Callback<ChatModels.Session> callback) {
        pool.execute(() -> {
            try {
                JSONObject resp = postJsonForObject("/v1/sessions/resume", resumeBody(token));
                ChatModels.Session resumed = ChatModels.Session.fromJson(resp);
                main.post(() -> callback.onSuccess(resumed));
            } catch (Exception e) {
                postReason(callback, e);
            }
        });
    }

    /** Like {@link #postError}, but any answer of the daemon is shown with its own reason. */
    private <T> void postReason(Callback<T> callback, Exception e) {
        main.post(() -> callback.onError(errorMessage(e)));
    }

    @NonNull
    static String errorMessage(@NonNull Exception e) {
        if (e instanceof HttpError) {
            HttpError h = (HttpError) e;
            if (h.body.isEmpty() && (h.code == 404 || h.code == 405)) {
                return "this host's daemon does not support it yet (HTTP " + h.code + ")";
            }
            return h.reason();
        }
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }

    public static final class FilePreview {
        @NonNull public final String path;
        @NonNull public final String name;
        public final long size;
        @NonNull public final String mimeType;
        public final boolean isText;
        public final boolean truncated;
        @Nullable public final String content;
        @Nullable public final String imageUrl;
        /** Syntax highlighting, when the host daemon sent it. */
        @Nullable final ChatCode.Highlight highlight;

        FilePreview(@NonNull String path, @NonNull String name, long size, @NonNull String mimeType,
                    boolean isText, boolean truncated, @Nullable String content, @Nullable String imageUrl) {
            this(path, name, size, mimeType, isText, truncated, content, imageUrl, null);
        }

        FilePreview(@NonNull String path, @NonNull String name, long size, @NonNull String mimeType,
                    boolean isText, boolean truncated, @Nullable String content, @Nullable String imageUrl,
                    @Nullable ChatCode.Highlight highlight) {
            this.path = path;
            this.name = name;
            this.size = size;
            this.mimeType = mimeType;
            this.isText = isText;
            this.truncated = truncated;
            this.content = content;
            this.imageUrl = imageUrl;
            this.highlight = highlight;
        }
    }

    /** Where the host daemon looks a file up: an agent session, or any tmux pane. */
    public static final class FileScope {
        private final String endpoint;

        private FileScope(@NonNull String endpoint) {
            this.endpoint = endpoint;
        }

        @NonNull
        public static FileScope session(@NonNull String sessionId) {
            return new FileScope("/v1/sessions/" + encode(sessionId) + "/file");
        }

        /** A tmux pane such as {@code %12}. */
        @NonNull
        public static FileScope pane(@NonNull String paneId) {
            return new FileScope("/v1/panes/" + encode(paneId) + "/file");
        }

        @NonNull
        String url(@NonNull String filePath, boolean raw) {
            return url(filePath, raw, null);
        }

        /** @param highlight {@code dark} or {@code light} to ask for syntax highlighting, or null */
        @NonNull
        String url(@NonNull String filePath, boolean raw, @Nullable String highlight) {
            return endpoint + "?" + (raw ? "raw=true&" : "")
                + (highlight != null ? "highlight=" + encode(highlight) + "&" : "")
                + "path=" + encode(filePath);
        }

        private static String encode(String value) {
            try {
                return URLEncoder.encode(value, "UTF-8");
            } catch (java.io.UnsupportedEncodingException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    public void fetchFilePreview(@NonNull String sessionId, @NonNull String filePath,
                                 @NonNull Callback<FilePreview> callback) {
        fetchFilePreview(FileScope.session(sessionId), filePath, callback);
    }

    public void fetchFilePreview(@NonNull FileScope scope, @NonNull String filePath,
                                 @NonNull Callback<FilePreview> callback) {
        fetchFilePreview(scope, filePath, null, callback);
    }

    /** @param highlight {@code dark} or {@code light}: ask the daemon to highlight text files; null for plain */
    public void fetchFilePreview(@NonNull FileScope scope, @NonNull String filePath,
                                 @Nullable String highlight, @NonNull Callback<FilePreview> callback) {
        pool.execute(() -> {
            try {
                FilePreview preview = parseFilePreview(getJson(scope.url(filePath, false, highlight)), filePath);
                main.post(() -> callback.onSuccess(preview));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    @NonNull
    private static FilePreview parseFilePreview(@NonNull JSONObject obj, @NonNull String filePath) {
        return new FilePreview(
            obj.optString("path", filePath),
            obj.optString("name", "file"),
            obj.optLong("size", 0),
            obj.optString("mimeType", "application/octet-stream"),
            obj.optBoolean("isText", false),
            obj.optBoolean("truncated", false),
            obj.isNull("content") ? null : obj.optString("content", null),
            obj.isNull("imageUrl") ? null : obj.optString("imageUrl", null),
            ChatCode.Highlight.parse(obj.optJSONObject("highlight"))
        );
    }

    /**
     * What a diff, image or file panel shows ({@code GET /v1/panels/PANE/content}): the same answer as a file
     * preview, for the panel's own source. Asked once when the panel is docked and again when its source changes.
     *
     * @param highlight {@code dark} or {@code light} to have a file panel's text highlighted, or null
     */
    public void fetchPanelContent(@NonNull String paneId, @Nullable String highlight,
                                  @NonNull Callback<FilePreview> callback) {
        pool.execute(() -> {
            try {
                String path = panelPath(paneId, "content") + (highlight != null ? "?highlight=" + highlight : "");
                FilePreview preview = parseFilePreview(getJson(path), paneId);
                main.post(() -> callback.onSuccess(preview));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    public void downloadSessionFile(@NonNull String sessionId, @NonNull String filePath,
                                    @NonNull Callback<byte[]> callback) {
        downloadFile(FileScope.session(sessionId), filePath, callback);
    }

    public void downloadFile(@NonNull FileScope scope, @NonNull String filePath,
                             @NonNull Callback<byte[]> callback) {
        pool.execute(() -> {
            try {
                byte[] bytes = requestBytes(scope.url(filePath, true), "GET", null, null);
                main.post(() -> callback.onSuccess(bytes));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    /**
     * The host name the daemon behind this client gives in {@code GET /v1/health}. Blocks: not for the
     * main thread.
     */
    @Nullable
    public String fetchHealthHost() throws Exception {
        String host = getJson("/v1/health").optString("host", "").trim();
        return host.isEmpty() ? null : host;
    }

    /** {@code GET /v1/health}: what the daemon is and speaks. */
    void fetchHealth(@NonNull Callback<JSONObject> callback) {
        pool.execute(() -> {
            try {
                JSONObject health = getJson("/v1/health");
                main.post(() -> callback.onSuccess(health));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    public void downloadBytes(@NonNull String relativeUrl, @NonNull Callback<byte[]> callback) {
        pool.execute(() -> {
            try {
                byte[] bytes = requestBytes(relativeUrl, "GET", null, null);
                main.post(() -> callback.onSuccess(bytes));
            } catch (Exception e) {
                postError(callback, e);
            }
        });
    }

    public void shutdown() {
        pool.shutdownNow();
    }

    /** A non-2xx answer; {@link #getMessage()} stays {@code HTTP code}, {@link #body} is the daemon's reason. */
    static final class HttpError extends IOException {
        final int code;
        @NonNull final String body;

        HttpError(int code, @NonNull String body) {
            super("HTTP " + code);
            this.code = code;
            this.body = body;
        }

        /** The daemon's plain-text reason when it sent one, else {@code HTTP code}. */
        @NonNull
        String reason() {
            return body.isEmpty() ? getMessage() : body;
        }
    }

    @NonNull
    private static String errorText(@Nullable InputStream in) {
        if (in == null) return "";
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while (out.size() < 2048 && (n = stream.read(buf)) != -1) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8.name()).trim();
        } catch (IOException e) {
            return "";
        }
    }

    private JSONObject getJson(String path) throws Exception {
        return new JSONObject(new String(getCached(path), StandardCharsets.UTF_8));
    }

    /** The tag a GET names and the one its answer carries. */
    private static final class Tags {
        @Nullable final String known;
        @Nullable String answered;
        boolean notModified;
        /** The body is gzip (only the hand-written requests; {@code HttpURLConnection} unpacks it itself). */
        boolean gzip;

        Tags(@Nullable String known) {
            this.known = known;
        }
    }

    /** A GET that costs next to nothing when the answer is the one we have (see {@link ChatResponseCache}). */
    private byte[] getCached(String path) throws IOException {
        String key = (unixSocketPath != null ? unixSocketPath : baseUrl) + ' ' + path;
        ChatResponseCache.Entry have = ChatResponseCache.SHARED.get(key);
        Tags tags = new Tags(have != null ? have.etag : null);
        byte[] bytes = requestBytes(path, "GET", null, null, null, null, tags);
        if (tags.notModified && have != null) return have.body;
        ChatResponseCache.SHARED.put(key, tags.answered, bytes);
        return bytes;
    }

    private void postJson(String path, JSONObject body) throws Exception {
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        requestBytes(path, "POST", "application/json", payload);
    }

    private JSONObject postJsonForObject(String path, JSONObject body) throws Exception {
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        byte[] bytes = requestBytes(path, "POST", "application/json", payload);
        return new JSONObject(new String(bytes, StandardCharsets.UTF_8));
    }

    private byte[] requestBytes(String path, String method, @Nullable String contentType, @Nullable byte[] body)
        throws IOException {
        return requestBytes(path, method, contentType, null, body);
    }

    private byte[] requestBytes(String path, String method, @Nullable String contentType,
                                @Nullable String filename, @Nullable byte[] body)
        throws IOException {
        return requestBytes(path, method, contentType, filename, body, null);
    }

    /** Body chunks: progress is reported once per chunk, at most. */
    private static final int BODY_CHUNK = 64 * 1024;

    /** Writes {@code body} in chunks, reporting the bytes written so far on the main thread. */
    private void writeBody(OutputStream out, byte[] body, @Nullable UploadProgress progress) throws IOException {
        if (progress == null) {
            out.write(body);
            return;
        }
        for (int off = 0; off < body.length; off += BODY_CHUNK) {
            int n = Math.min(BODY_CHUNK, body.length - off);
            out.write(body, off, n);
            final long sent = off + n;
            main.post(() -> progress.onProgress(sent));
        }
    }

    private byte[] requestBytes(String path, String method, @Nullable String contentType,
                                @Nullable String filename, @Nullable byte[] body, @Nullable UploadProgress progress)
        throws IOException {
        return requestBytes(path, method, contentType, filename, body, progress, null);
    }

    private byte[] requestBytes(String path, String method, @Nullable String contentType,
                                @Nullable String filename, @Nullable byte[] body, @Nullable UploadProgress progress,
                                @Nullable Tags tags) throws IOException {
        if (unixSocketPath != null) {
            try (LocalSocket sock = openUnixStream(path, method, null, contentType, filename, body, readTimeoutMs,
                progress, tags)) {
                if (tags != null && tags.notModified) return new byte[0];
                InputStream in = sock.getInputStream();
                return readAll(tags != null && tags.gzip ? new java.util.zip.GZIPInputStream(in) : in);
            }
        }
        HttpURLConnection conn = open(path, method, readTimeoutMs);
        if (tags != null && tags.known != null) conn.setRequestProperty("If-None-Match", tags.known);
        if (body != null) {
            conn.setDoOutput(true);
            // Streamed, not buffered whole first, so the progress follows the network
            if (progress != null) conn.setFixedLengthStreamingMode(body.length);
            if (contentType != null) conn.setRequestProperty("Content-Type", contentType);
            if (filename != null && !filename.isEmpty()) conn.setRequestProperty("X-Filename", filename);
            try (OutputStream out = conn.getOutputStream()) {
                writeBody(out, body, progress);
            }
        }
        int code = conn.getResponseCode();
        if (code == 304 && tags != null && tags.known != null) {
            tags.notModified = true;
            return new byte[0];
        }
        if (code < 200 || code >= 300) throw new HttpError(code, errorText(conn.getErrorStream()));
        if (tags != null) tags.answered = conn.getHeaderField("ETag");
        if (code == 204) return new byte[0];
        return readAll(conn.getInputStream());
    }

    private LocalSocket openUnixStream(String path, String method, @Nullable String accept,
                                       @Nullable String contentType, @Nullable String filename,
                                       @Nullable byte[] body, int timeoutMs, @Nullable UploadProgress progress,
                                       @Nullable Tags tags) throws IOException {
        LocalSocket sock = new LocalSocket();
        sock.connect(new LocalSocketAddress(unixSocketPath, LocalSocketAddress.Namespace.FILESYSTEM));
        sock.setSoTimeout(timeoutMs);
        StringBuilder req = new StringBuilder();
        req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
        req.append("Host: localhost\r\n");
        req.append("Connection: close\r\n");
        if (token != null) req.append("Authorization: Bearer ").append(token).append("\r\n");
        if (accept != null) req.append("Accept: ").append(accept).append("\r\n");
        if (tags != null) req.append("Accept-Encoding: gzip\r\n");
        if (tags != null && tags.known != null) req.append("If-None-Match: ").append(tags.known).append("\r\n");
        if (contentType != null) req.append("Content-Type: ").append(contentType).append("\r\n");
        if (filename != null && !filename.isEmpty()) req.append("X-Filename: ").append(filename).append("\r\n");
        if (body != null) req.append("Content-Length: ").append(body.length).append("\r\n");
        req.append("\r\n");
        OutputStream out = sock.getOutputStream();
        out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
        if (body != null) writeBody(out, body, progress);
        out.flush();
        // Consume HTTP status line and response headers.
        InputStream in = sock.getInputStream();
        String statusLine = readAsciiLine(in);
        if (statusLine == null || !statusLine.startsWith("HTTP/1.")) {
            sock.close();
            throw new IOException("The host did not answer");
        }
        String[] parts = statusLine.split(" ");
        int code = parts.length >= 2 ? Integer.parseInt(parts[1]) : 500;
        String headerLine;
        while ((headerLine = readAsciiLine(in)) != null && !headerLine.isEmpty()) {
            if (tags != null) {
                String etag = headerValue(headerLine, "etag");
                if (etag != null) tags.answered = etag;
                if ("gzip".equalsIgnoreCase(headerValue(headerLine, "content-encoding"))) tags.gzip = true;
            }
        }
        if (code == 304 && tags != null && tags.known != null) {
            tags.notModified = true;
            return sock;
        }
        if (code < 200 || code >= 300) {
            String text = errorText(in);
            sock.close();
            throw new HttpError(code, text);
        }
        return sock;
    }

    /** The value of the header {@code name} (in lower case) when {@code line} is that header, else null. */
    @Nullable
    static String headerValue(@NonNull String line, @NonNull String name) {
        int colon = line.indexOf(':');
        if (colon < 0 || !line.substring(0, colon).trim().toLowerCase(java.util.Locale.ROOT).equals(name)) return null;
        String value = line.substring(colon + 1).trim();
        return value.isEmpty() ? null : value;
    }

    @Nullable
    private static String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
        }
        if (b == -1 && buf.size() == 0) return null;
        return buf.toString(StandardCharsets.US_ASCII.name());
    }

    private HttpURLConnection open(String path, String method, int readTimeoutMs) throws IOException {
        String url = baseUrl;
        String token = this.token;
        if (gatewayHost != null) {
            ChatGateway.Account account = ChatGateway.get().account();
            if (account == null) throw new IOException("Not connected to the gateway");
            url = account.url + ChatGateway.prefix(gatewayHost);
            token = account.token;
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(url + path).openConnection();
        if (gatewayHost != null) conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod(method);
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(readTimeoutMs);
        if (token != null) conn.setRequestProperty("Authorization", "Bearer " + token);
        return conn;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream stream = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) != -1) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    /** Like {@link #postError}, for a prompt and its files: tells apart whether they may have arrived. */
    private <T> void postSendError(Callback<T> callback, Exception e) {
        int code = e instanceof HttpError ? ((HttpError) e).code : 0;
        if (code == 0 || code == 404 || code == 410) {
            postError(callback, e);
            return;
        }
        HttpError h = (HttpError) e;
        boolean told = code == 400 || code == 409 || code == 501;
        String message = ChatSendTracking.httpError(code, h.body, told ? h.reason() : "HTTP " + code);
        main.post(() -> callback.onError(message));
    }

    private <T> void postError(Callback<T> callback, Exception e) {
        if (e instanceof HttpError && ((HttpError) e).code == 404) {
            HttpError h = (HttpError) e;
            main.post(() -> callback.onNotFound(h.body, h.getMessage()));
            return;
        }
        if (e instanceof HttpError && ((HttpError) e).code == 410) {
            main.post(() -> callback.onGone(e.getMessage() != null ? e.getMessage() : "gone"));
            return;
        }
        String msg = e instanceof HttpError && (((HttpError) e).code == 409 || ((HttpError) e).code == 501
            || ((HttpError) e).code == 400)
            ? ((HttpError) e).reason()
            : e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        main.post(() -> callback.onError(msg));
    }
}
