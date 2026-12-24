package com.termux.terminal;

/**
 * A single terminal row of cells, independent of the backend that produced it.
 * <p>
 * The text is stored in {@link #getText()} with the first {@link #getSpaceUsed()} chars used. Styles use the
 * existing 64-bit {@link TextStyle} encoding. Row instances are views or snapshots owned by the
 * {@link TerminalViewport} and must not be retained across viewport changes.
 */
public interface TerminalCellRow {

    /** The backing char array of the row. Only the first {@link #getSpaceUsed()} chars are valid. */
    char[] getText();

    /** Number of chars used in {@link #getText()}. */
    int getSpaceUsed();

    /** Style of the cell at a zero-based column, using the {@link TextStyle} encoding. */
    long getStyle(int column);

    /** Whether this row was wrapped onto the next row because text reached the end of the line. */
    boolean isLineWrapped();

}
