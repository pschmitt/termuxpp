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
        assertTrue(TermuxPropertyConstants.TERMUX_APP_PROPERTIES_LIST.contains(TermuxPropertyConstants.KEY_SESSION_BOOKMARKS));
        assertTrue(TermuxPropertyConstants.TERMUX_APP_PROPERTIES_LIST.contains(TermuxPropertyConstants.KEY_CHAT_CONNECT_COMMAND));
    }

    @Test
    public void bookmarksTakeHostsCommandsAndAutostart() {
        java.util.List<TermuxSharedProperties.SessionBookmark> list = TermuxSharedProperties.parseSessionBookmarks(
            "[\"gk4\", {\"name\": \"fnuc\", \"command\": \"ssh::tmux fnuc\", \"host\": \"fnuc\", \"autostart\": true},"
                + " {\"host\": \"rw1\", \"autostart\": true}, {\"name\": \"htop\", \"command\": \"htop\"},"
                + " {\"host\": \"bad; rm\"}, {\"name\": \"empty\"}]", "ssh::tmux {host}");
        assertEquals(4, list.size());
        assertEquals("gk4", list.get(0).name);
        assertEquals("ssh::tmux gk4", list.get(0).command);
        assertFalse(list.get(0).autostart);
        assertEquals("fnuc", list.get(1).host);
        assertEquals("ssh::tmux fnuc", list.get(1).command);
        assertTrue(list.get(1).autostart);
        assertEquals("rw1", list.get(2).name);
        assertEquals("ssh::tmux rw1", list.get(2).command);
        assertEquals("htop", list.get(3).command);
        assertEquals(null, list.get(3).host);
        assertTrue(TermuxSharedProperties.parseSessionBookmarks("not json", "ssh {host}").isEmpty());
        assertEquals("ssh fnuc", TermuxSharedProperties.connectCommand("ssh", "fnuc"));
    }

    @Test
    public void bookmarksTakeIconAndColor() {
        java.util.List<TermuxSharedProperties.SessionBookmark> list = TermuxSharedProperties.parseSessionBookmarks(
            "[{\"host\": \"fnuc\", \"icon\": \"tmux\", \"color\": \"#af87ff\"},"
                + " {\"host\": \"gk4\", \"color\": \"purple\"}]", "ssh {host}");
        assertEquals("tmux", list.get(0).icon);
        assertEquals(Integer.valueOf(0xFFAF87FF), list.get(0).color);
        assertEquals(null, list.get(1).icon);
        assertEquals(null, list.get(1).color);
        assertEquals(Integer.valueOf(0x80112233), TermuxSharedProperties.parseBookmarkColor("80112233"));
    }
}
