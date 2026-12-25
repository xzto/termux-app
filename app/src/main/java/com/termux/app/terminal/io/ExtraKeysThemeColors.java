package com.termux.app.terminal.io;

import com.termux.terminal.TextStyle;

/**
 * Derives extra-key colors from a terminal palette. Idle buttons use the terminal
 * background/foreground, active buttons use the cursor color with a readable label,
 * and the bar border uses the foreground with alpha.
 */
public final class ExtraKeysThemeColors {

    public final int textColor;
    public final int activeTextColor;
    public final int backgroundColor;
    public final int activeBackgroundColor;
    public final int borderColor;

    private ExtraKeysThemeColors(int textColor, int activeTextColor, int backgroundColor,
                                 int activeBackgroundColor, int borderColor) {
        this.textColor = textColor;
        this.activeTextColor = activeTextColor;
        this.backgroundColor = backgroundColor;
        this.activeBackgroundColor = activeBackgroundColor;
        this.borderColor = borderColor;
    }

    /** Returns colors for a valid palette, or null when the palette must fall back to the app theme. */
    public static ExtraKeysThemeColors fromPalette(int[] palette) {
        if (!isValidPalette(palette)) return null;

        int background = palette[TextStyle.COLOR_INDEX_BACKGROUND];
        int foreground = palette[TextStyle.COLOR_INDEX_FOREGROUND];
        if (contrastRatio(foreground, background) < 1.5) return null;

        int cursor = palette[TextStyle.COLOR_INDEX_CURSOR];
        int activeBackground = isValidColor(cursor) && contrastRatio(cursor, background) >= 1.5
            ? cursor : foreground;
        int activeText = chooseReadableText(activeBackground);
        int border = (foreground & 0x00FFFFFF) | 0x80000000;
        return new ExtraKeysThemeColors(foreground, activeText, background, activeBackground, border);
    }

    public static boolean isValidPalette(int[] palette) {
        if (palette == null || palette.length < TextStyle.NUM_INDEXED_COLORS) return false;
        return isValidColor(palette[TextStyle.COLOR_INDEX_FOREGROUND])
            && isValidColor(palette[TextStyle.COLOR_INDEX_BACKGROUND]);
    }

    private static boolean isValidColor(int color) {
        return (color >>> 24) == 0xFF;
    }

    /** Picks black or white, whichever has the higher WCAG contrast against {@code background}. */
    public static int chooseReadableText(int background) {
        return contrastRatio(0xFF000000, background) >= contrastRatio(0xFFFFFFFF, background)
            ? 0xFF000000 : 0xFFFFFFFF;
    }

    public static double contrastRatio(int first, int second) {
        double firstLuminance = relativeLuminance(first);
        double secondLuminance = relativeLuminance(second);
        double lighter = Math.max(firstLuminance, secondLuminance);
        double darker = Math.min(firstLuminance, secondLuminance);
        return (lighter + 0.05) / (darker + 0.05);
    }

    private static double relativeLuminance(int color) {
        double red = linearize((color >> 16) & 0xFF);
        double green = linearize((color >> 8) & 0xFF);
        double blue = linearize(color & 0xFF);
        return 0.2126 * red + 0.7152 * green + 0.0722 * blue;
    }

    private static double linearize(int channel) {
        double value = channel / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }

}
