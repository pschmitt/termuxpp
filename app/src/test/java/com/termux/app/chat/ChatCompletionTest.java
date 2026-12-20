package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class ChatCompletionTest {
    private static ChatCompletion.Trigger at(String text) {
        return ChatCompletion.detect(text, text.length());
    }

    @Test
    public void atTriggersOnlyAtTheStartOfAWord() {
        ChatCompletion.Trigger t = at("look at @src/ma");
        assertNotNull(t);
        assertEquals(ChatCompletion.KIND_FILE, t.kind);
        assertEquals("src/ma", t.query);
        assertEquals(8, t.start);
        assertNull(at("mail me@host"));
        assertNull(at("a@"));
        assertEquals("", at("@").query);
        assertEquals("", at("see @").query);
    }

    @Test
    public void slashTriggersAtTheStartForEverythingAndAfterBlanksForSkillsOnly() {
        ChatCompletion.Trigger start = at("/comp");
        assertEquals(ChatCompletion.KIND_COMMAND, start.kind);
        assertEquals("comp", start.query);
        assertFalse(start.skillsOnly);
        assertFalse(at("  \n/co").skillsOnly);
        ChatCompletion.Trigger later = at("use the /sk");
        assertEquals(ChatCompletion.KIND_COMMAND, later.kind);
        assertTrue(later.skillsOnly);
        assertEquals("sk", later.query);
        // Not a word start: a path, a URL, a fraction
        assertNull(at("see src/a"));
        assertNull(at("http://x"));
        assertNull(at("1/2"));
    }

    @Test
    public void noTriggerWithoutAWordUnderTheCaret() {
        assertNull(at(""));
        assertNull(at("@a "));
        assertNull(ChatCompletion.detect("@abc", 0));
        assertNull(ChatCompletion.detect("hi", 9));
    }

    @Test
    public void aCaretInsideAWordCompletesUpToTheCaretAndReplacesTheWholeWord() {
        ChatCompletion.Trigger t = ChatCompletion.detect("x @sr/old tail", 4);
        assertEquals("s", t.query);
        assertEquals(2, t.start);
        assertEquals(9, t.end);
        ChatCompletion.FileEntry file = new ChatCompletion.FileEntry("src/main.rs", false);
        ChatCompletion.Edit e = ChatCompletion.chooseFile("x @sr/old tail", t, file);
        assertEquals("x @src/main.rs tail", e.applyTo("x @sr/old tail"));
        assertEquals("x @src/main.rs ".length(), e.caret);
        assertFalse(e.drill);
    }

    @Test
    public void choosingAFileAddsABlankAndADirectoryKeepsTheWordOpen() {
        String text = "fix @sr";
        ChatCompletion.Trigger t = at(text);
        ChatCompletion.Edit file = ChatCompletion.chooseFile(text, t, new ChatCompletion.FileEntry("src/a.rs", false));
        assertEquals("fix @src/a.rs ", file.applyTo(text));
        assertEquals("fix @src/a.rs ".length(), file.caret);
        ChatCompletion.Edit dir = ChatCompletion.chooseFile(text, t, new ChatCompletion.FileEntry("src/", true));
        assertEquals("fix @src/", dir.applyTo(text));
        assertEquals("fix @src/".length(), dir.caret);
        assertTrue(dir.drill);
        // The drilled word is a trigger again
        assertEquals("src/", at(dir.applyTo(text)).query);
    }

    @Test
    public void choosingACommandInsertsItsInsertText() {
        ChatCompletion.CommandEntry compact = new ChatCompletion.CommandEntry("compact", "d", "builtin", "/compact");
        ChatCompletion.Edit e = ChatCompletion.chooseCommand("/co", at("/co"), compact, false);
        assertEquals("/compact ", e.applyTo("/co"));
        ChatCompletion.CommandEntry plugin = new ChatCompletion.CommandEntry("p:s", "d", "skill", "/p:s");
        assertEquals("go /p:s ", ChatCompletion.chooseCommand("go /p", at("go /p"), plugin, false).applyTo("go /p"));
        // OpenCode's skills insert a sentence
        ChatCompletion.CommandEntry sentence = new ChatCompletion.CommandEntry("docs", "d", "skill",
            "Use the skill `docs`: ");
        assertEquals("Use the skill `docs`:  ",
            ChatCompletion.chooseCommand("/d", at("/d"), sentence, false).applyTo("/d"));
    }

    @Test
    public void codexSkillsShowASlashUnlessACommandHasTheName() {
        ChatCompletion.CommandEntry skill = new ChatCompletion.CommandEntry("deploy", "d", "skill", "$deploy");
        assertTrue(skill.isDollarSkill());
        assertEquals("/deploy ", ChatCompletion.chooseCommand("/de", at("/de"), skill, false).applyTo("/de"));
        // A command of that name exists: the field shows the real word
        assertEquals("$deploy ", ChatCompletion.chooseCommand("/de", at("/de"), skill, true).applyTo("/de"));
    }

    @Test
    public void translationToAndFromCodexSyntax() {
        Map<String, String> dollar = new HashMap<>();
        dollar.put("deploy", "$deploy");
        dollar.put("p:x", "$p:x");
        assertEquals("$deploy now", ChatCompletion.toAgent("/deploy now", dollar));
        assertEquals("a $deploy b $p:x", ChatCompletion.toAgent("a /deploy b /p:x", dollar));
        assertEquals("$deploy\n$deploy", ChatCompletion.toAgent("/deploy\n/deploy", dollar));
        // Unknown names, paths, URLs and a skill name inside a word stay
        assertEquals("/other /usr/deploy http://a/deploy x/deploy /deployed",
            ChatCompletion.toAgent("/other /usr/deploy http://a/deploy x/deploy /deployed", dollar));
        assertEquals("/deploy now", ChatCompletion.toAgent("/deploy now", Collections.emptyMap()));

        assertEquals("/deploy now", ChatCompletion.fromAgent("$deploy now", dollar));
        assertEquals("go /deploy and /p:x", ChatCompletion.fromAgent("go $deploy and $p:x", dollar));
        // Not a known skill, or shell variables: unchanged
        assertEquals("echo $HOME $unknown", ChatCompletion.fromAgent("echo $HOME $unknown", dollar));
        assertEquals("$deploy-now", ChatCompletion.fromAgent("$deploy-now", dollar));
        // Both ways agree
        String shown = "/deploy the thing";
        assertEquals(shown, ChatCompletion.fromAgent(ChatCompletion.toAgent(shown, dollar), dollar));
    }

    @Test
    public void theDaemonsAnswersAreParsed() throws Exception {
        List<ChatCompletion.FileEntry> files = ChatCompletion.parseFiles(new JSONArray(
            "[{\"path\":\"src/\",\"dir\":true},{\"path\":\"a.rs\",\"dir\":false},{\"nope\":1}]"));
        assertEquals(2, files.size());
        assertTrue(files.get(0).dir);
        assertFalse(files.get(1).dir);
        List<ChatCompletion.CommandEntry> cmds = ChatCompletion.parseCommands(new JSONArray(
            "[{\"name\":\"x\",\"description\":\"d\",\"kind\":\"skill\",\"insert\":\"$x\"},{\"name\":\"y\"}]"));
        assertEquals("$x", cmds.get(0).insert);
        assertTrue(cmds.get(0).isSkill());
        // An old shape without insert falls back to the slash word
        assertEquals("/y", cmds.get(1).insert);
        assertTrue(ChatCompletion.parseFiles(null).isEmpty());
    }
}
