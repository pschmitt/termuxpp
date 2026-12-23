package com.termux.app;

import static org.junit.Assert.assertEquals;

import androidx.annotation.NonNull;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class ChatSizeKeeperTest {

    private final List<String> sent = new ArrayList<>();
    private final List<ChatSizeKeeper.Reply> replies = new ArrayList<>();
    private final List<Runnable> delayed = new ArrayList<>();
    private final ChatSizeKeeper keeper = new ChatSizeKeeper(new BackgroundSaver.Scheduler() {
        @Override
        public void postDelayed(@NonNull Runnable runnable, long delayMs) {
            delayed.add(runnable);
        }

        @Override
        public void cancel(@NonNull Runnable runnable) {
            delayed.remove(runnable);
        }
    }, (endpoint, ignore, reply) -> {
        sent.add((ignore ? "ignore " : "use ") + endpoint);
        replies.add(reply);
    });

    private void answer(int clients) {
        replies.remove(0).onDone(clients);
    }

    @Test
    public void ignoresTheSizeOnlyWhileTheChatIsShown() {
        keeper.onLiveEndpoints(Collections.singleton("a"));
        assertEquals(Collections.emptyList(), sent);
        keeper.onChatVisible(true);
        answer(1);
        keeper.onChatVisible(true);
        keeper.onLiveEndpoints(Collections.singleton("a"));
        keeper.onChatVisible(false);
        answer(1);
        keeper.onChatVisible(false);
        assertEquals(Arrays.asList("ignore a", "use a"), sent);
    }

    @Test
    public void asksAgainAfterAReconnect() {
        keeper.onChatVisible(true);
        keeper.onLiveEndpoints(Collections.singleton("a"));
        answer(1);
        keeper.onLiveEndpoints(Collections.emptyList());
        keeper.onLiveEndpoints(Collections.singleton("a"));
        assertEquals(Arrays.asList("ignore a", "ignore a"), sent);
    }

    @Test
    public void waitsForTheClientToAttachButNotForever() {
        keeper.onChatVisible(true);
        keeper.onLiveEndpoints(Collections.singleton("a"));
        for (int i = 1; i < ChatSizeKeeper.MAX_TRIES; i++) {
            answer(0);
            delayed.remove(0).run();
        }
        answer(0);
        assertEquals(ChatSizeKeeper.MAX_TRIES, sent.size());
        assertEquals(0, delayed.size());
    }

    @Test
    public void aRetryDoesNothingOnceTheTerminalIsShown() {
        keeper.onChatVisible(true);
        keeper.onLiveEndpoints(Collections.singleton("a"));
        answer(0);
        keeper.onChatVisible(false);
        answer(1);
        delayed.remove(0).run();
        assertEquals(Arrays.asList("ignore a", "use a"), sent);
    }

    @Test
    public void anOldDaemonIsNotAskedAgain() {
        keeper.onChatVisible(true);
        keeper.onLiveEndpoints(Collections.singleton("a"));
        answer(-1);
        assertEquals(0, delayed.size());
        assertEquals(Collections.singletonList("ignore a"), sent);
    }

    @Test
    public void aLateAnswerDoesNotLeaveTheTerminalWithoutItsSize() {
        keeper.onChatVisible(true);
        keeper.onLiveEndpoints(Collections.singleton("a"));
        ChatSizeKeeper.Reply late = replies.remove(0);
        keeper.onChatVisible(false);
        answer(1);
        late.onDone(1);
        assertEquals(Arrays.asList("ignore a", "use a", "use a"), sent);
    }

    @Test
    public void theSizeIsGivenBackWhenTheHostIsReachableAgain() {
        keeper.onChatVisible(true);
        keeper.onLiveEndpoints(Collections.singleton("a"));
        answer(1);
        keeper.onChatVisible(false);
        answer(-1);
        keeper.onLiveEndpoints(Collections.emptyList());
        keeper.onLiveEndpoints(Collections.singleton("a"));
        answer(1);
        keeper.onLiveEndpoints(Collections.emptyList());
        keeper.onLiveEndpoints(Collections.singleton("a"));
        assertEquals(Arrays.asList("ignore a", "use a", "use a"), sent);
    }
}
