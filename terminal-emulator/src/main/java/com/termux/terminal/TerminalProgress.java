package com.termux.terminal;

/** Bounded backend-neutral view of the latest OSC 9;4 progress report. */
public final class TerminalProgress {

    public enum State { REMOVE, NORMAL, PAUSED, ERROR, INDETERMINATE }

    public static final TerminalProgress NONE = new TerminalProgress(State.REMOVE, 0);

    private final State state;
    private final int percent;

    private TerminalProgress(State state, int percent) {
        this.state = state;
        this.percent = percent;
    }

    public static TerminalProgress of(State state, int percent) {
        if (state == null || state == State.REMOVE) return NONE;
        return new TerminalProgress(state, Math.max(0, Math.min(100, percent)));
    }

    /** Maps bridge words: 0 remove, 1 normal, 2 error, 3 indeterminate, 4 pause. */
    static TerminalProgress fromBridge(int state, int percent, boolean valid) {
        if (!valid) return NONE;
        switch (state) {
            case 1: return of(State.NORMAL, percent);
            case 2: return of(State.ERROR, percent);
            case 3: return of(State.INDETERMINATE, percent);
            case 4: return of(State.PAUSED, percent);
            default: return NONE;
        }
    }

    public State getState() {
        return state;
    }

    public int getPercent() {
        return percent;
    }

    public boolean isActive() {
        return state != State.REMOVE;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof TerminalProgress)) return false;
        TerminalProgress progress = (TerminalProgress) other;
        return state == progress.state && percent == progress.percent;
    }

    @Override
    public int hashCode() {
        return 31 * state.hashCode() + percent;
    }

}
