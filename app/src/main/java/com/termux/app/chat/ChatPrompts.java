package com.termux.app.chat;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The prompts an empty conversation offers: the user's saved ones first, then a few that fit any project. */
final class ChatPrompts {
    static final int MOST = 20;
    static final List<String> SUGGESTED = Collections.unmodifiableList(Arrays.asList(
        "What is this project? Give me a short overview.",
        "Review the uncommitted changes.",
        "What was done here last? Look at the git log.",
        "Run the tests and fix what fails."));
    private static final String FILE = "chat_prompts";
    private static final String SAVED = "saved";
    private static final String HIDDEN = "hidden";

    private ChatPrompts() { }

    private static SharedPreferences prefs(@NonNull Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** The saved prompts, the newest first. */
    @NonNull
    static List<String> saved(@NonNull Context context) {
        return read(context, SAVED);
    }

    /** What to offer: the saved prompts and the suggestions the user has not removed. */
    @NonNull
    static List<String> offered(@NonNull Context context) {
        List<String> all = new ArrayList<>(saved(context));
        List<String> hidden = read(context, HIDDEN);
        for (String s : SUGGESTED) if (!hidden.contains(s) && !all.contains(s)) all.add(s);
        return all;
    }

    /** Saves {@code prompt}; one that is there already goes to the front. False for a blank one. */
    static boolean save(@NonNull Context context, @NonNull String prompt) {
        String text = prompt.trim();
        if (text.isEmpty()) return false;
        List<String> all = saved(context);
        all.remove(text);
        all.add(0, text);
        while (all.size() > MOST) all.remove(all.size() - 1);
        write(context, SAVED, all);
        return true;
    }

    /** Takes a prompt away, a suggestion too. */
    static void remove(@NonNull Context context, @NonNull String prompt) {
        List<String> all = saved(context);
        if (all.remove(prompt)) write(context, SAVED, all);
        if (!SUGGESTED.contains(prompt)) return;
        List<String> hidden = read(context, HIDDEN);
        if (hidden.contains(prompt)) return;
        hidden.add(prompt);
        write(context, HIDDEN, hidden);
    }

    @NonNull
    private static List<String> read(@NonNull Context context, @NonNull String key) {
        List<String> list = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(prefs(context).getString(key, "[]"));
            for (int i = 0; i < array.length(); i++) list.add(array.getString(i));
        } catch (JSONException e) {
            list.clear();
        }
        return list;
    }

    private static void write(@NonNull Context context, @NonNull String key, @NonNull List<String> list) {
        prefs(context).edit().putString(key, new JSONArray(list).toString()).apply();
    }
}
