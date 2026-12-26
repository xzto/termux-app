package com.termux.shared.termux.settings.properties;

import com.termux.app.TerminalTestProperties;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

@RunWith(RobolectricTestRunner.class)
public class TermuxExitRetainPropertyTest {

    @Test
    public void parsesExitRetainMsWithRangeAndFallback() {
        Assert.assertEquals(500,
            TermuxSharedProperties.getTerminalExitRetainMsInternalPropertyValueFromValue(null));
        Assert.assertEquals(0,
            TermuxSharedProperties.getTerminalExitRetainMsInternalPropertyValueFromValue("0"));
        Assert.assertEquals(750,
            TermuxSharedProperties.getTerminalExitRetainMsInternalPropertyValueFromValue("750"));
        Assert.assertEquals(60000,
            TermuxSharedProperties.getTerminalExitRetainMsInternalPropertyValueFromValue("60000"));
        Assert.assertEquals(500,
            TermuxSharedProperties.getTerminalExitRetainMsInternalPropertyValueFromValue("-1"));
        Assert.assertEquals(500,
            TermuxSharedProperties.getTerminalExitRetainMsInternalPropertyValueFromValue("60001"));
        Assert.assertEquals(500,
            TermuxSharedProperties.getTerminalExitRetainMsInternalPropertyValueFromValue("abc"));
        Assert.assertEquals(500,
            TermuxSharedProperties.getTerminalExitRetainMsInternalPropertyValueFromValue(""));
    }

    @Test
    public void loadsExitRetainMsFromTermuxPropertiesFile() throws Exception {
        File file = File.createTempFile("termux-exit-retain-test", ".properties");
        file.deleteOnExit();
        Files.write(file.toPath(), "terminal-exit-retain-ms=750\n".getBytes(StandardCharsets.US_ASCII));
        TermuxAppSharedProperties properties = TerminalTestProperties.install(
            RuntimeEnvironment.getApplication(), file);
        try {
            Assert.assertEquals("terminal-exit-retain-ms",
                TermuxPropertyConstants.KEY_TERMINAL_EXIT_RETAIN_MS);
            Assert.assertEquals(750, properties.getTerminalExitRetainMs());
            Assert.assertEquals(750, properties.getInternalPropertyValue(
                TermuxPropertyConstants.KEY_TERMINAL_EXIT_RETAIN_MS, true));

            TerminalTestProperties.setProperty(properties,
                TermuxPropertyConstants.KEY_TERMINAL_EXIT_RETAIN_MS, "0");
            Assert.assertEquals(0, properties.getTerminalExitRetainMs());

            TerminalTestProperties.setProperty(properties,
                TermuxPropertyConstants.KEY_TERMINAL_EXIT_RETAIN_MS, "-5");
            Assert.assertEquals(500, properties.getTerminalExitRetainMs());
        } finally {
            TerminalTestProperties.restore();
        }
    }

}
