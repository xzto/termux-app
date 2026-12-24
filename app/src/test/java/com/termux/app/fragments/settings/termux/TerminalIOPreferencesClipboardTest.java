package com.termux.app.fragments.settings.termux;

import androidx.preference.Preference;

import com.termux.R;
import com.termux.app.activities.SettingsActivity;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class TerminalIOPreferencesClipboardTest {

    @Before
    public void resetDataStore() throws Exception {
        java.lang.reflect.Field instance =
            TerminalIOPreferencesDataStore.class.getDeclaredField("mInstance");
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

        TerminalIOPreferencesFragment fragment = new TerminalIOPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, fragment).commitNow();
        Preference writes = fragment.findPreference("terminal_clipboard_writes");
        Preference reads = fragment.findPreference("terminal_clipboard_reads");
        Assert.assertNotNull(writes);
        Assert.assertNotNull(reads);

        TerminalIOPreferencesDataStore store = TerminalIOPreferencesDataStore.getInstance(activity);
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

}
