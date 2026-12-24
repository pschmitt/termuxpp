package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.termux.R;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The card of a structured {@code AskUserQuestion}: all questions at once, one Answer. */
@RunWith(RobolectricTestRunner.class)
public class ChatStructuredQuestionTest {
    /** What the dialog frame of a daemon with structured questions looks like. */
    static ChatModels.ApprovalDialog twoQuestions() throws Exception {
        JSONObject dialog = new JSONObject("{\"title\":\"Apply\",\"question\":\"Apply the plan now?\","
            + "\"detail\":[\"Apply (Recommended): at once\"],"
            + "\"options\":[{\"key\":\"1\",\"label\":\"Apply (Recommended)\",\"selected\":true},"
            + "{\"key\":\"2\",\"label\":\"Wait for reboots\",\"selected\":false}],"
            + "\"questions\":["
            + "{\"header\":\"Apply\",\"question\":\"Apply the saved plan now?\",\"multiSelect\":false,\"options\":["
            + "{\"key\":\"1\",\"label\":\"Apply\",\"description\":\"Apply exactly the saved plan (26 destroys).\","
            + "\"recommended\":true},"
            + "{\"key\":\"2\",\"label\":\"Wait for reboots\",\"description\":\"Leave the checks until the "
            + "other servers have booted.\"}]},"
            + "{\"header\":\"Hosts\",\"question\":\"Which hosts may reboot?\",\"multiSelect\":true,\"options\":["
            + "{\"key\":\"1\",\"label\":\"rofl-10\",\"description\":\"The build host\"},"
            + "{\"key\":\"2\",\"label\":\"rofl-11\"},"
            + "{\"key\":\"3\",\"label\":\"rofl-13\",\"description\":\"Runs the checks\"}]}]}");
        return ChatModels.ApprovalDialog.fromJson(dialog);
    }

    private static Context context() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    private static final class Log implements ChatQuestionCard.Listener {
        final List<String> calls = new ArrayList<>();

        @Override public void onOption(@NonNull String key, @NonNull String summary) {
            calls.add("option:" + key);
        }

        @Override public void onOptions(@NonNull List<String> keys, @NonNull String summary) {
            calls.add("options:" + keys);
        }

        @Override public void onEscape() {
            calls.add("escape");
        }

        @Override public void onAnswers(@NonNull JSONArray answers, @NonNull String summary) {
            calls.add("answers:" + answers + "|" + summary);
        }

        @Override public void onOther(int question) {
            calls.add("other:" + question);
        }
    }

    private static ChatQuestionCard card(ChatQuestionModel model, Log log) {
        ChatQuestionCard card = new ChatQuestionCard(context(), 1f, 0xFFEFE6FA, 0xFF6750A4, 0xFFFFFFFF,
            0xFF1D1A22, 0xFF4A4453, log);
        card.bind(model);
        return card;
    }

