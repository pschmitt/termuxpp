package com.termux.app.chat;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The files a prompt was sent with. The agent has them as paths before the text: the daemon's uploads, named by the
 * hash of the file and the name it came with. The same rule as in tmux-harness's web UI ({@code lib/attachment.ts}).
 */
final class ChatUploadPaths {
    private static final Pattern UPLOAD = Pattern.compile(
        "^(\\s*(?:\\[Image #\\d+\\]\\s*)*)([\"']?)/\\S*/tmux-harness/uploads/[0-9a-f]{24}_([\\w.-]+)\\2(?:\\s+|$)");
    private static final Pattern IMAGE = Pattern.compile("(?i).*\\.(png|jpe?g|webp|gif)");

    /** By their names, in their order. */
    @NonNull final List<String> names;
    /** The prompt without their paths. */
    @NonNull final String text;

    private ChatUploadPaths(@NonNull List<String> names, @NonNull String text) {
        this.names = names;
        this.text = text;
    }

    @NonNull
    static ChatUploadPaths of(@NonNull String prompt) {
        List<String> names = new ArrayList<>();
        String text = prompt;
        // Most prompts have none
        if (prompt.contains("/tmux-harness/uploads/")) {
            for (Matcher m = UPLOAD.matcher(text); m.find(); m = UPLOAD.matcher(text)) {
                names.add(m.group(3));
                text = m.group(1) + text.substring(m.end());
            }
        }
        return new ChatUploadPaths(names, text);
    }

    /** What the prompt says; of files alone their names. */
    @NonNull
    static String words(@NonNull String prompt) {
        ChatUploadPaths p = of(prompt);
        return p.text.trim().isEmpty() && !p.names.isEmpty() ? String.join(", ", p.names) : p.text;
    }

    static boolean isImage(@NonNull String name) {
        return IMAGE.matcher(name).matches();
    }
}
