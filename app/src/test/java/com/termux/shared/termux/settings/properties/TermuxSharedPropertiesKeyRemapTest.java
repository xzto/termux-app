package com.termux.shared.termux.settings.properties;

import com.termux.app.TerminalTestProperties;
import com.termux.terminal.TerminalKeyEvent;
import com.termux.terminal.TerminalKeyRemap;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class TermuxSharedPropertiesKeyRemapTest {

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
    public void absentAndDisabledProduceNoRemaps() {
        Assert.assertTrue(mProperties.getKeyRemaps().isEmpty());
        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_KEY_REMAP, "");
        Assert.assertTrue(mProperties.getKeyRemaps().isEmpty());
        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_KEY_REMAP, "disabled");
        Assert.assertTrue(mProperties.getKeyRemaps().isEmpty());
    }

    @Test
    public void parsesAndReloadsMappings() {
        TerminalTestProperties.setProperty(mProperties, TermuxPropertyConstants.KEY_KEY_REMAP,
            "ctrl+backspace=alt+backspace, ctrl+shift+c=copy, ctrl+shift+v=paste");
        List<TerminalKeyRemap.Mapping> remaps = mProperties.getKeyRemaps();
        Assert.assertEquals(3, remaps.size());

        TerminalKeyRemap.Mapping backspace = remaps.get(0);
        Assert.assertEquals(TerminalKeyEvent.Key.BACKSPACE, backspace.sourceKey);
        Assert.assertEquals(TerminalKeyEvent.MOD_CTRL, backspace.sourceMods);
        Assert.assertEquals(TerminalKeyEvent.Key.BACKSPACE, backspace.targetKey);
        Assert.assertEquals(TerminalKeyEvent.MOD_ALT, backspace.targetMods);
        Assert.assertEquals(TerminalKeyRemap.Action.COPY, remaps.get(1).action);
        Assert.assertEquals(TerminalKeyRemap.Action.PASTE, remaps.get(2).action);

        TerminalTestProperties.setProperty(mProperties, TermuxPropertyConstants.KEY_KEY_REMAP,
            "ctrl+backspace=alt+backspace");
        Assert.assertEquals(1, mProperties.getKeyRemaps().size());

        TerminalTestProperties.setProperty(mProperties, TermuxPropertyConstants.KEY_KEY_REMAP,
            "disabled");
        Assert.assertTrue(mProperties.getKeyRemaps().isEmpty());
    }

    @Test
    public void invalidValueProducesNoRemapsInsteadOfFailingLoad() {
        TerminalTestProperties.setProperty(mProperties, TermuxPropertyConstants.KEY_KEY_REMAP,
            "ctrl+backspace=not-a-key");
        Assert.assertTrue(mProperties.getKeyRemaps().isEmpty());

        TerminalTestProperties.setProperty(mProperties, TermuxPropertyConstants.KEY_KEY_REMAP,
            "ctrl+backspace=alt+backspace");
        Assert.assertEquals(1, mProperties.getKeyRemaps().size());
    }

}
