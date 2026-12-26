package com.termux.terminal;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * Loads Termux color files ({@code ~/.termux/colors.properties} and named theme files in
 * {@code ~/.termux/themes/}), resolves the active light/dark palette and exposes settings-facing
 * theme metadata. Names are restricted to plain file names in the themes directory; symlinked
 * targets are allowed only inside an explicitly provided allowed root. All reads are bounded.
 */
public final class TerminalTheme {

    public static final String THEME_FILE_EXTENSION = ".properties";
    public static final int MAX_THEME_NAME_LENGTH = 64;
    /** Official Catppuccin themes are under 1 KiB; anything larger is not a Termux color file. */
    public static final int MAX_THEME_FILE_BYTES = 16 * 1024;

    public static final String BUILTIN_LIGHT = "builtin-light";
    public static final String BUILTIN_DARK = "builtin-dark";

    public static final String PROPERTY_MODE = "mode";
    public static final String PROPERTY_SELECTION = "selection";
    public static final String PROPERTY_THEME_LIGHT = "theme-light";
    public static final String PROPERTY_THEME_DARK = "theme-dark";

    private TerminalTheme() {}

    /** Palette mode used for builtin base selection. */
    public enum Mode {
        LIGHT,
        DARK
    }

    /** Resolved palette plus warnings for the caller to surface and log. */
    public static final class Resolution {
        public final int[] colors;
        /** Effective palette mode used for the builtin base, not necessarily the terminal slot mode. */
        public final Mode mode;
        /** True when a theme key referenced a theme or builtin whose mode differs from its slot. */
        public final boolean modeMismatch;
        /** True when colors.properties had both theme keys and loose concrete color entries. */
        public final boolean themeKeysWithLooseColors;
        public final List<String> warnings;

        private Resolution(int[] colors, Mode mode, boolean modeMismatch,
                           boolean themeKeysWithLooseColors, List<String> warnings) {
            this.colors = colors;
            this.mode = mode;
            this.modeMismatch = modeMismatch;
            this.themeKeysWithLooseColors = themeKeysWithLooseColors;
            this.warnings = Collections.unmodifiableList(new ArrayList<>(warnings));
        }

        public boolean hasWarnings() {
            return !warnings.isEmpty();
        }
    }

    /** One selectable theme from {@link #listThemes(File)}. */
    public static final class ThemeInfo {
        public final String name;
        /** Null for legacy unmarked theme files; builtins always have a mode. */
        public final Mode declaredMode;
        public final boolean builtin;

        private ThemeInfo(String name, Mode declaredMode, boolean builtin) {
            this.name = name;
            this.declaredMode = declaredMode;
            this.builtin = builtin;
        }
    }

    /** Read-only view of the settings-relevant keys in a colors.properties file. */
    public static final class ColorsPropertiesMetadata {
        public final String themeLight;
        public final String themeDark;
        public final Mode declaredMode;
        public final boolean hasLooseColors;
        public final boolean hasThemeKeys;
        public final boolean themeKeysWithLooseColors;

        private ColorsPropertiesMetadata(String themeLight, String themeDark, Mode declaredMode,
                                         boolean hasLooseColors, boolean hasThemeKeys,
                                         boolean themeKeysWithLooseColors) {
            this.themeLight = themeLight;
            this.themeDark = themeDark;
            this.declaredMode = declaredMode;
            this.hasLooseColors = hasLooseColors;
            this.hasThemeKeys = hasThemeKeys;
            this.themeKeysWithLooseColors = themeKeysWithLooseColors;
        }
    }

    /** Validated sparse view of a color properties file. */
    static final class ParsedFile {
        final int[] explicit = new int[TextStyle.NUM_INDEXED_COLORS];
        Mode declaredMode;
        boolean hasCursor;
        boolean hasSelection;
        boolean hasBackground;
        boolean hasLooseColors;
        boolean hasThemeLight;
        boolean hasThemeDark;
        String themeLight;
        String themeDark;
    }

    private static final class ResolvedTheme {
        final int[] colors;
        final Mode mode;
        final boolean mismatch;

