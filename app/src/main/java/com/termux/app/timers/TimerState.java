package com.termux.app.timers;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

import dev.pschmitt.termux.shared.logger.Logger;
import dev.pschmitt.termux.shared.termux.TermuxConstants;

/**
 * What the app remembers about each timer across restarts, in the app's private data directory (not the home):
 * {@code timers/state.json}, and the output of the last runs in {@code timers/logs/NAME.log}. Every method
 * synchronizes on the class; callers read, change and {@link #save} under that lock.
 */
public final class TimerState {

    private static final String LOG_TAG = "TimerState";

    static final File DIR = new File(TermuxConstants.TERMUX_INTERNAL_PRIVATE_APP_DATA_DIR_PATH, "timers");
    private static final File FILE = new File(DIR, "state.json");
    static final File LOGS_DIR = new File(DIR, "logs");

    /** A log is cut down to its newest half when it grows beyond this. */
    static final int MAX_LOG_BYTES = 256 * 1024;

    /** One timer's state; times in epoch milliseconds, 0 for never. */
    public static final class Item {
        public long firstSeen;
        /** When it last ran or was skipped for overlapping: the base of the next due time. */
        public long lastDue;
        public long lastStart;
        public long lastEnd;
        @Nullable public Integer lastExit;
        @Nullable public String lastTrigger;
        /** The start of the run in progress, 0 if none; with {@link #runningUntil}, its deadline. */
        public long running;
        public long runningUntil;
        /** When the alarm or job is armed for, 0 if not armed. */
        public long next;
        /** Armed as a job (with conditions) rather than an alarm. */
        public boolean job;

        JSONObject toJson() throws JSONException {
            JSONObject json = new JSONObject()
                .put("first_seen", firstSeen)
                .put("last_due", lastDue)
                .put("last_start", lastStart)
                .put("last_end", lastEnd)
                .put("running", running)
                .put("running_until", runningUntil)
                .put("next", next)
                .put("job", job);
            if (lastExit != null) json.put("last_exit", lastExit);
            if (lastTrigger != null) json.put("last_trigger", lastTrigger);
            return json;
        }

        static Item fromJson(JSONObject json) {
            Item item = new Item();
            item.firstSeen = json.optLong("first_seen");
            item.lastDue = json.optLong("last_due");
            item.lastStart = json.optLong("last_start");
            item.lastEnd = json.optLong("last_end");
            item.lastExit = json.has("last_exit") ? json.optInt("last_exit") : null;
            item.lastTrigger = json.has("last_trigger") ? json.optString("last_trigger") : null;
            item.running = json.optLong("running");
            item.runningUntil = json.optLong("running_until");
            item.next = json.optLong("next");
            item.job = json.optBoolean("job");
            return item;
        }

        /** A run is in progress and has not outlived its timeout. */
        public boolean isRunning(long now) {
            return running > 0 && now < runningUntil;
        }
    }

    private static Map<String, Item> sItems;

    private TimerState() {}

    /** The items by timer name; loaded once per process. */
    @NonNull
    public static synchronized Map<String, Item> items() {
        if (sItems == null) {
            sItems = new LinkedHashMap<>();
            try {
                if (FILE.isFile()) {
                    JSONObject json = new JSONObject(new String(Files.readAllBytes(FILE.toPath()), StandardCharsets.UTF_8));
                    for (Iterator<String> names = json.keys(); names.hasNext(); ) {
                        String name = names.next();
                        JSONObject item = json.optJSONObject(name);
                        if (item != null) sItems.put(name, Item.fromJson(item));
                    }
                }
            } catch (IOException | JSONException e) {
                Logger.logError(LOG_TAG, "Ignoring unreadable " + FILE + ": " + e.getMessage());
            }
        }
        return sItems;
    }

    /** The item of a timer, created (first seen now) if there is none. */
    @NonNull
    public static synchronized Item item(@NonNull String name, long now) {
        Item item = items().get(name);
        if (item == null) {
            item = new Item();
            item.firstSeen = now;
            items().put(name, item);
        }
        return item;
    }

    /** Write the state atomically. */
    public static synchronized void save() {
        try {
            JSONObject json = new JSONObject();
            for (Map.Entry<String, Item> entry : items().entrySet()) json.put(entry.getKey(), entry.getValue().toJson());
            //noinspection ResultOfMethodCallIgnored
            DIR.mkdirs();
            File temp = new File(DIR, "state.json.tmp");
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(json.toString(1).getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            if (!temp.renameTo(FILE)) throw new IOException("cannot rename " + temp + " to " + FILE);
        } catch (IOException | JSONException e) {
            Logger.logError(LOG_TAG, "Cannot save " + FILE + ": " + e.getMessage());
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Logs

    @NonNull
    static File logFile(@NonNull String name) {
        return new File(LOGS_DIR, name + ".log");
    }

    /** Append to a timer's log, keeping it below {@link #MAX_LOG_BYTES}. */
    public static synchronized void appendLog(@NonNull String name, @NonNull String text) {
        File file = logFile(name);
        try {
            //noinspection ResultOfMethodCallIgnored
            LOGS_DIR.mkdirs();
            try (FileOutputStream out = new FileOutputStream(file, true)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            if (file.length() > MAX_LOG_BYTES) {
                byte[] tail = tail(file, MAX_LOG_BYTES / 2);
                // Start at a whole line.
                int start = 0;
                while (start < tail.length && tail[start] != '\n') start++;
                File temp = new File(LOGS_DIR, name + ".log.tmp");
                try (FileOutputStream out = new FileOutputStream(temp)) {
                    out.write(tail, Math.min(start + 1, tail.length), tail.length - Math.min(start + 1, tail.length));
                }
                if (!temp.renameTo(file)) Logger.logError(LOG_TAG, "Cannot rotate " + file);
            }
        } catch (IOException e) {
            Logger.logError(LOG_TAG, "Cannot write " + file + ": " + e.getMessage());
        }
    }

    /** The newest {@code maxBytes} of a timer's log, "" if there is none. */
    @NonNull
    public static synchronized String readLog(@NonNull String name, int maxBytes) {
        if (!com.termux.app.intents.IntentScripts.isValidName(name)) return "";
        File file = logFile(name);
        if (!file.isFile()) return "";
        try {
            byte[] bytes = tail(file, maxBytes);
            int start = 0;
            if (file.length() > maxBytes) {
                while (start < bytes.length && bytes[start] != '\n') start++;
                start = Math.min(start + 1, bytes.length);
            }
            return new String(bytes, start, bytes.length - start, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static byte[] tail(File file, int maxBytes) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            long length = in.length();
            int size = (int) Math.min(length, maxBytes);
            byte[] bytes = new byte[size];
            in.seek(length - size);
            in.readFully(bytes);
            return bytes;
        }
    }
}
