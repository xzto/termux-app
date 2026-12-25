package com.termux.app.terminal.io;

import com.termux.terminal.TextStyle;

/**
 * Derives extra-key and toolbar text-input colors from a terminal palette. Idle buttons use the
 * terminal background/foreground, active buttons use the cursor color with a readable label,
 * text input uses the same background/foreground/cursor with readable hint and selection colors,
 * and the bar border uses the foreground with alpha.
 * Accepted palettes guarantee at least 4.5:1 for normal, hint and selected text, at least 3:1 for
 * cursor, focus border, selection handles and active-button backgrounds, and at least 1.5:1 for
 * selection backgrounds (3:1 when the base foreground/background contrast is at least 13.5:1).
 * Foreground/background pairs below 7:1 use high-contrast black/white text so selected text and
 * selection visibility stay achievable; pairs below 1.5:1 fall back to the app theme.
 */
public final class ExtraKeysThemeColors {

    private static final double MIN_PALETTE_CONTRAST = 1.5;
    private static final double MIN_TEXT_CONTRAST = 4.5;
    private static final double MIN_NON_TEXT_CONTRAST = 3.0;
    // 4.5 * 1.5 plus an 8-bit quantization margin so the 1.5:1 selection floor stays achievable.
    private static final double MIN_PALETTE_TEXT_CONTRAST = 7.0;

    public final int textColor;
    public final int activeTextColor;
    public final int backgroundColor;
    public final int activeBackgroundColor;
    public final int borderColor;
    public final int cursorColor;
    public final int focusedBorderColor;
    public final int hintColor;
    public final int selectionColor;

    private ExtraKeysThemeColors(int textColor, int activeTextColor, int backgroundColor,
                                 int activeBackgroundColor, int borderColor, int cursorColor,
                                 int focusedBorderColor, int hintColor, int selectionColor) {
        this.textColor = textColor;
        this.activeTextColor = activeTextColor;
        this.backgroundColor = backgroundColor;
        this.activeBackgroundColor = activeBackgroundColor;
        this.borderColor = borderColor;
        this.cursorColor = cursorColor;
        this.focusedBorderColor = focusedBorderColor;
        this.hintColor = hintColor;
        this.selectionColor = selectionColor;
    }

    /** Returns colors for a valid palette, or null when the palette must fall back to the app theme. */
    public static ExtraKeysThemeColors fromPalette(int[] palette) {
        if (!isValidPalette(palette)) return null;

        int background = palette[TextStyle.COLOR_INDEX_BACKGROUND];
        int foreground = palette[TextStyle.COLOR_INDEX_FOREGROUND];
        double baseContrast = contrastRatio(foreground, background);
        if (baseContrast < MIN_PALETTE_CONTRAST) return null;

        int textColor = baseContrast >= MIN_PALETTE_TEXT_CONTRAST
            ? foreground : chooseReadableText(background);
        int cursor = palette[TextStyle.COLOR_INDEX_CURSOR];
        int cursorColor = isValidColor(cursor)
            && contrastRatio(cursor, background) >= MIN_NON_TEXT_CONTRAST
            ? cursor : textColor;
        int activeBackground = cursorColor;
        int activeText = chooseReadableText(activeBackground);
        int border = (textColor & 0x00FFFFFF) | 0x80000000;
        int hint = chooseHintColor(textColor, background);
        int selection = chooseSelectionColor(textColor, background, cursorColor);
        return new ExtraKeysThemeColors(textColor, activeText, background, activeBackground, border,
            cursorColor, cursorColor, hint, selection);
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

    /** Subdues the text toward the background while keeping at least 4.5:1 hint contrast. */
    private static int chooseHintColor(int foreground, int background) {
        for (int percent = 65; percent < 100; percent += 5) {
            int candidate = blend(foreground, background, percent);
            if (contrastRatio(candidate, background) >= MIN_TEXT_CONTRAST)
                return candidate;
        }
        return foreground;
    }

    /**
     * Tints the background toward the cursor color while keeping selected text at least 4.5:1 and
     * preferring a 3:1 selection background; falls back to 1.5:1 when the base palette cannot
     * provide both.
     */
    private static int chooseSelectionColor(int foreground, int background, int accent) {
        int fallback = background;
        double fallbackContrast = 0;
        for (int percent = 100; percent >= 1; percent--) {
            for (int base : new int[]{accent, 0xFF000000, 0xFFFFFFFF}) {
                int candidate = blend(base, background, percent);
                if (contrastRatio(foreground, candidate) < MIN_TEXT_CONTRAST) continue;
                double contrast = contrastRatio(candidate, background);
                if (contrast >= MIN_NON_TEXT_CONTRAST) return candidate;
                if (contrast > fallbackContrast) {
                    fallback = candidate;
                    fallbackContrast = contrast;
                }
            }
        }
        return fallback;
    }

    private static int blend(int foreground, int background, int alphaPercent) {
        double alpha = alphaPercent / 100.0;
        int red = blendChannel((foreground >> 16) & 0xFF, (background >> 16) & 0xFF, alpha);
        int green = blendChannel((foreground >> 8) & 0xFF, (background >> 8) & 0xFF, alpha);
        int blue = blendChannel(foreground & 0xFF, background & 0xFF, alpha);
        return 0xFF000000 | (red << 16) | (green << 8) | blue;
    }

    private static int blendChannel(int foreground, int background, double alpha) {
        return (int) Math.round(foreground * alpha + background * (1 - alpha));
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
