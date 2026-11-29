package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import dev.pschmitt.termux.shared.termux.settings.properties.GestureCommandContext;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

public class ShortcutsTest {

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private File script(File home, String dir, String name) throws IOException {
        File directory = new File(home, dir + "/shortcuts");
        assertTrue(directory.isDirectory() || directory.mkdirs());
        File file = new File(directory, name);
        assertTrue(file.createNewFile());
        return file;
    }

    @Test
    public void guestScriptsComeFirstAndWinByName() throws IOException {
        File nativeHome = temporary.newFolder("native");
        File guestHome = temporary.newFolder("guest");
        script(guestHome, ".config/termuxpp", "deploy");
        script(nativeHome, ".config/termuxpp", "deploy");
        script(nativeHome, ".termux", "Backup");
        script(nativeHome, ".config/termuxpp", ".hidden");
        assertTrue(new File(nativeHome, ".config/termuxpp/shortcuts/dir").mkdirs());

        List<String> nativeDirs = Arrays.asList(nativeHome + "/.config/termuxpp", nativeHome + "/.termux");
        List<String> configDirs = Arrays.asList(guestHome + "/.config/termuxpp", guestHome + "/.termux",
            nativeDirs.get(0), nativeDirs.get(1));
        List<Shortcuts.Shortcut> shortcuts = Shortcuts.list(configDirs, nativeDirs, nativeHome.getPath());

        assertEquals(2, shortcuts.size());
        assertEquals("Backup", shortcuts.get(0).name);
        assertFalse(shortcuts.get(0).guest);
        assertEquals(".termux/shortcuts/Backup", shortcuts.get(0).homePath);
        assertEquals(GestureCommandContext.OUTER, shortcuts.get(0).context());
        assertTrue(shortcuts.get(0).launchCommand(java.util.Collections.emptyList())
            .startsWith("PATH=\"${PATH:+$PATH:}/system/bin\"; export PATH\n"));
        assertEquals("deploy", shortcuts.get(1).name);
        assertTrue(shortcuts.get(1).guest);
        assertEquals(GestureCommandContext.NIX, shortcuts.get(1).context());
        assertEquals(shortcuts.get(1).command(),
            shortcuts.get(1).launchCommand(java.util.Collections.emptyList()));
    }

    @Test
    public void commandQuotesTheName() throws IOException {
        File nativeHome = temporary.newFolder("home");
        script(nativeHome, ".config/termuxpp", "it's mine");
        List<String> dirs = Arrays.asList(nativeHome + "/.config/termuxpp");
        Shortcuts.Shortcut shortcut = Shortcuts.list(dirs, dirs, nativeHome.getPath()).get(0);
        assertEquals("\"$HOME\"/'.config/termuxpp/shortcuts/it'\\''s mine'", shortcut.command());
    }

    @Test
    public void backgroundFromTasksOrTheScriptItself() throws IOException {
        File home = temporary.newFolder("bg");
        script(home, ".config/termuxpp", "plain");
        java.nio.file.Files.write(script(home, ".config/termuxpp", "quiet").toPath(),
            "#!/bin/sh\n# termuxpp: background\necho hi\n".getBytes());
        File tasks = new File(home, ".config/termuxpp/shortcuts/tasks");
        assertTrue(tasks.mkdirs());
        assertTrue(new File(tasks, "sync").createNewFile());
        java.nio.file.Files.write(new File(tasks, "loud").toPath(), "#!/bin/sh\n#  TPP: Foreground \n".getBytes());

        List<String> dirs = Arrays.asList(home + "/.config/termuxpp");
        List<Shortcuts.Shortcut> shortcuts = Shortcuts.list(dirs, dirs, home.getPath());
        assertEquals(4, shortcuts.size());
        assertEquals("loud", shortcuts.get(0).name);
        assertFalse("the script keeps itself in a session", shortcuts.get(0).background);
        assertEquals(".config/termuxpp/shortcuts/tasks/loud", shortcuts.get(0).homePath);
        assertEquals("plain", shortcuts.get(1).name);
        assertFalse(shortcuts.get(1).background);
        assertEquals("quiet", shortcuts.get(2).name);
        assertTrue(shortcuts.get(2).background);
        assertEquals("sync", shortcuts.get(3).name);
        assertTrue(shortcuts.get(3).background);
    }

    @Test
    public void metadataFollowsWinningScriptAndDistinguishesTasks() throws IOException {
        File guest = temporary.newFolder("metadata-guest");
        File nativeHome = temporary.newFolder("metadata-native");
        script(guest, ".config/termuxpp", "sync");
        script(nativeHome, ".config/termuxpp", "sync");
        File tasks = new File(guest, ".config/termuxpp/shortcuts/tasks");
        assertTrue(tasks.mkdirs());
        assertTrue(new File(tasks, "sync").createNewFile());
        java.nio.file.Files.write(script(guest, ".config/termuxpp", "metadata.yaml").toPath(),
            ("sync:\n  name: Sync things\n  icon: sync\n  shell-after: true\n"
                + "tasks/sync:\n  name: Background sync\n  description: Back up\n").getBytes());
        java.nio.file.Files.write(script(nativeHome, ".config/termuxpp", "metadata.yaml").toPath(),
            "sync:\n  name: Wrong source\n".getBytes());
        List<String> nativeDirs = Arrays.asList(nativeHome + "/.config/termuxpp");
        List<String> dirs = Arrays.asList(guest + "/.config/termuxpp", nativeDirs.get(0));
        List<Shortcuts.Shortcut> found = Shortcuts.list(dirs, nativeDirs, nativeHome.getPath());
        assertEquals(2, found.size());
        assertEquals("Sync things", found.get(0).displayName);
        assertEquals("sync", found.get(0).icon);
        assertTrue(found.get(0).shellAfter);
        assertEquals("Background sync", found.get(1).displayName);
        assertFalse(found.get(1).shellAfter);
        assertEquals("Back up", found.get(1).description);
    }

    @Test
    public void malformedMetadataLeavesScriptsUsable() throws IOException {
        File home = temporary.newFolder("invalid-metadata");
        script(home, ".config/termuxpp", "hello");
        java.nio.file.Files.write(script(home, ".config/termuxpp", "metadata.yaml").toPath(), "[invalid".getBytes());
        List<String> dirs = Arrays.asList(home + "/.config/termuxpp");
        int logLevel = dev.pschmitt.termux.shared.logger.Logger.getLogLevel();
        dev.pschmitt.termux.shared.logger.Logger.setLogLevel(null, 0);
        try {
            List<Shortcuts.Shortcut> found = Shortcuts.list(dirs, dirs, home.getPath());
            assertEquals(1, found.size());
            assertEquals("hello", found.get(0).displayName);
        } finally {
            dev.pschmitt.termux.shared.logger.Logger.setLogLevel(null, logLevel);
        }
    }
}
