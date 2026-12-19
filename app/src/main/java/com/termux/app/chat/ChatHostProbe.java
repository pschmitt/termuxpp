package com.termux.app.chat;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import androidx.annotation.NonNull;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

/**
 * Whether the forwarded chat socket of a host is alive. A file at the socket's path proves nothing: ssh leaves
 * it behind when it ends, and a second ssh that deletes it unlinks the first one's listener. Only a daemon that
 * answers does. {@link #probe} blocks (off the main thread); {@link #decide} is the pure rule on its result.
 */
public final class ChatHostProbe {
    private ChatHostProbe() { }

    public enum Result {
        /** The daemon answered an HTTP request. */
        ANSWERS,
        /** The file is there, but nobody listens (connection refused): stale. */
        REFUSED,
        /** No socket file. */
        NO_FILE,
        /** The file is there and the peer did not answer in time, or failed some other way: unknown. */
        UNSURE
    }

    public enum Action {
        /** The host is connected: do not start a session, do not touch the socket. */
        CONNECTED,
        /** A session for the host is still connecting or the socket is unsure: wait, start nothing. */
        WAIT,
        /** Start a session; no socket file is in the way. */
        START,
        /** The socket file is stale: delete it, then start a session. */
        DELETE_STALE_AND_START
    }

    /**
     * What to do to connect a host.
     *
     * @param probe the result of probing the socket
     * @param sessionConnecting a session started for the host is running and still within its connect time
     */
    @NonNull
    public static Action decide(@NonNull Result probe, boolean sessionConnecting) {
        switch (probe) {
            case ANSWERS:
                return Action.CONNECTED;
            case UNSURE:
                return Action.WAIT;
            case REFUSED:
                return sessionConnecting ? Action.WAIT : Action.DELETE_STALE_AND_START;
            case NO_FILE:
            default:
                return sessionConnecting ? Action.WAIT : Action.START;
        }
    }

    /** Whether the host counts as connected: only a socket that answers does. */
    public static boolean isConnected(@NonNull Result probe) {
        return probe == Result.ANSWERS;
    }

    /** The probe result for a failure to connect or to read the answer. */
    @NonNull
    public static Result classify(@NonNull Throwable failure) {
        if (failure instanceof SocketTimeoutException) return Result.UNSURE;
        String msg = failure.getMessage() == null ? "" : failure.getMessage().toLowerCase(java.util.Locale.ROOT);
        if (msg.contains("refused")) return Result.REFUSED;
        if (msg.contains("no such file") || msg.contains("enoent")) return Result.NO_FILE;
        return Result.UNSURE;
    }

    /** Probes {@code socket} with {@code GET /v1/health}. Never call on the main thread. */
    @NonNull
    public static Result probe(@NonNull File socket, int timeoutMs) {
        if (!socket.exists()) return Result.NO_FILE;
        LocalSocket sock = new LocalSocket();
        try {
            sock.connect(new LocalSocketAddress(socket.getAbsolutePath(), LocalSocketAddress.Namespace.FILESYSTEM));
            sock.setSoTimeout(timeoutMs);
            OutputStream out = sock.getOutputStream();
            out.write("GET /v1/health HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n"
                .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = sock.getInputStream();
            byte[] head = new byte[7];
            int n = 0;
            while (n < head.length) {
                int r = in.read(head, n, head.length - n);
                if (r < 0) break;
                n += r;
            }
            // Any HTTP answer (even 401 or 404) is a daemon that listens
            return n == head.length && new String(head, StandardCharsets.US_ASCII).startsWith("HTTP/1.")
                ? Result.ANSWERS : Result.UNSURE;
        } catch (IOException e) {
            return classify(e);
        } finally {
            try {
                sock.close();
            } catch (IOException ignored) { }
        }
    }
}