        ResolvedTheme(int[] colors, Mode mode, boolean mismatch) {
            this.colors = colors;
            this.mode = mode;
            this.mismatch = mismatch;
        }
    }

    /** Returns true for a non-empty theme name that safely resolves inside the themes directory. */
    public static boolean isValidThemeName(String rawName) {
        return rawName != null && resolveFileName(rawName.trim()) != null;
    }

    /** Returns true for the reserved builtin theme names. */
    public static boolean isBuiltinThemeName(String rawName) {
        if (rawName == null) return false;
        String trimmed = rawName.trim();
        return BUILTIN_LIGHT.equals(trimmed) || BUILTIN_DARK.equals(trimmed);
    }

    /**
     * Resolve a theme name to a regular, bounded file directly inside {@code themesDir}.
     * Returns null for unset, malformed, traversal, URI-like, reserved builtin or
     * missing/unreadable themes.
     */
    public static File resolveThemeFile(File themesDir, String rawName) {
        return resolveThemeFile(themesDir, rawName, null);
    }

    /**
     * Resolve a theme name like {@link #resolveThemeFile(File, String)}, additionally allowing a
     * symlinked theme file whose canonical target stays inside {@code allowedRoot} (for example
     * the Termux home directory for dotfiles). A null root keeps strict themes-directory
     * containment; when the root canonicalizes, containment is against the root only so a
     * symlinked themes directory cannot escape it.
     */
    public static File resolveThemeFile(File themesDir, String rawName, File allowedRoot) {
        if (themesDir == null || rawName == null) return null;
        String trimmed = rawName.trim();
        if (isBuiltinThemeName(trimmed)) return null;
        String fileName = resolveFileName(trimmed);
        if (fileName == null) return null;
        try {
            File canonicalDir = themesDir.getCanonicalFile();
            if (!canonicalDir.isDirectory()) return null;
            File candidate = new File(canonicalDir, fileName).getCanonicalFile();
            File canonicalRoot = ConfigFilePolicy.canonicalRoot(allowedRoot);
            if (canonicalRoot == null) {
                if (!ConfigFilePolicy.isInside(candidate, canonicalDir)) return null;
            } else if (!ConfigFilePolicy.isInside(candidate, canonicalRoot)) {
                return null;
            }
            if (!candidate.isFile() || !candidate.canRead()) return null;
            long length = candidate.length();
            if (length < 0 || length > MAX_THEME_FILE_BYTES) return null;
            return candidate;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Resolve the terminal palette from {@code colorsPropertiesFile} and named theme files.
     *
     * @param terminalDark resolved terminal light/dark mode passed by the app layer
     */
    public static Resolution resolve(File themesDir, File colorsPropertiesFile, boolean terminalDark) {
        return resolve(themesDir, colorsPropertiesFile, terminalDark, null);
    }

    /**
     * Resolve the terminal palette like {@link #resolve(File, File, boolean)} with an allowed
     * symlink target root; see {@link #resolveThemeFile(File, String, File)}.
     */
    public static Resolution resolve(File themesDir, File colorsPropertiesFile, boolean terminalDark,
                                     File allowedRoot) {
        List<String> warnings = new ArrayList<>();
        Mode terminalMode = terminalDark ? Mode.DARK : Mode.LIGHT;
        ParsedFile root = readParsedFile(
            ConfigFilePolicy.resolveAllowedFile(colorsPropertiesFile, allowedRoot));
        if (root == null) {
            return new Resolution(TerminalColorScheme.builtinColors(terminalDark), terminalMode,
                false, false, warnings);
        }

        boolean hasThemeKeys = root.hasThemeLight || root.hasThemeDark;
        if (hasThemeKeys) {
            boolean coexistence = root.hasLooseColors;
            if (coexistence) {
                String message = "colors.properties combines theme keys with loose color entries; "
                    + "loose entries are only used when the selected theme is missing or invalid";
                warnings.add(message);
            }

            String selectedName = terminalDark ? root.themeDark : root.themeLight;
            ResolvedTheme theme = resolveSelectedTheme(themesDir, allowedRoot, selectedName,
                terminalMode, warnings);
            if (theme != null) {
                return new Resolution(theme.colors, theme.mode, theme.mismatch, coexistence, warnings);
            }
            if (root.hasLooseColors) {
                Mode mode = concreteMode(root, terminalDark);
                return new Resolution(buildColors(root, mode), mode, false, coexistence, warnings);
            }
            return new Resolution(TerminalColorScheme.builtinColors(terminalDark), terminalMode,
                false, coexistence, warnings);
        }

        if (root.hasLooseColors) {
            Mode mode = concreteMode(root, terminalDark);
            return new Resolution(buildColors(root, mode), mode, false, false, warnings);
        }

        // Missing, empty or comment-only colors.properties is an explicit reset to the builtin.
        return new Resolution(TerminalColorScheme.builtinColors(terminalDark), terminalMode,
            false, false, warnings);
    }

    /** List selectable themes: safe, bounded, parseable files in themesDir plus both builtins. */
    public static List<ThemeInfo> listThemes(File themesDir) {
        return listThemes(themesDir, null);
    }

    /** List selectable themes with an allowed symlink target root. */
    public static List<ThemeInfo> listThemes(File themesDir, File allowedRoot) {
        List<ThemeInfo> files = new ArrayList<>();
        if (themesDir != null && themesDir.isDirectory()) {
            File[] children = themesDir.listFiles();
            if (children != null) {
                for (File child : children) {
                    String fileName = child.getName();
                    if (!fileName.endsWith(THEME_FILE_EXTENSION)) continue;
                    String name = fileName.substring(0,
                        fileName.length() - THEME_FILE_EXTENSION.length());
                    if (isBuiltinThemeName(name)) continue;
                    File file = resolveThemeFile(themesDir, name, allowedRoot);
                    if (file == null) continue;
                    ParsedFile parsed = readParsedFile(file);
                    if (parsed == null) continue;
                    files.add(new ThemeInfo(name, parsed.declaredMode, false));
                }
            }
        }
        Collections.sort(files, new Comparator<ThemeInfo>() {
            @Override
            public int compare(ThemeInfo first, ThemeInfo second) {
                return first.name.compareToIgnoreCase(second.name);
            }
        });

        List<ThemeInfo> themes = new ArrayList<>();
        themes.add(new ThemeInfo(BUILTIN_DARK, Mode.DARK, true));
        themes.add(new ThemeInfo(BUILTIN_LIGHT, Mode.LIGHT, true));
        themes.addAll(files);
        return Collections.unmodifiableList(themes);
    }

    /** List themes valid for a light/dark picker; unmarked legacy files appear in both. */
    public static List<ThemeInfo> listThemesForMode(File themesDir, Mode mode) {
        return listThemesForMode(themesDir, mode, null);
    }

    /** List themes for a picker with an allowed symlink target root. */
    public static List<ThemeInfo> listThemesForMode(File themesDir, Mode mode, File allowedRoot) {
        if (mode == null) return Collections.emptyList();
        List<ThemeInfo> filtered = new ArrayList<>();
        for (ThemeInfo info : listThemes(themesDir, allowedRoot)) {
            if (info.declaredMode == null || info.declaredMode == mode) filtered.add(info);
        }
        return Collections.unmodifiableList(filtered);
    }

    /**
     * Read settings metadata from colors.properties. Returns null when the file is missing,
     * oversized, unreadable or invalid.
     */
    public static ColorsPropertiesMetadata readColorsPropertiesMetadata(File colorsPropertiesFile) {
        return readColorsPropertiesMetadata(colorsPropertiesFile, null);
    }

    /** Read settings metadata from colors.properties with an allowed symlink target root. */
    public static ColorsPropertiesMetadata readColorsPropertiesMetadata(File colorsPropertiesFile,
                                                                        File allowedRoot) {
        ParsedFile parsed = readParsedFile(
            ConfigFilePolicy.resolveAllowedFile(colorsPropertiesFile, allowedRoot));
        if (parsed == null) return null;
        boolean hasThemeKeys = parsed.hasThemeLight || parsed.hasThemeDark;
        return new ColorsPropertiesMetadata(
            parsed.hasThemeLight ? parsed.themeLight : null,
            parsed.hasThemeDark ? parsed.themeDark : null,
            parsed.declaredMode,
            parsed.hasLooseColors,
            hasThemeKeys,
            hasThemeKeys && parsed.hasLooseColors);
    }

    /** Load a named theme file using its declared mode, defaulting to dark when unmarked. */
    public static int[] loadThemeColors(File themesDir, String rawName) {
        return loadThemeColors(themesDir, rawName, null);
    }

    /** Load a named theme file with an allowed symlink target root. */
    public static int[] loadThemeColors(File themesDir, String rawName, File allowedRoot) {
        if (rawName == null) return null;
        String name = rawName.trim();
        if (isBuiltinThemeName(name)) {
            return TerminalColorScheme.builtinColors(BUILTIN_DARK.equals(name));
        }
        File file = resolveThemeFile(themesDir, name, allowedRoot);
        if (file == null) return null;
        ParsedFile parsed = readParsedFile(file);
        if (parsed == null) return null;
        Mode mode = parsed.declaredMode != null ? parsed.declaredMode : Mode.DARK;
        return buildColors(parsed, mode);
    }

    /**
     * Load a Termux colors.properties file with a bounded read; returns null when missing or
     * invalid, leaving the caller to fall back without mutating the current palette.
     */
    public static int[] loadColorsFile(File file) {
        return loadColorsFile(file, null);
    }

    /** Load a colors.properties file with an allowed symlink target root. */
    public static int[] loadColorsFile(File file, File allowedRoot) {
        ParsedFile parsed = readParsedFile(
            ConfigFilePolicy.resolveAllowedFile(file, allowedRoot));
        return parsed == null ? null : buildConcreteColors(parsed, true);
    }

    static ParsedFile parseProperties(Properties props) {
        ParsedFile parsed = new ParsedFile();
        for (Map.Entry<Object, Object> entry : props.entrySet()) {
            String key = (String) entry.getKey();
            String value = (String) entry.getValue();
            if ("foreground".equals(key)) {
                setExplicit(parsed, TextStyle.COLOR_INDEX_FOREGROUND, key, value);
            } else if ("background".equals(key)) {
                setExplicit(parsed, TextStyle.COLOR_INDEX_BACKGROUND, key, value);
                parsed.hasBackground = true;
            } else if ("cursor".equals(key)) {
                setExplicit(parsed, TextStyle.COLOR_INDEX_CURSOR, key, value);
                parsed.hasCursor = true;
            } else if (PROPERTY_SELECTION.equals(key)) {
                setExplicit(parsed, TextStyle.COLOR_INDEX_SELECTION, key, value);
                parsed.hasSelection = true;
            } else if (PROPERTY_MODE.equals(key)) {
                parsed.declaredMode = parseMode(value);
            } else if (PROPERTY_THEME_LIGHT.equals(key)) {
                parsed.hasThemeLight = true;
                parsed.themeLight = value == null ? "" : value.trim();
            } else if (PROPERTY_THEME_DARK.equals(key)) {
                parsed.hasThemeDark = true;
                parsed.themeDark = value == null ? "" : value.trim();
            } else if (key.startsWith("color")) {
                int colorIndex;
                try {
                    colorIndex = Integer.parseInt(key.substring(5));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Invalid property: '" + key + "'");
                }
                if (colorIndex < 0 || colorIndex > 255)
                    throw new IllegalArgumentException("Invalid property: '" + key + "'");
                setExplicit(parsed, colorIndex, key, value);
            } else {
                throw new IllegalArgumentException("Invalid property: '" + key + "'");
            }
        }
        return parsed;
    }

    static int[] buildConcreteColors(ParsedFile parsed, boolean terminalDark) {
        return buildColors(parsed, concreteMode(parsed, terminalDark));
    }

    private static int[] buildColors(ParsedFile parsed, Mode mode) {
        int[] colors = TerminalColorScheme.builtinColors(mode == Mode.DARK);
        for (int i = 0; i < parsed.explicit.length; i++) {
            if (parsed.explicit[i] != 0) colors[i] = parsed.explicit[i];
        }
        if (!parsed.hasCursor) TerminalColorScheme.setCursorColorForBackground(colors);
        if (!parsed.hasSelection) {
            colors[TextStyle.COLOR_INDEX_SELECTION] = TerminalColorScheme.deriveSelectionColor(
                colors[TextStyle.COLOR_INDEX_FOREGROUND],
                colors[TextStyle.COLOR_INDEX_BACKGROUND]);
        }
        return colors;
    }

    private static Mode concreteMode(ParsedFile parsed, boolean terminalDark) {
        if (parsed.declaredMode != null) return parsed.declaredMode;
        if (parsed.hasBackground && parsed.explicit[TextStyle.COLOR_INDEX_BACKGROUND] != 0) {
            int brightness = TerminalColors.getPerceivedBrightnessOfColor(
                parsed.explicit[TextStyle.COLOR_INDEX_BACKGROUND]);
            return brightness >= 130 ? Mode.LIGHT : Mode.DARK;
        }
        return terminalDark ? Mode.DARK : Mode.LIGHT;
    }

    private static ResolvedTheme resolveSelectedTheme(File themesDir, File allowedRoot,
                                                      String rawName, Mode slotMode,
                                                      List<String> warnings) {
        if (rawName == null) return null;
        String name = rawName.trim();
        if (name.isEmpty()) return null;

        if (isBuiltinThemeName(name)) {
            Mode builtinMode = BUILTIN_LIGHT.equals(name) ? Mode.LIGHT : Mode.DARK;
            boolean mismatch = builtinMode != slotMode;
            if (mismatch) addModeMismatchWarning(warnings, name, slotMode, builtinMode);
            return new ResolvedTheme(TerminalColorScheme.builtinColors(builtinMode == Mode.DARK),
                builtinMode, mismatch);
        }

        File file = resolveThemeFile(themesDir, name, allowedRoot);
        if (file == null) return null;
        ParsedFile parsed = readParsedFile(file);
        if (parsed == null) return null;

        Mode mode = parsed.declaredMode != null ? parsed.declaredMode : slotMode;
        boolean mismatch = parsed.declaredMode != null && parsed.declaredMode != slotMode;
        if (mismatch) addModeMismatchWarning(warnings, name, slotMode, mode);
        return new ResolvedTheme(buildColors(parsed, mode), mode, mismatch);
    }

    private static void addModeMismatchWarning(List<String> warnings, String name, Mode slotMode,
                                               Mode resolvedMode) {
        String message = "Theme '" + name + "' resolves to " + modeName(resolvedMode)
            + " mode but was selected for the " + modeName(slotMode) + " slot; using its own mode";
        warnings.add(message);
    }

    private static void setExplicit(ParsedFile parsed, int colorIndex, String key, String value) {
        int colorValue = TerminalColors.parse(value);
        if (colorValue == 0)
            throw new IllegalArgumentException("Property '" + key + "' has invalid color: '" + value + "'");
        parsed.explicit[colorIndex] = colorValue;
        parsed.hasLooseColors = true;
    }

    private static Mode parseMode(String value) {
        String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if ("light".equals(normalized)) return Mode.LIGHT;
        if ("dark".equals(normalized)) return Mode.DARK;
        throw new IllegalArgumentException("Property '" + PROPERTY_MODE + "' has invalid value: '" + value + "'");
    }

    private static String modeName(Mode mode) {
        return mode == Mode.LIGHT ? "light" : "dark";
    }

    private static ParsedFile readParsedFile(File file) {
        if (file == null || !file.isFile()) return null;
        long length = file.length();
        if (length < 0 || length > MAX_THEME_FILE_BYTES) return null;
        byte[] bytes = readBounded(file);
        if (bytes == null) return null;
        Properties props = new Properties();
        try {
            props.load(new ByteArrayInputStream(bytes));
            return parseProperties(props);
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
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
