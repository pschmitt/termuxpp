package com.termux.app.chat;

import android.text.Spannable;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finding text in the open conversation: which messages have it, and where it is in a drawn one. */
final class ChatSearch {
    private ChatSearch() { }

    /** What {@code query} looks for, whatever the case; null for a blank one. */
    @Nullable
    static Pattern pattern(@Nullable String query) {
        String q = query == null ? "" : query.trim();
        return q.isEmpty() ? null
            : Pattern.compile(Pattern.quote(q), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    /** The ids of the messages with a match, oldest first: yours and the agent's, not what its tools printed. */
    @NonNull
    static List<String> matches(@NonNull List<ChatModels.Item> items, @Nullable Pattern pattern) {
        List<String> ids = new ArrayList<>();
        if (pattern == null) return ids;
        for (ChatModels.Item item : items) {
            if (item.kind != ChatModels.Kind.USER && item.kind != ChatModels.Kind.ASSISTANT
                && item.kind != ChatModels.Kind.SHELL) continue;
            if (pattern.matcher(item.text).find()) ids.add(item.id);
        }
        return ids;
    }

    /** Marks the matches in a text that is about to be shown. */
    static void mark(@NonNull TextView view, @Nullable Pattern pattern, int color) {
        if (pattern == null || !(view.getText() instanceof Spannable)) return;
        Spannable text = (Spannable) view.getText();
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            text.setSpan(new BackgroundColorSpan(color), m.start(), m.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    /** How far below the top of {@code row} its first match is drawn; 0 when none is found (after layout). */
    static int offsetIn(@NonNull View row, @Nullable Pattern pattern) {
        int y = pattern == null ? -1 : find(row, pattern);
        return Math.max(0, y);
    }

    private static int find(@NonNull View view, @NonNull Pattern pattern) {
        if (view.getVisibility() != View.VISIBLE) return -1;
        if (view instanceof TextView) {
            TextView tv = (TextView) view;
            Matcher m = pattern.matcher(tv.getText());
            if (!m.find() || tv.getLayout() == null) return -1;
            return tv.getTotalPaddingTop() + tv.getLayout().getLineTop(tv.getLayout().getLineForOffset(m.start()));
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                int y = find(group.getChildAt(i), pattern);
                if (y >= 0) return y + group.getChildAt(i).getTop();
            }
        }
        return -1;
    }
}