    private static void collect(View v, List<View> out) {
        out.add(v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), out);
        }
    }

    private static List<View> all(View root) {
        List<View> out = new ArrayList<>();
        collect(root, out);
        return out;
    }

    private static Button button(View root, String text) {
        for (View v : all(root)) {
            if (v instanceof Button && ((Button) v).getText().toString().equals(text)) return (Button) v;
        }
        return null;
    }

    private static boolean hasText(View root, String text) {
        for (View v : all(root)) {
            if (v instanceof TextView && ((TextView) v).getText().toString().equals(text)) return true;
        }
        return false;
    }

    /** The clickable row that holds the {@code nth} text with this content (a label can repeat across questions). */
    private static View row(View root, String label, int nth) {
        int seen = 0;
        for (View v : all(root)) {
            if (v instanceof TextView && ((TextView) v).getText().toString().equals(label) && seen++ == nth) {
                View row = v;
                while (row.getParent() instanceof View && !row.isClickable()) row = (View) row.getParent();
                return row;
            }
        }
        return null;
    }

    private static View row(View root, String label) {
        return row(root, label, 0);
    }

    @Test
    public void theDialogCarriesTheStructuredQuestions() throws Exception {
        ChatModels.ApprovalDialog d = twoQuestions();
        assertEquals(2, d.questions.size());
        assertEquals("Hosts", d.questions.get(1).header);
        assertTrue(d.questions.get(1).multiSelect);
        assertTrue(d.questions.get(0).options.get(0).recommended);
        assertEquals("Apply", d.questions.get(0).options.get(0).label);
        assertEquals("The build host", d.questions.get(1).options.get(0).description);
        assertEquals("", d.questions.get(1).options.get(1).description);
        // A frame of an older daemon has none
        ChatModels.ApprovalDialog old = ChatModels.ApprovalDialog.fromJson(new JSONObject(
            "{\"question\":\"q?\",\"options\":[{\"key\":\"1\",\"label\":\"A\",\"selected\":true}]}"));
        assertNotNull(old);
        assertTrue(old.questions.isEmpty());
    }

    @Test
    public void allQuestionsRenderInOneCard() throws Exception {
        ChatQuestionModel m = ChatQuestionModel.from(twoQuestions());
        assertFalse(m.approval);
        assertEquals(2, m.questions.size());
        ChatQuestionCard c = card(m, new Log());
        // Both chips, both texts, the descriptions, the badge, one "Other…" per question, one Answer
        for (String t : new String[]{"Apply", "Hosts", "Apply the saved plan now?", "Which hosts may reboot?",
            "Apply exactly the saved plan (26 destroys).", "The build host", "Runs the checks", "Recommended",
            "Select all that apply"}) {
            assertTrue(t, hasText(c, t));
        }
        int others = 0;
        for (View v : all(c)) {
            if (v instanceof TextView && ((TextView) v).getText().toString().equals("Other…")) others++;
        }
        assertEquals(2, others);
        assertNotNull(button(c, "Answer"));
        assertNotNull(button(c, "Esc"));
    }

    @Test
    public void theRecommendedOptionIsPreselectedAndOthersAreNot() throws Exception {
        ChatQuestionModel m = ChatQuestionModel.from(twoQuestions());
        assertTrue(m.questions.get(0).selection.get(0));
        assertFalse(m.questions.get(0).selection.get(1));
        assertTrue(m.questions.get(1).selection.isEmpty());
    }

    @Test
    public void multiSelectTicksSeveralAndUnticks() throws Exception {
        ChatQuestionModel m = ChatQuestionModel.from(twoQuestions());
        Log log = new Log();
        ChatQuestionCard c = card(m, log);
        row(c, "rofl-10").performClick();
        row(c, "rofl-13").performClick();
        assertEquals(Arrays.asList(0, 2), bits(m.questions.get(1).selection));
        row(c, "rofl-10").performClick();
        assertEquals(Collections.singletonList(2), bits(m.questions.get(1).selection));
        // The single-select question keeps one
        row(c, "Wait for reboots").performClick();
        assertEquals(Collections.singletonList(1), bits(m.questions.get(0).selection));
    }

    private static List<Integer> bits(java.util.BitSet set) {
        List<Integer> out = new ArrayList<>();
        for (int i = set.nextSetBit(0); i >= 0; i = set.nextSetBit(i + 1)) out.add(i);
        return out;
    }

    @Test
    public void answerWaitsForEveryQuestion() throws Exception {
        ChatQuestionModel m = ChatQuestionModel.from(twoQuestions());
        Log log = new Log();
        ChatQuestionCard c = card(m, log);
        Button answer = button(c, "Answer");
        // The second question has no answer yet
        assertFalse(m.allAnswered());
        assertFalse(answer.isEnabled());
        answer.performClick();
        assertFalse(log.calls.contains("answers"));
        for (String call : log.calls) assertFalse(call, call.startsWith("answers:"));
        row(c, "rofl-11").performClick();
        assertTrue(m.allAnswered());
        assertTrue(answer.isEnabled());
        // Unticking the last option takes the answer away again
        row(c, "rofl-11").performClick();
        assertFalse(answer.isEnabled());
    }

    @Test
    public void payloadMixesOptionsMultiAndFreeText() throws Exception {
        ChatQuestionModel m = ChatQuestionModel.from(twoQuestions());
        Log log = new Log();
        ChatQuestionCard c = card(m, log);
        row(c, "rofl-13").performClick();
        row(c, "rofl-10").performClick();
        button(c, "Answer").performClick();
        String call = log.calls.get(log.calls.size() - 1);
        assertTrue(call, call.startsWith("answers:"));
        JSONArray answers = new JSONArray(call.substring("answers:".length(), call.indexOf('|')));
        assertEquals("[{\"question\":0,\"options\":[\"1\"]},{\"question\":1,\"options\":[\"1\",\"3\"]}]",
            answers.toString());
        assertEquals("Answered: Apply · rofl-10, rofl-13", call.substring(call.indexOf('|') + 1));

        // Free text for the first question replaces its option
        m.setOther(0, "/data/up/a.png\nuse the other plan");
        JSONArray mixed = m.answersPayload();
        assertEquals(0, mixed.getJSONObject(0).getInt("question"));
        assertEquals("/data/up/a.png\nuse the other plan", mixed.getJSONObject(0).getString("text"));
        assertFalse(mixed.getJSONObject(0).has("options"));
        assertEquals("[\"1\",\"3\"]", mixed.getJSONObject(1).getJSONArray("options").toString());
        assertEquals("Answered: /data/up/a.png use the other plan · rofl-10, rofl-13", m.answersSummary());
        // Ticking an option again drops the text
        m.choose(0, 1);
        assertNull(m.questions.get(0).other);
        assertEquals("[\"2\"]", m.answersPayload().getJSONObject(0).getJSONArray("options").toString());
    }

    @Test
    public void otherRowAimsTheComposerAtItsQuestion() throws Exception {
        ChatQuestionModel m = ChatQuestionModel.from(twoQuestions());
        Log log = new Log();
        ChatQuestionCard c = card(m, log);
        // Default: the first question without an answer
        assertEquals(1, m.composerTarget());
        row(c, "Other…", 0).performClick();
        assertEquals(Collections.singletonList("other:0"), log.calls);
        assertEquals(0, m.composerTarget());
        // Choosing an option of that question gives the aim back
        row(c, "Wait for reboots").performClick();
        assertEquals(-1, m.otherTarget);
        assertEquals("other:-1", log.calls.get(log.calls.size() - 1));
    }

    @Test
    public void composerTextSubmitsOnlyWhenItCompletesTheAnswers() throws Exception {
        // Question 0 is preselected, question 1 is open: the text for 1 completes the answers
        ChatQuestionModel m = ChatQuestionModel.from(twoQuestions());
        assertTrue(m.setOther(1, "my own hosts"));
        assertTrue(m.allAnswered());
        // A text for the already answered question 0 does not submit while another is open
        ChatQuestionModel n = ChatQuestionModel.from(twoQuestions());
        assertFalse(n.setOther(0, "something else"));
        assertFalse(n.allAnswered());
        // A card of one question always submits
        ChatModels.ApprovalDialog d = twoQuestions();
        ChatModels.ApprovalDialog single = new ChatModels.ApprovalDialog(d.title, d.question, d.detail, d.options,
            false, Collections.singletonList(d.questions.get(0)));
        assertTrue(ChatQuestionModel.from(single).setOther(0, "x"));
    }

    @Test
    public void theOtherRowShowsTheTypedAnswer() throws Exception {
        ChatQuestionModel m = ChatQuestionModel.from(twoQuestions());
        ChatQuestionCard c = card(m, new Log());
        m.setOther(1, "all of them");
        c.bind(m);
        assertTrue(hasText(c, "all of them"));
        assertTrue(button(c, "Answer").isEnabled());
    }

    @Test
    public void flatDialogsKeepTheOldCard() {
        // No structured questions: today's single-question card and its option:KEY answers
        ChatModels.ApprovalDialog d = ChatQuestionTest.tofuQuestion();
        ChatQuestionModel m = ChatQuestionModel.from(d);
        assertTrue(m.questions.isEmpty());
        Log log = new Log();
        ChatQuestionCard c = card(m, log);
        assertNull(row(c, "Other…"));
        button(c, "Answer").performClick();
        assertEquals(Collections.singletonList("option:1"), log.calls);
        // A flat dialog whose first option reads like "Yes" is still a question when it is structured
        ChatModels.ApprovalDialog yes = new ChatModels.ApprovalDialog("t", "Sure?", Collections.emptyList(),
            Arrays.asList(new ChatModels.ApprovalOption("1", "Yes", true),
                new ChatModels.ApprovalOption("2", "No", false)), false,
            Collections.singletonList(new ChatModels.DialogQuestion("t", "Sure?", false,
                Arrays.asList(new ChatModels.QuestionOption("1", "Yes", "", false),
                    new ChatModels.QuestionOption("2", "No", "", false)))));
        assertFalse(ChatQuestionModel.from(yes).approval);
        assertTrue(ChatOverlayController.composerAnswersQuestion(yes, null));
    }

    @Test
    public void anUnreadApprovalHasTheSameButtons() {
        List<String> sent = new ArrayList<>();
        ChatQuestionCard card = new ChatQuestionCard(context(), 1f, 0xFF141118, 0xFFD8B4FE, 0xFF141118, 0xFFE8E0EE,
            0xFFCBC3D3, new Log());
        card.bindUnread("Claude needs your permission to use Bash", sent::add);
        assertTrue(hasText(card, "Claude needs your permission to use Bash"));
        for (View v : all(card)) if (v instanceof Button) v.performClick();
        assertEquals(Arrays.asList("deny", "approve", "escape"), sent);
    }

    @Test
    public void whatTheAgentWarnsAboutIsOnTheCard() throws Exception {
        JSONObject json = new JSONObject("{\"title\":\"Bash command · from the fork agent\","
            + "\"question\":\"Do you want to proceed?\",\"detail\":[\"rm -r build\"],\"options\":["
            + "{\"key\":\"1\",\"label\":\"Yes\"},{\"key\":\"3\",\"label\":\"No\"}]}");
        ChatModels.ApprovalDialog plain = ChatModels.ApprovalDialog.fromJson(json);
        ChatModels.ApprovalDialog warned =
            ChatModels.ApprovalDialog.fromJson(json.put("warning", "Not sure it read this command"));
        assertFalse("The card is drawn again when the warning comes",
            plain.signature().equals(warned.signature()));
        ChatQuestionModel model = ChatQuestionModel.from(warned);
        assertEquals("Not sure it read this command", model.warning);
        assertEquals("Claude needs your approval: Bash command · from the fork agent. "
            + "Warning: Not sure it read this command", ChatFeel.dialogSpoken("Claude", warned));
    }
}
