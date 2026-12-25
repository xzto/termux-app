package com.termux.app.fragments.settings.termux;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceDataStore;

import com.termux.app.TermuxActivity;
import com.termux.shared.logger.Logger;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertiesFile;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties;
import com.termux.terminal.TerminalKeyRemap;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Properties;

/**
 * {@link PreferenceDataStore} backed by the user's `termux.properties` file. Writes go to the
 * file currently loaded by {@link TermuxAppSharedProperties} (falling back to the primary path
 * only when nothing exists there yet) and then reload the in-memory properties cache.
 */
public class TermuxPropertiesDataStore extends PreferenceDataStore {

    private static final String LOG_TAG = "TermuxPropertiesDataStore";

    protected final Context mContext;
    protected final TermuxAppSharedProperties mProperties;

    public TermuxPropertiesDataStore(@NonNull Context context) {
        mContext = context.getApplicationContext();
        TermuxAppSharedProperties properties = TermuxAppSharedProperties.getProperties();
        if (properties == null) properties = TermuxAppSharedProperties.init(mContext);
        mProperties = properties;
    }

    @Override
    @Nullable
    public String getString(String key, @Nullable String defValue) {
        TermuxPropertySpec spec = TermuxPropertySpec.get(key);
        if (spec == null) return defValue;
        return getEffectiveString(spec);
    }

    @Override
    public void putString(String key, @Nullable String value) {
        TermuxPropertySpec spec = TermuxPropertySpec.get(key);
        if (spec == null || spec.type == TermuxPropertySpec.ValueType.BOOLEAN) return;

        String normalized = value == null ? "" : value.trim();
        String style = getEffectiveString(TermuxPropertySpec.get(TermuxPropertyConstants.KEY_EXTRA_KEYS_STYLE));
        String error = TermuxPropertySpec.validate(key, normalized, style);
        if (error != null) {
            Logger.logError(LOG_TAG, error);
            return;
        }

        if (spec.type == TermuxPropertySpec.ValueType.SHORTCUT
            && TermuxSharedProperties.isSessionShortcutDisabled(normalized)) {
            // Keys with a non-empty default need the explicit disabled value to override it.
            if (normalized.isEmpty() && spec.defaultValue.isEmpty()) {
                removeProperty(key);
                return;
            }
            normalized = TermuxPropertyConstants.IVALUE_SHORTCUT_DISABLED;
        }

        if (spec.type == TermuxPropertySpec.ValueType.KEY_REMAP
            && TerminalKeyRemap.isDisabled(normalized)) {
            // Keys with no default can be removed; an explicit disabled value is needed to
            // override remaps coming from included files.
            if (normalized.isEmpty() && spec.defaultValue.isEmpty()) {
                removeProperty(key);
                return;
            }
            normalized = TermuxPropertyConstants.IVALUE_KEY_REMAP_DISABLED;
        }

        if (spec.type == TermuxPropertySpec.ValueType.DIRECTORY && normalized.isEmpty()) {
            removeProperty(key);
            return;
        }

        if (spec.type == TermuxPropertySpec.ValueType.CHOICE) {
            String choice = TermuxPropertySpec.normalizeChoice(spec, normalized);
            if (choice == null) return;
            normalized = choice;
        }

        if (spec.type == TermuxPropertySpec.ValueType.KEY_REMAP) {
            String[] entries = normalized.split("\n", -1);
            List<String> values = new ArrayList<>(entries.length);
            for (String entry : entries) values.add(entry.trim());
            writePropertyArray(key, values);
            return;
        }

        writeProperty(key, normalized);
    }

    @Override
    public void putBoolean(String key, boolean value) {
        TermuxPropertySpec spec = TermuxPropertySpec.get(key);
        if (spec == null || spec.type != TermuxPropertySpec.ValueType.BOOLEAN) return;
        writeProperty(key, String.valueOf(value));
    }

    @Override
    public boolean getBoolean(String key, boolean defValue) {
        TermuxPropertySpec spec = TermuxPropertySpec.get(key);
        if (spec == null || spec.type != TermuxPropertySpec.ValueType.BOOLEAN) return defValue;

        Object value = mProperties.getInternalPropertyValue(key, true);
        if (value instanceof Boolean) return (Boolean) value;
        return Boolean.parseBoolean(spec.defaultValue);
    }

