package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public class ConnectionWatchdogTest {

    private static final class FakeScheduler implements BackgroundSaver.Scheduler {
        long now;
        final Map<Runnable, Long> due = new LinkedHashMap<>();

        @Override public void postDelayed(@NonNull Runnable r, long ms) { due.put(r, now + ms); }
        @Override public void cancel(@NonNull Runnable r) { due.remove(r); }

        void advance(long ms) {
            now += ms;
            for (Runnable r : new ArrayList<>(due.keySet())) {
                if (due.get(r) <= now) {
                    due.remove(r);
                    r.run();
                }
            }
        }
    }

    private final FakeScheduler scheduler = new FakeScheduler();
    private final List<String> probes = new ArrayList<>();
    private final Map<String, Consumer<Boolean>> pending = new HashMap<>();
    private final List<String> killed = new ArrayList<>();
    private final List<String> reconnected = new ArrayList<>();
    private final List<String> logged = new ArrayList<>();
    private boolean online = true;
    private ConnectionWatchdog watchdog;

    @Before
    public void setUp() {
        BackgroundSaver.Sessions sessions = new BackgroundSaver.Sessions() {
            @Override public void setOutputPaused(boolean paused) { }
            @NonNull @Override public List<String> hosts() { return Arrays.asList("fnuc", "gk4"); }
        };
        watchdog = new ConnectionWatchdog(scheduler, sessions, (host, alive) -> {
            probes.add(host);
            pending.put(host, alive);
        }, new ConnectionWatchdog.Killer() {
            @Override public void killSsh(@NonNull String host) { killed.add(host); }
            @Override public void reconnect(@NonNull String host) { reconnected.add(host); }
        }, logged::add, () -> online);
    }

    @Test
    public void aProbeThatSucceedsLeavesTheSessionsAlone() {
        watchdog.onVisible();
        assertEquals(Arrays.asList("fnuc", "gk4"), probes);
        pending.get("fnuc").accept(true);
        pending.get("gk4").accept(true);
        assertTrue(killed.isEmpty());
        assertTrue(logged.isEmpty());
    }

    @Test
    public void aConnectionFailureEndsOnlyThatHostsSsh() {
        watchdog.onVisible();
        pending.get("fnuc").accept(true);
        pending.get("gk4").accept(false);
        assertEquals(Arrays.asList("gk4"), killed);
        assertEquals(1, logged.size());
        assertTrue(logged.get(0).contains("gk4"));
    }

    @Test
    public void neverMoreThanOneProbePerHostInFlight() {
        watchdog.onVisible();
        watchdog.onVisible();
        assertEquals(Arrays.asList("fnuc", "gk4"), probes);
        pending.get("fnuc").accept(true);
        assertFalse(watchdog.isProbing("fnuc"));
        assertTrue(watchdog.isProbing("gk4"));
        watchdog.onVisible();
        assertEquals(Arrays.asList("fnuc", "gk4", "fnuc"), probes);
    }

    @Test
    public void networkChangesAreDebounced() {
        watchdog.onNetworkChanged();
        scheduler.advance(1500);
        watchdog.onNetworkChanged();
        scheduler.advance(1500);
        watchdog.onNetworkChanged();
        scheduler.advance(1999);
        assertTrue("nothing yet", probes.isEmpty());
        scheduler.advance(1);
        assertEquals(Arrays.asList("fnuc", "gk4"), probes);
        // One burst, one round of probes
        scheduler.advance(10_000);
        assertEquals(2, probes.size());
    }

    @Test
    public void withoutANetworkNothingIsEndedAndTheNextNetworkChecks() {
        online = false;
        watchdog.onNetworkChanged();
        scheduler.advance(2000);
        watchdog.onVisible();
        assertTrue(probes.isEmpty());
        online = true;
        watchdog.onNetworkChanged();
        scheduler.advance(2000);
        pending.get("fnuc").accept(false);
        assertEquals(Arrays.asList("fnuc"), killed);
    }

    @Test
    public void aNetworkLostDuringTheProbeEndsNothing() {
        watchdog.onVisible();
        online = false;
        pending.get("fnuc").accept(false);
        assertTrue(killed.isEmpty());
        assertFalse(watchdog.isProbing("fnuc"));
    }

    @Test
    public void aLoopThatGaveUpIsLookedForAtOnceAndOnceMoreLater() {
        watchdog.onVisible();
        pending.get("fnuc").accept(false);
        pending.get("gk4").accept(true);
        assertEquals(Arrays.asList("fnuc"), reconnected);
        scheduler.advance(ConnectionWatchdog.RECONNECT_MS);
        assertEquals(Arrays.asList("fnuc", "fnuc"), reconnected);
        scheduler.advance(10 * ConnectionWatchdog.RECONNECT_MS);
        assertEquals(2, reconnected.size());
    }

    @Test
    public void openingTheAppDoesNotEndAnSshThatIsJustReconnecting() {
        watchdog.onVisible();
        pending.get("fnuc").accept(false);
        pending.get("gk4").accept(true);
        probes.clear();
        watchdog.onVisible();
        assertEquals(Arrays.asList("gk4"), probes);
        pending.get("gk4").accept(true);
        // A new network breaks that attempt too
        watchdog.onNetworkChanged();
        scheduler.advance(2000);
        assertEquals(Arrays.asList("gk4", "fnuc", "gk4"), probes);
        pending.get("fnuc").accept(true);
        pending.get("gk4").accept(true);
        probes.clear();
        scheduler.advance(ConnectionWatchdog.RECONNECT_MS);
        watchdog.onVisible();
        assertEquals(Arrays.asList("fnuc", "gk4"), probes);
    }
}
