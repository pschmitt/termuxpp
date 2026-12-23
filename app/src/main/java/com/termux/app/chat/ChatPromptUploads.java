package com.termux.app.chat;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;

/**
 * Brings the files of a prompt to its host, one after the other. When that broke off, the next run goes on with the
 * file it stopped at: what the host has already is not sent again. On the main thread only.
 */
final class ChatPromptUploads {

    interface Listener {
        /** False: the prompt was edited, deleted or sent another way meanwhile. Nothing more is heard then. */
        boolean goesOn();

        /** {@code sent} of the {@code all} bytes of the files are on the host. */
        void onProgress(long sent, long all);

        void onDone(@NonNull List<String> ids);

        void onFailed(@NonNull String message);
    }

    private final ChatClient client;
    private final String sessionId;
    private final List<ChatPromptFile> files;
    private final Listener listener;
    private final List<String> ids = new ArrayList<>();
    private final long all;
    private long done;

    private ChatPromptUploads(@NonNull ChatClient client, @NonNull String sessionId,
                              @NonNull List<ChatPromptFile> files, @NonNull Listener listener) {
        this.client = client;
        this.sessionId = sessionId;
        this.files = new ArrayList<>(files);
        this.listener = listener;
        long bytes = 0;
        for (ChatPromptFile f : files) bytes += f.bytes.length;
        all = bytes;
    }

    static void run(@NonNull ChatClient client, @NonNull String sessionId, @NonNull List<ChatPromptFile> files,
                    @NonNull Listener listener) {
        new ChatPromptUploads(client, sessionId, files, listener).next();
    }

    private void next() {
        if (!listener.goesOn()) return;
        if (ids.size() == files.size()) {
            listener.onDone(ids);
            return;
        }
        listener.onProgress(done, all);
        ChatPromptFile file = files.get(ids.size());
        String known = file.uploadedId(client.endpoint());
        if (known == null) {
            upload(file);
            return;
        }
        // From an earlier run. A daemon that was restarted since has forgotten it, and would leave the file out of
        // the prompt without a word
        client.hasUpload(known, new ChatClient.Callback<Boolean>() {
            @Override
            public void onSuccess(Boolean has) {
                if (has) {
                    onHost(file, known);
                } else {
                    file.uploaded(client.endpoint(), null);
                    upload(file);
                }
            }

            @Override
            public void onError(@NonNull String message) {
                if (listener.goesOn()) listener.onFailed(message);
            }
        });
    }

    private void upload(@NonNull ChatPromptFile file) {
        client.uploadFile(sessionId, file.mimeType, file.filename, file.bytes,
            sent -> { if (listener.goesOn()) listener.onProgress(done + sent, all); },
            new ChatClient.Callback<String>() {
                @Override
                public void onSuccess(String id) {
                    onHost(file, id);
                }

                @Override
                public void onError(@NonNull String message) {
                    if (listener.goesOn()) listener.onFailed(message);
                }
            });
    }

    private void onHost(@NonNull ChatPromptFile file, @NonNull String id) {
        file.uploaded(client.endpoint(), id);
        ids.add(id);
        done += file.bytes.length;
        next();
    }
}
