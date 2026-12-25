package com.termux.app.terminal;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import dev.pschmitt.termux.shared.shell.command.ExecutionCommand;

import java.io.File;
import dev.pschmitt.termux.shared.termux.settings.properties.GestureCommandContext;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class GestureCommandLaunchTest {

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void outerCommandKeepsTheShellTextInOneArgument() throws Exception {
        File prefix = temporary.newFolder("usr");
        File bash = new File(prefix, "bin/bash");
        assertTrue(bash.getParentFile().mkdirs() && bash.createNewFile() && bash.setExecutable(true));
        String command = "printf '%s' 'two words' && printf '\\n'";
        GestureCommandLaunch launch = GestureCommandLaunch.create(command,
            GestureCommandContext.OUTER, true, true, "/prefix/bin/nixpp", prefix.getPath(), "guest");

        assertEquals(prefix.getPath() + "/bin/bash", launch.executable);
        assertArrayEquals(new String[] {"--noprofile", "--norc", "-lc", launch.arguments[3]}, launch.arguments);
        assertTrue(launch.arguments[3].startsWith(command + "\n"));
        assertTrue(launch.arguments[3].contains("exec \"${SHELL:-" + prefix.getPath() + "/bin/sh}\" -l"));
    }

    @Test
    public void outerCommandUsesTheSlimPrefixShellWithoutBash() {
        String command = "printf '%s' 'two words'";
        GestureCommandLaunch launch = GestureCommandLaunch.create(command,
            GestureCommandContext.OUTER, true, true, "/prefix/bin/nixpp", "/prefix", "guest");

        assertEquals("/prefix/bin/sh", launch.executable);
        assertArrayEquals(new String[] {"-c", launch.arguments[1]}, launch.arguments);
        assertTrue(launch.arguments[1].startsWith(command + "\n"));
        assertTrue(launch.arguments[1].contains("exec \"${SHELL:-/prefix/bin/sh}\" -l"));
    }

    @Test
    public void guestCommandPassesExplicitNixppArgumentsAndPreservesShellText() {
        String command = "cd '/home/guest/my project' && pwd";
        GestureCommandLaunch launch = GestureCommandLaunch.create(command,
            GestureCommandContext.NIX, false, true, "/prefix/bin/nixpp", "/prefix", "guest");

        assertEquals("/prefix/bin/nixpp", launch.executable);
        assertArrayEquals(new String[] {"login", "--user", "guest", "--", "bash", "-lc", launch.arguments[6]}, launch.arguments);
        assertTrue(launch.arguments[6].startsWith(command + "\n"));
    }

    @Test
    public void sessionContextFollowsTheNormalNixSessionSetting() {
        GestureCommandLaunch guest = GestureCommandLaunch.create("pwd", GestureCommandContext.SESSION,
            true, true, "/prefix/bin/nixpp", "/prefix", "guest");
        GestureCommandLaunch outer = GestureCommandLaunch.create("pwd", GestureCommandContext.SESSION,
            false, true, "/prefix/bin/nixpp", "/prefix", "guest");
        assertEquals("/prefix/bin/nixpp", guest.executable);
        assertEquals("/prefix/bin/sh", outer.executable);
    }

    @Test
    public void missingGuestAndBlankCommandsAreNotLaunched() {
        assertNull(GestureCommandLaunch.create("pwd", GestureCommandContext.NIX,
            false, false, "/prefix/bin/nixpp", "/prefix", "guest"));
        assertNull(GestureCommandLaunch.create("  ", GestureCommandContext.OUTER,
            false, false, "/prefix/bin/nixpp", "/prefix", "guest"));
    }

    @Test
    public void commandArgumentsAreRedactedFromExecutionLogs() {
        ExecutionCommand command = new ExecutionCommand();
        command.arguments = new String[] {"-c", "private shell text"};
        command.redactArgumentsInLogs = true;
        assertEquals("Arguments: [redacted]", command.getArgumentsLogString());
        assertFalse(command.getArgumentsLogString().contains("private shell text"));
    }

    @Test
    public void startupRunsInTheInteractiveShellAndAlwaysGoesOn() throws Exception {
        File prefix = temporary.newFolder("startup-usr");
        GestureCommandLaunch launch = GestureCommandLaunch.createStartup("ssh::tmux f",
            GestureCommandContext.SESSION, true, true, "/prefix/bin/nixpp", prefix.getPath(), "guest");
        assertEquals("/prefix/bin/nixpp", launch.executable);
        String script = launch.arguments[launch.arguments.length - 1];
        assertTrue(script, script.contains("\"$shell\" -l -i -c 'ssh::tmux f'"));
        assertTrue(script, script.endsWith("exec \"$shell\" -l\n"));
        assertNull("no guest, no startup launch",
            GestureCommandLaunch.createStartup("x", GestureCommandContext.NIX, true, false, "/n", "/p", "g"));
    }

    @Test
    public void aBrokenStartupCommandStillLeavesAShell() throws Exception {
        String script = GestureCommandLaunch.startupScript("no-such-command-xyz 'quoted'; exit 3", "/bin/sh");
        ProcessBuilder builder = new ProcessBuilder("/bin/sh", "-c", script).redirectErrorStream(true);
        builder.environment().put("SHELL", "/bin/sh");
        Process process = builder.start();
        process.getOutputStream().write("echo survived\nexit 0\n".getBytes());
        process.getOutputStream().close();
        String output = new String(readAll(process.getInputStream()));
        assertTrue(process.waitFor(20, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(output, output.contains("survived"));
    }

    @Test
    public void onlyAFailedStartupCommandMarksTheShellAfterIt() throws Exception {
        String[][] cases = {{"exit 255", "1"}, {"exit 0", "no"}, {"exit 130", "no"}};
        for (String[] c : cases) {
            Process process = new ProcessBuilder("/bin/sh", "-c",
                "export SHELL=/bin/sh HOME=/nonexistent\n" + GestureCommandLaunch.startupScript(c[0], "/bin/sh"))
                .redirectErrorStream(true).start();
            process.getOutputStream().write("echo mark=${TPP_STARTUP_COMMAND_FAILED:-no}\nexit 0\n".getBytes());
            process.getOutputStream().close();
            String output = new String(readAll(process.getInputStream()));
            assertTrue(process.waitFor(20, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(c[0] + ": " + output, output.contains("mark=" + c[1]));
        }
    }

    @Test
    public void shortcutCanFinishOrOpenAShell() throws Exception {
        GestureCommandLaunch finished = GestureCommandLaunch.createShortcut("printf done; exit 7",
            GestureCommandContext.OUTER, false, true, "/n", "/p", "g", false);
        Process process = new ProcessBuilder("/bin/sh", finished.arguments[0], finished.arguments[1])
            .redirectErrorStream(true).start();
        assertTrue(process.waitFor(20, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals("done", new String(readAll(process.getInputStream())));
        assertEquals(7, process.exitValue());

        GestureCommandLaunch shell = GestureCommandLaunch.createShortcut("printf done",
            GestureCommandContext.OUTER, false, true, "/n", "/p", "g", true);
        ProcessBuilder builder = new ProcessBuilder("/bin/sh", shell.arguments[0], shell.arguments[1])
            .redirectErrorStream(true);
        builder.environment().put("SHELL", "/bin/sh");
        Process interactive = builder.start();
        interactive.getOutputStream().write("echo shell-opened\nexit\n".getBytes());
        interactive.getOutputStream().close();
        String output = new String(readAll(interactive.getInputStream()));
        assertTrue(interactive.waitFor(20, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(output, output.contains("shell-opened"));
        assertTrue(output, output.contains("[shortcut exited with status 0]"));

        GestureCommandLaunch guest = GestureCommandLaunch.createShortcut("echo guest",
            GestureCommandContext.NIX, false, true, "/n", "/p", "g", false);
        assertEquals("/n", guest.executable);
        assertEquals("echo guest", guest.arguments[guest.arguments.length - 1]);
    }

    private static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        for (int n; (n = in.read(chunk)) > 0; ) bytes.write(chunk, 0, n);
        return bytes.toByteArray();
    }
}
