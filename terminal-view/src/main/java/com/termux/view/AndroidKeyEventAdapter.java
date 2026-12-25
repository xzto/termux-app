package com.termux.view;

import android.view.KeyCharacterMap;
import android.view.KeyEvent;

import com.termux.terminal.TerminalKeyEvent;

import java.nio.charset.StandardCharsets;

/**
 * Translates Android key events into immutable {@link TerminalKeyEvent}s.
 * It performs only host-side layout and modifier translation; terminal modes
 * and key encoding remain owned by the session backend.
 */
public final class AndroidKeyEventAdapter {

    /** Mapping decision: either an encoder key event or raw text for the text path. */
    public static final class Result {
        public final TerminalKeyEvent keyEvent;
        public final CharSequence text;

        private Result(TerminalKeyEvent keyEvent, CharSequence text) {
            this.keyEvent = keyEvent;
            this.text = text;
        }

        public boolean isKeyEvent() {
            return keyEvent != null;
        }

        public boolean isTextEvent() {
            return text != null;
        }
    }

    private static final byte[] EMPTY_UTF8 = new byte[0];

    private static final int SHIFT_MASK =
        KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON | KeyEvent.META_SHIFT_RIGHT_ON;
    private static final int CTRL_MASK =
        KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON | KeyEvent.META_CTRL_RIGHT_ON;
    private static final int ALT_MASK =
        KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON | KeyEvent.META_ALT_RIGHT_ON;
    private static final int META_MASK =
        KeyEvent.META_META_ON | KeyEvent.META_META_LEFT_ON | KeyEvent.META_META_RIGHT_ON;
    private static final int NON_LAYOUT_META = CTRL_MASK | ALT_MASK | META_MASK | KeyEvent.META_SYM_ON;

    private int mCombiningAccent;

    /**
     * Maps one Android key event. Returns null when the event is not consumed
     * (an unidentified key without printable text, or an unsupported action).
     */
    public Result map(KeyEvent event, boolean stickyCtrl, boolean stickyAlt, boolean stickyShift,
                      boolean stickyFn, boolean backMapsToEscape) {
        if (event == null) return null;

        final int androidAction = event.getAction();
        if (androidAction == KeyEvent.ACTION_MULTIPLE) {
            CharSequence characters = event.getCharacters();
            return characters == null ? null : new Result(null, characters);
        }

        final TerminalKeyEvent.Action action;
        if (androidAction == KeyEvent.ACTION_DOWN) {
            action = event.getRepeatCount() == 0
                ? TerminalKeyEvent.Action.PRESS : TerminalKeyEvent.Action.REPEAT;
        } else if (androidAction == KeyEvent.ACTION_UP) {
            action = TerminalKeyEvent.Action.RELEASE;
        } else {
            return null;
        }

        final int metaState = event.getMetaState();
        final TerminalKeyEvent.Key key = mapKeyCode(event.getKeyCode(), backMapsToEscape);
        final int mods = mapModifiers(metaState, stickyCtrl, stickyAlt, stickyShift);
        final int effectiveMetaState = layoutMetaState(metaState, stickyShift, stickyFn);
        final int layoutResult = event.getUnicodeChar(effectiveMetaState);
        final boolean combining = (layoutResult & KeyCharacterMap.COMBINING_ACCENT) != 0;
        final int accent = layoutResult & KeyCharacterMap.COMBINING_ACCENT_MASK;
        final boolean validCombining = combining && isScalar(accent);
        final int unshiftedCodepoint = unshiftedCodepoint(event);

        if (action == TerminalKeyEvent.Action.RELEASE) {
            // Releases never carry text; the encoder still needs key/modifiers/unshifted codepoint.
            if (key == TerminalKeyEvent.Key.UNIDENTIFIED && unshiftedCodepoint == 0 && !validCombining
                && !isPrintable(layoutResult)) return null;
            return keyResult(key, action, mods, 0, null, unshiftedCodepoint, validCombining);
        }

        final int consumedMods = consumedModifiers(event, metaState, effectiveMetaState, layoutResult,
            combining, stickyShift);

        if (validCombining) {
            int pendingAccent = mCombiningAccent;
            mCombiningAccent = accent;
            if (pendingAccent != 0) {
                // Preserve existing behavior: emit the previous dead accent before storing the new one.
                int emitted = normalizeCodePoint(event.getDeviceId(), pendingAccent);
                return keyResult(TerminalKeyEvent.Key.UNIDENTIFIED, action, mods, consumedMods,
                    utf8(emitted), 0, false);
            }
            return keyResult(key, action, mods, consumedMods, null, unshiftedCodepoint, true);
        }

        int result = combining ? 0 : sanitize(layoutResult);
        if (result != 0 && Character.isISOControl(result)) result = 0;
        boolean printable = result != 0;
        if (printable) {
            if (mCombiningAccent != 0) {
                int combined = KeyCharacterMap.getDeadChar(mCombiningAccent, result);
                mCombiningAccent = 0;
                if (combined > 0 && isScalar(combined)) result = combined;
            }
            result = normalizeCodePoint(event.getDeviceId(), result);
            if (!isScalar(result) || Character.isISOControl(result)) result = 0;
        }

        byte[] utf8 = utf8(result);
        if (key == TerminalKeyEvent.Key.UNIDENTIFIED && utf8.length == 0) return null;
        return keyResult(key, action, mods, consumedMods, utf8, unshiftedCodepoint, false);
    }

