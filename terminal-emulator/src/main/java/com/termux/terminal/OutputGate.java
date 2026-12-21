package com.termux.terminal;

import java.io.IOException;
import java.io.InputStream;

/**
 * Lets a session's output reader thread stop reading the pty while paused. A paused reader waits on this monitor
 * (no polling, no timeouts), so the kernel's pty buffer fills, the process behind it (ssh) stops reading its
 * channel and the remote side's output is held back, not dropped. Nothing is read and discarded: bytes already read
 * are always queued, and the rest stays in the pty until {@link #setPaused} lifts the pause.
 */
public final class OutputGate {

    private boolean mPaused;
    private int mWaiting;

    public synchronized void setPaused(boolean paused) {
        if (mPaused == paused) return;
        mPaused = paused;
        if (!paused) notifyAll();
    }

    public synchronized boolean isPaused() {
        return mPaused;
    }

    /** Whether a reader is blocked at the gate right now. */
    public synchronized boolean isWaiting() {
        return mWaiting > 0;
    }

    /** Blocks while paused; returns false when interrupted. */
    public synchronized boolean awaitOpen() {
        mWaiting++;
        try {
            while (mPaused) wait();
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            mWaiting--;
        }
    }

    /**
     * The output reader loop: wait at the gate, read, queue, tell {@code onData}. Ends at the end of the stream, when
     * the queue is closed or on an error, like the loop it replaced.
     */
    static void pump(InputStream in, OutputGate gate, ByteQueue queue, Runnable onData) {
        final byte[] buffer = new byte[4096];
        try {
            while (true) {
                if (!gate.awaitOpen()) return;
                int read = in.read(buffer);
                if (read == -1) return;
                if (!queue.write(buffer, 0, read)) return;
                onData.run();
            }
        } catch (IOException e) {
            // Ignore, just shutting down.
        }
    }
}
