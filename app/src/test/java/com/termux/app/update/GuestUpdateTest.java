package com.termux.app.update;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

@RunWith(RobolectricTestRunner.class)
public class GuestUpdateTest {

    private static final String SYSTEM = "abcdefg0123456789abcdefg01234567-termuxpp-system-phone";

    @Rule public final TemporaryFolder folder = new TemporaryFolder();
    private File runtime;
    private File home;
    private File proc;

    @Before
    public void setUp() throws Exception {
        runtime = folder.newFolder("runtime");
        proc = folder.newFolder("proc");
        home = new File(runtime, "root/home/user");
        write(new File(runtime, "current-system"), SYSTEM + "\n");
        config("{\"flake\":\"f\",\"host\":\"phone\",\"cache\":{},\"lease\":{}}");
    }

    private static void write(File file, String text) throws Exception {
        Files.createDirectories(file.getParentFile().toPath());
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private void config(String json) throws Exception {
        write(new File(runtime, "root/nix/store/" + SYSTEM + "/etc/nixpp/upgrade.json"), json);
    }

    private File log(String text) throws Exception {
        File log = new File(home, ".local/state/nixpp/upgrade.log");
        write(log, text);
        return log;
    }

    private void lockedBy(String cmdline) throws Exception {
        write(new File(runtime, "system-upgrade.lock"), "4242\n");
        write(new File(proc, "4242/cmdline"), cmdline);
    }

    private GuestUpdate.State read(boolean starting, String failure, long failedAt) {
        return GuestUpdate.read(runtime, home, proc, starting, failure, failedAt);
    }

    @Test
    public void withoutAGuestSystemThereIsNothingToUpdate() throws Exception {
        Assert.assertFalse(GuestUpdate.read(runtime, null, proc, false, null, 0).installed);
        write(new File(runtime, "current-system"), "\n");
        Assert.assertFalse(read(false, null, 0).installed);
    }

    @Test
    public void theGenerationsConfigurationDecidesWhatIsOffered() throws Exception {
        GuestUpdate.State state = read(false, null, 0);
        Assert.assertTrue(state.installed && state.canInstallPublished && state.canBuild);
        Assert.assertEquals("abcdefg", state.generation);
        Assert.assertEquals(GuestUpdate.Phase.IDLE, state.phase);

        config("{\"flake\":\"f\",\"host\":\"phone\",\"cache\":null}");
        state = read(false, null, 0);
        Assert.assertFalse(state.canInstallPublished || state.canBuild);
    }

    @Test
    public void aRunningUpgradeShowsItsLastLogLine() throws Exception {
        lockedBy("/bin/nixpp\0upgrade\0");
        log("one\n\u001b[1mcopying\u001b[0m the system\r\n\n");
        GuestUpdate.State state = read(false, null, 0);
        Assert.assertEquals(GuestUpdate.Phase.RUNNING, state.phase);
        Assert.assertEquals("copying the system", state.detail);
        log(":: verified cache pin selects /nix/store/" + SYSTEM + "\n");
        Assert.assertEquals("verified cache pin selects termuxpp-system-phone", read(false, null, 0).detail);
    }

    @Test
    public void aReusedProcessIdIsNotARunningUpgrade() throws Exception {
        lockedBy("/bin/zsh\0");
        log(":: done, switched to x\n");
        Assert.assertEquals(GuestUpdate.Phase.DONE, read(false, null, 0).phase);
    }

    @Test
    public void theLogsLastLineIsTheOutcome() throws Exception {
        log("copying\n:: failed: no pin\n");
        GuestUpdate.State state = read(false, null, 0);
        Assert.assertEquals(GuestUpdate.Phase.FAILED, state.phase);
        Assert.assertEquals("no pin", state.detail);
        // Killed: no outcome line.
        log("copying\n");
        Assert.assertEquals(GuestUpdate.Phase.FAILED, read(false, null, 0).phase);
    }

    @Test
    public void aStartHidesThePreviousOutcome() throws Exception {
        log(":: failed: no pin\n");
        GuestUpdate.State state = read(true, null, 0);
        Assert.assertEquals(GuestUpdate.Phase.RUNNING, state.phase);
        Assert.assertEquals("", state.detail);
    }

    @Test
    public void aFailureBeforeTheLogShowsUntilANewerUpgrade() throws Exception {
        File log = log(":: done, switched to x\n");
        Assert.assertTrue(log.setLastModified(1_000_000));
        GuestUpdate.State state = read(false, "cannot enter the guest", 2_000_000);
        Assert.assertEquals(GuestUpdate.Phase.FAILED, state.phase);
        Assert.assertEquals("cannot enter the guest", state.detail);
        Assert.assertTrue(log.setLastModified(3_000_000));
        Assert.assertEquals(GuestUpdate.Phase.DONE, read(false, "cannot enter the guest", 2_000_000).phase);
    }

    @Test
    public void theCommandRunsNixppInTheGuest() {
        Assert.assertEquals(Arrays.asList("login", "--user", "me", "--", "nixpp", "upgrade"),
            GuestUpdate.upgradeArguments("me", GuestUpdate.Source.PUBLISHED));
        Assert.assertEquals(Arrays.asList("login", "--user", "me", "--", "nixpp", "upgrade", "--rworker"),
            GuestUpdate.upgradeArguments("me", GuestUpdate.Source.BUILD));
    }
}
