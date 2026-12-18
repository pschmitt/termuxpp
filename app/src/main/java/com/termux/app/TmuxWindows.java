package com.termux.app;

import android.os.Handler;
import android.os.SystemClock;
import android.util.Base64;

import androidx.annotation.Nullable;

import dev.pschmitt.termux.shared.logger.Logger;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * The tmux windows shown in a terminal, from two sources: reports the TermuxPP tmux plugin writes into the
 * terminal's output (OSC 7769), and snapshots of the shell-owned SSH helper over the session socket.
 * Main thread only, except {@link #awaitSelection}, which a socket thread uses to hand a chosen window to the
 * helper the moment it is chosen instead of with the next snapshot.
 */
final class TmuxWindows {
    static final long SWITCH_TIMEOUT_MS = 3000;
    private static final String LOG_TAG = "TmuxWindows";
    private static final long LEASE_MS = 6000;
    /** The prefix of a plugin report: the protocol name and version, then the base64 window list. */
    static final String REPORT_PREFIX = "tmux-windows;1;";
    /** Version 2 adds the tmux-agentbar state and prompt of each window, before the name. */
    static final String REPORT_PREFIX_V2 = "tmux-windows;2;";
    /** The tmux-agentbar states a report may carry; others are left out. */
    static final java.util.Set<String> AGENT_STATES = new java.util.HashSet<>(
        java.util.Arrays.asList("idle", "working", "done", "error", "waiting"));
    /**
     * Version 3 is version 2 with one more line before the windows, {@code H}, the host name, the ID of the
     * active pane and its current directory, tab-separated, for opening files that the terminal shows.
     */
    static final String REPORT_PREFIX_V3 = "tmux-windows;3;";
    static final String ZELLIJ_REPORT_PREFIX = "zellij-tabs;1;";
    /** Version 2 adds the OSC 7501 agent state and prompt of each Zellij tab, before the name. */
    static final String ZELLIJ_REPORT_PREFIX_V2 = "zellij-tabs;2;";
    /**
     * The plugin's select key ({@code user-keys[77]}, key {@code User77}): typed into the terminal, followed
     * by the digits of a window ID and Return, it selects that window.
     */
    static final String SELECT_KEYS = "\033[5;30077~";
    /** The choice that asks the SSH helper for a new window. Older helpers ignore it. */
    static final String NEW_WINDOW = "new";
    private final Handler handler;
    private final Runnable onChange;
    private final Map<String, Attachment> attachments = new HashMap<>();
    /** The window chosen for each attachment token and not yet handed to its helper. */
    private final Map<String, String> selections = new ConcurrentHashMap<>();
    private final Object signal = new Object();

    private static final class Attachment {
        /** The helper's token, or null for windows the plugin reports through the terminal. */
        @Nullable final String token;
        boolean zellij;
        JSONArray windows;
        /** The host, active pane and its directory of the last v3 report, or null. */
        @Nullable PaneContext context;
        String signature;
        Runnable expire;
        PendingSwitch pending;
        /** When a new window was asked for and has not shown up yet, or 0. */
        long creatingSince;

        Attachment(@Nullable String token) {
            this.token = token;
        }
    }

    /** Where a tmux client's active pane is: the host (as the host's daemon names it), the pane and its directory. */
    static final class PaneContext {
        final String host;
        final String paneId;
        final String path;

        PaneContext(String host, String paneId, String path) {
            this.host = host;
            this.paneId = paneId;
            this.path = path;
        }
    }

    TmuxWindows(Handler handler, Runnable onChange) {
        this.handler = handler;
        this.onChange = onChange;
    }

    Object update(String terminal, JSONArray args) throws JSONException {
        String token = args.getString(2);
        if (!token.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid attachment token");
        Attachment entry = attachments.get(terminal);
        if (args.length() == 3) {
            if (entry != null && token.equals(entry.token)) remove(terminal);
            return JSONObject.NULL;
        }
        JSONArray snapshot = args.getJSONArray(3);
        for (int i = 0; i < snapshot.length(); i++) {
            JSONObject row = snapshot.getJSONObject(i);
            if (!row.getString("id").matches("@[0-9]+")) throw new IllegalArgumentException("Invalid tmux window ID");
            row.getString("label");
            row.getBoolean("active");
        }
        // An SSH helper can be active on a host that also has the plugin. Keep the plugin's
        // attachment until the terminal clears it, including any switch awaiting a plugin report.
        if (entry != null && entry.token == null) return JSONObject.NULL;
        if (entry == null || !token.equals(entry.token)) {
            if (entry != null) forget(entry);
            entry = new Attachment(token);
            entry.expire = () -> remove(terminal);
            attachments.put(terminal, entry);
        }
        handler.removeCallbacks(entry.expire);
        handler.postDelayed(entry.expire, LEASE_MS);
        String signature = snapshot.toString();
        if (!signature.equals(entry.signature)) {
            entry.signature = signature;
            entry.windows = snapshot;
            if (entry.windows.length() > 1) entry.creatingSince = 0;
            resolveSwitch(entry);
            onChange.run();
        }
        // Helpers without the wait request still pick the choice up here, with their next snapshot.
        String selected = selections.remove(token);
        if (NEW_WINDOW.equals(selected)) return selected;
        for (int i = 0; selected != null && i < snapshot.length(); i++) {
            if (selected.equals(snapshot.getJSONObject(i).getString("id"))) return selected;
        }
        return JSONObject.NULL;
    }

    /**
     * Take a plugin report for a terminal: show its windows, or clear them for an empty or null report.
     *
     * @return False when the report is not one this version understands.
     */
    boolean report(String terminal, @Nullable String report) {
        JSONArray rows = report == null ? new JSONArray() : parseReport(report);
        if (rows == null) return false;
        boolean zellij = report != null
            && (report.startsWith(ZELLIJ_REPORT_PREFIX) || report.startsWith(ZELLIJ_REPORT_PREFIX_V2));
        Attachment entry = attachments.get(terminal);
        if (rows.length() == 0) {
            if (entry != null && entry.token == null && entry.zellij == zellij) remove(terminal);
            return true;
        }
        if (entry == null || entry.token != null || entry.zellij != zellij) {
            if (entry != null) forget(entry);
            entry = new Attachment(null);
            entry.zellij = zellij;
            attachments.put(terminal, entry);
        }
        entry.context = report == null ? null : parseContext(report);
        String signature = rows.toString();
        if (!signature.equals(entry.signature)) {
            entry.signature = signature;
            entry.windows = rows;
            if (entry.windows.length() > 1) entry.creatingSince = 0;
            resolveSwitch(entry);
            onChange.run();
        }
        return true;
    }

    /** Whether a terminal's windows come from the plugin, so a choice is typed into the terminal. */
    boolean isReported(String terminal) {
        Attachment entry = attachments.get(terminal);
        return entry != null && entry.token == null;
    }

    /** The host and active pane a terminal's plugin reported (version 3), or null. */
    @Nullable
    PaneContext getContext(String terminal) {
        Attachment entry = attachments.get(terminal);
        return entry == null || entry.token != null ? null : entry.context;
    }

    boolean isZellij(String terminal) {
        Attachment entry = attachments.get(terminal);
        return entry != null && entry.zellij;
    }

    /**
     * Parse a plugin report: {@code tmux-windows;1;} and the base64 of one line per window, with the ID,
     * index, active flag (0 or 1), the active pane's command and the name, separated by tabs. Version 2
     * ({@code tmux-windows;2;}) has the agent state and the agent's last prompt before the name, both
     * possibly empty. Version 3 is version 2 with an {@code H} line before the windows, see
     * {@link #parseContext}.
     *
     * @return The rows, or null for a report of another protocol or version, or one that does not parse.
     */
    @Nullable
    static JSONArray parseReport(String report) {
        boolean zellijV2 = report.startsWith(ZELLIJ_REPORT_PREFIX_V2);
        boolean zellij = zellijV2 || report.startsWith(ZELLIJ_REPORT_PREFIX);
        boolean v3 = report.startsWith(REPORT_PREFIX_V3);
        boolean agents = zellijV2 || v3 || report.startsWith(REPORT_PREFIX_V2);
        String prefix = zellijV2 ? ZELLIJ_REPORT_PREFIX_V2
            : zellij ? ZELLIJ_REPORT_PREFIX
            : v3 ? REPORT_PREFIX_V3
            : agents ? REPORT_PREFIX_V2 : REPORT_PREFIX;
        if (!report.startsWith(prefix)) return null;
        String text;
        try {
            text = new String(Base64.decode(report.substring(prefix.length()), Base64.DEFAULT),
                java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
        int count = agents ? 7 : 5;
        JSONArray rows = new JSONArray();
        try {
            for (String line : text.split("\n")) {
                if (line.isEmpty() || (v3 && line.startsWith("H\t"))) continue;
                String[] fields = line.split("\t", count);
                if (fields.length != count || !fields[0].matches(zellij ? "z[0-9]+" : "@[0-9]+") || !fields[1].matches("[0-9]+")
                    || !fields[2].matches("[01]")) return null;
                String name = truncate(fields[count - 1], 100);
                JSONObject row = new JSONObject()
                    .put("id", fields[0])
                    .put("label", fields[1] + "  " + name)
                    .put("name", name)
                    .put("active", fields[2].equals("1"));
                if (!fields[3].isEmpty())
                    row.put("program", truncate(fields[3], 64));
                if (agents && AGENT_STATES.contains(fields[4])) {
                    row.put("agent", fields[4]);
                    if (!fields[5].isEmpty()) row.put("agentPrompt", truncate(fields[5], 200));
                }
                rows.put(row);
            }
        } catch (JSONException e) {
            return null;
        }
        return rows;
    }

    /**
     * The host, active pane and its directory of a version 3 report.
     *
     * @return The context, or null for an older report, or one without a well formed {@code H} line.
     */
    @Nullable
    static PaneContext parseContext(String report) {
        if (!report.startsWith(REPORT_PREFIX_V3)) return null;
        String text;
        try {
            text = new String(Base64.decode(report.substring(REPORT_PREFIX_V3.length()), Base64.DEFAULT),
                java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
        for (String line : text.split("\n")) {
            if (!line.startsWith("H\t")) continue;
            String[] fields = line.split("\t", 4);
            if (fields.length != 4 || fields[1].isEmpty() || !fields[2].matches("%[0-9]+")) return null;
            return new PaneContext(truncate(fields[1], 255), fields[2], fields[3]);
        }
        return null;
    }

    private static String truncate(String text, int length) {
        return text.length() > length ? text.substring(0, length) : text;
    }

    JSONArray get(String terminal) {
        Attachment entry = attachments.get(terminal);
        return entry == null ? new JSONArray() : entry.windows;
    }

    enum Selection { UNAVAILABLE, ALREADY_ACTIVE, SWITCH_REQUESTED, SWITCH_PENDING }

    private final class PendingSwitch implements Runnable {
        final Attachment entry;
        final String id;
        final long requestedAt = SystemClock.elapsedRealtime();

        PendingSwitch(Attachment entry, String id) {
            this.entry = entry;
            this.id = id;
        }

        @Override
        public void run() {
            finish(false);
        }

        void finish(boolean confirmed) {
            handler.removeCallbacks(this);
            entry.pending = null;
            if (entry.token != null) selections.remove(entry.token, id);
            Logger.logDebug(LOG_TAG, "Switch " + (confirmed ? "confirmed" : "unconfirmed")
                + " after " + (SystemClock.elapsedRealtime() - requestedAt) + " ms");
        }
    }

    boolean isSwitchPending(String terminal, String id) {
        Attachment entry = attachments.get(terminal);
        return entry != null && entry.pending != null && id.equals(entry.pending.id);
    }

    private static JSONObject findWindow(JSONArray windows, String id) {
        for (int i = 0; i < windows.length(); i++) {
            JSONObject window = windows.optJSONObject(i);
            if (id.equals(window.optString("id"))) return window;
        }
        return null;
    }

    private void resolveSwitch(Attachment entry) {
        if (entry.pending == null) return;
        JSONObject window = findWindow(entry.windows, entry.pending.id);
        if (window != null && !window.optBoolean("active")) return;
        entry.pending.finish(window != null);
    }

    /**
     * The window after or before the one shown, wrapping around. A choice still awaiting its report
     * counts as shown, so that repeated steps keep moving.
     *
     * @return The window ID, or null without another window to go to.
     */
    @Nullable
    String adjacent(String terminal, boolean forward) {
        Attachment entry = attachments.get(terminal);
        if (entry == null) return null;
        int count = entry.windows.length();
        for (int i = 0; i < count; i++) {
            JSONObject window = entry.windows.optJSONObject(i);
            boolean current = entry.pending != null
                ? entry.pending.id.equals(window.optString("id")) : window.optBoolean("active");
            if (!current) continue;
            if (count < 2) return null;
            return entry.windows.optJSONObject((i + (forward ? 1 : count - 1)) % count).optString("id");
        }
        return null;
    }

    /**
     * Ask for a new window. A report plugin takes it as keys typed by the caller.
     *
     * @return False without an attachment, or while an earlier request is still unanswered.
     */
    boolean create(String terminal) {
        Attachment entry = attachments.get(terminal);
        if (entry == null) return false;
        long now = SystemClock.elapsedRealtime();
        if (entry.creatingSince != 0 && now - entry.creatingSince < SWITCH_TIMEOUT_MS) return false;
        entry.creatingSince = now;
        if (entry.token != null) {
            synchronized (signal) {
                selections.put(entry.token, NEW_WINDOW);
                signal.notifyAll();
            }
        }
        return true;
    }

    Selection select(String terminal, String id) {
        Attachment entry = attachments.get(terminal);
        if (entry == null) return Selection.UNAVAILABLE;
        JSONObject window = findWindow(entry.windows, id);
        if (window == null) return Selection.UNAVAILABLE;
        if (entry.pending != null) {
            if (id.equals(entry.pending.id)) return Selection.SWITCH_PENDING;
            // The last report can still show the old window while the previous choice is in flight.
            entry.pending.finish(false);
        } else if (window.optBoolean("active")) {
            return Selection.ALREADY_ACTIVE;
        }

        entry.pending = new PendingSwitch(entry, id);
        handler.postDelayed(entry.pending, SWITCH_TIMEOUT_MS);
        if (entry.token != null) {
            synchronized (signal) {
                selections.put(entry.token, id);
                signal.notifyAll();
            }
        }
        return Selection.SWITCH_REQUESTED;
    }

    /**
     * Wait until a window is chosen for the attachment with this token, and take the choice. Any thread.
     *
     * @return The window ID, or null when nothing was chosen in time.
     */
    String awaitSelection(String token, long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        synchronized (signal) {
            while (true) {
                String id = selections.remove(token);
                if (id != null) return id;
                long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (left <= 0) return null;
                signal.wait(left);
            }
        }
    }

    void remove(String terminal) {
        Attachment entry = attachments.remove(terminal);
        if (entry == null) return;
        forget(entry);
        onChange.run();
    }

    private void forget(Attachment entry) {
        if (entry.expire != null) handler.removeCallbacks(entry.expire);
        if (entry.token != null) selections.remove(entry.token);
        if (entry.pending != null) entry.pending.finish(false);
    }
}
