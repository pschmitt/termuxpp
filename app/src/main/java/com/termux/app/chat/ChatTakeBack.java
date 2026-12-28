package com.termux.app.chat;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Taking prompts out of the agent's queue to edit them: which ones can be taken (the {@code takeBack} of the state
 * frame), the request, and what of it goes into the composer.
 */
final class ChatTakeBack {
    /** Only all of them together (Claude, agy); otherwise one by one (Codex, OpenCode). */
    final boolean all;
    /** One by one: their ids in the order of the queue, null for one that cannot be taken. */
    @NonNull private final List<String> ids;

    private ChatTakeBack(boolean all, @NonNull List<String> ids) {
        this.all = all;
        this.ids = ids;
    }

    /** Null when nothing can be taken back, as with a daemon that does not know of it. */
    @Nullable
    static ChatTakeBack fromJson(@Nullable JSONObject o) {
        if (o == null) return null;
        String scope = o.optString("scope");
        if ("all".equals(scope)) return new ChatTakeBack(true, Collections.emptyList());
        JSONArray array = o.optJSONArray("ids");
        if (!"each".equals(scope) || array == null) return null;
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) ids.add(array.isNull(i) ? null : array.optString(i));
        return new ChatTakeBack(false, ids);
    }

    @Nullable
    String idAt(int place) {
        return place < ids.size() ? ids.get(place) : null;
    }

    /** A prompt that waits, as the conversation shows it. */
    static final class Waiting {
        /** Its bubble. */
        @NonNull final String bubbleId;
        /** Sent from this phone: as it was written. Otherwise what the daemon says, which may be cut. */
        @NonNull final String text;
        final boolean ours;
        final int images;
        /** What it was sent with, as far as the app still has it. */
        @NonNull final List<ChatPromptFile> files;

        Waiting(@NonNull String bubbleId, @NonNull String text, boolean ours, int images,
                @NonNull List<ChatPromptFile> files) {
            this.bubbleId = bubbleId;
            this.text = text;
            this.ours = ours;
            this.images = images;
            this.files = files;
        }

        private boolean is(@NonNull String prompt, boolean exactly) {
            return ours ? ChatSendTracking.isQueued(text, prompt, exactly)
                : ChatSendTracking.isQueued(prompt, text, exactly);
        }
    }

    /** What the agent gave back, for the composer. */
    static final class Given {
        @NonNull final String text;
        @NonNull final List<ChatPromptFile> files;
        /** Images that did not come along: pasted in the terminal, or sent by another device or an earlier app. */
        final int lostImages;

        private Given(@NonNull String text, @NonNull List<ChatPromptFile> files, int lostImages) {
            this.text = text;
            this.files = files;
            this.lostImages = lostImages;
        }
    }

    private static final java.util.regex.Pattern CHIP = java.util.regex.Pattern.compile("\\[Image #\\d+\\]");

    /** Those sent from here as they were written, with their files; of the others the words. */
    @NonNull
    static Given given(@NonNull List<String> prompts, @NonNull List<Waiting> waiting) {
        List<Waiting> left = new ArrayList<>(waiting);
        Waiting[] found = new Waiting[prompts.size()];
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < found.length; i++) {
                for (int k = 0; found[i] == null && k < left.size(); k++) {
                    if (left.get(k).is(prompts.get(i), pass == 0)) found[i] = left.remove(k);
                }
            }
        }
        List<String> texts = new ArrayList<>();
        List<ChatPromptFile> files = new ArrayList<>();
        int lost = 0;
        for (int i = 0; i < found.length; i++) {
            Waiting w = found[i];
            String text;
            if (w != null && w.ours) {
                text = w.text;
                files.addAll(w.files);
                if (w.files.isEmpty()) lost += w.images;
            } else {
                java.util.regex.Matcher chips = CHIP.matcher(prompts.get(i));
                while (chips.find()) lost++;
                text = chips.replaceAll("");
            }
            if (!text.trim().isEmpty()) texts.add(text.trim());
        }
        return new Given(String.join("\n\n", texts), files, lost);
    }

    /** {@code text} below what is written already. */
    @NonNull
    static String below(@NonNull String draft, @NonNull String text) {
        if (draft.trim().isEmpty()) return text;
        return text.isEmpty() ? draft : draft.replaceFirst("\\s+$", "") + "\n\n" + text;
    }

    /** Why the daemon did not give them back. */
    static final class Refusal extends Exception {
        /** The answer was lost: they may be out of the queue already. */
        final boolean noAnswer;
        /** Nothing went out at all. */
        final boolean neverLeft;

        Refusal(@NonNull String message, boolean noAnswer, boolean neverLeft) {
            super(message);
            this.noAnswer = noAnswer;
            this.neverLeft = neverLeft;
        }

        /** An answer with an error status, from the daemon or from a gateway or proxy before it. */
        @NonNull
        static Refusal of(int status, @NonNull String body) {
            String code = "";
            String message = "";
            try {
                JSONObject o = new JSONObject(body);
                code = o.optString("code", "");
                message = o.optString("message", "");
            } catch (JSONException ignored) {
                // Plain text, or a proxy's page
            }
            switch (code) {
                case "nothing_queued":
                    return new Refusal("the agent has already taken it up", false, false);
                case "foreign_draft":
                    return new Refusal("the terminal's composer holds other text", false, false);
                case "modal_open":
                    return new Refusal("a question or menu is open in the terminal", false, false);
                case "outcome_unknown":
                    return new Refusal("the agent did not say whether it gave the prompt back. "
                        + "Look into its terminal, it may stand there", false, false);
                case "host_unreachable":
                case "not_known_yet":
                    return new Refusal(ChatSendTracking.reasonOf(ChatSendTracking.NO_CONNECTION), true, true);
                case "daemon_unreachable":
                    return new Refusal(ChatSendTracking.NO_ANSWER, true, false);
                default:
                    break;
            }
            if (code.isEmpty() && status >= 502 && status <= 504) {
                return new Refusal(ChatSendTracking.NO_ANSWER, true, false);
            }
            // It may have got another id, which the next try has
            if (status == 404) return new Refusal("the host does not know this conversation", true, true);
            return new Refusal(!message.isEmpty() ? message : "HTTP " + status, false, false);
        }

        @NonNull
        static Refusal of(@NonNull Exception e) {
            String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            return new Refusal(ChatSendTracking.reasonOf(message), true, ChatSendTracking.neverLeft(message));
        }
    }

    interface Done {
        void onGiven(@NonNull List<String> prompts);

        void onRefused(@NonNull String reason);
    }

    /** Longer than any break the phone's connection has on the way; the daemon keeps the answer in memory. */
    static final long GIVE_UP_AFTER_MS = 10 * 60_000L;

    /**
     * Asks for them. Once they may be out of the queue the answer is the only place where they are: when it is lost,
     * the same request goes out again, by the same operation id, and the daemon gives the same answer. On the main
     * thread. {@code client}: how the host is reached at that moment.
     */
    static void request(@NonNull Supplier<ChatClient> client, @NonNull Supplier<String> sessionId,
                        @Nullable String queueId, @NonNull Done done) {
        String operationId = UUID.randomUUID().toString();
        new Object() {
            final Handler main = new Handler(Looper.getMainLooper());
            final long since = SystemClock.uptimeMillis();
            boolean mayBeOut;
            int tries;

            void ask() {
                client.get().takeQueued(sessionId.get(), queueId, operationId, (prompts, refusal) -> {
                    if (prompts != null) {
                        done.onGiven(prompts);
                        return;
                    }
                    Refusal why = Objects.requireNonNull(refusal);
                    if (why.noAnswer && !why.neverLeft) mayBeOut = true;
                    if (!why.noAnswer || !mayBeOut) {
                        done.onRefused(why.getMessage());
                    } else if (SystemClock.uptimeMillis() - since > GIVE_UP_AFTER_MS) {
                        done.onRefused("the host did not answer any more. The prompt may be out of the queue");
                    } else {
                        main.postDelayed(this::ask, tries++ == 0 ? 500 : ChatSendTracking.waitDelayMs(tries - 2));
                    }
                });
            }
        }.ask();
    }
}
