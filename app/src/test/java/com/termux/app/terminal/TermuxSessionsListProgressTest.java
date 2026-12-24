package com.termux.app.terminal;

import com.termux.terminal.TerminalProgress;

import org.junit.Assert;
import org.junit.Test;

public class TermuxSessionsListProgressTest {

    @Test
    public void formatsOnlyKnownBoundedProgressStates() {
        Assert.assertEquals("", TermuxSessionsListViewController.formatProgress(null));
        Assert.assertEquals("", TermuxSessionsListViewController.formatProgress(TerminalProgress.NONE));
        Assert.assertEquals("[42%] ", TermuxSessionsListViewController.formatProgress(
            TerminalProgress.of(TerminalProgress.State.NORMAL, 42)));
        Assert.assertEquals("[75% paused] ", TermuxSessionsListViewController.formatProgress(
            TerminalProgress.of(TerminalProgress.State.PAUSED, 75)));
        Assert.assertEquals("[100% error] ", TermuxSessionsListViewController.formatProgress(
            TerminalProgress.of(TerminalProgress.State.ERROR, 999)));
        Assert.assertEquals("[indeterminate] ", TermuxSessionsListViewController.formatProgress(
            TerminalProgress.of(TerminalProgress.State.INDETERMINATE, 25)));
    }

}
