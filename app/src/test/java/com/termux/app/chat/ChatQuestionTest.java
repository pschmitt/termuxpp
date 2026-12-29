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
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.termux.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class ChatQuestionTest {
    static ChatModels.ApprovalDialog tofuQuestion() {
        return new ChatModels.ApprovalDialog("tofu apply",
            "The saved plan deletes 26 healthchecks.io checks and nothing else. Apply it now?",
            Arrays.asList("Apply (Recommended): Apply exactly the saved plan (26 destroys) on rofl-13.",
                "Wait for reboots: Leave the checks until the other servers have booted."),
            Arrays.asList(new ChatModels.ApprovalOption("1", "Apply (Recommended)", true),
                new ChatModels.ApprovalOption("2", "Wait for reboots", false)));
    }

    static ChatModels.ApprovalDialog bashApproval() {
        return new ChatModels.ApprovalDialog("Bash command", "Do you want to proceed?",
            Collections.singletonList("tofu -chdir=infra/healthchecks apply plan.tfplan"),
            Arrays.asList(new ChatModels.ApprovalOption("1", "Yes", true),
                new ChatModels.ApprovalOption("2",
                    "Yes, and don't ask again for tofu commands in /home/me/infra", false),
                new ChatModels.ApprovalOption("3", "No, and tell Claude what to do differently", false)));
    }

    private static Context context() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    /** What the card told its listener. */
    private static final class Log implements ChatQuestionCard.Listener {
        final List<String> calls = new ArrayList<>();

        @Override public void onOption(@NonNull String key, @NonNull String summary) {
            calls.add("option:" + key + "|" + summary);
        }

        @Override public void onOptions(@NonNull List<String> keys, @NonNull String summary) {
            calls.add("options:" + keys + "|" + summary);
        }

        @Override public void onEscape() {
            calls.add("escape");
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
            if (v instanceof Button && ((Button) v).getText().toString().replace("\uFFFC ", "").equals(text)) {
                return (Button) v;
            }
        }
        return null;
    }

    private static boolean hasText(View root, String text) {
        for (View v : all(root)) {
            if (v instanceof TextView && ((TextView) v).getText().toString().equals(text)) return true;
        }
        return false;
    }

    private static View rowOf(View root, String label) {
        for (View v : all(root)) {
            if (v instanceof TextView && ((TextView) v).getText().toString().equals(label)) {
                View row = v;
                while (row.getParent() instanceof View && !row.isClickable()) row = (View) row.getParent();
                return row;
            }
        }
        return null;
    }

    @Test
    public void questionIsReadFromTheFlatDialog() {
        ChatQuestionModel m = ChatQuestionModel.from(tofuQuestion());
        assertFalse(m.approval);
        assertEquals("tofu apply", m.chip);
        assertEquals("Apply", m.options.get(0).label);
        assertTrue(m.options.get(0).recommended);
        assertEquals("Apply exactly the saved plan (26 destroys) on rofl-13.", m.options.get(0).description);
        assertEquals("Wait for reboots", m.options.get(1).label);
        assertEquals("Leave the checks until the other servers have booted.", m.options.get(1).description);
        assertEquals("1", m.options.get(0).key);
    }

    @Test
    public void recommendedOptionIsPreselected() {
        // The daemon's cursor is on option 1, but the second one is the recommended
        ChatModels.ApprovalDialog d = new ChatModels.ApprovalDialog("h", "q?", Collections.emptyList(),
            Arrays.asList(new ChatModels.ApprovalOption("1", "A", true),
                new ChatModels.ApprovalOption("2", "B (Recommended)", false)));
        ChatQuestionModel m = ChatQuestionModel.from(d);
        assertEquals(Collections.singletonList("2"), m.selectedKeys());
        // Without a recommendation the cursor's option is chosen
        ChatModels.ApprovalDialog plain = new ChatModels.ApprovalDialog("h", "q?", Collections.emptyList(),
            Arrays.asList(new ChatModels.ApprovalOption("1", "A", false),
                new ChatModels.ApprovalOption("2", "B", true)));
        assertEquals(Collections.singletonList("2"), ChatQuestionModel.from(plain).selectedKeys());
    }

    @Test
    public void cardShowsTheQuestionWithBadgeAndAnswersWithTheSelection() {
        Log log = new Log();
        ChatQuestionCard card = card(ChatQuestionModel.from(tofuQuestion()), log);
        assertTrue(hasText(card, "tofu apply"));
        assertTrue(hasText(card, "The saved plan deletes 26 healthchecks.io checks and nothing else. Apply it now?"));
        assertTrue(hasText(card, "Recommended"));
        assertTrue(hasText(card, "Apply exactly the saved plan (26 destroys) on rofl-13."));
        assertNotNull(button(card, "Esc"));
        // Answer with the preselected recommended option
        button(card, "Answer").performClick();
        assertEquals(Collections.singletonList("option:1|Answered: Apply"), log.calls);
        // Another row, then Answer
        log.calls.clear();
        rowOf(card, "Wait for reboots").performClick();
        button(card, "Answer").performClick();
        assertEquals(Collections.singletonList("option:2|Answered: Wait for reboots"), log.calls);
        button(card, "Esc").performClick();
        assertEquals("escape", log.calls.get(1));
    }

    @Test
    public void rowsAreRadioButtonsForTheAccessibilityServices() {
        ChatQuestionCard card = card(ChatQuestionModel.from(tofuQuestion()), new Log());
        View row = rowOf(card, "Apply");
        android.view.accessibility.AccessibilityNodeInfo info = row.createAccessibilityNodeInfo();
        assertEquals("android.widget.RadioButton", info.getClassName().toString());
        assertTrue(info.isCheckable());
        assertTrue(info.isChecked());
        assertTrue(row.getMinimumHeight() >= 48 * RuntimeEnvironment.getApplication().getResources()
            .getDisplayMetrics().density - 1);
        assertFalse(rowOf(card, "Wait for reboots").createAccessibilityNodeInfo().isChecked());
    }

    @Test
    public void multiSelectUsesCheckboxesAndAnswersWithEveryTickedOption() {
        ChatModels.ApprovalDialog d = new ChatModels.ApprovalDialog("scope", "Which parts?",
            Collections.emptyList(),
            Arrays.asList(new ChatModels.ApprovalOption("1", "API", true),
                new ChatModels.ApprovalOption("2", "CLI", false),
                new ChatModels.ApprovalOption("3", "Docs", false)), true);
        Log log = new Log();
        ChatQuestionCard card = card(ChatQuestionModel.from(d), log);
        assertEquals("android.widget.CheckBox",
            rowOf(card, "API").createAccessibilityNodeInfo().getClassName().toString());
        rowOf(card, "CLI").performClick();
        rowOf(card, "Docs").performClick();
        button(card, "Answer").performClick();
        assertEquals(Collections.singletonList("options:[2, 3]|Answered: CLI, Docs"), log.calls);
    }

    @Test
    public void approvalShowsTheCommandAndAllowDenyAlways() {
        ChatQuestionModel m = ChatQuestionModel.from(bashApproval());
        assertTrue(m.approval);
        assertEquals("Bash · needs approval", m.chip);
        Log log = new Log();
        ChatQuestionCard card = card(m, log);
        assertTrue(hasText(card, "Bash · needs approval"));
        assertTrue(hasText(card, "tofu -chdir=infra/healthchecks apply plan.tfplan"));
        assertNull(button(card, "Answer"));
        button(card, "Allow").performClick();
        button(card, "Deny").performClick();
        Button always = button(card, "Always allow “tofu commands in /home/me/infra”");
        assertNotNull(always);
        always.performClick();
        assertEquals(Arrays.asList("option:1|Allowed", "option:3|Denied", "option:2|Allowed (always)"),
            log.calls);
    }

    @Test
    public void hookApprovalWithOnlyAllowAndDeny() {
        ChatModels.ApprovalDialog d = new ChatModels.ApprovalDialog("Bash command", "Allow this?",
            Collections.singletonList("ls"),
            Arrays.asList(new ChatModels.ApprovalOption("1", "Allow", true),
                new ChatModels.ApprovalOption("2", "Deny", false)));
        Log log = new Log();
        ChatQuestionCard card = card(ChatQuestionModel.from(d), log);
        button(card, "Allow").performClick();
        button(card, "Deny").performClick();
        assertEquals(Arrays.asList("option:1|Allowed", "option:2|Denied"), log.calls);
        for (View v : all(card)) {
            if (v instanceof Button) {
                String t = ((Button) v).getText().toString().replace("\uFFFC ", "");
                assertTrue(t, t.equals("Allow") || t.equals("Deny"));
            }
        }
    }

    @Test
    public void typeSomethingRowIsLeftToTheComposer() {
        ChatModels.ApprovalDialog d = new ChatModels.ApprovalDialog("h", "q?", Collections.emptyList(),
            Arrays.asList(new ChatModels.ApprovalOption("1", "A", true),
                new ChatModels.ApprovalOption("2", "B", false),
                new ChatModels.ApprovalOption("3", "Type something.", false),
                new ChatModels.ApprovalOption("4", "Chat about this", false)));
        ChatQuestionModel m = ChatQuestionModel.from(d);
        assertEquals(2, m.options.size());
        assertEquals("3", m.otherKey);
    }

    @Test
    public void freeTextGoesTheWayANormalSendDeliversIt() {
        assertEquals("/data/img/1.png\n/data/img/2.png\nuse the second one",
            ChatQuestionModel.freeText(" use the second one ", Arrays.asList("/data/img/1.png", "/data/img/2.png")));
        assertEquals("/data/img/1.png", ChatQuestionModel.freeText("", Collections.singletonList("/data/img/1.png")));
        assertEquals("just text", ChatQuestionModel.freeText("just text", Collections.emptyList()));
    }

    @Test
    public void composerAnswersOnlyAnOpenQuestion() {
        assertTrue(ChatOverlayController.composerAnswersQuestion(tofuQuestion(), null));
        assertFalse(ChatOverlayController.composerAnswersQuestion(bashApproval(), null));
        assertFalse(ChatOverlayController.composerAnswersQuestion(null, null));
        String sig = ChatQuestionModel.from(tofuQuestion()).signature;
        assertFalse(ChatOverlayController.composerAnswersQuestion(tofuQuestion(), sig));
    }

    @Test
    public void composerHintInvitesAnotherAnswerWhileAQuestionIsOpen() {
        Context c = context();
        ChatComposerBar bar = new ChatComposerBar(c, 0xFFFFFFFF, 0xFF000000, 0xFF888888,
            new ChatComposerBar.Listener() {
                @Override public void onAttach() { }
                @Override public void onVoice() { }
                @Override public void onSend() { }
                @Override public void onStop() { }
            });
        bar.setAgentLabel("Claude");
        assertEquals("Message Claude…", bar.input.getHint().toString());
        bar.setQuestionOpen(true);
        bar.setAgentLabel("Claude");
        assertEquals("Or type another answer…", bar.input.getHint().toString());
        bar.setQuestionOpen(false);
        bar.setAgentLabel("Claude");
        assertEquals("Message Claude…", bar.input.getHint().toString());
    }

    @Test
    public void linksInOwnPromptsAreTappable() {
        ChatAdapter adapter = adapter();
        CharSequence out = adapter.linkifyPrompt(
            "see https://code.claude.com/docs/en/channels and /home/me/notes.md:12, not foo.bar");
        android.text.Spanned sp = (android.text.Spanned) out;
        android.text.style.ClickableSpan[] links = sp.getSpans(0, sp.length(), android.text.style.ClickableSpan.class);
        assertEquals(2, links.length);
        assertEquals("https://code.claude.com/docs/en/channels",
            out.subSequence(sp.getSpanStart(links[0]), sp.getSpanEnd(links[0])).toString());
        assertEquals("/home/me/notes.md:12",
            out.subSequence(sp.getSpanStart(links[1]), sp.getSpanEnd(links[1])).toString());
    }

    @Test
    public void failedToolsShowWhatWentWrong() {
        ChatModels.Item failed = new ChatModels.Item("t", ChatModels.Kind.TOOL_CALL, null, "", "Write",
            "Write(notify-send-osc.sh)", null, "\n  ⎿  Couldn't write file\nmore", "error", Collections.emptyList());
        assertEquals("Couldn't write file", ChatAdapter.failureLine(failed));
        ChatModels.Item ok = new ChatModels.Item("u", ChatModels.Kind.TOOL_CALL, null, "", "Write",
            "Write(x)", null, "fine", "ok", Collections.emptyList());
        assertNull(ChatAdapter.failureLine(ok));
    }

    @Test
    public void aPromptThatFailedSaysSoUnderItsBubble() {
        ChatAdapter adapter = adapter();
        adapter.useSummariesOf("s1");
        String id = adapter.addOptimisticUser("Nö", Collections.emptyList());
        assertNotNull(id);
        assertEquals(id, adapter.markLastOptimisticFailed("Nö", "Not delivered", false));
        int last = adapter.getItemCount() - 1;
        LinearLayout parent = new LinearLayout(context());
        ChatAdapter.Holder holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(last));
        adapter.onBindViewHolder(holder, last);
        View line = null;
        for (View v : all(holder.container)) {
            if (v instanceof TextView && "Could not be sent".contentEquals(((TextView) v).getText())) {
                line = (View) v.getParent();
            }
        }
        assertNotNull("the line under the bubble", line);
        String[] tapped = new String[1];
        adapter.setFailedPromptListener((anchor, itemId, text, failure) -> tapped[0] = itemId + "|" + text + "|"
            + failure.reason);
        line.performClick();
        assertEquals(id + "|Nö|Not delivered", tapped[0]);
        // "No answer yet" does not soften a refusal
        adapter.markLastOptimisticFailed("Nö", "maybe", true);
        assertFalse(adapter.failureOf(id).unsure);
        // It arrived after all: the agent's record replaces the bubble and its line
        adapter.upsert(new ChatModels.Item("u", ChatModels.Kind.USER, null, "Nö", null, null, null, null, null,
            Collections.emptyList()));
        assertNull(adapter.failureOf(id));
    }

    @Test
    public void aDeletedFailedPromptIsGone() {
        ChatAdapter adapter = adapter();
        adapter.useSummariesOf("s1");
        int before = adapter.getItemCount();
        String id = adapter.addOptimisticUser("oops", Collections.emptyList());
        adapter.markLastOptimisticFailed("oops", "x", true);
        assertTrue(adapter.failureOf(id).unsure);
        adapter.removeOptimistic(id);
        assertEquals(before, adapter.getItemCount());
        assertNull(adapter.failureOf(id));
    }

    @Test
    public void ownPromptSurvivesAReloadUntilTheAgentRecordsIt() {
        ChatAdapter adapter = adapter();
        adapter.useSummariesOf("s1");
        android.graphics.Bitmap own = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888);
        assertNotNull(adapter.addOptimisticUser("look at this", Collections.singletonList(own)));
        int withBubble = adapter.getItemCount();
        // A reload without the prompt keeps the bubble
        adapter.submitList(new ArrayList<>(Collections.singletonList(
            new ChatModels.Item("a", ChatModels.Kind.ASSISTANT, null, "Done", null, null, null, null, null,
                Collections.emptyList()))));
        assertEquals(withBubble, adapter.getItemCount());
        // Once the agent's record is in the list, the bubble is gone and only the record shows
        adapter.submitList(new ArrayList<>(Arrays.asList(
            new ChatModels.Item("a", ChatModels.Kind.ASSISTANT, null, "Done", null, null, null, null, null,
                Collections.emptyList()),
            new ChatModels.Item("u", ChatModels.Kind.USER, null, "[Image #1] look at this", null, null, null, null,
                null, Collections.singletonList(new ChatModels.ImageRef("i", "/v1/img/i", "image/png", null))))));
        assertEquals(withBubble, adapter.getItemCount());
        // The record draws the image as a chip; its thumbnail is the phone's own copy, nothing waits for the host
        assertTrue(adapter.chipThumbKnown("i"));
        adapter.submitList(new ArrayList<>(Collections.singletonList(
            new ChatModels.Item("a", ChatModels.Kind.ASSISTANT, null, "Done", null, null, null, null, null,
                Collections.emptyList()))));
        assertEquals(withBubble - 1, adapter.getItemCount());
    }

    @Test
    public void bannerIsKeptForMenusTheCardCannotRender() {
        assertFalse(ChatOverlayController.modalBannerShown("Menu open in terminal", tofuQuestion()));
        assertFalse(ChatOverlayController.modalBannerShown("x", bashApproval()));
        assertTrue(ChatOverlayController.modalBannerShown("/model", null));
        assertFalse(ChatOverlayController.modalBannerShown(null, null));
    }

    // ---- In the conversation ----

    private static ChatAdapter adapter() {
        ChatAdapter adapter = new ChatAdapter(context(), (urls, i) -> { }, p -> { });
        adapter.submitList(new ArrayList<>(Collections.singletonList(
            new ChatModels.Item("a", ChatModels.Kind.ASSISTANT, null, "Done", null, null, null, null, null,
                Collections.emptyList()))));
        return adapter;
    }

    private static ChatQuestionCard boundCard(ChatAdapter adapter, int position) {
        LinearLayout parent = new LinearLayout(context());
        ChatAdapter.Holder holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(position));
        adapter.onBindViewHolder(holder, position);
        for (View v : all(holder.container)) if (v instanceof ChatQuestionCard) return (ChatQuestionCard) v;
        return null;
    }

    @Test
    public void cardIsTheLastRowAndIsReboundOnlyWhenTheDialogChanges() {
        ChatAdapter adapter = adapter();
        assertEquals(1, adapter.getItemCount());
        final int[] changes = {0};
        adapter.registerAdapterDataObserver(new androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
            @Override public void onItemRangeInserted(int s, int n) { changes[0]++; }
            @Override public void onItemRangeRemoved(int s, int n) { changes[0]++; }
            @Override public void onChanged() { changes[0]++; }
            @Override public void onItemRangeChanged(int s, int n) { changes[0]++; }
        });
        assertTrue(adapter.setQuestionCard(ChatQuestionModel.from(tofuQuestion())));
        assertEquals(2, adapter.getItemCount());
        assertNotNull(boundCard(adapter, 1));
        assertEquals(1, changes[0]);
        // The same dialog again (state frames repeat): nothing happens
        assertFalse(adapter.setQuestionCard(ChatQuestionModel.from(tofuQuestion())));
        assertEquals(1, changes[0]);
        // Another dialog replaces it
        assertTrue(adapter.setQuestionCard(ChatQuestionModel.from(bashApproval())));
        assertEquals(2, changes[0]);
        assertEquals(2, adapter.getItemCount());
        assertTrue(adapter.setQuestionCard(null));
        assertEquals(1, adapter.getItemCount());
    }

    @Test
    public void workingRowStaysBelowTheCard() {
        ChatAdapter adapter = adapter();
        adapter.setAgentState("working", false);
        assertEquals(2, adapter.getItemCount());
        adapter.setQuestionCard(ChatQuestionModel.from(tofuQuestion()));
        assertEquals(3, adapter.getItemCount());
        assertEquals(1, adapter.getItemViewType(2));
        assertEquals(2, adapter.getItemViewType(1));
    }

    @Test
    public void answeredCardLeavesASummaryAfterTheLastMessage() {
        ChatAdapter adapter = adapter();
        adapter.setQuestionCard(ChatQuestionModel.from(tofuQuestion()));
        adapter.setQuestionCard(null);
        adapter.addSummary("Answered: Apply");
        assertEquals(2, adapter.getItemCount());
        LinearLayout parent = new LinearLayout(context());
        ChatAdapter.Holder holder = adapter.onCreateViewHolder(parent, 0);
        adapter.onBindViewHolder(holder, 1);
        assertTrue(hasText(holder.container, "Answered: Apply"));
        // A later message lands after the summary, which stays where it was
        adapter.upsert(new ChatModels.Item("b", ChatModels.Kind.ASSISTANT, null, "Applied", null, null, null, null,
            null, Collections.emptyList()));
        adapter.submitList(new ArrayList<>(Arrays.asList(
            new ChatModels.Item("a", ChatModels.Kind.ASSISTANT, null, "Done", null, null, null, null, null,
                Collections.emptyList()),
            new ChatModels.Item("b", ChatModels.Kind.ASSISTANT, null, "Applied", null, null, null, null, null,
                Collections.emptyList()))));
        assertEquals(3, adapter.getItemCount());
        ChatAdapter.Holder h2 = adapter.onCreateViewHolder(parent, 0);
        adapter.onBindViewHolder(h2, 1);
        assertTrue(hasText(h2.container, "Answered: Apply"));
        adapter.removeLastSummary();
        assertEquals(2, adapter.getItemCount());
    }

    @Test
    public void textSizesFollowTheChatFontSize() {
        ChatQuestionModel m = ChatQuestionModel.from(tofuQuestion());
        ChatQuestionCard big = new ChatQuestionCard(context(), 1.5f, 0xFFEFE6FA, 0xFF6750A4, 0xFFFFFFFF,
            0xFF1D1A22, 0xFF4A4453, new Log());
        big.bind(m);
        ChatQuestionCard normal = card(m, new Log());
        float bigSize = 0;
        float normalSize = 0;
        for (View v : all(big)) {
            if (v instanceof TextView && ((TextView) v).getText().toString().startsWith("The saved plan")) {
                bigSize = ((TextView) v).getTextSize();
            }
        }
        for (View v : all(normal)) {
            if (v instanceof TextView && ((TextView) v).getText().toString().startsWith("The saved plan")) {
                normalSize = ((TextView) v).getTextSize();
            }
        }
        assertTrue(normalSize > 0);
        assertEquals(1.5f, bigSize / normalSize, 0.01f);
    }

    @Test
    public void claudeAsksBeforeItSwitchesTheModelAtWork() throws Exception {
        ChatModels.ApprovalDialog d = ChatModels.ApprovalDialog.fromJson(new org.json.JSONObject(
            "{\"kind\":\"model-change\",\"question\":\"Switch model?\",\"detail\":[\"Your next response will be slower and use "
                + "more tokens\",\"This conversation is cached for the current model.\"],\"options\":[{\"key\":\"1\",\"label\":"
                + "\"Yes, switch to Opus 5.6\",\"selected\":true},{\"key\":\"2\",\"label\":\"No, go back\",\"selected\":false}]}"));
        assertFalse("a prompt is no answer to it", ChatOverlayController.composerAnswersQuestion(d, null));
        for (String[] answer : new String[][] {{"Yes, switch to Opus 5.6", "option:1"}, {"No, go back", "option:2"}}) {
            Log log = new Log();
            ChatQuestionCard card = card(ChatQuestionModel.from(d), log);
            assertTrue(hasText(card, "Switch model?\nYour next response will be slower and use more tokens "
                + "This conversation is cached for the current model."));
            rowOf(card, answer[0]).performClick();
            button(card, "Answer").performClick();
            assertEquals(1, log.calls.size());
            assertTrue(log.calls.get(0), log.calls.get(0).startsWith(answer[1] + "|"));
        }
    }
}
