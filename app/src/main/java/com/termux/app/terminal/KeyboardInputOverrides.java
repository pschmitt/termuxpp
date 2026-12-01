package com.termux.app.terminal;

import androidx.annotation.Nullable;

/**
 * Runtime overrides of {@code keyboard.voice-input} and {@code keyboard.image-input}, set with
 * {@code tpp ime}. They last until the app process ends; {@code null} follows the configuration.
 */
public final class KeyboardInputOverrides {

    public static final String VOICE = "voice";
    public static final String IMAGE = "image";
    public static final String[] NAMES = {VOICE, IMAGE};

    private static volatile Boolean sVoice;
    private static volatile Boolean sImage;

    private KeyboardInputOverrides() {}

    public static boolean isName(String name) {
        return VOICE.equals(name) || IMAGE.equals(name);
    }

    @Nullable
    public static Boolean get(String name) {
        return VOICE.equals(name) ? sVoice : sImage;
    }

    public static void set(String name, @Nullable Boolean value) {
        if (VOICE.equals(name)) sVoice = value;
        else if (IMAGE.equals(name)) sImage = value;
        else throw new IllegalArgumentException("Unknown keyboard input: " + name);
    }

    /** The effective setting: the override when there is one, else {@code configured}. */
    public static boolean resolve(String name, boolean configured) {
        Boolean value = get(name);
        return value != null ? value : configured;
    }
}
