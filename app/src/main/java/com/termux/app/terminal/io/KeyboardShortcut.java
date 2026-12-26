package com.termux.app.terminal.io;

import java.util.List;

public class KeyboardShortcut {

    public final int codePoint;
    public final boolean shiftRequired;
    public final int shortcutAction;

    public KeyboardShortcut(int codePoint, int shortcutAction) {
        this(codePoint, false, shortcutAction);
    }

    public KeyboardShortcut(int codePoint, boolean shiftRequired, int shortcutAction) {
        this.codePoint = codePoint;
        this.shiftRequired = shiftRequired;
        this.shortcutAction = shortcutAction;
    }

    public boolean matches(int eventCodePoint, boolean ctrlDown, boolean shiftDown, boolean altDown) {
        return ctrlDown && !altDown && shiftRequired == shiftDown
            && Character.toLowerCase(normalizeCodePoint(eventCodePoint, shiftDown))
                == Character.toLowerCase(normalizeCodePoint(codePoint, shiftRequired));
    }

    private static int normalizeCodePoint(int codePoint, boolean shiftDown) {
        if (codePoint == '\b') return 127;
        if (shiftDown) {
            // US-layout shifted punctuation share the Kitty key names equal/minus.
            if (codePoint == '+') return '=';
            if (codePoint == '_') return '-';
        }
        return codePoint;
    }

    public static KeyboardShortcut find(List<KeyboardShortcut> shortcuts, int eventCodePoint,
                                        boolean ctrlDown, boolean shiftDown, boolean altDown) {
        if (shortcuts == null || shortcuts.isEmpty() || eventCodePoint < 0) return null;
        for (int i = shortcuts.size() - 1; i >= 0; i--) {
            KeyboardShortcut shortcut = shortcuts.get(i);
            if (shortcut.matches(eventCodePoint, ctrlDown, shiftDown, altDown)) return shortcut;
        }
        return null;
    }

}
