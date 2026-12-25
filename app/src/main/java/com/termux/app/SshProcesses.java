package com.termux.app;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.app.terminal.GestureCommandLaunch;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Finds and terminates the ssh processes of a host's sessions, from {@code /proc}.
 *
 * <p>A process is ssh by its command line, not by its name: in the Nix guest every process is the guest's launcher,
 * which maps the program into itself, so all of them are called {@code launcher}. It is a session's when it is below
 * the session's shell or has the session's terminal: the parent of a process whose own parent ended is 1. And it is
 * the host's when it connects to a destination that the session's command names, or listens on the host's forwarded
 * socket. So an ssh to somewhere else that was started in the same terminal is left alone.
 */
final class SshProcesses {
    private SshProcesses() { }

    /** The ssh options that take a value (ssh(1)). */
    private static final String OPTIONS_WITH_VALUE = "BbcDEeFIiJLlmOoPpQRSWw";

    /** What {@code /proc} says about a process. */
    static final class Proc {
        final int parent;
        /** The controlling terminal, 0 for none. */
        final int tty;
        /** The program's own arguments, without the guest launcher's. */
        @NonNull final List<String> args;

        Proc(int parent, int tty, @NonNull List<String> args) {
            this.parent = parent;
            this.tty = tty;
            this.args = args;
        }
    }

    /**
     * SIGTERMs the ssh processes that connect a host; returns the pids it signalled.
     *
     * @param sessions the host's sessions: the pid of each shell and the command it was started with
     * @param socket   the host's forwarded daemon socket
     */
    @NonNull
    static Collection<Integer> terminateSsh(@NonNull Map<Integer, String> sessions, @NonNull File socket) {
        if (sessions.isEmpty()) return new ArrayList<>();
        Collection<Integer> found = find(sessions, listener(socket), readTable(new File("/proc")));
        for (int pid : found) android.os.Process.sendSignal(pid, 15);
        return found;
    }

    /**
     * Whether the commands of all {@code sessions} failed and left their login shells, as {@code ssh::tmux} does when
     * it gives up. Not when one still runs, or when the user ended it.
     */
    static boolean commandsFailed(@NonNull Map<Integer, String> sessions) {
        return commandsFailed(sessions, new File("/proc"));
    }

    static boolean commandsFailed(@NonNull Map<Integer, String> sessions, @NonNull File procDir) {
        Map<Integer, Proc> table = readTable(procDir);
        for (int shell : sessions.keySet()) {
            Set<Integer> members = members(shell, table);
            members.add(shell);
            boolean failed = false;
            for (int pid : members) {
                try {
                    String environment = read(new File(new File(procDir, String.valueOf(pid)), "environ"));
                    failed |= Arrays.asList(environment.split("\0")).contains(GestureCommandLaunch.STARTUP_FAILED_ENV);
                } catch (IOException ignored) {
                    // Gone
                }
            }
            if (!failed) return false;
        }
        return !sessions.isEmpty();
    }

    /** The ssh processes of {@code sessions}; {@code listener} is the process behind the host's socket, or 0. */
    @NonNull
    static Collection<Integer> find(@NonNull Map<Integer, String> sessions, int listener,
                                    @NonNull Map<Integer, Proc> table) {
        Set<Integer> found = new TreeSet<>();
        for (Map.Entry<Integer, String> session : sessions.entrySet()) {
            List<String> words = words(session.getValue());
            for (int pid : members(session.getKey(), table)) {
                Proc proc = table.get(pid);
                if (proc == null || !isSsh(proc.args)) continue;
                String destination = destination(proc.args);
                if (pid == listener || (destination != null && words.contains(destination))) found.add(pid);
            }
        }
        return found;
    }

    /** The processes below {@code shell} and those with its terminal, whoever their parent is by now. */
    @NonNull
    private static Set<Integer> members(int shell, @NonNull Map<Integer, Proc> table) {
        Set<Integer> members = new HashSet<>();
        Proc root = table.get(shell);
        List<Integer> queue = new ArrayList<>();
        queue.add(shell);
        while (!queue.isEmpty()) {
            int parent = queue.remove(queue.size() - 1);
            for (Map.Entry<Integer, Proc> e : table.entrySet())
                if (e.getValue().parent == parent && members.add(e.getKey())) queue.add(e.getKey());
        }
        if (root != null && root.tty != 0)
            for (Map.Entry<Integer, Proc> e : table.entrySet())
                if (e.getValue().tty == root.tty) members.add(e.getKey());
        return members;
    }

