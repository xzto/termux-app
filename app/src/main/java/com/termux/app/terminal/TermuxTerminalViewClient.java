package com.termux.app.terminal;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.media.AudioManager;
import android.os.Environment;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Toast;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxOpenReceiver;
import com.termux.app.TermuxService;
import com.termux.shared.file.FileUtils;
import com.termux.shared.interact.MessageDialogUtils;
import com.termux.shared.interact.ShareUtils;
import com.termux.shared.shell.ShellUtils;
import com.termux.shared.termux.TermuxBootstrap;
import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase;
import com.termux.shared.termux.extrakeys.SpecialButton;
import com.termux.shared.android.AndroidUtils;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.activities.ReportActivity;
import com.termux.shared.models.ReportInfo;
import com.termux.app.models.UserAction;
import com.termux.app.terminal.io.KeyboardShortcut;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties;
import com.termux.shared.data.DataUtils;
import com.termux.shared.logger.Logger;
import com.termux.shared.markdown.MarkdownUtils;
import com.termux.shared.termux.TermuxUtils;
import com.termux.shared.termux.data.TermuxUrlUtils;
import com.termux.shared.view.KeyboardUtils;
import com.termux.shared.view.ViewUtils;
import com.termux.terminal.TerminalKeyRemap;
import com.termux.terminal.TerminalLinkPolicy;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalViewport;
import com.termux.view.AndroidKeyEventAdapter;
import com.termux.view.TerminalView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import androidx.drawerlayout.widget.DrawerLayout;

public class TermuxTerminalViewClient extends TermuxTerminalViewClientBase {

    final TermuxActivity mActivity;

    final TermuxTerminalSessionActivityClient mTermuxTerminalSessionActivityClient;

    /** Keeping track of the special keys acting as Ctrl and Fn for the soft keyboard and other hardware keys. */
    boolean mVirtualControlKeyDown, mVirtualFnKeyDown;

    private Runnable mShowSoftKeyboardRunnable;

    private boolean mShowSoftKeyboardIgnoreOnce;
    private boolean mShowSoftKeyboardWithDelayOnce;

    private boolean mTerminalCursorBlinkerStateAlreadySet;

    private List<KeyboardShortcut> mSessionShortcuts;
    private List<TerminalKeyRemap.Mapping> mKeyRemaps = Collections.emptyList();
    private final Set<Integer> mConsumedKeyCodes = new HashSet<>();
    private AlertDialog mHyperlinkActionsDialog;

    private static final int DEFAULT_SESSION_LIST_PAGE_SIZE = 5;
    private static final String LOG_TAG = "TermuxTerminalViewClient";

    public TermuxTerminalViewClient(TermuxActivity activity, TermuxTerminalSessionActivityClient termuxTerminalSessionActivityClient) {
        this.mActivity = activity;
        this.mTermuxTerminalSessionActivityClient = termuxTerminalSessionActivityClient;
        attachDrawerListener();
    }

    public TermuxActivity getActivity() {
        return mActivity;
    }

    /**
     * Should be called when mActivity.onCreate() is called
     */
    public void onCreate() {
        onReloadProperties();

        mActivity.getTerminalView().setTextSize(mActivity.getPreferences().getFontSize());
        mActivity.getTerminalView().setKeepScreenOn(mActivity.getPreferences().shouldKeepScreenOn());
    }

    /**
     * Should be called when mActivity.onStart() is called
     */
    public void onStart() {
        // Set {@link TerminalView#TERMINAL_VIEW_KEY_LOGGING_ENABLED} value
        // Also required if user changed the preference from {@link TermuxSettings} activity and returns
        boolean isTerminalViewKeyLoggingEnabled = mActivity.getPreferences().isTerminalViewKeyLoggingEnabled();
        mActivity.getTerminalView().setIsTerminalViewKeyLoggingEnabled(isTerminalViewKeyLoggingEnabled);

        // Piggyback on the terminal view key logging toggle for now, should add a separate toggle in future
        mActivity.getTermuxActivityRootView().setIsRootViewLoggingEnabled(isTerminalViewKeyLoggingEnabled);
        ViewUtils.setIsViewUtilsLoggingEnabled(isTerminalViewKeyLoggingEnabled);
    }

    /**
     * Should be called when mActivity.onResume() is called
     */
    public void onResume() {
        // Show the soft keyboard if required
        setSoftKeyboardState(true, mActivity.isActivityRecreated());

        mTerminalCursorBlinkerStateAlreadySet = false;

        TerminalSession currentSession = mActivity.getCurrentSession();
        if (currentSession != null && currentSession.getViewport() != null) {
            // Start terminal cursor blinking if enabled
            // If viewport is already set, then start blinker now, otherwise wait for onEmulatorSet()
            // event to start it. This is needed since onEmulatorSet() may not be called after
            // TermuxActivity is started after device display timeout with double tap and not power button.
            setTerminalCursorBlinkerState(true);
            mTerminalCursorBlinkerStateAlreadySet = true;
        }
    }

    /**
     * Should be called when mActivity.onStop() is called
     */
    public void onStop() {
        dismissHyperlinkActionsDialog();
        // Stop terminal cursor blinking if enabled
        setTerminalCursorBlinkerState(false);
        clearConsumedKeyCodes();
    }

    public void onWindowFocusChanged(boolean hasFocus) {
        if (!hasFocus) clearConsumedKeyCodes();
    }

    /**
     * Should be called when mActivity.onDestroy() is called
     */
    public void onDestroy() {
        dismissHyperlinkActionsDialog();
    }

    /**
     * Should be called when mActivity.reloadProperties() is called
     */
    public void onReloadProperties() {
        setSessionShortcuts();
        setKeyRemaps();
    }

    /**
     * Should be called when mActivity.reloadActivityStyling() is called
     */
    public void onReloadActivityStyling() {
        // Show the soft keyboard if required
        setSoftKeyboardState(false, true);

        // Start terminal cursor blinking if enabled
        setTerminalCursorBlinkerState(true);
    }

    /**
     * Should be called when {@link com.termux.view.TerminalView#getViewport()} is set
     */
    @Override
    public void onEmulatorSet() {
        if (!mTerminalCursorBlinkerStateAlreadySet) {
            // Start terminal cursor blinking if enabled
            // We need to wait for the first session to be attached that's set in
            // TermuxActivity.onServiceConnected() and then the multiple calls to TerminalView.updateSize()
            // where the final one eventually sets the viewport when width/height is not 0. Otherwise
            // blinker will not start again if TermuxActivity is started again after exiting it with
            // double back press. Check TerminalView.setTerminalCursorBlinkerState().
            setTerminalCursorBlinkerState(true);
            mTerminalCursorBlinkerStateAlreadySet = true;
        }
    }



