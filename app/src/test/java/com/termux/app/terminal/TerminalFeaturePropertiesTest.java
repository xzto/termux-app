package com.termux.app.terminal;

import com.termux.app.TerminalTestProperties;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

@RunWith(RobolectricTestRunner.class)
public class TerminalFeaturePropertiesTest {

    private TermuxAppSharedProperties mProperties;

    @Before
    public void setUp() throws Exception {
        mProperties = TerminalTestProperties.install(RuntimeEnvironment.getApplication());
    }

    @After
    public void tearDown() throws Exception {
        TerminalTestProperties.restore();
    }

    @Test
    public void defaultPropertyNamesAndValues() {
        Assert.assertEquals("terminal-notifications",
            TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS);
        Assert.assertEquals("terminal-clipboard-reads",
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_READS);
        Assert.assertEquals("terminal-clipboard-writes",
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES);
        Assert.assertEquals("terminal-clipboard-writes-always",
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS);
        Assert.assertEquals("terminal-resize-window",
            TermuxPropertyConstants.KEY_TERMINAL_RESIZE_WINDOW);
        Assert.assertFalse(mProperties.areTerminalNotificationsEnabled());
        Assert.assertFalse(mProperties.areTerminalClipboardReadsEnabled());
        Assert.assertFalse(mProperties.areTerminalClipboardWritesEnabled());
        Assert.assertFalse(mProperties.areTerminalClipboardWritesAlwaysAllowed());
        Assert.assertFalse(mProperties.isTerminalResizeWindowEnabled());
    }

    @Test
    public void parsesTrueFalseAndInvalidBooleanValues() {
        assertParsed("true", true);
        assertParsed("false", false);
        assertParsed("TRUE", true);
        assertParsed("yes", false);
        assertParsed(null, false);
    }

    private void assertParsed(String value, boolean expected) {
        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS, value);
        Assert.assertEquals(expected, mProperties.areTerminalNotificationsEnabled());

        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_READS, value);
        Assert.assertEquals(expected, mProperties.areTerminalClipboardReadsEnabled());

        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES, value);
        Assert.assertEquals(expected, mProperties.areTerminalClipboardWritesEnabled());

        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS, value);
        Assert.assertEquals(expected, mProperties.areTerminalClipboardWritesAlwaysAllowed());

        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_RESIZE_WINDOW, value);
        Assert.assertEquals(expected, mProperties.isTerminalResizeWindowEnabled());
    }

}
