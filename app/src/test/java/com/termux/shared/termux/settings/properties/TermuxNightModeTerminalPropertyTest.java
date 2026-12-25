package com.termux.shared.termux.settings.properties;

import com.termux.app.TerminalTestProperties;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

@RunWith(RobolectricTestRunner.class)
public class TermuxNightModeTerminalPropertyTest {

    @Test
    public void normalizesTerminalNightModeAndDefaultsToDark() {
        Assert.assertEquals("light", TermuxSharedProperties.getNightModeTerminalInternalPropertyValueFromValue("light"));
        Assert.assertEquals("dark", TermuxSharedProperties.getNightModeTerminalInternalPropertyValueFromValue(" DARK "));
        Assert.assertEquals("system", TermuxSharedProperties.getNightModeTerminalInternalPropertyValueFromValue("System"));
        Assert.assertEquals("follow-ui", TermuxSharedProperties.getNightModeTerminalInternalPropertyValueFromValue("Follow-UI"));
        Assert.assertEquals("dark", TermuxSharedProperties.getNightModeTerminalInternalPropertyValueFromValue(null));
        Assert.assertEquals("dark", TermuxSharedProperties.getNightModeTerminalInternalPropertyValueFromValue(""));
        Assert.assertEquals("dark", TermuxSharedProperties.getNightModeTerminalInternalPropertyValueFromValue("true"));
        Assert.assertEquals("dark", TermuxSharedProperties.getNightModeTerminalInternalPropertyValueFromValue("false"));
        Assert.assertEquals("dark", TermuxSharedProperties.getNightModeTerminalInternalPropertyValueFromValue("auto"));
    }

    @Test
    public void loadsTerminalNightModeFromTermuxProperties() throws Exception {
        File file = File.createTempFile("termux-terminal-mode-test", ".properties");
        file.deleteOnExit();
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write("night-mode-terminal=follow-ui\nnight-mode=true\n".getBytes(StandardCharsets.US_ASCII));
        }
        TermuxAppSharedProperties properties = TerminalTestProperties.install(
            RuntimeEnvironment.getApplication(), file);
        try {
            Assert.assertEquals("follow-ui", properties.getNightModeTerminal());
            Assert.assertEquals("true", properties.getNightMode());
        } finally {
            TerminalTestProperties.restore();
        }
    }

}