    /** The words of a session's command, without quotes. */
    @NonNull
    private static List<String> words(@NonNull String command) {
        return Arrays.asList(command.replaceAll("[\"']", "").trim().split("[\\s;&|]+"));
    }

    private static boolean isSsh(@NonNull List<String> args) {
        return !args.isEmpty() && baseName(args.get(0)).equals("ssh");
    }

    @NonNull
    private static String baseName(@NonNull String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /** Where an ssh command line connects to: its first argument that is neither an option nor an option's value. */
    @Nullable
    static String destination(@NonNull List<String> args) {
        for (int i = 1; i < args.size(); i++) {
            String arg = args.get(i);
            if (arg.equals("--")) return i + 1 < args.size() ? args.get(i + 1) : null;
            if (!arg.startsWith("-") || arg.length() < 2) return arg;
            // Options can be joined (-tt, -qp 22, -p22); the first that takes a value ends the word
            for (int c = 1; c < arg.length(); c++) {
                if (OPTIONS_WITH_VALUE.indexOf(arg.charAt(c)) < 0) continue;
                if (c == arg.length() - 1) i++;
                break;
            }
        }
        return null;
    }

    /** The process table, of the processes the app may read (its own user's). */
    @NonNull
    static Map<Integer, Proc> readTable(@NonNull File procDir) {
        Map<Integer, Proc> table = new HashMap<>();
        File[] dirs = procDir.listFiles((dir, name) -> !name.isEmpty() && Character.isDigit(name.charAt(0)));
        if (dirs == null) return table;
        for (File dir : dirs) {
            try {
                Proc proc = parse(read(new File(dir, "stat")), read(new File(dir, "cmdline")));
                if (proc != null) table.put(Integer.parseInt(dir.getName()), proc);
            } catch (IOException | NumberFormatException ignored) {
                // Not ours, or gone
            }
        }
        return table;
    }

    @NonNull
    private static String read(@NonNull File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    /** A process from its {@code stat} ({@code pid (comm) state ppid pgrp session tty ...}) and {@code cmdline}. */
    @Nullable
    static Proc parse(@NonNull String stat, @NonNull String cmdline) {
        // The name may contain spaces and parentheses
        String[] rest = stat.substring(stat.lastIndexOf(')') + 1).trim().split("\\s+");
        if (rest.length < 5) return null;
        try {
            return new Proc(Integer.parseInt(rest[1]), Integer.parseInt(rest[4]), programArgs(cmdline));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * The arguments of the program itself. The guest's launcher runs as
     * {@code launcher [--reexec] [-b HOST:GUEST]... TARGET ARGV0 ARGV...}; TARGET takes ARGV0's place here, since a
     * program may be called by another name.
     */
    @NonNull
    static List<String> programArgs(@NonNull String cmdline) {
        List<String> args = new ArrayList<>(Arrays.asList(cmdline.split("\0")));
        if (!baseName(args.get(0)).equals("launcher")) return args;
        int i = 1;
        if (i < args.size() && args.get(i).equals("--reexec")) i++;
        while (i + 1 < args.size() && args.get(i).equals("-b")) i += 2;
        if (i >= args.size()) return args;
        List<String> program = new ArrayList<>();
        program.add(args.get(i));
        if (i + 2 < args.size()) program.addAll(args.subList(i + 2, args.size()));
        return program;
    }

    /** The process that listens on {@code socket}, 0 when there is none. */
    private static int listener(@NonNull File socket) {
        try (LocalSocket client = new LocalSocket()) {
            client.connect(new LocalSocketAddress(socket.getAbsolutePath(), LocalSocketAddress.Namespace.FILESYSTEM));
            return client.getPeerCredentials().getPid();
        } catch (IOException e) {
            return 0;
        }
    }
}
