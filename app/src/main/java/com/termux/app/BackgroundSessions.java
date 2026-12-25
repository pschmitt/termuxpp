package com.termux.app;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The terminal sessions whose output may be paused while the app is in the background: the ones the app itself
 * started with a command that runs {@code ssh::tmux} (a bookmark, the startup command or the Chat View's connect
 * command). Local sessions and other ssh sessions are never registered: a remote build in them would stall on a
 * blocked pty.
 */
public final class BackgroundSessions {

    /** What a registered session offers: pausing its output, and the pid of its shell. */
    public interface Pausable {
        void setOutputPaused(boolean paused);

        /** The pid of the session's shell (the root of its processes), 0 when it has none. */
        default int shellPid() {
            return 0;
        }

        /** Starts a new session with the same command, connecting {@code host}. */
        default void startAgain(@NonNull String host) { }
    }

    private static final Pattern TMUX_SSH = Pattern.compile("^\\s*ssh::tmux(\\s|$)");

    private static final class Entry {
        final Pausable session;
        final String command;
        @Nullable String host;

        Entry(Pausable session, String command) {
            this.session = session;
            this.command = command;
        }
    }

    private final Map<String, Entry> mEntries = new LinkedHashMap<>();
    private boolean mPaused;

    /** Whether {@code command} runs {@code ssh::tmux} as its command. */
    public static boolean isTmuxSshCommand(@Nullable String command) {
        return command != null && TMUX_SSH.matcher(command).find();
    }

    /** Registers the session when its command is {@code ssh::tmux}; returns whether it was. */
    public synchronized boolean register(@NonNull String key, @Nullable String command, @NonNull Pausable session) {
        if (!isTmuxSshCommand(command)) return false;
        mEntries.put(key, new Entry(session, command));
        // Started while the output is paused: it joins the pause
        if (mPaused) session.setOutputPaused(true);
        return true;
    }

    /** The host whose Chat View daemon this session connects; ignored for a session that is not registered. */
    public synchronized void setHost(@NonNull String key, @NonNull String host) {
        Entry entry = mEntries.get(key);
        if (entry != null) entry.host = host;
    }

    public synchronized void unregister(@NonNull String key) {
        mEntries.remove(key);
    }

    /** Pauses or resumes every registered session (and the ones registered later while paused). */
    public synchronized void setOutputPaused(boolean paused) {
        mPaused = paused;
        for (Entry entry : mEntries.values()) entry.session.setOutputPaused(paused);
    }

    /** The distinct hosts of the registered sessions. */
    @NonNull
    public synchronized List<String> hosts() {
        List<String> hosts = new ArrayList<>();
        for (Entry entry : mEntries.values())
            if (entry.host != null && !hosts.contains(entry.host)) hosts.add(entry.host);
        return hosts;
    }

    /**
     * Reads the output of {@code host}'s sessions although it is paused ({@code reading}), or pauses it again. A
     * session whose ssh ended must be read: its retry loop writes a line first, and with the terminal full of the
     * output held back until then it would wait for the app to be opened instead of reconnecting.
     */
    public synchronized void setReading(@NonNull String host, boolean reading) {
        if (!mPaused) return;
        for (Entry entry : mEntries.values())
            if (host.equals(entry.host)) entry.session.setOutputPaused(!reading);
    }

    /** The registered sessions that connect {@code host}: the pid of the shell and the command. */
    @NonNull
    public synchronized Map<Integer, String> shells(@NonNull String host) {
        Map<Integer, String> shells = new LinkedHashMap<>();
        for (Entry entry : mEntries.values()) {
            int pid = entry.session.shellPid();
            if (host.equals(entry.host) && pid > 0) shells.put(pid, entry.command);
        }
        return shells;
    }

    /**
     * Connects {@code host} with a new session in place of the registered ones, whose command gave up. Those stay
     * open as the plain shells they are now, and are forgotten here. Returns whether there was one.
     */
    public boolean startAgain(@NonNull String host) {
        Pausable first = null;
        synchronized (this) {
            for (java.util.Iterator<Entry> it = mEntries.values().iterator(); it.hasNext(); ) {
                Entry entry = it.next();
                if (!host.equals(entry.host)) continue;
                if (first == null) first = entry.session;
                if (mPaused) entry.session.setOutputPaused(false);
                it.remove();
            }
        }
        if (first == null) return false;
        first.startAgain(host);
        return true;
    }

    public synchronized int size() {
        return mEntries.size();
    }
}
