package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.termux.app.chat.ChatModels;

import org.json.JSONArray;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class AgentNotificationContentTest {
    private static final String INJECTED = "<task-notification> <task-id>boqfeckz6</task-id> "
        + "<tool-use-id>toolu_01</tool-use-id> <output-file>/tmp/x</output-file></task-notification>";

    private static ChatModels.Session session(String state, String prompt, String snippet,
                                              ChatModels.ApprovalDialog dialog) {
        ChatModels.Session s = new ChatModels.Session("claude:%1", "claude", "main", "@1", 0, "netbird-home-lan",
            "%1", "/", state, prompt, "netbird. would be nice if we could", snippet, Collections.emptyList(),
            "fnuc", "unix:///tmp/tpp-chatd-fnuc.sock");
        s.dialog = dialog;
        return s;
    }

    private static ChatModels.ApprovalDialog ask(boolean multi, String... labels) {
        java.util.ArrayList<ChatModels.QuestionOption> options = new java.util.ArrayList<>();
        for (int i = 0; i < labels.length; i++)
            options.add(new ChatModels.QuestionOption("" + (i + 1), labels[i], "", false));
        ChatModels.DialogQuestion q = new ChatModels.DialogQuestion("Hosts", "Which hosts should it run on?", multi,
            options);
        return new ChatModels.ApprovalDialog("AskUserQuestion", "Which hosts should it run on?",
            Collections.emptyList(), Collections.singletonList(new ChatModels.ApprovalOption("1", labels[0], false)),
            multi, Collections.singletonList(q));
    }

    @Test
    public void injectedTranscriptXmlIsStripped() {
        assertNull(AgentNotificationContent.strip(INJECTED));
        assertNull(AgentNotificationContent.strip("<task-notification> <task-id>boqfeckz6</task-id> <tool-use-id>to"));
        assertEquals("Fix the build", AgentNotificationContent.strip(
            "<system-reminder>be brief</system-reminder> Fix  the\nbuild " + INJECTED));
        assertEquals("a < b and c", AgentNotificationContent.strip("a < b and c"));
    }

    @Test
    public void nothingHumanFallsBackToNoText() {
        AgentNotificationContent content = AgentNotificationContent.of(session("done", INJECTED, INJECTED, null),
            "done", INJECTED);
        assertNull(content.text);
    }

    @Test
    public void aQuestionShowsTheQuestionWithItsHeaderAndTheOptionsAsActions() throws Exception {
        AgentNotificationContent content = AgentNotificationContent.of(
            session("waiting", "AskUserQuestion: AskUserQuestion", INJECTED, ask(false, "All", "Only fnuc")),
            "waiting", null);
        assertEquals(AgentNotificationContent.Kind.QUESTION, content.kind);
        assertEquals("Hosts · Which hosts should it run on?", content.text);
        assertFalse(content.answerInChat);
        assertEquals(2, content.options.size());
        assertEquals("Only fnuc", content.options.get(1).label);
        assertEquals(AgentNotificationContent.ACTION_ANSWERS, content.options.get(1).action);
        JSONArray answers = new JSONArray(content.options.get(1).value);
        assertEquals(0, answers.getJSONObject(0).getInt("question"));
        assertEquals("2", answers.getJSONObject(0).getJSONArray("options").getString(0));
    }

    @Test
    public void aLongOrMultiSelectQuestionHasOneAnswerActionThatOpensTheChat() {
        AgentNotificationContent many = AgentNotificationContent.of(
            session("waiting", null, null, ask(false, "A", "B", "C", "D")), "waiting", null);
        assertTrue(many.answerInChat);
        assertTrue(many.options.isEmpty());
        AgentNotificationContent multi = AgentNotificationContent.of(
            session("waiting", null, null, ask(true, "A", "B")), "waiting", null);
        assertTrue(multi.answerInChat);
        AgentNotificationContent wordy = AgentNotificationContent.of(
            session("waiting", null, null, ask(false, "Apply it to every host in the fleet", "No")), "waiting", null);
        assertTrue(wordy.answerInChat);
    }

    @Test
    public void aQuestionFromADaemonWithoutADialogIsNotApprovedOrDenied() {
        AgentNotificationContent content = AgentNotificationContent.of(
            session("waiting", "AskUserQuestion: AskUserQuestion", null, null), "waiting", null);
        assertEquals(AgentNotificationContent.Kind.QUESTION, content.kind);
        assertNull(content.text);
        assertTrue(content.options.isEmpty());
        assertTrue(content.answerInChat);
    }

    @Test
    public void anApprovalShowsToolAndCommandOnceWithApproveAndDeny() {
        ChatModels.ApprovalDialog dialog = new ChatModels.ApprovalDialog("Bash", "Do you want to proceed?",
            Collections.singletonList("ls -la /tmp"), Arrays.asList(new ChatModels.ApprovalOption("1", "Allow", false),
            new ChatModels.ApprovalOption("2", "Deny", false)));
        AgentNotificationContent withDialog = AgentNotificationContent.of(
            session("waiting", "Bash: Bash", null, dialog), "waiting", null);
        assertEquals(AgentNotificationContent.Kind.APPROVAL, withDialog.kind);
        assertEquals("Bash: ls -la /tmp", withDialog.text);
        assertEquals("Approve", withDialog.options.get(0).label);
        assertEquals("Bash", AgentNotificationContent.of(session("waiting", "Bash: Bash", null, null), "waiting",
            null).text);
        assertEquals("Bash: ls", AgentNotificationContent.of(session("waiting", "Bash: ls", null, null), "waiting",
            null).text);
    }

    @Test
    public void theButtonsNameTheDialogTheyAnswer() throws Exception {
        ChatModels.ApprovalDialog approval = ChatModels.ApprovalDialog.fromJson(new org.json.JSONObject(
            "{\"id\":\"d1\",\"question\":\"Proceed?\",\"options\":[{\"key\":\"1\",\"label\":\"Yes\"}]}"));
        for (ChatModels.QuickOption option : AgentNotificationContent.of(
            session("waiting", null, null, approval), "waiting", null).options)
            assertEquals("d1", option.dialogId);
        ChatModels.ApprovalDialog plain = ask(false, "A", "B");
        ChatModels.ApprovalDialog question = new ChatModels.ApprovalDialog("d2", plain.title, plain.question,
            plain.detail, plain.options, false, plain.questions);
        AgentNotificationContent content = AgentNotificationContent.of(
            session("waiting", null, null, question), "waiting", null);
        assertEquals(2, content.options.size());
        assertEquals("d2", content.options.get(1).dialogId);
        // An older daemon names no dialog
        assertNull(AgentNotificationContent.of(session("waiting", null, null, plain), "waiting", null)
            .options.get(0).dialogId);
    }

    @Test
    public void theUsersOwnPromptIsNeverTheText() {
        // An error shows what went wrong
        assertEquals("API Error: 400 At most 4 image(s)", AgentNotificationContent.of(
            session("error", "add the netbox devices", "API Error: 400 At most 4 image(s)", null), "error",
            null).text);
        // Without one, no text: the notification says "Stopped on an error" instead of the prompt
        assertNull(AgentNotificationContent.of(
            session("error", "add the netbox devices", "You: add the netbox devices", null), "error", null).text);
        // A finished turn shows the agent's last words, not the prompt
        assertEquals("Added 3 devices.", AgentNotificationContent.of(
            session("done", "add the netbox devices", "Added 3 devices.", null), "done", null).text);
        assertNull(AgentNotificationContent.of(
            session("waiting", "add the netbox devices", "You: add the netbox devices", null), "waiting",
            null).text);
        assertEquals("Claude", AgentNotificationContent.agentLabel("claude"));
        assertEquals("OpenCode", AgentNotificationContent.agentLabel("opencode"));
    }

    @Test
    public void titlesAreEllipsizedAtAWord() {
        assertEquals("short", AgentNotificationContent.ellipsize("short", 20));
        assertEquals("netbird. would be nice…",
            AgentNotificationContent.ellipsize("netbird. would be nice if we could have it", 24));
    }
}