    private static Result keyResult(TerminalKeyEvent.Key key, TerminalKeyEvent.Action action, int mods,
                                    int consumedMods, byte[] utf8, int unshiftedCodepoint, boolean composing) {
        return new Result(new TerminalKeyEvent(key, action, mods, consumedMods,
            utf8 == null ? EMPTY_UTF8 : utf8, unshiftedCodepoint, composing), null);
    }

    static TerminalKeyEvent.Key mapKeyCode(int keyCode, boolean backMapsToEscape) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_GRAVE: return TerminalKeyEvent.Key.BACKQUOTE;
            case KeyEvent.KEYCODE_BACKSLASH: return TerminalKeyEvent.Key.BACKSLASH;
            case KeyEvent.KEYCODE_LEFT_BRACKET: return TerminalKeyEvent.Key.BRACKET_LEFT;
            case KeyEvent.KEYCODE_RIGHT_BRACKET: return TerminalKeyEvent.Key.BRACKET_RIGHT;
            case KeyEvent.KEYCODE_COMMA: return TerminalKeyEvent.Key.COMMA;
            case KeyEvent.KEYCODE_0: return TerminalKeyEvent.Key.DIGIT_0;
            case KeyEvent.KEYCODE_1: return TerminalKeyEvent.Key.DIGIT_1;
            case KeyEvent.KEYCODE_2: return TerminalKeyEvent.Key.DIGIT_2;
            case KeyEvent.KEYCODE_3: return TerminalKeyEvent.Key.DIGIT_3;
            case KeyEvent.KEYCODE_4: return TerminalKeyEvent.Key.DIGIT_4;
            case KeyEvent.KEYCODE_5: return TerminalKeyEvent.Key.DIGIT_5;
            case KeyEvent.KEYCODE_6: return TerminalKeyEvent.Key.DIGIT_6;
            case KeyEvent.KEYCODE_7: return TerminalKeyEvent.Key.DIGIT_7;
            case KeyEvent.KEYCODE_8: return TerminalKeyEvent.Key.DIGIT_8;
            case KeyEvent.KEYCODE_9: return TerminalKeyEvent.Key.DIGIT_9;
            case KeyEvent.KEYCODE_EQUALS: return TerminalKeyEvent.Key.EQUAL;
            case KeyEvent.KEYCODE_RO: return TerminalKeyEvent.Key.INTL_RO;
            case KeyEvent.KEYCODE_YEN: return TerminalKeyEvent.Key.INTL_YEN;
            case KeyEvent.KEYCODE_A: return TerminalKeyEvent.Key.A;
            case KeyEvent.KEYCODE_B: return TerminalKeyEvent.Key.B;
            case KeyEvent.KEYCODE_C: return TerminalKeyEvent.Key.C;
            case KeyEvent.KEYCODE_D: return TerminalKeyEvent.Key.D;
            case KeyEvent.KEYCODE_E: return TerminalKeyEvent.Key.E;
            case KeyEvent.KEYCODE_F: return TerminalKeyEvent.Key.F;
            case KeyEvent.KEYCODE_G: return TerminalKeyEvent.Key.G;
            case KeyEvent.KEYCODE_H: return TerminalKeyEvent.Key.H;
            case KeyEvent.KEYCODE_I: return TerminalKeyEvent.Key.I;
            case KeyEvent.KEYCODE_J: return TerminalKeyEvent.Key.J;
            case KeyEvent.KEYCODE_K: return TerminalKeyEvent.Key.K;
            case KeyEvent.KEYCODE_L: return TerminalKeyEvent.Key.L;
            case KeyEvent.KEYCODE_M: return TerminalKeyEvent.Key.M;
            case KeyEvent.KEYCODE_N: return TerminalKeyEvent.Key.N;
            case KeyEvent.KEYCODE_O: return TerminalKeyEvent.Key.O;
            case KeyEvent.KEYCODE_P: return TerminalKeyEvent.Key.P;
            case KeyEvent.KEYCODE_Q: return TerminalKeyEvent.Key.Q;
            case KeyEvent.KEYCODE_R: return TerminalKeyEvent.Key.R;
            case KeyEvent.KEYCODE_S: return TerminalKeyEvent.Key.S;
            case KeyEvent.KEYCODE_T: return TerminalKeyEvent.Key.T;
            case KeyEvent.KEYCODE_U: return TerminalKeyEvent.Key.U;
            case KeyEvent.KEYCODE_V: return TerminalKeyEvent.Key.V;
            case KeyEvent.KEYCODE_W: return TerminalKeyEvent.Key.W;
            case KeyEvent.KEYCODE_X: return TerminalKeyEvent.Key.X;
            case KeyEvent.KEYCODE_Y: return TerminalKeyEvent.Key.Y;
            case KeyEvent.KEYCODE_Z: return TerminalKeyEvent.Key.Z;
            case KeyEvent.KEYCODE_MINUS: return TerminalKeyEvent.Key.MINUS;
            case KeyEvent.KEYCODE_PERIOD: return TerminalKeyEvent.Key.PERIOD;
            case KeyEvent.KEYCODE_APOSTROPHE: return TerminalKeyEvent.Key.QUOTE;
            case KeyEvent.KEYCODE_SEMICOLON: return TerminalKeyEvent.Key.SEMICOLON;
            case KeyEvent.KEYCODE_SLASH: return TerminalKeyEvent.Key.SLASH;

