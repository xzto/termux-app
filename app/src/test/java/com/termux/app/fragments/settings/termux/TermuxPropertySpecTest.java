package com.termux.app.fragments.settings.termux;

import android.content.res.XmlResourceParser;
import android.widget.EditText;

import androidx.preference.PreferenceFragmentCompat;

import com.termux.R;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@RunWith(RobolectricTestRunner.class)
public class TermuxPropertySpecTest {

    private static String validate(String key, String value) {
        return TermuxPropertySpec.validate(key, value, TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE);
    }

    @Test
    public void coversEveryUserEditableTermuxProperty() {
        Assert.assertEquals(52, TermuxPropertySpec.getSpecs().size());
        Assert.assertEquals(TermuxPropertyConstants.TERMUX_APP_PROPERTIES_LIST.size(),
            TermuxPropertySpec.getSpecs().size());
        for (String key : TermuxPropertyConstants.TERMUX_APP_PROPERTIES_LIST) {
            Assert.assertNotNull("Missing spec for " + key, TermuxPropertySpec.get(key));
        }
        Assert.assertNull("Deprecated use-black-ui should not be exposed",
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_USE_BLACK_UI));
    }

    @Test
    public void xmlScreensExposeEveryPropertyKeyOnce() throws Exception {
        int[] screens = {
            R.xml.termux_terminal_features_preferences,
            R.xml.termux_terminal_io_preferences,
            R.xml.termux_terminal_view_preferences,
            R.xml.termux_extra_keys_preferences,
            R.xml.termux_session_shortcuts_preferences,
            R.xml.termux_terminal_behavior_preferences
        };
        List<String> keys = new ArrayList<>();
        for (int screen : screens) {
            for (String attribute : attributeValues(screen, "key")) {
                if (TermuxPropertySpec.get(attribute) != null) keys.add(attribute);
            }
        }

        Assert.assertEquals(keys.size(), new HashSet<>(keys).size());
        Assert.assertEquals(new HashSet<>(TermuxPropertyConstants.TERMUX_APP_PROPERTIES_LIST),
            new HashSet<>(keys));
    }

    @Test
    public void settingsMenuReferencesLoadableFragments() throws Exception {
        int[] screens = {
            R.xml.root_preferences,
            R.xml.termux_preferences,
            R.xml.termux_terminal_features_preferences,
            R.xml.termux_terminal_io_preferences,
            R.xml.termux_terminal_view_preferences,
            R.xml.termux_extra_keys_preferences,
            R.xml.termux_session_shortcuts_preferences,
            R.xml.termux_terminal_behavior_preferences
        };
        Set<String> fragments = new LinkedHashSet<>();
        for (int screen : screens) fragments.addAll(attributeValues(screen, "fragment"));

        Assert.assertTrue(fragments.contains(
            "com.termux.app.fragments.settings.termux.TerminalFeaturesPreferencesFragment"));
        Assert.assertTrue(fragments.contains(
            "com.termux.app.fragments.settings.termux.ExtraKeysPreferencesFragment"));
        Assert.assertTrue(fragments.contains(
            "com.termux.app.fragments.settings.termux.SessionShortcutsPreferencesFragment"));
        Assert.assertTrue(fragments.contains(
            "com.termux.app.fragments.settings.termux.TermuxTerminalBehaviorPreferencesFragment"));

        for (String fragment : fragments) {
            Class<?> fragmentClass = Class.forName(fragment);
            Assert.assertTrue(fragment, PreferenceFragmentCompat.class.isAssignableFrom(fragmentClass));
            Assert.assertNotNull(fragment, fragmentClass.getDeclaredConstructor().newInstance());
        }
    }

    private static List<String> attributeValues(int xmlResId, String attributeName) throws Exception {
        List<String> values = new ArrayList<>();
        XmlResourceParser parser = RuntimeEnvironment.getApplication().getResources().getXml(xmlResId);
        try {
            int event = parser.getEventType();
            while (event != XmlResourceParser.END_DOCUMENT) {
                if (event == XmlResourceParser.START_TAG) {
                    for (int i = 0; i < parser.getAttributeCount(); i++) {
                        if (attributeName.equals(parser.getAttributeName(i))) {
                            String value = parser.getAttributeValue(i);
                            if (value != null) values.add(value);
                        }
                    }
                }
                event = parser.next();
            }
        } finally {
            parser.close();
        }
        return values;
    }

    @Test
    public void exposesExpectedDefaults() {
        Assert.assertEquals("vibrate",
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_BELL_BEHAVIOUR).defaultValue);
        Assert.assertEquals("3",
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_TERMINAL_MARGIN_HORIZONTAL).defaultValue);
        Assert.assertEquals("0",
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_TERMINAL_CURSOR_BLINK_RATE).defaultValue);
        Assert.assertEquals("system",
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_NIGHT_MODE).defaultValue);
        Assert.assertEquals("",
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_THEME_LIGHT).defaultValue);
        Assert.assertEquals("",
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_THEME_DARK).defaultValue);
        Assert.assertEquals(TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS,
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_EXTRA_KEYS).defaultValue);
        Assert.assertEquals(TermuxConstants.TERMUX_HOME_DIR_PATH,
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_DEFAULT_WORKING_DIRECTORY).defaultValue);
        for (int digit = 1; digit <= 9; digit++) {
            String key = TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_PREFIX + digit;
            Assert.assertEquals(key, "Ctrl+Shift+" + digit,
                TermuxPropertySpec.get(key).defaultValue);
        }
        Assert.assertEquals("Ctrl+Shift+0",
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_0).defaultValue);
        Assert.assertEquals("false",
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS).defaultValue);
        Assert.assertEquals("false",
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_READS).defaultValue);
        Assert.assertEquals("false",
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES).defaultValue);
        Assert.assertEquals("false",
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS).defaultValue);
        Assert.assertEquals("false",
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_TERMINAL_RESIZE_WINDOW).defaultValue);
    }

    @Test
    public void shortcutEditHintsIncludeDisabledValue() {
        EditText editText = new EditText(RuntimeEnvironment.getApplication());

        TermuxPropertyPreferenceUtils.configureEditText(editText,
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_1));
        Assert.assertEquals("Ctrl+Shift+1 / disabled", editText.getHint().toString());

        TermuxPropertyPreferenceUtils.configureEditText(editText,
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION));
        Assert.assertEquals("Ctrl+<key>, Ctrl+Shift+<key> or disabled", editText.getHint().toString());
    }

    @Test
    public void validatesBooleans() {
        Assert.assertNull(validate("fullscreen", "true"));
        Assert.assertNull(validate("fullscreen", "FALSE"));
        Assert.assertNotNull(validate("fullscreen", "yes"));
        for (String key : new String[]{
            TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS,
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_READS,
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES,
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS,
            TermuxPropertyConstants.KEY_TERMINAL_RESIZE_WINDOW
        }) {
            Assert.assertNull(key, validate(key, "true"));
            Assert.assertNull(key, validate(key, "false"));
            Assert.assertNotNull(key, validate(key, "yes"));
        }
    }

    @Test
    public void validatesIntegerRanges() {
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_TERMINAL_MARGIN_HORIZONTAL, "0"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_TERMINAL_MARGIN_HORIZONTAL, "100"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_TERMINAL_MARGIN_HORIZONTAL, "-1"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_TERMINAL_MARGIN_HORIZONTAL, "101"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_TERMINAL_MARGIN_HORIZONTAL, "1.5"));

        Assert.assertNull(validate(TermuxPropertyConstants.KEY_TERMINAL_CURSOR_BLINK_RATE, "0"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_TERMINAL_CURSOR_BLINK_RATE, "100"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_TERMINAL_CURSOR_BLINK_RATE, "2000"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_TERMINAL_CURSOR_BLINK_RATE, "50"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_TERMINAL_CURSOR_BLINK_RATE, "2001"));
    }

    @Test
    public void validatesFloats() {
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_TERMINAL_TOOLBAR_HEIGHT_SCALE_FACTOR, "0.4"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_TERMINAL_TOOLBAR_HEIGHT_SCALE_FACTOR, "3"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_TERMINAL_TOOLBAR_HEIGHT_SCALE_FACTOR, "0.39"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_TERMINAL_TOOLBAR_HEIGHT_SCALE_FACTOR, "3.1"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_TERMINAL_TOOLBAR_HEIGHT_SCALE_FACTOR, "NaN"));
    }

    @Test
    public void validatesChoicesCaseInsensitively() {
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_BELL_BEHAVIOUR, "Beep"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_BELL_BEHAVIOUR, "loud"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_EXTRA_KEYS_STYLE, "arrows-only"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_EXTRA_KEYS_STYLE, "fancy"));
    }

    @Test
    public void validatesShortcuts() {
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, ""));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+t"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+Shift+T"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_SESSION_MANAGER, "Ctrl+Shift+S"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_KILL_SESSION, "Ctrl+Shift+Q"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+Shift+1"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "ctrl+shift+t"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_1, ""));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_1, "disabled"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_1, "DISABLED"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_1, "Ctrl+k"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_SELECT_SESSION_0, "Ctrl+Shift+0"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Alt+t"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+Shift+"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+Shift+tt"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+Alt+t"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_SHORTCUT_CREATE_SESSION, "Ctrl+Shift+Alt+t"));
    }

    @Test
    public void validatesKeyRemaps() {
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_KEY_REMAP, ""));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_KEY_REMAP, "disabled"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_KEY_REMAP, "ctrl+backspace=alt+backspace"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_KEY_REMAP,
            "ctrl+backspace=alt+backspace, ctrl+shift+c=copy, ctrl+shift+v=paste"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_KEY_REMAP,
            "CTRL + SHIFT + DELETE = HOME"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_KEY_REMAP, "ctrl+"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_KEY_REMAP, "ctrl+backspace"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_KEY_REMAP, "ctrl+unknown=alt+backspace"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_KEY_REMAP, "ctrl+shift+c=select-all"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_KEY_REMAP, "ctrl+copy=alt+backspace"));
    }

    @Test
    public void keyRemapEditHintShowsExample() {
        EditText editText = new EditText(RuntimeEnvironment.getApplication());
        TermuxPropertyPreferenceUtils.configureEditText(editText,
            TermuxPropertySpec.get(TermuxPropertyConstants.KEY_KEY_REMAP));
        Assert.assertEquals("ctrl+backspace=alt+backspace, ctrl+shift+c=copy or disabled",
            editText.getHint().toString());
        Assert.assertEquals("", TermuxPropertySpec.get(TermuxPropertyConstants.KEY_KEY_REMAP).defaultValue);
    }

    @Test
    public void validatesWorkingDirectory() throws Exception {
        File dir = Files.createTempDirectory("termux-working-dir-test").toFile();
        dir.deleteOnExit();
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_DEFAULT_WORKING_DIRECTORY, dir.getAbsolutePath()));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_DEFAULT_WORKING_DIRECTORY, ""));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_DEFAULT_WORKING_DIRECTORY,
            new File(dir, "missing").getAbsolutePath()));
    }

    @Test
    public void validatesThemeNames() {
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_THEME_LIGHT, ""));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_THEME_LIGHT, "catppuccin-latte"));
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_THEME_DARK, "catppuccin-mocha.properties"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_THEME_DARK, "../escape"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_THEME_DARK, "file:mocha"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_THEME_DARK, "dir/theme"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_THEME_DARK, ".hidden"));
    }

    @Test
    public void validatesExtraKeys() {
        Assert.assertNull(validate(TermuxPropertyConstants.KEY_EXTRA_KEYS,
            TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_EXTRA_KEYS, ""));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_EXTRA_KEYS, "not json"));
        Assert.assertNotNull(validate(TermuxPropertyConstants.KEY_EXTRA_KEYS, "[["));
    }

}
