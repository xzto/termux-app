package com.termux.app.fragments.settings.termux;

import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import com.termux.R;
import com.termux.app.activities.SettingsActivity;
import com.termux.app.fragments.settings.TermuxPreferencesFragment;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class TerminalFeaturesPreferencesClipboardTest {

    @Before
    public void resetDataStore() throws Exception {
        java.lang.reflect.Field instance =
            TerminalFeaturesPreferencesDataStore.class.getDeclaredField("mInstance");
        instance.setAccessible(true);
        instance.set(null, null);
    }

    @Test
    public void clipboardSwitchesDefaultOffAndPersistThroughDataStore() {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(activity);
        Assert.assertNotNull(preferences);
        Assert.assertFalse(preferences.areTerminalClipboardReadsEnabled());
        Assert.assertFalse(preferences.areTerminalClipboardWritesEnabled());

        TerminalFeaturesPreferencesFragment fragment = new TerminalFeaturesPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, fragment).commitNow();
        Preference writes = fragment.findPreference("terminal_clipboard_writes");
        Preference reads = fragment.findPreference("terminal_clipboard_reads");
        Assert.assertNotNull(writes);
        Assert.assertNotNull(reads);
        Assert.assertFalse(((SwitchPreferenceCompat) writes).isChecked());
        Assert.assertFalse(((SwitchPreferenceCompat) reads).isChecked());

        TerminalFeaturesPreferencesDataStore store =
            TerminalFeaturesPreferencesDataStore.getInstance(activity);
        Assert.assertFalse(store.getBoolean("terminal_clipboard_reads", true));
        Assert.assertFalse(store.getBoolean("terminal_clipboard_writes", true));

        store.putBoolean("terminal_clipboard_reads", true);
        store.putBoolean("terminal_clipboard_writes", true);
        Assert.assertTrue(TermuxAppSharedPreferences.build(activity).areTerminalClipboardReadsEnabled());
        Assert.assertTrue(TermuxAppSharedPreferences.build(activity).areTerminalClipboardWritesEnabled());
        Assert.assertTrue(store.getBoolean("terminal_clipboard_reads", false));
        Assert.assertTrue(store.getBoolean("terminal_clipboard_writes", false));

        store.putBoolean("terminal_clipboard_reads", false);
        store.putBoolean("terminal_clipboard_writes", false);
        Assert.assertFalse(TermuxAppSharedPreferences.build(activity).areTerminalClipboardReadsEnabled());
        Assert.assertFalse(TermuxAppSharedPreferences.build(activity).areTerminalClipboardWritesEnabled());
    }

    @Test
    public void clipboardPreferencesSeededBeforeRecreationSurviveDataStoreRecreation() throws Exception {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(activity);
        Assert.assertNotNull(preferences);
        preferences.setTerminalClipboardReadsEnabled(true);
        preferences.setTerminalClipboardWritesEnabled(true);

        resetDataStore();
        TerminalFeaturesPreferencesFragment fragment = new TerminalFeaturesPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, fragment).commitNow();
        Preference reads = fragment.findPreference("terminal_clipboard_reads");
        Preference writes = fragment.findPreference("terminal_clipboard_writes");
        Assert.assertNotNull(reads);
        Assert.assertNotNull(writes);
        Assert.assertTrue(((SwitchPreferenceCompat) reads).isChecked());
        Assert.assertTrue(((SwitchPreferenceCompat) writes).isChecked());

        TerminalFeaturesPreferencesDataStore store =
            TerminalFeaturesPreferencesDataStore.getInstance(activity);
        Assert.assertTrue(store.getBoolean("terminal_clipboard_reads", false));
        Assert.assertTrue(store.getBoolean("terminal_clipboard_writes", false));

        resetDataStore();
        TerminalFeaturesPreferencesFragment recreated = new TerminalFeaturesPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, recreated).commitNow();
        Preference recreatedReads = recreated.findPreference("terminal_clipboard_reads");
        Preference recreatedWrites = recreated.findPreference("terminal_clipboard_writes");
        Assert.assertNotNull(recreatedReads);
        Assert.assertNotNull(recreatedWrites);
        Assert.assertTrue(((SwitchPreferenceCompat) recreatedReads).isChecked());
        Assert.assertTrue(((SwitchPreferenceCompat) recreatedWrites).isChecked());
        Assert.assertTrue(TermuxAppSharedPreferences.build(activity).areTerminalClipboardReadsEnabled());
        Assert.assertTrue(TermuxAppSharedPreferences.build(activity).areTerminalClipboardWritesEnabled());
        preferences.setTerminalClipboardReadsEnabled(false);
        preferences.setTerminalClipboardWritesEnabled(false);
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
        Assert.assertNotNull(features.findPreference("terminal_notifications"));
        Assert.assertNotNull(features.findPreference("terminal_clipboard_writes"));
        Assert.assertNotNull(features.findPreference("terminal_clipboard_reads"));

        TerminalIOPreferencesFragment terminalIO = new TerminalIOPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, terminalIO).commitNow();
        Assert.assertNotNull(terminalIO.findPreference("soft_keyboard_enabled"));
        Assert.assertNull(terminalIO.findPreference("terminal_notifications"));
        Assert.assertNull(terminalIO.findPreference("terminal_clipboard_writes"));
        Assert.assertNull(terminalIO.findPreference("terminal_clipboard_reads"));
    }

}