            case KeyEvent.KEYCODE_ALT_LEFT: return TerminalKeyEvent.Key.ALT_LEFT;
            case KeyEvent.KEYCODE_ALT_RIGHT: return TerminalKeyEvent.Key.ALT_RIGHT;
            case KeyEvent.KEYCODE_DEL: return TerminalKeyEvent.Key.BACKSPACE;
            case KeyEvent.KEYCODE_CAPS_LOCK: return TerminalKeyEvent.Key.CAPS_LOCK;
            case KeyEvent.KEYCODE_MENU: return TerminalKeyEvent.Key.CONTEXT_MENU;
            case KeyEvent.KEYCODE_CTRL_LEFT: return TerminalKeyEvent.Key.CONTROL_LEFT;
            case KeyEvent.KEYCODE_CTRL_RIGHT: return TerminalKeyEvent.Key.CONTROL_RIGHT;
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_DPAD_CENTER: return TerminalKeyEvent.Key.ENTER;
            case KeyEvent.KEYCODE_META_LEFT: return TerminalKeyEvent.Key.META_LEFT;
            case KeyEvent.KEYCODE_META_RIGHT: return TerminalKeyEvent.Key.META_RIGHT;
            case KeyEvent.KEYCODE_SHIFT_LEFT: return TerminalKeyEvent.Key.SHIFT_LEFT;
            case KeyEvent.KEYCODE_SHIFT_RIGHT: return TerminalKeyEvent.Key.SHIFT_RIGHT;
            case KeyEvent.KEYCODE_SPACE: return TerminalKeyEvent.Key.SPACE;
            case KeyEvent.KEYCODE_TAB: return TerminalKeyEvent.Key.TAB;
            case KeyEvent.KEYCODE_HENKAN: return TerminalKeyEvent.Key.CONVERT;
            case KeyEvent.KEYCODE_KANA:
            case KeyEvent.KEYCODE_KATAKANA_HIRAGANA: return TerminalKeyEvent.Key.KANA_MODE;
            case KeyEvent.KEYCODE_MUHENKAN: return TerminalKeyEvent.Key.NON_CONVERT;

