package dev.pschmitt.termux.shared.termux.settings.properties;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class StartupSettingsTest {

    @Test
    public void startupViewDefaultsToTerminalAndAcceptsChat() {
        String key = TermuxPropertyConstants.KEY_STARTUP_VIEW;
        assertEquals(TermuxPropertyConstants.STARTUP_VIEW_TERMINAL,
            TermuxSharedProperties.getInternalTermuxPropertyValueFromValue(null, key, null));
        assertEquals(TermuxPropertyConstants.STARTUP_VIEW_TERMINAL,
            TermuxSharedProperties.getInternalTermuxPropertyValueFromValue(null, key, "bogus"));
        assertEquals(TermuxPropertyConstants.STARTUP_VIEW_CHAT,
            TermuxSharedProperties.getInternalTermuxPropertyValueFromValue(null, key, " Chat "));
    }

    @Test
    public void onlyPlainHostNamesAreSafeForSsh() {
        assertTrue(TermuxSharedProperties.isSafeSshHost("fnuc"));
        assertTrue(TermuxSharedProperties.isSafeSshHost("rofl-wiit-01"));
        assertTrue(TermuxSharedProperties.isSafeSshHost("user@host.example.com"));
        assertFalse(TermuxSharedProperties.isSafeSshHost(null));
        assertFalse(TermuxSharedProperties.isSafeSshHost(""));
        assertFalse(TermuxSharedProperties.isSafeSshHost("-oProxyCommand=x"));
        assertFalse(TermuxSharedProperties.isSafeSshHost("host; rm -rf ~"));
        assertFalse(TermuxSharedProperties.isSafeSshHost("a b"));
    }

    @Test
    public void startupSettingsAreKnownProperties() {
        assertTrue(TermuxPropertyConstants.TERMUX_APP_PROPERTIES_LIST.contains(TermuxPropertyConstants.KEY_STARTUP_VIEW));
        assertTrue(TermuxPropertyConstants.TERMUX_APP_PROPERTIES_LIST.contains(TermuxPropertyConstants.KEY_AUTO_SSH));
    }
}
