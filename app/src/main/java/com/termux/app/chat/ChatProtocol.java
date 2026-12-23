package com.termux.app.chat;

import androidx.annotation.NonNull;

import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;

/**
 * The version of the daemon's interface this app was written for ({@code protocol} in {@code GET /v1/health}).
 * The daemon raises it only when an older app misunderstands it; what it merely adds does not count.
 */
final class ChatProtocol {
    static final int KNOWN = 1;

    static final String TITLE = "Update TermuxPP";

    /** The clients whose notice the user closed: once per host until the app starts again. */
    private final Set<ChatClient> dismissed = new HashSet<>();
    private ChatClient newer;
    private String host = "";

    /** Whether this answer is from a daemon newer than the app understands. Daemons before 2026-12 name none. */
    static boolean isNewer(@NonNull JSONObject health) {
        return health.optInt("protocol", 0) > KNOWN;
    }

    @NonNull
    static String body(@NonNull String host) {
        return (host.isEmpty() ? "The harness on this host" : "The harness on " + host)
            + " is newer than this app. Some things may be missing or wrong here.";
    }

    /** What the daemon behind {@code client} answered. */
    void onHealth(@NonNull ChatClient client, @NonNull JSONObject health) {
        if (isNewer(health)) {
            newer = client;
            host = health.optString("host", "").trim();
        } else if (newer == client) {
            newer = null;
        }
    }

    boolean shows(ChatClient client) {
        return client != null && newer == client && !dismissed.contains(client);
    }

    void dismiss(@NonNull ChatClient client) {
        dismissed.add(client);
    }

    @NonNull
    String body() {
        return body(host);
    }
}
