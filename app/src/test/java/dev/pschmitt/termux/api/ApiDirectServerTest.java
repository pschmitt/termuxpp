package dev.pschmitt.termux.api;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Application;
import android.content.Intent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class ApiDirectServerTest {

    private static byte[] request(String... args) {
        StringBuilder body = new StringBuilder();
        for (String a : args) body.append(a).append('\0');
        byte[] b = body.toString().getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(4 + b.length).putInt(b.length).put(b).array();
    }

    @Test public void argumentsAreNulTerminatedAndKeepBlanksAndUtf8() throws Exception {
        List<String> argv = ApiDirectServer.readRequest(new DataInputStream(
            new ByteArrayInputStream(request("broadcast", "--es", "text", "a b \"c\" ä", ""))));
        assertEquals(Arrays.asList("broadcast", "--es", "text", "a b \"c\" ä", ""), argv);
    }

    @Test public void anUnterminatedArgumentIsRejected() {
        try {
            ApiDirectServer.parseArguments("broadcast\0--es".getBytes(StandardCharsets.UTF_8));
            fail("accepted");
        } catch (IOException expected) {
            // ok
        }
    }

    @Test public void anOversizedOrNegativeLengthIsRejected() {
        for (int length : new int[] {-1, ApiDirectServer.MAX_REQUEST + 1}) {
            byte[] header = ByteBuffer.allocate(4).putInt(length).array();
            try {
                ApiDirectServer.readRequest(new DataInputStream(new ByteArrayInputStream(header)));
                fail("accepted " + length);
            } catch (IOException expected) {
                // ok
            }
        }
    }

    @Test public void aTruncatedRequestFails() {
        byte[] full = request("broadcast", "x");
        byte[] cut = Arrays.copyOf(full, full.length - 3);
        try {
            ApiDirectServer.readRequest(new DataInputStream(new ByteArrayInputStream(cut)));
            fail("accepted");
        } catch (IOException expected) {
            // ok
        }
    }

    @Test public void onlyBroadcastsAreRun() {
        Application context = RuntimeEnvironment.getApplication();
        byte[] answer = ApiDirectServer.run(context, Arrays.asList("start", "-a", "x", "y"));
        assertEquals(1, answer[0]);
        answer = ApiDirectServer.run(context, Arrays.asList("broadcast"));
        assertEquals(1, answer[0]);
    }

    @Test public void theAnswerIsAStatusByteAndTheText() {
        assertArrayEquals(new byte[] {0}, ApiDirectServer.answer(0, ""));
        assertArrayEquals(new byte[] {1, 'n', 'o'}, ApiDirectServer.answer(1, "no"));
    }

    @Test public void aRepeatedCallIsRecognisedByItsSocket() {
        Intent first = new Intent().putExtra("socket_output", "test-repeat-a");
        assertFalse(TermuxApiReceiver.isRepeatedCall(first));
        assertTrue(TermuxApiReceiver.isRepeatedCall(new Intent().putExtra("socket_output", "test-repeat-a")));
        assertFalse(TermuxApiReceiver.isRepeatedCall(new Intent().putExtra("socket_output", "test-repeat-b")));
        // calls without sockets are never dropped
        assertFalse(TermuxApiReceiver.isRepeatedCall(new Intent()));
        assertFalse(TermuxApiReceiver.isRepeatedCall(new Intent()));
    }
}
