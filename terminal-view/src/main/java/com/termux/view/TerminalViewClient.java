package com.termux.view;

import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import com.termux.terminal.TerminalKeyRemap;
import com.termux.terminal.TerminalSession;

import java.util.Collections;
import java.util.List;

/**
 * The interface for communication between {@link TerminalView} and its client. It allows for getting
 * various  configuration options from the client and for sending back data to the client like logs,
 * key events, both hardware and IME (which makes it different from that available with
 * {@link View#setOnKeyListener(View.OnKeyListener)}, etc. It must be set for the
 * {@link TerminalView} through {@link TerminalView#setTerminalViewClient(TerminalViewClient)}.
 */
public interface TerminalViewClient {

    /**
     * Callback function on scale events according to {@link ScaleGestureDetector#getScaleFactor()}.
     */
    float onScale(float scale);



    /**
     * On a single tap on the terminal if terminal mouse reporting not enabled.
     */
    void onSingleTapUp(MotionEvent e);

    /**
     * Called on a single tap on a cell with an OSC 8 hyperlink. The raw URI is
     * untrusted and must be validated before use. Return true when the tap was
     * handled and {@link #onSingleTapUp(MotionEvent)} should not run.
     */
    default boolean onHyperlinkClick(String uri) {
        return false;
    }

    /**
     * Called on a long press on a cell with an OSC 8 hyperlink. The raw URI is
     * untrusted and must be validated before use. Return true when the press was
     * handled and normal text selection should not start.
     */
    default boolean onHyperlinkLongPress(String uri) {
        return false;
    }

    /**
     * Called when the terminal view is detached from its window. Clients should
     * dismiss transient window-attached UI such as hyperlink prompts.
     */
    default void onTerminalViewDetached() {
    }

    boolean shouldBackButtonBeMappedToEscape();

    boolean shouldEnforceCharBasedInput();

    boolean shouldUseCtrlSpaceWorkaround();

    boolean isTerminalViewSelected();



    void copyModeChanged(boolean copyMode);



    boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession session);

    boolean onKeyUp(int keyCode, KeyEvent e);

    boolean onLongPress(MotionEvent event);



    boolean peekControlKey();

    boolean peekAltKey();

    boolean peekShiftKey();

    boolean readControlKey();

    boolean readStickyControlKey();

    boolean isVirtualControlKeyDown();

    boolean readAltKey();

    boolean readShiftKey();

    boolean readFnKey();



    boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session);

    /** Overload carrying event Alt state; defaults to the legacy callback. */
    default boolean onCodePoint(int codePoint, boolean ctrlDown, boolean altDown, TerminalSession session) {
        return onCodePoint(codePoint, ctrlDown, session);
    }

    /** Configured key remaps evaluated before client shortcuts and backend encoding. */
    default List<TerminalKeyRemap.Mapping> getKeyRemaps() {
        return Collections.emptyList();
    }

    /** Perform a remapped terminal action; matched remaps are consumed even when this returns false. */
    default boolean onKeyRemapAction(TerminalKeyRemap.Action action, TerminalSession session) {
        return false;
    }

    /** Perform an explicit clipboard paste gesture (text or image) for the session; main thread. */
    default void onPasteFromClipboard(TerminalSession session) {
    }


    void onEmulatorSet();


    void logError(String tag, String message);

    void logWarn(String tag, String message);

    void logInfo(String tag, String message);

    void logDebug(String tag, String message);

    void logVerbose(String tag, String message);

    void logStackTraceWithMessage(String tag, String message, Exception e);

    void logStackTrace(String tag, Exception e);

}
