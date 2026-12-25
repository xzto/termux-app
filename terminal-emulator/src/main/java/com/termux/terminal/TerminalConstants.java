package com.termux.terminal;

/** Backend-neutral terminal constants shared by viewports, views and tests. */
public final class TerminalConstants {

    private TerminalConstants() {}

    public static final int CURSOR_STYLE_BLOCK = 0;
    public static final int CURSOR_STYLE_UNDERLINE = 1;
    public static final int CURSOR_STYLE_BAR = 2;
    public static final int DEFAULT_CURSOR_STYLE = CURSOR_STYLE_BLOCK;

    /** X11 mouse button codes: left 0, middle 1, right 2. */
    public static final int MOUSE_LEFT_BUTTON = 0;
    public static final int MOUSE_MIDDLE_BUTTON = 1;
    public static final int MOUSE_RIGHT_BUTTON = 2;

    /** Motion event codes: left 32, middle 33, right 34, buttonless hover 35. */
    public static final int MOUSE_LEFT_BUTTON_MOVED = 32;
    public static final int MOUSE_MIDDLE_BUTTON_MOVED = 33;
    public static final int MOUSE_RIGHT_BUTTON_MOVED = 34;
    public static final int MOUSE_NO_BUTTON_MOVED = 35;
    public static final int MOUSE_WHEELUP_BUTTON = 64;
    public static final int MOUSE_WHEELDOWN_BUTTON = 65;

    /** Used for invalid data - http://en.wikipedia.org/wiki/Replacement_character#Replacement_character */
    public static final int UNICODE_REPLACEMENT_CHAR = 0xFFFD;

    /** Bounds and default for termux.properties terminal-transcript-rows. */
    public static final int TERMINAL_TRANSCRIPT_ROWS_MIN = 100;
    public static final int TERMINAL_TRANSCRIPT_ROWS_MAX = 50000;
    public static final int DEFAULT_TERMINAL_TRANSCRIPT_ROWS = 2000;

}
