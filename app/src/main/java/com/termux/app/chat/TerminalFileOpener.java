package com.termux.app.chat;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Opens a file that a terminal shows, which lives on the host of the tmux server in the terminal, in the
 * preview of the Chat View.
 * <p>
 * The host is reached through the Unix socket of its tmux-harnessd that the SSH configuration forwards
 * (see {@link ChatClient#discoverEndpoints}). The name of a socket file is the SSH alias, which can differ
 * from the host name that the plugin reports, so the socket is found by asking each one for its
 * {@code /v1/health} host; the answers are cached.
 */
public final class TerminalFileOpener {
    private TerminalFileOpener() { }

    private static final ExecutorService POOL = Executors.newCachedThreadPool();
    /** The host of each endpoint that answered, by endpoint URL. */
    private static final Map<String, String> ENDPOINT_HOSTS = new ConcurrentHashMap<>();

    /**
     * Preview a path of the terminal. Resolving the socket takes a moment and is done in the background.
     *
     * @param host The host name that the tmux plugin reported.
     * @param paneId The tmux pane to resolve relative paths against, such as {@code %12}.
     */
    public static void open(@NonNull Activity activity, @NonNull String host, @NonNull String paneId,
                            @NonNull String path, @NonNull String defaultUrl, @Nullable String token) {
        Handler main = new Handler(Looper.getMainLooper());
        POOL.execute(() -> {
            String endpoint = findEndpoint(host, ChatClient.discoverEndpoints(defaultUrl), token);
            main.post(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (endpoint == null) {
                    Toast.makeText(activity, "No chat daemon reachable for " + host
                        + " (is its SSH forward up?)", Toast.LENGTH_LONG).show();
                    return;
                }
                ChatClient client = new ChatClient(endpoint, token);
                ChatFilePreviewDialog.showForPane(activity, client, paneId, path, client::shutdown);
            });
        });
    }

    /** Whether two host names are the same host, ignoring the case and the domain of either. */
    static boolean sameHost(@Nullable String a, @Nullable String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
        a = a.toLowerCase(Locale.ROOT);
        b = b.toLowerCase(Locale.ROOT);
        return a.equals(b) || shortName(a).equals(shortName(b));
    }

    private static String shortName(String host) {
        int dot = host.indexOf('.');
        return dot > 0 ? host.substring(0, dot) : host;
    }

    /**
     * The endpoint whose health reports {@code host}. Endpoints seen before are not asked again unless
     * none of the known ones matches; one that fails is forgotten. Blocks.
     */
    @Nullable
    static String findEndpoint(@NonNull String host, @NonNull List<String> endpoints, @Nullable String token) {
        ENDPOINT_HOSTS.keySet().retainAll(endpoints);
        for (String endpoint : endpoints) {
            if (sameHost(host, ENDPOINT_HOSTS.get(endpoint))) return endpoint;
        }
        for (String endpoint : endpoints) {
            if (ENDPOINT_HOSTS.containsKey(endpoint)) continue;
            ChatClient probe = new ChatClient(endpoint, token);
            try {
                String reported = probe.fetchHealthHost();
                if (reported == null) continue;
                ENDPOINT_HOSTS.put(endpoint, reported);
                if (sameHost(host, reported)) return endpoint;
            } catch (Exception ignored) {
                // A forward whose SSH connection is gone: not this host.
            } finally {
                probe.shutdown();
            }
        }
        return null;
    }
}
