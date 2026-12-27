package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Color;
import android.view.ContextThemeWrapper;
import android.view.View;

import com.termux.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

@RunWith(RobolectricTestRunner.class)
public class ChatComposerBarTest {
    private final int[] taps = new int[5];

    private ChatComposerBar bar() {
        Context c = new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            R.style.Theme_TermuxApp_DayNight_NoActionBar);
        return new ChatComposerBar(c, Color.WHITE, Color.BLACK, Color.GRAY, new ChatComposerBar.Listener() {
            @Override public void onAttach() { taps[0]++; }
            @Override public void onVoice() { taps[1]++; }
            @Override public void onSend() { taps[2]++; }
            @Override public void onStop() { taps[3]++; }
            @Override public void onNewConversation() { taps[4]++; }
        });
    }

    @Test
    public void hintNamesTheAgentOrFallsBack() {
        ChatComposerBar bar = bar();
        assertEquals("Message…", bar.input.getHint().toString());
        bar.setAgentLabel("Claude Work");
        assertEquals("Message Claude Work…", bar.input.getHint().toString());
        bar.setAgentLabel(null);
        assertEquals("Message…", bar.input.getHint().toString());
        bar.setAgentLabel("");
        assertEquals("Message…", bar.input.getHint().toString());
    }

    @Test
    public void sendIsDisabledButVisibleWhenThereIsNothingToSend() {
        ChatComposerBar bar = bar();
        bar.update(false, false, 0xFF5E81AC);
        assertFalse(bar.sendBtn.isEnabled());
        assertEquals(View.VISIBLE, bar.sendBtn.getVisibility());
        assertTrue(bar.sendBtn.getAlpha() > 0.2f && bar.sendBtn.getAlpha() < 1f);
        bar.sendBtn.performClick();
        assertEquals(0, taps[2] + taps[3]);
        // Voice input is there while the field is empty
        assertEquals(View.VISIBLE, bar.micBtn.getVisibility());
    }

    @Test
    public void sendIsEnabledWithTextOrAttachments() {
        ChatComposerBar bar = bar();
        bar.update(true, false, 0xFF5E81AC);
        assertTrue(bar.sendBtn.isEnabled());
        assertEquals(1f, bar.sendBtn.getAlpha(), 0f);
        assertEquals("Send message", bar.sendBtn.getContentDescription().toString());
        assertEquals(View.GONE, bar.micBtn.getVisibility());
        bar.sendBtn.performClick();
        assertEquals(1, taps[2]);
        // Even while the agent works, a typed prompt is sent, not a stop
        bar.update(true, true, 0xFF5E81AC);
        bar.sendBtn.performClick();
        assertEquals(2, taps[2]);
        assertEquals(0, taps[3]);
    }

    @Test
    public void workingWithNothingToSendTurnsIntoStop() {
        ChatComposerBar bar = bar();
        bar.update(false, true, 0xFF5E81AC);
        assertTrue(bar.sendBtn.isEnabled());
        assertEquals("Stop agent", bar.sendBtn.getContentDescription().toString());
        // The first tap only asks: the square widens into the "Stop" pill
        bar.sendBtn.performClick();
        assertEquals(0, taps[3]);
        assertTrue(bar.isStopArmed());
        assertEquals(View.VISIBLE, bar.stopConfirm.getVisibility());
        assertEquals(View.GONE, bar.sendBtn.getVisibility());
        assertEquals(View.GONE, bar.micBtn.getVisibility());
        // The second tap stops
        bar.stopConfirm.performClick();
        assertEquals(1, taps[3]);
        assertEquals(0, taps[2]);
        assertFalse(bar.isStopArmed());
        assertEquals(View.VISIBLE, bar.sendBtn.getVisibility());
    }

    @Test
    public void aLongPressOnPlusIsNotAlsoASwipe() {
        ChatComposerBar bar = bar();
        boolean[] claimed = {false};
        new android.widget.FrameLayout(bar.pill.getContext()) {
            @Override public void requestDisallowInterceptTouchEvent(boolean disallow) { claimed[0] = disallow; }
        }.addView(bar.pill);
        assertTrue(bar.attachBtn.performLongClick());
        assertEquals(1, taps[4]);
        assertTrue("The composer around it must not read the rest of the touch as a swipe up", claimed[0]);
    }

    @Test
    public void theArrowTurnsIntoTheSquareAndCanTurnBackHalfway() {
        ChatComposerBar bar = bar();
        SendStopIcon icon = (SendStopIcon) bar.sendBtn.getDrawable();
        bar.update(false, true, 0xFF5E81AC);
        assertEquals("Nothing to watch while it is not on screen", 1f, icon.progress(), 0f);
        bar.update(true, false, 0xFF5E81AC);
        assertEquals(0f, icon.progress(), 0f);

        org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().get().setContentView(bar.pill);
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        // No frames of their own: the test moves the animation
        org.robolectric.shadows.ShadowChoreographer.setPaused(true);
        bar.update(false, true, 0xFF5E81AC);
        assertEquals("Starts as the arrow", 0f, icon.progress(), 0.01f);
        assertEquals("The tap changes at once", "Stop agent", bar.sendBtn.getContentDescription().toString());
        bar.sendAnim.setCurrentFraction(0.3f);
        float half = icon.progress();
        assertTrue("on its way: " + half, half > 0f && half < 1f);
        bar.update(true, true, 0xFF5E81AC);
        assertEquals("turns back from there", half, icon.progress(), 0.01f);
        bar.sendAnim.end();
        assertEquals(0f, icon.progress(), 0f);
        assertEquals(1f, bar.sendBtn.getAlpha(), 0f);
    }

    @Test
    public void anUnconfirmedStopShrinksBack() {
        ChatComposerBar bar = bar();
        bar.update(false, true, 0xFF5E81AC);
        bar.sendBtn.performClick();
        assertTrue(bar.isStopArmed());
        // No second tap: after the timeout it is the square again and nothing was stopped
        org.robolectric.shadows.ShadowLooper.idleMainLooper(ChatComposerBar.STOP_CONFIRM_MS + 100,
            java.util.concurrent.TimeUnit.MILLISECONDS);
        assertFalse(bar.isStopArmed());
        assertEquals(View.GONE, bar.stopConfirm.getVisibility());
        assertEquals(View.VISIBLE, bar.sendBtn.getVisibility());
        assertEquals(0, taps[3]);
        // The agent finished meanwhile: nothing left to confirm
        bar.sendBtn.performClick();
        assertTrue(bar.isStopArmed());
        bar.update(false, false, 0xFF5E81AC);
        assertFalse(bar.isStopArmed());
        // Typing turns it back into send as well
        bar.update(false, true, 0xFF5E81AC);
        bar.sendBtn.performClick();
        bar.update(true, true, 0xFF5E81AC);
        assertFalse(bar.isStopArmed());
        assertEquals(0, taps[3]);
    }

    @Test
    public void attachAndVoiceButtonsAreAtLeast40dp() {
        ChatComposerBar bar = bar();
        float density = bar.pill.getResources().getDisplayMetrics().density;
        bar.pill.measure(View.MeasureSpec.makeMeasureSpec(Math.round(411 * density), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST));
        bar.pill.layout(0, 0, bar.pill.getMeasuredWidth(), bar.pill.getMeasuredHeight());
        assertTrue(bar.attachBtn.getMeasuredWidth() >= Math.round(44 * density));
        assertTrue(bar.attachBtn.getMeasuredHeight() >= Math.round(44 * density));
        assertEquals(Math.round(40 * density), bar.sendBtn.getMeasuredWidth());
        bar.attachBtn.performClick();
        bar.micBtn.performClick();
        assertEquals(1, taps[0]);
        assertEquals(1, taps[1]);
    }

    @Test
    public void holdingTheAttachButtonStartsAConversation() {
        ChatComposerBar bar = bar();
        assertTrue(bar.attachBtn.performLongClick());
        assertEquals(1, taps[4]);
        assertEquals(0, taps[0]);
    }

    @Test
    public void textAndHintFollowTheChatFontSize() {
        ChatComposerBar bar = bar();
        float density = RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().scaledDensity;
        bar.setTypography(null, 18f);
        assertEquals(18f * density, bar.input.getTextSize(), 0.01f);
        bar.setTypography(null, 24f);
        assertEquals(24f * density, bar.input.getTextSize(), 0.01f);
        // The same size as the messages, which are limited to 11..28
        bar.setTypography(null, 40f);
        assertEquals(28f * density, bar.input.getTextSize(), 0.01f);
        bar.setTypography(null, 2f);
        assertEquals(11f * density, bar.input.getTextSize(), 0.01f);
    }

    private static ChatModels.Session agent(String json) throws Exception {
        return ChatModels.Session.fromJson(new org.json.JSONObject("{\"id\":\"claude:1\"," + json + "}"));
    }

    private static void lay(ChatComposerBar bar, int width) {
        bar.pill.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        bar.pill.layout(0, 0, bar.pill.getMeasuredWidth(), bar.pill.getMeasuredHeight());
    }

    @Test
    public void theTraditionalLayoutHasTheButtonsBelowTheField() throws Exception {
        ChatComposerBar bar = bar();
        bar.input.setText("one");
        bar.setLayout(ChatComposerBar.Layout.TRADITIONAL);
        bar.bindAgent(agent("\"agent\":\"claude\",\"model\":\"claude-opus-5-6\",\"effort\":\"xhigh\",\"permissionMode\":\"plan\""));
        lay(bar, 400);
        assertEquals("one", bar.input.getText().toString());
        assertEquals(1, bar.inputRow.getChildCount());
        assertTrue(bar.input.getWidth() > 350);
        for (View v : new View[] {bar.attachBtn, bar.info, bar.micBtn, bar.sendBtn, bar.stopConfirm}) {
            assertEquals(bar.actionRow, v.getParent());
        }
        for (View v : new View[] {bar.attachBtn, bar.micBtn, bar.sendBtn, bar.info.mode}) {
            assertTrue(v.getWidth() >= 48 && v.getHeight() >= 48);
        }
        assertTrue(bar.actionRow.getTop() >= bar.inputRow.getBottom());
        assertEquals("Opus 5.6", bar.info.model.getText().toString());
        assertEquals("Extra high", bar.info.effort.getText().toString());
        assertEquals("Permission mode: Plan mode", bar.info.mode.getContentDescription().toString());
        assertTrue(bar.info.mode.isEnabled());

        // The stop still widens, and gives way when the layout changes under it
        bar.input.setText("");
        bar.update(false, true, 0xFF5E81AC);
        bar.sendBtn.performClick();
        assertEquals(View.VISIBLE, bar.stopConfirm.getVisibility());
        bar.setLayout(ChatComposerBar.Layout.COMPACT);
        assertFalse(bar.isStopArmed());
        lay(bar, 400);
        assertEquals(View.GONE, bar.actionRow.getVisibility());
        assertEquals(bar.inputRow, bar.sendBtn.getParent());
        assertEquals(0, bar.inputRow.indexOfChild(bar.attachBtn));
        assertEquals(1, bar.inputRow.indexOfChild(bar.input));
    }

    @Test
    public void theActionRowShowsWhatIsKnownAndWhatFits() throws Exception {
        ChatComposerBar bar = bar();
        bar.setLayout(ChatComposerBar.Layout.TRADITIONAL);
        bar.bindAgent(agent("\"agent\":\"codex\",\"model\":\"gpt-6.3-astra\",\"effort\":\"high\",\"permissionMode\":\"plan\""));
        lay(bar, 400);
        // Only Claude's mode can be switched
        assertFalse(bar.info.mode.isEnabled());
        assertTrue(bar.info.effort.getWidth() > 0);
        bar.bindAgent(agent("\"agent\":\"opencode\""));
        lay(bar, 400);
        for (View v : new View[] {bar.info.model, bar.info.effort, bar.info.mode}) assertEquals(View.GONE, v.getVisibility());
        assertFalse(ChatComposerInfo.effortFits(200, 60, 120, 88));
        assertTrue(ChatComposerInfo.effortFits(200, 60, 160, 88));
        assertTrue(ChatComposerInfo.effortFits(40, 60, 100, 88));
    }

    @Test
    public void layoutNames() {
        assertEquals(ChatComposerBar.Layout.TRADITIONAL, ChatComposerBar.Layout.of(null));
        assertEquals(ChatComposerBar.Layout.TRADITIONAL, ChatComposerBar.Layout.of("traditional"));
        assertEquals(ChatComposerBar.Layout.COMPACT, ChatComposerBar.Layout.of("Compact"));
    }

    @Test
    public void buttonsStayAtTheBottomWhenTheFieldGrows() {
        ChatComposerBar bar = bar();
        bar.setTypography(null, 28f);
        bar.input.setText("one\ntwo\nthree\nfour");
        bar.pill.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        bar.pill.layout(0, 0, bar.pill.getMeasuredWidth(), bar.pill.getMeasuredHeight());
        assertTrue(bar.input.getHeight() > bar.attachBtn.getHeight());
        assertEquals(bar.inputRow.getHeight() - bar.inputRow.getPaddingBottom(), bar.attachBtn.getBottom());
        assertEquals(bar.attachBtn.getBottom(), bar.sendBtn.getBottom() + ((android.view.ViewGroup.MarginLayoutParams)
            bar.sendBtn.getLayoutParams()).bottomMargin);
    }

    private static androidx.core.view.ContentInfoCompat clip(android.content.ClipData c) {
        return new androidx.core.view.ContentInfoCompat.Builder(c,
            androidx.core.view.ContentInfoCompat.SOURCE_CLIPBOARD).build();
    }

    private static android.content.ClipData items(String[] mimes, android.content.ClipData.Item... items) {
        android.content.ClipData c = new android.content.ClipData(
            new android.content.ClipDescription("x", mimes), items[0]);
        for (int i = 1; i < items.length; i++) c.addItem(items[i]);
        return c;
    }

    private java.util.List<ChatComposerBar.PastedImage> pasted;

    private ChatComposerBar pasteBar() {
        ChatComposerBar bar = bar();
        pasted = new java.util.ArrayList<>();
        bar.setImagesPastedListener(pasted::addAll);
        return bar;
    }

    @Test
    public void imageClipIsHandedOffAndNothingIsLeft() {
        ChatComposerBar bar = pasteBar();
        android.net.Uri uri = android.net.Uri.parse("content://x/1.png");
        // Through the view, as a keyboard or Paste reaches it
        androidx.core.view.ContentInfoCompat rest = androidx.core.view.ViewCompat.performReceiveContent(bar.input,
            clip(items(new String[] {"image/png"}, new android.content.ClipData.Item(uri))));
        assertEquals(null, rest);
        assertEquals(1, pasted.size());
        assertEquals(uri, pasted.get(0).uri);
        assertEquals("image/png", pasted.get(0).mimeType);
    }

    @Test
    public void textOnlyPasteIsUntouched() {
        ChatComposerBar bar = pasteBar();
        androidx.core.view.ContentInfoCompat in = clip(android.content.ClipData.newPlainText("t", "hello"));
        assertTrue(bar.receiveContent(in) == in);
        assertTrue(pasted.isEmpty());
    }

    @Test
    public void mixedClipStagesTheImageAndKeepsTheText() {
        ChatComposerBar bar = pasteBar();
        android.net.Uri uri = android.net.Uri.parse("content://x/1.png");
        androidx.core.view.ContentInfoCompat rest = bar.receiveContent(clip(items(
            new String[] {"text/plain", "image/png"}, new android.content.ClipData.Item("hello"),
            new android.content.ClipData.Item(uri))));
        assertEquals(1, pasted.size());
        assertEquals(1, rest.getClip().getItemCount());
        assertEquals("hello", rest.getClip().getItemAt(0).getText().toString());
    }

    @Test
    public void videoIsNotAnImage() {
        ChatComposerBar bar = pasteBar();
        androidx.core.view.ContentInfoCompat in = clip(items(new String[] {"video/mp4"},
            new android.content.ClipData.Item(android.net.Uri.parse("content://x/1.mp4"))));
        assertTrue(bar.receiveContent(in) == in);
        assertTrue(pasted.isEmpty());
    }

    @Test
    public void editorInfoAdvertisesImages() {
        ChatComposerBar bar = bar();
        android.view.inputmethod.EditorInfo info = new android.view.inputmethod.EditorInfo();
        assertTrue(bar.input.onCreateInputConnection(info) != null);
        assertTrue(java.util.Arrays.asList(
            androidx.core.view.inputmethod.EditorInfoCompat.getContentMimeTypes(info)).contains("image/*"));
    }
}
