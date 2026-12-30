package com.termux.app.settings;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.text.InputType;

import dev.pschmitt.termux.shared.termux.TermuxConstants;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxSharedProperties;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;

// Robolectric because ExtraKeysInfo needs android.text.TextUtils, which the plain JVM stubs out.
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class PropertyInputSpecTest {

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private static void valid(String key, String... values) {
        for (String value : values) assertNull(key + "=" + value, PropertyInputSpec.validationError(key, value));
    }

    private static void invalid(String key, String... values) {
        for (String value : values) {
            String error = PropertyInputSpec.validationError(key, value);
            assertNotNull(key + "=" + value + " should be rejected", error);
            assertFalse(error.isEmpty());
        }
    }

    @Test
    public void multiFingerSwipesUseTheRegularActionAndPayloadValidation() {
        for (int fingers : new int[]{2, 3}) {
            for (String direction : new String[]{"up", "down", "left", "right"}) {
                String prefix = "terminal-" + fingers + "-finger-swipe-" + direction;
                valid(prefix + "-action", "none", "open-sidebar", "send-keys", "run-command");
                invalid(prefix + "-action", "not-an-action");
                valid(prefix + "-keys", "CTRL l", "ESC");
                invalid(prefix + "-keys", "CTRL");
                valid(prefix + "-command", "printf hello");
            }
        }
    }

    @Test
    public void everyPropertyHasHelp() {
        for (String key : TermuxPropertyConstants.TERMUX_APP_PROPERTIES_LIST) {
            String help = PropertyInputSpec.help(key);
            assertFalse(key + " has no help", help.trim().isEmpty());
            assertTrue(key + " help is too short: " + help, help.length() > 30);
        }
    }

    @Test
    public void helpMentionsDefaultsAndRanges() {
        assertTrue(PropertyInputSpec.help("terminal-transcript-rows").contains("100 to 50000"));
        assertTrue(PropertyInputSpec.help("terminal-transcript-rows").contains("Default: 2000"));
        assertTrue(PropertyInputSpec.help("terminal-cursor-blink-rate").contains("100 to 2000"));
        assertTrue(PropertyInputSpec.help("terminal-cursor-blink-rate").contains("0"));
        assertTrue(PropertyInputSpec.help("terminal-toolbar-height").contains("0.4 to 3"));
        assertTrue(PropertyInputSpec.help("extra-keys-button-corner-radius").contains("32"));
        assertTrue(PropertyInputSpec.help("night-mode").contains("system"));
        assertTrue(PropertyInputSpec.help("fullscreen").contains("Default: false"));
        assertTrue(PropertyInputSpec.help("extra-keys-text-all-caps").contains("Default: true"));
        assertTrue(PropertyInputSpec.help("extra-keys-compact").contains("Default: false"));
        assertTrue(PropertyInputSpec.help("extra-keys-auto-hide").contains("Default: false"));
        // Inverted settings are described the way config.yaml names them: share-target defaults to true.
        assertTrue(PropertyInputSpec.help("disable-file-share-receiver").contains("Default: true"));
        assertTrue(PropertyInputSpec.help("terminal-single-tap-action").contains("gestures.tap.single.keys"));
        assertTrue(PropertyInputSpec.help("extra-keys-style").contains("arrows-only"));
        assertTrue(PropertyInputSpec.help("volume-keys").contains("virtual"));
    }

    @Test
    public void compactRowsAcceptBooleansAndCustom() {
        String compact = TermuxPropertyConstants.KEY_EXTRA_KEYS_COMPACT;
        assertNull(PropertyInputSpec.validationError(compact, "true"));
        assertNull(PropertyInputSpec.validationError(compact, "false"));
        assertNull(PropertyInputSpec.validationError(compact, "custom"));
        assertNotNull(PropertyInputSpec.validationError(compact, "tiny"));
        assertArrayEquals(new String[] {"false", "true", "custom"}, PropertyInputSpec.choices(compact));

        String rowHeight = TermuxPropertyConstants.KEY_EXTRA_KEYS_ROW_HEIGHT;
        assertNull(PropertyInputSpec.validationError(rowHeight, "24"));
        assertNotNull(PropertyInputSpec.validationError(rowHeight, "8"));
        assertNotNull(PropertyInputSpec.validationError(rowHeight, "500"));
        assertNotNull(PropertyInputSpec.validationError(rowHeight, "24.5"));
        assertEquals(InputType.TYPE_CLASS_NUMBER, PropertyInputSpec.inputType(rowHeight));
        assertTrue(PropertyInputSpec.help(rowHeight).contains("16 to 120"));
    }

    @Test
    public void shortcutsTakeCtrlShiftLetters() {
        String key = TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION;
        assertNull(PropertyInputSpec.validationError(key, "ctrl+shift+t"));
        assertNull(PropertyInputSpec.validationError(key, "Ctrl + Shift + T"));
        assertNotNull(PropertyInputSpec.validationError(key, "ctrl+shift+1"));
        assertNotNull(PropertyInputSpec.validationError(key, "shift+t"));
        assertTrue(PropertyInputSpec.help(key).contains("Default: ctrl+shift+t"));
    }

    @Test
    public void pickerFullscreenOverrides() {
        for (String key : TermuxPropertyConstants.PICKER_FULLSCREEN_OVERRIDES) {
            assertArrayEquals(new String[] {"true", "false"}, PropertyInputSpec.choices(key));
            assertNull(PropertyInputSpec.validationError(key, "true"));
            assertNotNull(PropertyInputSpec.validationError(key, "maybe"));
        }
        assertTrue(PropertyInputSpec.help(TermuxPropertyConstants.KEY_PICKER_FULLSCREEN).contains("Default: false"));
    }

    @Test
    public void extraKeysHideAfter() {
        String key = TermuxPropertyConstants.KEY_EXTRA_KEYS_HIDE_AFTER;
        assertNull(PropertyInputSpec.validationError(key, "5"));
        assertNull(PropertyInputSpec.validationError(key, "300"));
        assertNotNull(PropertyInputSpec.validationError(key, "0"));
        assertNotNull(PropertyInputSpec.validationError(key, "301"));
        assertNotNull(PropertyInputSpec.validationError(key, "2.5"));
        assertEquals(InputType.TYPE_CLASS_NUMBER, PropertyInputSpec.inputType(key));
        assertTrue(PropertyInputSpec.help(key).contains("1 to 300"));
        assertEquals(10, TermuxSharedProperties.getExtraKeysHideAfterInternalPropertyValueFromValue(" 10 "));
        assertEquals(0, TermuxSharedProperties.getExtraKeysHideAfterInternalPropertyValueFromValue("0"));
        assertEquals(0, TermuxSharedProperties.getExtraKeysHideAfterInternalPropertyValueFromValue(null));
    }

    @Test
    public void extraKeysFontWeight() {
        String weight = TermuxPropertyConstants.KEY_EXTRA_KEYS_FONT_WEIGHT;
        assertNull(PropertyInputSpec.validationError(weight, "500"));
        assertNotNull(PropertyInputSpec.validationError(weight, "50"));
        assertNotNull(PropertyInputSpec.validationError(weight, "1000"));
        assertNotNull(PropertyInputSpec.validationError(weight, "bold"));
        assertEquals(InputType.TYPE_CLASS_NUMBER, PropertyInputSpec.inputType(weight));
        assertTrue(PropertyInputSpec.help(weight).contains("100 to 900"));
        assertEquals(500, TermuxSharedProperties.getExtraKeysFontWeightInternalPropertyValueFromValue(" 500 "));
        assertEquals(0, TermuxSharedProperties.getExtraKeysFontWeightInternalPropertyValueFromValue("1000"));
        assertEquals(0, TermuxSharedProperties.getExtraKeysFontWeightInternalPropertyValueFromValue(null));
    }

    @Test
    public void extraKeysRowHeightFollowsCompactMode() {
        float normal = TermuxPropertyConstants.EXTRA_KEYS_DEFAULT_ROW_HEIGHT_DP;
        assertEquals(normal, TermuxSharedProperties.getExtraKeysRowHeightDp(null, null, null), 0.001f);
        assertEquals(normal * 2, TermuxSharedProperties.getExtraKeysRowHeightDp("2", "false", "50"), 0.001f);
        assertEquals(normal * 0.75f, TermuxSharedProperties.getExtraKeysRowHeightDp(null, "true", null), 0.001f);
        // Custom ignores the toolbar height; an invalid row height falls back to the default.
        assertEquals(50, TermuxSharedProperties.getExtraKeysRowHeightDp("2", "custom", "50"), 0.001f);
        assertEquals(TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_ROW_HEIGHT,
            TermuxSharedProperties.getExtraKeysRowHeightDp(null, "CUSTOM", "5"), 0.001f);
        assertEquals("false", TermuxSharedProperties.getExtraKeysCompactInternalPropertyValueFromValue("bogus"));
    }

    @Test
    public void helpOfUnknownKeyIsEmpty() {
        assertEquals("", PropertyInputSpec.help("nope"));
        assertEquals("", PropertyInputSpec.help(null));
    }

    @Test
    public void emptyAndNullResetEveryProperty() {
        for (String key : TermuxPropertyConstants.TERMUX_APP_PROPERTIES_LIST) {
            assertNull(key, PropertyInputSpec.validationError(key, null));
            assertNull(key, PropertyInputSpec.validationError(key, ""));
        }
    }

    @Test
    public void unknownPropertyIsRejected() {
        invalid("nope", "1");
        assertNotNull(PropertyInputSpec.validationError(null, "1"));
    }

    @Test
    public void booleans() {
        for (String key : TermuxPropertyConstants.TERMUX_DEFAULT_FALSE_BOOLEAN_BEHAVIOUR_PROPERTIES_LIST) {
            valid(key, "true", "false", "TRUE", "False");
            invalid(key, "yes", "1", "on", " true", "true ");
        }
        for (String key : TermuxPropertyConstants.TERMUX_DEFAULT_TRUE_BOOLEAN_BEHAVIOUR_PROPERTIES_LIST) {
            valid(key, "true", "false");
            invalid(key, "no");
        }
        valid(TermuxConstants.PROP_ALLOW_EXTERNAL_APPS, "true");
    }

    @Test
    public void enums() {
        valid("bell-character", "vibrate", "beep", "ignore", "BEEP");
        invalid("bell-character", "silent", "1");
        valid("terminal-cursor-style", "block", "underline", "bar");
        invalid("terminal-cursor-style", "line");
        valid("back-key", "back", "escape");
        invalid("back-key", "home");
        valid("night-mode", "true", "false", "system");
        invalid("night-mode", "auto");
        valid("soft-keyboard-toggle-behaviour", "show/hide", "enable/disable");
        invalid("soft-keyboard-toggle-behaviour", "show", "enable-disable");
        valid(TermuxPropertyConstants.KEY_GESTURE_FEEDBACK_STYLE, "soft-flash", "touch-ripples",
            "edge-glow", "light-sweep", "touch-bloom", "corner-brackets", "SOFT-FLASH");
        invalid(TermuxPropertyConstants.KEY_GESTURE_FEEDBACK_STYLE, "sparkles");
        valid("volume-keys", "virtual", "volume");
        invalid("volume-keys", "mute");
        valid(TermuxPropertyConstants.KEY_GESTURE_COMMAND_CONTEXT, "session", "nix", "outer");
        valid(TermuxPropertyConstants.KEY_TERMINAL_TRIPLE_TAP_FOCUS_TITLE, "^tmux(:[^@]+)?@server\\b");
        invalid(TermuxPropertyConstants.KEY_TERMINAL_TRIPLE_TAP_FOCUS_TITLE, "[");
        invalid(TermuxPropertyConstants.KEY_GESTURE_COMMAND_CONTEXT, "native", "guest");
        valid(TermuxPropertyConstants.KEY_TERMINAL_DOUBLE_TAP_ACTION, "run-command");
        invalid(TermuxPropertyConstants.KEY_VOLUME_UP_ACTION, "run-command");
        invalid(TermuxPropertyConstants.KEY_TERMINAL_DOUBLE_TAP_COMMAND, "  ", "\t");
    }

    @Test
    public void gestureCommandContextIsOfferedInSettings() {
        assertArrayEquals(new String[] {"session", "nix", "outer"},
            PropertyInputSpec.choices(TermuxPropertyConstants.KEY_GESTURE_COMMAND_CONTEXT));
        assertTrue(PropertyInputSpec.help(TermuxPropertyConstants.KEY_TERMINAL_DOUBLE_TAP_COMMAND)
            .contains("new visible terminal session"));
    }

    @Test
    public void wholeNumbers() {
        valid("terminal-margin-horizontal", "0", "3", "100");
        invalid("terminal-margin-horizontal", "-1", "101", "3.5", "abc", "1 ", " 1");
        valid("terminal-margin-vertical", "0", "100");
        invalid("terminal-margin-vertical", "101", "-1");
        valid("terminal-transcript-rows", "100", "2000", "50000");
        invalid("terminal-transcript-rows", "99", "50001", "0", "-5");
        valid("delete-tmpdir-files-older-than-x-days-on-exit", "-1", "0", "3", "100000");
        invalid("delete-tmpdir-files-older-than-x-days-on-exit", "-2", "100001", "1.5", "x");
    }

    @Test
    public void cursorBlinkRateAllowsZeroForOff() {
        valid("terminal-cursor-blink-rate", "0", "100", "500", "2000");
        invalid("terminal-cursor-blink-rate", "1", "99", "2001", "-100", "slow");
    }

    @Test
    public void toolbarHeight() {
        valid("terminal-toolbar-height", "0.4", "1", "1.5", "3", "3.0", "2");
        invalid("terminal-toolbar-height", "0.39", "3.01", "0", "-1", "NaN", "Infinity", "-Infinity", "big");
    }

    @Test
    public void cornerRadius() {
        valid("extra-keys-button-corner-radius", "0", "8", "6.5", "32", "32.0", " 8 ");
        invalid("extra-keys-button-corner-radius", "-1", "+8", "33", "8dp", "1e1", "0.12345", ".5", "abc");
    }

    @Test
    public void colors() {
        for (String key : new String[] {"extra-keys-button-active-text-color", "extra-keys-button-active-background-color"}) {
            valid(key, "#fff", "#FF8800", "#ff8800", "#80ff8800", " #123456 ");
            invalid(key, "ff8800", "#ff88", "#ff88001", "#gggggg", "red", "#", "#12345678 9");
        }
    }

    @Test
    public void gestureActions() {
        String[] keys = {"terminal-single-tap-action", "terminal-double-tap-action",
            "terminal-triple-tap-action", "extra-keys-swipe-left-action", "extra-keys-swipe-right-action",
            "extra-keys-long-swipe-left-action", "extra-keys-long-swipe-right-action",
            "chat-swipe-left-action", "chat-swipe-right-action"};
        for (String key : keys) {
            valid(key, "none", "show-keyboard", "toggle-keyboard", "next-session", "previous-session",
                "new-session", "toggle-text-input", "hide-keyboard", "show-extra-keys", "hide-extra-keys",
                "toggle-extra-keys",
                "open-sidebar", "open-menu", "font-size-up", "font-size-down", "send-keys", " Open-Menu ");
            invalid(key, "modifier", "keyboard", "tap");
        }
    }

    @Test
    public void volumeActionsAllowModifierToo() {
        for (String key : new String[] {"volume-up-action", "volume-down-action"}) {
            valid(key, "modifier", " Modifier ", "none", "send-keys", "font-size-up");
            invalid(key, "ctrl", "fn");
        }
    }

    @Test
    public void keySequences() {
        String[] keys = {"terminal-single-tap-keys", "terminal-double-tap-keys", "terminal-triple-tap-keys",
            "extra-keys-swipe-left-keys", "extra-keys-swipe-right-keys", "extra-keys-long-swipe-left-keys",
            "extra-keys-long-swipe-right-keys", "chat-swipe-left-keys", "chat-swipe-right-keys",
            "volume-up-keys", "volume-down-keys"};
        StringBuilder tooLong = new StringBuilder();
        for (int i = 0; i < 65; i++) tooLong.append("ESC ");
        for (String key : keys) {
            valid(key, "ESC", "CTRL l", "ALT x", "UP UP ENTER", "CTRL ALT l");
            invalid(key, "   ", "CTRL", "ESC CTRL", "KEYBOARD", "PASTE", tooLong.toString());
        }
    }

    @Test
    public void shortcuts() {
        for (String key : new String[] {"shortcut.create-session", "shortcut.next-session",
            "shortcut.previous-session", "shortcut.rename-session", "shortcut.palette"}) {
            valid(key, "ctrl+t", "CTRL+T", "ctrl + 2", " ctrl+r ", "ctrl+ab", "disabled", " DISABLED ");
            invalid(key, "t", "disable", "off", "ctrl", "ctrl+", "ctrl++", "alt+t", "ctrl+alt+t", "ctrl+abc", "ctrl-t", "ctrl+ ");
        }
    }

    @Test
    public void defaultWorkingDirectory() throws Exception {
        File directory = temporary.newFolder("work");
        File file = temporary.newFile("file");
        valid("default-working-directory", directory.getAbsolutePath());
        invalid("default-working-directory", file.getAbsolutePath(),
            new File(directory, "missing").getAbsolutePath(), "relative/missing");
    }

    @Test
    public void extraKeys() {
        valid("extra-keys",
            "[]",
            "[[\"ESC\"]]",
            "[['ESC','/',{key: '-', popup: '|'},'HOME','UP','END','PGUP'], ['TAB','CTRL','ALT','LEFT','DOWN','RIGHT','PGDN']]",
            "[[{macro: \"CTRL f d\", display: \"tmux exit\", popup: {macro: \"CTRL f BKSP\", display: \"x\"}}]]",
            "[[{key: 'ESC', popup: 'HOME'}, {display: 'a', key: 'b'}]]",
            TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS);
        invalid("extra-keys",
            "ESC TAB",
            "[[\"ESC\"",
            "[\"ESC\"]",
            "[[1]]",
            "[[{}]]",
            "[[{key: 'a', macro: 'b'}]]",
            "{\"a\": 1}");
    }

    @Test
    public void extraKeysErrorExplainsTheFormat() {
        String error = PropertyInputSpec.validationError("extra-keys", "ESC");
        assertNotNull(error);
        assertTrue(error, error.contains("JSON array of rows"));
    }

    @Test
    public void extraKeysStyle() {
        valid("extra-keys-style", "default", "arrows-only", "arrows-all", "all", "none");
        invalid("extra-keys-style", "Default", "ALL", "arrows", "fancy");
        String error = PropertyInputSpec.validationError("extra-keys-style", "fancy");
        assertTrue(error, error.contains("arrows-only"));
    }

    @Test
    public void choicesForPickerProperties() {
        assertArrayEquals(new String[] {"default", "arrows-only", "arrows-all", "all", "none"},
            PropertyInputSpec.choices("extra-keys-style"));
        assertArrayEquals(new String[] {"session", "nix", "outer"},
            PropertyInputSpec.choices(TermuxPropertyConstants.KEY_GESTURE_COMMAND_CONTEXT));
        String feedbackKey = TermuxPropertyConstants.KEY_GESTURE_FEEDBACK_STYLE;
        assertArrayEquals(new String[] {"soft-flash", "touch-ripples", "edge-glow", "light-sweep",
            "touch-bloom", "corner-brackets"}, PropertyInputSpec.choices(feedbackKey));
        String engineKey = TermuxPropertyConstants.KEY_TERMINAL_ENGINE;
        assertArrayEquals(new String[] {"termux", "libghostty"}, PropertyInputSpec.choices(engineKey));
        valid(engineKey, "termux", "libghostty", "LIBGHOSTTY");
        invalid(engineKey, "ghostty", "libghostty-vt");
        String tmuxKey = TermuxPropertyConstants.KEY_TERMINAL_TMUX_SIDEBAR_LAYOUT;
        assertArrayEquals(new String[] {"nested", "drill-down", "modes"}, PropertyInputSpec.choices(tmuxKey));
        valid(tmuxKey, "nested", "DRILL-DOWN", "modes");
        invalid(tmuxKey, "tree", "tab");
        String tmuxStyle = TermuxPropertyConstants.KEY_TERMINAL_TMUX_SIDEBAR_STYLE;
        assertArrayEquals(new String[]{"subtle", "rounded"}, PropertyInputSpec.choices(tmuxStyle));
        String pickerKey = TermuxPropertyConstants.KEY_TERMINAL_PICKER_POSITION;
        assertArrayEquals(new String[]{"top", "center", "terminal"}, PropertyInputSpec.choices(pickerKey));
        valid(pickerKey, "top", "CENTER", "terminal");
        invalid(pickerKey, "bottom", "top-center");
        valid(tmuxStyle, "SUBTLE", "rounded");
        invalid(tmuxStyle, "square");
        String toastKey = TermuxPropertyConstants.KEY_TERMINAL_TOAST_POSITION;
        String[] toastPositions = {
            "top-left", "top-center", "top-right", "center-left", "center", "center-right",
            "bottom-left", "bottom-center", "bottom-right"
        };
        assertArrayEquals(toastPositions, PropertyInputSpec.choices(toastKey));
        String gesturePositionKey = TermuxPropertyConstants.KEY_GESTURE_FEEDBACK_POSITION;
        assertArrayEquals(toastPositions, PropertyInputSpec.choices(gesturePositionKey));
        valid(gesturePositionKey, toastPositions);
        invalid(gesturePositionKey, "top", "center-top", "bottom right");
        valid(toastKey, toastPositions);
        invalid(toastKey, "top", "center-top", "bottom right");
        String fontKey = TermuxPropertyConstants.KEY_EXTRA_KEYS_FONT;
        assertArrayEquals(new String[]{"system", "google-sans", "terminal", "monospace", "serif"}, PropertyInputSpec.choices(fontKey));
        valid(fontKey, "system", "google-sans", "terminal", "monospace", "serif");
        invalid(fontKey, "unknown");
        String themeKey = TermuxPropertyConstants.KEY_EXTRA_KEYS_THEME;
        assertArrayEquals(new String[]{"default", "rounded"}, PropertyInputSpec.choices(themeKey));
        valid(themeKey, "default", "rounded");
        invalid(themeKey, "unknown");
        String rowBackgroundKey = TermuxPropertyConstants.KEY_EXTRA_KEYS_ROW_BACKGROUND_COLOR;
        valid(rowBackgroundKey, "#123", "#201B29", "#80123456");
        invalid(rowBackgroundKey, "blue");
        String animationKey = TermuxPropertyConstants.KEY_EXTRA_KEYS_ANIMATION;
        assertArrayEquals(new String[]{"key-preview", "key-bubble", "press-in", "pop", "lift", "off"}, PropertyInputSpec.choices(animationKey));

        String agentKey = TermuxPropertyConstants.KEY_AGENT_NOTIFICATIONS;
        assertArrayEquals(new String[]{"off", "attention", "all"}, PropertyInputSpec.choices(agentKey));
        valid(agentKey, "off", "attention", "all");
        invalid(agentKey, "on", "waiting");

        String backKey = TermuxPropertyConstants.KEY_CHAT_BACK_BUTTON;
        assertArrayEquals(new String[]{"conversations", "terminal", "leave"}, PropertyInputSpec.choices(backKey));
        valid(backKey, "conversations", "TERMINAL", "leave");
        invalid(backKey, "off", "back");
        String scrollKey = TermuxPropertyConstants.KEY_CHAT_SCROLL_TO_BOTTOM_BUTTON;
        assertArrayEquals(new String[]{"center", "left", "right", "off"}, PropertyInputSpec.choices(scrollKey));
        valid(scrollKey, "center", "LEFT", "right", "off");
        invalid(scrollKey, "top", "middle");
        String lastPromptKey = TermuxPropertyConstants.KEY_CHAT_LAST_PROMPT_BUTTON;
        assertArrayEquals(new String[]{"top", "bottom", "off"}, PropertyInputSpec.choices(lastPromptKey));
        valid(lastPromptKey, "top", "BOTTOM", "off");
        invalid(lastPromptKey, "left", "none");
        String chatEngineKey = TermuxPropertyConstants.KEY_CHAT_ENGINE;
        assertArrayEquals(new String[]{"native", "web"}, PropertyInputSpec.choices(chatEngineKey));
        valid(chatEngineKey, "native", "WEB");
        invalid(chatEngineKey, "page", "true");
        String composerLayoutKey = TermuxPropertyConstants.KEY_CHAT_COMPOSER_LAYOUT;
        assertArrayEquals(new String[]{"traditional", "compact"}, PropertyInputSpec.choices(composerLayoutKey));
        valid(composerLayoutKey, "traditional", "COMPACT");
        invalid(composerLayoutKey, "small", "none");
        String panelLayoutKey = TermuxPropertyConstants.KEY_CHAT_PANEL_LAYOUT;
        assertArrayEquals(new String[]{"sheet", "tabs", "floating", "reading", "top"}, PropertyInputSpec.choices(panelLayoutKey));
        valid(panelLayoutKey, "sheet", "tabs", "FLOATING", "reading", "top");
        invalid(panelLayoutKey, "bottom", "none");
        java.util.List<String> sidebarKeys = java.util.Arrays.asList(
            TermuxPropertyConstants.KEY_SIDEBAR_TERMINAL_LEFT, TermuxPropertyConstants.KEY_SIDEBAR_TERMINAL_RIGHT,
            TermuxPropertyConstants.KEY_CHAT_SIDEBAR_LEFT, TermuxPropertyConstants.KEY_CHAT_SIDEBAR_RIGHT);
        for (String key : sidebarKeys) {
            valid(key, "list", "RAIL", "classic", "off");
            invalid(key, "both", "drawer");
        }
        invalid(sidebarKeys.get(0), "conversations");
        valid(sidebarKeys.get(2), "conversations");
        String startupViewKey = TermuxPropertyConstants.KEY_STARTUP_VIEW;
        assertArrayEquals(new String[]{"terminal", "chat"}, PropertyInputSpec.choices(startupViewKey));
        valid(startupViewKey, "terminal", "CHAT");
        invalid(startupViewKey, "chat-view", "both");

        for (String key : TermuxPropertyConstants.TERMUX_APP_PROPERTIES_LIST) {
            if (key.equals(agentKey) || key.equals("extra-keys-style") || key.equals(TermuxPropertyConstants.KEY_GESTURE_COMMAND_CONTEXT)
                || key.equals(toastKey) || key.equals(engineKey) || key.equals(feedbackKey)
                || key.equals(gesturePositionKey) || key.equals(tmuxKey) || key.equals(tmuxStyle)
                || key.equals(pickerKey) || key.equals(fontKey) || key.equals(animationKey) || key.equals(themeKey)
                || key.equals(TermuxPropertyConstants.KEY_EXTRA_KEYS_COMPACT)
                || key.equals(startupViewKey) || key.equals(lastPromptKey) || key.equals(panelLayoutKey)
                || key.equals(composerLayoutKey) || key.equals(chatEngineKey) || sidebarKeys.contains(key) || key.equals(scrollKey)
                || key.equals(backKey)
                || TermuxPropertyConstants.PICKER_FULLSCREEN_OVERRIDES.contains(key)) continue;
            assertEquals(key, 0, PropertyInputSpec.choices(key).length);
        }
        assertEquals(0, PropertyInputSpec.choices(null).length);
    }

    @Test
    public void choicesAreACopy() {
        PropertyInputSpec.choices("extra-keys-style")[0] = "changed";
        assertEquals("default", PropertyInputSpec.choices("extra-keys-style")[0]);
    }

    @Test
    public void everyChoiceIsValid() {
        for (String choice : PropertyInputSpec.choices("extra-keys-style")) valid("extra-keys-style", choice);
    }

    @Test
    public void numberInputTypes() {
        assertEquals(InputType.TYPE_CLASS_NUMBER, PropertyInputSpec.inputType("terminal-margin-horizontal"));
        assertEquals(InputType.TYPE_CLASS_NUMBER, PropertyInputSpec.inputType("terminal-margin-vertical"));
        assertEquals(InputType.TYPE_CLASS_NUMBER, PropertyInputSpec.inputType("terminal-transcript-rows"));
        assertEquals(InputType.TYPE_CLASS_NUMBER, PropertyInputSpec.inputType("terminal-cursor-blink-rate"));
        assertEquals(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED,
            PropertyInputSpec.inputType("delete-tmpdir-files-older-than-x-days-on-exit"));
        int decimal = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL;
        assertEquals(decimal, PropertyInputSpec.inputType("terminal-toolbar-height"));
        assertEquals(decimal, PropertyInputSpec.inputType("extra-keys-button-corner-radius"));
    }

    @Test
    public void textInputTypes() {
        int plain = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        assertEquals(plain | InputType.TYPE_TEXT_VARIATION_URI, PropertyInputSpec.inputType("default-working-directory"));
        assertEquals(plain | InputType.TYPE_TEXT_FLAG_MULTI_LINE, PropertyInputSpec.inputType("extra-keys"));
        assertEquals(plain, PropertyInputSpec.inputType("shortcut.create-session"));
        assertEquals(plain, PropertyInputSpec.inputType("extra-keys-button-active-text-color"));
        assertEquals(plain, PropertyInputSpec.inputType("terminal-double-tap-keys"));
        assertEquals(plain, PropertyInputSpec.inputType("extra-keys-style"));
        assertEquals(InputType.TYPE_CLASS_TEXT, PropertyInputSpec.inputType("nope"));
        assertEquals(InputType.TYPE_CLASS_TEXT, PropertyInputSpec.inputType(null));
    }

    @Test
    public void everyPropertyHasATextOrNumberClass() {
        for (String key : TermuxPropertyConstants.TERMUX_APP_PROPERTIES_LIST) {
            int type = PropertyInputSpec.inputType(key);
            int typeClass = type & InputType.TYPE_MASK_CLASS;
            assertTrue(key, typeClass == InputType.TYPE_CLASS_TEXT || typeClass == InputType.TYPE_CLASS_NUMBER);
        }
    }
}
