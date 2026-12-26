package com.termux.shared.termux.terminal.io;

import android.os.Build;
import android.view.KeyEvent;
import android.view.View;

import androidx.annotation.NonNull;

import com.google.android.material.button.MaterialButton;
import com.termux.shared.termux.extrakeys.ExtraKeyButton;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.extrakeys.SpecialButton;
import com.termux.terminal.TerminalSession;
import com.termux.view.AndroidKeyEventAdapter;
import com.termux.view.TerminalView;

import static com.termux.shared.termux.extrakeys.ExtraKeysConstants.PRIMARY_KEY_CODES_FOR_STRINGS;


public class TerminalExtraKeys implements ExtraKeysView.IExtraKeysView {

    private final TerminalView mTerminalView;

    public TerminalExtraKeys(@NonNull TerminalView terminalView) {
        mTerminalView = terminalView;
    }

    @Override
    public void onExtraKeyButtonClick(View view, ExtraKeyButton buttonInfo, MaterialButton button) {
        if (buttonInfo.isMacro()) {
            String[] keys = buttonInfo.getKey().split(" ");
            boolean ctrlDown = false;
            boolean altDown = false;
            boolean shiftDown = false;
            boolean fnDown = false;
            for (String key : keys) {
                if (SpecialButton.CTRL.getKey().equals(key)) {
                    ctrlDown = true;
                } else if (SpecialButton.ALT.getKey().equals(key)) {
                    altDown = true;
                } else if (SpecialButton.SHIFT.getKey().equals(key)) {
                    shiftDown = true;
                } else if (SpecialButton.FN.getKey().equals(key)) {
                    fnDown = true;
                } else {
                    onTerminalExtraKeyButtonClick(view, key, ctrlDown, altDown, shiftDown, fnDown);
                    ctrlDown = false; altDown = false; shiftDown = false; fnDown = false;
                }
            }
        } else {
            boolean ctrlDown = mTerminalView.mClient != null && mTerminalView.mClient.readControlKey();
            boolean altDown = mTerminalView.mClient != null && mTerminalView.mClient.readAltKey();
            boolean shiftDown = mTerminalView.mClient != null && mTerminalView.mClient.readShiftKey();
            boolean fnDown = mTerminalView.mClient != null && mTerminalView.mClient.readFnKey();
            onTerminalExtraKeyButtonClick(view, buttonInfo.getKey(), ctrlDown, altDown, shiftDown, fnDown);
        }
    }

    protected void onTerminalExtraKeyButtonClick(View view, String key, boolean ctrlDown, boolean altDown, boolean shiftDown, boolean fnDown) {
        boolean stickyCtrl = false;
        boolean stickyAlt = false;
        boolean stickyShift = false;
        boolean stickyFn = false;
        if (mTerminalView.mClient != null) {
            // Macro tokens skip the non-macro sticky read; fold one-shot sticky modifiers in here
            // so findKeyRemap cannot consume them before shortcut routing sees them.
            stickyCtrl = mTerminalView.mClient.readControlKey();
            stickyAlt = mTerminalView.mClient.readAltKey();
            stickyShift = mTerminalView.mClient.readShiftKey();
            stickyFn = mTerminalView.mClient.readFnKey();
        }
        final boolean effectiveCtrlDown = ctrlDown || stickyCtrl;
        final boolean effectiveAltDown = altDown || stickyAlt;
        final boolean effectiveShiftDown = shiftDown || stickyShift;
        final boolean effectiveFnDown = fnDown || stickyFn;
        if (PRIMARY_KEY_CODES_FOR_STRINGS.containsKey(key)) {
            Integer keyCode = PRIMARY_KEY_CODES_FOR_STRINGS.get(key);
            if (keyCode == null) return;
            int metaState = 0;
            if (effectiveCtrlDown) metaState |= KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
            if (effectiveAltDown) metaState |= KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
            if (effectiveShiftDown) metaState |= KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
            if (effectiveFnDown) metaState |= KeyEvent.META_FUNCTION_ON;

            mTerminalView.sendExtraKey(keyCode, metaState);
        } else {
            TerminalSession terminalSession = mTerminalView.getCurrentSession();
            if (terminalSession != null && key.length() > 0
                && key.codePointCount(0, key.length()) == 1) {
                int codePoint = key.codePointAt(0);
                int keyCode = AndroidKeyEventAdapter.keyCodeForPrintableChar(codePoint);
                if (keyCode != 0) {
                    if (effectiveCtrlDown || effectiveAltDown || effectiveShiftDown) {
                        int metaState = 0;
                        if (effectiveCtrlDown) metaState |= KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
                        if (effectiveAltDown) metaState |= KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
                        if (effectiveShiftDown || AndroidKeyEventAdapter.printableCharNeedsShift(codePoint))
                            metaState |= KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
                        if (effectiveFnDown) metaState |= KeyEvent.META_FUNCTION_ON;
                        mTerminalView.sendExtraKey(keyCode, metaState);
                        return;
                    }
                    boolean needsShift = AndroidKeyEventAdapter.printableCharNeedsShift(codePoint)
                        || (codePoint >= 'A' && codePoint <= 'Z');
                    int metaState = needsShift
                        ? KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON : 0;
                    if (effectiveFnDown) metaState |= KeyEvent.META_FUNCTION_ON;
                    if (mTerminalView.handleExtraKeyChord(keyCode, metaState)) return;
                }
            }
            // not a control char
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                key.codePoints().forEach(codePoint -> {
                    mTerminalView.inputCodePoint(TerminalView.KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD, codePoint,
                        effectiveCtrlDown, effectiveAltDown);
                });
            } else {
                TerminalSession session = mTerminalView.getCurrentSession();
                if (session != null && key.length() > 0)
                    session.write(key);
            }
        }
    }

    @Override
    public boolean performExtraKeyButtonHapticFeedback(View view, ExtraKeyButton buttonInfo, MaterialButton button) {
        return false;
    }

}
