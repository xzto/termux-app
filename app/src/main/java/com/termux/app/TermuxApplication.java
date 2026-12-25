package com.termux.app;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import com.termux.BuildConfig;
import com.termux.shared.errors.Error;
import com.termux.shared.file.FileUtils;
import com.termux.shared.file.filesystem.FileType;
import com.termux.shared.logger.Logger;
import com.termux.shared.settings.preferences.SharedPreferenceUtils;
import com.termux.shared.termux.TermuxBootstrap;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.crash.TermuxCrashUtils;
import com.termux.shared.termux.file.TermuxFileUtils;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.preferences.TermuxPreferenceConstants;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertiesFile;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties;
import com.termux.shared.termux.shell.command.environment.TermuxShellEnvironment;
import com.termux.shared.termux.shell.am.TermuxAmSocketServer;
import com.termux.shared.termux.shell.TermuxShellManager;
import com.termux.shared.termux.theme.TermuxThemeUtils;

import java.io.File;
import java.util.Properties;

public class TermuxApplication extends Application {

    private static final String LOG_TAG = "TermuxApplication";

    public void onCreate() {
        super.onCreate();

        Context context = getApplicationContext();

        // Set crash handler for the app
        TermuxCrashUtils.setDefaultCrashHandler(this);

        // Set log config for the app
        setLogConfig(context);

        Logger.logDebug("Starting Application");

        // Set TermuxBootstrap.TERMUX_APP_PACKAGE_MANAGER and TermuxBootstrap.TERMUX_APP_PACKAGE_VARIANT
        TermuxBootstrap.setTermuxPackageManagerAndVariant(BuildConfig.TERMUX_PACKAGE_VARIANT);

        // Init app wide SharedProperties loaded from termux.properties
        TermuxAppSharedProperties properties = TermuxAppSharedProperties.init(context);

        // Init app wide shell manager
        TermuxShellManager shellManager = TermuxShellManager.init(context);

        // Set NightMode.APP_NIGHT_MODE
        TermuxThemeUtils.setAppNightMode(properties.getNightMode());

        // Check and create termux files directory. If failed to access it like in case of secondary
        // user or external sd card installation, then don't run files directory related code
        Error error = TermuxFileUtils.isTermuxFilesDirectoryAccessible(this, true, true);
        boolean isTermuxFilesDirectoryAccessible = error == null;
        if (isTermuxFilesDirectoryAccessible) {
            Logger.logInfo(LOG_TAG, "Termux files directory is accessible");

            migrateLegacyTerminalFeaturePreferences(context, properties);

            error = TermuxFileUtils.isAppsTermuxAppDirectoryAccessible(true, true);
            if (error != null) {
                Logger.logErrorExtended(LOG_TAG, "Create apps/termux-app directory failed\n" + error);
                return;
            }

            // Setup termux-am-socket server
            TermuxAmSocketServer.setupTermuxAmSocketServer(context);
        } else {
            Logger.logErrorExtended(LOG_TAG, "Termux files directory is not accessible\n" + error);
        }

        // Init TermuxShellEnvironment constants and caches after everything has been setup including termux-am-socket server
        TermuxShellEnvironment.init(this);

        if (isTermuxFilesDirectoryAccessible) {
            TermuxShellEnvironment.writeEnvironmentToFile(this);
        }
    }

    /** Move previous SharedPreferences-only terminal feature toggles into `termux.properties` once. */
    static void migrateLegacyTerminalFeaturePreferences(Context context, TermuxSharedProperties properties) {
        migrateLegacyTerminalFeaturePreferences(context, properties,
            TermuxConstants.TERMUX_PROPERTIES_PRIMARY_FILE);
    }

    static void migrateLegacyTerminalFeaturePreferences(Context context, TermuxSharedProperties properties,
                                                        File primaryPropertiesFile) {
        if (context == null || properties == null) return;
        SharedPreferences legacy = SharedPreferenceUtils.getPrivateSharedPreferences(context,
            TermuxConstants.TERMUX_DEFAULT_PREFERENCES_FILE_BASENAME_WITHOUT_EXTENSION);
        String[] legacyKeys = {
            TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_NOTIFICATIONS,
            TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_READS,
            TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_WRITES
        };
        String[] propertyKeys = {
            TermuxPropertyConstants.KEY_TERMINAL_NOTIFICATIONS,
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_READS,
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES
        };

        Properties existing = properties.getProperties(true);
        TermuxPropertiesFile writer = null;
        boolean writerResolved = false;
        boolean wroteProperty = false;
        SharedPreferences.Editor clearLegacy = null;
        for (int i = 0; i < legacyKeys.length; i++) {
            if (!legacy.contains(legacyKeys[i])) continue;
            boolean enabled = SharedPreferenceUtils.getBoolean(legacy, legacyKeys[i], false);
            boolean propertySet = existing != null && existing.getProperty(propertyKeys[i]) != null;
            if (enabled && !propertySet) {
                if (!writerResolved) {
                    writerResolved = true;
                    writer = resolveMigrationWriter(properties, primaryPropertiesFile);
                }
                if (writer == null) continue;
                if (!writer.setProperty(propertyKeys[i], "true")) {
                    Logger.logError(LOG_TAG, "Failed to migrate legacy \"" + legacyKeys[i] + "\" to termux.properties");
                    continue;
                }
                wroteProperty = true;
            }
            if (clearLegacy == null) clearLegacy = legacy.edit();
            clearLegacy.remove(legacyKeys[i]);
        }
        if (wroteProperty) properties.loadTermuxPropertiesFromDisk();
        if (clearLegacy != null) clearLegacy.apply();
    }

    private static TermuxPropertiesFile resolveMigrationWriter(TermuxSharedProperties properties,
                                                               File primaryPropertiesFile) {
        File file = properties.getPropertiesFile();
        if (file != null) return new TermuxPropertiesFile(file);
        if (primaryPropertiesFile == null) return null;

        String primaryPath = primaryPropertiesFile.getPath();
        // File.exists() is false for dangling symlinks, so check the type before treating the
        // primary path as missing. Existing symlinks, directories and unreadable files are left
        // untouched so the legacy key can be retried later.
        if (!primaryPropertiesFile.exists()
            && FileUtils.getFileType(primaryPath, false) != FileType.SYMLINK)
            return new TermuxPropertiesFile(primaryPropertiesFile);

        Logger.logError(LOG_TAG, "Not migrating legacy terminal feature preferences: \""
            + primaryPath + "\" exists but is not a readable regular file");
        return null;
    }

    public static void setLogConfig(Context context) {
        Logger.setDefaultLogTag(TermuxConstants.TERMUX_APP_NAME);

        // Load the log level from shared preferences and set it to the {@link Logger.CURRENT_LOG_LEVEL}
        TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(context);
        if (preferences == null) return;
        preferences.setLogLevel(null, preferences.getLogLevel());
    }

}
