package com.termux.app.chat;

import android.graphics.Bitmap;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** A file attached to a prompt, and whether a host has it already (see {@link ChatPromptUploads}). */
final class ChatPromptFile {
    @NonNull final byte[] bytes;
    @NonNull final String mimeType;
    @Nullable final String filename;
    @Nullable final Bitmap thumb;
    /** The id the daemon at {@link #uploadedTo} gave the file; null while it is only here. */
    @Nullable private String uploadedId;
    @Nullable private String uploadedTo;

    ChatPromptFile(@NonNull byte[] bytes, @NonNull String mimeType, @Nullable String filename,
                   @Nullable Bitmap thumb) {
        this.bytes = bytes;
        this.mimeType = mimeType;
        this.filename = filename;
        this.thumb = thumb;
    }

    /** The names of those a bubble has no picture of. */
    @NonNull
    static java.util.List<String> withoutPicture(@NonNull java.util.List<ChatPromptFile> files) {
        java.util.List<String> names = new java.util.ArrayList<>();
        for (ChatPromptFile f : files) {
            if (f.isImage() && f.thumb != null) continue;
            names.add(f.filename != null && !f.filename.isEmpty() ? f.filename : f.isImage() ? "Image" : "File");
        }
        return names;
    }

    boolean isImage() {
        return mimeType.startsWith("image/");
    }

    @Nullable
    String uploadedId(@NonNull String endpoint) {
        return endpoint.equals(uploadedTo) ? uploadedId : null;
    }

    void uploaded(@NonNull String endpoint, @Nullable String id) {
        uploadedTo = endpoint;
        uploadedId = id;
    }
}
