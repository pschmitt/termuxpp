package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class BackgroundSaverTest {

    /** Time only moves when the test says so. */
    private static final class FakeScheduler implements BackgroundSaver.Scheduler {
        long now;
        final Map<Runnable, Long> due = new LinkedHashMap<>();

        @Override
        public void postDelayed(@NonNull Runnable runnable, long delayMs) {
            due.put(runnable, now + delayMs);
        }

        @Override
        public void cancel(@NonNull Runnable runnable) {
            due.remove(runnable);
        }

        void advance(long ms) {
            long target = now + ms;
            while (true) {
                Runnable next = null;
                long nextAt = Long.MAX_VALUE;
                for (Map.Entry<Runnable, Long> e : due.entrySet())
                    if (e.getValue() <= target && e.getValue() < nextAt) {
                        next = e.getKey();
                        nextAt = e.getValue();
                    }
                if (next == null) break;
                due.remove(next);
                now = nextAt;
                next.run();
            }
            now = target;
        }
    }

    private final FakeScheduler scheduler = new FakeScheduler();
    private final List<String> log = new ArrayList<>();
    private final Set<String> stored = new LinkedHashSet<>();
    private final List<Runnable> pendingResumes = new ArrayList<>();
    private final List<BackgroundSaver.SuspendReply> pendingSuspends = new ArrayList<>();
    private List<String> hosts = Arrays.asList("fnuc", "gk4");
    private boolean autoReplySuspend = true;
    private boolean autoDoneResume = true;
    private String suspendAnswer = "ok";
    private int pauseAfter = 30;
    private int suspendAfter = 120;
    private BackgroundSaver saver;

    @Before
    public void setUp() {
        BackgroundSaver.Sessions sessions = new BackgroundSaver.Sessions() {
            @Override public void setOutputPaused(boolean paused) { log.add(paused ? "pause" : "unpause"); }
            @NonNull @Override public List<String> hosts() { return hosts; }
        };
        BackgroundSaver.Daemon daemon = new BackgroundSaver.Daemon() {
            @Override
            public void suspend(@NonNull String host, @NonNull BackgroundSaver.SuspendReply reply) {
                log.add("suspend " + host);
                if (!autoReplySuspend) {
                    pendingSuspends.add(reply);
                    return;
                }
                switch (suspendAnswer) {
                    case "404": reply.onUnsupported(); break;
                    case "fail": reply.onFailed(); break;
                    default: reply.onSuspended(1);
                }
            }

            @Override
            public void resume(@NonNull String host, @NonNull Runnable done) {
                log.add("resume " + host);
                if (autoDoneResume) done.run();
                else pendingResumes.add(done);
            }
        };
        BackgroundSaver.Store store = new BackgroundSaver.Store() {
            @NonNull @Override public Set<String> load() { return new LinkedHashSet<>(stored); }
            @Override public void save(@NonNull Set<String> h) { stored.clear(); stored.addAll(h); }
        };
        saver = new BackgroundSaver(scheduler, sessions, daemon, store, () -> pauseAfter, () -> suspendAfter);
    }

    @Test
    public void sequenceIsPauseAt30AndSuspendAt120ThenResumeBeforeUnpause() {
        saver.onHidden();
        scheduler.advance(29_999);
        assertEquals(new ArrayList<String>(), log);
        scheduler.advance(1);
        assertEquals(Arrays.asList("pause"), log);
        scheduler.advance(89_999);
        assertEquals(Arrays.asList("pause"), log);
        scheduler.advance(1);
        assertEquals(Arrays.asList("pause", "suspend fnuc", "suspend gk4"), log);
        assertEquals(new LinkedHashSet<>(Arrays.asList("fnuc", "gk4")), stored);

        log.clear();
        saver.onVisible();
        assertEquals(Arrays.asList("resume fnuc", "resume gk4", "unpause"), log);
        assertTrue(stored.isEmpty());
    }

    @Test
    public void pauseIsLiftedOnlyAfterTheResumesAnswered() {
        autoDoneResume = false;
        saver.onHidden();
        scheduler.advance(120_000);
        log.clear();
        saver.onVisible();
        assertEquals(Arrays.asList("resume fnuc", "resume gk4"), log);
        pendingResumes.get(0).run();
        assertFalse(log.contains("unpause"));
        pendingResumes.get(1).run();
        assertEquals(Arrays.asList("resume fnuc", "resume gk4", "unpause"), log);
    }

    @Test
    public void pauseIsLiftedAfterTimeoutWhenADaemonDoesNotAnswer() {
        autoDoneResume = false;
        saver.onHidden();
        scheduler.advance(120_000);
        log.clear();
        saver.onVisible();
        scheduler.advance(BackgroundSaver.RESUME_TIMEOUT_MS);
        assertEquals(Arrays.asList("resume fnuc", "resume gk4", "unpause"), log);
    }

    @Test
    public void visibleBeforeTheDeadlinesCancelsTheTimers() {
        saver.onHidden();
        scheduler.advance(20_000);
        saver.onVisible();
        scheduler.advance(10 * 60_000);
        assertEquals(new ArrayList<String>(), log);
        assertTrue(scheduler.due.isEmpty());
    }

    @Test
    public void visibleBetweenPauseAndSuspendNeverSuspends() {
        saver.onHidden();
        scheduler.advance(60_000);
        saver.onVisible();
        scheduler.advance(10 * 60_000);
        assertEquals(Arrays.asList("pause", "unpause"), log);
    }

    @Test
    public void zeroTurnsAStepOff() {
        pauseAfter = 0;
        saver.onHidden();
        scheduler.advance(200_000);
        assertEquals(Arrays.asList("suspend fnuc", "suspend gk4"), log);

        log.clear();
        saver.onVisible();
        pauseAfter = 30;
        suspendAfter = 0;
        saver.onHidden();
        scheduler.advance(200_000);
        assertEquals(Arrays.asList("resume fnuc", "resume gk4", "pause"), log);
    }

    @Test
    public void anOlderDaemonAnswering404IsSkippedAndNotResumed() {
        suspendAnswer = "404";
        saver.onHidden();
        scheduler.advance(120_000);
        assertTrue("nothing suspended, nothing remembered", stored.isEmpty());
        log.clear();
        saver.onVisible();
        assertEquals(Arrays.asList("unpause"), log);
    }

    @Test
    public void aFailedSuspendIsNotRemembered() {
        suspendAnswer = "fail";
        saver.onHidden();
        scheduler.advance(120_000);
        assertTrue(stored.isEmpty());
    }

    @Test
    public void onlyTheSuspendedHostsAreResumed() {
        saver.onHidden();
        scheduler.advance(120_000);
        stored.remove("gk4");
        log.clear();
        saver.onVisible();
        assertEquals(Arrays.asList("resume fnuc", "unpause"), log);
    }

    @Test
    public void aSuspendThatLandsAfterTheAppIsVisibleIsUndone() {
        autoReplySuspend = false;
        saver.onHidden();
        scheduler.advance(120_000);
        saver.onVisible();
        log.clear();
        pendingSuspends.get(0).onSuspended(1);
        assertEquals(Arrays.asList("resume fnuc"), log);
        assertFalse(stored.contains("fnuc"));
    }

    @Test
    public void persistedFlagIsResumedOnStart() {
        stored.addAll(Arrays.asList("fnuc"));
        saver.recoverPersisted();
        assertEquals(Arrays.asList("resume fnuc"), log);
        assertTrue(stored.isEmpty());
    }

    @Test
    public void aSecondHiddenCallDoesNotRestartTheTimers() {
        saver.onHidden();
        scheduler.advance(20_000);
        saver.onHidden();
        scheduler.advance(10_000);
        assertEquals(Arrays.asList("pause"), log);
    }
}
