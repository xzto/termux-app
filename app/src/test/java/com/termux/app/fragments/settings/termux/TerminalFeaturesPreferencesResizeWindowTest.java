package com.termux.app.fragments.settings.termux;

import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import com.termux.R;
import com.termux.app.TerminalTestProperties;
import com.termux.app.activities.SettingsActivity;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

@RunWith(RobolectricTestRunner.class)
public class TerminalFeaturesPreferencesResizeWindowTest {

    private static final String KEY = TermuxPropertyConstants.KEY_TERMINAL_RESIZE_WINDOW;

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

    private static TerminalFeaturesPreferencesFragment attach(SettingsActivity activity) {
        TerminalFeaturesPreferencesFragment fragment = new TerminalFeaturesPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, fragment).commitNow();
        return fragment;
    }

    @Test
    public void resizeWindowSwitchDefaultsOffAndPersistsThroughDataStore() throws Exception {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        Assert.assertFalse(mProperties.isTerminalResizeWindowEnabled());

        TerminalFeaturesPreferencesFragment fragment = attach(activity);
        Preference preference = fragment.findPreference(KEY);
        Assert.assertNotNull(preference);
        Assert.assertFalse(((SwitchPreferenceCompat) preference).isChecked());

        TerminalFeaturesPreferencesDataStore store =
            TerminalFeaturesPreferencesDataStore.getInstance(activity);
        Assert.assertFalse(store.getBoolean(KEY, true));

        store.putBoolean(KEY, true);
        Assert.assertTrue(mProperties.isTerminalResizeWindowEnabled());
        Assert.assertTrue(store.getBoolean(KEY, false));
        Assert.assertTrue(propertiesFileContent(mProperties).contains(KEY + "=true"));

        store.putBoolean(KEY, false);
        Assert.assertFalse(mProperties.isTerminalResizeWindowEnabled());
    }

    @Test
    public void seededResizeWindowPreferenceSurvivesDataStoreRecreation() throws Exception {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        TerminalTestProperties.setProperty(mProperties, KEY, "true");

        resetDataStore();
        TerminalFeaturesPreferencesFragment fragment = attach(activity);
        Preference preference = fragment.findPreference(KEY);
        Assert.assertNotNull(preference);
        Assert.assertTrue(((SwitchPreferenceCompat) preference).isChecked());
        Assert.assertTrue(TerminalFeaturesPreferencesDataStore.getInstance(activity)
            .getBoolean(KEY, false));

        resetDataStore();
        TerminalFeaturesPreferencesFragment recreated = attach(activity);
        Preference recreatedPreference = recreated.findPreference(KEY);
        Assert.assertNotNull(recreatedPreference);
        Assert.assertTrue(((SwitchPreferenceCompat) recreatedPreference).isChecked());
        Assert.assertTrue(mProperties.isTerminalResizeWindowEnabled());
    }

}
