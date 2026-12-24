package com.termux.view;

/**
 * Redraw deferral state for synchronized output (mode 2026). The backend hold is
 * bounded so a missing release cannot freeze the view indefinitely.
 */
final class RenderHoldGate {
    /** Maximum time redraws are deferred while the terminal stays held. */
    static final long MAX_HOLD_MS = 500L;

    private boolean mRenderHeld;
    private boolean mForcedAwake;
    private boolean mPendingRedraw;
    private long mDeadlineMs;

    /** Applies a hold transition; true when a final frame redraw must be requested. */
    boolean setHeld(boolean held, long nowMs) {
        if (held == mRenderHeld) return false;
        boolean wasHeld = mRenderHeld;
        mRenderHeld = held;
        if (held) {
            mForcedAwake = false;
            mDeadlineMs = nowMs + MAX_HOLD_MS;
            return false;
        }
        mForcedAwake = false;
        mDeadlineMs = 0L;
        return wasHeld;
    }

    /** True while redraws are being deferred; expired holds wake instead of deferring. */
    boolean deferRedraw(long nowMs) {
        if (!isDeferring()) return false;
        if (nowMs >= mDeadlineMs) {
            forceAwake();
            return false;
        }
        mPendingRedraw = true;
        return true;
    }

    /** True when a draw should be skipped and marked pending instead of rendering. */
    boolean shouldSkipDraw(long nowMs) {
        return deferRedraw(nowMs);
    }

    void onDrawStarted() {
        mPendingRedraw = false;
    }

    /** Forces the current hold awake; true when a redraw must be requested. */
    boolean wake() {
        if (!isDeferring()) return false;
        forceAwake();
        return true;
    }

    /** Forces the current hold awake once its bounded lifetime expires. */
    boolean expire(long nowMs) {
        if (!isDeferring() || nowMs < mDeadlineMs) return false;
        forceAwake();
        return true;
    }

    /** Remaining delay until the hold expires, or -1 when no timeout is active. */
    long timeoutDelayMs(long nowMs) {
        if (!isDeferring()) return -1L;
        return Math.max(0L, mDeadlineMs - nowMs);
    }

    boolean isRenderHeld() {
        return mRenderHeld;
    }

    boolean isForcedAwake() {
        return mForcedAwake;
    }

    boolean isDeferring() {
        return mRenderHeld && !mForcedAwake;
    }

    boolean hasPendingRedraw() {
        return mPendingRedraw;
    }

    void reset() {
        mRenderHeld = false;
        mForcedAwake = false;
        mPendingRedraw = false;
        mDeadlineMs = 0L;
    }

    private void forceAwake() {
        mForcedAwake = true;
        mDeadlineMs = 0L;
    }
}
