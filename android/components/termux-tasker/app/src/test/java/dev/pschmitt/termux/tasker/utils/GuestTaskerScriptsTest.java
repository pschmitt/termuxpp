package dev.pschmitt.termux.tasker.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

public class GuestTaskerScriptsTest {

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void findsRelativeNamesInTheGuestDirectoriesOnly() throws IOException {
        File nativeHome = temporary.newFolder("native");
        File guestHome = temporary.newFolder("guest");
        File guestTasker = new File(guestHome, ".config/termuxpp/tasker");
        assertTrue(guestTasker.mkdirs());
        assertTrue(new File(guestTasker, "pull-notes").createNewFile());
        File nativeTasker = new File(nativeHome, ".config/termuxpp/tasker");
        assertTrue(nativeTasker.mkdirs());
        assertTrue(new File(nativeTasker, "native-only").createNewFile());

        List<String> nativeDirs = Arrays.asList(nativeTasker.getPath());
        List<String> dirs = Arrays.asList(guestTasker.getPath(), nativeTasker.getPath());
        GuestTaskerScripts.Script script = GuestTaskerScripts.find("pull-notes", dirs, nativeDirs, nativeHome.getPath());
        assertNotNull(script);
        assertEquals(".config/termuxpp/tasker/pull-notes", script.homePath);
        assertNull(GuestTaskerScripts.find("native-only", dirs, nativeDirs, nativeHome.getPath()));
        // Without a guest, nothing runs there.
        assertNull(GuestTaskerScripts.find("pull-notes", nativeDirs, nativeDirs, nativeHome.getPath()));
    }

    @Test
    public void onlyPlainRelativeNames() {
        assertTrue(GuestTaskerScripts.isRelativeName("backup.sh"));
        assertTrue(GuestTaskerScripts.isRelativeName("sub/backup.sh"));
        assertFalse(GuestTaskerScripts.isRelativeName("/data/data/x"));
        assertFalse(GuestTaskerScripts.isRelativeName("~/bin/x"));
        assertFalse(GuestTaskerScripts.isRelativeName("../escape"));
        assertFalse(GuestTaskerScripts.isRelativeName("%par1"));
        assertFalse(GuestTaskerScripts.isRelativeName(""));
    }

    @Test
    public void loginArgumentsQuoteAndPassThrough() throws IOException {
        GuestTaskerScripts.Script script = new GuestTaskerScripts.Script(temporary.newFile("it's"),
            ".config/termuxpp/tasker/it's");
        assertArrayEquals(new String[] {"login", "-c",
                "cd -- '/home/me/notes' || exit 1\nexec \"$HOME\"/'.config/termuxpp/tasker/it'\\''s' \"$@\"",
                "tasker", "a b", "c"},
            GuestTaskerScripts.loginArguments(script, "/home/me/notes", new String[] {"a b", "c"}));
        assertEquals("exec \"$HOME\"/'.config/termuxpp/tasker/it'\\''s' \"$@\"",
            GuestTaskerScripts.loginArguments(script, null, new String[0])[2]);
    }
}
