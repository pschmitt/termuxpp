package dev.pschmitt.termux.api.apis;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class IntentApiTest {
    private Application context;

    @Before public void setUp() {
        context = RuntimeEnvironment.getApplication();
    }

    private static JSONObject request(String json) throws Exception {
        return new JSONObject(json);
    }

    private static String errorOf(String json) throws Exception {
        try {
            IntentAPI.buildIntent(request(json));
        } catch (IntentAPI.IntentRequestException e) {
            return e.getMessage();
        }
        fail("accepted " + json);
        return null;
    }

    @Test public void aViewIntentGetsNewTaskAndItsParts() throws Exception {
        Intent intent = IntentAPI.buildIntent(request(
            "{\"kind\":\"start\",\"action\":\"android.intent.action.VIEW\",\"data\":\"https://example.org/x\","
                + "\"categories\":[\"android.intent.category.BROWSABLE\"],\"package\":\"org.example\"}"));
        assertEquals(Intent.ACTION_VIEW, intent.getAction());
        assertEquals(Uri.parse("https://example.org/x"), intent.getData());
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE));
        assertEquals("org.example", intent.getPackage());
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.getFlags());
    }

    @Test public void dataAndTypeAreSetTogether() throws Exception {
        Intent intent = IntentAPI.buildIntent(request(
            "{\"kind\":\"start\",\"data\":\"content://x/1\",\"type\":\"image/png\"}"));
        assertEquals("image/png", intent.getType());
        assertEquals(Uri.parse("content://x/1"), intent.getData());
    }

    @Test public void componentsAcceptTheShortAndTheFullForm() throws Exception {
        Intent shortForm = IntentAPI.buildIntent(request("{\"kind\":\"start\",\"component\":\"com.a/.Main\"}"));
        assertEquals(new ComponentName("com.a", "com.a.Main"), shortForm.getComponent());
        Intent fullForm = IntentAPI.buildIntent(request("{\"kind\":\"start\",\"component\":\"com.a/org.b.Main\"}"));
        assertEquals(new ComponentName("com.a", "org.b.Main"), fullForm.getComponent());
        assertTrue(errorOf("{\"kind\":\"start\",\"component\":\"nonsense\"}").contains("Invalid component"));
    }

    @Test public void flagsAreNumbersOrNames() throws Exception {
        Intent intent = IntentAPI.buildIntent(request(
            "{\"kind\":\"broadcast\",\"action\":\"x\",\"flags\":[\"clear_top\",\"FLAG_ACTIVITY_SINGLE_TOP\","
                + "\"0x20\",64]}"));
        assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP | 0x20 | 64,
            intent.getFlags());
        assertTrue(errorOf("{\"kind\":\"start\",\"action\":\"x\",\"flags\":[\"BOGUS\"]}")
            .contains("Unknown flag 'BOGUS'"));
    }

    @Test public void extrasOfEveryType() throws Exception {
        Intent intent = IntentAPI.buildIntent(request("{\"kind\":\"broadcast\",\"action\":\"x\",\"extras\":["
            + "{\"t\":\"s\",\"k\":\"s\",\"v\":\"text\"},{\"t\":\"z\",\"k\":\"z\",\"v\":\"TRUE\"},"
            + "{\"t\":\"i\",\"k\":\"i\",\"v\":\"-5\"},{\"t\":\"l\",\"k\":\"l\",\"v\":\"0x10\"},"
            + "{\"t\":\"f\",\"k\":\"f\",\"v\":\"1.5\"},{\"t\":\"u\",\"k\":\"u\",\"v\":\"content://x/1\"},"
            + "{\"t\":\"sa\",\"k\":\"sa\",\"v\":\"a,b,,c\"}]}"));
        assertEquals("text", intent.getStringExtra("s"));
        assertTrue(intent.getBooleanExtra("z", false));
        assertEquals(-5, intent.getIntExtra("i", 0));
        assertEquals(16L, intent.getLongExtra("l", 0));
        assertEquals(1.5f, intent.getFloatExtra("f", 0), 0f);
        assertEquals(Uri.parse("content://x/1"), intent.getParcelableExtra("u"));
        assertArrayEquals(new String[] {"a", "b", "", "c"}, intent.getStringArrayExtra("sa"));
        assertTrue(errorOf("{\"kind\":\"start\",\"action\":\"x\",\"extras\":[{\"t\":\"i\",\"k\":\"n\",\"v\":\"x\"}]}")
            .contains("Invalid value 'x' for extra 'n'"));
    }

    @Test public void emptyRequestsAreRefused() throws Exception {
        assertTrue(errorOf("{\"kind\":\"start\"}").contains("Nothing to start"));
        assertTrue(errorOf("{\"kind\":\"service\"}").contains("Nothing to start"));
    }

    @Test public void startingAnActivityAnswersStarted() throws Exception {
        JSONObject answer = IntentAPI.execute(context, request(
            "{\"kind\":\"start\",\"action\":\"android.intent.action.VIEW\",\"data\":\"https://example.org\"}"));
        assertEquals("started", answer.getString("status"));
        Intent started = shadowOf(context).getNextStartedActivity();
        assertNotNull(started);
        assertEquals("https://example.org", started.getDataString());
        assertTrue((started.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
    }

    @Test public void aBroadcastIsSentWithItsExtras() throws Exception {
        JSONObject answer = IntentAPI.execute(context, request("{\"kind\":\"broadcast\",\"action\":\"my.ACTION\","
            + "\"extras\":[{\"t\":\"s\",\"k\":\"key\",\"v\":\"value\"}]}"));
        assertEquals("sent", answer.getString("status"));
        Intent sent = shadowOf(context).getBroadcastIntents().get(0);
        assertEquals("my.ACTION", sent.getAction());
        assertEquals("value", sent.getStringExtra("key"));
        assertEquals(0, sent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    @Test public void aServiceStartAnswersItsComponent() throws Exception {
        JSONObject answer = IntentAPI.execute(context, request(
            "{\"kind\":\"service\",\"component\":\"com.a/.Sync\",\"foreground\":true}"));
        assertEquals("started", answer.getString("status"));
        assertEquals("com.a/.Sync", answer.getString("component"));
        assertTrue(answer.getBoolean("foreground"));
        assertNotNull(shadowOf(context).getNextStartedService());
        assertNull(shadowOf(context).getNextStartedService());
    }

    @Test public void errorsAreAnAnswerNotACrash() {
        JSONObject error = IntentAPI.error("boom");
        assertEquals("boom", error.optString("API_ERROR"));
    }
}
