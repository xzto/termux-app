package com.termux.terminal;

import com.termux.terminal.graphics.GraphicsFrame;
import com.termux.terminal.graphics.ImageSource;

/**
 * Backend-neutral provider of prepared terminal graphics for the view layer.
 * <p>
 * Frames are bounded immutable copies. Preparation must run on the session main thread.
 * The image source is generation-keyed: it never returns pixels for another generation
 * or after the backend has closed.
 */
public interface TerminalGraphics {

    /** Latest prepared immutable frame; retained after completion or close. */
    GraphicsFrame getGraphicsFrame();

    /** Generation-checked pixel source; returns null from fetchImage for stale or closed state. */
    ImageSource getImageSource();

    /**
     * Prefetch and prepare the current animations and placements. Must be called on the
     * session main thread with a non-negative monotonic value; earlier values are clamped
     * to the last prepared time so animation time never moves backwards. Returns the
     * retained frame after completion or close.
     */
    GraphicsFrame prepareGraphics(long nowMs);

}
