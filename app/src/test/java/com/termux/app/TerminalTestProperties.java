package com.termux.app;

import android.content.Context;

import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertiesFile;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties;

import java.io.File;
import java.lang.reflect.Field;
import java.util.Collections;

/** Installs a temporary `termux.properties` file as the app-wide properties instance for tests. */
public final class TerminalTestProperties {

    private static TermuxAppSharedProperties sPrevious;

    private TerminalTestProperties() {}

    public static TermuxAppSharedProperties install(Context context) throws Exception {
        File file = File.createTempFile("termux-properties-test", ".properties");
        file.deleteOnExit();
        return install(context, file);
    }

    public static TermuxAppSharedProperties install(Context context, File file) throws Exception {
        if (!file.exists() && !file.createNewFile()) throw new IllegalStateException("Cannot create " + file);
        Field instance = TermuxAppSharedProperties.class.getDeclaredField("properties");
        instance.setAccessible(true);
        sPrevious = (TermuxAppSharedProperties) instance.get(null);
        instance.set(null, null);

        TermuxAppSharedProperties properties = TermuxAppSharedProperties.init(context);
        setPropertiesFile(properties, file);
        return properties;
    }

    public static void setPropertiesFile(TermuxAppSharedProperties properties, File file) throws Exception {
        Field paths = TermuxSharedProperties.class.getDeclaredField("mPropertiesFilePaths");
        paths.setAccessible(true);
        paths.set(properties, Collections.singletonList(file.getAbsolutePath()));
        properties.loadTermuxPropertiesFromDisk();
    }

    public static void setProperty(TermuxAppSharedProperties properties, String key, String value) {
        if (!new TermuxPropertiesFile(properties.getPropertiesFile()).setProperty(key, value)) {
            throw new IllegalStateException("Failed to set " + key);
        }
        properties.loadTermuxPropertiesFromDisk();
    }

    public static void restore() throws Exception {
        Field instance = TermuxAppSharedProperties.class.getDeclaredField("properties");
        instance.setAccessible(true);
        instance.set(null, sPrevious);
        sPrevious = null;
    }

}
