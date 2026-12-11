package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TermuxNixSetupTest {

    @Test
    public void progressEventsBecomeDialogUpdates() {
        TermuxNixSetup.Tracker tracker = new TermuxNixSetup.Tracker();
        assertEquals(TermuxNixSetup.Status.Stage.EXTRACT, tracker.accept("{\"event\":\"extract\"}").stage);
        assertEquals(TermuxNixSetup.Status.Stage.PREPARED, tracker.accept("{\"event\":\"prepared\"}").stage);

        TermuxNixSetup.Status pkg = tracker.accept(
            "{\"event\":\"package\",\"index\":3,\"total\":13,\"name\":\"coreutils-9.12\"}");
        assertEquals(TermuxNixSetup.Status.Stage.PACKAGE, pkg.stage);
        assertEquals(3, pkg.index);
        assertEquals(13, pkg.total);
        assertEquals("coreutils-9.12", pkg.name);
        assertNull(pkg.detail);

        TermuxNixSetup.Status copy = tracker.accept("{\"event\":\"copy\",\"name\":\"gmp-6.3.0\"}");
        assertEquals(3, copy.index);
        assertEquals("coreutils-9.12", copy.name);
        assertEquals("gmp-6.3.0", copy.detail);

        assertEquals(TermuxNixSetup.Status.Stage.CHECK, tracker.accept("{\"event\":\"check\"}").stage);
        assertEquals(TermuxNixSetup.Status.Stage.READY, tracker.accept("{\"event\":\"ready\",\"runtime\":\"/r\"}").stage);
    }

    @Test
    public void archiveEventsAskAndReport() {
        assertTrue(TermuxNixSetup.isPassphraseRequest("{\"event\":\"passphrase\",\"retry\":false}"));
        assertFalse(TermuxNixSetup.isRetry("{\"event\":\"passphrase\",\"retry\":false}"));
        assertTrue(TermuxNixSetup.isRetry("{\"event\":\"passphrase\",\"retry\":true}"));
        assertFalse(TermuxNixSetup.isPassphraseRequest("{\"event\":\"extract\"}"));
        assertFalse(TermuxNixSetup.isPassphraseRequest("passphrase"));
        TermuxNixSetup.Tracker tracker = new TermuxNixSetup.Tracker();
        assertEquals(TermuxNixSetup.Status.Stage.ARCHIVE, tracker.accept("{\"event\":\"archive\"}").stage);
        TermuxNixSetup.Status found = tracker.accept("{\"event\":\"archive_found\",\"path\":\"/sdcard/x/px5.nixpp\"}");
        assertEquals(TermuxNixSetup.Status.Stage.ARCHIVE_FOUND, found.stage);
        assertEquals("/sdcard/x/px5.nixpp", found.name);
        TermuxNixSetup.Status ready = tracker.accept(
            "{\"event\":\"archive_ready\",\"path\":\"/sdcard/x/px5.nixpp\",\"host\":\"px5\",\"user\":\"pschmitt\"}");
        assertEquals(TermuxNixSetup.Status.Stage.ARCHIVE_READY, ready.stage);
        assertEquals("pschmitt@px5", ready.detail);
    }

    @Test
    public void systemInstallReportsStagesAndCountsCopies() {
        TermuxNixSetup.Tracker tracker = new TermuxNixSetup.Tracker(true);
        TermuxNixSetup.Status start = tracker.accept("{\"event\":\"system\",\"stage\":\"start\",\"detail\":\"pschmitt@px5\"}");
        assertEquals(TermuxNixSetup.Status.Stage.SYSTEM, start.stage);
        assertEquals("start", start.name);
        assertEquals("pschmitt@px5", start.detail);
        assertNull(tracker.accept("{\"event\":\"system_paths\",\"total\":1500}"));
        TermuxNixSetup.Status copy = tracker.accept(
            "copying path '/nix/store/0123456789abcdfghijklmnpqrsvwxyz-hello-2.12' from 'file:///x'...");
        assertEquals("copying", copy.name);
        assertEquals("hello-2.12", copy.detail);
        assertEquals(1, copy.index);
        assertEquals(1500, copy.total);
        assertEquals(2, tracker.accept("{\"event\":\"copy\",\"name\":\"bash\"}").index);
        TermuxNixSetup.Status done = tracker.accept("{\"event\":\"system\",\"stage\":\"done\",\"detail\":null}");
        assertEquals("done", done.name);
        assertNull(done.detail);
        assertNull(tracker.accept("some other output"));
    }

    @Test
    public void otherLinesLeaveTheDialogAlone() {
        TermuxNixSetup.Tracker tracker = new TermuxNixSetup.Tracker();
        assertNull(tracker.accept("not json"));
        assertNull(tracker.accept("{\"event\":\"log\",\"line\":\"warning\"}"));
        // A copy before any package has no package to belong to.
        assertNull(tracker.accept("{\"event\":\"copy\",\"name\":\"x\"}"));
    }
}