            case KeyEvent.KEYCODE_FORWARD_DEL: return TerminalKeyEvent.Key.DELETE;
            case KeyEvent.KEYCODE_MOVE_END: return TerminalKeyEvent.Key.END;
            case KeyEvent.KEYCODE_HELP: return TerminalKeyEvent.Key.HELP;
            case KeyEvent.KEYCODE_MOVE_HOME: return TerminalKeyEvent.Key.HOME;
            case KeyEvent.KEYCODE_INSERT: return TerminalKeyEvent.Key.INSERT;
            case KeyEvent.KEYCODE_PAGE_DOWN: return TerminalKeyEvent.Key.PAGE_DOWN;
            case KeyEvent.KEYCODE_PAGE_UP: return TerminalKeyEvent.Key.PAGE_UP;

            case KeyEvent.KEYCODE_DPAD_DOWN: return TerminalKeyEvent.Key.ARROW_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return TerminalKeyEvent.Key.ARROW_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return TerminalKeyEvent.Key.ARROW_RIGHT;
            case KeyEvent.KEYCODE_DPAD_UP: return TerminalKeyEvent.Key.ARROW_UP;

            case KeyEvent.KEYCODE_NUM_LOCK: return TerminalKeyEvent.Key.NUM_LOCK;
            case KeyEvent.KEYCODE_NUMPAD_0: return TerminalKeyEvent.Key.NUMPAD_0;
            case KeyEvent.KEYCODE_NUMPAD_1: return TerminalKeyEvent.Key.NUMPAD_1;
            case KeyEvent.KEYCODE_NUMPAD_2: return TerminalKeyEvent.Key.NUMPAD_2;
            case KeyEvent.KEYCODE_NUMPAD_3: return TerminalKeyEvent.Key.NUMPAD_3;
            case KeyEvent.KEYCODE_NUMPAD_4: return TerminalKeyEvent.Key.NUMPAD_4;
            case KeyEvent.KEYCODE_NUMPAD_5: return TerminalKeyEvent.Key.NUMPAD_5;
            case KeyEvent.KEYCODE_NUMPAD_6: return TerminalKeyEvent.Key.NUMPAD_6;
            case KeyEvent.KEYCODE_NUMPAD_7: return TerminalKeyEvent.Key.NUMPAD_7;
            case KeyEvent.KEYCODE_NUMPAD_8: return TerminalKeyEvent.Key.NUMPAD_8;
            case KeyEvent.KEYCODE_NUMPAD_9: return TerminalKeyEvent.Key.NUMPAD_9;
            case KeyEvent.KEYCODE_NUMPAD_ADD: return TerminalKeyEvent.Key.NUMPAD_ADD;
            case KeyEvent.KEYCODE_NUMPAD_COMMA: return TerminalKeyEvent.Key.NUMPAD_COMMA;
            case KeyEvent.KEYCODE_NUMPAD_DOT: return TerminalKeyEvent.Key.NUMPAD_DECIMAL;
            case KeyEvent.KEYCODE_NUMPAD_DIVIDE: return TerminalKeyEvent.Key.NUMPAD_DIVIDE;
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return TerminalKeyEvent.Key.NUMPAD_ENTER;
            case KeyEvent.KEYCODE_NUMPAD_EQUALS: return TerminalKeyEvent.Key.NUMPAD_EQUAL;
            case KeyEvent.KEYCODE_NUMPAD_MULTIPLY: return TerminalKeyEvent.Key.NUMPAD_MULTIPLY;
            case KeyEvent.KEYCODE_NUMPAD_LEFT_PAREN: return TerminalKeyEvent.Key.NUMPAD_PAREN_LEFT;
            case KeyEvent.KEYCODE_NUMPAD_RIGHT_PAREN: return TerminalKeyEvent.Key.NUMPAD_PAREN_RIGHT;
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT: return TerminalKeyEvent.Key.NUMPAD_SUBTRACT;

