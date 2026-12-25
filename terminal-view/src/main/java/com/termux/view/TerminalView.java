package com.termux.view;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.ActionMode;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityManager;
import android.view.autofill.AutofillManager;
import android.view.autofill.AutofillValue;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.Scroller;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import com.termux.terminal.KeyHandler;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalKeyEvent;
import com.termux.terminal.TerminalKeyRemap;
import com.termux.terminal.TerminalGraphics;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalViewport;
import com.termux.terminal.graphics.GraphicsFrame;
import com.termux.terminal.graphics.ImageSource;
import com.termux.view.textselection.TextSelectionCursorController;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** View displaying and interacting with a {@link TerminalSession}. */
public final class TerminalView extends View {

    /** Log terminal view key and IME events. */
    private static boolean TERMINAL_VIEW_KEY_LOGGING_ENABLED = false;

    /** The currently displayed terminal session, whose viewport is rendered. */
    public TerminalSession mTermSession;
    /**
     * @deprecated Java emulator compatibility only; null when a non-Java backend is active.
     * Use {@link #getViewport()} for backend-neutral access.
     */
    @Deprecated
    public TerminalEmulator mEmulator;
    /** Backend-neutral viewport of the displayed session, or null before initialization. */
    private TerminalViewport mViewport;
    /** Cell metrics last sent to the session so font/typeface changes resize even if rows and columns match. */
    private int mLastCellWidth;
    private int mLastCellHeight;

    public TerminalRenderer mRenderer;

    public TerminalViewClient mClient;

    private TextSelectionCursorController mTextSelectionCursorController;

    private Handler mTerminalCursorBlinkerHandler;
    private TerminalCursorBlinkerRunnable mTerminalCursorBlinkerRunnable;
    private int mTerminalCursorBlinkerRate;
    private boolean mCursorInvisibleIgnoreOnce;
    private long mScheduledGraphicsAnimationMs = -1L;
    private long mFiredGraphicsAnimationMs = -1L;
    private final RenderHoldGate mRenderHoldGate = new RenderHoldGate();
    private boolean mRenderHoldTimeoutScheduled;
    private final Runnable mRenderHoldTimeoutRunnable = new Runnable() {
        @Override
        public void run() {
            mRenderHoldTimeoutScheduled = false;
            if (mRenderHoldGate.expire(SystemClock.uptimeMillis())) invalidateNow();
        }
    };
    private final Runnable mGraphicsAnimationRunnable = new Runnable() {
        @Override
        public void run() {
            mFiredGraphicsAnimationMs = mScheduledGraphicsAnimationMs;
            mScheduledGraphicsAnimationMs = -1L;
            invalidate();
        }
    };
    public static final int TERMINAL_CURSOR_BLINK_RATE_MIN = 100;
    public static final int TERMINAL_CURSOR_BLINK_RATE_MAX = 2000;

    /** The top row of text to display. Ranges from -activeTranscriptRows to 0. */
    int mTopRow;
    int[] mDefaultSelectors = new int[]{-1,-1,-1,-1};

    float mScaleFactor = 1.f;
    final GestureAndScaleRecognizer mGestureRecognizer;

    /** Keep track of where mouse touch event started which we report as mouse scroll. */
    private int mMouseScrollStartX = -1, mMouseScrollStartY = -1;
    /** Keep track of the time when a touch event leading to sending mouse scroll events started. */
    private long mMouseStartDownTime = -1;
    /** Mouse button currently held while reporting mouse tracking to the terminal, or -1. */
    private int mMouseTrackingButton = -1;
    /** Sentinel after a Shift bypass released a captured mouse tracking press. */
    private static final int MOUSE_TRACKING_BUTTON_RELEASED = -2;

    final Scroller mScroller;

    /** What was left in from scrolling movement. */
    float mScrollRemainder;

    /** Source key code to active remap while the key is down, so releases never leak. */
    private final Map<Integer, TerminalKeyRemap.Mapping> mActiveKeyRemaps = new HashMap<>();

    /** If non-zero, this is the last unicode code point received if that was a combining character. */
    int mCombiningAccent;
    private AndroidKeyEventAdapter mKeyEventAdapter = new AndroidKeyEventAdapter();

    /**
     * The current AutoFill type returned for {@link View#getAutofillType()} by {@link #getAutofillType()}.
     *
     * The default is {@link #AUTOFILL_TYPE_NONE} so that AutoFill UI, like toolbar above keyboard
     * is not shown automatically, like on Activity starts/View create. This value should be updated
     * to required value, like {@link #AUTOFILL_TYPE_TEXT} before calling
     * {@link AutofillManager#requestAutofill(View)} so that AutoFill UI shows. The updated value
     * set will automatically be restored to {@link #AUTOFILL_TYPE_NONE} in
     * {@link #autofill(AutofillValue)} so that AutoFill UI isn't shown anymore by calling
     * {@link #resetAutoFill()}.
     */
    @RequiresApi(api = Build.VERSION_CODES.O)
    private int mAutoFillType = AUTOFILL_TYPE_NONE;

    /**
     * The current AutoFill type returned for {@link View#getImportantForAutofill()} by
     * {@link #getImportantForAutofill()}.
     *
     * The default is {@link #IMPORTANT_FOR_AUTOFILL_NO} so that view is not considered important
     * for AutoFill. This value should be updated to required value, like
     * {@link #IMPORTANT_FOR_AUTOFILL_YES} before calling {@link AutofillManager#requestAutofill(View)}
     * so that Android and apps consider the view as important for AutoFill to process the request.
     * The updated value set will automatically be restored to {@link #IMPORTANT_FOR_AUTOFILL_NO} in
     * {@link #autofill(AutofillValue)} by calling {@link #resetAutoFill()}.
     */
    @RequiresApi(api = Build.VERSION_CODES.O)
    private int mAutoFillImportance = IMPORTANT_FOR_AUTOFILL_NO;

    /**
     * The current AutoFill hints returned for {@link View#getAutofillHints()} ()} by {@link #getAutofillHints()} ()}.
     *
     * The default is an empty `string[]`. This value should be updated to required value. The
     * updated value set will automatically be restored an empty `string[]` in
     * {@link #autofill(AutofillValue)} by calling {@link #resetAutoFill()}.
     */
    private String[] mAutoFillHints = new String[0];

    private final boolean mAccessibilityEnabled;

    /** The {@link KeyEvent} is generated from a virtual keyboard, like manually with the {@link KeyEvent#KeyEvent(int, int)} constructor. */
    public final static int KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD = KeyCharacterMap.VIRTUAL_KEYBOARD; // -1

    /** The {@link KeyEvent} is generated from a non-physical device, like if 0 value is returned by {@link KeyEvent#getDeviceId()}. */
    public final static int KEY_EVENT_SOURCE_SOFT_KEYBOARD = 0;

    private static final String LOG_TAG = "TerminalView";

    public TerminalView(Context context, AttributeSet attributes) { // NO_UCD (unused code)
        super(context, attributes);
        mGestureRecognizer = new GestureAndScaleRecognizer(context, new GestureAndScaleRecognizer.Listener() {

            boolean scrolledWithFinger;

            @Override
            public boolean onUp(MotionEvent event) {
                mScrollRemainder = 0.0f;
                TerminalViewport viewport = mViewport;
                if (isMouseTrackingCaptured(event) && !event.isFromSource(InputDevice.SOURCE_MOUSE) && !isSelectingText() && !scrolledWithFinger) {
                    // Quick event processing when mouse tracking is active - do not wait for check of double tapping
                    // for zooming.
                    sendMouseEventCode(event, TerminalEmulator.MOUSE_LEFT_BUTTON, true);
                    sendMouseEventCode(event, TerminalEmulator.MOUSE_LEFT_BUTTON, false);
                    return true;
                }
                scrolledWithFinger = false;
                return false;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent event) {
                if (mViewport == null) return true;

                if (isSelectingText()) {
                    stopTextSelectionMode();
                    return true;
                }
                requestFocus();
                if (!isMouseTrackingCaptured(event)) {
                    int[] columnAndRow = getColumnAndRow(event, true);
                    String hyperlink = mViewport.getHyperlinkAt(columnAndRow[0], columnAndRow[1]);
                    if (hyperlink != null && mClient.onHyperlinkClick(hyperlink)) return true;
                }
                mClient.onSingleTapUp(event);
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e, float distanceX, float distanceY) {
                TerminalViewport viewport = mViewport;
                if (viewport == null) return true;
                if (isMouseTrackingCaptured(viewport, e) && e.isFromSource(InputDevice.SOURCE_MOUSE)) {
                    // If moving with mouse pointer while pressing button, report that instead of scroll.
                    // This means that we never report moving with button press-events for touch input,
                    // since we cannot just start sending these events without a starting press event,
                    // which we do not do for touch input, only mouse in onTouchEvent().
                    int button = mouseButtonFromEvent(e);
                    if (button == -1) button = mMouseTrackingButton;
                    sendMouseEventCode(e, movedMouseButton(button), true);
                } else {
                    scrolledWithFinger = true;
                    distanceY += mScrollRemainder;
                    int deltaRows = (int) (distanceY / mRenderer.mFontLineSpacing);
                    mScrollRemainder = distanceY - deltaRows * mRenderer.mFontLineSpacing;
                    doScroll(e, deltaRows);
                }
                return true;
            }

            @Override
            public boolean onScale(float focusX, float focusY, float scale) {
                if (mViewport == null || isSelectingText()) return true;
                mScaleFactor *= scale;
                mScaleFactor = mClient.onScale(mScaleFactor);
                return true;
            }

            @Override
            public boolean onFling(final MotionEvent e2, float velocityX, float velocityY) {
                TerminalViewport viewport = mViewport;
                if (viewport == null) return true;
                // Do not start scrolling until last fling has been taken care of:
                if (!mScroller.isFinished()) return true;

                final boolean mouseTrackingAtStartOfFling = isMouseTrackingCaptured(viewport, e2);
                float SCALE = 0.25f;
                if (mouseTrackingAtStartOfFling) {
                    mScroller.fling(0, 0, 0, -(int) (velocityY * SCALE), 0, 0, -viewport.getRows() / 2, viewport.getRows() / 2);
                } else {
                    mScroller.fling(0, mTopRow, 0, -(int) (velocityY * SCALE), 0, 0, -viewport.getActiveTranscriptRows(), 0);
                }

                post(new Runnable() {
                    private int mLastY = 0;

                    @Override
                    public void run() {
                        TerminalViewport currentViewport = mViewport;
                        if (currentViewport == null || mouseTrackingAtStartOfFling != currentViewport.isMouseTrackingActive()) {
                            mScroller.abortAnimation();
                            return;
                        }
                        if (mScroller.isFinished()) return;
                        boolean more = mScroller.computeScrollOffset();
                        int newY = mScroller.getCurrY();
                        int diff = mouseTrackingAtStartOfFling ? (newY - mLastY) : (newY - mTopRow);
                        doScroll(e2, diff);
                        mLastY = newY;
                        if (more) post(this);
                    }
                });

                return true;
            }

            @Override
            public boolean onDown(float x, float y) {
                // Why is true not returned here?
                // https://developer.android.com/training/gestures/detector.html#detect-a-subset-of-supported-gestures
                // Although setting this to true still does not solve the following errors when long pressing in terminal view text area
                // ViewDragHelper: Ignoring pointerId=0 because ACTION_DOWN was not received for this pointer before ACTION_MOVE
                // Commenting out the call to mGestureDetector.onTouchEvent(event) in GestureAndScaleRecognizer#onTouchEvent() removes
                // the error logging, so issue is related to GestureDetector
                return false;
            }

            @Override
            public boolean onDoubleTap(MotionEvent event) {
                // Do not treat is as a single confirmed tap - it may be followed by zoom.
                return false;
            }

            @Override
            public void onLongPress(MotionEvent event) {
                if (mGestureRecognizer.isInProgress()) return;
                TerminalViewport viewport = mViewport;
                if (viewport != null && !isMouseTrackingCaptured(viewport, event)) {
                    int[] columnAndRow = getColumnAndRow(event, true);
                    String hyperlink = viewport.getHyperlinkAt(columnAndRow[0], columnAndRow[1]);
                    if (hyperlink != null && mClient.onHyperlinkLongPress(hyperlink)) return;
                }
                if (mClient.onLongPress(event)) return;
                if (!isSelectingText()) {
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    startTextSelectionMode(event);
                }
            }
        });
        mScroller = new Scroller(context);
        AccessibilityManager am = (AccessibilityManager) context.getSystemService(Context.ACCESSIBILITY_SERVICE);
        mAccessibilityEnabled = am.isEnabled();
    }



