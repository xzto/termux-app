package com.termux.app.fragments.settings;

import android.content.res.XmlResourceParser;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.fragment.app.Fragment;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroupAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.termux.R;
import com.termux.app.activities.SettingsActivity;
import com.termux.app.fragments.settings.termux.SessionShortcutsPreferencesFragment;
import com.termux.app.fragments.settings.termux.TerminalFeaturesPreferencesFragment;
import com.termux.app.fragments.settings.termux.TerminalViewPreferencesFragment;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.xmlpull.v1.XmlPullParser;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
public class TermuxSettingsSearchTest {

    private SettingsActivity mActivity;
    private TermuxPreferencesFragment mFragment;
    private EditText mSearchInput;
    private Button mClearButton;
    private TextView mNoResultsView;
    private ListView mResultsListView;
    private View mPreferencesContainer;

    @Before
    public void setUp() {
        mActivity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        mFragment = new TermuxPreferencesFragment();
        mActivity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, mFragment).commitNow();
        View view = mFragment.requireView();
        mSearchInput = view.findViewById(R.id.settings_search_input);
        mClearButton = view.findViewById(R.id.settings_search_clear);
        mNoResultsView = view.findViewById(R.id.settings_search_no_results);
        mResultsListView = view.findViewById(R.id.settings_search_results);
        mPreferencesContainer = view.findViewById(R.id.settings_search_preferences_container);
    }

    private void setQuery(String query) {
        mSearchInput.setText(query);
    }

    @SuppressWarnings("unchecked")
    private ArrayAdapter<SettingsSearchIndex.Entry> adapter() {
        return (ArrayAdapter<SettingsSearchIndex.Entry>) mResultsListView.getAdapter();
    }

    private List<String> resultTitles() {
        List<String> titles = new ArrayList<>();
        ArrayAdapter<SettingsSearchIndex.Entry> adapter = adapter();
        for (int i = 0; i < adapter.getCount(); i++) {
            titles.add(adapter.getItem(i).title);
        }
        return titles;
    }

    private boolean hasResultContaining(String text) {
        for (SettingsSearchIndex.Entry entry : entries()) {
            if (entry.title.contains(text)) return true;
        }
        return false;
    }

    private List<SettingsSearchIndex.Entry> entries() {
        List<SettingsSearchIndex.Entry> entries = new ArrayList<>();
        ArrayAdapter<SettingsSearchIndex.Entry> adapter = adapter();
        for (int i = 0; i < adapter.getCount(); i++) {
            entries.add(adapter.getItem(i));
        }
        return entries;
    }

    private int findResultPage(String fragmentClassName) {
        ArrayAdapter<SettingsSearchIndex.Entry> adapter = adapter();
        for (int i = 0; i < adapter.getCount(); i++) {
            if (fragmentClassName.equals(adapter.getItem(i).fragmentClassName)) return i;
        }
        return -1;
    }

    private int findResultKey(String key) {
        ArrayAdapter<SettingsSearchIndex.Entry> adapter = adapter();
        for (int i = 0; i < adapter.getCount(); i++) {
            if (key.equals(adapter.getItem(i).key)) return i;
        }
        return -1;
    }

    @Test
    public void searchFindsNotificationsAndClipboardSettings() {
        setQuery("notification");
        Assert.assertTrue(hasResultContaining("Terminal notifications"));

        setQuery("clipboard");
        Assert.assertTrue(hasResultContaining("Allow clipboard writes"));
        Assert.assertTrue(hasResultContaining("Allow clipboard reads"));
        Assert.assertTrue(hasResultContaining("Skip clipboard write prompts"));
        Assert.assertTrue(resultTitles().contains("Terminal Features"));

        setQuery("resize window");
        Assert.assertTrue(hasResultContaining("Allow terminal resize requests"));

        setQuery("DECCOLM");
        Assert.assertTrue(hasResultContaining("Allow terminal resize requests"));

        setQuery("2048");
        Assert.assertTrue(hasResultContaining("Allow terminal resize requests"));
    }

    @Test
    public void searchFindsKeyRemappingSetting() {
        setQuery("key-remap");
        Assert.assertTrue(hasResultContaining("Keyboard Key Remapping"));
        setQuery("backspace");
        Assert.assertTrue(hasResultContaining("Keyboard Key Remapping"));
        setQuery("key remapping");
        Assert.assertTrue(resultTitles().contains("Keyboard Key Remapping"));
    }

    @Test
    public void searchFindsOriginalSettingsPages() {
        setQuery("night mode");
        Assert.assertTrue(hasResultContaining("Night Mode"));

        setQuery("keyboard");
        Assert.assertTrue(resultTitles().contains("Soft Keyboard Enabled"));
    }

    @Test
    public void searchIsCaseInsensitiveAndMatchesSummariesAndKeys() {
        setQuery("CLIPBOARD");
        int uppercaseCount = adapter().getCount();
        setQuery("clipboard");
        Assert.assertEquals(uppercaseCount, adapter().getCount());

        setQuery("copied");
        Assert.assertTrue(hasResultContaining("Allow clipboard reads"));

        setQuery("terminal-notifications");
        Assert.assertTrue(hasResultContaining("Terminal notifications"));
        setQuery("terminal-clipboard-writes");
        Assert.assertTrue(hasResultContaining("Allow clipboard writes"));
        setQuery("terminal-clipboard-writes-always");
        Assert.assertTrue(hasResultContaining("Skip clipboard write prompts"));
        setQuery("terminal-clipboard-reads");
        Assert.assertTrue(hasResultContaining("Allow clipboard reads"));
        setQuery("terminal-resize-window");
        Assert.assertTrue(hasResultContaining("Allow terminal resize requests"));
    }

    @Test
    public void noResultsStateAndClearRestorePreferenceList() {
        setQuery("zzzz-no-such-setting");
        Assert.assertEquals(0, adapter().getCount());
        Assert.assertEquals(View.VISIBLE, mNoResultsView.getVisibility());
        Assert.assertEquals(View.GONE, mResultsListView.getVisibility());
        Assert.assertEquals(View.GONE, mPreferencesContainer.getVisibility());
        Assert.assertEquals(View.VISIBLE, mClearButton.getVisibility());

        mClearButton.performClick();
        Assert.assertEquals("", mSearchInput.getText().toString());
        Assert.assertEquals(0, adapter().getCount());
        Assert.assertEquals(View.GONE, mNoResultsView.getVisibility());
        Assert.assertEquals(View.GONE, mResultsListView.getVisibility());
        Assert.assertEquals(View.VISIBLE, mPreferencesContainer.getVisibility());
        Assert.assertEquals(View.GONE, mClearButton.getVisibility());
    }

    @Test
    public void tappingResultOpensTerminalFeaturesPage() {
        setQuery("clipboard reads");
        int position = findResultPage(TerminalFeaturesPreferencesFragment.class.getName());
        Assert.assertTrue(position >= 0);

        mResultsListView.performItemClick(null, position, position);
        mActivity.getSupportFragmentManager().executePendingTransactions();
        Fragment current = mActivity.getSupportFragmentManager().findFragmentById(R.id.settings);
        Assert.assertTrue(current instanceof TerminalFeaturesPreferencesFragment);
    }

    @Test
    public void tappingResultPassesTargetKeyToOpenedFragment() {
        setQuery("clipboard reads");
        int position = findResultKey("terminal-clipboard-reads");
        Assert.assertTrue(position >= 0);

        mResultsListView.performItemClick(null, position, position);
        mActivity.getSupportFragmentManager().executePendingTransactions();
        Fragment current = mActivity.getSupportFragmentManager().findFragmentById(R.id.settings);
        Assert.assertTrue(current instanceof TerminalFeaturesPreferencesFragment);
        Assert.assertNotNull(current.getArguments());
        Assert.assertEquals("terminal-clipboard-reads", current.getArguments().getString(
            SettingsSearchNavigator.ARG_TARGET_PREFERENCE_KEY));
    }

    @Test
    public void missingTargetPreferenceKeyStillOpensPage() {
        TerminalFeaturesPreferencesFragment fragment = new TerminalFeaturesPreferencesFragment();
        Bundle arguments = new Bundle();
        arguments.putString(SettingsSearchNavigator.ARG_TARGET_PREFERENCE_KEY, "no-such-key");
        fragment.setArguments(arguments);
        mActivity.getSupportFragmentManager().beginTransaction()
            .replace(R.id.settings, fragment).commitNow();
        Fragment current = mActivity.getSupportFragmentManager().findFragmentById(R.id.settings);
        Assert.assertTrue(current instanceof TerminalFeaturesPreferencesFragment);
    }

    @Test
    @Config(qualifiers = "w400dp-h400dp-mdpi")
    public void targetPreferenceRowIsScrolledIntoView() {
        setQuery("select-session-0");
        int position = findResultKey("shortcut.select-session-0");
        Assert.assertTrue(position >= 0);
        mResultsListView.performItemClick(null, position, position);
        mActivity.getSupportFragmentManager().executePendingTransactions();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS);

        Fragment current = mActivity.getSupportFragmentManager().findFragmentById(R.id.settings);
        Assert.assertTrue(current instanceof SessionShortcutsPreferencesFragment);
        PreferenceFragmentCompat fragment = (PreferenceFragmentCompat) current;
        Preference target = fragment.findPreference("shortcut.select-session-0");
        Assert.assertNotNull(target);
        RecyclerView list = fragment.getListView();
        Assert.assertNotNull(list);
        PreferenceGroupAdapter adapter = (PreferenceGroupAdapter) list.getAdapter();
        Assert.assertNotNull(adapter);
        int adapterPosition = adapter.getPreferenceAdapterPosition(target);
        Assert.assertTrue(adapterPosition > list.getChildCount());
        Assert.assertNotNull(list.findViewHolderForAdapterPosition(adapterPosition));
    }

    @Test
    public void highlightRowTintsRowAndRestoresOriginalState() {
        ViewGroup content = mActivity.findViewById(android.R.id.content);
        LinearLayout row = new LinearLayout(mActivity);
        content.addView(row);
        Assert.assertNull(row.getForeground());

        SettingsSearchNavigator.highlightRow(row);
        Assert.assertTrue(row.getForeground() instanceof GradientDrawable);

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS);
        Assert.assertNull(row.getForeground());
    }

    @Test
    public void tappingResultOpensOriginalSettingsPage() {
        setQuery("night mode");
        int position = findResultPage(TerminalViewPreferencesFragment.class.getName());
        Assert.assertTrue(position >= 0);

        mResultsListView.performItemClick(null, position, position);
        mActivity.getSupportFragmentManager().executePendingTransactions();
        Fragment current = mActivity.getSupportFragmentManager().findFragmentById(R.id.settings);
        Assert.assertTrue(current instanceof TerminalViewPreferencesFragment);
    }

    @Test
    public void resetResultsAreDisambiguatedByPage() {
        setQuery("reset termux.properties");
        List<SettingsSearchIndex.Entry> results = entries();
        Assert.assertEquals(5, results.size());
        Set<String> summaries = new HashSet<>();
        for (SettingsSearchIndex.Entry entry : results) {
            Assert.assertNotNull(entry.pageTitle);
            Assert.assertTrue(entry.summary.contains(entry.pageTitle));
            summaries.add(entry.summary);
        }
        Assert.assertEquals(5, summaries.size());
    }

    @Test
    public void imeSearchActionClearsFocus() {
        mSearchInput.requestFocus();
        Assert.assertTrue(mSearchInput.hasFocus());
        mSearchInput.onEditorAction(EditorInfo.IME_ACTION_SEARCH);
        Assert.assertFalse(mSearchInput.hasFocus());
    }

    @Test
    public void clearAndResultClickClearFocus() {
        mSearchInput.requestFocus();
        setQuery("clipboard");
        Assert.assertTrue(mSearchInput.hasFocus());
        mClearButton.performClick();
        Assert.assertFalse(mSearchInput.hasFocus());

        mSearchInput.requestFocus();
        setQuery("night mode");
        int position = findResultPage(TerminalViewPreferencesFragment.class.getName());
        Assert.assertTrue(position >= 0);
        mResultsListView.performItemClick(null, position, position);
        Assert.assertFalse(mSearchInput.hasFocus());
        mActivity.getSupportFragmentManager().executePendingTransactions();
    }

    @Test
    public void searchFindsTerminalThemeSettings() {
        setQuery("theme-light");
        Assert.assertTrue(hasResultContaining("Light Terminal Theme"));

        setQuery("dark theme");
        Assert.assertTrue(hasResultContaining("Dark Terminal Theme"));

        setQuery("terminal mode");
        Assert.assertTrue(hasResultContaining("Terminal Mode"));

        setQuery("night-mode-terminal");
        Assert.assertTrue(hasResultContaining("Terminal Mode"));
    }

    @Test
    public void searchFindsCategoryHeadings() {
        setQuery("sharing");
        Assert.assertTrue(hasResultContaining("Disable File Share Receiver"));

        setQuery("appearance");
        Assert.assertTrue(hasResultContaining("Night Mode"));

        setQuery("logging");
        Assert.assertTrue(hasResultContaining("Log Level"));
    }

    @Test
    public void whitespaceAndMultiTokenQueries() {
        setQuery("  clipboard  ");
        int withSpaces = adapter().getCount();
        Assert.assertTrue(withSpaces > 0);
        setQuery("clipboard");
        Assert.assertEquals(adapter().getCount(), withSpaces);

        setQuery("night   mode");
        Assert.assertTrue(hasResultContaining("Night Mode"));

        setQuery("clipboard writes");
        Assert.assertTrue(hasResultContaining("Allow clipboard writes"));
        Assert.assertFalse(hasResultContaining("Allow clipboard reads"));

        setQuery("zzz clipboard");
        Assert.assertEquals(0, adapter().getCount());

        setQuery("   ");
        Assert.assertEquals(0, adapter().getCount());
        Assert.assertEquals(View.VISIBLE, mPreferencesContainer.getVisibility());
        Assert.assertEquals(View.GONE, mClearButton.getVisibility());
    }

    @Test
    public void titleMatchesRankAheadOfSummaryMatches() {
        List<SettingsSearchIndex.Entry> entries = new ArrayList<>();
        entries.add(new SettingsSearchIndex.Entry("Alpha", "beta text", "k1", "Page", "frag", "alpha beta text"));
        entries.add(new SettingsSearchIndex.Entry("Beta", "other", "k2", "Page", "frag", "beta other"));
        List<SettingsSearchIndex.Entry> results = SettingsSearchIndex.search(entries, "beta");
        Assert.assertEquals(2, results.size());
        Assert.assertEquals("Beta", results.get(0).title);
    }

    @Test
    public void accessibilityLiveRegionsAndDescriptions() {
        View status = mFragment.requireView().findViewById(R.id.settings_search_status);
        Assert.assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE,
            mNoResultsView.getAccessibilityLiveRegion());
        Assert.assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE,
            status.getAccessibilityLiveRegion());
        Assert.assertEquals(mActivity.getString(R.string.settings_search_hint),
            mSearchInput.getContentDescription());
        Assert.assertEquals(mActivity.getString(R.string.settings_search_clear),
            mClearButton.getContentDescription());

        setQuery("clipboard");
        Assert.assertEquals(View.VISIBLE, status.getVisibility());
        Assert.assertTrue(((TextView) status).getText().toString().contains("found"));

        setQuery("zzzz-no-such-setting");
        Assert.assertEquals(View.GONE, status.getVisibility());
        Assert.assertEquals(View.VISIBLE, mNoResultsView.getVisibility());
    }

    @Test
    public void querySurvivesBackStackViewRecreation() {
        setQuery("night mode");
        int position = findResultPage(TerminalViewPreferencesFragment.class.getName());
        Assert.assertTrue(position >= 0);
        mResultsListView.performItemClick(null, position, position);
        mActivity.getSupportFragmentManager().executePendingTransactions();
        Assert.assertNull(mResultsListView.getAdapter());

        mActivity.getSupportFragmentManager().popBackStackImmediate();
        Fragment current = mActivity.getSupportFragmentManager().findFragmentById(R.id.settings);
        Assert.assertTrue(current instanceof TermuxPreferencesFragment);
        View restored = current.requireView();
        EditText input = restored.findViewById(R.id.settings_search_input);
        ListView list = restored.findViewById(R.id.settings_search_results);
        Assert.assertEquals("night mode", input.getText().toString());
        Assert.assertTrue(list.getAdapter().getCount() > 0);
    }

    @Test
    public void everyRootPageFragmentHasIndexedEntries() throws Exception {
        List<String> fragments = new ArrayList<>();
        try (XmlResourceParser parser = mActivity.getResources().getXml(R.xml.termux_preferences)) {
            int event = parser.getEventType();
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    for (int i = 0; i < parser.getAttributeCount(); i++) {
                        if ("fragment".equals(parser.getAttributeName(i))) {
                            String value = parser.getAttributeValue(i);
                            if (value != null && !value.isEmpty() && !fragments.contains(value)) {
                                fragments.add(value);
                            }
                        }
                    }
                }
                event = parser.next();
            }
        }
        Assert.assertFalse(fragments.isEmpty());
        List<SettingsSearchIndex.Entry> index = SettingsSearchIndex.load(mActivity);
        for (String fragment : fragments) {
            boolean found = false;
            for (SettingsSearchIndex.Entry entry : index) {
                if (fragment.equals(entry.fragmentClassName)) {
                    found = true;
                    break;
                }
            }
            Assert.assertTrue("Missing indexed entries for " + fragment, found);
        }
    }
}
