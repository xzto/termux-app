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
    private static final String KEY_ALWAYS = TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS;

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
        Assert.assertFalse(mProperties.areTerminalClipboardWritesAlwaysAllowed());

        TerminalFeaturesPreferencesFragment fragment = new TerminalFeaturesPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, fragment).commitNow();
        Preference writes = fragment.findPreference(KEY_WRITES);
        Preference reads = fragment.findPreference(KEY_READS);
        Preference always = fragment.findPreference(KEY_ALWAYS);
        Assert.assertNotNull(writes);
        Assert.assertNotNull(reads);
        Assert.assertNotNull(always);
        Assert.assertFalse(((SwitchPreferenceCompat) writes).isChecked());
        Assert.assertFalse(((SwitchPreferenceCompat) reads).isChecked());
        Assert.assertFalse(((SwitchPreferenceCompat) always).isChecked());
        Assert.assertFalse(always.isEnabled());

        TerminalFeaturesPreferencesDataStore store =
            TerminalFeaturesPreferencesDataStore.getInstance(activity);
        Assert.assertFalse(store.getBoolean(KEY_READS, true));
        Assert.assertFalse(store.getBoolean(KEY_WRITES, true));
        Assert.assertFalse(store.getBoolean(KEY_ALWAYS, true));

        store.putBoolean(KEY_READS, true);
        store.putBoolean(KEY_WRITES, true);
        store.putBoolean(KEY_ALWAYS, true);
        Assert.assertTrue(mProperties.areTerminalClipboardReadsEnabled());
        Assert.assertTrue(mProperties.areTerminalClipboardWritesEnabled());
        Assert.assertTrue(mProperties.areTerminalClipboardWritesAlwaysAllowed());
        Assert.assertTrue(store.getBoolean(KEY_READS, false));
        Assert.assertTrue(store.getBoolean(KEY_WRITES, false));
        Assert.assertTrue(store.getBoolean(KEY_ALWAYS, false));
        String content = propertiesFileContent(mProperties);
        Assert.assertTrue(content.contains(KEY_READS + "=true"));
        Assert.assertTrue(content.contains(KEY_WRITES + "=true"));
        Assert.assertTrue(content.contains(KEY_ALWAYS + "=true"));

        store.putBoolean(KEY_READS, false);
        store.putBoolean(KEY_WRITES, false);
        store.putBoolean(KEY_ALWAYS, false);
        Assert.assertFalse(mProperties.areTerminalClipboardReadsEnabled());
        Assert.assertFalse(mProperties.areTerminalClipboardWritesEnabled());
        Assert.assertFalse(mProperties.areTerminalClipboardWritesAlwaysAllowed());
    }

    @Test
    public void clipboardAlwaysAllowSwitchIsDisabledWhileWritesAreOff() throws Exception {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        TerminalFeaturesPreferencesFragment fragment = new TerminalFeaturesPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, fragment).commitNow();
        SwitchPreferenceCompat writes = (SwitchPreferenceCompat) fragment.findPreference(KEY_WRITES);
        SwitchPreferenceCompat always = (SwitchPreferenceCompat) fragment.findPreference(KEY_ALWAYS);
        Assert.assertNotNull(writes);
        Assert.assertNotNull(always);
        Assert.assertFalse(always.isEnabled());

        writes.setChecked(true);
        Assert.assertTrue(writes.isChecked());
        Assert.assertTrue(mProperties.areTerminalClipboardWritesEnabled());
        Assert.assertTrue(always.isEnabled());

        always.setChecked(true);
        Assert.assertTrue(always.isChecked());
        Assert.assertTrue(mProperties.areTerminalClipboardWritesAlwaysAllowed());
        Assert.assertTrue(propertiesFileContent(mProperties).contains(KEY_ALWAYS + "=true"));

        writes.setChecked(false);
        Assert.assertFalse(writes.isChecked());
        Assert.assertFalse(mProperties.areTerminalClipboardWritesEnabled());
        Assert.assertFalse(always.isEnabled());
    }

    @Test
    public void clipboardPreferencesSeededBeforeRecreationSurviveDataStoreRecreation() throws Exception {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        TerminalTestProperties.setProperty(mProperties, KEY_READS, "true");
        TerminalTestProperties.setProperty(mProperties, KEY_WRITES, "true");
        TerminalTestProperties.setProperty(mProperties, KEY_ALWAYS, "true");

        resetDataStore();
        TerminalFeaturesPreferencesFragment fragment = new TerminalFeaturesPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, fragment).commitNow();
        Preference reads = fragment.findPreference(KEY_READS);
        Preference writes = fragment.findPreference(KEY_WRITES);
        Preference always = fragment.findPreference(KEY_ALWAYS);
        Assert.assertNotNull(reads);
        Assert.assertNotNull(writes);
        Assert.assertNotNull(always);
        Assert.assertTrue(((SwitchPreferenceCompat) reads).isChecked());
        Assert.assertTrue(((SwitchPreferenceCompat) writes).isChecked());
        Assert.assertTrue(((SwitchPreferenceCompat) always).isChecked());
        Assert.assertTrue(always.isEnabled());

        TerminalFeaturesPreferencesDataStore store =
            TerminalFeaturesPreferencesDataStore.getInstance(activity);
        Assert.assertTrue(store.getBoolean(KEY_READS, false));
        Assert.assertTrue(store.getBoolean(KEY_WRITES, false));
        Assert.assertTrue(store.getBoolean(KEY_ALWAYS, false));

        resetDataStore();
        TerminalFeaturesPreferencesFragment recreated = new TerminalFeaturesPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, recreated).commitNow();
        Preference recreatedReads = recreated.findPreference(KEY_READS);
        Preference recreatedWrites = recreated.findPreference(KEY_WRITES);
        Preference recreatedAlways = recreated.findPreference(KEY_ALWAYS);
        Assert.assertNotNull(recreatedReads);
        Assert.assertNotNull(recreatedWrites);
        Assert.assertNotNull(recreatedAlways);
        Assert.assertTrue(((SwitchPreferenceCompat) recreatedReads).isChecked());
        Assert.assertTrue(((SwitchPreferenceCompat) recreatedWrites).isChecked());
        Assert.assertTrue(((SwitchPreferenceCompat) recreatedAlways).isChecked());
        Assert.assertTrue(recreatedAlways.isEnabled());
        Assert.assertTrue(mProperties.areTerminalClipboardReadsEnabled());
        Assert.assertTrue(mProperties.areTerminalClipboardWritesEnabled());
        Assert.assertTrue(mProperties.areTerminalClipboardWritesAlwaysAllowed());
    }

    @Test
    public void clipboardDataStoreToggleRefreshesLiveSessionPolicy() throws Exception {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[0], new String[0], 10, null);
        TerminalClipboard.applyPolicy(activity, session);
        Assert.assertFalse(policyBoolean(session, "clipboardReadsEnabled"));
        Assert.assertFalse(policyBoolean(session, "clipboardWritesEnabled"));
        Assert.assertFalse(policyBoolean(session, "clipboardWritesAlwaysAllowed"));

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
            store.putBoolean(KEY_ALWAYS, true);
            Assert.assertTrue(policyBoolean(session, "clipboardWritesAlwaysAllowed"));
            store.putBoolean(KEY_READS, true);
            Assert.assertTrue(policyBoolean(session, "clipboardReadsEnabled"));
            store.putBoolean(KEY_WRITES, false);
            Assert.assertFalse(policyBoolean(session, "clipboardWritesEnabled"));
            Assert.assertFalse(policyBoolean(session, "clipboardWritesAlwaysAllowed"));
            Assert.assertTrue(policyBoolean(session, "clipboardReadsEnabled"));
            store.putBoolean(KEY_WRITES, true);
            Assert.assertTrue(policyBoolean(session, "clipboardWritesEnabled"));
            Assert.assertTrue(policyBoolean(session, "clipboardWritesAlwaysAllowed"));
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
        Assert.assertNotNull(features.findPreference(KEY_ALWAYS));
        Assert.assertNull(features.findPreference("terminal_notifications"));
        Assert.assertNull(features.findPreference("terminal_clipboard_writes"));
        Assert.assertNull(features.findPreference("terminal_clipboard_reads"));
        Assert.assertNull(features.findPreference("terminal_clipboard_writes_always"));

        TerminalIOPreferencesFragment terminalIO = new TerminalIOPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, terminalIO).commitNow();
        Assert.assertNotNull(terminalIO.findPreference("soft_keyboard_enabled"));
        Assert.assertNull(terminalIO.findPreference(TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS));
        Assert.assertNull(terminalIO.findPreference(KEY_WRITES));
        Assert.assertNull(terminalIO.findPreference(KEY_READS));
        Assert.assertNull(terminalIO.findPreference(KEY_ALWAYS));
    }

}