    /**
     * @param client The {@link TerminalViewClient} interface implementation to allow
     *                           for communication between {@link TerminalView} and its client.
     */
    public void setTerminalViewClient(TerminalViewClient client) {
        this.mClient = client;
    }

    /**
     * Sets whether terminal view key logging is enabled or not.
     *
     * @param value The boolean value that defines the state.
     */
    public void setIsTerminalViewKeyLoggingEnabled(boolean value) {
        TERMINAL_VIEW_KEY_LOGGING_ENABLED = value;
    }



    /**
     * Attach a {@link TerminalSession} to this view.
     *
     * @param session The {@link TerminalSession} this view will be displaying.
     */
    public boolean attachSession(TerminalSession session) {
        if (session == mTermSession) return false;

        mTermSession = session;
        mViewport = null;
        mEmulator = null;
        mCombiningAccent = 0;
        mActiveKeyRemaps.clear();
        cancelRenderHoldTimeout();
        mRenderHoldGate.reset();
        if (session != null && session.isRenderHeld()) {
            mRenderHoldGate.setHeld(true, SystemClock.uptimeMillis());
            scheduleRenderHoldTimeout();
        }
        clearGraphicsState();
        mKeyEventAdapter = new AndroidKeyEventAdapter();

        // The emulator's cached value will be read in `updateSize()` when emulator is set.
        setTopRow(0, false);

        updateSize();

        // Wait with enabling the scrollbar until we have a terminal to get scroll position from.
        setVerticalScrollBarEnabled(true);

        return true;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        // Ensure that inputType is only set if TerminalView is selected view with the keyboard and
        // an alternate view is not selected, like an EditText. This is necessary if an activity is
        // initially started with the alternate view or if activity is returned to from another app
        // and the alternate view was the one selected the last time.
        if (mClient.isTerminalViewSelected()) {
            if (mClient.shouldEnforceCharBasedInput()) {
                // Some keyboards seems do not reset the internal state on TYPE_NULL.
                // Affects mostly Samsung stock keyboards.
                // https://github.com/termux/termux-app/issues/686
                // However, this is not a valid value as per AOSP since `InputType.TYPE_CLASS_*` is
                // not set and it logs a warning:
                // W/InputAttributes: Unexpected input class: inputType=0x00080090 imeOptions=0x02000000
                // https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:packages/inputmethods/LatinIME/java/src/com/android/inputmethod/latin/InputAttributes.java;l=79
                outAttrs.inputType = InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            } else {
                // Using InputType.NULL is the most correct input type and avoids issues with other hacks.
                //
                // Previous keyboard issues:
                // https://github.com/termux/termux-packages/issues/25
                // https://github.com/termux/termux-app/issues/87.
                // https://github.com/termux/termux-app/issues/126.
                // https://github.com/termux/termux-app/issues/137 (japanese chars and TYPE_NULL).
                outAttrs.inputType = InputType.TYPE_NULL;
            }
        } else {
            // Corresponds to android:inputType="text"
            outAttrs.inputType =  InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_NORMAL;
        }

        // Note that IME_ACTION_NONE cannot be used as that makes it impossible to input newlines using the on-screen
        // keyboard on Android TV (see https://github.com/termux/termux-app/issues/221).
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN;

        return new BaseInputConnection(this, true) {

            @Override
            public boolean finishComposingText() {
                if (TERMINAL_VIEW_KEY_LOGGING_ENABLED) mClient.logInfo(LOG_TAG, "IME: finishComposingText()");
                super.finishComposingText();

                if (isSessionInputReady()) sendTextToTerminal(getEditable());
                getEditable().clear();
                return true;
            }

            @Override
            public boolean commitText(CharSequence text, int newCursorPosition) {
                if (TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
                    mClient.logInfo(LOG_TAG, "IME: commitText(\"" + text + "\", " + newCursorPosition + ")");
                }
                super.commitText(text, newCursorPosition);

                if (!isSessionInputReady()) return true;

                Editable content = getEditable();
                sendTextToTerminal(content);
                content.clear();
                return true;
            }

            @Override
            public boolean deleteSurroundingText(int leftLength, int rightLength) {
                if (TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
                    mClient.logInfo(LOG_TAG, "IME: deleteSurroundingText(" + leftLength + ", " + rightLength + ")");
                }
                // The stock Samsung keyboard with 'Auto check spelling' enabled sends leftLength > 1.
                if (leftLength > 0) {
                    if (isKeyEncodingSession()) {
                        TerminalKeyEvent backspace = new TerminalKeyEvent(TerminalKeyEvent.Key.BACKSPACE,
                            TerminalKeyEvent.Action.PRESS, 0, 0, new byte[0], 0, false);
                        for (int i = 0; i < leftLength; i++) mTermSession.sendKeyTap(backspace);
                    } else {
                        KeyEvent deleteKey = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL);
                        for (int i = 0; i < leftLength; i++) sendKeyEvent(deleteKey);
                    }
                }
                return super.deleteSurroundingText(leftLength, rightLength);
            }

            void sendTextToTerminal(CharSequence text) {
                stopTextSelectionMode();
                final int textLengthInChars = text.length();
                for (int i = 0; i < textLengthInChars; i++) {
                    char firstChar = text.charAt(i);
                    int codePoint;
                    if (Character.isHighSurrogate(firstChar)) {
                        if (++i < textLengthInChars) {
                            codePoint = Character.toCodePoint(firstChar, text.charAt(i));
                        } else {
                            // At end of string, with no low surrogate following the high:
                            codePoint = TerminalEmulator.UNICODE_REPLACEMENT_CHAR;
                        }
                    } else {
                        codePoint = firstChar;
                    }

                    // Check onKeyDown() for details.
                    if (mClient.readShiftKey())
                        codePoint = Character.toUpperCase(codePoint);

                    boolean ctrlHeld = false;
                    if (codePoint <= 31 && codePoint != 27) {
                        if (codePoint == '\n') {
                            // The AOSP keyboard and descendants seems to send \n as text when the enter key is pressed,
                            // instead of a key event like most other keyboard apps. A terminal expects \r for the enter
                            // key (although when icrnl is enabled this doesn't make a difference - run 'stty -icrnl' to
                            // check the behaviour).
                            codePoint = '\r';
                        }

                        // E.g. penti keyboard for ctrl input.
                        ctrlHeld = true;
                        switch (codePoint) {
                            case 31:
                                codePoint = '_';
                                break;
                            case 30:
                                codePoint = '^';
                                break;
                            case 29:
                                codePoint = ']';
                                break;
                            case 28:
                                codePoint = '\\';
                                break;
                            default:
                                codePoint += 96;
                                break;
                        }
                    }

                    inputCodePoint(KEY_EVENT_SOURCE_SOFT_KEYBOARD, codePoint, ctrlHeld, false);
                }
            }

        };
    }

    @Override
    protected int computeVerticalScrollRange() {
        return mViewport == null ? 1 : mViewport.getActiveRows();
    }

    @Override
    protected int computeVerticalScrollExtent() {
        return mViewport == null ? 1 : mViewport.getRows();
    }

    @Override
    protected int computeVerticalScrollOffset() {
        return mViewport == null ? 1 : mViewport.getActiveRows() + mTopRow - mViewport.getRows();
    }

    public void onScreenUpdated() {
        onScreenUpdated(false);
    }

    public void onScreenUpdated(boolean skipScrolling) {
        TerminalViewport viewport = mViewport;
        if (viewport == null) return;

        int rowsInHistory = viewport.getActiveTranscriptRows();
        if (mTopRow < -rowsInHistory) setTopRow(-rowsInHistory);

        if (isSelectingText() || viewport.isAutoScrollDisabled()) {
            // Do not scroll when selecting text.
            int rowShift = viewport.getScrollCounter();
            if (-mTopRow + rowShift > rowsInHistory) {
                // .. unless we're hitting the end of history transcript, in which
                // case we abort text selection and scroll to end.
                if (isSelectingText())
                    stopTextSelectionMode();

                if (viewport.isAutoScrollDisabled()) {
                    setTopRow(-rowsInHistory);
                    skipScrolling = true;
                }
            } else {
                skipScrolling = true;
                setTopRow(mTopRow - rowShift);
                decrementYTextSelectionCursors(rowShift);
            }
        }

        if (!skipScrolling && mTopRow != 0) {
            // Scroll down if not already there.
            if (mTopRow < -3) {
                // Awaken scroll bars only if scrolling a noticeable amount
                // - we do not want visible scroll bars during normal typing
                // of one row at a time.
                awakenScrollBars();
            }
            setTopRow(0);
        }

        viewport.clearScrollCounter();

        invalidate();
        if (mAccessibilityEnabled) setContentDescription(getText());
    }

    /** This must be called by the hosting activity in {@link Activity#onContextMenuClosed(Menu)}
     * when context menu for the {@link TerminalView} is started by
     * {@link TextSelectionCursorController#ACTION_MORE} is closed. */
    public void onContextMenuClosed(Menu menu) {
        // Unset the stored text since it shouldn't be used anymore and should be cleared from memory
        unsetStoredSelectedText();
    }

    /**
     * Sets the text size, which in turn sets the number of rows and columns.
     *
     * @param textSize the new font size, in density-independent pixels.
     */
    public void setTextSize(int textSize) {
        if (mRenderer != null) mRenderer.clearGraphics();
        mRenderer = new TerminalRenderer(textSize, mRenderer == null ? Typeface.MONOSPACE : mRenderer.mTypeface);
        updateSize();
    }

    public void setTypeface(Typeface newTypeface) {
        if (mRenderer != null) mRenderer.clearGraphics();
        mRenderer = new TerminalRenderer(mRenderer.mTextSize, newTypeface);
        updateSize();
        invalidate();
    }

    private void clearGraphicsState() {
        removeCallbacks(mGraphicsAnimationRunnable);
        mScheduledGraphicsAnimationMs = -1L;
        mFiredGraphicsAnimationMs = -1L;
        if (mRenderer != null) mRenderer.clearGraphics();
    }

    private void scheduleRenderHoldTimeout() {
        removeCallbacks(mRenderHoldTimeoutRunnable);
        long delay = mRenderHoldGate.timeoutDelayMs(SystemClock.uptimeMillis());
        mRenderHoldTimeoutScheduled = delay >= 0L;
        if (mRenderHoldTimeoutScheduled) postDelayed(mRenderHoldTimeoutRunnable, delay);
    }

    private void cancelRenderHoldTimeout() {
        removeCallbacks(mRenderHoldTimeoutRunnable);
        mRenderHoldTimeoutScheduled = false;
    }

    private void invalidateNow() {
        super.invalidate();
    }

    /** Apply a synchronized-output (mode 2026) hold transition from the current session. */
    public void onRenderHoldChanged(boolean held) {
        boolean wake = mRenderHoldGate.setHeld(held, SystemClock.uptimeMillis());
        if (mRenderHoldGate.isDeferring()) {
            scheduleRenderHoldTimeout();
        } else {
            cancelRenderHoldTimeout();
            if (wake) invalidateNow();
        }
    }

    /** Force a held redraw awake, e.g. when the hosting activity stops or the view is reset. */
    public void wakeRenderHold() {
        boolean wake = mRenderHoldGate.wake();
        cancelRenderHoldTimeout();
        if (wake) invalidateNow();
    }

    private void scheduleGraphicsAnimation(GraphicsFrame frame, long nowMs) {
        long nextMs = frame != null ? frame.getNextAnimationMs() : -1L;
        if (nextMs == mScheduledGraphicsAnimationMs) return;
        removeCallbacks(mGraphicsAnimationRunnable);
        long delay = graphicsAnimationDelayMs(nextMs, nowMs, mFiredGraphicsAnimationMs);
        if (delay < 0) {
            mScheduledGraphicsAnimationMs = -1L;
            return;
        }
        mScheduledGraphicsAnimationMs = nextMs;
        postDelayed(mGraphicsAnimationRunnable, delay);
    }

    /**
     * Delay until the next graphics redraw, or -1 when nothing should be scheduled. A frame
     * retained after the backend closed can keep reporting a deadline that already fired.
     */
    static long graphicsAnimationDelayMs(long nextMs, long nowMs, long firedMs) {
        if (nextMs < 0 || (nextMs <= nowMs && nextMs == firedMs)) return -1L;
        return Math.max(0L, nextMs - nowMs);
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public boolean isOpaque() {
        return true;
    }

    /**
     * Get the zero indexed column and row of the terminal view for the
     * position of the event.
     *
     * @param event The event with the position to get the column and row for.
     * @param relativeToScroll If true the column number will take the scroll
     * position into account. E.g. if scrolled 3 lines up and the event
     * position is in the top left, column will be -3 if relativeToScroll is
     * true and 0 if relativeToScroll is false.
     * @return Array with the column and row.
     */
    public int[] getColumnAndRow(MotionEvent event, boolean relativeToScroll) {
        int column = (int) (event.getX() / mRenderer.mFontWidth);
        int row = (int) ((event.getY() - mRenderer.mFontLineSpacingAndAscent) / mRenderer.mFontLineSpacing);
        if (relativeToScroll) {
            row += mTopRow;
        }
        return new int[] { column, row };
    }

    private static int mapMouseButton(int buttonMask) {
        if ((buttonMask & MotionEvent.BUTTON_PRIMARY) != 0) return TerminalEmulator.MOUSE_LEFT_BUTTON;
        if ((buttonMask & MotionEvent.BUTTON_SECONDARY) != 0) return TerminalEmulator.MOUSE_RIGHT_BUTTON;
        if ((buttonMask & MotionEvent.BUTTON_TERTIARY) != 0) return TerminalEmulator.MOUSE_MIDDLE_BUTTON;
        return -1;
    }

    private static int mouseButtonFromEvent(MotionEvent event) {
        int actionButton = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? event.getActionButton() : 0;
        int button = mapMouseButton(actionButton);
        return button != -1 ? button : mapMouseButton(event.getButtonState());
    }

    private static int movedMouseButton(int button) {
        switch (button) {
            case TerminalEmulator.MOUSE_RIGHT_BUTTON: return TerminalEmulator.MOUSE_RIGHT_BUTTON_MOVED;
            case TerminalEmulator.MOUSE_MIDDLE_BUTTON: return TerminalEmulator.MOUSE_MIDDLE_BUTTON_MOVED;
            case TerminalEmulator.MOUSE_LEFT_BUTTON: return TerminalEmulator.MOUSE_LEFT_BUTTON_MOVED;
            default: return TerminalEmulator.MOUSE_NO_BUTTON_MOVED;
        }
    }

    private void sendMouseTrackingEvent(MotionEvent event) {
        switch (event.getAction()) {
            case MotionEvent.ACTION_DOWN: {
                int button = mouseButtonFromEvent(event);
                if (button == -1) button = TerminalEmulator.MOUSE_LEFT_BUTTON;
                mMouseTrackingButton = button;
                sendMouseEventCode(event, button, true);
                break;
            }
            case MotionEvent.ACTION_UP: {
                if (mMouseTrackingButton == MOUSE_TRACKING_BUTTON_RELEASED) {
                    mMouseTrackingButton = -1;
                    break;
                }
                int button = mouseButtonFromEvent(event);
                if (button == -1) button = mMouseTrackingButton;
                if (button == -1) break;
                mMouseTrackingButton = -1;
                sendMouseEventCode(event, button, false);
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (mMouseTrackingButton == MOUSE_TRACKING_BUTTON_RELEASED) break;
                int button = mouseButtonFromEvent(event);
                if (button == -1) button = mMouseTrackingButton;
                sendMouseEventCode(event, movedMouseButton(button), true);
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                if (mMouseTrackingButton >= 0) {
                    sendMouseEventCode(event, mMouseTrackingButton, false);
                }
                mMouseTrackingButton = -1;
                break;
            }
        }
    }

    private void releaseBypassedMouseTracking(MotionEvent event) {
        if (mMouseTrackingButton < 0) return;
        int button = mMouseTrackingButton;
        mMouseTrackingButton = MOUSE_TRACKING_BUTTON_RELEASED;
        sendMouseEventCode(event, button, false);
    }

    /** Send a single mouse event code to the terminal. */
    void sendMouseEventCode(MotionEvent e, int button, boolean pressed) {
        TerminalViewport viewport = mViewport;
        if (viewport == null) return;
        int[] columnAndRow = getColumnAndRow(e, false);
        int x = columnAndRow[0] + 1;
        int y = columnAndRow[1] + 1;
        if (pressed && (button == TerminalEmulator.MOUSE_WHEELDOWN_BUTTON || button == TerminalEmulator.MOUSE_WHEELUP_BUTTON)) {
            if (mMouseStartDownTime == e.getDownTime()) {
                x = mMouseScrollStartX;
                y = mMouseScrollStartY;
            } else {
                mMouseStartDownTime = e.getDownTime();
                mMouseScrollStartX = x;
                mMouseScrollStartY = y;
            }
        }
        int modifiers = AndroidKeyEventAdapter.mapModifiers(e.getMetaState(),
            mClient != null && mClient.readControlKey(),
            mClient != null && mClient.readAltKey(),
            mClient != null && mClient.readShiftKey());
        viewport.sendMouseEvent(button, x, y, pressed, modifiers);
    }

    private boolean isShiftPressed(MotionEvent event) {
        return (event.getMetaState() & KeyEvent.META_SHIFT_ON) != 0
            || (mClient != null && mClient.readShiftKey());
    }

    /**
     * Mouse tracking captures this event unless Shift is held and the terminal did not request
     * shift capture through XTSHIFTESCAPE. Bypassed events keep the existing gesture behavior.
     */
    private boolean isMouseTrackingCaptured(TerminalViewport viewport, MotionEvent event) {
        if (viewport == null || !viewport.isMouseTrackingActive()) return false;
        return !isShiftPressed(event) || viewport.isMouseShiftCaptureEnabled();
    }

    private boolean isMouseTrackingCaptured(MotionEvent event) {
        return isMouseTrackingCaptured(mViewport, event);
    }

    private static boolean isMouseOrStylus(MotionEvent event) {
        return event.isFromSource(InputDevice.SOURCE_MOUSE)
            || event.isFromSource(InputDevice.SOURCE_STYLUS);
    }

    static int pointerIconType(int pointerShape) {
        switch (pointerShape) {
            case TerminalViewport.POINTER_SHAPE_CONTEXT_MENU: return PointerIcon.TYPE_CONTEXT_MENU;
            case TerminalViewport.POINTER_SHAPE_HELP: return PointerIcon.TYPE_HELP;
            case TerminalViewport.POINTER_SHAPE_POINTER: return PointerIcon.TYPE_HAND;
            case TerminalViewport.POINTER_SHAPE_WAIT: return PointerIcon.TYPE_WAIT;
            case TerminalViewport.POINTER_SHAPE_CELL: return PointerIcon.TYPE_CELL;
            case TerminalViewport.POINTER_SHAPE_CROSSHAIR: return PointerIcon.TYPE_CROSSHAIR;
            case TerminalViewport.POINTER_SHAPE_TEXT: return PointerIcon.TYPE_TEXT;
            case TerminalViewport.POINTER_SHAPE_VERTICAL_TEXT: return PointerIcon.TYPE_VERTICAL_TEXT;
            case TerminalViewport.POINTER_SHAPE_ALIAS: return PointerIcon.TYPE_ALIAS;
            case TerminalViewport.POINTER_SHAPE_COPY: return PointerIcon.TYPE_COPY;
            case TerminalViewport.POINTER_SHAPE_MOVE:
            case TerminalViewport.POINTER_SHAPE_ALL_SCROLL: return PointerIcon.TYPE_ALL_SCROLL;
            case TerminalViewport.POINTER_SHAPE_NO_DROP:
            case TerminalViewport.POINTER_SHAPE_NOT_ALLOWED: return PointerIcon.TYPE_NO_DROP;
            case TerminalViewport.POINTER_SHAPE_GRAB: return PointerIcon.TYPE_GRAB;
            case TerminalViewport.POINTER_SHAPE_GRABBING: return PointerIcon.TYPE_GRABBING;
            case TerminalViewport.POINTER_SHAPE_COL_RESIZE:
            case TerminalViewport.POINTER_SHAPE_E_RESIZE:
            case TerminalViewport.POINTER_SHAPE_W_RESIZE:
            case TerminalViewport.POINTER_SHAPE_EW_RESIZE: return PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW;
            case TerminalViewport.POINTER_SHAPE_ROW_RESIZE:
            case TerminalViewport.POINTER_SHAPE_N_RESIZE:
            case TerminalViewport.POINTER_SHAPE_S_RESIZE:
            case TerminalViewport.POINTER_SHAPE_NS_RESIZE: return PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW;
            case TerminalViewport.POINTER_SHAPE_NE_RESIZE:
            case TerminalViewport.POINTER_SHAPE_SW_RESIZE:
            case TerminalViewport.POINTER_SHAPE_NESW_RESIZE:
                return PointerIcon.TYPE_TOP_RIGHT_DIAGONAL_DOUBLE_ARROW;
            case TerminalViewport.POINTER_SHAPE_NW_RESIZE:
            case TerminalViewport.POINTER_SHAPE_SE_RESIZE:
            case TerminalViewport.POINTER_SHAPE_NWSE_RESIZE:
                return PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW;
            case TerminalViewport.POINTER_SHAPE_ZOOM_IN: return PointerIcon.TYPE_ZOOM_IN;
            case TerminalViewport.POINTER_SHAPE_ZOOM_OUT: return PointerIcon.TYPE_ZOOM_OUT;
            case TerminalViewport.POINTER_SHAPE_DEFAULT:
            case TerminalViewport.POINTER_SHAPE_PROGRESS:
            default: return PointerIcon.TYPE_DEFAULT;
        }
    }

    @RequiresApi(api = Build.VERSION_CODES.N)
    private static final class PointerIconCompat {
        static void apply(View view, Context context, int pointerShape) {
            view.setPointerIcon(PointerIcon.getSystemIcon(context, pointerIconType(pointerShape)));
        }
    }

    private void updatePointerIcon(TerminalViewport viewport, MotionEvent event) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || !isMouseOrStylus(event)) return;
        int shape;
        try {
            shape = viewport.getPointerShape();
        } catch (RuntimeException failure) {
            shape = TerminalViewport.POINTER_SHAPE_DEFAULT;
        }
        PointerIconCompat.apply(this, getContext(), shape);
    }

    /** Perform a scroll, either from dragging the screen or by scrolling a mouse wheel. */
    void doScroll(MotionEvent event, int rowsDown) {
        TerminalViewport viewport = mViewport;
        if (viewport == null) return;
        boolean up = rowsDown < 0;
        int amount = Math.abs(rowsDown);
        for (int i = 0; i < amount; i++) {
            if (isMouseTrackingCaptured(viewport, event)) {
                sendMouseEventCode(event, up ? TerminalEmulator.MOUSE_WHEELUP_BUTTON : TerminalEmulator.MOUSE_WHEELDOWN_BUTTON, true);
            } else if (viewport.isAlternateBufferActive()) {
                // Send up and down key events for scrolling, which is what some terminals do to make scroll work in
                // e.g. less, which shifts to the alt screen without mouse handling.
                handleKeyCode(up ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN, 0);
            } else {
                setTopRow(Math.min(0, Math.max(-viewport.getActiveTranscriptRows(), mTopRow + (up ? -1 : 1))));
                if (!awakenScrollBars()) invalidate();
            }
        }
    }

    /** Overriding {@link View#onHoverEvent(MotionEvent)} for mouse tracking hover motion. */
    @Override
    public boolean onHoverEvent(MotionEvent event) {
        TerminalViewport viewport = mViewport;
        int action = event.getAction();
        if (viewport != null && (action == MotionEvent.ACTION_HOVER_ENTER
            || action == MotionEvent.ACTION_HOVER_MOVE)) {
            updatePointerIcon(viewport, event);
            if (hasWindowFocus() && isMouseTrackingCaptured(viewport, event)) {
                sendMouseEventCode(event, TerminalEmulator.MOUSE_NO_BUTTON_MOVED, true);
            }
        }
        return super.onHoverEvent(event);
    }

    /** Overriding {@link View#onGenericMotionEvent(MotionEvent)}. */
    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        if (mViewport != null && event.isFromSource(InputDevice.SOURCE_MOUSE) && event.getAction() == MotionEvent.ACTION_SCROLL) {
            // Handle mouse wheel scrolling.
            boolean up = event.getAxisValue(MotionEvent.AXIS_VSCROLL) > 0.0f;
            doScroll(event, up ? -3 : 3);
            return true;
        }
        return false;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    @TargetApi(23)
    public boolean onTouchEvent(MotionEvent event) {
        TerminalViewport viewport = mViewport;
        if (viewport == null) return true;
        final int action = event.getAction();

        if (isSelectingText()) {
            updateFloatingToolbarVisibility(event);
            mGestureRecognizer.onTouchEvent(event);
            return true;
        } else if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            if (isMouseTrackingCaptured(viewport, event)) {
                sendMouseTrackingEvent(event);
            } else {
                releaseBypassedMouseTracking(event);
                if (event.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) {
                    if (action == MotionEvent.ACTION_DOWN) showContextMenu();
                    return true;
                } else if (event.isButtonPressed(MotionEvent.BUTTON_TERTIARY)) {
                    ClipboardManager clipboardManager = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
                    ClipData clipData = clipboardManager.getPrimaryClip();
                    if (clipData != null) {
                        ClipData.Item clipItem = clipData.getItemAt(0);
                        if (clipItem != null) {
                            CharSequence text = clipItem.coerceToText(getContext());
                            if (!TextUtils.isEmpty(text) && mTermSession != null)
                                mTermSession.pasteText(text.toString());
                        }
                    }
                }
            }
        }

        mGestureRecognizer.onTouchEvent(event);
        return true;
    }

    @Override
    public boolean onKeyPreIme(int keyCode, KeyEvent event) {
        if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
            mClient.logInfo(LOG_TAG, "onKeyPreIme(keyCode=" + keyCode + ", event=" + event + ")");
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            cancelRequestAutoFill();
            if (isSelectingText()) {
                stopTextSelectionMode();
                return true;
            } else if (mClient.shouldBackButtonBeMappedToEscape()) {
                // Intercept back button to treat it as escape:
                switch (event.getAction()) {
                    case KeyEvent.ACTION_DOWN:
                        return onKeyDown(keyCode, event);
                    case KeyEvent.ACTION_UP:
                        return onKeyUp(keyCode, event);
                }
            }
        } else if (mClient.shouldUseCtrlSpaceWorkaround() &&
                   keyCode == KeyEvent.KEYCODE_SPACE && event.isCtrlPressed()) {
            /* ctrl+space does not work on some ROMs without this workaround.
               However, this breaks it on devices where it works out of the box. */
            return onKeyDown(keyCode, event);
        }
        return super.onKeyPreIme(keyCode, event);
    }

    private boolean isSessionInputReady() {
        return mTermSession != null && (mEmulator != null || mTermSession.supportsKeyEncoding());
    }

    private boolean isKeyEncodingSession() {
        return mTermSession != null && mTermSession.supportsKeyEncoding();
    }

    private AndroidKeyEventAdapter.Result mapKeyEvent(KeyEvent event) {
        return mapKeyEvent(event, mClient.readControlKey(), mClient.readAltKey(),
            mClient.readShiftKey(), mClient.readFnKey());
    }

    private AndroidKeyEventAdapter.Result mapKeyEvent(KeyEvent event, boolean stickyCtrl,
                                                      boolean stickyAlt, boolean stickyShift,
                                                      boolean stickyFn) {
        return mKeyEventAdapter.map(event, stickyCtrl, stickyAlt, stickyShift,
            stickyFn, mClient.shouldBackButtonBeMappedToEscape());
    }

    /**
     * Key presses in software keyboards will generally NOT trigger this listener, although some
     * may elect to do so in some situations. Do not rely on this to catch software key presses.
     * Gboard calls this when shouldEnforceCharBasedInput() is disabled (InputType.TYPE_NULL) instead
     * of calling commitText(), with deviceId=-1. However, Hacker's Keyboard, OpenBoard, LG Keyboard
     * call commitText().
     *
     * This function may also be called directly without android calling it, like by
     * `TerminalExtraKeys` which generates a KeyEvent manually which uses {@link KeyCharacterMap#VIRTUAL_KEYBOARD}
     * as the device (deviceId=-1), as does Gboard. That would normally use mappings defined in
     * `/system/usr/keychars/Virtual.kcm`. You can run `dumpsys input` to find the `KeyCharacterMapFile`
     * used by virtual keyboard or hardware keyboard. Note that virtual keyboard device is not the
     * same as software keyboard, like Gboard, etc. Its a fake device used for generating events and
     * for testing.
     *
     * We handle shift key in `commitText()` to convert codepoint to uppercase case there with a
     * call to {@link Character#toUpperCase(int)}, but here we instead rely on getUnicodeChar() for
     * conversion of keyCode, for both hardware keyboard shift key (via effectiveMetaState) and
     * `mClient.readShiftKey()`, based on value in kcm files.
     * This may result in different behaviour depending on keyboard and android kcm files set for the
     * InputDevice for the event passed to this function. This will likely be an issue for non-english
     * languages since `Virtual.kcm` in english only by default or at least in AOSP. For both hardware
     * shift key (via effectiveMetaState) and `mClient.readShiftKey()`, `getUnicodeChar()` is used
     * for shift specific behaviour which usually is to uppercase.
     *
     * For fn key on hardware keyboard, android checks kcm files for hardware keyboards, which is
     * `Generic.kcm` by default, unless a vendor specific one is defined. The event passed will have
     * {@link KeyEvent#META_FUNCTION_ON} set. If the kcm file only defines a single character or unicode
     * code point `\\uxxxx`, then only one event is passed with that value. However, if kcm defines
     * a `fallback` key for fn or others, like `key DPAD_UP { ... fn: fallback PAGE_UP }`, then
     * android will first pass an event with original key `DPAD_UP` and {@link KeyEvent#META_FUNCTION_ON}
     * set. But this function will not consume it and android will pass another event with `PAGE_UP`
     * and {@link KeyEvent#META_FUNCTION_ON} not set, which will be consumed.
     *
     * Now there are some other issues as well, firstly ctrl and alt flags are not passed to
     * `getUnicodeChar()`, so modified key values in kcm are not used. Secondly, if the kcm file
     * for other modifiers like shift or fn define a non-alphabet, like { fn: '\u0015' } to act as
     * DPAD_LEFT, the `getUnicodeChar()` will correctly return `21` as the code point but action will
     * not happen because the `handleKeyCode()` function that transforms DPAD_LEFT to `\033[D`
     * escape sequence for the terminal to perform the left action would not be called since its
     * called before `getUnicodeChar()` and terminal will instead get `21 0x15 Negative Acknowledgement`.
     * The solution to such issues is calling `getUnicodeChar()` before the call to `handleKeyCode()`
     * if user has defined a custom kcm file, like done in POC mentioned in #2237. Note that
     * Hacker's Keyboard calls `commitText()` so don't test fn/shift with it for this function.
     * https://github.com/termux/termux-app/pull/2237
     * https://github.com/agnostic-apollo/termux-app/blob/terminal-code-point-custom-mapping/terminal-view/src/main/java/com/termux/view/TerminalView.java
     *
     * Key Character Map (kcm) and Key Layout (kl) files info:
     * https://source.android.com/devices/input/key-character-map-files
     * https://source.android.com/devices/input/key-layout-files
     * https://source.android.com/devices/input/keyboard-devices
     * AOSP kcm and kl files:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/data/keyboards
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/packages/InputDevices/res/raw
     *
     * KeyCodes:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/core/java/android/view/KeyEvent.java
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/native/include/android/keycodes.h
     *
     * `dumpsys input`:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/services/inputflinger/reader/EventHub.cpp;l=1917
     *
     * Loading of keymap:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/services/inputflinger/reader/EventHub.cpp;l=1644
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/Keyboard.cpp;l=41
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/InputDevice.cpp
     * OVERLAY keymaps for hardware keyboards may be combined as well:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/KeyCharacterMap.cpp;l=165
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/KeyCharacterMap.cpp;l=831
     *
     * Parse kcm file:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/KeyCharacterMap.cpp;l=727
     * Parse key value:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/KeyCharacterMap.cpp;l=981
     *
     * `KeyEvent.getUnicodeChar()`
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/core/java/android/view/KeyEvent.java;l=2716
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/base/core/java/android/view/KeyCharacterMap.java;l=368
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/core/jni/android_view_KeyCharacterMap.cpp;l=117
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/KeyCharacterMap.cpp;l=231
     *
     * Keyboard layouts advertised by applications, like for hardware keyboards via #ACTION_QUERY_KEYBOARD_LAYOUTS
     * Config is stored in `/data/system/input-manager-state.xml`
     * https://github.com/ris58h/custom-keyboard-layout
     * Loading from apps:
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/base/services/core/java/com/android/server/input/InputManagerService.java;l=1221
     * Set:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/core/java/android/hardware/input/InputManager.java;l=89
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/core/java/android/hardware/input/InputManager.java;l=543
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:packages/apps/Settings/src/com/android/settings/inputmethod/KeyboardLayoutDialogFragment.java;l=167
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/base/services/core/java/com/android/server/input/InputManagerService.java;l=1385
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/base/services/core/java/com/android/server/input/PersistentDataStore.java
     * Get overlay keyboard layout
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/base/services/core/java/com/android/server/input/InputManagerService.java;l=2158
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/services/core/jni/com_android_server_input_InputManagerService.cpp;l=616
     */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
            mClient.logInfo(LOG_TAG, "onKeyDown(keyCode=" + keyCode + ", isSystem()=" + event.isSystem() + ", event=" + event + ")");
        if (!isSessionInputReady()) return true;
        if (handleRemappedKeyDown(keyCode, event)) {
            invalidate();
            return true;
        }
        if (isSelectingText()) {
            stopTextSelectionMode();
        }

        if (mClient.onKeyDown(keyCode, event, mTermSession)) {
            invalidate();
            return true;
        } else if (event.isSystem() && (!mClient.shouldBackButtonBeMappedToEscape() || keyCode != KeyEvent.KEYCODE_BACK)) {
            return super.onKeyDown(keyCode, event);
        } else if (event.getAction() == KeyEvent.ACTION_MULTIPLE && keyCode == KeyEvent.KEYCODE_UNKNOWN) {
            mTermSession.write(event.getCharacters());
            return true;
        } else if (keyCode == KeyEvent.KEYCODE_LANGUAGE_SWITCH) {
            return super.onKeyDown(keyCode, event);
        }

        final int metaState = event.getMetaState();
        final boolean controlDown = event.isCtrlPressed() || mClient.readControlKey();
        final boolean leftAltDown = (metaState & KeyEvent.META_ALT_LEFT_ON) != 0 || mClient.readAltKey();
        final boolean shiftDown = event.isShiftPressed() || mClient.readShiftKey();
        final boolean fnDown = event.isFunctionPressed() || mClient.readFnKey();
        final boolean rightAltDownFromEvent = (metaState & KeyEvent.META_ALT_RIGHT_ON) != 0;

        int keyMod = 0;
        if (controlDown) keyMod |= KeyHandler.KEYMOD_CTRL;
        if (event.isAltPressed() || leftAltDown) keyMod |= KeyHandler.KEYMOD_ALT;
        if (shiftDown) keyMod |= KeyHandler.KEYMOD_SHIFT;
        if (event.isNumLockOn()) keyMod |= KeyHandler.KEYMOD_NUM_LOCK;
        if (isKeyEncodingSession()) {
            if (mViewport != null) mViewport.setCursorBlinkState(true);
            if (!event.isFunctionPressed() && handleKeyCodeAction(keyCode, keyMod)) {
                if (TERMINAL_VIEW_KEY_LOGGING_ENABLED) mClient.logInfo(LOG_TAG, "handleKeyCodeAction() took key event");
                return true;
            }
            AndroidKeyEventAdapter.Result mapped = mapKeyEvent(event, controlDown, leftAltDown, shiftDown, fnDown);
            if (mapped == null) return false;
            if (mapped.isKeyEvent()) {
                mTermSession.sendKey(mapped.keyEvent);
                return true;
            }
            if (mapped.isTextEvent()) {
                mTermSession.write(mapped.text.toString());
                return true;
            }
            return false;
        }
        // https://github.com/termux/termux-app/issues/731
        if (!event.isFunctionPressed() && handleKeyCode(keyCode, keyMod)) {
            if (TERMINAL_VIEW_KEY_LOGGING_ENABLED) mClient.logInfo(LOG_TAG, "handleKeyCode() took key event");
            return true;
        }

        // Clear Ctrl since we handle that ourselves:
        int bitsToClear = KeyEvent.META_CTRL_MASK;
        if (rightAltDownFromEvent) {
            // Let right Alt/Alt Gr be used to compose characters.
        } else {
            // Use left alt to send to terminal (e.g. Left Alt+B to jump back a word), so remove:
            bitsToClear |= KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
        }
        int effectiveMetaState = event.getMetaState() & ~bitsToClear;

        if (shiftDown) effectiveMetaState |= KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
        if (fnDown) effectiveMetaState |= KeyEvent.META_FUNCTION_ON;

        int result = event.getUnicodeChar(effectiveMetaState);
        if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
            mClient.logInfo(LOG_TAG, "KeyEvent#getUnicodeChar(" + effectiveMetaState + ") returned: " + result);
        if (result == 0) {
            return false;
        }

        int oldCombiningAccent = mCombiningAccent;
        if ((result & KeyCharacterMap.COMBINING_ACCENT) != 0) {
            // If entered combining accent previously, write it out:
            if (mCombiningAccent != 0)
                inputCodePoint(event.getDeviceId(), mCombiningAccent, controlDown, leftAltDown);
            mCombiningAccent = result & KeyCharacterMap.COMBINING_ACCENT_MASK;
        } else {
            if (mCombiningAccent != 0) {
                int combinedChar = KeyCharacterMap.getDeadChar(mCombiningAccent, result);
                if (combinedChar > 0) result = combinedChar;
                mCombiningAccent = 0;
            }
            inputCodePoint(event.getDeviceId(), result, controlDown, leftAltDown);
        }

        if (mCombiningAccent != oldCombiningAccent) invalidate();

        return true;
    }

    public void inputCodePoint(int eventSource, int codePoint, boolean controlDownFromEvent, boolean leftAltDownFromEvent) {
        if (TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
            mClient.logInfo(LOG_TAG, "inputCodePoint(eventSource=" + eventSource + ", codePoint=" + codePoint + ", controlDownFromEvent=" + controlDownFromEvent + ", leftAltDownFromEvent="
                + leftAltDownFromEvent + ")");
        }

        if (mTermSession == null) return;

        // Ensure cursor is shown when a key is pressed down like long hold on (arrow) keys
        if (mViewport != null)
            mViewport.setCursorBlinkState(true);

        final boolean controlDown = controlDownFromEvent || mClient.readControlKey();
        final boolean altDown = leftAltDownFromEvent || mClient.readAltKey();

        if (mClient.onCodePoint(codePoint, controlDown, altDown, mTermSession)) return;

        if (controlDown) {
            if (codePoint >= 'a' && codePoint <= 'z') {
                codePoint = codePoint - 'a' + 1;
            } else if (codePoint >= 'A' && codePoint <= 'Z') {
                codePoint = codePoint - 'A' + 1;
            } else if (codePoint == ' ' || codePoint == '2') {
                codePoint = 0;
            } else if (codePoint == '[' || codePoint == '3') {
                codePoint = 27; // ^[ (Esc)
            } else if (codePoint == '\\' || codePoint == '4') {
                codePoint = 28;
            } else if (codePoint == ']' || codePoint == '5') {
                codePoint = 29;
            } else if (codePoint == '^' || codePoint == '6') {
                codePoint = 30; // control-^
            } else if (codePoint == '_' || codePoint == '7' || codePoint == '/') {
                // "Ctrl-/ sends 0x1f which is equivalent of Ctrl-_ since the days of VT102"
                // - http://apple.stackexchange.com/questions/24261/how-do-i-send-c-that-is-control-slash-to-the-terminal
                codePoint = 31;
            } else if (codePoint == '8') {
                codePoint = 127; // DEL
            }
        }

        if (codePoint > -1) {
            // If not virtual or soft keyboard.
            if (eventSource > KEY_EVENT_SOURCE_SOFT_KEYBOARD) {
                // Work around bluetooth keyboards sending funny unicode characters instead
                // of the more normal ones from ASCII that terminal programs expect - the
                // desire to input the original characters should be low.
                switch (codePoint) {
                    case 0x02DC: // SMALL TILDE.
                        codePoint = 0x007E; // TILDE (~).
                        break;
                    case 0x02CB: // MODIFIER LETTER GRAVE ACCENT.
                        codePoint = 0x0060; // GRAVE ACCENT (`).
                        break;
                    case 0x02C6: // MODIFIER LETTER CIRCUMFLEX ACCENT.
                        codePoint = 0x005E; // CIRCUMFLEX ACCENT (^).
                        break;
                }
            }

            // If left alt, send escape before the code point to make e.g. Alt+B and Alt+F work in readline:
            mTermSession.writeCodePoint(altDown, codePoint);
        }
    }

    /** Input the specified keyCode if applicable and return if the input was consumed. */
    public boolean handleKeyCode(int keyCode, int keyMod) {
        // Ensure cursor is shown when a key is pressed down like long hold on (arrow) keys
        TerminalViewport viewport = mViewport;
        if (viewport != null)
            viewport.setCursorBlinkState(true);

        if (handleKeyCodeAction(keyCode, keyMod))
            return true;

        if (viewport == null) return false;
        String code = KeyHandler.getCode(keyCode, keyMod, viewport.isCursorKeysApplicationMode(), viewport.isKeypadApplicationMode());
        if (code == null) return false;
        mTermSession.write(code);
        return true;
    }

    public boolean handleKeyCodeAction(int keyCode, int keyMod) {
        boolean shiftDown = (keyMod & KeyHandler.KEYMOD_SHIFT) != 0;

        switch (keyCode) {
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_PAGE_DOWN:
                // shift+page_up and shift+page_down should scroll scrollback history instead of
                // scrolling command history or changing pages
                if (shiftDown) {
                    TerminalViewport viewport = mViewport;
                    if (viewport == null) return false;
                    long time = SystemClock.uptimeMillis();
                    MotionEvent motionEvent = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, 0, 0, 0);
                    doScroll(motionEvent, keyCode == KeyEvent.KEYCODE_PAGE_UP ? -viewport.getRows() : viewport.getRows());
                    motionEvent.recycle();
                    return true;
                }
        }

       return false;
    }

    /**
     * Called when a key is released in the view.
     *
     * @param keyCode The keycode of the key which was released.
     * @param event   A {@link KeyEvent} describing the event.
     * @return Whether the event was handled.
     */
    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
            mClient.logInfo(LOG_TAG, "onKeyUp(keyCode=" + keyCode + ", event=" + event + ")");

        // Do not return for KEYCODE_BACK and send it to the client since user may be trying
        // to exit the activity.
        if (!isSessionInputReady() && keyCode != KeyEvent.KEYCODE_BACK) return true;
        if (handleRemappedKeyUp(keyCode)) {
            invalidate();
            return true;
        }

        if (mClient.onKeyUp(keyCode, event)) {
            invalidate();
            return true;
        } else if (isKeyEncodingSession()) {
            boolean mappedBack = keyCode == KeyEvent.KEYCODE_BACK
                && mClient.shouldBackButtonBeMappedToEscape();
            if (event.isSystem() && !mappedBack) return super.onKeyUp(keyCode, event);
            AndroidKeyEventAdapter.Result mapped = mapKeyEvent(event);
            if (mapped == null) return false;
            if (mapped.isKeyEvent()) {
                mTermSession.sendKey(mapped.keyEvent);
                return true;
            }
            return mapped.isTextEvent();
        } else if (event.isSystem()) {
            // Let system key events through.
            return super.onKeyUp(keyCode, event);
        }

        return true;
    }

    /** Emit one extra-key tap; key-encoding sessions use the encoder, Java keeps the legacy path. */
    public void sendExtraKey(int keyCode, int metaState) {
        KeyEvent event = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, keyCode, 0, metaState);
        if (handleRemappedKeyTap(keyCode, event)) {
            invalidate();
            return;
        }
        if (!isKeyEncodingSession()) {
            KeyEvent keyEvent = new KeyEvent(0, 0, KeyEvent.ACTION_UP, keyCode, 0, metaState);
            onKeyDown(keyCode, keyEvent);
            return;
        }
        if (mClient.onKeyDown(keyCode, event, mTermSession)) {
            mClient.onKeyUp(keyCode, event);
            invalidate();
            return;
        }
        int keyMod = 0;
        if (event.isCtrlPressed() || mClient.readControlKey()) keyMod |= KeyHandler.KEYMOD_CTRL;
        if (event.isAltPressed() || mClient.readAltKey()) keyMod |= KeyHandler.KEYMOD_ALT;
        if (event.isShiftPressed() || mClient.readShiftKey()) keyMod |= KeyHandler.KEYMOD_SHIFT;
        if (!event.isFunctionPressed() && handleKeyCodeAction(keyCode, keyMod)) return;
        AndroidKeyEventAdapter.Result mapped = mapKeyEvent(event);
        if (mapped == null) return;
        if (mapped.isKeyEvent()) {
            if (mViewport != null) mViewport.setCursorBlinkState(true);
            mTermSession.sendKeyTap(mapped.keyEvent);
        } else if (mapped.isTextEvent()) {
            mTermSession.write(mapped.text.toString());
        }
    }

    /**
     * This is called during layout when the size of this view has changed. If you were just added to the view
     * hierarchy, you're called with the old values of 0.
     */
    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        updateSize();
    }

    /** Check if the terminal size in rows and columns should be updated. */
    public void updateSize() {
        int viewWidth = getWidth();
        int viewHeight = getHeight();
        if (viewWidth == 0 || viewHeight == 0 || mTermSession == null) return;

        // Set to 80 and 24 if you want to enable vttest.
        int newColumns = Math.max(4, (int) (viewWidth / mRenderer.mFontWidth));
        int newRows = Math.max(4, (viewHeight - mRenderer.mFontLineSpacingAndAscent) / mRenderer.mFontLineSpacing);

        int cellWidth = (int) mRenderer.getFontWidth();
        int cellHeight = mRenderer.getFontLineSpacing();
        TerminalViewport viewport = mViewport;
        if (viewport == null || newColumns != viewport.getColumns() || newRows != viewport.getRows()
            || cellWidth != mLastCellWidth || cellHeight != mLastCellHeight) {
            mTermSession.updateSize(newColumns, newRows, cellWidth, cellHeight);
            mLastCellWidth = cellWidth;
            mLastCellHeight = cellHeight;
            mViewport = mTermSession.getViewport();
            mEmulator = mTermSession.getEmulator();
            mClient.onEmulatorSet();

            // Update mTerminalCursorBlinkerRunnable inner class viewport on session change
            if (mTerminalCursorBlinkerRunnable != null)
                mTerminalCursorBlinkerRunnable.setViewport(mViewport);

            // Restore cached top row value if session/emulator was switched back from a
            // different session or after activity restart. The top row value also needs to be
            // maintained after opening/closing soft keyboard.
            int topRow = 0;
            if (mViewport != null) {
                int rowsInHistory = mViewport.getActiveTranscriptRows();
                int cachedTopRow = mViewport.getTopRow();
                if (cachedTopRow >= -rowsInHistory) {
                    topRow = cachedTopRow;
                }
            }
            setTopRow(topRow);

            scrollTo(0, 0);
            invalidate();
        }
    }

    @Override
    public void invalidate() {
        RenderHoldGate gate = mRenderHoldGate;
        if (gate != null) {
            if (gate.deferRedraw(SystemClock.uptimeMillis())) {
                if (!mRenderHoldTimeoutScheduled) scheduleRenderHoldTimeout();
                return;
            }
            if (!gate.isDeferring() && mRenderHoldTimeoutScheduled)
                cancelRenderHoldTimeout();
        }
        super.invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (mRenderHoldGate.shouldSkipDraw(SystemClock.uptimeMillis())) {
            if (!mRenderHoldTimeoutScheduled) scheduleRenderHoldTimeout();
            return;
        }
        if (mRenderHoldTimeoutScheduled) cancelRenderHoldTimeout();
        mRenderHoldGate.onDrawStarted();
        if (mViewport == null) {
            canvas.drawColor(0XFF000000);
        } else {
            // render the terminal view and highlight any selected text
            int[] sel = mDefaultSelectors;
            if (mTextSelectionCursorController != null) {
                mTextSelectionCursorController.getSelectors(sel);
            }

            TerminalGraphics graphics = mTermSession != null ? mTermSession.getGraphics() : null;
            GraphicsFrame graphicsFrame = null;
            ImageSource imageSource = null;
            if (graphics != null) {
                long nowMs = System.nanoTime() / 1_000_000L;
                graphicsFrame = graphics.prepareGraphics(nowMs);
                imageSource = graphics.getImageSource();
                scheduleGraphicsAnimation(graphicsFrame, nowMs);
            } else {
                scheduleGraphicsAnimation(null, 0L);
            }

            mRenderer.render(mViewport, canvas, mTopRow, sel[0], sel[1], sel[2], sel[3],
                graphicsFrame, imageSource);

            // render the text selection handles
            renderTextSelection();
        }
    }

    public TerminalSession getCurrentSession() {
        return mTermSession;
    }

    /** Backend-neutral viewport of the displayed session, or null before initialization. */
    @Nullable
    public TerminalViewport getViewport() {
        return mViewport;
    }

    private CharSequence getText() {
        TerminalViewport viewport = mViewport;
        if (viewport == null) return "";
        return viewport.getSelectedText(0, mTopRow, viewport.getColumns(), mTopRow + viewport.getRows());
    }

    public int getCursorX(float x) {
        return (int) (x / mRenderer.mFontWidth);
    }

    public int getCursorY(float y) {
        return (int) (((y - 40) / mRenderer.mFontLineSpacing) + mTopRow);
    }

    public int getPointX(int cx) {
        TerminalViewport viewport = mViewport;
        if (viewport != null && cx > viewport.getColumns()) {
            cx = viewport.getColumns();
        }
        return Math.round(cx * mRenderer.mFontWidth);
    }

    public int getPointY(int cy) {
        return Math.round((cy - mTopRow) * mRenderer.mFontLineSpacing);
    }

    public int getTopRow() {
        return mTopRow;
    }

    public void setTopRow(int topRow) {
        setTopRow(topRow, true);
    }

    public void setTopRow(int topRow, boolean updateEmulator) {
        mTopRow = topRow;
        if (updateEmulator && mViewport != null) {
            mViewport.setTopRow(mTopRow);
        }
    }



    /**
     * Define functions required for AutoFill API
     */
    @RequiresApi(api = Build.VERSION_CODES.O)
    @Override
    public void autofill(AutofillValue value) {
        if (value.isText()) {
            mTermSession.write(value.getTextValue().toString());
        }

        resetAutoFill();
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    @Override
    public int getAutofillType() {
        return mAutoFillType;
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    @Override
    public String[] getAutofillHints() {
        return mAutoFillHints;
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    @Override
    public AutofillValue getAutofillValue() {
        return AutofillValue.forText("");
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    @Override
    public int getImportantForAutofill() {
        return mAutoFillImportance;
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    private synchronized void resetAutoFill() {
        // Restore none type so that AutoFill UI isn't shown anymore.
        mAutoFillType = AUTOFILL_TYPE_NONE;
        mAutoFillImportance = IMPORTANT_FOR_AUTOFILL_NO;
        mAutoFillHints = new String[0];
    }

    public AutofillManager getAutoFillManagerService() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null;

        try {
            Context context = getContext();
            if (context == null) return null;
            return context.getSystemService(AutofillManager.class);
        } catch (Exception e) {
            mClient.logStackTraceWithMessage(LOG_TAG, "Failed to get AutofillManager service", e);
            return null;
        }
    }

    public boolean isAutoFillEnabled() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false;

        try {
            AutofillManager autofillManager = getAutoFillManagerService();
            return autofillManager != null && autofillManager.isEnabled();
        } catch (Exception e) {
            mClient.logStackTraceWithMessage(LOG_TAG, "Failed to check if Autofill is enabled", e);
            return false;
        }
    }

    public synchronized void requestAutoFillUsername() {
        requestAutoFill(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? new String[]{View.AUTOFILL_HINT_USERNAME} :
                null);
    }

    public synchronized void requestAutoFillPassword() {
        requestAutoFill(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? new String[]{View.AUTOFILL_HINT_PASSWORD} :
            null);
    }

    public synchronized void requestAutoFill(String[] autoFillHints) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        if (autoFillHints == null || autoFillHints.length < 1) return;

        try {
            AutofillManager autofillManager = getAutoFillManagerService();
            if (autofillManager != null && autofillManager.isEnabled()) {
                // Update type that will be returned by `getAutofillType()` so that AutoFill UI is shown.
                mAutoFillType = AUTOFILL_TYPE_TEXT;
                // Update importance that will be returned by `getImportantForAutofill()` so that
                // AutoFill considers the view as important.
                mAutoFillImportance = IMPORTANT_FOR_AUTOFILL_YES;
                // Update hints that will be returned by `getAutofillHints()` for which to show AutoFill UI.
                mAutoFillHints = autoFillHints;
                autofillManager.requestAutofill(this);
            }
        } catch (Exception e) {
            mClient.logStackTraceWithMessage(LOG_TAG, "Failed to request Autofill", e);
        }
    }

    public synchronized void cancelRequestAutoFill() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        if (mAutoFillType == AUTOFILL_TYPE_NONE) return;

        try {
            AutofillManager autofillManager = getAutoFillManagerService();
            if (autofillManager != null && autofillManager.isEnabled()) {
                resetAutoFill();
                autofillManager.cancel();
            }
        } catch (Exception e) {
            mClient.logStackTraceWithMessage(LOG_TAG, "Failed to cancel Autofill request", e);
        }
    }





    /**
     * Set terminal cursor blinker rate. It must be between {@link #TERMINAL_CURSOR_BLINK_RATE_MIN}
     * and {@link #TERMINAL_CURSOR_BLINK_RATE_MAX}, otherwise it will be disabled.
     *
     * The {@link #setTerminalCursorBlinkerState(boolean, boolean)} must be called after this
     * for changes to take effect if not disabling.
     *
     * @param blinkRate The value to set.
     * @return Returns {@code true} if setting blinker rate was successfully set, otherwise [@code false}.
     */
    public synchronized boolean setTerminalCursorBlinkerRate(int blinkRate) {
        boolean result;

        // If cursor blinking rate is not valid
        if (blinkRate != 0 && (blinkRate < TERMINAL_CURSOR_BLINK_RATE_MIN || blinkRate > TERMINAL_CURSOR_BLINK_RATE_MAX)) {
            mClient.logError(LOG_TAG, "The cursor blink rate must be in between " + TERMINAL_CURSOR_BLINK_RATE_MIN + "-" + TERMINAL_CURSOR_BLINK_RATE_MAX + ": " + blinkRate);
            mTerminalCursorBlinkerRate = 0;
            result = false;
        } else {
            mClient.logVerbose(LOG_TAG, "Setting cursor blinker rate to " + blinkRate);
            mTerminalCursorBlinkerRate = blinkRate;
            result = true;
        }

        if (mTerminalCursorBlinkerRate == 0) {
            mClient.logVerbose(LOG_TAG, "Cursor blinker disabled");
            stopTerminalCursorBlinker();
        }

        return result;
    }

    /**
     * Sets whether cursor blinker should be started or stopped. Cursor blinker will only be
     * started if {@link #mTerminalCursorBlinkerRate} does not equal 0 and is between
     * {@link #TERMINAL_CURSOR_BLINK_RATE_MIN} and {@link #TERMINAL_CURSOR_BLINK_RATE_MAX}.
     *
     * This should be called when the view holding this activity is resumed or stopped so that
     * cursor blinker does not run when activity is not visible. If you call this on onResume()
     * to start cursor blinking, then ensure that {@link #mEmulator} is set, otherwise wait for the
     * {@link TerminalViewClient#onEmulatorSet()} event after calling {@link #attachSession(TerminalSession)}
     * for the first session added in the activity since blinking will not start if {@link #mEmulator}
     * is not set, like if activity is started again after exiting it with double back press. Do not
     * call this directly after {@link #attachSession(TerminalSession)} since {@link #updateSize()}
     * may return without setting {@link #mEmulator} since width/height may be 0. Its called again in
     * {@link #onSizeChanged(int, int, int, int)}. Calling on onResume() if emulator is already set
     * is necessary, since onEmulatorSet() may not be called after activity is started after device
     * display timeout with double tap and not power button.
     *
     * It should also be called on the
     * {@link com.termux.terminal.TerminalSessionClient#onTerminalCursorStateChange(boolean)}
     * callback when cursor is enabled or disabled so that blinker is disabled if cursor is not
     * to be shown. It should also be checked if activity is visible if blinker is to be started
     * before calling this.
     *
     * It should also be called after terminal is reset with {@link TerminalSession#reset()} in case
     * cursor blinker was disabled before reset due to call to
     * {@link com.termux.terminal.TerminalSessionClient#onTerminalCursorStateChange(boolean)}.
     *
     * How cursor blinker starting works is by registering a {@link Runnable} with the looper of
     * the main thread of the app which when run, toggles the cursor blinking state and re-registers
     * itself to be called with the delay set by {@link #mTerminalCursorBlinkerRate}. When cursor
     * blinking needs to be disabled, we just cancel any callbacks registered. We don't run our own
     * "thread" and let the thread for the main looper do the work for us, whose usage is also
     * required to update the UI, since it also handles other calls to update the UI as well based
     * on a queue.
     *
     * Note that when moving cursor in text editors like nano, the cursor state is quickly
     * toggled `-> off -> on`, which would call this very quickly sequentially. So that if cursor
     * is moved 2 or more times quickly, like long hold on arrow keys, it would trigger
     * `-> off -> on -> off -> on -> ...`, and the "on" callback at index 2 is automatically
     * cancelled by next "off" callback at index 3 before getting a chance to be run. For this case
     * we log only if {@link #TERMINAL_VIEW_KEY_LOGGING_ENABLED} is enabled, otherwise would clutter
     * the log. We don't start the blinking with a delay to immediately show cursor in case it was
     * previously not visible.
     *
     * @param start If cursor blinker should be started or stopped.
     * @param startOnlyIfCursorEnabled If set to {@code true}, then it will also be checked if the
     *                                 cursor is even enabled by {@link TerminalEmulator} before
     *                                 starting the cursor blinker.
     */
    public synchronized void setTerminalCursorBlinkerState(boolean start, boolean startOnlyIfCursorEnabled) {
        // Stop any existing cursor blinker callbacks
        stopTerminalCursorBlinker();

        TerminalViewport viewport = mViewport;
        if (viewport == null) return;

        viewport.setCursorBlinkingEnabled(false);

        if (start) {
            // If cursor blinker is not enabled or is not valid
            if (mTerminalCursorBlinkerRate < TERMINAL_CURSOR_BLINK_RATE_MIN || mTerminalCursorBlinkerRate > TERMINAL_CURSOR_BLINK_RATE_MAX)
                return;
            // If cursor blinder is to be started only if cursor is enabled
            else if (startOnlyIfCursorEnabled && !viewport.isCursorEnabled()) {
                if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
                    mClient.logVerbose(LOG_TAG, "Ignoring call to start cursor blinker since cursor is not enabled");
                return;
            }

            // Start cursor blinker runnable
            if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
                mClient.logVerbose(LOG_TAG, "Starting cursor blinker with the blink rate " + mTerminalCursorBlinkerRate);
            if (mTerminalCursorBlinkerHandler == null)
                mTerminalCursorBlinkerHandler = new Handler(Looper.getMainLooper());
            mTerminalCursorBlinkerRunnable = new TerminalCursorBlinkerRunnable(viewport, mTerminalCursorBlinkerRate);
            viewport.setCursorBlinkingEnabled(true);
            mTerminalCursorBlinkerRunnable.run();
        }
    }

    /**
     * Cancel the terminal cursor blinker callbacks
     */
    private void stopTerminalCursorBlinker() {
        if (mTerminalCursorBlinkerHandler != null && mTerminalCursorBlinkerRunnable != null) {
            if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
                mClient.logVerbose(LOG_TAG, "Stopping cursor blinker");
            mTerminalCursorBlinkerHandler.removeCallbacks(mTerminalCursorBlinkerRunnable);
        }
    }

    private class TerminalCursorBlinkerRunnable implements Runnable {

        private TerminalViewport mViewport;
        private final int mBlinkRate;

        // Initialize with false so that initial blink state is visible after toggling
        boolean mCursorVisible = false;

        public TerminalCursorBlinkerRunnable(TerminalViewport viewport, int blinkRate) {
            mViewport = viewport;
            mBlinkRate = blinkRate;
        }

        public void setViewport(TerminalViewport viewport) {
            mViewport = viewport;
        }

        public void run() {
            try {
                if (mViewport != null) {
                    // Toggle the blink state and then invalidate() the view so
                    // that onDraw() is called, which then calls TerminalRenderer.render()
                    // which checks with TerminalViewport.shouldCursorBeVisible() to decide whether
                    // to draw the cursor or not
                    mCursorVisible = !mCursorVisible;
                    //mClient.logVerbose(LOG_TAG, "Toggling cursor blink state to " + mCursorVisible);
                    mViewport.setCursorBlinkState(mCursorVisible);
                    invalidate();
                }
            } finally {
                // Recall the Runnable after mBlinkRate milliseconds to toggle the blink state
                mTerminalCursorBlinkerHandler.postDelayed(this, mBlinkRate);
            }
        }
    }



    /**
     * Define functions required for text selection and its handles.
     */
    TextSelectionCursorController getTextSelectionCursorController() {
        if (mTextSelectionCursorController == null) {
            mTextSelectionCursorController = new TextSelectionCursorController(this);

            final ViewTreeObserver observer = getViewTreeObserver();
            if (observer != null) {
                observer.addOnTouchModeChangeListener(mTextSelectionCursorController);
            }
        }

        return mTextSelectionCursorController;
    }

    private void showTextSelectionCursors(MotionEvent event) {
        getTextSelectionCursorController().show(event);
    }

    private boolean hideTextSelectionCursors() {
        return getTextSelectionCursorController().hide();
    }

    private void renderTextSelection() {
        if (mTextSelectionCursorController != null)
            mTextSelectionCursorController.render();
    }

    public boolean isSelectingText() {
        if (mTextSelectionCursorController != null) {
            return mTextSelectionCursorController.isActive();
        } else {
            return false;
        }
    }

    /** Get the currently selected text if selecting. */
    public String getSelectedText() {
        if (isSelectingText() && mTextSelectionCursorController != null)
            return mTextSelectionCursorController.getSelectedText();
        else
            return null;
    }

    /** Get the selected text stored before "MORE" button was pressed on the context menu. */
    @Nullable
    public String getStoredSelectedText() {
        return mTextSelectionCursorController != null ? mTextSelectionCursorController.getStoredSelectedText() : null;
    }

    /** Unset the selected text stored before "MORE" button was pressed on the context menu. */
    public void unsetStoredSelectedText() {
        if (mTextSelectionCursorController != null) mTextSelectionCursorController.unsetStoredSelectedText();
    }

    private ActionMode getTextSelectionActionMode() {
        if (mTextSelectionCursorController != null) {
            return mTextSelectionCursorController.getActionMode();
        } else {
            return null;
        }
    }

    public void startTextSelectionMode(MotionEvent event) {
        if (!requestFocus()) {
            return;
        }

        showTextSelectionCursors(event);
        mClient.copyModeChanged(isSelectingText());

        invalidate();
    }

    public void stopTextSelectionMode() {
        if (hideTextSelectionCursors()) {
            mClient.copyModeChanged(isSelectingText());
            invalidate();
        }
    }

    private void decrementYTextSelectionCursors(int decrement) {
        if (mTextSelectionCursorController != null) {
            mTextSelectionCursorController.decrementYTextSelectionCursors(decrement);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();

        if (mTextSelectionCursorController != null) {
            getViewTreeObserver().addOnTouchModeChangeListener(mTextSelectionCursorController);
        }
    }

    private TerminalKeyRemap.Mapping findKeyRemap(int keyCode, KeyEvent event) {
        if (mClient == null || event == null || event.getAction() == KeyEvent.ACTION_MULTIPLE) return null;
        List<TerminalKeyRemap.Mapping> mappings = mClient.getKeyRemaps();
        if (mappings == null || mappings.isEmpty()) return null;
        TerminalKeyEvent.Key sourceKey = AndroidKeyEventAdapter.mapKeyCode(keyCode, false);
        if (sourceKey == TerminalKeyEvent.Key.UNIDENTIFIED) return null;
        int mods = AndroidKeyEventAdapter.mapModifiers(event.getMetaState(),
            mClient.readControlKey(), mClient.readAltKey(), mClient.readShiftKey())
            & (TerminalKeyEvent.MOD_SHIFT | TerminalKeyEvent.MOD_CTRL
                | TerminalKeyEvent.MOD_ALT | TerminalKeyEvent.MOD_SUPER);
        if ((mods & TerminalKeyEvent.MOD_SUPER) != 0) return null;
        return TerminalKeyRemap.find(mappings, sourceKey, mods);
    }

    private boolean handleRemappedKeyDown(int keyCode, KeyEvent event) {
        TerminalKeyRemap.Mapping mapping = event.getAction() == KeyEvent.ACTION_DOWN
            && event.getRepeatCount() > 0 ? mActiveKeyRemaps.get(keyCode) : null;
        if (mapping == null) mapping = findKeyRemap(keyCode, event);
        if (mapping == null) return false;
        if (event.getAction() == KeyEvent.ACTION_UP) {
            executeRemappedKey(mapping, TerminalKeyEvent.Action.PRESS, true);
            return true;
        }
        if (mapping.isAction()) {
            if (event.getRepeatCount() == 0) {
                executeRemappedKey(mapping, TerminalKeyEvent.Action.PRESS, false);
            }
        } else {
            TerminalKeyEvent.Action action = event.getRepeatCount() > 0
                ? TerminalKeyEvent.Action.REPEAT : TerminalKeyEvent.Action.PRESS;
            executeRemappedKey(mapping, action, false);
        }
        mActiveKeyRemaps.put(keyCode, mapping);
        return true;
    }

    private boolean handleRemappedKeyTap(int keyCode, KeyEvent event) {
        TerminalKeyRemap.Mapping mapping = findKeyRemap(keyCode, event);
        if (mapping == null) return false;
        executeRemappedKey(mapping, TerminalKeyEvent.Action.PRESS, true);
        return true;
    }

    private void executeRemappedKey(TerminalKeyRemap.Mapping mapping,
                                    TerminalKeyEvent.Action action, boolean tap) {
        boolean copyAction = mapping.isAction() && mapping.action == TerminalKeyRemap.Action.COPY;
        if (isSelectingText() && !copyAction) {
            stopTextSelectionMode();
        }
        if (mapping.isAction()) {
            performRemappedAction(mapping.action);
        } else if (isKeyEncodingSession()) {
            TerminalKeyEvent event = createRemappedKeyEvent(mapping, action, false);
            if (tap) mTermSession.sendKeyTap(event);
            else mTermSession.sendKey(event);
        } else {
            sendRemappedLegacyKey(mapping);
        }
    }

    private boolean handleRemappedKeyUp(int keyCode) {
        TerminalKeyRemap.Mapping mapping = mActiveKeyRemaps.remove(keyCode);
        if (mapping == null) return false;
        if (!mapping.isAction() && isKeyEncodingSession()) {
            mTermSession.sendKey(createRemappedKeyEvent(mapping, TerminalKeyEvent.Action.RELEASE, true));
        }
        return true;
    }

    private void performRemappedAction(TerminalKeyRemap.Action action) {
        if (mClient != null) mClient.onKeyRemapAction(action, mTermSession);
    }

    private static TerminalKeyEvent createRemappedKeyEvent(TerminalKeyRemap.Mapping mapping,
                                                            TerminalKeyEvent.Action action, boolean release) {
        byte[] utf8 = new byte[0];
        int unshiftedCodepoint = 0;
        int targetKeyCode = AndroidKeyEventAdapter.keyCodeForTerminalKey(mapping.targetKey);
        if (targetKeyCode >= KeyEvent.KEYCODE_A && targetKeyCode <= KeyEvent.KEYCODE_Z) {
            char lower = (char) ('a' + targetKeyCode - KeyEvent.KEYCODE_A);
            char text = (mapping.targetMods & TerminalKeyEvent.MOD_SHIFT) != 0
                ? Character.toUpperCase(lower) : lower;
            unshiftedCodepoint = lower;
            if (!release) utf8 = String.valueOf(text).getBytes(StandardCharsets.UTF_8);
        } else if (targetKeyCode >= KeyEvent.KEYCODE_0 && targetKeyCode <= KeyEvent.KEYCODE_9) {
            char digit = (char) ('0' + targetKeyCode - KeyEvent.KEYCODE_0);
            unshiftedCodepoint = digit;
            if (!release) utf8 = String.valueOf(digit).getBytes(StandardCharsets.UTF_8);
        } else if (mapping.targetKey == TerminalKeyEvent.Key.SPACE) {
            if (!release) utf8 = new byte[]{' '};
            unshiftedCodepoint = ' ';
        }
        return new TerminalKeyEvent(mapping.targetKey, action, mapping.targetMods, 0,
            utf8, unshiftedCodepoint, false);
    }

    private void sendRemappedLegacyKey(TerminalKeyRemap.Mapping mapping) {
        TerminalSession session = mTermSession;
        if (session == null) return;
        TerminalViewport viewport = mViewport;
        if (viewport != null) viewport.setCursorBlinkState(true);
        int keyMod = 0;
        if ((mapping.targetMods & TerminalKeyEvent.MOD_CTRL) != 0) keyMod |= KeyHandler.KEYMOD_CTRL;
        if ((mapping.targetMods & TerminalKeyEvent.MOD_ALT) != 0) keyMod |= KeyHandler.KEYMOD_ALT;
        if ((mapping.targetMods & TerminalKeyEvent.MOD_SHIFT) != 0) keyMod |= KeyHandler.KEYMOD_SHIFT;
        int targetKeyCode = AndroidKeyEventAdapter.keyCodeForTerminalKey(mapping.targetKey);
        if (targetKeyCode != 0) {
            String code = KeyHandler.getCode(targetKeyCode, keyMod,
                viewport != null && viewport.isCursorKeysApplicationMode(),
                viewport != null && viewport.isKeypadApplicationMode());
            if (code != null) {
                session.write(code);
                return;
            }
        }
        int codePoint = legacyTextCodePoint(mapping);
        if (codePoint >= 0) {
            session.writeCodePoint((mapping.targetMods & TerminalKeyEvent.MOD_ALT) != 0, codePoint);
        }
    }

    private static int legacyTextCodePoint(TerminalKeyRemap.Mapping mapping) {
        int targetKeyCode = AndroidKeyEventAdapter.keyCodeForTerminalKey(mapping.targetKey);
        int codePoint = -1;
        if (targetKeyCode >= KeyEvent.KEYCODE_A && targetKeyCode <= KeyEvent.KEYCODE_Z) {
            char lower = (char) ('a' + targetKeyCode - KeyEvent.KEYCODE_A);
            codePoint = (mapping.targetMods & TerminalKeyEvent.MOD_SHIFT) != 0
                ? Character.toUpperCase(lower) : lower;
        } else if (targetKeyCode >= KeyEvent.KEYCODE_0 && targetKeyCode <= KeyEvent.KEYCODE_9) {
            codePoint = '0' + targetKeyCode - KeyEvent.KEYCODE_0;
        } else if (mapping.targetKey == TerminalKeyEvent.Key.SPACE) {
            codePoint = ' ';
        }
        if (codePoint < 0 || (mapping.targetMods & TerminalKeyEvent.MOD_CTRL) == 0) return codePoint;
        if (codePoint >= 'a' && codePoint <= 'z') return codePoint - 'a' + 1;
        if (codePoint >= 'A' && codePoint <= 'Z') return codePoint - 'A' + 1;
        if (codePoint == ' ' || codePoint == '2') return 0;
        if (codePoint == '[' || codePoint == '3') return 27;
        if (codePoint == '\\' || codePoint == '4') return 28;
        if (codePoint == ']' || codePoint == '5') return 29;
        if (codePoint == '^' || codePoint == '6') return 30;
        if (codePoint == '_' || codePoint == '7' || codePoint == '/') return 31;
        if (codePoint == '8') return 127;
        return codePoint;
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus) mActiveKeyRemaps.clear();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        mActiveKeyRemaps.clear();
        cancelRenderHoldTimeout();
        mRenderHoldGate.reset();
        clearGraphicsState();
        if (mClient != null) mClient.onTerminalViewDetached();

        if (mTextSelectionCursorController != null) {
            // Might solve the following exception
            // android.view.WindowLeaked: Activity com.termux.app.TermuxActivity has leaked window android.widget.PopupWindow
            stopTextSelectionMode();

            getViewTreeObserver().removeOnTouchModeChangeListener(mTextSelectionCursorController);
            mTextSelectionCursorController.onDetached();
        }
    }



    /**
     * Define functions required for long hold toolbar.
     */
    private final Runnable mShowFloatingToolbar = new Runnable() {
        @RequiresApi(api = Build.VERSION_CODES.M)
        @Override
        public void run() {
            if (getTextSelectionActionMode() != null) {
                getTextSelectionActionMode().hide(0);  // hide off.
            }
        }
    };

    @RequiresApi(api = Build.VERSION_CODES.M)
    private void showFloatingToolbar() {
        if (getTextSelectionActionMode() != null) {
            int delay = ViewConfiguration.getDoubleTapTimeout();
            postDelayed(mShowFloatingToolbar, delay);
        }
    }

    @RequiresApi(api = Build.VERSION_CODES.M)
    void hideFloatingToolbar() {
        if (getTextSelectionActionMode() != null) {
            removeCallbacks(mShowFloatingToolbar);
            getTextSelectionActionMode().hide(-1);
        }
    }

    public void updateFloatingToolbarVisibility(MotionEvent event) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && getTextSelectionActionMode() != null) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    hideFloatingToolbar();
                    break;
                case MotionEvent.ACTION_UP:  // fall through
                case MotionEvent.ACTION_CANCEL:
                    showFloatingToolbar();
            }
        }
    }

}
