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

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
    public void repeatedLinesReloadInOrderIncludingSpacedSeparators() throws Exception {
        File file = mProperties.getPropertiesFile();
        Files.write(file.toPath(), (
            "  key-remap   = ctrl+backspace=alt+backspace\n"
                + "key-remap : ctrl+shift+c=copy\n"
                + "key-remap=ctrl+shift+v=paste\n").getBytes(StandardCharsets.UTF_8));
        mProperties.loadTermuxPropertiesFromDisk();

        List<TerminalKeyRemap.Mapping> remaps = mProperties.getKeyRemaps();
        Assert.assertEquals(3, remaps.size());
        Assert.assertEquals(TerminalKeyEvent.Key.BACKSPACE, remaps.get(0).sourceKey);
        Assert.assertEquals(TerminalKeyRemap.Action.COPY, remaps.get(1).action);
        Assert.assertEquals(TerminalKeyRemap.Action.PASTE, remaps.get(2).action);
        Assert.assertEquals(
            "ctrl+backspace=alt+backspace\nctrl+shift+c=copy\nctrl+shift+v=paste",
            mProperties.getPropertyValue(TermuxPropertyConstants.KEY_KEY_REMAP, null, true));
    }

    @Test
    public void includedArrayOverridesEarlierAndLaterLineOverridesIncludedArray() throws Exception {
        File extra = File.createTempFile("termux-key-remap-extra", ".properties");
        extra.deleteOnExit();
        File primary = mProperties.getPropertiesFile();
        try {
            Files.write(extra.toPath(), (
                "key-remap=ctrl+shift+c=copy\n"
                    + "key-remap=ctrl+shift+v=paste\n").getBytes(StandardCharsets.UTF_8));
            Files.write(primary.toPath(), (
                "key-remap=ctrl+backspace=alt+backspace\n"
                    + "key-remap=ctrl+a=alt+b\n"
                    + "include = " + extra.getAbsolutePath() + "\n")
                .getBytes(StandardCharsets.UTF_8));
            mProperties.loadTermuxPropertiesFromDisk();

            List<TerminalKeyRemap.Mapping> included = mProperties.getKeyRemaps();
            Assert.assertEquals(2, included.size());
            Assert.assertEquals(TerminalKeyRemap.Action.COPY, included.get(0).action);
            Assert.assertEquals(TerminalKeyRemap.Action.PASTE, included.get(1).action);

            Files.write(primary.toPath(), (
                "include = " + extra.getAbsolutePath() + "\n"
                    + "key-remap=disabled\n").getBytes(StandardCharsets.UTF_8));
            mProperties.loadTermuxPropertiesFromDisk();
            Assert.assertTrue(mProperties.getKeyRemaps().isEmpty());

            Files.write(primary.toPath(), (
                "include = " + extra.getAbsolutePath() + "\n"
                    + "key-remap=ctrl+x=alt+y\n"
                    + "key-remap=ctrl+z=alt+w\n").getBytes(StandardCharsets.UTF_8));
            mProperties.loadTermuxPropertiesFromDisk();
            List<TerminalKeyRemap.Mapping> later = mProperties.getKeyRemaps();
            Assert.assertEquals(2, later.size());
            Assert.assertEquals(TerminalKeyEvent.Key.X, later.get(0).sourceKey);
            Assert.assertEquals(TerminalKeyEvent.Key.Z, later.get(1).sourceKey);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            extra.delete();
        }
    }

    @Test
    public void mixedDisabledOrEmptyWithMappingsProducesNoRemaps() throws Exception {
        File file = mProperties.getPropertiesFile();
        Files.write(file.toPath(), (
            "key-remap=disabled\n"
                + "key-remap=ctrl+backspace=alt+backspace\n").getBytes(StandardCharsets.UTF_8));
        mProperties.loadTermuxPropertiesFromDisk();
        Assert.assertTrue(mProperties.getKeyRemaps().isEmpty());

        Files.write(file.toPath(), (
            "key-remap=\n"
                + "key-remap=ctrl+backspace=alt+backspace\n").getBytes(StandardCharsets.UTF_8));
        mProperties.loadTermuxPropertiesFromDisk();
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
