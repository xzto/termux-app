package com.termux.terminal;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * Loads named Termux color theme files from {@code ~/.termux/themes/} and selects the light or
 * dark theme for the current app mode. Names are restricted to plain file names in that directory
 * and file sizes are bounded before parsing.
 */
public final class TerminalTheme {

    public static final String THEME_FILE_EXTENSION = ".properties";
    public static final int MAX_THEME_NAME_LENGTH = 64;
    /** Official Catppuccin themes are under 1 KiB; anything larger is not a Termux color file. */
    public static final int MAX_THEME_FILE_BYTES = 16 * 1024;

    private TerminalTheme() {}

    /** Returns true for a non-empty theme name that safely resolves inside the themes directory. */
    public static boolean isValidThemeName(String rawName) {
        return rawName != null && resolveFileName(rawName.trim()) != null;
    }

    /**
     * Resolve a theme name to a regular, bounded file directly inside {@code themesDir}.
     * Returns null for unset, malformed, traversal, URI-like or missing/unreadable themes.
     */
    public static File resolveThemeFile(File themesDir, String rawName) {
        if (themesDir == null || rawName == null) return null;
        String fileName = resolveFileName(rawName.trim());
        if (fileName == null) return null;
        try {
            File canonicalDir = themesDir.getCanonicalFile();
            if (!canonicalDir.isDirectory()) return null;
            File candidate = new File(canonicalDir, fileName).getCanonicalFile();
            String dirPrefix = canonicalDir.getPath();
            if (!dirPrefix.endsWith(File.separator)) dirPrefix += File.separator;
            if (!candidate.getPath().startsWith(dirPrefix)) return null;
            if (!candidate.isFile() || !candidate.canRead()) return null;
            long length = candidate.length();
            if (length < 0 || length > MAX_THEME_FILE_BYTES) return null;
            return candidate;
        } catch (IOException e) {
            return null;
        }
    }

    /** Load a named theme from {@code themesDir}; returns null when unset, invalid or unreadable. */
    public static int[] loadThemeColors(File themesDir, String rawName) {
        File file = resolveThemeFile(themesDir, rawName);
        return file == null ? null : loadColorsFile(file);
    }

    /**
     * Load a Termux colors.properties file with a bounded read; returns null when missing or
     * invalid, leaving the caller to fall back without mutating the current palette.
     */
    public static int[] loadColorsFile(File file) {
        if (file == null || !file.isFile()) return null;
        long length = file.length();
        if (length < 0 || length > MAX_THEME_FILE_BYTES) return null;
        byte[] bytes = readBounded(file);
        if (bytes == null) return null;
        Properties props = new Properties();
        try {
            props.load(new ByteArrayInputStream(bytes));
            return TerminalColorScheme.parseColors(props);
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Select the dark or light theme and fall back to the legacy colors.properties and then the
     * built-in default palette. Missing or invalid theme files never keep a stale palette.
     */
    public static int[] selectColors(File themesDir, String lightTheme, String darkTheme,
                                     boolean dark, File fallbackColorsFile) {
        int[] colors = loadThemeColors(themesDir, dark ? darkTheme : lightTheme);
        if (colors != null) return colors;
        if (fallbackColorsFile != null) {
            colors = loadColorsFile(fallbackColorsFile);
            if (colors != null) return colors;
        }
        return TerminalColorScheme.defaultColors();
    }

    private static String resolveFileName(String trimmed) {
        if (trimmed.isEmpty() || trimmed.length() > MAX_THEME_NAME_LENGTH) return null;
        String stem = trimmed.endsWith(THEME_FILE_EXTENSION)
            ? trimmed.substring(0, trimmed.length() - THEME_FILE_EXTENSION.length())
            : trimmed;
        if (stem.isEmpty()) return null;
        char first = stem.charAt(0);
        if (!isAlphaNumeric(first)) return null;
        for (int i = 0; i < stem.length(); i++) {
            char c = stem.charAt(i);
            if (!isAlphaNumeric(c) && c != '.' && c != '_' && c != '-') return null;
        }
        if (stem.contains("..")) return null;
        String fileName = stem + THEME_FILE_EXTENSION;
        return fileName.length() > MAX_THEME_NAME_LENGTH ? null : fileName;
    }

    private static boolean isAlphaNumeric(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    private static byte[] readBounded(File file) {
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > MAX_THEME_FILE_BYTES) return null;
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

}
