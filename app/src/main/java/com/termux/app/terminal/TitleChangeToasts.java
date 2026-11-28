package com.termux.app.terminal;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Which title changes of background sessions deserve a toast. Programs like Codex animate a spinner in the terminal
 * title several times a second: each frame is a title change, and a toast for each made the screen flash. A change
 * counts only when the title's words differ: its letters and digits, whatever symbols, punctuation or emoji
 * surround them, so any spinner, not just the glyphs of today's programs, is the same title. A session gets at most
 * one toast per {@link #COOLDOWN_MS}, which also bounds titles that change in their words all the time.
 */
public final class TitleChangeToasts {

    /** The least time between two title toasts of one session. */
    static final long COOLDOWN_MS = 10_000;

    private static final Pattern SPACES = Pattern.compile("\\s+");

    private static final class State {
        String title;
        long lastToast = Long.MIN_VALUE / 2;
    }

    private final Map<String, State> sessions = new HashMap<>();

    /** Whether the new {@code title} of session {@code handle} is worth a toast at {@code now} (milliseconds). */
    public boolean shouldToast(@NonNull String handle, @Nullable String title, long now) {
        String meaning = normalize(title);
        State state = sessions.get(handle);
        if (state == null) {
            state = new State();
            sessions.put(handle, state);
        }
        if (meaning.equals(state.title)) return false;
        state.title = meaning;
        if (meaning.isEmpty() || now - state.lastToast < COOLDOWN_MS) return false;
        state.lastToast = now;
        return true;
    }

    /** Record the title of the session on screen, which gets no toast: switching away then compares with it. */
    public void remember(@NonNull String handle, @Nullable String title) {
        State state = sessions.get(handle);
        if (state == null) {
            state = new State();
            sessions.put(handle, state);
        }
        state.title = normalize(title);
    }

    /** Forget a session that has ended. */
    public void forget(@NonNull String handle) {
        sessions.remove(handle);
    }

    /**
     * The words of a title: its letters and digits, every other character (spinner glyphs of any kind, symbols,
     * punctuation, emoji) a space, and single spaces. Two titles with the same words are the same title.
     */
    @VisibleForTesting
    @NonNull
    static String normalize(@Nullable String title) {
        if (title == null) return "";
        StringBuilder words = new StringBuilder(title.length());
        title.codePoints().forEach(c -> words.appendCodePoint(Character.isLetterOrDigit(c) ? c : ' '));
        return SPACES.matcher(words).replaceAll(" ").trim();
    }
}
