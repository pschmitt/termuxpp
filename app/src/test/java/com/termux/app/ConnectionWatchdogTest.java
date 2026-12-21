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
    private final List<String> logged = new ArrayList<>();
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
        }, killed::add, logged::add);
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
    public void sshProcessesBelowTheShellAreFound() {
        Map<Integer, int[]> table = new HashMap<>();
        table.put(10, new int[] {1, 0});    // the shell's parent
        table.put(100, new int[] {10, 0});  // the session's shell
        table.put(101, new int[] {100, 0}); // the ssh::tmux function's subshell
        table.put(102, new int[] {101, 1}); // ssh
        table.put(103, new int[] {102, 1}); // a ProxyCommand ssh below it
        table.put(200, new int[] {10, 0});  // another session's shell
        table.put(201, new int[] {200, 1}); // its ssh
        table.put(300, new int[] {1, 1});   // a mux master that is nobody's child
        List<Integer> found = ConnectionWatchdog.sshDescendants(100, table);
        java.util.Collections.sort(found);
        assertEquals(Arrays.asList(102, 103), found);
    }

    @Test
    public void procStatIsParsedAroundACommandWithSpacesAndParentheses() {
        assertEquals(22, SshProcesses.parseStat("4242 (ssh) S 22 4242 4242 34816 4242 4194304 0")[0]);
        assertEquals(1, SshProcesses.parseStat("4242 (ssh) S 22 4242")[1]);
        int[] odd = SshProcesses.parseStat("4243 (my (cmd) x) R 77 1 1");
        assertEquals(77, odd[0]);
        assertEquals(0, odd[1]);
    }
}