            case KeyEvent.KEYCODE_ESCAPE: return TerminalKeyEvent.Key.ESCAPE;
            case KeyEvent.KEYCODE_BACK:
                return backMapsToEscape ? TerminalKeyEvent.Key.ESCAPE : TerminalKeyEvent.Key.UNIDENTIFIED;
            case KeyEvent.KEYCODE_F1: return TerminalKeyEvent.Key.F1;
            case KeyEvent.KEYCODE_F2: return TerminalKeyEvent.Key.F2;
            case KeyEvent.KEYCODE_F3: return TerminalKeyEvent.Key.F3;
            case KeyEvent.KEYCODE_F4: return TerminalKeyEvent.Key.F4;
            case KeyEvent.KEYCODE_F5: return TerminalKeyEvent.Key.F5;
            case KeyEvent.KEYCODE_F6: return TerminalKeyEvent.Key.F6;
            case KeyEvent.KEYCODE_F7: return TerminalKeyEvent.Key.F7;
            case KeyEvent.KEYCODE_F8: return TerminalKeyEvent.Key.F8;
            case KeyEvent.KEYCODE_F9: return TerminalKeyEvent.Key.F9;
            case KeyEvent.KEYCODE_F10: return TerminalKeyEvent.Key.F10;
            case KeyEvent.KEYCODE_F11: return TerminalKeyEvent.Key.F11;
            case KeyEvent.KEYCODE_F12: return TerminalKeyEvent.Key.F12;
            case KeyEvent.KEYCODE_FUNCTION: return TerminalKeyEvent.Key.FN;
            case KeyEvent.KEYCODE_SYSRQ: return TerminalKeyEvent.Key.PRINT_SCREEN;
            case KeyEvent.KEYCODE_SCROLL_LOCK: return TerminalKeyEvent.Key.SCROLL_LOCK;
            case KeyEvent.KEYCODE_BREAK: return TerminalKeyEvent.Key.PAUSE;

            case KeyEvent.KEYCODE_MEDIA_EJECT: return TerminalKeyEvent.Key.EJECT;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: return TerminalKeyEvent.Key.MEDIA_PLAY_PAUSE;
            case KeyEvent.KEYCODE_MEDIA_STOP: return TerminalKeyEvent.Key.MEDIA_STOP;
            case KeyEvent.KEYCODE_MEDIA_NEXT: return TerminalKeyEvent.Key.MEDIA_TRACK_NEXT;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: return TerminalKeyEvent.Key.MEDIA_TRACK_PREVIOUS;
            case KeyEvent.KEYCODE_VOLUME_DOWN: return TerminalKeyEvent.Key.AUDIO_VOLUME_DOWN;
            case KeyEvent.KEYCODE_VOLUME_MUTE: return TerminalKeyEvent.Key.AUDIO_VOLUME_MUTE;
            case KeyEvent.KEYCODE_VOLUME_UP: return TerminalKeyEvent.Key.AUDIO_VOLUME_UP;
            case KeyEvent.KEYCODE_POWER: return TerminalKeyEvent.Key.POWER;
            case KeyEvent.KEYCODE_SLEEP: return TerminalKeyEvent.Key.SLEEP;
            case KeyEvent.KEYCODE_WAKEUP: return TerminalKeyEvent.Key.WAKE_UP;

            case KeyEvent.KEYCODE_COPY: return TerminalKeyEvent.Key.COPY;
            case KeyEvent.KEYCODE_CUT: return TerminalKeyEvent.Key.CUT;
            case KeyEvent.KEYCODE_PASTE: return TerminalKeyEvent.Key.PASTE;

