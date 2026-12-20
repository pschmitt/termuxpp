package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The lines of one panel as its stream builds them: a {@code snapshot} replaces everything, an {@code update}
 * resizes the list and replaces the lines it names, a {@code status} sets running and the exit status. Lines keep
 * their ANSI escapes; {@link ChatAnsi} renders them where they are drawn.
 */
final class ChatPanelContent {
    /** What one message changed, for the list to redraw only that. */
    static final class Change {
        final boolean all;
        final int[] lines;
        final boolean status;

        Change(boolean all, @NonNull int[] lines, boolean status) {
            this.all = all;
            this.lines = lines;
            this.status = status;
        }
    }

    private static final Change NONE = new Change(false, new int[0], false);

    private final List<String> lines = new ArrayList<>();
    private boolean running = true;
    @Nullable private Integer exitStatus;
    private boolean snapshot;

    int size() {
        return lines.size();
    }

    @NonNull
    String line(int index) {
        return lines.get(index);
    }

    /** Lines up to the last one with text: the empty rows below the last output are not shown. */
    int visibleCount() {
        int n = lines.size();
        while (n > 0 && ChatAnsi.strip(lines.get(n - 1)).trim().isEmpty()) n--;
        return n;
    }

    boolean isRunning() {
        return running;
    }

    @Nullable
    Integer exitStatus() {
        return exitStatus;
    }

    /** True once the first {@code snapshot} arrived. */
    boolean hasSnapshot() {
        return snapshot;
    }

    /** Applies one message of the stream; null for one that is none of the three (or no JSON). */
    @Nullable
    Change apply(@NonNull String json) {
        JSONObject o;
        try {
            o = new JSONObject(json);
        } catch (Exception e) {
            return null;
        }
        String type = o.optString("type", "");
        switch (type) {
            case "snapshot": {
                lines.clear();
                JSONArray arr = o.optJSONArray("lines");
                if (arr != null) for (int i = 0; i < arr.length(); i++) lines.add(arr.optString(i, ""));
                snapshot = true;
                setStatus(o);
                return new Change(true, new int[0], true);
            }
            case "update": {
                int count = Math.max(0, o.optInt("count", lines.size()));
                while (lines.size() > count) lines.remove(lines.size() - 1);
                while (lines.size() < count) lines.add("");
                JSONArray changes = o.optJSONArray("changes");
                List<Integer> changed = new ArrayList<>();
                if (changes != null) {
                    for (int i = 0; i < changes.length(); i++) {
                        JSONArray pair = changes.optJSONArray(i);
                        if (pair == null) continue;
                        int idx = pair.optInt(0, -1);
                        if (idx < 0 || idx >= count) continue;
                        lines.set(idx, pair.optString(1, ""));
                        changed.add(idx);
                    }
                }
                int[] arr = new int[changed.size()];
                for (int i = 0; i < arr.length; i++) arr[i] = changed.get(i);
                return new Change(false, arr, false);
            }
            case "status":
                return setStatus(o) ? new Change(false, new int[0], true) : NONE;
            default:
                return null;
        }
    }

    private boolean setStatus(JSONObject o) {
        boolean r = o.optBoolean("running", running);
        Integer e = !o.has("exitStatus") || o.isNull("exitStatus") ? null : o.optInt("exitStatus", 0);
        boolean changed = r != running || (e == null ? exitStatus != null : !e.equals(exitStatus));
        running = r;
        exitStatus = e;
        return changed;
    }
}
