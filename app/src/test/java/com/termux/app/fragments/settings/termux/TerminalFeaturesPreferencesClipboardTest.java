package com.termux.app.fragments.settings.termux;

import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import com.termux.R;
import com.termux.app.TerminalTestProperties;
import com.termux.app.activities.SettingsActivity;
import com.termux.app.fragments.settings.TermuxPreferencesFragment;
import com.termux.app.terminal.TerminalClipboard;
import com.termux.shared.shell.command.ExecutionCommand;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.shell.TermuxShellManager;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.terminal.TerminalSession;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

@RunWith(RobolectricTestRunner.class)
public class TerminalFeaturesPreferencesClipboardTest {

    private static final String KEY_READS = TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_READS;
    private static final String KEY_WRITES = TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES;

    private TermuxAppSharedProperties mProperties;

    @Before
    public void setUp() throws Exception {
        mProperties = TerminalTestProperties.install(RuntimeEnvironment.getApplication());
        resetDataStore();
    }

    @After
    public void tearDown() throws Exception {
        TerminalTestProperties.restore();
    }

    private static void resetDataStore() throws Exception {
        java.lang.reflect.Field instance =
            TerminalFeaturesPreferencesDataStore.class.getDeclaredField("mInstance");
        instance.setAccessible(true);
        instance.set(null, null);
    }

    private static String propertiesFileContent(TermuxAppSharedProperties properties) throws Exception {
        return new String(Files.readAllBytes(properties.getPropertiesFile().toPath()), StandardCharsets.UTF_8);
    }

    private static boolean policyBoolean(TerminalSession session, String fieldName) throws Exception {
        Field policyField = TerminalSession.class.getDeclaredField("mProtocolPolicy");
        policyField.setAccessible(true);
        Object policy = policyField.get(session);
        Field field = policy.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        return field.getBoolean(policy);
    }

    private static TermuxSession wrapSession(TerminalSession session) throws Exception {
        ExecutionCommand command = new ExecutionCommand(1, "/system/bin/sh", new String[0], null, "/",
            "terminal-session", false);
        Constructor<TermuxSession> constructor = TermuxSession.class.getDeclaredConstructor(
            TerminalSession.class, ExecutionCommand.class, TermuxSession.TermuxSessionClient.class,
            boolean.class);
        constructor.setAccessible(true);
        return constructor.newInstance(session, command, null, false);
    }

    @Test
    public void clipboardSwitchesDefaultOffAndPersistThroughDataStore() throws Exception {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        Assert.assertFalse(mProperties.areTerminalClipboardReadsEnabled());
        Assert.assertFalse(mProperties.areTerminalClipboardWritesEnabled());

        TerminalFeaturesPreferencesFragment fragment = new TerminalFeaturesPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, fragment).commitNow();
        Preference writes = fragment.findPreference(KEY_WRITES);
        Preference reads = fragment.findPreference(KEY_READS);
        Assert.assertNotNull(writes);
        Assert.assertNotNull(reads);
        Assert.assertFalse(((SwitchPreferenceCompat) writes).isChecked());
        Assert.assertFalse(((SwitchPreferenceCompat) reads).isChecked());

        TerminalFeaturesPreferencesDataStore store =
            TerminalFeaturesPreferencesDataStore.getInstance(activity);
        Assert.assertFalse(store.getBoolean(KEY_READS, true));
        Assert.assertFalse(store.getBoolean(KEY_WRITES, true));

        store.putBoolean(KEY_READS, true);
        store.putBoolean(KEY_WRITES, true);
        Assert.assertTrue(mProperties.areTerminalClipboardReadsEnabled());
        Assert.assertTrue(mProperties.areTerminalClipboardWritesEnabled());
        Assert.assertTrue(store.getBoolean(KEY_READS, false));
        Assert.assertTrue(store.getBoolean(KEY_WRITES, false));
        String content = propertiesFileContent(mProperties);
        Assert.assertTrue(content.contains(KEY_READS + "=true"));
        Assert.assertTrue(content.contains(KEY_WRITES + "=true"));