            default: return TerminalKeyEvent.Key.UNIDENTIFIED;
        }
    }

    /** Reverse mapping for key remap targets; 0 when the terminal key has no Android key code. */
    static int keyCodeForTerminalKey(TerminalKeyEvent.Key key) {
        if (key == null) return 0;
        if (key.ordinal() >= TerminalKeyEvent.Key.A.ordinal()
            && key.ordinal() <= TerminalKeyEvent.Key.Z.ordinal()) {
            return KeyEvent.KEYCODE_A + (key.ordinal() - TerminalKeyEvent.Key.A.ordinal());
        }
        if (key.ordinal() >= TerminalKeyEvent.Key.DIGIT_0.ordinal()
            && key.ordinal() <= TerminalKeyEvent.Key.DIGIT_9.ordinal()) {
            return KeyEvent.KEYCODE_0 + (key.ordinal() - TerminalKeyEvent.Key.DIGIT_0.ordinal());
        }
        switch (key) {
            case BACKQUOTE: return KeyEvent.KEYCODE_GRAVE;
            case BACKSLASH: return KeyEvent.KEYCODE_BACKSLASH;
            case BRACKET_LEFT: return KeyEvent.KEYCODE_LEFT_BRACKET;
            case BRACKET_RIGHT: return KeyEvent.KEYCODE_RIGHT_BRACKET;
            case COMMA: return KeyEvent.KEYCODE_COMMA;
            case EQUAL: return KeyEvent.KEYCODE_EQUALS;
            case INTL_RO: return KeyEvent.KEYCODE_RO;
            case INTL_YEN: return KeyEvent.KEYCODE_YEN;
            case MINUS: return KeyEvent.KEYCODE_MINUS;
            case PERIOD: return KeyEvent.KEYCODE_PERIOD;
            case QUOTE: return KeyEvent.KEYCODE_APOSTROPHE;
            case SEMICOLON: return KeyEvent.KEYCODE_SEMICOLON;
            case SLASH: return KeyEvent.KEYCODE_SLASH;
            case BACKSPACE: return KeyEvent.KEYCODE_DEL;
            case DELETE: return KeyEvent.KEYCODE_FORWARD_DEL;
            case INSERT: return KeyEvent.KEYCODE_INSERT;
            case ESCAPE: return KeyEvent.KEYCODE_ESCAPE;
            case ENTER: return KeyEvent.KEYCODE_ENTER;
            case TAB: return KeyEvent.KEYCODE_TAB;
            case SPACE: return KeyEvent.KEYCODE_SPACE;
            case HOME: return KeyEvent.KEYCODE_MOVE_HOME;
            case END: return KeyEvent.KEYCODE_MOVE_END;
            case PAGE_UP: return KeyEvent.KEYCODE_PAGE_UP;
            case PAGE_DOWN: return KeyEvent.KEYCODE_PAGE_DOWN;
            case ARROW_UP: return KeyEvent.KEYCODE_DPAD_UP;
            case ARROW_DOWN: return KeyEvent.KEYCODE_DPAD_DOWN;
            case ARROW_LEFT: return KeyEvent.KEYCODE_DPAD_LEFT;
            case ARROW_RIGHT: return KeyEvent.KEYCODE_DPAD_RIGHT;
            case F1: return KeyEvent.KEYCODE_F1;
            case F2: return KeyEvent.KEYCODE_F2;
            case F3: return KeyEvent.KEYCODE_F3;
            case F4: return KeyEvent.KEYCODE_F4;
            case F5: return KeyEvent.KEYCODE_F5;
            case F6: return KeyEvent.KEYCODE_F6;
            case F7: return KeyEvent.KEYCODE_F7;
            case F8: return KeyEvent.KEYCODE_F8;
            case F9: return KeyEvent.KEYCODE_F9;
            case F10: return KeyEvent.KEYCODE_F10;
            case F11: return KeyEvent.KEYCODE_F11;
            case F12: return KeyEvent.KEYCODE_F12;
            case PAUSE: return KeyEvent.KEYCODE_BREAK;
            case PRINT_SCREEN: return KeyEvent.KEYCODE_SYSRQ;
            case NUM_LOCK: return KeyEvent.KEYCODE_NUM_LOCK;
            case NUMPAD_0: return KeyEvent.KEYCODE_NUMPAD_0;
            case NUMPAD_1: return KeyEvent.KEYCODE_NUMPAD_1;
            case NUMPAD_2: return KeyEvent.KEYCODE_NUMPAD_2;
            case NUMPAD_3: return KeyEvent.KEYCODE_NUMPAD_3;
            case NUMPAD_4: return KeyEvent.KEYCODE_NUMPAD_4;
            case NUMPAD_5: return KeyEvent.KEYCODE_NUMPAD_5;
            case NUMPAD_6: return KeyEvent.KEYCODE_NUMPAD_6;
            case NUMPAD_7: return KeyEvent.KEYCODE_NUMPAD_7;
            case NUMPAD_8: return KeyEvent.KEYCODE_NUMPAD_8;
            case NUMPAD_9: return KeyEvent.KEYCODE_NUMPAD_9;
            case NUMPAD_ADD: return KeyEvent.KEYCODE_NUMPAD_ADD;
            case NUMPAD_COMMA: return KeyEvent.KEYCODE_NUMPAD_COMMA;
            case NUMPAD_DECIMAL: return KeyEvent.KEYCODE_NUMPAD_DOT;
            case NUMPAD_DIVIDE: return KeyEvent.KEYCODE_NUMPAD_DIVIDE;
            case NUMPAD_ENTER: return KeyEvent.KEYCODE_NUMPAD_ENTER;
            case NUMPAD_EQUAL: return KeyEvent.KEYCODE_NUMPAD_EQUALS;
            case NUMPAD_MULTIPLY: return KeyEvent.KEYCODE_NUMPAD_MULTIPLY;
            case NUMPAD_PAREN_LEFT: return KeyEvent.KEYCODE_NUMPAD_LEFT_PAREN;
            case NUMPAD_PAREN_RIGHT: return KeyEvent.KEYCODE_NUMPAD_RIGHT_PAREN;
            case NUMPAD_SUBTRACT: return KeyEvent.KEYCODE_NUMPAD_SUBTRACT;
            default: return 0;
        }
    }

    static int mapModifiers(int metaState, boolean stickyCtrl, boolean stickyAlt, boolean stickyShift) {
        int mods = 0;
        if ((metaState & SHIFT_MASK) != 0 || stickyShift) {
            mods |= TerminalKeyEvent.MOD_SHIFT;
            if ((metaState & KeyEvent.META_SHIFT_RIGHT_ON) != 0) mods |= TerminalKeyEvent.MOD_SHIFT_SIDE;
        }
        if ((metaState & CTRL_MASK) != 0 || stickyCtrl) {
            mods |= TerminalKeyEvent.MOD_CTRL;
            if ((metaState & KeyEvent.META_CTRL_RIGHT_ON) != 0) mods |= TerminalKeyEvent.MOD_CTRL_SIDE;
        }
        if ((metaState & ALT_MASK) != 0 || stickyAlt) {
            mods |= TerminalKeyEvent.MOD_ALT;
            if ((metaState & KeyEvent.META_ALT_RIGHT_ON) != 0) mods |= TerminalKeyEvent.MOD_ALT_SIDE;
        }
        if ((metaState & META_MASK) != 0) {
            mods |= TerminalKeyEvent.MOD_SUPER;
            if ((metaState & KeyEvent.META_META_RIGHT_ON) != 0) mods |= TerminalKeyEvent.MOD_SUPER_SIDE;
        }
        if ((metaState & KeyEvent.META_CAPS_LOCK_ON) != 0) mods |= TerminalKeyEvent.MOD_CAPS_LOCK;
        if ((metaState & KeyEvent.META_NUM_LOCK_ON) != 0) mods |= TerminalKeyEvent.MOD_NUM_LOCK;
        return mods;
    }

    /**
     * Meta state used for KeyCharacterMap text lookup: Shift, Caps, NumLock,
     * Function and right Alt (AltGr) only. Ctrl, left Alt and Super must remain
     * binder modifiers and never alter layout text.
     */
    static int layoutMetaState(int metaState, boolean stickyShift, boolean stickyFn) {
        int effective = metaState & ~NON_LAYOUT_META;
        if ((metaState & SHIFT_MASK) != 0 || stickyShift)
            effective |= KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
        if ((metaState & KeyEvent.META_ALT_RIGHT_ON) != 0)
            effective |= KeyEvent.META_ALT_ON | KeyEvent.META_ALT_RIGHT_ON;
        if (stickyFn) effective |= KeyEvent.META_FUNCTION_ON;
        return effective;
    }

    private static int consumedModifiers(KeyEvent event, int metaState, int effectiveMetaState, int layoutResult,
                                         boolean rawCombining, boolean stickyShift) {
        int consumed = 0;
        if ((metaState & SHIFT_MASK) != 0 || stickyShift) {
            int withoutShift = effectiveMetaState & ~SHIFT_MASK;
            int baseline = event.getUnicodeChar(withoutShift);
            if (differs(layoutResult, baseline, rawCombining)) consumed |= TerminalKeyEvent.MOD_SHIFT;
        }
        if ((metaState & KeyEvent.META_ALT_RIGHT_ON) != 0) {
            int withoutAlt = effectiveMetaState & ~ALT_MASK;
            int baseline = event.getUnicodeChar(withoutAlt);
            if (differs(layoutResult, baseline, rawCombining)) consumed |= TerminalKeyEvent.MOD_ALT;
        }
        return consumed;
    }

    private static boolean differs(int result, int baseline, boolean combiningResult) {
        int a = combiningResult ? result & KeyCharacterMap.COMBINING_ACCENT_MASK : result;
        int b = baseline;
        if ((b & KeyCharacterMap.COMBINING_ACCENT) != 0) b &= KeyCharacterMap.COMBINING_ACCENT_MASK;
        return a != b;
    }

    private static int unshiftedCodepoint(KeyEvent event) {
        return unshiftedCodepoint(event.getUnicodeChar(0));
    }

    static int unshiftedCodepoint(int result) {
        // Dead keys and control characters have no unshifted text code point.
        if ((result & KeyCharacterMap.COMBINING_ACCENT) != 0) return 0;
        return isScalar(result) && !Character.isISOControl(result) ? result : 0;
    }

    static int normalizeCodePoint(int deviceId, int codePoint) {
        // Match TerminalView.inputCodePoint: physical (deviceId > 0) keyboards only.
        if (deviceId > 0) {
            switch (codePoint) {
                case 0x02DC: return 0x007E;
                case 0x02CB: return 0x0060;
                case 0x02C6: return 0x005E;
                default: break;
            }
        }
        return codePoint;
    }

    private static boolean isPrintable(int codePoint) {
        return isScalar(codePoint) && !Character.isISOControl(codePoint);
    }

    private static int sanitize(int codePoint) {
        return isScalar(codePoint) ? codePoint : 0;
    }

    /** Maps one printable ASCII character to its Android key code, or 0 to keep it on the text path. */
    public static int keyCodeForPrintableChar(int codePoint) {
        if (codePoint >= 'a' && codePoint <= 'z') return KeyEvent.KEYCODE_A + (codePoint - 'a');
        if (codePoint >= 'A' && codePoint <= 'Z') return KeyEvent.KEYCODE_A + (codePoint - 'A');
        if (codePoint >= '0' && codePoint <= '9') return KeyEvent.KEYCODE_0 + (codePoint - '0');
        switch (codePoint) {
            case ' ': return KeyEvent.KEYCODE_SPACE;
            case '`': case '~': return KeyEvent.KEYCODE_GRAVE;
            case '-': case '_': return KeyEvent.KEYCODE_MINUS;
            case '=': case '+': return KeyEvent.KEYCODE_EQUALS;
            case '[': case '{': return KeyEvent.KEYCODE_LEFT_BRACKET;
            case ']': case '}': return KeyEvent.KEYCODE_RIGHT_BRACKET;
            case '\\': case '|': return KeyEvent.KEYCODE_BACKSLASH;
            case ';': case ':': return KeyEvent.KEYCODE_SEMICOLON;
            case '\'': case '"': return KeyEvent.KEYCODE_APOSTROPHE;
            case ',': case '<': return KeyEvent.KEYCODE_COMMA;
            case '.': case '>': return KeyEvent.KEYCODE_PERIOD;
            case '/': case '?': return KeyEvent.KEYCODE_SLASH;
            case '!': return KeyEvent.KEYCODE_1;
            case '@': return KeyEvent.KEYCODE_2;
            case '#': return KeyEvent.KEYCODE_3;
            case '$': return KeyEvent.KEYCODE_4;
            case '%': return KeyEvent.KEYCODE_5;
            case '^': return KeyEvent.KEYCODE_6;
            case '&': return KeyEvent.KEYCODE_7;
            case '*': return KeyEvent.KEYCODE_8;
            case '(': return KeyEvent.KEYCODE_9;
            case ')': return KeyEvent.KEYCODE_0;
            default: return 0;
        }
    }

    /** Whether the printable ASCII character needs Shift to produce its layout text. */
    public static boolean printableCharNeedsShift(int codePoint) {
        switch (codePoint) {
            case '~': case '!': case '@': case '#': case '$': case '%': case '^': case '&':
            case '*': case '(': case ')': case '_': case '+': case '{': case '}': case '|':
            case ':': case '"': case '<': case '>': case '?':
                return true;
            default:
                return false;
        }
    }

    private static boolean isScalar(int codePoint) {
        return codePoint > 0 && codePoint <= Character.MAX_CODE_POINT
            && (codePoint < Character.MIN_SURROGATE || codePoint > Character.MAX_SURROGATE);
    }

    private static byte[] utf8(int codePoint) {
        if (!isScalar(codePoint) || Character.isISOControl(codePoint)) return EMPTY_UTF8;
        return new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8);
    }
}
