package com.termux.app.fragments.settings;

import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.preference.PreferenceDataStore;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;

import com.termux.R;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Keep
public class TermuxPreferencesFragment extends PreferenceFragmentCompat {

    private static final String STATE_SEARCH_QUERY = "settings_search_query";

    private List<SettingsSearchIndex.Entry> mSearchIndex = Collections.emptyList();
    private EditText mSearchInput;
    private Button mClearButton;
    private TextView mStatusView;
    private TextView mNoResultsView;
    private ListView mResultsListView;
    private View mPreferencesContainer;
    private ArrayAdapter<SettingsSearchIndex.Entry> mResultsAdapter;
    private String mSearchQuery = "";

    private final TextWatcher mSearchTextWatcher = new TextWatcher() {
        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {}

        @Override
        public void afterTextChanged(Editable s) {
            updateSearchResults(s == null ? "" : s.toString());
        }
    };

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            mSearchQuery = savedInstanceState.getString(STATE_SEARCH_QUERY, "");
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_SEARCH_QUERY, mSearchQuery == null ? "" : mSearchQuery);
    }

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        Context context = getContext();
        if (context == null) return;

        PreferenceManager preferenceManager = getPreferenceManager();
        preferenceManager.setPreferenceDataStore(TermuxPreferencesDataStore.getInstance(context));

        setPreferencesFromResource(R.xml.termux_preferences, rootKey);
        mSearchIndex = SettingsSearchIndex.load(context);
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        View preferenceView = super.onCreateView(inflater, container, savedInstanceState);
        View root = inflater.inflate(R.layout.fragment_termux_settings_search, container, false);
        ViewGroup preferenceContainer = root.findViewById(R.id.settings_search_preferences_container);
        if (preferenceView != null) {
            preferenceContainer.addView(preferenceView,
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }
        return root;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        mSearchInput = view.findViewById(R.id.settings_search_input);
        mClearButton = view.findViewById(R.id.settings_search_clear);
        mStatusView = view.findViewById(R.id.settings_search_status);
        mNoResultsView = view.findViewById(R.id.settings_search_no_results);
        mResultsListView = view.findViewById(R.id.settings_search_results);
        mPreferencesContainer = view.findViewById(R.id.settings_search_preferences_container);

        mResultsAdapter = new ArrayAdapter<SettingsSearchIndex.Entry>(requireContext(),
            android.R.layout.simple_list_item_2, android.R.id.text1, new ArrayList<>()) {
            @NonNull
            @Override
            public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
                View row = super.getView(position, convertView, parent);
                SettingsSearchIndex.Entry entry = getItem(position);
                if (entry != null) {
                    ((TextView) row.findViewById(android.R.id.text1)).setText(entry.title);
                    ((TextView) row.findViewById(android.R.id.text2)).setText(entry.summary);
                }
                return row;
            }
        };
        mResultsListView.setAdapter(mResultsAdapter);

        mSearchInput.addTextChangedListener(mSearchTextWatcher);
        mSearchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboardAndClearFocus();
                return true;
            }
            return false;
        });

        mClearButton.setOnClickListener(v -> {
            mSearchInput.setText("");
            hideKeyboardAndClearFocus();
        });
        mResultsListView.setOnItemClickListener((parent, rowView, position, id) -> {
            SettingsSearchIndex.Entry entry = mResultsAdapter.getItem(position);
            if (entry != null) openSearchResult(entry);
        });

        if (mSearchQuery != null && !mSearchQuery.isEmpty()) {
            mSearchInput.setText(mSearchQuery);
            mSearchInput.setSelection(mSearchInput.getText().length());
        }
    }

    private void updateSearchResults(String query) {
        mSearchQuery = query == null ? "" : query;
        if (mResultsAdapter == null || mResultsListView == null || mStatusView == null
            || mNoResultsView == null || mPreferencesContainer == null || mClearButton == null) {
            return;
        }
        String trimmed = mSearchQuery.trim();
        if (trimmed.isEmpty()) {
            mResultsAdapter.clear();
            mResultsListView.setVisibility(View.GONE);
            mStatusView.setVisibility(View.GONE);
            mStatusView.setText("");
            mNoResultsView.setVisibility(View.GONE);
            mPreferencesContainer.setVisibility(View.VISIBLE);
            mClearButton.setVisibility(View.GONE);
            return;
        }

        List<SettingsSearchIndex.Entry> results = SettingsSearchIndex.search(mSearchIndex, trimmed);
        mResultsAdapter.clear();
        mResultsAdapter.addAll(results);
        mPreferencesContainer.setVisibility(View.GONE);
        mClearButton.setVisibility(View.VISIBLE);
        mResultsListView.setVisibility(results.isEmpty() ? View.GONE : View.VISIBLE);
        mNoResultsView.setVisibility(results.isEmpty() ? View.VISIBLE : View.GONE);
        if (results.isEmpty()) {
            mStatusView.setText("");
            mStatusView.setVisibility(View.GONE);
        } else {
            mStatusView.setText(getResources().getQuantityString(
                R.plurals.settings_search_results_count, results.size(), results.size()));
            mStatusView.setVisibility(View.VISIBLE);
        }
    }

    private void hideKeyboardAndClearFocus() {
        if (mSearchInput == null) return;
        Context context = getContext();
        if (context != null) {
            InputMethodManager inputMethodManager =
                (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (inputMethodManager != null) {
                inputMethodManager.hideSoftInputFromWindow(mSearchInput.getWindowToken(), 0);
            }
        }
        mSearchInput.clearFocus();
    }

    private void openSearchResult(SettingsSearchIndex.Entry entry) {
        hideKeyboardAndClearFocus();
        try {
            Object instance = Class.forName(entry.fragmentClassName).newInstance();
            if (!(instance instanceof Fragment)) return;
            Fragment fragment = (Fragment) instance;
            if (entry.key != null && !entry.key.isEmpty()) {
                Bundle arguments = new Bundle();
                arguments.putString(SettingsSearchNavigator.ARG_TARGET_PREFERENCE_KEY, entry.key);
                fragment.setArguments(arguments);
            }
            getParentFragmentManager()
                .beginTransaction()
                .replace(R.id.settings, fragment)
                .addToBackStack(null)
                .commit();
        } catch (Exception ignored) {
            // The page remains reachable from the settings list if it cannot be opened.
        }
    }

    @Override
    public void onDestroyView() {
        if (mSearchInput != null) {
            mSearchInput.removeTextChangedListener(mSearchTextWatcher);
            mSearchInput.setOnEditorActionListener(null);
        }
        if (mClearButton != null) mClearButton.setOnClickListener(null);
        if (mResultsListView != null) {
            mResultsListView.setOnItemClickListener(null);
            mResultsListView.setAdapter(null);
        }
        if (mResultsAdapter != null) mResultsAdapter.clear();
        mSearchInput = null;
        mClearButton = null;
        mStatusView = null;
        mNoResultsView = null;
        mResultsListView = null;
        mPreferencesContainer = null;
        mResultsAdapter = null;
        super.onDestroyView();
    }

}

class TermuxPreferencesDataStore extends PreferenceDataStore {

    private final Context mContext;
    private final TermuxAppSharedPreferences mPreferences;

    private static TermuxPreferencesDataStore mInstance;

    private TermuxPreferencesDataStore(Context context) {
        mContext = context;
        mPreferences = TermuxAppSharedPreferences.build(context, true);
    }

    public static synchronized TermuxPreferencesDataStore getInstance(Context context) {
        if (mInstance == null) {
            mInstance = new TermuxPreferencesDataStore(context);
        }
        return mInstance;
    }

}
