package com.termux.terminal;

/** Narrow native seam for {@link GhosttyViewport}, replaceable in JVM tests. */
abstract class GhosttyViewportSource {
    abstract int[] state();

    /** Current {OSC 22 pointer shape, XTSHIFTESCAPE state}, or null when unavailable. */
    int[] mouseState() {
        return null;
    }

    abstract int[] colors();

    /** Default selection background stored outside the native palette, or 0 when unset. */
    int selectionColor() {
        return 0;
    }

    abstract int[] copyRow(int externalRow);

    abstract String hyperlink(int x, int y);

    abstract void setViewportRow(int row);

    abstract void clearScrollCounter();

    abstract byte[] encodeMouse(int action, int button, int mods, int column, int row);
}
