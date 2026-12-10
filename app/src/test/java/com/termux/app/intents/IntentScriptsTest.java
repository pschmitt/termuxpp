package com.termux.app.intents;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.os.Bundle;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

@RunWith(RobolectricTestRunner.class)
public class IntentScriptsTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private static final Set<String> NONE = Collections.emptySet();

    @Test
    public void namesAreLettersDigitsAndPunctuationWithoutPaths() {
        assertTrue(IntentScripts.isValidName("sshd-start"));
        assertTrue(IntentScripts.isValidName("clipboard_set.sh"));
        assertTrue(IntentScripts.isValidName("dev.pschmitt.ACTION"));
        assertFalse(IntentScripts.isValidName(null));
        assertFalse(IntentScripts.isValidName(""));
        assertFalse(IntentScripts.isValidName(".hidden"));
        assertFalse(IntentScripts.isValidName(".."));
        assertFalse(IntentScripts.isValidName("../etc/passwd"));
        assertFalse(IntentScripts.isValidName("a/b"));
        assertFalse(IntentScripts.isValidName("$HOME"));
        assertFalse(IntentScripts.isValidName("a b"));
        assertFalse(IntentScripts.isValidName(new String(new char[129]).replace('\0', 'a')));
    }

    @Test
    public void theGenericActionNamesTheScriptInAnExtraOtherActionsAreTheName() {
        assertEquals("sshd", IntentScripts.scriptName(IntentScripts.ACTION_RUN, "sshd"));
        assertNull(IntentScripts.scriptName(IntentScripts.ACTION_RUN, null));
        assertNull(IntentScripts.scriptName(IntentScripts.ACTION_RUN, "../x"));
        assertEquals("sshd_start", IntentScripts.scriptName("sshd_start", "ignored"));
        assertNull(IntentScripts.scriptName(null, "sshd"));
    }

    @Test
    public void nothingRunsUntilATokenOrAnAllowedPackageIsConfigured() {
        assertEquals(IntentScripts.Decision.DISABLED, IntentScripts.authorize("a.b", NONE, "x", null));
        assertEquals(IntentScripts.Decision.DISABLED, IntentScripts.authorize(null, NONE, "", ""));
    }

    @Test
    public void anAllowedSenderNeedsNoToken() {
        Set<String> allowed = IntentScripts.parsePackages("io.homeassistant.companion.android, net.example");
        assertEquals(IntentScripts.Decision.ALLOWED_PACKAGE,
            IntentScripts.authorize("io.homeassistant.companion.android", allowed, null, null));
        assertEquals(IntentScripts.Decision.ALLOWED_PACKAGE,
            IntentScripts.authorize("net.example", allowed, null, "secret"));
        assertEquals(IntentScripts.Decision.DENIED, IntentScripts.authorize("other.app", allowed, null, null));
        assertEquals(IntentScripts.Decision.DENIED, IntentScripts.authorize(null, allowed, null, null));
    }

    @Test
    public void otherSendersNeedTheExactToken() {
        assertEquals(IntentScripts.Decision.ALLOWED_TOKEN, IntentScripts.authorize(null, NONE, "secret", "secret"));
        assertEquals(IntentScripts.Decision.ALLOWED_TOKEN,
            IntentScripts.authorize("other.app", Collections.singleton("x"), "secret", "secret"));
        assertEquals(IntentScripts.Decision.DENIED, IntentScripts.authorize(null, NONE, null, "secret"));
        assertEquals(IntentScripts.Decision.DENIED, IntentScripts.authorize(null, NONE, "", "secret"));
        assertEquals(IntentScripts.Decision.DENIED, IntentScripts.authorize(null, NONE, "secre", "secret"));
        assertEquals(IntentScripts.Decision.DENIED, IntentScripts.authorize(null, NONE, "secret2", "secret"));
    }

    @Test
    public void theTokenIsTheFirstLineOfTheFirstExistingFile() throws Exception {
        File missing = new File(temp.getRoot(), "missing");
        File empty = temp.newFile("empty");
        File token = temp.newFile("token");
        Files.write(token.toPath(), "  abc123 \nignored\n".getBytes(StandardCharsets.UTF_8));
        assertEquals("abc123", IntentScripts.readToken(Arrays.asList(missing, token)));
        assertNull(IntentScripts.readToken(Arrays.asList(missing, empty, token)));
        assertNull(IntentScripts.readToken(Collections.singletonList(missing)));
    }

    @Test
    public void extrasBecomeEnvironmentAndJsonWithoutTheTokenAndScript() throws Exception {
        Bundle extras = new Bundle();
        extras.putString(IntentScripts.EXTRA_TOKEN, "secret");
        extras.putString(IntentScripts.EXTRA_SCRIPT, "clip");
        extras.putString("url", "https://example.org/a b");
        extras.putInt("count", 3);
        extras.putBoolean("is-on", true);
        extras.putStringArray("skipped", new String[]{"a"});

        List<String> env = IntentScripts.environment("clip", IntentScripts.ACTION_RUN, null, extras);
        assertEquals(Arrays.asList(
            "TPP_INTENT_NAME", "clip",
            "TPP_INTENT_ACTION", IntentScripts.ACTION_RUN,
            "TPP_INTENT_SENDER", "",
            "TPP_INTENT_EXTRA_COUNT", "3",
            "TPP_INTENT_EXTRA_IS_ON", "true",
            "TPP_INTENT_EXTRA_URL", "https://example.org/a b"), env);

        JSONObject json = new JSONObject(IntentScripts.extrasJson(extras));
        assertEquals(3, json.length());
        assertEquals(3, json.getInt("count"));
        assertTrue(json.getBoolean("is-on"));
        assertEquals("https://example.org/a b", json.getString("url"));
        assertFalse(json.has(IntentScripts.EXTRA_TOKEN));
        assertFalse(IntentScripts.extrasJson(extras).contains("secret"));
    }

    @Test
    public void theWrapperExportsPairsAndRunsTheScript() {
        String guest = IntentScripts.wrapper(true);
        assertTrue(guest.startsWith("s=\"$HOME/$1\""));
        assertTrue(guest.contains("export \"$1=$2\""));
        assertTrue(guest.contains("\"$t\" -k 10 " + IntentScripts.TIMEOUT_SECONDS));
        assertTrue(guest.contains("/system/bin/timeout"));
        assertTrue(IntentScripts.wrapper(false).startsWith("s=$1;"));
    }

    @Test
    public void theNativeWrapperPassesValuesVerbatimToTheScript() throws Exception {
        org.junit.Assume.assumeTrue(new File("/bin/sh").canExecute());
        File script = temp.newFile("show");
        Files.write(script.toPath(), ("#!/bin/sh\nprintf '%s|%s|' \"$TPP_INTENT_NAME\" \"$TPP_INTENT_EXTRA_V\"\ncat\n")
            .getBytes(StandardCharsets.UTF_8));
        assertTrue(script.setExecutable(true));
        String tricky = "a b $(touch " + temp.getRoot() + "/pwned) ';\" \n";
        Process process = new ProcessBuilder("/bin/sh", "-c", IntentScripts.wrapper(false), "tpp-intent",
            script.getAbsolutePath(), "TPP_INTENT_NAME", "show", "TPP_INTENT_EXTRA_V", tricky).start();
        process.getOutputStream().write("{\"v\":1}".getBytes(StandardCharsets.UTF_8));
        process.getOutputStream().close();
        String out = new String(readAll(process.getInputStream()), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor());
        assertEquals("show|" + tricky + "|{\"v\":1}", out);
        assertFalse(new File(temp.getRoot(), "pwned").exists());
    }

    private static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        return out.toByteArray();
    }
}
