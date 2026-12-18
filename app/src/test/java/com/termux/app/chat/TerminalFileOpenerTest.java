package com.termux.app.chat;

import org.junit.Assert;
import org.junit.Test;

public class TerminalFileOpenerTest {
    @Test
    public void hostsMatchIgnoringCaseAndDomain() {
        Assert.assertTrue(TerminalFileOpener.sameHost("box", "box"));
        Assert.assertTrue(TerminalFileOpener.sameHost("Box", "box"));
        Assert.assertTrue(TerminalFileOpener.sameHost("box.example.org", "box"));
        Assert.assertTrue(TerminalFileOpener.sameHost("box", "BOX.lan"));
    }

    @Test
    public void otherOrMissingHostsDoNotMatch() {
        Assert.assertFalse(TerminalFileOpener.sameHost("box", "box2"));
        Assert.assertFalse(TerminalFileOpener.sameHost("box", "other.box"));
        Assert.assertFalse(TerminalFileOpener.sameHost("box", null));
        Assert.assertFalse(TerminalFileOpener.sameHost("", ""));
        Assert.assertFalse(TerminalFileOpener.sameHost(null, "box"));
    }
}
