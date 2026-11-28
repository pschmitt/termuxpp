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
        assertEquals("deploy", shortcuts.get(1).name);
        assertTrue(shortcuts.get(1).guest);
        assertEquals(GestureCommandContext.NIX, shortcuts.get(1).context());
    }

    @Test
    public void commandQuotesTheName() throws IOException {
        File nativeHome = temporary.newFolder("home");
        script(nativeHome, ".config/termuxpp", "it's mine");
        List<String> dirs = Arrays.asList(nativeHome + "/.config/termuxpp");
        Shortcuts.Shortcut shortcut = Shortcuts.list(dirs, dirs, nativeHome.getPath()).get(0);
        assertEquals("\"$HOME\"/'.config/termuxpp/shortcuts/it'\\''s mine'", shortcut.command());
    }
}
