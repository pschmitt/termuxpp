package dev.pschmitt.termux.shared.termux.settings.properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class SidebarSettingTest {
    private static Object parse(String value) {
        return TermuxSharedProperties.getInternalTermuxPropertyValueFromValue(null,
            TermuxPropertyConstants.KEY_CHAT_SIDEBAR_LEFT, value);
    }

    @Test
    public void parsesValuesAndFormerNames() {
        assertEquals("rail", parse(" Rail "));
        assertEquals("conversations", parse("conversations"));
        assertEquals("off", parse("none"));
        assertNull(parse("default"));
        assertNull(parse(null));
    }

    @Test
    public void leftIsAListAndRightIsOffByDefault() {
        for (boolean chat : new boolean[] {false, true}) {
            assertEquals("list", TermuxSharedProperties.resolveSidebar(null, chat, false, false));
            assertEquals("off", TermuxSharedProperties.resolveSidebar(null, chat, true, false));
        }
    }

    @Test
    public void formerRightSwitchKeepsTheClassicSidebarInTheTerminalOnly() {
        assertEquals("classic", TermuxSharedProperties.resolveSidebar(null, false, true, true));
        assertEquals("off", TermuxSharedProperties.resolveSidebar(null, true, true, true));
        assertEquals("off", TermuxSharedProperties.resolveSidebar("off", false, true, true));
        assertEquals("list", TermuxSharedProperties.resolveSidebar(null, false, false, true));
    }

    @Test
    public void conversationsIsForTheChatViewOnly() {
        assertEquals("conversations", TermuxSharedProperties.resolveSidebar("conversations", true, true, false));
        assertEquals("list", TermuxSharedProperties.resolveSidebar("conversations", false, false, false));
    }
}
