package dev.pschmitt.termux.shared.termux.settings.properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Every action a gesture can be bound to is also an action of {@code tpp action}: when this fails, add the
 * action to {@code ACTIONS} in {@code pkgs/tpp-cli/src/action.rs}, and to the docs of the command.
 */
public class TppActionCoverageTest {

    private static File repositoryFile(String path) {
        File directory = new File("").getAbsoluteFile();
        while (directory != null && !new File(directory, path).exists()) directory = directory.getParentFile();
        assertTrue("Cannot find " + path + " from " + new File("").getAbsolutePath(), directory != null);
        return new File(directory, path);
    }

    @Test
    public void everyActionIsRunnableWithTppAction() throws IOException {
        String source = new String(Files.readAllBytes(repositoryFile("pkgs/tpp-cli/src/action.rs").toPath()),
            StandardCharsets.UTF_8);
        int start = source.indexOf("pub const ACTIONS");
        String list = source.substring(start, source.indexOf("];", start));
        List<String> cli = new ArrayList<>();
        Matcher matcher = Pattern.compile("\"([a-z-]+)\"").matcher(list);
        while (matcher.find()) cli.add(matcher.group(1));

        List<String> app = new ArrayList<>();
        for (TerminalGestureAction action : TerminalGestureAction.values())
            if (action != TerminalGestureAction.NONE) app.add(action.getValue());
        assertEquals("tpp action (pkgs/tpp-cli/src/action.rs) and the app's actions differ", app, cli);
    }
}
