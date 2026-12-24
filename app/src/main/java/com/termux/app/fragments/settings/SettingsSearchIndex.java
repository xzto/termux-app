package com.termux.app.fragments.settings;

import android.content.Context;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;

import com.termux.R;

import org.xmlpull.v1.XmlPullParser;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class SettingsSearchIndex {

    static final class Entry {
        final String title;
        final String summary;
        final String key;
        final String pageTitle;
        final String fragmentClassName;
        private final String mSearchText;

        Entry(String title, String summary, String key, String pageTitle,
              String fragmentClassName, String searchText) {
            this.title = title;
            this.summary = summary;
            this.key = key;
            this.pageTitle = pageTitle;
            this.fragmentClassName = fragmentClassName;
            this.mSearchText = searchText.toLowerCase(Locale.ROOT);
        }

        boolean matches(String query) {
            String normalized = query.toLowerCase(Locale.ROOT).trim();
            if (normalized.isEmpty()) return false;
            for (String token : normalized.split("\\s+")) {
                if (!token.isEmpty() && !mSearchText.contains(token)) return false;
            }
            return true;
        }

        boolean matchesTitle(String query) {
            String normalized = query.toLowerCase(Locale.ROOT).trim();
            if (normalized.isEmpty()) return false;
            String lowerTitle = title.toLowerCase(Locale.ROOT);
            for (String token : normalized.split("\\s+")) {
                if (!token.isEmpty() && !lowerTitle.contains(token)) return false;
            }
            return true;
        }
    }

    private static final class Page {
        final int xmlRes;
        final String fragmentClassName;

        Page(int xmlRes, String fragmentClassName) {
            this.xmlRes = xmlRes;
            this.fragmentClassName = fragmentClassName;
        }
    }

    private static final Page[] PAGES = {
        new Page(R.xml.termux_terminal_features_preferences,
            "com.termux.app.fragments.settings.termux.TerminalFeaturesPreferencesFragment"),
        new Page(R.xml.termux_debugging_preferences,
            "com.termux.app.fragments.settings.termux.DebuggingPreferencesFragment"),
        new Page(R.xml.termux_terminal_io_preferences,
            "com.termux.app.fragments.settings.termux.TerminalIOPreferencesFragment"),
        new Page(R.xml.termux_terminal_view_preferences,
            "com.termux.app.fragments.settings.termux.TerminalViewPreferencesFragment"),
        new Page(R.xml.termux_extra_keys_preferences,
            "com.termux.app.fragments.settings.termux.ExtraKeysPreferencesFragment"),
        new Page(R.xml.termux_session_shortcuts_preferences,
            "com.termux.app.fragments.settings.termux.SessionShortcutsPreferencesFragment"),
        new Page(R.xml.termux_terminal_behavior_preferences,
            "com.termux.app.fragments.settings.termux.TermuxTerminalBehaviorPreferencesFragment"),
    };

    private SettingsSearchIndex() {}

    static List<Entry> load(Context context) {
        List<Entry> entries = new ArrayList<>();
        Map<String, String> pageTitles = new HashMap<>();
        parse(context, R.xml.termux_preferences, null, null, entries, pageTitles);
        for (Page page : PAGES) {
            parse(context, page.xmlRes, page.fragmentClassName,
                pageTitles.get(page.fragmentClassName), entries, null);
        }
        return disambiguate(entries);
    }

    private static List<Entry> disambiguate(List<Entry> entries) {
        Map<String, Integer> counts = new HashMap<>();
        for (Entry entry : entries) {
            String id = entry.title + "\u0000" + (entry.key == null ? "" : entry.key);
            Integer count = counts.get(id);
            counts.put(id, count == null ? 1 : count + 1);
        }
        List<Entry> result = new ArrayList<>(entries.size());
        for (Entry entry : entries) {
            String id = entry.title + "\u0000" + (entry.key == null ? "" : entry.key);
            String summary = entry.summary;
            if (counts.get(id) > 1 && entry.pageTitle != null && !entry.pageTitle.isEmpty()) {
                summary = summary.isEmpty() ? entry.pageTitle : summary + " (" + entry.pageTitle + ")";
            }
            result.add(new Entry(entry.title, summary, entry.key, entry.pageTitle,
                entry.fragmentClassName, entry.mSearchText));
        }
        return result;
    }

    static List<Entry> search(List<Entry> entries, String query) {
        if (query == null || query.trim().isEmpty()) return Collections.emptyList();
        List<Entry> titleMatches = new ArrayList<>();
        List<Entry> otherMatches = new ArrayList<>();
        for (Entry entry : entries) {
            if (!entry.matches(query)) continue;
            if (entry.matchesTitle(query)) titleMatches.add(entry);
            else otherMatches.add(entry);
        }
        titleMatches.addAll(otherMatches);
        return titleMatches;
    }

    private static void parse(Context context, int xmlResId, String defaultFragmentClassName,
                              String pageTitle, List<Entry> entries,
                              Map<String, String> pageTitles) {
        Resources resources = context.getResources();
        String resolvedPageTitle = pageTitle;
        Deque<String> categoryTitles = new ArrayDeque<>();
        try (XmlResourceParser parser = resources.getXml(xmlResId)) {
            int eventType = parser.getEventType();
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG) {
                    String tag = parser.getName();
                    if ("PreferenceCategory".equals(tag)) {
                        String categoryTitle = attributeString(context, parser, "title");
                        categoryTitles.push(categoryTitle == null ? "" : categoryTitle);
                    } else if (!"PreferenceScreen".equals(tag)) {
                        String title = attributeString(context, parser, "title");
                        if (title != null && !title.isEmpty()) {
                            String summary = attributeString(context, parser, "summary");
                            String summaryOn = attributeString(context, parser, "summaryOn");
                            String summaryOff = attributeString(context, parser, "summaryOff");
                            String key = attributeString(context, parser, "key");
                            String fragment = attributeString(context, parser, "fragment");
                            if (fragment == null || fragment.isEmpty()) {
                                fragment = defaultFragmentClassName;
                            }
                            if (fragment != null && !fragment.isEmpty()) {
                                if (defaultFragmentClassName == null && pageTitles != null) {
                                    pageTitles.put(fragment, title);
                                    resolvedPageTitle = title;
                                }
                                String displaySummary = summary;
                                if (displaySummary == null || displaySummary.isEmpty()) {
                                    displaySummary = resolvedPageTitle != null ? resolvedPageTitle : "";
                                }
                                String categoryTitle = categoryTitles.isEmpty() ? null : categoryTitles.peek();
                                String searchText = joinNonEmpty(title, summary, summaryOn,
                                    summaryOff, key, resolvedPageTitle, categoryTitle);
                                entries.add(new Entry(title, displaySummary, key,
                                    resolvedPageTitle, fragment, searchText));
                            }
                        }
                    }
                } else if (eventType == XmlPullParser.END_TAG
                    && "PreferenceCategory".equals(parser.getName())) {
                    if (!categoryTitles.isEmpty()) categoryTitles.pop();
                }
                eventType = parser.next();
            }
        } catch (Exception ignored) {
            // Leave entries indexed so far if a resource cannot be parsed.
        }
    }

    private static String attributeString(Context context, XmlResourceParser parser, String name) {
        for (int i = 0; i < parser.getAttributeCount(); i++) {
            if (name.equals(parser.getAttributeName(i))) {
                int resId = parser.getAttributeResourceValue(i, 0);
                if (resId != 0) return context.getString(resId);
                return parser.getAttributeValue(i);
            }
        }
        return null;
    }

    private static String joinNonEmpty(String... values) {
        StringBuilder builder = new StringBuilder();
        for (String value : values) {
            if (value == null || value.isEmpty()) continue;
            if (builder.length() > 0) builder.append(' ');
            builder.append(value);
        }
        return builder.toString();
    }
}
