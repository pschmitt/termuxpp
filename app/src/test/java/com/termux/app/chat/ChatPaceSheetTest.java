package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;

import org.json.JSONArray;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowDialog;

import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class ChatPaceSheetTest {
    static List<String> texts(View v, List<String> out) {
        if (v instanceof TextView) out.add(((TextView) v).getText().toString());
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) texts(g.getChildAt(i), out);
        }
        return out;
    }

    static ChatClient.AgentUsage usage(String json) throws Exception {
        return ChatClient.AgentUsage.parseList(new JSONArray("[" + json + "]")).values().iterator().next();
    }

    private static ChatPaceSheet.Content content(Context c) {
        Context themed = new ContextThemeWrapper(c, R.style.Theme_TermuxApp_DayNight_NoActionBar);
        return new ChatPaceSheet.Content(themed, new BottomSheetDialog(themed), "Claude Work");
    }

    @Test
    public void showsBarsResetAndPaceWithItsSource() throws Exception {
        ChatPaceSheet.Content content = content(RuntimeEnvironment.getApplication());
        // A reset on another day shows its date, one today only the time
        String resetAt = java.time.Instant.now().plus(java.time.Duration.ofDays(3)).toString();
        content.bind(usage("{\"agentId\":\"claude-work\",\"primaryPercent\":12,\"reset\":\"7:53 PM\","
            + "\"secondaryPercent\":61,\"weeklyPercent\":61,\"weeklyResetAt\":\"" + resetAt + "\","
            + "\"pace\":12,\"paceSource\":\"homeassistant\"}"));
        List<String> t = texts(content.view, new ArrayList<>());
        assertTrue(t.toString(), t.contains("Usage · Claude Work"));
        assertTrue(t.toString(), t.contains("+12%"));
        assertTrue(t.toString(), t.contains("12% ahead of an even burn\nfrom Home Assistant"));
        assertTrue(t.toString(), t.contains("5 h window"));
        assertTrue(t.toString(), t.contains("12%"));
        assertTrue(t.toString(), t.contains("Weekly"));
        assertTrue(t.toString(), t.contains("61%"));
        assertTrue(t.toString(), t.contains("Resets 7:53 PM"));
        boolean weeklyReset = false;
        String month = java.time.OffsetDateTime.parse(resetAt).atZoneSameInstant(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("MMM"));
        for (String s : t) weeklyReset |= s.startsWith("Resets ") && s.contains(month) && s.contains("share of the week");
        assertTrue(t.toString(), weeklyReset);
    }

    @Test
    public void builtinPaceIsCalledEstimatedAndNegativeIsUnder() throws Exception {
        ChatPaceSheet.Content content = content(RuntimeEnvironment.getApplication());
        content.bind(usage("{\"agentId\":\"claude\",\"weeklyPercent\":30,\"pace\":-6,\"paceSource\":\"builtin\"}"));
        List<String> t = texts(content.view, new ArrayList<>());
        assertTrue(t.toString(), t.contains("−6%"));
        assertTrue(t.toString(), t.contains("6% under an even burn\nestimated"));
        // No 5 h data: no 5 h bar
        assertTrue(t.toString(), !t.contains("5 h window"));
    }

    @Test
    public void withoutPaceItSaysWhyAndNoDataSaysSo() throws Exception {
        ChatPaceSheet.Content content = content(RuntimeEnvironment.getApplication());
        content.bind(usage("{\"agentId\":\"codex\",\"primaryPercent\":100,\"secondaryPercent\":52}"));
        List<String> t = texts(content.view, new ArrayList<>());
        assertTrue(t.toString(), t.contains("No pace yet: the weekly usage or its reset is not known."));
        assertTrue(t.toString(), t.contains("Second window"));
        assertTrue(t.toString(), t.contains("52%"));
        content.bind(null);
        t = texts(content.view, new ArrayList<>());
        assertTrue(t.toString(), t.contains("No usage data for this agent."));
        assertTrue(t.toString(), !t.contains("Weekly"));
    }

    @Test
    public void showAsksTheDaemonAndRefreshesTheSheet() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        boolean[] asked = {false};
        ChatPaceSheet.Fetcher fetcher = callback -> {
            asked[0] = true;
            java.util.Map<String, ChatClient.AgentUsage> m = new java.util.HashMap<>();
            try {
                m.put("claude", usage("{\"agentId\":\"claude\",\"weeklyPercent\":50,\"pace\":4,\"paceSource\":\"builtin\"}"));
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            callback.onSuccess(m);
        };
        java.util.Map<String, ChatClient.AgentUsage>[] fresh = new java.util.Map[1];
        ChatPaceSheet.show(activity, fetcher, "claude", "Claude", null, m -> fresh[0] = m);
        assertTrue(asked[0]);
        assertNotNull(fresh[0]);
        BottomSheetDialog dialog = (BottomSheetDialog) ShadowDialog.getLatestDialog();
        List<String> t = texts(dialog.getWindow().getDecorView(), new ArrayList<>());
        assertTrue(t.toString(), t.contains("+4%"));
        // The note about the refresh is gone once the answer arrived
        assertTrue(t.toString(), !t.contains("Updating\u2026"));
    }

    @Test
    public void modeSheetNamesMissingHooksOnlyWhenTheyAre() {
        for (boolean missing : new boolean[] {true, false}) {
            Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
            activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
            ChatModeSheet.show(activity, "plan", 0xFF5E81AC, missing, (mode, cb) -> { });
            List<String> t = texts(ShadowDialog.getLatestDialog().getWindow().getDecorView(), new ArrayList<>());
            assertEquals(t.toString(), missing, t.contains(
                "Hooks inactive \u2014 status read from the screen. Restart the agent to activate them."));
        }
    }
}
