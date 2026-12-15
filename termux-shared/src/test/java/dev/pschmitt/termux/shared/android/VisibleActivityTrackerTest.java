package dev.pschmitt.termux.shared.android;

import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class VisibleActivityTrackerTest {
    @Before
    public void reset() {
        VisibleActivityTracker.reset();
    }

    @Test
    public void visibleWhileAnyActivityIsStarted() {
        assertFalse(VisibleActivityTracker.hasVisibleActivity());
        VisibleActivityTracker.onStarted();
        VisibleActivityTracker.onStarted();
        VisibleActivityTracker.onStopped();
        assertTrue(VisibleActivityTracker.hasVisibleActivity());
        VisibleActivityTracker.onStopped();
        assertFalse(VisibleActivityTracker.hasVisibleActivity());
    }

    @Test
    public void strayStopDoesNotGoNegative() {
        VisibleActivityTracker.onStopped();
        VisibleActivityTracker.onStarted();
        assertTrue(VisibleActivityTracker.hasVisibleActivity());
    }
}