    @Override
    public float onScale(float scale) {
        if (scale < 0.9f || scale > 1.1f) {
            boolean increase = scale > 1.f;
            changeFontSize(increase);
            return 1.0f;
        }
        return scale;
    }



    @Override
    public void onSingleTapUp(MotionEvent e) {
        TerminalSession session = mActivity.getCurrentSession();
        TerminalViewport viewport = session != null ? session.getViewport() : null;

        if (viewport != null && mActivity.getProperties().shouldOpenTerminalTranscriptURLOnClick()) {
            int[] columnAndRow = mActivity.getTerminalView().getColumnAndRow(e, true);
            String wordAtTap = viewport.getWordAtLocation(columnAndRow[0], columnAndRow[1]);
            LinkedHashSet<CharSequence> urlSet = TermuxUrlUtils.extractUrls(wordAtTap);

            if (!urlSet.isEmpty()) {
                String url = (String) urlSet.iterator().next();
                showHyperlinkActionsDialog(url);
                return;
            }
        }

        if (viewport != null && !viewport.isMouseTrackingActive() && !e.isFromSource(InputDevice.SOURCE_MOUSE)) {
            if (!KeyboardUtils.areDisableSoftKeyboardFlagsSet(mActivity))
                KeyboardUtils.showSoftKeyboard(mActivity, mActivity.getTerminalView());
            else
                Logger.logVerbose(LOG_TAG, "Not showing soft keyboard onSingleTapUp since its disabled");
        }
    }

    @Override
    public boolean onHyperlinkClick(String uri) {
        showHyperlinkActionsDialog(uri);
        return true;
    }

    @Override
    public boolean onHyperlinkLongPress(String uri) {
        showHyperlinkActionsDialog(uri);
        return true;
    }

    private void openHyperlink(String uri) {
        TerminalLinkPolicy.Result result = TerminalLinkPolicy.validate(uri);
        if (!result.isAllowed()) {
            Logger.logWarn(LOG_TAG, "Rejected hyperlink: " + result.getRejectionReason());
            showHyperlinkFailureToast();
            return;
        }
        if (result.getLocalFilePath() != null) {
            final File file = TerminalHyperlinkOpener.resolveLocalFile(result.getLocalFilePath(),
                TermuxOpenReceiver.getAllowedProviderRoots());
            if (file == null) {
                Logger.logWarn(LOG_TAG, "Rejected OSC 8 file hyperlink outside allowed roots or missing");
                showHyperlinkFailureToast();
                return;
            }
            TerminalHyperlinkOpener.openLocalFile(mActivity, file);
            return;
        }

        ShareUtils.openUrl(mActivity, result.getNormalizedUri());
    }

    @Override
    public void onTerminalViewDetached() {
        dismissHyperlinkActionsDialog();
    }

    private void showHyperlinkFailureToast() {
        Logger.showToast(mActivity, mActivity.getString(R.string.msg_open_hyperlink_failed), true);
    }

    private void showHyperlinkActionsDialog(final String uri) {
        TerminalLinkPolicy.Result result = TerminalLinkPolicy.validate(uri);
        if (!result.isAllowed()) {
            Logger.logWarn(LOG_TAG, "Rejected hyperlink prompt: " + result.getRejectionReason());
            showHyperlinkFailureToast();
            return;
        }
        final String displayUri = result.getNormalizedUri();
        dismissHyperlinkActionsDialog();
        AlertDialog dialog = new AlertDialog.Builder(mActivity)
            .setTitle(R.string.title_open_hyperlink)
            .setMessage(displayUri)
            .setPositiveButton(R.string.action_open_hyperlink, (d, which) -> openHyperlink(displayUri))
            .setNeutralButton(com.termux.shared.R.string.action_copy, (d, which) ->
                ShareUtils.copyTextToClipboard(mActivity, displayUri))
            .setNegativeButton(android.R.string.cancel, null)
            .create();
        dialog.setOnDismissListener(d -> {
            if (mHyperlinkActionsDialog == dialog) mHyperlinkActionsDialog = null;
        });
        mHyperlinkActionsDialog = dialog;
        dialog.show();
    }

    private void dismissHyperlinkActionsDialog() {
        if (mHyperlinkActionsDialog != null) {
            if (mHyperlinkActionsDialog.isShowing()) mHyperlinkActionsDialog.dismiss();
            mHyperlinkActionsDialog = null;
        }
    }

    @Override
    public boolean shouldBackButtonBeMappedToEscape() {
        return mActivity.getProperties().isBackKeyTheEscapeKey();
    }

    @Override
    public boolean shouldEnforceCharBasedInput() {
        return mActivity.getProperties().isEnforcingCharBasedInput();
    }

    @Override
    public boolean shouldUseCtrlSpaceWorkaround() {
        return mActivity.getProperties().isUsingCtrlSpaceWorkaround();
    }

    @Override
    public boolean isTerminalViewSelected() {
        return mActivity.getTerminalToolbarViewPager() == null || mActivity.isTerminalViewSelected() || mActivity.getTerminalView().hasFocus();
    }



    @Override
    public void copyModeChanged(boolean copyMode) {
        // Disable drawer while copying.
        mActivity.getDrawer().setDrawerLockMode(copyMode ? DrawerLayout.LOCK_MODE_LOCKED_CLOSED : DrawerLayout.LOCK_MODE_UNLOCKED);
    }



