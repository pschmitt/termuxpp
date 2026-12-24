package com.termux.app.chat;

import android.content.ContentResolver;
import android.content.Intent;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

/** What another app shared ({@code ACTION_SEND}, {@code ACTION_SEND_MULTIPLE}), for a prompt's draft. */
public final class ChatShare {
    /** As many files as one prompt takes from a share. */
    static final int MOST_FILES = 20;

    @NonNull public final String text;
    @NonNull public final List<Uri> files;
    /** The shortcut that was picked in the share sheet, that is, a conversation; null for the app itself. */
    @Nullable public final String shortcutId;

    ChatShare(@NonNull String text, @NonNull List<Uri> files, @Nullable String shortcutId) {
        this.text = text;
        this.files = files;
        this.shortcutId = shortcutId;
    }

    /** Reads the intent; null when it shares nothing that can be used. {@code ownPackage}: this app's id. */
    @Nullable
    public static ChatShare from(@Nullable Intent intent, @NonNull String ownPackage) {
        if (intent == null) return null;
        String action = intent.getAction();
        List<Uri> uris = new ArrayList<>();
        try {
            if (Intent.ACTION_SEND.equals(action)) {
                Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                if (uri != null) uris.add(uri);
            } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
                List<Uri> several = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (several != null) uris.addAll(several);
            } else {
                return null;
            }
        } catch (RuntimeException e) {
            // Another app's extras can be anything
            return null;
        }
        List<Uri> files = new ArrayList<>();
        for (Uri uri : uris) {
            if (uri != null && files.size() < MOST_FILES && isForeign(uri, ownPackage)) files.add(uri);
        }
        CharSequence body = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        String text = body == null ? "" : body.toString().trim();
        String subject = intent.getStringExtra(Intent.EXTRA_SUBJECT);
        subject = subject == null ? "" : subject.trim();
        // A browser shares the page's title as the subject and only the address as the text
        if (!text.isEmpty() && !subject.isEmpty() && !text.contains(subject)) text = subject + "\n" + text;
        if (text.isEmpty() && files.isEmpty()) return null;
        return new ChatShare(text, files, intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID));
    }

    /**
     * Whether the file is another app's to share: a {@code file://} path or this app's own provider would let any
     * app attach this app's private files.
     */
    static boolean isForeign(@NonNull Uri uri, @NonNull String ownPackage) {
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) return false;
        String authority = uri.getAuthority();
        if (authority == null) return false;
        // content://USER@authority names the provider of a user
        String provider = authority.substring(authority.lastIndexOf('@') + 1);
        return !provider.equals(ownPackage) && !provider.startsWith(ownPackage + ".");
    }

    /** The composer's text with the shared text after what is there. */
    @NonNull
    static String into(@NonNull String draft, @NonNull String text) {
        String before = draft.replaceAll("\\s+$", "");
        if (text.isEmpty()) return draft;
        return before.isEmpty() ? text : before + "\n\n" + text;
    }
}
