package com.termux.app.fragments.settings.termux;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.shared.termux.settings.properties.TermuxPropertiesFile;
import com.termux.terminal.ConfigFilePolicy;
import com.termux.terminal.TerminalTheme;

import java.io.File;
import java.util.List;

/** Settings-side access to the theme keys stored in {@code ~/.termux/colors.properties}. */
public final class TerminalThemeStore {

    private final File mThemesDir;
    private final File mColorsPropertiesFile;
    private final File mAllowedRoot;

    public TerminalThemeStore(@NonNull File themesDir, @NonNull File colorsPropertiesFile) {
        this(themesDir, colorsPropertiesFile, null);
    }

    public TerminalThemeStore(@NonNull File themesDir, @NonNull File colorsPropertiesFile,
                              @Nullable File allowedRoot) {
        mThemesDir = themesDir;
        mColorsPropertiesFile = colorsPropertiesFile;
        mAllowedRoot = allowedRoot;
    }

    @NonNull
    public List<TerminalTheme.ThemeInfo> listForMode(@NonNull TerminalTheme.Mode mode) {
        return TerminalTheme.listThemesForMode(mThemesDir, mode, mAllowedRoot);
    }

    @Nullable
    public TerminalTheme.ColorsPropertiesMetadata readMetadata() {
        return TerminalTheme.readColorsPropertiesMetadata(mColorsPropertiesFile, mAllowedRoot);
    }

    /** Update or remove a theme key in place, preserving concrete entries and unrelated keys. */
    public boolean selectTheme(@NonNull String key, @Nullable String themeName) {
        if (!TerminalTheme.PROPERTY_THEME_LIGHT.equals(key)
            && !TerminalTheme.PROPERTY_THEME_DARK.equals(key)) {
            return false;
        }
        String normalized = themeName == null ? "" : themeName.trim();
        if (!normalized.isEmpty() && !TerminalTheme.isBuiltinThemeName(normalized)
            && !TerminalTheme.isValidThemeName(normalized)) {
            return false;
        }
        File target = ConfigFilePolicy.resolveAllowedFile(mColorsPropertiesFile, mAllowedRoot);
        if (target == null) {
            if (mColorsPropertiesFile.exists() || hasDirectoryEntry(mColorsPropertiesFile)) return false;
            target = ConfigFilePolicy.resolveAllowedCreateFile(mColorsPropertiesFile, mAllowedRoot);
            if (target == null) return false;
        }
        long length = target.length();
        if (length < 0 || length > TerminalTheme.MAX_THEME_FILE_BYTES) return false;
        TermuxPropertiesFile file = new TermuxPropertiesFile(target);
        if (normalized.isEmpty()) return file.removeProperty(key);
        return file.setProperty(key, normalized);
    }

    /** Catches dangling symlinks and other directory entries that {@link File#exists()} misses. */
    private static boolean hasDirectoryEntry(@NonNull File file) {
        File parent = file.getParentFile();
        String name = file.getName();
        if (parent == null || name.isEmpty()) return false;
        String[] entries = parent.list();
        if (entries == null) return false;
        for (String entry : entries) {
            if (name.equals(entry)) return true;
        }
        return false;
    }

}
