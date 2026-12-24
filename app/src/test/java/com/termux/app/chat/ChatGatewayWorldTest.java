package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/** The hosts of a gateway, from what it tells of them. */
@RunWith(RobolectricTestRunner.class)
public class ChatGatewayWorldTest {
    static final String FULL = "{'type':'news','at':'e.5','hosts':["
        + "{'host':'','full':true,'label':'desk','link':'live','usage':[{'agentId':'claude','weeklyPercent':40}],"
        + "'sessions':[{'paneId':'%1','set':{'id':'claude:a','agent':'claude','windowId':'@1','state':'working','title':'One'}},"
        + "{'paneId':'%2','set':{'id':'codex:b','agent':'codex','windowId':'@2','state':'done'}}]},"
        + "{'host':'far','full':true,'label':'far','link':'live',"
        + "'sessions':[{'paneId':'%1','set':{'id':'claude:c','agent':'claude','windowId':'@1','state':'done'}}]},"
        + "{'host':'asleep','full':true,'label':'asleep','link':'lost','problem':'No route'}]}";

    private final ChatGatewayWorld world = new ChatGatewayWorld();

    private ChatGatewayWorld.Changes news(String hosts) throws Exception {
        return world.apply(new JSONObject("{'type':'news','at':'e.6','hosts':[" + hosts + "]}"));
    }

    private List<ChatModels.Session> sessions(String host) {
        return world.get(host).list.sessions("gateway://" + host);
    }

    @Test
    public void tellsOfEachHostAndThenOnlyWhatChanged() throws Exception {
        ChatGatewayWorld.Changes changes = world.apply(new JSONObject(FULL));
        assertTrue(changes.hosts && changes.sessions);
        assertEquals(Collections.singleton(""), changes.usage.keySet());
        assertEquals(2, world.live().size());
        assertEquals("No route", world.get("asleep").problem);
        assertEquals("desk", sessions("").get(0).host);
        assertEquals("gateway://", sessions("").get(0).endpointUrl);
        assertTrue(world.get("").list.hasSummaries());

        changes = news("{'host':'','sessions':[{'paneId':'%1','set':{'state':'waiting'},'unset':['title']}],'gone':['%2']}");
        assertTrue(changes.sessions);
        assertFalse(changes.hosts);
        assertEquals(1, sessions("").size());
        assertEquals("waiting", sessions("").get(0).state);
        assertNull(sessions("").get(0).title);
        assertEquals("the other host stays", "done", sessions("far").get(0).state);
        assertEquals("e.6", world.since());
    }

    @Test
    public void aPaneGoesOnWithAnotherConversationOrStartsAnew() throws Exception {
        world.apply(new JSONObject(FULL));
        ChatGatewayWorld.Changes changes = news("{'host':'','sessions':[{'paneId':'%1','set':{'id':'claude:z'}}]}");
        HostSessionList.Replacement r = changes.replaced.get("").get(0);
        assertEquals("claude:a claude:z %1", r.oldId + " " + r.newId + " " + r.paneId);
        assertEquals("One", world.get("").list.sessions("").stream()
            .filter(s -> s.id.equals("claude:z")).findFirst().get().title);

        changes = news("{'host':'','sessions':[{'paneId':'%1','new':true,'set':{'id':'agy:n','agent':'agy','windowId':'@9'}}]}");
        assertTrue(changes.replaced.isEmpty());
        assertEquals(2, sessions("").size());
        assertTrue(sessions("").stream().anyMatch(s -> s.id.equals("agy:n") && s.title == null));
    }

    @Test
    public void aLostHostIsNotOfferedAndComesBackAsItWas() throws Exception {
        world.apply(new JSONObject(FULL));
        assertTrue(news("{'host':'far','label':'far','link':'lost','problem':'Gone'}").hosts);
        assertEquals(1, world.live().size());
        assertTrue(news("{'host':'far','label':'far','link':'live'}").hosts);
        assertNull(world.get("far").problem);
        assertEquals("done", sessions("far").get(0).state);
    }

    @Test
    public void aHostThatSshReachesIsLeftOut() throws Exception {
        world.apply(new JSONObject(FULL));
        assertTrue(world.skip(new HashSet<>(Collections.singletonList("DESK.example.org"))));
        assertFalse("no news", world.skip(new HashSet<>(Collections.singletonList("desk"))));
        assertEquals(Collections.singleton(""), world.skipped());
        assertEquals(1, world.live().size());
        assertEquals("nothing is missing", "e.5", world.since());
        // What was on its way
        assertFalse(news("{'host':'','sessions':[{'paneId':'%1','set':{'state':'waiting'}}]}").sessions);

        assertTrue(world.skip(Collections.emptySet()));
        assertEquals("all of it has to come again", "", world.since());
        news("{'host':'','sessions':[{'paneId':'%1','set':{'state':'waiting'}}]}");
        assertEquals("a change of what is not here", 1, world.live().size());
        world.apply(new JSONObject(FULL));
        assertEquals(2, world.live().size());

        world.skip(new HashSet<>(Arrays.asList("desk", "far", "asleep")));
        assertTrue(world.allSkipped());
    }

    @Test
    public void onlyASafeAddressIsPairedWith() {
        assertEquals("https://agents.example.org", ChatGateway.checkedUrl("https://agents.example.org/x?y"));
        assertEquals("https://agents.example.org:8443", ChatGateway.checkedUrl("https://agents.example.org:8443"));
        assertEquals("http://127.0.0.1:7503", ChatGateway.checkedUrl("http://127.0.0.1:7503/"));
        for (String bad : new String[] {null, "", "agents.example.org", "http://agents.example.org",
                "https://me@agents.example.org", "javascript:alert(1)", "https://", "file:///etc/hosts"}) {
            assertNull(bad, ChatGateway.checkedUrl(bad));
        }
    }
}
