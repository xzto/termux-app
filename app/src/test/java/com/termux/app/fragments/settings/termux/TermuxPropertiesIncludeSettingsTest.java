package com.termux.app.fragments.settings.termux;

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

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;

@RunWith(RobolectricTestRunner.class)
public class TermuxPropertiesIncludeSettingsTest {

    private static final String KEY = TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS;

    private File mDir;
    private File mPrimary;
    private File mExtra;
    private TermuxAppSharedProperties mProperties;

    @Before
    public void setUp() throws Exception {
        mDir = Files.createTempDirectory("termux-properties-include-settings").toFile();
        mExtra = write("extra.properties", KEY + "=true\nextra-keys=custom\n");
        mPrimary = write("termux.properties", "# primary\ninclude = extra.properties\n");
        mProperties = TerminalTestProperties.install(RuntimeEnvironment.getApplication(), mPrimary);
    }

    @After
    public void tearDown() throws Exception {
        TerminalTestProperties.restore();
        deleteRecursively(mDir);
    }

    private File write(String name, String content) throws Exception {
        File file = new File(mDir, name);
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static void deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteRecursively(child);
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    @Test
    public void includeValuesReloadFromDiskAndExposeTypedProperties() throws Exception {
        Assert.assertTrue(mProperties.areTerminalNotificationsEnabled());
        Assert.assertEquals("true", mProperties.getPropertyValue(KEY, null, false));
        Assert.assertEquals("custom",
            mProperties.getPropertyValue(TermuxPropertyConstants.KEY_EXTRA_KEYS, null, true));

        write("extra.properties", KEY + "=false\n");
        mProperties.loadTermuxPropertiesFromDisk();

        Assert.assertFalse(mProperties.areTerminalNotificationsEnabled());
        Assert.assertTrue(read(mPrimary).contains("include = extra.properties"));
    }

    @Test
    public void keyRemapDisabledOverridePersistsAgainstIncludedValue() throws Exception {
        write("extra.properties",
            "key-remap=ctrl+backspace=alt+backspace\n");
        mProperties.loadTermuxPropertiesFromDisk();
        Assert.assertEquals(1, mProperties.getKeyRemaps().size());

        TermuxPropertiesDataStore store =
            new TermuxPropertiesDataStore(RuntimeEnvironment.getApplication());

        store.putString(TermuxPropertyConstants.KEY_KEY_REMAP, " DISABLED ");
        Assert.assertTrue(mProperties.getKeyRemaps().isEmpty());
        Assert.assertTrue(read(mPrimary).contains("key-remap=disabled"));
        Assert.assertTrue(read(mExtra).contains("key-remap=ctrl+backspace=alt+backspace"));

        store.putString(TermuxPropertyConstants.KEY_KEY_REMAP, "");
        Assert.assertFalse(read(mPrimary).contains("key-remap="));
        Assert.assertEquals(1, mProperties.getKeyRemaps().size());
    }

    @Test
    public void keyRemapArraySettingsRoundTripAndReplaceStaleLines() throws Exception {
        write("extra.properties",
            "key-remap=ctrl+shift+c=copy\nkey-remap=ctrl+shift+v=paste\n");
        write("termux.properties",
            "key-remap=ctrl+backspace=alt+backspace\n"
                + "key-remap=ctrl+a=alt+b\n"
                + "include = extra.properties\nfoo=keep\n");
        mProperties.loadTermuxPropertiesFromDisk();

        TermuxPropertiesDataStore store =
            new TermuxPropertiesDataStore(RuntimeEnvironment.getApplication());
        Assert.assertEquals("ctrl+shift+c=copy\nctrl+shift+v=paste",
            store.getString(TermuxPropertyConstants.KEY_KEY_REMAP, null));

        store.putString(TermuxPropertyConstants.KEY_KEY_REMAP,
            "ctrl+backspace=alt+backspace\n ctrl+shift+c=copy ");
        Assert.assertEquals("ctrl+backspace=alt+backspace\nctrl+shift+c=copy",
            store.getString(TermuxPropertyConstants.KEY_KEY_REMAP, null));
        Assert.assertEquals(2, mProperties.getKeyRemaps().size());
        Assert.assertTrue(read(mPrimary).endsWith(
            "include = extra.properties\nfoo=keep\n"
                + "key-remap=ctrl+backspace=alt+backspace\n"
                + "key-remap=ctrl+shift+c=copy\n"));
        Assert.assertTrue(read(mExtra).contains(
            "key-remap=ctrl+shift+c=copy\nkey-remap=ctrl+shift+v=paste"));

        store.putString(TermuxPropertyConstants.KEY_KEY_REMAP, "disabled");
        Assert.assertEquals("disabled",
            store.getString(TermuxPropertyConstants.KEY_KEY_REMAP, null));
        Assert.assertTrue(mProperties.getKeyRemaps().isEmpty());
        Assert.assertEquals(1, countOccurrences(read(mPrimary), "key-remap="));
        Assert.assertTrue(read(mPrimary).endsWith("key-remap=disabled\n"));

        store.putString(TermuxPropertyConstants.KEY_KEY_REMAP, "");
        Assert.assertEquals(0, countOccurrences(read(mPrimary), "key-remap="));
        Assert.assertEquals(2, mProperties.getKeyRemaps().size());
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    @Test
    public void settingsWritesPreserveIncludeDirectiveAndOnlyModifyPrimaryFile() throws Exception {
        write("termux.properties", KEY + "=true\n# primary\ninclude = extra.properties\n");
        mProperties.loadTermuxPropertiesFromDisk();
        Assert.assertTrue(mProperties.areTerminalNotificationsEnabled());

        TermuxPropertiesDataStore store =
            new TermuxPropertiesDataStore(RuntimeEnvironment.getApplication());

        store.putBoolean(KEY, false);
        Assert.assertFalse(mProperties.areTerminalNotificationsEnabled());
        Assert.assertEquals("# primary\ninclude = extra.properties\n" + KEY + "=false\n",
            read(mPrimary));
        Assert.assertEquals(KEY + "=true\nextra-keys=custom\n", read(mExtra));

        Assert.assertTrue(store.resetProperties(Collections.singletonList(KEY)));
        Assert.assertTrue(mProperties.areTerminalNotificationsEnabled());
        Assert.assertEquals("# primary\ninclude = extra.properties\n", read(mPrimary));
        Assert.assertEquals(KEY + "=true\nextra-keys=custom\n", read(mExtra));
    }

}
