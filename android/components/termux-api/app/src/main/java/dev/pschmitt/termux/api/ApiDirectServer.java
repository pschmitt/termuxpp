package dev.pschmitt.termux.api;

import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;

import androidx.annotation.NonNull;

import dev.pschmitt.termux.shared.errors.Error;
import dev.pschmitt.termux.shared.logger.Logger;
import dev.pschmitt.termux.shared.shell.am.AmSocketServer;
import dev.pschmitt.termux.shared.termux.TermuxConstants;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The direct way for {@code tpp} to reach the API: an abstract unix socket, served by the main
 * process only, that runs the {@code am} command line of an API call in the app, as the TermuxAm
 * socket would, but without that socket and its client.
 *
 * <p>Only the app's own uid may connect (checked with the peer credentials, like the TermuxAm and
 * {@link SocketListener} sockets). The request is a big-endian u32 length followed by the
 * arguments of the am command, each terminated by NUL. The answer is one status byte (0: the
 * command ran and printed nothing on its standard error) and the text of its standard error.
 * The client falls back to TermuxAm when this server is missing (older app), refuses or does not
 * answer in time (frozen process).
 *
 * <p>It must only run in the main process: Android freezes cached secondary processes (the Tasker
 * plugin's ":background"), and a socket owned by a frozen process accepts connections and never
 * answers.
 */
public final class ApiDirectServer {

    public static final String LOG_TAG = "ApiDirectServer";

    public static final String ADDRESS = TermuxConstants.TERMUX_API_PACKAGE_NAME + "://direct";

    /** Upper bound of a request; the longest (a clipboard or intent argument) is far below. */
    static final int MAX_REQUEST = 4 * 1024 * 1024;
    private static final int READ_TIMEOUT_MS = 5000;

    private static Thread server = null;

    private ApiDirectServer() {
    }

    public static synchronized void start(@NonNull Context context) {
        if (server != null) return;
        final Context app = context.getApplicationContext();
        server = new Thread(() -> serve(app), "ApiDirectServer");
        server.setDaemon(true);
        server.start();
    }

    private static void serve(Context context) {
        try (LocalServerSocket listen = new LocalServerSocket(ADDRESS)) {
            final int uid = context.getApplicationInfo().uid;
            while (true) {
                final LocalSocket con = listen.accept();
                // One thread per call: a call may take a moment (the broadcast), and a client
                // that stalls must not hold up the others.
                Thread t = new Thread(() -> handle(context, con, uid), "ApiDirectServer-call");
                t.setDaemon(true);
                t.start();
            }
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Error listening for connections", e);
            synchronized (ApiDirectServer.class) {
                server = null;
            }
        }
    }

    private static void handle(Context context, LocalSocket con, int uid) {
        try (LocalSocket c = con) {
            if (c.getPeerCredentials().getUid() != uid) {
                Logger.logWarn(LOG_TAG, "Refusing a connection from uid " + c.getPeerCredentials().getUid());
                return;
            }
            c.setSoTimeout(READ_TIMEOUT_MS);
            List<String> argv = readRequest(new DataInputStream(c.getInputStream()));
            byte[] answer = run(context, argv);
            try {
                OutputStream out = c.getOutputStream();
                out.write(answer);
                out.flush();
            } catch (IOException e) {
                // The client has what it needs once the app contacts it, and may be gone by now.
                Logger.logDebug(LOG_TAG, "Client left before the answer: " + e.getMessage());
            }
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Error handling a call", e);
        }
    }

    /** The argument vector of a request; IOException for a malformed or oversized one. */
    static List<String> readRequest(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > MAX_REQUEST) throw new IOException("bad request length " + length);
        byte[] body = new byte[length];
        in.readFully(body);
        return parseArguments(body);
    }

    static List<String> parseArguments(byte[] body) throws IOException {
        List<String> argv = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < body.length; i++) {
            if (body[i] == 0) {
                argv.add(new String(body, start, i - start, StandardCharsets.UTF_8));
                start = i + 1;
            }
        }
        if (start != body.length) throw new IOException("unterminated argument");
        return argv;
    }

    /** Run the am command and build the answer: status byte, then the standard error text. */
    static byte[] run(Context context, List<String> argv) {
        // Only what the API client sends: a broadcast to the API receiver.
        if (argv.size() < 4 || !argv.get(0).equals("broadcast")) {
            return answer(1, "not an API broadcast");
        }
        StringBuilder stdout = new StringBuilder();
        StringBuilder stderr = new StringBuilder();
        Error error = AmSocketServer.runAmCommand(context, argv.toArray(new String[0]), stdout, stderr, false);
        boolean ok = error == null && stderr.length() == 0;
        return answer(ok ? 0 : 1, stderr.toString());
    }

    static byte[] answer(int status, String text) {
        byte[] t = text.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[1 + t.length];
        out[0] = (byte) status;
        System.arraycopy(t, 0, out, 1, t.length);
        return out;
    }
}
