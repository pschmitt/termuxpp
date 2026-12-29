package com.termux.app.chat;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.app.HostLooks;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * The way to the daemons of all hosts through one {@code tmux-harness-web} (its {@code docs/app-api.md}), beside
 * the sockets that SSH forwards. It is there after pairing with a link of the page. All hosts share one compressed
 * connection, which also carries open conversations and panels, and after an interruption only what is new comes.
 * A host that SSH reaches is left out. Its endpoints are {@code gateway://HOST}, with an empty host for the one
 * that the gateway runs on.
 *
 * <p>Main thread, unless noted.
 */
public final class ChatGateway {
    static final String ENDPOINT = "gateway://";
    private static final String STREAM = "/app/v1/stream?deflate=1";
    private static final int TIMEOUT_MS = 10_000;
    /** How long the icons of the hosts are not asked for again. */
    private static final long LOOKS_MS = 3_600_000;
    /** The gateway asks two hosts, and one counts what goes along. */
    private static final int MOVE_TIMEOUT_MS = 90_000;
    private static final long BACKOFF_START_MS = 1000;
    private static final long BACKOFF_MAX_MS = 30_000;
    private static final long BACKOFF_MAX_HIDDEN_MS = 300_000;
    /** How long SSH gets to bring its hosts before the gateway is asked for them. */
    private static final long SSH_FIRST_MS = 1500;
    /** An SSH connection that is back within this time is not made up for. */
    static long sshGraceMs = 5000;
    /** The hosts stay while the connection comes back within this time. */
    private static final long GONE_MS = 10_000;
    private static final long ANSWER_MS = 8000;
    /** Seconds between two news and between signs of life, on the screen and behind it. */
    private static final int[] ON_SCREEN = {1, 45};
    private static final int[] HIDDEN = {60, 600};
    private static final int MAX_MESSAGE = 32 * 1024 * 1024;

    /** What the {@link ChatSessionHub} hears. */
    interface Listener {
        /** Which endpoints there are. */
        void onEndpoints();

        void onSessions();

        void onUsage(@NonNull String endpoint, @NonNull Map<String, ChatClient.AgentUsage> usage);

        void onReplaced(@NonNull String endpoint, @NonNull HostSessionList.Replacement replacement);
    }

    static final class Account {
        /** Scheme, host and port. */
        @NonNull final String url;
        @NonNull final String token;

        Account(@NonNull String url, @NonNull String token) {
            this.url = url;
            this.token = token;
        }
    }

    private static final ChatGateway INSTANCE = new ChatGateway();

    @NonNull
    public static ChatGateway get() {
        return INSTANCE;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Integer, Channel> channels = new ConcurrentHashMap<>();
    @Nullable private Context context;
    @Nullable private Listener listener;
    @Nullable private volatile Account account;
    @Nullable private volatile Line line;
    private volatile ChatGatewayWorld world = new ChatGatewayWorld();
    private boolean started;
    private boolean visible;
    /** The connection is gone for good, or was never there: its hosts are not offered. */
    private boolean down = true;
    /** The hosts that SSH reaches, and those it lost only a moment ago as well. */
    private Set<String> reached = Collections.emptySet();
    private Set<String> leftOut = Collections.emptySet();
    private long backoffMs = BACKOFF_START_MS;
    /** A host that SSH reaches says that a conversation moves. */
    private boolean moving;
    private int lastChannel;
    /** Since when the icons of the hosts are known; 0: they have to be asked for. */
    private long looksAt;
    private boolean askingLooks;
    @Nullable private String problem;
    @Nullable private ConnectivityManager.NetworkCallback network;

    private final Runnable connect = this::connect;
    private final Runnable gone = () -> {
        if (down) return;
        down = true;
        tellEndpoints();
    };
    private final Runnable leave = () -> {
        leftOut = reached;
        skip();
    };

    private ChatGateway() { }

    void setListener(@NonNull Listener listener) {
        this.listener = listener;
    }

    /** Reads what an earlier pairing left. Once, when the app starts. */
    public void init(@NonNull Context context) {
        this.context = context.getApplicationContext();
        try (InputStream in = new FileInputStream(file())) {
            JSONObject stored = new JSONObject(new String(read(in), StandardCharsets.UTF_8));
            account = new Account(stored.getString("url"), stored.getString("token"));
        } catch (IOException | JSONException e) {
            account = null;
        }
    }

    private File file() {
        return new File(context.getNoBackupFilesDir(), "chat-gateway.json");
    }

    /** Any thread. */
    @Nullable
    Account account() {
        return account;
    }

    /** The host name of the gateway the app is paired with, or null. */
    @Nullable
    public String address() {
        Account a = account;
        return a == null ? null : Uri.parse(a.url).getAuthority();
    }

    /** One line on how it goes. */
    @NonNull
    public String status() {
        if (account == null) return problem != null ? problem : "Not connected";
        if (world.allSkipped()) return "Not needed now: SSH reaches every host";
        if (down) return problem != null ? "No connection: " + problem : "No connection";
        StringBuilder hosts = new StringBuilder("Connected");
        for (ChatGatewayWorld.Host host : world.all()) {
            hosts.append('\n').append(host.label.isEmpty() ? "This host" : host.label).append(": ");
            if (world.skipped().contains(host.name)) hosts.append("over SSH");
            else if ("live".equals(host.link)) hosts.append("through here");
            else hosts.append(host.problem != null ? host.problem : "not reachable");
        }
        return hosts.toString();
    }

    // ---- Pairing ----

    /** The address in a pairing link, tidied, or null when it must not be used: the token goes there. */
    @Nullable
    public static String checkedUrl(@Nullable String url) {
        if (url == null) return null;
        Uri uri = Uri.parse(url.trim());
        String host = uri.getHost();
        if (host == null || host.isEmpty() || uri.getUserInfo() != null) return null;
        boolean local = "127.0.0.1".equals(host) || "localhost".equals(host);
        if (!"https".equals(uri.getScheme()) && !(local && "http".equals(uri.getScheme()))) return null;
        return uri.getScheme() + "://" + host + (uri.getPort() > 0 ? ":" + uri.getPort() : "");
    }

    /** Trades the code of a pairing link for a token of this app. */
    public void pair(@NonNull String url, @NonNull String code, @NonNull ChatClient.Callback<Void> callback) {
        String name = Build.MODEL == null || Build.MODEL.isEmpty() ? "TermuxPP" : Build.MODEL;
        inBackground(() -> {
            try {
                JSONObject answer = post(url, "/app/v1/pair", null,
                    new JSONObject().put("code", code).put("name", name));
                Account fresh = new Account(url, answer.getString("token"));
                save(fresh);
                main.post(() -> {
                    forget();
                    account = fresh;
                    problem = null;
                    looksAt = 0;
                    if (started) {
                        watchNetwork();
                        connectNow();
                    }
                    callback.onSuccess(null);
                });
            } catch (IOException | JSONException e) {
                String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                main.post(() -> callback.onError(message));
            }
        });
    }

    /** Forgets the token and tells the gateway, so that it is worth nothing any more. */
    public void unpair() {
        Account old = account;
        if (old == null) return;
        end(null);
        inBackground(() -> {
            try {
                post(old.url, "/app/v1/unpair", old.token, new JSONObject());
            } catch (IOException | JSONException ignored) {
                // The page can still end it
            }
        });
    }

    private void end(@Nullable String why) {
        account = null;
        problem = why;
        if (context != null) file().delete();
        forget();
    }

    private void forget() {
        drop("Disconnected");
        main.removeCallbacks(connect);
        world = new ChatGatewayWorld();
        down = true;
        tellEndpoints();
    }

    private void save(@NonNull Account account) throws IOException, JSONException {
        File file = file();
        File fresh = new File(file.getPath() + ".new");
        try (OutputStream out = new FileOutputStream(fresh)) {
            out.write(new JSONObject().put("url", account.url).put("token", account.token).toString()
                .getBytes(StandardCharsets.UTF_8));
        }
        if (!fresh.renameTo(file)) throw new IOException("The token could not be saved");
    }

    private static void inBackground(@NonNull Runnable work) {
        Thread thread = new Thread(work, "tpp-chat-gateway");
        thread.setDaemon(true);
        thread.start();
    }

    @NonNull
    private static JSONObject post(@NonNull String url, @NonNull String path, @Nullable String token,
                                   @NonNull JSONObject body) throws IOException, JSONException {
        return post(url, path, token, body, TIMEOUT_MS);
    }

    @NonNull
    private static JSONObject post(@NonNull String url, @NonNull String path, @Nullable String token,
                                   @NonNull JSONObject body, int timeoutMs) throws IOException, JSONException {
        return send("POST", url, path, token, body, timeoutMs);
    }

    @NonNull
    private static JSONObject send(@NonNull String method, @NonNull String url, @NonNull String path,
                                   @Nullable String token, @Nullable JSONObject body, int timeoutMs)
        throws IOException, JSONException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url + path).openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestMethod(method);
            if (token != null) conn.setRequestProperty("Authorization", "Bearer " + token);
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = conn.getResponseCode();
            try (InputStream in = status < 400 ? conn.getInputStream() : conn.getErrorStream()) {
                String text = in == null ? "" : new String(read(in), StandardCharsets.UTF_8);
                if (status == 204) return new JSONObject();
                if (status == 200) return new JSONObject(text);
                String message = "";
                try {
                    message = new JSONObject(text).optString("message", "");
                } catch (JSONException ignored) {
                    // A page of something in between
                }
                throw new IOException(message.isEmpty() ? "The server answered " + status : message);
            }
        } finally {
            conn.disconnect();
        }
    }

    @NonNull
    private static byte[] read(@NonNull InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int n;
        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        return out.toByteArray();
    }

    // ---- When there is a connection ----

    /**
     * There is somebody to listen.
     *
     * @param visible  Whether that is somebody at the screen; else news may take longer, which lets the radio sleep.
     * @param sshFirst Hosts are about to come over SSH: they get a moment, so that nothing is loaded twice.
     */
    void start(boolean visible, boolean sshFirst) {
        boolean shown = visible && !this.visible;
        this.visible = visible;
        if (!started) {
            started = true;
            watchNetwork();
            backoffMs = BACKOFF_START_MS;
            main.removeCallbacks(connect);
            main.postDelayed(connect, sshFirst ? SSH_FIRST_MS : 0);
            return;
        }
        Line l = line;
        if (l != null) {
            l.tellRhythm();
            if (shown) l.probe();
        } else if (shown) {
            connectNow();
        }
    }

    void stop() {
        if (!started) return;
        started = false;
        visible = false;
        ConnectivityManager.NetworkCallback callback = network;
        network = null;
        if (callback != null) connectivity().unregisterNetworkCallback(callback);
        main.removeCallbacks(connect);
        main.removeCallbacks(gone);
        main.removeCallbacks(leave);
        drop("Not in use");
        down = true;
        reached = leftOut = Collections.emptySet();
        world.skip(leftOut);
    }

    @Nullable
    private ConnectivityManager connectivity() {
        return context == null ? null : (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    /** A new network ends the wait for the next try, and shows whether the connection survived the change. */
    private void watchNetwork() {
        ConnectivityManager manager = connectivity();
        if (account == null || network != null || manager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return;
        ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network available) {
                main.post(() -> {
                    if (network != this) return;
                    Line l = line;
                    if (l != null) l.probe();
                    else if (!down || problem != null) connectNow();
                });
            }
        };
        try {
            manager.registerDefaultNetworkCallback(callback);
            network = callback;
        } catch (RuntimeException ignored) {
            // Too many callbacks: the waits run out by themselves
        }
    }

    private void connectNow() {
        backoffMs = BACKOFF_START_MS;
        main.removeCallbacks(connect);
        connect();
    }

    private void connect() {
        Account a = account;
        if (!started || a == null || line != null) return;
        // Also when SSH reaches every host: only the gateway knows them
        askLooks(a);
        if (isNeeded()) line = new Line(a);
    }

    /** Asks for the icons and colours of the hosts. */
    private void askLooks(@NonNull Account a) {
        if (askingLooks || looksAt != 0 && SystemClock.elapsedRealtime() - looksAt < LOOKS_MS) return;
        askingLooks = true;
        inBackground(() -> {
            JSONObject answer = null;
            try {
                answer = send("GET", a.url, "/app/v1", a.token, null, TIMEOUT_MS);
            } catch (IOException | JSONException ignored) {
                // With the next connection
            }
            JSONObject about = answer;
            main.post(() -> {
                askingLooks = false;
                if (about == null || account != a) return;
                looksAt = Math.max(1, SystemClock.elapsedRealtime());
                JSONObject looks = about.optJSONObject("looks");
                // An older gateway has none
                if (looks != null && HostLooks.tell(looks) && listener != null) listener.onSessions();
            });
        });
    }

    /**
     * SSH may reach every host while a conversation that began here still goes on, or while one moves: only the
     * gateway says how that ends.
     */
    private boolean isNeeded() {
        return !world.allSkipped() || !channels.isEmpty() || moving || isMoving();
    }

    private void leaveIfUnneeded() {
        if (isNeeded()) return;
        main.removeCallbacks(connect);
        drop("Every host is reached over SSH");
    }

    /** Ends the connection from here. */
    private void drop(@NonNull String why) {
        Line l = line;
        line = null;
        if (l != null) l.ws.close();
        endChannels(why);
    }

    private void endChannels(@NonNull String why) {
        for (Channel channel : new ArrayList<>(channels.values())) {
            if (channels.remove(channel.number) != null) channel.listener.onClosed(why);
        }
    }

    private void tellEndpoints() {
        if (listener != null) listener.onEndpoints();
    }

    /** The hosts there is news of, by endpoint. */
    @NonNull
    List<String> endpoints() {
        List<String> endpoints = new ArrayList<>();
        if (account == null || down) return endpoints;
        for (ChatGatewayWorld.Host host : world.live()) endpoints.add(ENDPOINT + host.name);
        return endpoints;
    }

    @Nullable
    HostSessionList list(@NonNull String endpoint) {
        ChatGatewayWorld.Host host = world.get(endpoint.substring(ENDPOINT.length()));
        return host == null ? null : host.list;
    }

    /** The hosts that SSH reaches, by their names: they need nothing from here. */
    void setReached(@NonNull Set<String> hosts) {
        if (hosts.equals(reached)) return;
        boolean lost = !hosts.containsAll(reached);
        Set<String> before = reached;
        reached = new HashSet<>(hosts);
        main.removeCallbacks(leave);
        if (lost) {
            Set<String> both = new HashSet<>(hosts);
            both.addAll(before);
            leftOut = both;
            main.postDelayed(leave, sshGraceMs);
        } else {
            leftOut = reached;
        }
        skip();
    }

    private void skip() {
        if (!world.skip(leftOut)) return;
        if (line != null) {
            line.tellSkipped();
            leaveIfUnneeded();
        } else if (started) {
            connectNow();
        }
        tellEndpoints();
    }

    // ---- Moves ----

    private boolean isMoving() {
        List<ChatMove> all = world.moves();
        if (all != null) for (ChatMove m : all) if (!m.isOver()) return true;
        return false;
    }

    /** Whether a conversation of a host that SSH reaches moves. */
    void setMoving(boolean now) {
        if (now == moving) return;
        moving = now;
        if (account == null || !started) return;
        if (!now) leaveIfUnneeded();
        else if (line == null) connectNow();
    }

    /** What the gateway calls a host; null when it does not have it. */
    @Nullable
    private String nameOf(@Nullable String host, @Nullable String endpoint) {
        if (endpoint != null && endpoint.startsWith(ENDPOINT)) return endpoint.substring(ENDPOINT.length());
        if (host == null || host.isEmpty()) return null;
        for (ChatGatewayWorld.Host h : world.all()) {
            if (ChatSessionResolver.sameHost(h.label, host) || ChatSessionResolver.sameHost(h.name, host)) return h.name;
        }
        return null;
    }

    /** The name of a host for the user, by the gateway's. */
    @NonNull
    String labelOf(@NonNull String name) {
        ChatGatewayWorld.Host host = world.get(name);
        return host != null && !host.label.isEmpty() ? host.label : name;
    }

    /** Whether a conversation of this host can be sent to another one from here. */
    boolean canMove(@Nullable String host, @Nullable String endpoint) {
        return account != null && world.moves() != null && (!down || world.allSkipped())
            && nameOf(host, endpoint) != null && world.all().size() > 1;
    }

    /** Where a conversation of this host can go. */
    @NonNull
    List<ChatMove.Place> places(@Nullable String host, @Nullable String endpoint) {
        String own = nameOf(host, endpoint);
        List<ChatMove.Place> places = new ArrayList<>();
        for (ChatGatewayWorld.Host h : world.all()) {
            // Of one that SSH reaches the gateway does not say how it is
            if (!h.name.equals(own)) places.add(new ChatMove.Place(h.name, labelOf(h.name),
                "live".equals(h.link) || world.skipped().contains(h.name)));
        }
        return places;
    }

    /** The move of a conversation that goes on, else the last one if it failed and nobody has read that; or null. */
    @Nullable
    ChatMove moveOf(@Nullable String host, @Nullable String endpoint, @NonNull String session) {
        List<ChatMove> all = world.moves();
        if (all == null || all.isEmpty()) return null;
        String name = nameOf(host, endpoint);
        ChatMove last = null;
        if (name != null) for (ChatMove m : all) if (m.isOf(name, session)) last = m;
        return last == null || last.isOver() && !last.hasFailed() ? null : last;
    }

    @Nullable
    ChatMove move(long id) {
        List<ChatMove> all = world.moves();
        if (all != null) for (ChatMove m : all) if (m.id == id) return m;
        return null;
    }

    /** Where a conversation has gone; null when the gateway does not tell of that. */
    @Nullable
    ChatMove gone(@NonNull String host, @NonNull String endpoint, @NonNull String session) {
        List<ChatMove> all = world.moves();
        if (all == null || all.isEmpty()) return null;
        String name = nameOf(host, endpoint);
        ChatMove last = null;
        if (name != null) for (ChatMove m : all) if (m.isOf(name, session)) last = m;
        return last != null && ChatMove.DONE.equals(last.phase) && last.arrived != null ? last : null;
    }

    private interface Answer {
        void onAnswer(@NonNull JSONObject answer) throws JSONException;
    }

    private void ask(@NonNull String path, @NonNull JSONObject body, @NonNull ChatClient.Callback<?> callback,
                     @NonNull Answer then) {
        Account a = account;
        if (a == null) {
            callback.onError("Not connected to the gateway");
            return;
        }
        inBackground(() -> {
            try {
                JSONObject answer = post(a.url, "/app/v1/moves" + path, a.token, body, MOVE_TIMEOUT_MS);
                main.post(() -> {
                    if (account != a) return;
                    try {
                        then.onAnswer(answer);
                    } catch (JSONException e) {
                        callback.onError("Unreadable answer");
                    }
                });
            } catch (IOException | JSONException e) {
                String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                main.post(() -> callback.onError(message));
            }
        });
    }

    @NonNull
    private JSONObject wanted(@NonNull ChatMove.Subject subject, @NonNull String to, boolean leave) {
        try {
            return new JSONObject().put("from", nameOf(subject.host, subject.endpoint)).put("to", to)
                .put("session", subject.id).put("closed", !subject.hasWindow()).put("leave", leave);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code leave}: the project's git state is not to go along. */
    void planMove(@NonNull ChatMove.Subject subject, @NonNull String to, boolean leave,
                  @NonNull ChatClient.Callback<ChatMove.Plan> callback) {
        ask("/plan", wanted(subject, to, leave), callback, answer -> callback.onSuccess(new ChatMove.Plan(answer)));
    }

    /** {@code accepted}: the notes the user has seen; {@code open}: a recorded one is opened over there. */
    void startMove(@NonNull ChatMove.Subject subject, @NonNull String to, @NonNull JSONArray accepted, boolean open,
                   boolean leave, @NonNull ChatClient.Callback<ChatMove> callback) {
        JSONObject body = wanted(subject, to, leave);
        try {
            body.put("accepted", accepted).put("open", open);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        ask("", body, callback, answer -> begun(answer, callback));
    }

    /** The same once more. */
    void repeatMove(@NonNull ChatMove move, @NonNull ChatClient.Callback<ChatMove> callback) {
        ask("/" + move.id + "/again", new JSONObject(), callback, answer -> begun(answer, callback));
    }

    private void begun(@NonNull JSONObject answer, @NonNull ChatClient.Callback<ChatMove> callback) {
        ChatMove move = ChatMove.fromJson(answer);
        // The stream may have been faster, and further
        if (move(move.id) == null) {
            List<ChatMove> all = world.moves() == null ? new ArrayList<>() : new ArrayList<>(world.moves());
            all.removeIf(m -> m.isOf(move.from, move.session));
            all.add(move);
            tellMoves(all);
        }
        if (started && line == null) connectNow();
        callback.onSuccess(move);
    }

    void cancelMove(@NonNull ChatMove move, @NonNull ChatClient.Callback<Void> callback) {
        ask("/" + move.id + "/cancel", new JSONObject(), callback, answer -> callback.onSuccess(null));
    }

    /** The user has read why it failed: no client tells of it any more. */
    void dismissMove(@NonNull ChatMove move) {
        List<ChatMove> all = world.moves() == null ? new ArrayList<>() : new ArrayList<>(world.moves());
        all.removeIf(m -> m.id == move.id);
        tellMoves(all);
        ask("/" + move.id + "/dismiss", new JSONObject(), new ChatClient.Callback<Void>() {
            @Override public void onSuccess(Void nothing) { }
            @Override public void onError(@NonNull String message) { }
        }, answer -> { });
    }

    private void tellMoves(@NonNull List<ChatMove> all) {
        world.setMoves(all);
        if (listener != null) listener.onSessions();
    }

    // ---- The connection ----

    /** The part of a path that names the host. */
    @NonNull
    static String prefix(@NonNull String host) {
        if (host.isEmpty()) return "";
        try {
            return "/h/" + URLEncoder.encode(host, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    /** A daemon's stream as a channel of the connection. */
    @NonNull
    ChatSocket open(@NonNull String host, @NonNull String path, @NonNull ChatSocket.Listener listener) {
        Channel channel = new Channel(++lastChannel, prefix(host) + path, listener);
        if (!started || account == null) {
            main.post(() -> listener.onClosed("Not connected to the gateway"));
            return channel;
        }
        channels.put(channel.number, channel);
        Line l = line;
        if (l == null) connectNow();
        else if (l.open) channel.start(l);
        return channel;
    }

    private final class Channel implements ChatSocket {
        final int number;
        final String path;
        final ChatSocket.Listener listener;
        private volatile boolean running;

        Channel(int number, @NonNull String path, @NonNull ChatSocket.Listener listener) {
            this.number = number;
            this.path = path;
            this.listener = listener;
        }

        void start(@NonNull Line l) {
            if (running) return;
            l.ws.sendText("{\"type\":\"open\",\"ch\":" + number + ",\"path\":" + JSONObject.quote(path) + "}");
            running = true;
            listener.onOpen();
        }

        @Override
        public boolean isOpen() {
            return running && channels.containsKey(number) && line != null;
        }

        @Override
        public void sendText(@NonNull String text) {
            Line l = line;
            if (l != null && isOpen()) l.ws.sendText("{\"type\":\"send\",\"ch\":" + number + ",\"data\":" + text + "}");
        }

        @Override
        public void close() {
            Line l = line;
            if (channels.remove(number) != null && running && l != null) {
                l.ws.sendText("{\"type\":\"close\",\"ch\":" + number + "}");
                main.post(ChatGateway.this::leaveIfUnneeded);
            }
        }
    }

    /** One connection. Its callbacks run on the reader's thread. */
    private final class Line implements ChatSocket.Listener {
        private final Inflater inflater = new Inflater(true);
        final ChatWebSocket ws;
        /** Channels may be opened. */
        volatile boolean open;
        private int[] rhythm;
        private Set<String> skipped;
        private boolean heard;

        Line(@NonNull Account a) {
            rhythm = visible ? ON_SCREEN : HIDDEN;
            skipped = world.skipped();
            StringBuilder path = new StringBuilder(STREAM).append("&pace=").append(rhythm[0])
                .append("&ping=").append(rhythm[1]);
            String since = world.since();
            if (!since.isEmpty()) path.append("&since=").append(Uri.encode(since));
            // Its own host has no name: a list of only that would be no list
            if (!skipped.isEmpty()) path.append("&skip=").append(Uri.encode(android.text.TextUtils.join(",", skipped)));
            ws = new ChatWebSocket(a.url, null, a.token, path.toString(), this);
            ws.setSilence(silence());
        }

        /** Signs of life come from the gateway: longer than this means that none did. */
        private int silence() {
            return (rhythm[1] + 25) * 1000;
        }

        void tellRhythm() {
            int[] now = visible ? ON_SCREEN : HIDDEN;
            if (!open || now == rhythm) return;
            rhythm = now;
            ws.setSilence(silence());
            ws.sendText("{\"type\":\"rhythm\",\"pace\":" + now[0] + ",\"ping\":" + now[1] + "}");
        }

        void tellSkipped() {
            if (!open || world.skipped().equals(skipped)) return;
            skipped = world.skipped();
            ws.sendText("{\"type\":\"skip\",\"hosts\":" + new JSONArray(skipped) + "}");
        }

        /** Whether it still works, after the phone slept or changed the network. */
        void probe() {
            if (!open) return;
            long asked = System.nanoTime();
            ws.ping();
            main.postDelayed(() -> {
                if (line != this || ws.heardAt() - asked > 0) return;
                closed("No answer");
                connectNow();
            }, ANSWER_MS);
        }

        @Override
        public void onOpen() {
            main.post(() -> {
                if (line != this) return;
                open = true;
                tellRhythm();
                tellSkipped();
                for (Channel channel : new ArrayList<>(channels.values())) channel.start(this);
            });
        }

        @Override
        public void onBinary(@NonNull byte[] bytes) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream(bytes.length * 4);
            byte[] buffer = new byte[8192];
            inflater.setInput(bytes);
            try {
                int n;
                while ((n = inflater.inflate(buffer)) > 0) {
                    out.write(buffer, 0, n);
                    if (out.size() > MAX_MESSAGE) throw new IOException("Message too large");
                }
            } catch (DataFormatException e) {
                throw new IOException("Unreadable message", e);
            }
            onText(new String(out.toByteArray(), StandardCharsets.UTF_8));
        }

        @Override
        public void onText(@NonNull String text) {
            JSONObject message;
            try {
                message = new JSONObject(text);
            } catch (JSONException e) {
                return;
            }
            if (!message.has("ch")) {
                if ("news".equals(message.optString("type", ""))) main.post(() -> news(message));
                return;
            }
            Channel channel = channels.get(message.optInt("ch"));
            if (channel == null || line != this) return;
            JSONObject data = message.optJSONObject("data");
            if (data != null) {
                channel.listener.onObject(data);
            } else if (message.has("closed") && channels.remove(channel.number) != null) {
                channel.listener.onClosed(message.optString("closed", "Closed"));
            }
        }

        private void news(@NonNull JSONObject message) {
            if (line != this) return;
            ChatGatewayWorld.Changes changes;
            try {
                changes = world.apply(message);
            } catch (JSONException e) {
                return;
            }
            boolean back = down;
            // The first message always has them, unless apps may not move anything
            if (!heard && !message.has("moves")) world.setMoves(null);
            if (!heard) {
                heard = true;
                backoffMs = BACKOFF_START_MS;
                problem = null;
                down = false;
                main.removeCallbacks(gone);
            }
            // The names of the hosts may have come only now
            skip();
            if (back || changes.hosts) tellEndpoints();
            Listener l = listener;
            if (l == null) return;
            for (Map.Entry<String, JSONArray> e : changes.usage.entrySet()) {
                l.onUsage(ENDPOINT + e.getKey(), ChatClient.AgentUsage.parseList(e.getValue()));
            }
            for (Map.Entry<String, List<HostSessionList.Replacement>> e : changes.replaced.entrySet()) {
                for (HostSessionList.Replacement r : e.getValue()) l.onReplaced(ENDPOINT + e.getKey(), r);
            }
            if (changes.sessions || changes.moves) l.onSessions();
            if (changes.moves) leaveIfUnneeded();
        }

        @Override
        public void onClosed(@NonNull String reason) {
            main.post(() -> closed(reason));
        }

        private void closed(@NonNull String reason) {
            if (line != this) return;
            line = null;
            ws.close();
            endChannels(reason);
            if (reason.contains(" 401 ")) {
                String address = address();
                end("The connection to " + address + " was ended there. Connect again from its page.");
                return;
            }
            problem = reason.matches(".* 50[234]( .*)?") ? "The server is not available at the moment" : reason;
            if (!down) {
                main.removeCallbacks(gone);
                main.postDelayed(gone, GONE_MS);
            }
            main.removeCallbacks(connect);
            main.postDelayed(connect, backoffMs);
            backoffMs = Math.min(visible ? BACKOFF_MAX_MS : BACKOFF_MAX_HIDDEN_MS, backoffMs * 2);
        }
    }
}
