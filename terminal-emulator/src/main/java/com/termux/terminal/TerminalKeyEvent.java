package com.termux.terminal;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Immutable platform-independent key event for a session key encoder.
 * Modifier bits match the native Ghostty modifier layout so the bridge can
 * pass {@link #mods} and {@link #consumedMods} through unchanged.
 */
public final class TerminalKeyEvent {

    public enum Action {
        PRESS,
        REPEAT,
        RELEASE
    }

    /** Physical keys Android can report, named after the W3C UI Events code subset Ghostty accepts. */
    public enum Key {
        UNIDENTIFIED,

        BACKQUOTE,
        BACKSLASH,
        BRACKET_LEFT,
        BRACKET_RIGHT,
        COMMA,
        DIGIT_0,
        DIGIT_1,
        DIGIT_2,
        DIGIT_3,
        DIGIT_4,
        DIGIT_5,
        DIGIT_6,
        DIGIT_7,
        DIGIT_8,
        DIGIT_9,
        EQUAL,
        INTL_RO,
        INTL_YEN,
        A,
        B,
        C,
        D,
        E,
        F,
        G,
        H,
        I,
        J,
        K,
        L,
        M,
        N,
        O,
        P,
        Q,
        R,
        S,
        T,
        U,
        V,
        W,
        X,
        Y,
        Z,
        MINUS,
        PERIOD,
        QUOTE,
        SEMICOLON,
        SLASH,

        ALT_LEFT,
        ALT_RIGHT,
        BACKSPACE,
        CAPS_LOCK,
        CONTEXT_MENU,
        CONTROL_LEFT,
        CONTROL_RIGHT,
        ENTER,
        META_LEFT,
        META_RIGHT,
        SHIFT_LEFT,
        SHIFT_RIGHT,
        SPACE,
        TAB,
        CONVERT,
        KANA_MODE,
        NON_CONVERT,

        DELETE,
        END,
        HELP,
        HOME,
        INSERT,
        PAGE_DOWN,
        PAGE_UP,

        ARROW_DOWN,
        ARROW_LEFT,
        ARROW_RIGHT,
        ARROW_UP,

        NUM_LOCK,
        NUMPAD_0,
        NUMPAD_1,
        NUMPAD_2,
        NUMPAD_3,
        NUMPAD_4,
        NUMPAD_5,
        NUMPAD_6,
        NUMPAD_7,
        NUMPAD_8,
        NUMPAD_9,
        NUMPAD_ADD,
        NUMPAD_COMMA,
        NUMPAD_DECIMAL,
        NUMPAD_DIVIDE,
        NUMPAD_ENTER,
        NUMPAD_EQUAL,
        NUMPAD_MULTIPLY,
        NUMPAD_PAREN_LEFT,
        NUMPAD_PAREN_RIGHT,
        NUMPAD_SUBTRACT,

        ESCAPE,
        F1,
        F2,
        F3,
        F4,
        F5,
        F6,
        F7,
        F8,
        F9,
        F10,
        F11,
        F12,
        FN,
        PRINT_SCREEN,
        SCROLL_LOCK,
        PAUSE,

        EJECT,
        MEDIA_PLAY_PAUSE,
        MEDIA_STOP,
        MEDIA_TRACK_NEXT,
        MEDIA_TRACK_PREVIOUS,
        AUDIO_VOLUME_DOWN,
        AUDIO_VOLUME_MUTE,
        AUDIO_VOLUME_UP,
        POWER,
        SLEEP,
        WAKE_UP,

        COPY,
        CUT,
        PASTE
    }

    public static final int MOD_SHIFT = 1 << 0;
    public static final int MOD_CTRL = 1 << 1;
    public static final int MOD_ALT = 1 << 2;
    public static final int MOD_SUPER = 1 << 3;
    public static final int MOD_CAPS_LOCK = 1 << 4;
    public static final int MOD_NUM_LOCK = 1 << 5;
    /** Right side is set; unset means left. Only meaningful when the matching modifier bit is set. */
    public static final int MOD_SHIFT_SIDE = 1 << 6;
    /** Right side is set; unset means left. Only meaningful when the matching modifier bit is set. */
    public static final int MOD_CTRL_SIDE = 1 << 7;
    /** Right side is set; unset means left. Only meaningful when the matching modifier bit is set. */
    public static final int MOD_ALT_SIDE = 1 << 8;
    /** Right side is set; unset means left. Only meaningful when the matching modifier bit is set. */
    public static final int MOD_SUPER_SIDE = 1 << 9;
    public static final int MOD_MASK = (1 << 10) - 1;

    public final Action action;
    public final Key key;
    public final int mods;
    public final int consumedMods;
    public final int unshiftedCodepoint;
    public final boolean composing;
    private final byte[] utf8;

    /**
     * @param utf8 standard UTF-8 key text; copied and validated, never modified
     * @param unshiftedCodepoint 0 for none, otherwise a Unicode scalar value
     */
    public TerminalKeyEvent(Key key, Action action, int mods, int consumedMods,
                            byte[] utf8, int unshiftedCodepoint, boolean composing) {
        if (key == null) throw new IllegalArgumentException("key == null");
        if (action == null) throw new IllegalArgumentException("action == null");
        if (unshiftedCodepoint != 0 && !isScalarValue(unshiftedCodepoint))
            throw new IllegalArgumentException("Invalid unshifted codepoint");
        this.key = key;
        this.action = action;
        this.mods = mods;
        this.consumedMods = consumedMods;
        this.utf8 = copyValidUtf8(utf8);
        this.unshiftedCodepoint = unshiftedCodepoint;
        this.composing = composing;
    }

    /** Returns a fresh copy so the event stays immutable. */
    public byte[] getUtf8() {
        return utf8.clone();
    }

    private static byte[] copyValidUtf8(byte[] utf8) {
        if (utf8 == null) throw new IllegalArgumentException("utf8 == null");
        try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(utf8));
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("Invalid UTF-8 key text", e);
        }
        return utf8.clone();
    }

    private static boolean isScalarValue(int codePoint) {
        return codePoint > 0 && codePoint <= Character.MAX_CODE_POINT
            && (codePoint < Character.MIN_SURROGATE || codePoint > Character.MAX_SURROGATE);
    }
}
