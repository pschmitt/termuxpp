package com.termux.app.chat;

import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

/** A socket that stands in for the daemon: it answers each request by {@link Handler} and keeps what was asked. */
final class FakeDaemon implements Closeable {
    interface Handler {
        /** {@code request} is "METHOD path body". The answer: "200 body"; null closes without one. */
        String answer(String request);
    }

    /** "METHOD path body" of each request, in order. */
    final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    volatile Handler handler;
    private final ServerSocket server;

    FakeDaemon(Handler handler) throws IOException {
        this.handler = handler;
        server = new ServerSocket(0, 20, InetAddress.getLoopbackAddress());
        Thread acceptor = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    serve(socket);
                } catch (Exception e) {
                    // closed
                }
            }
        });
        acceptor.setDaemon(true);
        acceptor.start();
    }

    private void serve(Socket socket) throws IOException {
        InputStream in = socket.getInputStream();
        String[] first = line(in).split(" ");
        int length = 0;
        for (String header = line(in); !header.isEmpty(); header = line(in)) {
            if (header.toLowerCase().startsWith("content-length:")) length = Integer.parseInt(header.substring(15).trim());
        }
        byte[] body = new byte[length];
        for (int n = 0; n < length; ) n += in.read(body, n, length - n);
        String request = first[0] + " " + first[1] + " " + new String(body, StandardCharsets.UTF_8);
        requests.add(request.trim());
        String answer = handler.answer(request.trim());
        if (answer == null) return;
        byte[] bytes = answer.substring(3).trim().getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + answer.substring(0, 3) + " X\r\n"
            + (answer.startsWith("304") ? "" : "Content-Length: " + bytes.length + "\r\n") + "Connection: close\r\n\r\n";
        socket.getOutputStream().write(head.getBytes(StandardCharsets.UTF_8));
        socket.getOutputStream().write(bytes);
        socket.getOutputStream().flush();
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int b = in.read(); b != -1 && b != '\n'; b = in.read()) if (b != '\r') out.write(b);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    String url() {
        return "http://127.0.0.1:" + server.getLocalPort();
    }

    /** The requests that start with {@code prefix}. */
    List<String> asked(String prefix) {
        List<String> found = new ArrayList<>();
        synchronized (requests) {
            for (String r : requests) if (r.startsWith(prefix)) found.add(r);
        }
        return found;
    }

    /** Runs the main looper until {@code done}, for at most five seconds. */
    static void until(BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + 5_000_000_000L;
        while (!done.getAsBoolean()) {
            if (System.nanoTime() > end) throw new AssertionError("nothing happened");
            shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(5);
        }
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
