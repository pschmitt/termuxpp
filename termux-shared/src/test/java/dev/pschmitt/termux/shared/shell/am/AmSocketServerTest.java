package dev.pschmitt.termux.shared.shell.am;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AmSocketServerTest {
    private static final String[] START = {"start", "-a", "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"};

    @Test
    public void backgroundStartWithoutOverlayIsDenied() {
        assertTrue(AmSocketServer.isBackgroundStartDenied(START, true, false, false));
        assertTrue(AmSocketServer.isBackgroundStartDenied(new String[]{"startservice"}, true, false, false));
    }

    @Test
    public void visibleActivityAllowsStartWithoutOverlay() {
        // A session on a secondary or virtual display still counts as visible.
        assertFalse(AmSocketServer.isBackgroundStartDenied(START, true, false, true));
    }

    @Test
    public void overlayPermissionOrDisabledCheckAllowsStart() {
        assertFalse(AmSocketServer.isBackgroundStartDenied(START, true, true, false));
        assertFalse(AmSocketServer.isBackgroundStartDenied(START, false, false, false));
    }

    @Test
    public void otherCommandsAreNeverDenied() {
        assertFalse(AmSocketServer.isBackgroundStartDenied(new String[]{"broadcast", "-a", "x"}, true, false, false));
        assertFalse(AmSocketServer.isBackgroundStartDenied(new String[0], true, false, false));
    }
}
