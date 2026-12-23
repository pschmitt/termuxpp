package com.termux.app.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Puts the items of one conversation stream together again: with {@code deltas=1} the daemon sends an item whole
 * once and then only what was added ({@code item.append}) or changed ({@code item.patch}). A delta applies to the
 * last version that came over the same connection, so each connection has its own instance.
 */
final class ChatDeltas {
    /** Old items hardly ever change again; one that does and is gone from here is fetched. */
    private static final int KEPT = 400;

    private final Map<String, JSONObject> items = new LinkedHashMap<String, JSONObject>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, JSONObject> eldest) {
            return size() > KEPT;
        }
    };

    /** The whole item after {@code frame}; null when the version it builds on is not here. */
    @Nullable
    JSONObject apply(@NonNull JSONObject frame) throws JSONException {
        switch (frame.optString("type", "")) {
            case "item": {
                JSONObject item = frame.optJSONObject("item");
                if (item != null) items.put(item.optString("id", ""), item);
                return item;
            }
            case "item.append": {
                JSONObject item = items.get(frame.optString("id", ""));
                if (item == null) return null;
                String field = frame.getString("field");
                String text = item.optString(field, "");
                if (frame.has("from")
                    && frame.getInt("from") != text.getBytes(StandardCharsets.UTF_8).length) return null;
                item.put(field, text + frame.getString("delta"));
                return item;
            }
            case "item.patch": {
                JSONObject item = items.get(frame.optString("id", ""));
                if (item == null) return null;
                patch(item, frame.getJSONObject("patch"));
                return item;
            }
            default:
                return null;
        }
    }

    /** Sets the keys of {@code patch} in {@code target}; a {@code null} removes the key. */
    static void patch(@NonNull JSONObject target, @NonNull JSONObject patch) throws JSONException {
        for (Iterator<String> it = patch.keys(); it.hasNext(); ) {
            String key = it.next();
            if (patch.isNull(key)) target.remove(key);
            else target.put(key, patch.get(key));
        }
    }
}