    @SuppressLint("RtlHardcoded")
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession currentSession) {
        // A fresh down event makes any stale swallowed down for this key obsolete.
        mConsumedKeyCodes.remove(keyCode);

        if (keyCode == KeyEvent.KEYCODE_ESCAPE && closeDrawerOnEscape()) {
            consumeExtraKeyModifiers();
            return consumeKeyDown(keyCode, e);
        }

        if (handleVirtualKeys(keyCode, e, true)) return true;

        if (handleSessionManagerKey(keyCode, e)) return true;

        if (keyCode == KeyEvent.KEYCODE_ENTER && currentSession != null && !currentSession.isRunning()) {
            consumeExtraKeyModifiers();
            mTermuxTerminalSessionActivityClient.removeFinishedSession(currentSession);
            return consumeKeyDown(keyCode, e);
        }

        if (e.getAction() != KeyEvent.ACTION_MULTIPLE) {
            int codePoint = getSessionShortcutCodePoint(keyCode, e);
            boolean ctrlDown = e.isCtrlPressed() || peekExtraKeysSpecialButton(SpecialButton.CTRL) || readControlKey();
            boolean shiftDown = e.isShiftPressed() || peekExtraKeysSpecialButton(SpecialButton.SHIFT) || readShiftKey();
            boolean altDown = e.isAltPressed() || peekExtraKeysSpecialButton(SpecialButton.ALT) || readAltKey();

            KeyboardShortcut shortcut = KeyboardShortcut.find(mSessionShortcuts, codePoint,
                ctrlDown, shiftDown, altDown);
            if (shortcut != null) {
                consumeExtraKeyModifiers();
                consumeKeyDown(keyCode, e);
                if (e.getRepeatCount() == 0) handleSessionShortcut(shortcut);
                return true;
            }
        }

        if (!mActivity.getProperties().areHardwareKeyboardShortcutsDisabled() &&
            e.isCtrlPressed() && e.isAltPressed()) {
            // Get the unmodified code point:
            int unicodeChar = e.getUnicodeChar(0);
            boolean shiftDown = e.isShiftPressed() || peekExtraKeysSpecialButton(SpecialButton.SHIFT) || readShiftKey();

            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN || unicodeChar == 'n'/* next */) {
                mTermuxTerminalSessionActivityClient.switchToSession(true);
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_UP || unicodeChar == 'p' /* previous */) {
                mTermuxTerminalSessionActivityClient.switchToSession(false);
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                mActivity.getDrawer().openDrawer(Gravity.LEFT);
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                mActivity.getDrawer().closeDrawers();
            } else if (unicodeChar == 'k'/* keyboard */) {
                onToggleSoftKeyboardRequest();
            } else if (unicodeChar == 'm'/* menu */) {
                mActivity.getTerminalView().showContextMenu();
            } else if (unicodeChar == 'r'/* rename */) {
                mTermuxTerminalSessionActivityClient.renameSession(currentSession);
            } else if (unicodeChar == 'c'/* create */) {
                mTermuxTerminalSessionActivityClient.addNewSession(false, null);
            } else if (unicodeChar == 'u' /* urls */) {
                showUrlSelection();
            } else if (unicodeChar == 'v') {
                doPaste();
            } else if (unicodeChar == '+' || e.getUnicodeChar(KeyEvent.META_SHIFT_ON) == '+') {
                // We also check for the shifted char here since shift may be required to produce '+',
                // see https://github.com/termux/termux-api/issues/2
                changeFontSize(true);
            } else if (unicodeChar == '-') {
                changeFontSize(false);
            } else if (shiftDown && (getSessionNumberForKeyCode(keyCode) > 0
                    || getSessionNumberForCodePoint(unicodeChar) > 0)) {
                // Alt+Ctrl+Shift+number is a terminal chord, not a session switch.
                return false;
            } else if (unicodeChar >= '1' && unicodeChar <= '9') {
                int index = unicodeChar - '1';
                mTermuxTerminalSessionActivityClient.switchToSession(index);
            } else {
                return false;
            }
            consumeExtraKeyModifiers();
            return consumeKeyDown(keyCode, e);
        }

        return false;

    }



    @Override
    public boolean onKeyUp(int keyCode, KeyEvent e) {
        // If viewport is not set, like if bootstrap installation failed and user dismissed the error
        // dialog, then just exit the activity, otherwise they will be stuck in a broken state.
        TerminalSession currentSession = mActivity.getCurrentSession();
        if (keyCode == KeyEvent.KEYCODE_BACK && (currentSession == null || currentSession.getViewport() == null)) {
            mActivity.finishActivityIfNotFinishing();
            return true;
        }

        if (mConsumedKeyCodes.remove(keyCode)) {
            return true;
        }

        return handleVirtualKeys(keyCode, e, false);
    }

    /** Handle dedicated volume buttons as virtual keys if applicable. */
    private boolean handleVirtualKeys(int keyCode, KeyEvent event, boolean down) {
        InputDevice inputDevice = event.getDevice();
        if (mActivity.getProperties().areVirtualVolumeKeysDisabled()) {
            return false;
        } else if (inputDevice != null && inputDevice.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
            // Do not steal dedicated buttons from a full external keyboard.
            return false;
        } else if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            mVirtualControlKeyDown = down;
            return true;
        } else if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            mVirtualFnKeyDown = down;
            return true;
        }
        return false;
    }



    @Override
    public boolean peekControlKey() {
        return peekExtraKeysSpecialButton(SpecialButton.CTRL) || mVirtualControlKeyDown;
    }

    @Override
    public boolean peekAltKey() {
        return peekExtraKeysSpecialButton(SpecialButton.ALT);
    }

    @Override
    public boolean peekShiftKey() {
        return peekExtraKeysSpecialButton(SpecialButton.SHIFT);
    }

    @Override
    public boolean readControlKey() {
        return readExtraKeysSpecialButton(SpecialButton.CTRL) || mVirtualControlKeyDown;
    }

    @Override
    public boolean readStickyControlKey() {
        return readExtraKeysSpecialButton(SpecialButton.CTRL);
    }

    @Override
    public boolean isVirtualControlKeyDown() {
        return mVirtualControlKeyDown;
    }

    @Override
    public boolean readAltKey() {
        return readExtraKeysSpecialButton(SpecialButton.ALT);
    }

    @Override
    public boolean readShiftKey() {
        return readExtraKeysSpecialButton(SpecialButton.SHIFT);
    }

    @Override
    public boolean readFnKey() {
        return readExtraKeysSpecialButton(SpecialButton.FN);
    }

    @Override
    public List<TerminalKeyRemap.Mapping> getKeyRemaps() {
        return mKeyRemaps;
    }

    @Override
    public boolean onKeyRemapAction(TerminalKeyRemap.Action action, TerminalSession session) {
        if (action == null) return false;
        switch (action) {
            case COPY:
                copySelectedText(session != null ? session : mActivity.getCurrentSession());
                return true;
            case PASTE:
                doPaste(session != null ? session : mActivity.getCurrentSession());
                return true;
            default:
                return false;
        }
    }

    private void copySelectedText(TerminalSession session) {
        TerminalView terminalView = mActivity.getTerminalView();
        if (terminalView == null || session == null) return;
        String selectedText = terminalView.getSelectedText();
        if (DataUtils.isNullOrEmpty(selectedText)) return;
        session.onCopyTextToClipboard(selectedText);
        terminalView.stopTextSelectionMode();
    }

    public boolean readExtraKeysSpecialButton(SpecialButton specialButton) {
        if (mActivity.getExtraKeysView() == null) return false;
        Boolean state = mActivity.getExtraKeysView().readSpecialButton(specialButton, true);
        if (state == null) {
            Logger.logError(LOG_TAG,"Failed to read an unregistered " + specialButton + " special button value from extra keys.");
            return false;
        }
        return state;
    }

    /** Read a sticky extra-keys modifier without consuming it for the current key event. */
    private boolean peekExtraKeysSpecialButton(SpecialButton specialButton) {
        if (mActivity.getExtraKeysView() == null) return false;
        Boolean state = mActivity.getExtraKeysView().readSpecialButton(specialButton, false);
        return state != null && state;
    }

    /** Consume one-shot extra-keys modifiers after a handled shortcut or session-manager key. */
    private void consumeExtraKeyModifiers() {
        readExtraKeysSpecialButton(SpecialButton.CTRL);
        readExtraKeysSpecialButton(SpecialButton.ALT);
        readExtraKeysSpecialButton(SpecialButton.SHIFT);
        readExtraKeysSpecialButton(SpecialButton.FN);
    }

    @Override
    public boolean onLongPress(MotionEvent event) {
        return false;
    }



    @Override
    public boolean onCodePoint(final int codePoint, boolean ctrlDown, TerminalSession session) {
        return onCodePoint(codePoint, ctrlDown, readAltKey(), session);
    }

    @Override
    public boolean onCodePoint(final int codePoint, boolean ctrlDown, boolean altDown, TerminalSession session) {
        if (codePoint == 27 && closeDrawerOnEscape()) {
            consumeExtraKeyModifiers();
            return true;
        }

        if (handleSessionManagerCodePoint(codePoint, ctrlDown, altDown)) {
            consumeExtraKeyModifiers();
            return true;
        }

        if (mVirtualFnKeyDown) {
            int resultingKeyCode = -1;
            int resultingCodePoint = -1;
            boolean fnAltDown = false;
            int lowerCase = Character.toLowerCase(codePoint);
            switch (lowerCase) {
                // Arrow keys.
                case 'w':
                    resultingKeyCode = KeyEvent.KEYCODE_DPAD_UP;
                    break;
                case 'a':
                    resultingKeyCode = KeyEvent.KEYCODE_DPAD_LEFT;
                    break;
                case 's':
                    resultingKeyCode = KeyEvent.KEYCODE_DPAD_DOWN;
                    break;
                case 'd':
                    resultingKeyCode = KeyEvent.KEYCODE_DPAD_RIGHT;
                    break;

                // Page up and down.
                case 'p':
                    resultingKeyCode = KeyEvent.KEYCODE_PAGE_UP;
                    break;
                case 'n':
                    resultingKeyCode = KeyEvent.KEYCODE_PAGE_DOWN;
                    break;

                // Some special keys:
                case 't':
                    resultingKeyCode = KeyEvent.KEYCODE_TAB;
                    break;
                case 'i':
                    resultingKeyCode = KeyEvent.KEYCODE_INSERT;
                    break;
                case 'h':
                    resultingCodePoint = '~';
                    break;

                // Special characters to input.
                case 'u':
                    resultingCodePoint = '_';
                    break;
                case 'l':
                    resultingCodePoint = '|';
                    break;

                // Function keys.
                case '1':
                case '2':
                case '3':
                case '4':
                case '5':
                case '6':
                case '7':
                case '8':
                case '9':
                    resultingKeyCode = (codePoint - '1') + KeyEvent.KEYCODE_F1;
                    break;
                case '0':
                    resultingKeyCode = KeyEvent.KEYCODE_F10;
                    break;

                // Other special keys.
                case 'e':
                    resultingCodePoint = /*Escape*/ 27;
                    break;
                case '.':
                    resultingCodePoint = /*^.*/ 28;
                    break;

                case 'b': // alt+b, jumping backward in readline.
                case 'f': // alf+f, jumping forward in readline.
                case 'x': // alt+x, common in emacs.
                    resultingCodePoint = lowerCase;
                    fnAltDown = true;
                    break;

                // Volume control.
                case 'v':
                    resultingCodePoint = -1;
                    AudioManager audio = (AudioManager) mActivity.getSystemService(Context.AUDIO_SERVICE);
                    audio.adjustSuggestedStreamVolume(AudioManager.ADJUST_SAME, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI);
                    break;

                // Writing mode:
                case 'q':
                case 'k':
                    mActivity.toggleTerminalToolbar();
                    mVirtualFnKeyDown=false; // force disable fn key down to restore keyboard input into terminal view, fixes termux/termux-app#1420
                    break;
            }

            if (resultingKeyCode != -1) {
                if (session != null) {
                    KeyEvent event = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, resultingKeyCode, 0, 0);
                    AndroidKeyEventAdapter.Result mapped = new AndroidKeyEventAdapter()
                        .map(event, false, false, false, false, false);
                    if (mapped != null && mapped.isKeyEvent()) session.sendKeyTap(mapped.keyEvent);
                }
            } else if (resultingCodePoint != -1) {
                session.writeCodePoint(fnAltDown, resultingCodePoint);
            }
            return true;
        } else if (ctrlDown) {
            if (altDown || readAltKey()) return false;

            if (codePoint == 106 /* Ctrl+j or \n */ && session != null && !session.isRunning()) {
                consumeExtraKeyModifiers();
                mTermuxTerminalSessionActivityClient.removeFinishedSession(session);
                return true;
            }

            // Hardware KeyEvents are matched in onKeyDown with full modifiers. This fallback keeps
            // virtual keyboard and extra-key code point input working; shifted code points only
            // match Ctrl+Shift+<key>.
            boolean shiftDown = readShiftKey()
                || codePoint != Character.toLowerCase(codePoint)
                || isShiftedPunctuationCodePoint(codePoint);
            KeyboardShortcut shortcut = KeyboardShortcut.find(mSessionShortcuts, codePoint, true, shiftDown, altDown);
            if (shortcut != null && handleSessionShortcut(shortcut)) {
                consumeExtraKeyModifiers();
                return true;
            }

            int sessionNumber = getSessionNumberForCodePoint(codePoint);
            if (sessionNumber >= 1 && sessionNumber <= 10 && (shiftDown || isShiftedDigitCodePoint(codePoint))) {
                int digitCodePoint = getSessionDigitCodePoint(sessionNumber);
                if (digitCodePoint >= 0) {
                    KeyboardShortcut digitShortcut = KeyboardShortcut.find(mSessionShortcuts,
                        digitCodePoint, true, true, altDown);
                    if (digitShortcut != null && handleSessionShortcut(digitShortcut)) {
                        consumeExtraKeyModifiers();
                        return true;
                    }
                }
            }
        }

        return false;
    }

    private static int getSessionShortcutCodePoint(int keyCode, KeyEvent event) {
        int sessionNumber = getSessionNumberForKeyCode(keyCode);
        if (sessionNumber >= 1) return getSessionDigitCodePoint(sessionNumber);
        if (keyCode == KeyEvent.KEYCODE_DEL) return TermuxPropertyConstants.SHORTCUT_KEY_BACKSPACE_CODEPOINT;
        int codePoint = event.getUnicodeChar(0);
        if (codePoint > 0) return codePoint;
        if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z)
            return 'a' + (keyCode - KeyEvent.KEYCODE_A);
        return -1;
    }

    private static int getSessionNumberForKeyCode(int keyCode) {
        if (keyCode == KeyEvent.KEYCODE_0) return 10;
        if (keyCode >= KeyEvent.KEYCODE_1 && keyCode <= KeyEvent.KEYCODE_9)
            return keyCode - KeyEvent.KEYCODE_1 + 1;
        if (keyCode == KeyEvent.KEYCODE_NUMPAD_0) return 10;
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_1 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9)
            return keyCode - KeyEvent.KEYCODE_NUMPAD_1 + 1;
        return -1;
    }

    private static int getSessionNumberForCodePoint(int codePoint) {
        if (codePoint >= '1' && codePoint <= '9') return codePoint - '0';
        if (codePoint == '0') return 10;
        switch (codePoint) {
            case '!': return 1;
            case '@': return 2;
            case '#': return 3;
            case '$': return 4;
            case '%': return 5;
            case '^': return 6;
            case '&': return 7;
            case '*': return 8;
            case '(': return 9;
            case ')': return 10;
            default: return -1;
        }
    }

    private static int getSessionDigitCodePoint(int sessionNumber) {
        if (sessionNumber == 10) return '0';
        if (sessionNumber >= 1 && sessionNumber <= 9) return '0' + sessionNumber;
        return -1;
    }

    private static boolean isShiftedDigitCodePoint(int codePoint) {
        switch (codePoint) {
            case '!': case '@': case '#': case '$':
            case '%': case '^': case '&': case '*':
            case '(': case ')':
                return true;
            default:
                return false;
        }
    }

    private static boolean isShiftedPunctuationCodePoint(int codePoint) {
        return codePoint == '+' || codePoint == '_';
    }

    private void switchToSession(int index) {
        if (mTermuxTerminalSessionActivityClient != null)
            mTermuxTerminalSessionActivityClient.switchToSession(index);
    }

    private boolean consumeKeyDown(int keyCode, KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_UP) mConsumedKeyCodes.add(keyCode);
        return true;
    }

    private void clearConsumedKeyCodes() {
        mConsumedKeyCodes.clear();
    }

    private void attachDrawerListener() {
        DrawerLayout drawer = mActivity.getDrawer();
        if (drawer == null) return;
        drawer.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
            @Override
            public void onDrawerOpened(View drawerView) {
                highlightCurrentSessionInDrawer();
            }
        });
    }

    private boolean handleSessionManagerKey(int keyCode, KeyEvent e) {
        if (!isDrawerOpen()) return false;

        boolean ctrlDown = e.isCtrlPressed() || peekExtraKeysSpecialButton(SpecialButton.CTRL) || readControlKey();
        boolean shiftDown = e.isShiftPressed() || peekExtraKeysSpecialButton(SpecialButton.SHIFT) || readShiftKey();
        boolean altDown = e.isAltPressed() || peekExtraKeysSpecialButton(SpecialButton.ALT) || readAltKey();

        if (!ctrlDown && !shiftDown && !altDown) {
            int sessionNumber = getSessionNumberForKeyCode(keyCode);
            if (sessionNumber >= 0) {
                consumeExtraKeyModifiers();
                if (e.getRepeatCount() == 0) activateSessionFromSessionManager(sessionNumber - 1);
                return consumeKeyDown(keyCode, e);
            }
            if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                consumeExtraKeyModifiers();
                if (e.getRepeatCount() == 0) activateHighlightedSessionFromSessionManager();
                return consumeKeyDown(keyCode, e);
            }
        }

        if (!ctrlDown && !altDown) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_PAGE_UP:
                case KeyEvent.KEYCODE_PAGE_DOWN:
                case KeyEvent.KEYCODE_MOVE_HOME:
                case KeyEvent.KEYCODE_MOVE_END:
                    ListView listView = getSessionsListView();
                    int count = getSessionListCount(listView);
                    if (listView != null && count > 0) {
                        int current = getHighlightedSessionIndex(listView, count);
                        int target = current;
                        switch (keyCode) {
                            case KeyEvent.KEYCODE_DPAD_UP:
                                target = current < 0 ? 0 : Math.max(0, current - 1);
                                break;
                            case KeyEvent.KEYCODE_DPAD_DOWN:
                                target = current < 0 ? 0 : Math.min(count - 1, current + 1);
                                break;
                            case KeyEvent.KEYCODE_PAGE_UP:
                                target = current < 0 ? 0 : Math.max(0, current - getSessionListPageSize(listView));
                                break;
                            case KeyEvent.KEYCODE_PAGE_DOWN:
                                target = current < 0 ? 0 : Math.min(count - 1, current + getSessionListPageSize(listView));
                                break;
                            case KeyEvent.KEYCODE_MOVE_HOME:
                                target = 0;
                                break;
                            case KeyEvent.KEYCODE_MOVE_END:
                                target = count - 1;
                                break;
                        }
                        setHighlightedSessionIndex(listView, target);
                    }
                    consumeExtraKeyModifiers();
                    return consumeKeyDown(keyCode, e);
            }
        }

        return false;
    }

    private boolean handleSessionManagerCodePoint(int codePoint, boolean ctrlDown, boolean altDown) {
        if (!isDrawerOpen()) return false;
        if (altDown || peekExtraKeysSpecialButton(SpecialButton.ALT)
            || peekExtraKeysSpecialButton(SpecialButton.SHIFT)
            || peekExtraKeysSpecialButton(SpecialButton.FN)) return false;

        // IMEs commit Enter as '\n', which TerminalView maps to Ctrl+M ('m'); Ctrl+J ('j')/106
        // is the other common Enter encoding.
        boolean imeEnter = ctrlDown && (codePoint == 'm' || codePoint == 106);
        if (imeEnter || (!ctrlDown && (codePoint == '\r' || codePoint == '\n'))) {
            activateHighlightedSessionFromSessionManager();
            return true;
        }
        if (ctrlDown) return false;

        int sessionNumber = codePoint == '0' ? 10
            : (codePoint >= '1' && codePoint <= '9' ? codePoint - '0' : -1);
        if (sessionNumber >= 1 && sessionNumber <= 10) {
            activateSessionFromSessionManager(sessionNumber - 1);
            return true;
        }
        return false;
    }

    private void activateHighlightedSessionFromSessionManager() {
        ListView listView = getSessionsListView();
        int count = getSessionListCount(listView);
        int index = getHighlightedSessionIndex(listView, count);
        if (index < 0 && count > 0) index = 0;
        if (index >= 0 && index < count) switchToSession(index);
        closeDrawer();
    }

    private void activateSessionFromSessionManager(int index) {
        int count = getSessionListCount(getSessionsListView());
        if (index >= 0 && index < count) switchToSession(index);
        closeDrawer();
    }

    private void highlightCurrentSessionInDrawer() {
        ListView listView = getSessionsListView();
        if (listView == null) return;
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;
        int count = getSessionListCount(listView);
        int index = service.getIndexOfSession(mActivity.getCurrentSession());
        if (index >= 0 && index < count) setHighlightedSessionIndex(listView, index);
    }

    private ListView getSessionsListView() {
        return mActivity.findViewById(R.id.terminal_sessions_list);
    }

    private int getSessionListCount(ListView listView) {
        if (listView != null && listView.getAdapter() != null) return listView.getAdapter().getCount();
        TermuxService service = mActivity.getTermuxService();
        return service != null ? service.getTermuxSessionsSize() : 0;
    }

    private int getHighlightedSessionIndex(ListView listView, int count) {
        int checked = listView != null ? listView.getCheckedItemPosition() : -1;
        if (checked >= 0 && checked < count) return checked;
        TermuxService service = mActivity.getTermuxService();
        if (service != null) {
            int current = service.getIndexOfSession(mActivity.getCurrentSession());
            if (current >= 0 && current < count) return current;
        }
        return -1;
    }

    private static int getSessionListPageSize(ListView listView) {
        if (listView == null) return 1;
        int childCount = listView.getChildCount();
        if (childCount > 0) return childCount;

        int listHeight = listView.getHeight();
        if (listHeight > 0) {
            TypedValue rowHeight = new TypedValue();
            if (listView.getContext().getTheme().resolveAttribute(
                    android.R.attr.listPreferredItemHeight, rowHeight, true)
                && rowHeight.type == TypedValue.TYPE_DIMENSION) {
                int rowHeightPx = TypedValue.complexToDimensionPixelSize(
                    rowHeight.data, listView.getResources().getDisplayMetrics());
                if (rowHeightPx > 0) return Math.max(1, listHeight / rowHeightPx);
            }
        }
        return DEFAULT_SESSION_LIST_PAGE_SIZE;
    }

    private void setHighlightedSessionIndex(ListView listView, int index) {
        if (index < 0) return;
        listView.setItemChecked(index, true);
        listView.setSelection(index);
    }

    private boolean isDrawerOpen() {
        DrawerLayout drawer = mActivity.getDrawer();
        return drawer != null && drawer.isDrawerOpen(Gravity.LEFT);
    }

    private void closeDrawer() {
        DrawerLayout drawer = mActivity.getDrawer();
        if (drawer != null) drawer.closeDrawer(Gravity.LEFT);
    }

    private boolean handleSessionShortcut(KeyboardShortcut shortcut) {
        switch (shortcut.shortcutAction) {
            case TermuxPropertyConstants.ACTION_SHORTCUT_CREATE_SESSION:
                mTermuxTerminalSessionActivityClient.addNewSession(false, null);
                return true;
            case TermuxPropertyConstants.ACTION_SHORTCUT_NEXT_SESSION:
                mTermuxTerminalSessionActivityClient.switchToSession(true);
                return true;
            case TermuxPropertyConstants.ACTION_SHORTCUT_PREVIOUS_SESSION:
                mTermuxTerminalSessionActivityClient.switchToSession(false);
                return true;
            case TermuxPropertyConstants.ACTION_SHORTCUT_RENAME_SESSION:
                mTermuxTerminalSessionActivityClient.renameSession(mActivity.getCurrentSession());
                return true;
            case TermuxPropertyConstants.ACTION_SHORTCUT_SESSION_MANAGER:
                mActivity.getDrawer().openDrawer(Gravity.LEFT);
                highlightCurrentSessionInDrawer();
                return true;
            case TermuxPropertyConstants.ACTION_SHORTCUT_KILL_SESSION:
                if (mTermuxTerminalSessionActivityClient != null)
                    mTermuxTerminalSessionActivityClient.showKillSessionDialog(mActivity.getCurrentSession());
                return true;
            case TermuxPropertyConstants.ACTION_SHORTCUT_FONT_SIZE_INCREASE:
                changeFontSize(true);
                return true;
            case TermuxPropertyConstants.ACTION_SHORTCUT_FONT_SIZE_DECREASE:
                changeFontSize(false);
                return true;
            case TermuxPropertyConstants.ACTION_SHORTCUT_FONT_SIZE_RESET:
                resetFontSize();
                return true;
            default:
                if (shortcut.shortcutAction >= TermuxPropertyConstants.ACTION_SHORTCUT_SELECT_SESSION_1
                    && shortcut.shortcutAction <= TermuxPropertyConstants.ACTION_SHORTCUT_SELECT_SESSION_10) {
                    switchToSession(shortcut.shortcutAction - TermuxPropertyConstants.ACTION_SHORTCUT_SELECT_SESSION_1);
                    return true;
                }
                return false;
        }
    }

    private boolean closeDrawerOnEscape() {
        DrawerLayout drawer = mActivity.getDrawer();
        if (drawer == null || !drawer.isDrawerOpen(Gravity.LEFT)) return false;
        drawer.closeDrawer(Gravity.LEFT);
        return true;
    }

    /**
     * Set the terminal sessions shortcuts.
     */
    private void setSessionShortcuts() {
        setSessionShortcuts(mActivity.getProperties());
    }

    private void setKeyRemaps() {
        setKeyRemaps(mActivity.getProperties());
    }

    void setKeyRemaps(TermuxSharedProperties properties) {
        List<TerminalKeyRemap.Mapping> remaps = properties != null ? properties.getKeyRemaps() : null;
        mKeyRemaps = remaps != null ? remaps : Collections.emptyList();
    }

    void setSessionShortcuts(TermuxSharedProperties properties) {
        mSessionShortcuts = new ArrayList<>();

        // The {@link TermuxPropertyConstants#MAP_SESSION_SHORTCUTS} stores the session shortcut key and action pair
        for (Map.Entry<String, Integer> entry : TermuxPropertyConstants.MAP_SESSION_SHORTCUTS.entrySet()) {
            String value = properties.getPropertyValue(entry.getKey(), null, true);
            TermuxSharedProperties.SessionShortcut shortcut =
                TermuxSharedProperties.parseSessionShortcut(entry.getKey(), value);
            if (shortcut != null)
                mSessionShortcuts.add(new KeyboardShortcut(shortcut.codePoint, shortcut.shiftRequired, entry.getValue()));
        }
    }





    public void changeFontSize(boolean increase) {
        if (mActivity == null || mActivity.getPreferences() == null) return;
        mActivity.getPreferences().changeFontSize(increase);
        if (mActivity.getTerminalView() != null)
            mActivity.getTerminalView().setTextSize(mActivity.getPreferences().getFontSize());
    }

    public void resetFontSize() {
        if (mActivity == null || mActivity.getPreferences() == null) return;
        mActivity.getPreferences().resetFontSize();
        if (mActivity.getTerminalView() != null)
            mActivity.getTerminalView().setTextSize(mActivity.getPreferences().getFontSize());
    }



    /**
     * Called when user requests the soft keyboard to be toggled via "KEYBOARD" toggle button in
     * drawer or extra keys, or with ctrl+alt+k hardware keyboard shortcut.
     */
    public void onToggleSoftKeyboardRequest() {
        // If soft keyboard toggle behaviour is enable/disabled
        if (mActivity.getProperties().shouldEnableDisableSoftKeyboardOnToggle()) {
            // If soft keyboard is visible
            if (!KeyboardUtils.areDisableSoftKeyboardFlagsSet(mActivity)) {
                Logger.logVerbose(LOG_TAG, "Disabling soft keyboard on toggle");
                mActivity.getPreferences().setSoftKeyboardEnabled(false);
                KeyboardUtils.disableSoftKeyboard(mActivity, mActivity.getTerminalView());
            } else {
                // Show with a delay, otherwise pressing keyboard toggle won't show the keyboard after
                // switching back from another app if keyboard was previously disabled by user.
                // Also request focus, since it wouldn't have been requested at startup by
                // setSoftKeyboardState if keyboard was disabled. #2112
                Logger.logVerbose(LOG_TAG, "Enabling soft keyboard on toggle");
                mActivity.getPreferences().setSoftKeyboardEnabled(true);
                KeyboardUtils.clearDisableSoftKeyboardFlags(mActivity);
                if(mShowSoftKeyboardWithDelayOnce) {
                    mShowSoftKeyboardWithDelayOnce = false;
                    mActivity.getTerminalView().postDelayed(getShowSoftKeyboardRunnable(), 500);
                    mActivity.getTerminalView().requestFocus();
                } else
                    KeyboardUtils.showSoftKeyboard(mActivity, mActivity.getTerminalView());
            }
        }
        // If soft keyboard toggle behaviour is show/hide
        else {
            // If soft keyboard is disabled by user for Termux
            if (!mActivity.getPreferences().isSoftKeyboardEnabled()) {
                Logger.logVerbose(LOG_TAG, "Maintaining disabled soft keyboard on toggle");
                KeyboardUtils.disableSoftKeyboard(mActivity, mActivity.getTerminalView());
            } else {
                Logger.logVerbose(LOG_TAG, "Showing/Hiding soft keyboard on toggle");
                KeyboardUtils.clearDisableSoftKeyboardFlags(mActivity);
                KeyboardUtils.toggleSoftKeyboard(mActivity);
            }
        }
    }

    public void setSoftKeyboardState(boolean isStartup, boolean isReloadTermuxProperties) {
        boolean noShowKeyboard = false;

        // Requesting terminal view focus is necessary regardless of if soft keyboard is to be
        // disabled or hidden at startup, otherwise if hardware keyboard is attached and user
        // starts typing on hardware keyboard without tapping on the terminal first, then a colour
        // tint will be added to the terminal as highlight for the focussed view. Test with a light
        // theme. For android 8.+, the "defaultFocusHighlightEnabled" attribute is also set to false
        // in TerminalView layout to fix the issue.

        // If soft keyboard is disabled by user for Termux (check function docs for Termux behaviour info)
        if (KeyboardUtils.shouldSoftKeyboardBeDisabled(mActivity,
            mActivity.getPreferences().isSoftKeyboardEnabled(),
            mActivity.getPreferences().isSoftKeyboardEnabledOnlyIfNoHardware())) {
            Logger.logVerbose(LOG_TAG, "Maintaining disabled soft keyboard");
            KeyboardUtils.disableSoftKeyboard(mActivity, mActivity.getTerminalView());
            mActivity.getTerminalView().requestFocus();
            noShowKeyboard = true;
            // Delay is only required if onCreate() is called like when Termux app is exited with
            // double back press, not when Termux app is switched back from another app and keyboard
            // toggle is pressed to enable keyboard
            if (isStartup && mActivity.isOnResumeAfterOnCreate())
                mShowSoftKeyboardWithDelayOnce = true;
        } else {
            // Set flag to automatically push up TerminalView when keyboard is opened instead of showing over it
            KeyboardUtils.setSoftInputModeAdjustResize(mActivity);

            // Clear any previous flags to disable soft keyboard in case setting updated
            KeyboardUtils.clearDisableSoftKeyboardFlags(mActivity);

            // If soft keyboard is to be hidden on startup
            if (isStartup && mActivity.getProperties().shouldSoftKeyboardBeHiddenOnStartup()) {
                Logger.logVerbose(LOG_TAG, "Hiding soft keyboard on startup");
                // Required to keep keyboard hidden when Termux app is switched back from another app
                KeyboardUtils.setSoftKeyboardAlwaysHiddenFlags(mActivity);

                KeyboardUtils.hideSoftKeyboard(mActivity, mActivity.getTerminalView());
                mActivity.getTerminalView().requestFocus();
                noShowKeyboard = true;
                // Required to keep keyboard hidden on app startup
                mShowSoftKeyboardIgnoreOnce = true;
            }
        }

        mActivity.getTerminalView().setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View view, boolean hasFocus) {
                clearConsumedKeyCodes();
                // Force show soft keyboard if TerminalView or toolbar text input view has
                // focus and close it if they don't
                boolean textInputViewHasFocus = false;
                final EditText textInputView =  mActivity.findViewById(R.id.terminal_toolbar_text_input);
                if (textInputView != null) textInputViewHasFocus = textInputView.hasFocus();

                if (hasFocus || textInputViewHasFocus) {
                    if (mShowSoftKeyboardIgnoreOnce) {
                        mShowSoftKeyboardIgnoreOnce = false; return;
                    }
                    Logger.logVerbose(LOG_TAG, "Showing soft keyboard on focus change");
                } else {
                    Logger.logVerbose(LOG_TAG, "Hiding soft keyboard on focus change");
                }

                KeyboardUtils.setSoftKeyboardVisibility(getShowSoftKeyboardRunnable(), mActivity, mActivity.getTerminalView(), hasFocus || textInputViewHasFocus);
            }
        });

        // Do not force show soft keyboard if termux-reload-settings command was run with hardware keyboard
        // or soft keyboard is to be hidden or is disabled
        if (!isReloadTermuxProperties && !noShowKeyboard) {
            // Request focus for TerminalView
            // Also show the keyboard, since onFocusChange will not be called if TerminalView already
            // had focus on startup to show the keyboard, like when opening url with context menu
            // "Select URL" long press and returning to Termux app with back button. This
            // will also show keyboard even if it was closed before opening url. #2111
            Logger.logVerbose(LOG_TAG, "Requesting TerminalView focus and showing soft keyboard");
            mActivity.getTerminalView().requestFocus();
            mActivity.getTerminalView().postDelayed(getShowSoftKeyboardRunnable(), 300);
        }
    }

    private Runnable getShowSoftKeyboardRunnable() {
        if (mShowSoftKeyboardRunnable == null) {
            mShowSoftKeyboardRunnable = () -> {
                KeyboardUtils.showSoftKeyboard(mActivity, mActivity.getTerminalView());
            };
        }
        return mShowSoftKeyboardRunnable;
    }



    public void setTerminalCursorBlinkerState(boolean start) {
        if (start) {
            // If set/update the cursor blinking rate is successful, then enable cursor blinker
            if (mActivity.getTerminalView().setTerminalCursorBlinkerRate(mActivity.getProperties().getTerminalCursorBlinkRate()))
                mActivity.getTerminalView().setTerminalCursorBlinkerState(true, true);
            else
                Logger.logError(LOG_TAG,"Failed to start cursor blinker");
        } else {
            // Disable cursor blinker
            mActivity.getTerminalView().setTerminalCursorBlinkerState(false, true);
        }
    }



    public void shareSessionTranscript() {
        TerminalSession session = mActivity.getCurrentSession();
        if (session == null) return;

        String transcriptText = ShellUtils.getTerminalSessionTranscriptText(session, false, true);
        if (transcriptText == null) return;

        // See https://github.com/termux/termux-app/issues/1166.
        transcriptText = DataUtils.getTruncatedCommandOutput(transcriptText, DataUtils.TRANSACTION_SIZE_LIMIT_IN_BYTES, false, true, false).trim();
        ShareUtils.shareText(mActivity, mActivity.getString(R.string.title_share_transcript),
            transcriptText, mActivity.getString(R.string.title_share_transcript_with));
    }

    public void shareSelectedText() {
        String selectedText = mActivity.getTerminalView().getStoredSelectedText();
        if (DataUtils.isNullOrEmpty(selectedText)) return;
        ShareUtils.shareText(mActivity, mActivity.getString(R.string.title_share_selected_text),
            selectedText, mActivity.getString(R.string.title_share_selected_text_with));
    }

    public void showUrlSelection() {
        TerminalSession session = mActivity.getCurrentSession();
        if (session == null) return;

        String text = ShellUtils.getTerminalSessionTranscriptText(session, true, true);

        LinkedHashSet<CharSequence> urlSet = TermuxUrlUtils.extractUrls(text);
        if (urlSet.isEmpty()) {
            new AlertDialog.Builder(mActivity).setMessage(R.string.title_select_url_none_found).show();
            return;
        }

        final CharSequence[] urls = urlSet.toArray(new CharSequence[0]);
        Collections.reverse(Arrays.asList(urls)); // Latest first.

        // Click to copy url to clipboard:
        final AlertDialog dialog = new AlertDialog.Builder(mActivity).setItems(urls, (di, which) -> {
            String url = (String) urls[which];
            ShareUtils.copyTextToClipboard(mActivity, url, mActivity.getString(R.string.msg_select_url_copied_to_clipboard));
        }).setTitle(R.string.title_select_url_dialog).create();

        // Long press to open URL:
        dialog.setOnShowListener(di -> {
            ListView lv = dialog.getListView(); // this is a ListView with your "buds" in it
            lv.setOnItemLongClickListener((parent, view, position, id) -> {
                dialog.dismiss();
                String url = (String) urls[position];
                ShareUtils.openUrl(mActivity, url);
                return true;
            });
        });

        dialog.show();
    }

    public void reportIssueFromTranscript() {
        TerminalSession session = mActivity.getCurrentSession();
        if (session == null) return;

        final String transcriptText = ShellUtils.getTerminalSessionTranscriptText(session, false, true);
        if (transcriptText == null) return;

        MessageDialogUtils.showMessage(mActivity, TermuxConstants.TERMUX_APP_NAME + " Report Issue",
            mActivity.getString(R.string.msg_add_termux_debug_info),
            mActivity.getString(com.termux.shared.R.string.action_yes), (dialog, which) -> reportIssueFromTranscript(transcriptText, true),
            mActivity.getString(com.termux.shared.R.string.action_no), (dialog, which) -> reportIssueFromTranscript(transcriptText, false),
            null);
    }

    private void reportIssueFromTranscript(String transcriptText, boolean addTermuxDebugInfo) {
        Logger.showToast(mActivity, mActivity.getString(R.string.msg_generating_report), true);

        new Thread() {
            @Override
            public void run() {
                StringBuilder reportString = new StringBuilder();

                String title = TermuxConstants.TERMUX_APP_NAME + " Report Issue";

                reportString.append("## Transcript\n");
                reportString.append("\n").append(MarkdownUtils.getMarkdownCodeForString(transcriptText, true));
                reportString.append("\n##\n");

                if (addTermuxDebugInfo) {
                    reportString.append("\n\n").append(TermuxUtils.getAppInfoMarkdownString(mActivity, TermuxUtils.AppInfoMode.TERMUX_AND_PLUGIN_PACKAGES));
                } else {
                    reportString.append("\n\n").append(TermuxUtils.getAppInfoMarkdownString(mActivity, TermuxUtils.AppInfoMode.TERMUX_PACKAGE));
                }

                reportString.append("\n\n").append(AndroidUtils.getDeviceInfoMarkdownString(mActivity, true));

                if (TermuxBootstrap.isAppPackageManagerAPT()) {
                    String termuxAptInfo = TermuxUtils.geAPTInfoMarkdownString(mActivity);
                    if (termuxAptInfo != null)
                        reportString.append("\n\n").append(termuxAptInfo);
                }

                if (addTermuxDebugInfo) {
                    String termuxDebugInfo = TermuxUtils.getTermuxDebugMarkdownString(mActivity);
                    if (termuxDebugInfo != null)
                        reportString.append("\n\n").append(termuxDebugInfo);
                }

                String userActionName = UserAction.REPORT_ISSUE_FROM_TRANSCRIPT.getName();

                ReportInfo reportInfo = new ReportInfo(userActionName,
                    TermuxConstants.TERMUX_APP.TERMUX_ACTIVITY_NAME, title);
                reportInfo.setReportString(reportString.toString());
                reportInfo.setReportStringSuffix("\n\n" + TermuxUtils.getReportIssueMarkdownString(mActivity));
                reportInfo.setReportSaveFileLabelAndPath(userActionName,
                    Environment.getExternalStorageDirectory() + "/" +
                        FileUtils.sanitizeFileName(TermuxConstants.TERMUX_APP_NAME + "-" + userActionName + ".log", true, true));

                ReportActivity.startReportActivity(mActivity, reportInfo);
            }
        }.start();
    }

    public void doPaste() {
        doPaste(mActivity.getCurrentSession());
    }

    @Override
    public void onPasteFromClipboard(TerminalSession session) {
        doPaste(session);
    }

    private void doPaste(TerminalSession session) {
        if (session == null) return;
        if (!session.isRunning()) return;

        TerminalClipboard.pasteFromClipboard(mActivity, session);
    }

}
