package com.termux.boot;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class BootReceiverTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void bootScriptsUsePerNameConfigPrecedenceWithoutDuplicates() throws IOException {
        File home = temporaryFolder.newFolder("home");
        File canonical = new File(home, ".config/termuxpp/boot");
        File legacyXdg = new File(home, ".config/termux/boot");
        File legacy = new File(home, ".termux/boot");
        assertTrue(canonical.mkdirs());
        assertTrue(legacyXdg.mkdirs());
        assertTrue(legacy.mkdirs());

        File canonicalDuplicate = new File(canonical, "same-name");
        File xdgDuplicate = new File(legacyXdg, "same-name");
        File legacyDuplicate = new File(legacy, "same-name");
        File legacyOnly = new File(legacy, "legacy-only");
        assertTrue(canonicalDuplicate.createNewFile());
        assertTrue(xdgDuplicate.createNewFile());
        assertTrue(legacyDuplicate.createNewFile());
        assertTrue(legacyOnly.createNewFile());

        List<File> scripts = BootReceiver.getBootScripts(home.getAbsolutePath());

        assertEquals(2, scripts.size());
        assertEquals("legacy-only", scripts.get(0).getName());
        assertEquals(legacyOnly.getCanonicalFile(), scripts.get(0).getCanonicalFile());
        assertEquals("same-name", scripts.get(1).getName());
        assertEquals(canonicalDuplicate.getCanonicalFile(), scripts.get(1).getCanonicalFile());
    }

    @Test
    public void metadataAndHiddenFilesAreNotScripts() throws IOException {
        File home = temporaryFolder.newFolder("home");
        File boot = new File(home, ".config/termuxpp/boot");
        assertTrue(boot.mkdirs());
        assertTrue(new File(boot, "run.sh").createNewFile());
        assertTrue(new File(boot, ".run.sh.swp").createNewFile());
        Files.write(new File(boot, BootScripts.METADATA).toPath(),
            "run.sh:\n  environment: android\n".getBytes(StandardCharsets.UTF_8));

        List<File> scripts = BootScripts.list(home.getAbsolutePath());

        assertEquals(1, scripts.size());
        assertEquals("run.sh", scripts.get(0).getName());
        assertEquals(BootScripts.Environment.ANDROID, BootScripts.environment(scripts.get(0)));
        assertEquals(scripts.get(0), BootScripts.find(home.getAbsolutePath(), "run.sh"));
    }

    @Test
    public void environmentDefaultsToTermux() throws IOException {
        File boot = temporaryFolder.newFolder("boot");
        File script = new File(boot, "other.sh");
        assertTrue(script.createNewFile());
        assertEquals(BootScripts.Environment.TERMUX, BootScripts.environment(script));
        Files.write(new File(boot, BootScripts.METADATA).toPath(), "[invalid".getBytes(StandardCharsets.UTF_8));
        assertEquals(BootScripts.Environment.TERMUX, BootScripts.environment(script));
        Files.write(new File(boot, BootScripts.METADATA).toPath(),
            "other.sh: {environment: system}\n".getBytes(StandardCharsets.UTF_8));
        assertEquals(BootScripts.Environment.ANDROID, BootScripts.environment(script));
    }

    @Test
    public void wrapperLogsOutputAndExitStatusAndKeepsThePreviousRun() throws Exception {
        File script = temporaryFolder.newFile("fail.sh");
        Files.write(script.toPath(), "#!/bin/sh\necho out; echo err >&2; exit 3\n".getBytes(StandardCharsets.UTF_8));
        assertTrue(script.setExecutable(true));
        File log = new File(temporaryFolder.getRoot(), "state/termuxpp/boot/fail.sh.log");

        assertNull(BootScripts.exitStatus(log));
        for (int run = 0; run < 2; run++) {
            List<String> command = new ArrayList<>();
            command.add("sh");
            command.addAll(BootScripts.arguments(script, BootScripts.Environment.ANDROID, log));
            Process process = new ProcessBuilder(command).start();
            assertEquals(3, process.waitFor());
        }

        String text = new String(Files.readAllBytes(log.toPath()), StandardCharsets.UTF_8);
        assertTrue(text, text.startsWith("== "));
        assertTrue(text, text.contains("(android environment)"));
        assertTrue(text, text.contains("out\nerr\n"));
        assertEquals(Integer.valueOf(3), BootScripts.exitStatus(log));
        assertTrue(new File(log.getPath() + ".1").isFile());
    }

    @Test
    public void secondRunWhileTheFirstRunsIsSkippedAndKeepsItsLog() throws Exception {
        File script = temporaryFolder.newFile("slow.sh");
        Files.write(script.toPath(), "#!/bin/sh\necho start; sleep 2; echo done\n".getBytes(StandardCharsets.UTF_8));
        assertTrue(script.setExecutable(true));
        File log = new File(temporaryFolder.getRoot(), "state/termuxpp/boot/slow.sh.log");
        List<String> command = new ArrayList<>();
        command.add("sh");
        command.addAll(BootScripts.arguments(script, BootScripts.Environment.ANDROID, log));

        Process first = new ProcessBuilder(command).start();
        for (int i = 0; i < 50 && !BootScripts.tail(log, 0, 4096).contains("start"); i++) Thread.sleep(100);
        Process second = new ProcessBuilder(command).start();
        assertEquals(0, second.waitFor());
        assertEquals(0, first.waitFor());

        String text = new String(Files.readAllBytes(log.toPath()), StandardCharsets.UTF_8);
        assertTrue(text, text.contains("start\n"));
        assertTrue(text, text.contains("skipped another run"));
        assertTrue(text, text.contains("done\n"));
        assertFalse(new File(log.getPath() + ".1").exists());
        assertEquals(Integer.valueOf(0), BootScripts.exitStatus(log));
    }

    @Test
    public void skippedRunAfterTheExitStatusKeepsIt() throws IOException {
        File log = temporaryFolder.newFile("skipped.log");
        Files.write(log.toPath(), ("== a boot x: /s (android environment)\n== b exit status 4\n"
            + "== c skipped another run: PID 7 still runs\n").getBytes(StandardCharsets.UTF_8));
        assertEquals(Integer.valueOf(4), BootScripts.exitStatus(log));
    }

    @Test
    public void runningLogHasNoExitStatus() throws IOException {
        File log = temporaryFolder.newFile("running.log");
        Files.write(log.toPath(), "== 2026-12-15 boot x: /s (termux environment)\nworking\n".getBytes(StandardCharsets.UTF_8));
        assertEquals(Integer.valueOf(-1), BootScripts.exitStatus(log));
        assertEquals("working\n", BootScripts.tail(log, 0, 8));
    }
}
