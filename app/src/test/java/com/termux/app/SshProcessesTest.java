package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public class SshProcessesTest {

    private static final int PTY = 34816, OTHER_PTY = 34817;
    /** As ssh::tmux calls it; the last argument is the script that runs on the host. */
    private static final String[] TMUX_SSH = {"-q", "-t", "-o", "ConnectTimeout=30", "-o", "IPQoS=none"};

    @Rule public final TemporaryFolder proc = new TemporaryFolder();

    private void process(int pid, String name, int parent, int tty, String... args) throws IOException {
        File dir = proc.newFolder(String.valueOf(pid));
        write(new File(dir, "stat"), pid + " (" + name + ") S " + parent + " " + pid + " " + pid + " " + tty + " 1 0 0");
        write(new File(dir, "cmdline"), args.length == 0 ? "" : String.join("\0", args) + "\0");
    }

    /** A process of the Nix guest: the kernel only knows the launcher. */
    private void guest(int pid, int parent, int tty, String program, String... args) throws IOException {
        List<String> all = new ArrayList<>(Arrays.asList("/data/data/app/files/usr/libexec/launcher", "--reexec",
            "-b", "/data/data/app/files/root:/", "-b", "/data/data/app/files/usr:/outer",
            "/nix/store/abc-" + program + "/bin/" + program, program));
        all.addAll(Arrays.asList(args));
        process(pid, "launcher", parent, tty, all.toArray(new String[0]));
    }

    private static void write(File file, String text) throws IOException {
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static String[] ssh(String... destination) {
        List<String> args = new ArrayList<>(Arrays.asList(TMUX_SSH));
        args.addAll(Arrays.asList(destination));
        args.add("sh -c 'tmux new -A'");
        return args.toArray(new String[0]);
    }

    @NonNull
    private List<Integer> find(int shell, String command, int listener) {
        return new ArrayList<>(SshProcesses.find(Collections.singletonMap(shell, command), listener,
            SshProcesses.readTable(proc.getRoot())));
    }

    @Test
    public void inTheGuestSshIsFoundAlthoughEveryProcessIsCalledLauncher() throws IOException {
        process(100, "nixpp", 10, PTY, "nixpp", "login", "--user", "me", "--", "bash", "-lc", "ssh::tmux f");
        guest(101, 100, PTY, "bash", "-lc", "zsh -l -i -c 'ssh::tmux f'");
        guest(102, 101, PTY, "zsh", "-l", "-i", "-c", "ssh::tmux f");
        guest(103, 102, PTY, "ssh", ssh("f"));
        guest(104, 102, PTY, "cat");
        assertEquals(Arrays.asList(103), find(100, "ssh::tmux f", 0));
    }

    @Test
    public void anSshWhoseParentEndedIsFoundByItsTerminal() throws IOException {
        process(100, "nixpp", 10, PTY, "nixpp", "login");
        guest(103, 1, PTY, "ssh", ssh("f"));
        assertEquals(Arrays.asList(103), find(100, "ssh::tmux f", 0));
    }

    @Test
    public void nothingElseIsTouched() throws IOException {
        process(100, "nixpp", 10, PTY, "nixpp", "login");
        guest(101, 100, PTY, "zsh", "-c", "ssh::tmux f");
        guest(102, 101, PTY, "ssh", ssh("f"));
        // In the same terminal, but no ssh, or to somewhere else
        guest(110, 101, PTY, "ssh-agent");
        guest(111, 101, PTY, "vim", "ssh");
        guest(112, 101, PTY, "ssh", "other");
        // Detached: the guest's sshd, a tunnel to the same host, a mux master
        guest(120, 1, 0, "sshd", "-D");
        guest(121, 1, 0, "ssh", "-fN", "f");
        // A local tmux that was started in this terminal has terminals of its own
        guest(130, 1, OTHER_PTY, "ssh", "f");
        // Another session, with another host and with the same one typed by hand
        process(200, "nixpp", 10, OTHER_PTY, "nixpp", "login");
        guest(201, 200, OTHER_PTY, "ssh", ssh("other"));
        guest(202, 200, OTHER_PTY, "ssh", "f");
        assertEquals(Arrays.asList(102), find(100, "ssh::tmux f", 0));
    }

    @Test
    public void aPlainSessionWorksAsWell() throws IOException {
        process(100, "bash", 10, PTY, "/usr/bin/bash", "-lc", "ssh::tmux me@host");
        process(101, "zsh", 100, PTY, "-zsh");
        process(102, "ssh", 101, PTY, concat("ssh", ssh("-p", "2222", "me@host")));
        // The proxy ends with the ssh it belongs to
        process(103, "ssh", 102, PTY, "ssh", "-W", "host:22", "jump");
        assertEquals(Arrays.asList(102), find(100, "ssh::tmux -p 2222 'me@host'", 0));
    }

    @Test
    public void theOwnerOfTheHostsSocketCountsWhateverTheCommandSays() throws IOException {
        process(100, "bash", 10, PTY, "bash");
        process(102, "ssh", 100, PTY, concat("ssh", ssh("host")));
        assertTrue(find(100, "ssh::tmux \"$TARGET\"", 0).isEmpty());
        assertEquals(Arrays.asList(102), find(100, "ssh::tmux \"$TARGET\"", 102));
    }

    @Test
    public void theOwnerOfTheSocketIsLeftAloneInAnotherSession() throws IOException {
        process(100, "bash", 10, PTY, "bash");
        process(200, "bash", 10, OTHER_PTY, "bash");
        process(201, "ssh", 200, OTHER_PTY, "ssh", "host");
        assertTrue(find(100, "ssh::tmux host", 201).isEmpty());
    }

    @Test
    public void aCommandThatGaveUpIsKnownByTheShellItLeft() throws IOException {
        process(100, "nixpp", 10, PTY, "nixpp", "login");
        guest(101, 1, PTY, "zsh", "-l");
        process(200, "nixpp", 10, OTHER_PTY, "nixpp", "login");
        guest(201, 200, OTHER_PTY, "zsh", "-l");
        write(new File(proc.getRoot(), "101/environ"), "A=b\0TPP_STARTUP_COMMAND_FAILED=1\0");
        write(new File(proc.getRoot(), "201/environ"), "A=TPP_STARTUP_COMMAND_FAILED=1\0");
        assertTrue(SshProcesses.commandsFailed(Collections.singletonMap(100, "ssh::tmux f"), proc.getRoot()));
        assertFalse(SshProcesses.commandsFailed(Collections.singletonMap(200, "ssh::tmux f"), proc.getRoot()));
        // The Chat View has replaced the first one already
        java.util.Map<Integer, String> both = new java.util.HashMap<>();
        both.put(100, "ssh::tmux f");
        both.put(200, "ssh::tmux f");
        assertFalse(SshProcesses.commandsFailed(both, proc.getRoot()));
        assertFalse(SshProcesses.commandsFailed(Collections.emptyMap(), proc.getRoot()));
    }

    @Test
    public void theDestinationIsTheFirstArgumentThatIsNoOption() {
        assertEquals("host", destination("ssh -q -t -o A=b host ls -la"));
        assertEquals("host", destination("ssh -qtp 22 host"));
        assertEquals("host", destination("ssh -p22 -4 host"));
        assertEquals("host", destination("ssh -L /a:/b -- host"));
        assertNull(destination("ssh -V"));
    }

    @Test
    public void statIsParsedAroundANameWithSpacesAndParentheses() {
        SshProcesses.Proc odd = SshProcesses.parse("4243 (my (cmd) x) R 77 1 1 34816 1", "x\0y\0");
        assertEquals(77, odd.parent);
        assertEquals(PTY, odd.tty);
        assertEquals(Arrays.asList("x", "y"), odd.args);
        assertNull(SshProcesses.parse("", ""));
    }

    @Test
    public void unreadableProcessesAreSkipped() throws IOException {
        proc.newFolder("55");
        proc.newFolder("self");
        Map<Integer, SshProcesses.Proc> table = SshProcesses.readTable(proc.getRoot());
        assertTrue(table.isEmpty());
    }

    private static String destination(String line) {
        return SshProcesses.destination(Arrays.asList(line.split(" ")));
    }

    private static String[] concat(String first, String... rest) {
        List<String> all = new ArrayList<>(Collections.singletonList(first));
        all.addAll(Arrays.asList(rest));
        return all.toArray(new String[0]);
    }
}
