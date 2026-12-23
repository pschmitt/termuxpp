package com.termux.app.chat;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import dev.pschmitt.termux.shared.logger.Logger;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * The prompts of {@link ChatOutbox} on disk, one directory each: {@code prompt.json} and the attached files. It is in
 * the app's private data and not part of a backup. Everything is read and written on one thread, in the order asked
 * for; answers come on the main thread.
 */
final class ChatOutboxStore {
    private static final String LOG_TAG = "ChatOutboxStore";
    private static final String META = "prompt.json";
    /** A directory that is still being written. */
    private static final String PARTIAL = "partial-";

    private final File root;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService disk = Executors.newSingleThreadExecutor(r -> new Thread(r, "chat-outbox"));

    ChatOutboxStore(@NonNull File root) {
        this.root = root;
    }

    /** What is left from before, in no order. Half-written prompts are removed. */
    void load(@NonNull Consumer<List<JSONObject>> loaded) {
        disk.execute(() -> {
            List<JSONObject> found = new ArrayList<>();
            File[] dirs = root.listFiles();
            if (dirs != null) {
                for (File dir : dirs) {
                    JSONObject meta = dir.getName().startsWith(PARTIAL) ? null : readMeta(dir);
                    if (meta != null) found.add(meta); else delete(dir);
                }
            }
            main.post(() -> loaded.accept(found));
        });
    }

    @Nullable
    private static JSONObject readMeta(@NonNull File dir) {
        File file = new File(dir, META);
        if (!file.isFile()) return null;
        try {
            return new JSONObject(new String(read(file), StandardCharsets.UTF_8));
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Unreadable prompt", e);
            return null;
        }
    }

    void add(@NonNull String id, @NonNull JSONObject meta, @NonNull List<ChatPromptFile> files) {
        String json = meta.toString();
        disk.execute(() -> {
            File partial = new File(root, PARTIAL + id);
            try {
                delete(partial);
                if (!partial.mkdirs()) throw new IOException("Cannot create " + partial);
                for (int i = 0; i < files.size(); i++) write(new File(partial, "file-" + i), files.get(i).bytes);
                write(new File(partial, META), json.getBytes(StandardCharsets.UTF_8));
                File dir = new File(root, id);
                delete(dir);
                if (!partial.renameTo(dir)) throw new IOException("Cannot move " + partial);
            } catch (IOException e) {
                Logger.logStackTraceWithMessage(LOG_TAG, "Cannot keep a prompt", e);
                delete(partial);
            }
        });
    }

    /**
     * Replaces what is known of the prompt {@code id}; {@code written} runs when it is on disk. If that cannot be
     * done, the stored prompt is removed: an old state could have it sent a second time.
     */
    void update(@NonNull String id, @NonNull JSONObject meta, @Nullable Runnable written) {
        String json = meta.toString();
        disk.execute(() -> {
            File dir = new File(root, id);
            if (dir.isDirectory()) {
                try {
                    File next = new File(dir, META + ".new");
                    write(next, json.getBytes(StandardCharsets.UTF_8));
                    if (!next.renameTo(new File(dir, META))) throw new IOException("Cannot move " + next);
                } catch (IOException e) {
                    Logger.logStackTraceWithMessage(LOG_TAG, "Cannot update a prompt", e);
                    delete(dir);
                }
            }
            if (written != null) main.post(written);
        });
    }

    void remove(@NonNull String id) {
        disk.execute(() -> delete(new File(root, id)));
    }

    /** The files of the prompt {@code id} as {@link #describe} noted them; those that cannot be read are left out. */
    void readFiles(@NonNull String id, @NonNull JSONArray described, @NonNull Consumer<List<ChatPromptFile>> read) {
        disk.execute(() -> {
            List<ChatPromptFile> files = new ArrayList<>();
            for (int i = 0; i < described.length(); i++) {
                JSONObject d = described.optJSONObject(i);
                if (d == null) continue;
                try {
                    byte[] bytes = read(new File(new File(root, id), "file-" + i));
                    String mime = d.optString("mime", "application/octet-stream");
                    Bitmap thumb = mime.startsWith("image/") ? ChatClient.decodeDownsampled(bytes, 256) : null;
                    files.add(new ChatPromptFile(bytes, mime, d.isNull("name") ? null : d.optString("name"), thumb));
                } catch (IOException e) {
                    Logger.logStackTraceWithMessage(LOG_TAG, "An attachment is gone", e);
                }
            }
            main.post(() -> read.accept(files));
        });
    }

    @NonNull
    static JSONArray describe(@NonNull List<ChatPromptFile> files) throws org.json.JSONException {
        JSONArray described = new JSONArray();
        for (ChatPromptFile f : files) {
            described.put(new JSONObject().put("mime", f.mimeType).put("name", f.filename));
        }
        return described;
    }

    private static void write(@NonNull File file, @NonNull byte[] bytes) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
            out.getFD().sync();
        }
    }

    @NonNull
    private static byte[] read(@NonNull File file) throws IOException {
        byte[] bytes = new byte[(int) file.length()];
        try (InputStream in = new FileInputStream(file)) {
            for (int n = 0; n < bytes.length; ) {
                int got = in.read(bytes, n, bytes.length - n);
                if (got < 0) throw new IOException("Cut short: " + file);
                n += got;
            }
        }
        return bytes;
    }

    private static void delete(@NonNull File file) {
        // The description first: without it, what is left counts as half-written
        new File(file, META).delete();
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        file.delete();
    }
}
