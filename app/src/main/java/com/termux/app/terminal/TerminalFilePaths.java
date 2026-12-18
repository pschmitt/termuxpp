package com.termux.app.terminal;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds a file path in the text of the terminal, for a tap on it, like {@code TermuxUrlUtils} finds a URL.
 * <p>
 * A path is an absolute path ({@code /var/log/syslog}), a path in the home directory
 * ({@code ~/.config/app/config.yaml}) or a relative path ({@code src/main.rs}, {@code ./run.sh},
 * {@code ../x/y.txt}), optionally followed by {@code :LINE}, {@code :LINE:COL}, {@code :LINE-LINE} or
 * {@code #LLINE-LLINE}. Absolute paths and paths in the home directory need a file extension or at least
 * two components (so that {@code /etc/hosts} is a path and an agent's {@code /clear} command is not),
 * relative paths need a slash and an extension (so that {@code and/or}, {@code 1/2} and
 * {@code 10.0.0.1/24} are not paths). URLs are never paths.
 */
public final class TerminalFilePaths {
    private TerminalFilePaths() { }

    private static final String NAME = "[A-Za-z0-9._@+~=,-]+";
    private static final Pattern PATH = Pattern.compile(
        "(?:file://)?((?:~/|/|\\./|\\.\\./)?" + NAME + "(?:/" + NAME + ")*)"
            + "(?::\\d+(?::\\d+|-\\d+)?|#L\\d+(?:-L?\\d+)?)?");
    private static final Pattern EXTENSION = Pattern.compile("(?:[^/]*[A-Za-z0-9_-])?\\.[A-Za-z0-9]{1,8}");
    /** What a tool or a box wraps around a path or follows it with in prose. */
    private static final String LEADING = "\"'`([{<│┃║|";
    private static final String TRAILING = "\"'`)]}>,;:.!?│┃║|";

    /**
     * Find the path that has the character at {@code offset} of a text of terminal rows.
     *
     * @return The path with its line suffix (without a {@code file://}), or null if the character is not
     * part of one.
     */
    @Nullable
    public static String findPathAtOffset(@NonNull String text, int offset) {
        if (offset < 0 || offset >= text.length() || Character.isWhitespace(text.charAt(offset))) return null;
        int start = offset;
        while (start > 0 && !Character.isWhitespace(text.charAt(start - 1))) start--;
        int end = offset + 1;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end))) end++;
        // Without the quotes, brackets and borders around the path.
        while (start < offset && LEADING.indexOf(text.charAt(start)) >= 0) start++;
        while (end > offset + 1 && TRAILING.indexOf(text.charAt(end - 1)) >= 0) end--;
        if (offset < start || offset >= end) return null;
        String token = text.substring(start, end);
        if (!isPath(token)) return null;
        return token.startsWith("file:///") ? token.substring("file://".length()) : token;
    }

    /** Whether the whole text is a path, see {@link TerminalFilePaths}. */
    public static boolean isPath(@NonNull String token) {
        if (token.contains("://") && !token.startsWith("file:///")) return false;
        Matcher m = PATH.matcher(token);
        if (!m.matches()) return false;
        String path = m.group(1);
        boolean rooted = path.startsWith("/") || path.startsWith("~/");
        String last = path.substring(path.lastIndexOf('/') + 1);
        boolean extension = EXTENSION.matcher(last).matches();
        if (rooted) {
            int components = path.startsWith("~/") ? path.substring(2).split("/").length : path.split("/").length - 1;
            return extension || components >= 2;
        }
        return path.indexOf('/') > 0 && extension;
    }
}
