package com.termux.terminal;

/** Narrow native seam for {@link GhosttyViewport}, replaceable in JVM tests. */
interface GhosttyViewportSource {
    int[] state();

    int[] colors();

    int[] copyRow(int externalRow);

    String hyperlink(int x, int y);

    void setViewportRow(int row);

    void clearScrollCounter();

    byte[] encodeMouse(int action, int button, int mods, int column, int row);
}
