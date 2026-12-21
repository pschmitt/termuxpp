package com.termux.app;

import androidx.annotation.NonNull;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Finds and terminates the ssh processes below a session's shell, from {@code /proc}. */
final class SshProcesses {
    private SshProcesses() { }

    /** SIGTERMs the ssh processes below each shell pid; returns the pids it signalled. */
    @NonNull
    static List<Integer> terminateSsh(@NonNull List<Integer> shellPids) {
        List<Integer> killed = new ArrayList<>();
        if (shellPids.isEmpty()) return killed;
        Map<Integer, int[]> table = readTable();
        for (int shell : shellPids) {
            for (int pid : ConnectionWatchdog.sshDescendants(shell, table)) {
                android.os.Process.sendSignal(pid, 15);
                killed.add(pid);
            }
        }
        return killed;
    }

    /** {@code pid -> {ppid, 1 when the command is ssh}} of every process whose stat the app may read. */
    @NonNull
    private static Map<Integer, int[]> readTable() {
        Map<Integer, int[]> table = new HashMap<>();
        File[] dirs = new File("/proc").listFiles((dir, name) -> !name.isEmpty() && Character.isDigit(name.charAt(0)));
        if (dirs == null) return table;
        for (File dir : dirs) {
            try {
                String stat = new String(Files.readAllBytes(new File(dir, "stat").toPath()), StandardCharsets.UTF_8);
                int[] parsed = parseStat(stat);
                if (parsed != null) table.put(Integer.parseInt(dir.getName()), parsed);
            } catch (IOException | NumberFormatException ignored) {
                // Not ours, or gone
            }
        }
        return table;
    }

    /** {@code {ppid, isSsh}} of a {@code /proc/PID/stat} line ({@code pid (comm) state ppid ...}), or null. */
    static int[] parseStat(@NonNull String stat) {
        int open = stat.indexOf('(');
        int close = stat.lastIndexOf(')');
        if (open < 0 || close < open) return null;
        String comm = stat.substring(open + 1, close);
        String[] rest = stat.substring(close + 1).trim().split("\\s+");
        if (rest.length < 2) return null;
        try {
            return new int[] {Integer.parseInt(rest[1]), comm.equals("ssh") ? 1 : 0};
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
