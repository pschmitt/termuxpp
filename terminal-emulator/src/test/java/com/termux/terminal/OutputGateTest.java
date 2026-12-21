package com.termux.terminal;

import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import junit.framework.TestCase;

public class OutputGateTest extends TestCase {

    private PipedOutputStream mOut;
    private OutputGate mGate;
    private ByteQueue mQueue;
    private AtomicInteger mWakeups;
    private Thread mReader;

    @Override
    protected void setUp() throws Exception {
        mOut = new PipedOutputStream();
        PipedInputStream in = new PipedInputStream(mOut, 64 * 1024);
        mGate = new OutputGate();
        mQueue = new ByteQueue(64 * 1024);
        mWakeups = new AtomicInteger();
        mReader = new Thread(() -> OutputGate.pump(in, mGate, mQueue, mWakeups::incrementAndGet), "test-reader");
        mReader.start();
    }

    @Override
    protected void tearDown() throws Exception {
        mQueue.close();
        mGate.setPaused(false);
        mOut.close();
        mReader.join(2000);
    }

    private void awaitQueued(int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (mWakeups.get() < expected) {
            if (System.nanoTime() > deadline) fail("reader did not queue chunk " + expected);
            Thread.sleep(5);
        }
    }

    private void awaitWaiting() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!mGate.isWaiting()) {
            if (System.nanoTime() > deadline) fail("reader never blocked at the gate");
            Thread.sleep(5);
        }
    }

    private String drain() {
        byte[] buf = new byte[1024];
        int n = mQueue.read(buf, false);
        return n <= 0 ? "" : new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8);
    }

    public void testReaderBlocksWhilePausedAndResumesWithoutLosingBytes() throws Exception {
        mOut.write("one".getBytes());
        mOut.flush();
        awaitQueued(1);

        mGate.setPaused(true);
        // A read that was already blocked may still deliver one chunk; after that the reader waits at the gate.
        mOut.write("two".getBytes());
        mOut.flush();
        awaitWaiting();
        int queuedWhenPaused = mWakeups.get();
        StringBuilder got = new StringBuilder(drain());

        mOut.write("three".getBytes());
        mOut.write("four".getBytes());
        mOut.flush();
        Thread.sleep(150);
        assertEquals("nothing is read while paused", queuedWhenPaused, mWakeups.get());
        assertEquals("", drain());

        mGate.setPaused(false);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (got.length() < "onetwothreefour".length()) {
            if (System.nanoTime() > deadline) fail("bytes lost, got " + got);
            got.append(drain());
            Thread.sleep(5);
        }
        assertEquals("onetwothreefour", got.toString());
    }

    public void testNotPausedReadsStraightThrough() throws Exception {
        mOut.write("abc".getBytes());
        mOut.flush();
        awaitQueued(1);
        assertEquals("abc", drain());
        assertFalse(mGate.isWaiting());
    }

    public void testWaitingReaderWakesWhenResumed() throws Exception {
        mGate.setPaused(true);
        awaitWaiting();
        mGate.setPaused(false);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (mGate.isWaiting()) {
            if (System.nanoTime() > deadline) fail("reader still waiting");
            Thread.sleep(5);
        }
    }
}