    /**
     * Remove the given termux.properties keys so the app falls back to their default values.
     */
    public boolean resetProperties(@NonNull Collection<String> keys) {
        if (!removeProperties(keys)) return false;
        TermuxActivity.updateTermuxActivityStyling(mContext, true);
        return true;
    }

    @Nullable
    public File getWritablePropertiesFile() {
        return TermuxPropertiesFile.getWritableFile(mProperties.getPropertiesFile());
    }

    protected String getEffectiveString(@NonNull TermuxPropertySpec spec) {
        String rawValue = null;
        Properties properties = mProperties.getProperties(true);
        if (properties != null) rawValue = properties.getProperty(spec.key);

        switch (spec.type) {
            case BOOLEAN:
            case INTEGER:
            case FLOAT:
            case DIRECTORY: {
                Object internalValue = mProperties.getInternalPropertyValue(spec.key, true);
                if (internalValue instanceof Boolean) return String.valueOf(internalValue);
                if (internalValue instanceof Integer) return String.valueOf(internalValue);
                if (internalValue instanceof Float) return String.valueOf(internalValue);
                if (internalValue instanceof String) return (String) internalValue;
                return spec.defaultValue;
            }
            case CHOICE: {
                String normalized = TermuxPropertySpec.normalizeChoice(spec, rawValue);
                return normalized != null ? normalized : spec.defaultValue;
            }
            case EXTRA_KEYS: {
                if (rawValue != null && !rawValue.isEmpty()) return rawValue;
                return spec.defaultValue;
            }
            case SHORTCUT:
            case KEY_REMAP:
                return rawValue != null ? rawValue.trim() : spec.defaultValue;
            default:
                return rawValue != null ? rawValue : spec.defaultValue;
        }
    }

    private void writeProperty(@NonNull String key, @NonNull String value) {
        File file = getWritablePropertiesFile();
        if (file == null) {
            Logger.logError(LOG_TAG, "Failed to write \"" + key + "\": no writable properties file");
            return;
        }
        TermuxPropertiesFile propertiesFile = new TermuxPropertiesFile(file);
        if (!propertiesFile.setProperty(key, value)) {
            Logger.logError(LOG_TAG, "Failed to write \"" + key + "\" to \"" + file.getAbsolutePath() + "\"");
            return;
        }
        mProperties.loadTermuxPropertiesFromDisk();
        TermuxActivity.updateTermuxActivityStyling(mContext, true);
    }

    private void writePropertyArray(@NonNull String key, @NonNull List<String> values) {
        File file = getWritablePropertiesFile();
        if (file == null) {
            Logger.logError(LOG_TAG, "Failed to write \"" + key + "\": no writable properties file");
            return;
        }
        TermuxPropertiesFile propertiesFile = new TermuxPropertiesFile(file);
        if (!propertiesFile.setPropertyArray(key, values)) {
            Logger.logError(LOG_TAG, "Failed to write \"" + key + "\" to \"" + file.getAbsolutePath() + "\"");
            return;
        }
        mProperties.loadTermuxPropertiesFromDisk();
        TermuxActivity.updateTermuxActivityStyling(mContext, true);
    }

    private void removeProperty(@NonNull String key) {
        if (removeProperties(java.util.Collections.singletonList(key))) {
            TermuxActivity.updateTermuxActivityStyling(mContext, true);
        }
    }

    private boolean removeProperties(@NonNull Collection<String> keys) {
        File file = getWritablePropertiesFile();
        if (file == null) {
            Logger.logError(LOG_TAG, "Failed to remove properties: no writable properties file");
            return false;
        }
        TermuxPropertiesFile propertiesFile = new TermuxPropertiesFile(file);
        if (!propertiesFile.removeProperties(keys)) {
            Logger.logError(LOG_TAG, "Failed to remove properties from \"" + file.getAbsolutePath() + "\"");
            return false;
        }
        mProperties.loadTermuxPropertiesFromDisk();
        return true;
    }

}