        store.putBoolean(KEY_READS, false);
        store.putBoolean(KEY_WRITES, false);
        Assert.assertFalse(mProperties.areTerminalClipboardReadsEnabled());
        Assert.assertFalse(mProperties.areTerminalClipboardWritesEnabled());
    }

    @Test
    public void clipboardPreferencesSeededBeforeRecreationSurviveDataStoreRecreation() throws Exception {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        TerminalTestProperties.setProperty(mProperties, KEY_READS, "true");
        TerminalTestProperties.setProperty(mProperties, KEY_WRITES, "true");

        resetDataStore();
        TerminalFeaturesPreferencesFragment fragment = new TerminalFeaturesPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, fragment).commitNow();
        Preference reads = fragment.findPreference(KEY_READS);
        Preference writes = fragment.findPreference(KEY_WRITES);
        Assert.assertNotNull(reads);
        Assert.assertNotNull(writes);
        Assert.assertTrue(((SwitchPreferenceCompat) reads).isChecked());
        Assert.assertTrue(((SwitchPreferenceCompat) writes).isChecked());

        TerminalFeaturesPreferencesDataStore store =
            TerminalFeaturesPreferencesDataStore.getInstance(activity);
        Assert.assertTrue(store.getBoolean(KEY_READS, false));
        Assert.assertTrue(store.getBoolean(KEY_WRITES, false));

        resetDataStore();
        TerminalFeaturesPreferencesFragment recreated = new TerminalFeaturesPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, recreated).commitNow();
        Preference recreatedReads = recreated.findPreference(KEY_READS);
        Preference recreatedWrites = recreated.findPreference(KEY_WRITES);
        Assert.assertNotNull(recreatedReads);
        Assert.assertNotNull(recreatedWrites);
        Assert.assertTrue(((SwitchPreferenceCompat) recreatedReads).isChecked());
        Assert.assertTrue(((SwitchPreferenceCompat) recreatedWrites).isChecked());
        Assert.assertTrue(mProperties.areTerminalClipboardReadsEnabled());
        Assert.assertTrue(mProperties.areTerminalClipboardWritesEnabled());
    }

    @Test
    public void clipboardDataStoreToggleRefreshesLiveSessionPolicy() throws Exception {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[0], new String[0], 10, null);
        TerminalClipboard.applyPolicy(activity, session);
        Assert.assertFalse(policyBoolean(session, "clipboardReadsEnabled"));
        Assert.assertFalse(policyBoolean(session, "clipboardWritesEnabled"));

        Field shellManagerField = TermuxShellManager.class.getDeclaredField("shellManager");
        shellManagerField.setAccessible(true);
        Object previous = shellManagerField.get(null);
        TermuxShellManager shellManager = new TermuxShellManager(activity);
        shellManager.mTermuxSessions.add(wrapSession(session));
        shellManagerField.set(null, shellManager);
        try {
            TerminalFeaturesPreferencesDataStore store =
                TerminalFeaturesPreferencesDataStore.getInstance(activity);
            store.putBoolean(KEY_WRITES, true);
            Assert.assertTrue(policyBoolean(session, "clipboardWritesEnabled"));
            Assert.assertFalse(policyBoolean(session, "clipboardReadsEnabled"));
            store.putBoolean(KEY_READS, true);
            Assert.assertTrue(policyBoolean(session, "clipboardReadsEnabled"));
            store.putBoolean(KEY_WRITES, false);
            Assert.assertFalse(policyBoolean(session, "clipboardWritesEnabled"));
            Assert.assertTrue(policyBoolean(session, "clipboardReadsEnabled"));
        } finally {
            shellManagerField.set(null, previous);
        }
    }

    @Test
    public void newPageReachableFromTermuxSettingsAndOldPageOmitsMovedKeys() {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();

        TermuxPreferencesFragment menu = new TermuxPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, menu).commitNow();
        Preference entry = menu.findPreference("termux_terminal_features");
        Assert.assertNotNull(entry);
        Assert.assertNotNull(menu.getPreferenceScreen());
        Assert.assertEquals("termux_terminal_features",
            menu.getPreferenceScreen().getPreference(0).getKey());
        Assert.assertEquals(TerminalFeaturesPreferencesFragment.class.getName(), entry.getFragment());

        TerminalFeaturesPreferencesFragment features = new TerminalFeaturesPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, features).commitNow();
        Assert.assertNotNull(features.findPreference(TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS));
        Assert.assertNotNull(features.findPreference(KEY_WRITES));
        Assert.assertNotNull(features.findPreference(KEY_READS));
        Assert.assertNull(features.findPreference("terminal_notifications"));
        Assert.assertNull(features.findPreference("terminal_clipboard_writes"));
        Assert.assertNull(features.findPreference("terminal_clipboard_reads"));

        TerminalIOPreferencesFragment terminalIO = new TerminalIOPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, terminalIO).commitNow();
        Assert.assertNotNull(terminalIO.findPreference("soft_keyboard_enabled"));
        Assert.assertNull(terminalIO.findPreference(TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS));
        Assert.assertNull(terminalIO.findPreference(KEY_WRITES));
        Assert.assertNull(terminalIO.findPreference(KEY_READS));
    }

}
