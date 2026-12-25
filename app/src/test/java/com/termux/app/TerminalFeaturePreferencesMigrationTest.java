package com.termux.app;

import android.content.Context;
import android.content.SharedPreferences;

import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.settings.preferences.TermuxPreferenceConstants;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;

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

@RunWith(RobolectricTestRunner.class)
public class TerminalFeaturePreferencesMigrationTest {

    private Context mContext;
    private SharedPreferences mLegacy;
    private TermuxAppSharedProperties mProperties;

    @Before
    public void setUp() throws Exception {
        mContext = RuntimeEnvironment.getApplication();
        mLegacy = mContext.getSharedPreferences(
            TermuxConstants.TERMUX_DEFAULT_PREFERENCES_FILE_BASENAME_WITHOUT_EXTENSION,
            Context.MODE_PRIVATE);
        clearLegacy();
        mProperties = TerminalTestProperties.install(mContext);
    }

    @After
    public void tearDown() throws Exception {
        clearLegacy();
        TerminalTestProperties.restore();
    }

    private void clearLegacy() {
        mLegacy.edit()
            .remove(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS)
            .remove(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_READS)
            .remove(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_WRITES)
            .remove(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS)
            .commit();
    }

    private String fileContent() throws Exception {
        return read(mProperties.getPropertiesFile());
    }

    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void migratesLegacyEnabledPreferencesToPropertiesAndClearsLegacy() throws Exception {
        mLegacy.edit()
            .putBoolean(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS, true)
            .putBoolean(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_READS, true)
            .putBoolean(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_WRITES, true)
            .putBoolean(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS, true)
            .commit();

        TermuxApplication.migrateLegacyTerminalFeaturePreferences(mContext, mProperties);

        Assert.assertTrue(mProperties.areTerminalNotificationsEnabled());
        Assert.assertTrue(mProperties.areTerminalClipboardReadsEnabled());
        Assert.assertTrue(mProperties.areTerminalClipboardWritesEnabled());
        Assert.assertTrue(mProperties.areTerminalClipboardWritesAlwaysAllowed());
        String content = fileContent();
        Assert.assertTrue(content.contains("terminal-notifications=true"));
        Assert.assertTrue(content.contains("terminal-clipboard-reads=true"));
        Assert.assertTrue(content.contains("terminal-clipboard-writes=true"));
        Assert.assertTrue(content.contains("terminal-clipboard-writes-always=true"));
        Assert.assertFalse(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS));
        Assert.assertFalse(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_READS));
        Assert.assertFalse(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_WRITES));
        Assert.assertFalse(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS));
    }

    @Test
    public void existingPropertiesWinAndFalseLegacyValuesAreCleared() throws Exception {
        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS, "false");
        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS, "false");
        mLegacy.edit()
            .putBoolean(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS, true)
            .putBoolean(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_READS, false)
            .putBoolean(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS, true)
            .commit();

        TermuxApplication.migrateLegacyTerminalFeaturePreferences(mContext, mProperties);

        Assert.assertFalse(mProperties.areTerminalNotificationsEnabled());
        Assert.assertTrue(fileContent().contains("terminal-notifications=false"));
        Assert.assertFalse(mProperties.areTerminalClipboardReadsEnabled());
        Assert.assertFalse(mProperties.areTerminalClipboardWritesAlwaysAllowed());
        Assert.assertTrue(fileContent().contains("terminal-clipboard-writes-always=false"));
        Assert.assertFalse(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS));
        Assert.assertFalse(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_READS));
        Assert.assertFalse(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS));
    }

    @Test
    public void corruptLegacyPreferenceTypeIsRemovedWithoutCrashing() throws Exception {
        mLegacy.edit()
            .putString(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS, "corrupt")
            .putBoolean(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_READS, true)
            .putString(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS, "corrupt")
            .commit();

        TermuxApplication.migrateLegacyTerminalFeaturePreferences(mContext, mProperties);

        Assert.assertFalse(mProperties.areTerminalNotificationsEnabled());
        Assert.assertTrue(mProperties.areTerminalClipboardReadsEnabled());
        Assert.assertFalse(mProperties.areTerminalClipboardWritesAlwaysAllowed());
        Assert.assertFalse(fileContent().contains("terminal-notifications=true"));
        Assert.assertFalse(fileContent().contains("terminal-clipboard-writes-always=true"));
        Assert.assertFalse(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS));
        Assert.assertFalse(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_READS));
        Assert.assertFalse(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS));
    }

    @Test
    public void writeFailureLeavesLegacyKeyForRetry() throws Exception {
        File propertiesFile = mProperties.getPropertiesFile();
        File blockedTemp = new File(propertiesFile.getParentFile(), propertiesFile.getName() + ".tmp");
        Assert.assertTrue(blockedTemp.mkdirs());
        try {
            mLegacy.edit()
                .putBoolean(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS, true)
                .commit();

            TermuxApplication.migrateLegacyTerminalFeaturePreferences(mContext, mProperties);

            Assert.assertTrue(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS));
            Assert.assertFalse(mProperties.areTerminalNotificationsEnabled());
        } finally {
            Assert.assertTrue(blockedTemp.delete());
        }

        TermuxApplication.migrateLegacyTerminalFeaturePreferences(mContext, mProperties);

        Assert.assertTrue(mProperties.areTerminalNotificationsEnabled());
        Assert.assertTrue(fileContent().contains("terminal-notifications=true"));
        Assert.assertFalse(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS));
    }

    @Test
    public void missingPropertiesFileFallsBackToPrimaryFile() throws Exception {
        File dir = Files.createTempDirectory("termux-migration-test").toFile();
        File primary = new File(dir, "nested/.termux/termux.properties");
        TerminalTestProperties.setPropertiesFile(mProperties, primary);
        mLegacy.edit()
            .putBoolean(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS, true)
            .commit();

        TermuxApplication.migrateLegacyTerminalFeaturePreferences(mContext, mProperties, primary);

        Assert.assertTrue(primary.isFile());
        Assert.assertTrue(read(primary).contains("terminal-notifications=true"));
        Assert.assertTrue(mProperties.areTerminalNotificationsEnabled());
        Assert.assertFalse(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS));
    }

    @Test
    public void symlinkPrimaryFileIsNotReplacedAndLegacyKeyIsRetained() throws Exception {
        File dir = Files.createTempDirectory("termux-migration-test").toFile();
        File target = new File(dir, "target.properties");
        Files.write(target.toPath(), "terminal-notifications=false\n".getBytes(StandardCharsets.UTF_8));
        File primary = new File(dir, "termux.properties");
        Files.createSymbolicLink(primary.toPath(), target.toPath());
        TerminalTestProperties.setPropertiesFile(mProperties, new File(dir, "missing.properties"));
        mLegacy.edit()
            .putBoolean(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS, true)
            .commit();

        TermuxApplication.migrateLegacyTerminalFeaturePreferences(mContext, mProperties, primary);

        Assert.assertTrue(Files.isSymbolicLink(primary.toPath()));
        Assert.assertEquals("terminal-notifications=false\n", read(target));
        Assert.assertTrue(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS));
    }

    @Test
    public void directoryPrimaryFileIsNotReplacedAndLegacyKeyIsRetained() throws Exception {
        File dir = Files.createTempDirectory("termux-migration-test").toFile();
        File primary = new File(dir, "termux.properties");
        Assert.assertTrue(primary.mkdirs());
        TerminalTestProperties.setPropertiesFile(mProperties, new File(dir, "missing.properties"));
        mLegacy.edit()
            .putBoolean(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS, true)
            .commit();

        TermuxApplication.migrateLegacyTerminalFeaturePreferences(mContext, mProperties, primary);

        Assert.assertTrue(primary.isDirectory());
        Assert.assertEquals(0, primary.listFiles().length);
        Assert.assertTrue(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS));
    }

    @Test
    public void unreadablePrimaryFileIsNotReplacedAndLegacyKeyIsRetained() throws Exception {
        File dir = Files.createTempDirectory("termux-migration-test").toFile();
        File primary = new File(dir, "termux.properties");
        Files.write(primary.toPath(), "terminal-notifications=false\n".getBytes(StandardCharsets.UTF_8));
        Assert.assertTrue(primary.setReadable(false));
        try {
            TerminalTestProperties.setPropertiesFile(mProperties, new File(dir, "missing.properties"));
            mLegacy.edit()
                .putBoolean(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS, true)
                .commit();

            TermuxApplication.migrateLegacyTerminalFeaturePreferences(mContext, mProperties, primary);

            Assert.assertTrue(primary.isFile());
            Assert.assertTrue(mLegacy.contains(TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS));
        } finally {
            Assert.assertTrue(primary.setReadable(true));
        }
        Assert.assertEquals("terminal-notifications=false\n", read(primary));
    }

}
