package com.termux.app.chat;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Minimal RFC 6455 WebSocket client supporting TCP, TLS, and Unix domain sockets
 * with strictly ordered asynchronous frame writes and automatic Pong replies.
 */
final class ChatWebSocket implements ChatSocket {
    interface Listener extends ChatSocket.Listener { }

    private static final int CONNECT_TIMEOUT_MS = 5000;
    /**
     * The daemon pings every 20 seconds. After this much silence the connection is dead: a forward over SSH can
     * stay open with nobody at its other end.
     */
    static int idleTimeoutMs = 50_000;
    /** How long this connection may be silent; read again before each message. */
    private volatile int silenceMs = idleTimeoutMs;
    /** When something last came, by {@link System#nanoTime}. */
    private volatile long heardAt = System.nanoTime();
    private final SecureRandom random = new SecureRandom();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final ExecutorService writeExec = Executors.newSingleThreadExecutor();
    private volatile Closeable transport;
    private volatile OutputStream out;

    ChatWebSocket(@NonNull String baseUrl,
                  @Nullable String unixSocketPath,
                  @Nullable String token,
                  @NonNull String path,
                  @NonNull ChatSocket.Listener listener) {
        Thread readerThread = new Thread(() -> runLoop(baseUrl, unixSocketPath, token, path, listener), "tpp-chat-ws");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    /** Sets how long the connection may be silent before it counts as dead. */
    void setSilence(int ms) {
        silenceMs = ms;
    }

    /** When something last came, by {@link System#nanoTime}. */
    long heardAt() {
        return heardAt;
    }

    /** Asks the other end for a sign of life; see {@link #heardAt}. */
    void ping() {
        write(0x9, new byte[0]);
    }

    @Override
    public boolean isOpen() {
        return !closed.get() && out != null;
    }

    @Override
    public void sendText(@NonNull String text) {
        write(0x1, text.getBytes(StandardCharsets.UTF_8));
    }

    private void write(int opcode, @NonNull byte[] payload) {
        if (closed.get()) return;
        try {
            writeExec.execute(() -> {
                OutputStream os = out;
                if (closed.get() || os == null) return;
                try {
                    writeFrame(os, opcode, payload);
                } catch (IOException ignored) {
                    close();
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Closed in the meantime
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        OutputStream os = out;
        if (os != null) {
            writeExec.execute(() -> {
                try { writeFrame(os, 0x8, new byte[0]); } catch (IOException ignored) { }
            });
        }
        Closeable t = transport;
        if (t instanceof SSLSocket) {
            // TLS says goodbye over the network, which the main thread must not do
            Thread closer = new Thread(() -> {
                try { t.close(); } catch (IOException ignored) { }
            }, "tpp-chat-ws-close");
            closer.setDaemon(true);
            closer.start();
        } else if (t != null) {
            try { t.close(); } catch (IOException ignored) { }
        }
        writeExec.shutdown();
    }

    private void runLoop(String baseUrl, @Nullable String unixSocketPath, @Nullable String token,
                         String path, ChatSocket.Listener listener) {
        try {
            InputStream rawIn;
            OutputStream rawOut;
            String hostHeader;
            if (unixSocketPath != null) {
                LocalSocket sock = new LocalSocket();
                sock.connect(new LocalSocketAddress(unixSocketPath, LocalSocketAddress.Namespace.FILESYSTEM));
                sock.setSoTimeout(idleTimeoutMs);
                transport = sock;
                rawIn = sock.getInputStream();
                rawOut = sock.getOutputStream();
                hostHeader = "localhost";
            } else {
                URI uri = URI.create(baseUrl);
                boolean tls = "https".equalsIgnoreCase(uri.getScheme()) || "wss".equalsIgnoreCase(uri.getScheme());
                String host = uri.getHost();
                if (host == null || host.isEmpty()) throw new IOException("Invalid host");
                int port = uri.getPort() > 0 ? uri.getPort() : (tls ? 443 : 80);
                Socket sock = new Socket();
                transport = sock;
                sock.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
                sock.setTcpNoDelay(true);
                sock.setSoTimeout(idleTimeoutMs);
                if (tls) {
                    sock = secure(sock, host, port);
                    transport = sock;
                }
                rawIn = sock.getInputStream();
                rawOut = sock.getOutputStream();
                hostHeader = host + ":" + port;
            }

            byte[] keyBytes = new byte[16];
            random.nextBytes(keyBytes);
            String wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP);

            StringBuilder req = new StringBuilder();
            req.append("GET ").append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(hostHeader).append("\r\n");
            req.append("Upgrade: websocket\r\n");
            req.append("Connection: Upgrade\r\n");
            req.append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n");
            req.append("Sec-WebSocket-Version: 13\r\n");
            if (token != null && !token.isEmpty()) {
                req.append("Authorization: Bearer ").append(token).append("\r\n");
            }
            req.append("\r\n");
            rawOut.write(req.toString().getBytes(StandardCharsets.UTF_8));
            rawOut.flush();

            BufferedInputStream in = new BufferedInputStream(rawIn, 8192);
            String statusLine = readLine(in);
            if (statusLine == null || !statusLine.contains(" 101 ")) {
                throw new IOException("WebSocket upgrade rejected: " + statusLine);
            }
            while (true) {
                String hdr = readLine(in);
                if (hdr == null || hdr.isEmpty()) break;
            }

            out = rawOut;
            heardAt = System.nanoTime();
            Socket tcp = transport instanceof Socket ? (Socket) transport : null;
            listener.onOpen();

            ByteArrayOutputStream fragmented = new ByteArrayOutputStream();
            boolean binary = false;
            while (!closed.get()) {
                int b0;
                if (tcp != null) tcp.setSoTimeout(silenceMs);
                try {
                    b0 = in.read();
                } catch (java.net.SocketTimeoutException e) {
                    // It may be silent for longer than when this wait began
                    if (System.nanoTime() - heardAt < silenceMs * 1_000_000L) continue;
                    throw e;
                }
                if (b0 < 0) break;
                heardAt = System.nanoTime();
                int b1 = in.read();
                if (b1 < 0) break;

                boolean fin = (b0 & 0x80) != 0;
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7F;
                if (len == 126) {
                    len = ((readByte(in) & 0xFF) << 8) | (readByte(in) & 0xFF);
                } else if (len == 127) {
                    len = 0;
                    for (int i = 0; i < 8; i++) {
                        len = (len << 8) | (readByte(in) & 0xFFL);
                    }
                }
                if (len > 16L * 1024 * 1024) {
                    throw new IOException("WebSocket frame too large");
                }
                byte[] mask = masked ? readFully(in, 4) : null;
                byte[] payload = readFully(in, (int) len);
                // Closing a local socket does not wake its reader: one more frame may still come
                if (closed.get()) break;
                if (mask != null) {
                    for (int i = 0; i < payload.length; i++) {
                        payload[i] ^= mask[i & 3];
                    }
                }

                if (opcode == 0x8) {
                    break;
                } else if (opcode == 0x9) {
                    final byte[] pongPayload = payload;
                    write(0xA, pongPayload);
                } else if (opcode <= 0x2) {
                    if (opcode != 0x0) binary = opcode == 0x2;
                    fragmented.write(payload);
                    if (fin) {
                        byte[] message = fragmented.toByteArray();
                        fragmented.reset();
                        if (binary) listener.onBinary(message);
                        else listener.onText(new String(message, StandardCharsets.UTF_8));
                    }
                }
            }
            if (!closed.get()) {
                close();
                listener.onClosed("Connection closed");
            }
        } catch (Exception e) {
            if (!closed.get()) {
                close();
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                listener.onClosed(msg);
            }
        }
    }

    /** TLS over a connected socket, with a certificate that is {@code host}'s: the factory alone does not look. */
    private static Socket secure(Socket plain, String host, int port) throws IOException {
        SSLSocket sock = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
            .createSocket(plain, host, port, true);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            SSLParameters parameters = sock.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            sock.setSSLParameters(parameters);
            sock.startHandshake();
        } else {
            sock.startHandshake();
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, sock.getSession())) {
                sock.close();
                throw new IOException("The certificate is not that of " + host);
            }
        }
        return sock;
    }

    private void writeFrame(OutputStream os, int opcode, byte[] payload) throws IOException {
        ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 14);
        frame.write(0x80 | (opcode & 0x0F));
        int len = payload.length;
        if (len < 126) {
            frame.write(0x80 | len);
        } else if (len < 65536) {
            frame.write(0x80 | 126);
            frame.write((len >>> 8) & 0xFF);
            frame.write(len & 0xFF);
        } else {
            frame.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) {
                frame.write((int) ((len >>> (8 * i)) & 0xFF));
            }
        }
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        frame.write(mask);
        for (int i = 0; i < len; i++) {
            frame.write(payload[i] ^ mask[i & 3]);
        }
        os.write(frame.toByteArray());
        os.flush();
    }

    private static int readByte(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new EOFException();
        return b;
    }

    private static byte[] readFully(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) throw new EOFException();
            off += n;
        }
        return buf;
    }

    @Nullable
    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        while (true) {
            int b = in.read();
            if (b < 0) return buf.size() == 0 ? null : buf.toString(StandardCharsets.UTF_8.name());
            if (b == '\n') {
                byte[] bytes = buf.toByteArray();
                int end = bytes.length;
                if (end > 0 && bytes[end - 1] == '\r') end--;
                return new String(bytes, 0, end, StandardCharsets.UTF_8);
            }
            buf.write(b);
        }
    }
}
