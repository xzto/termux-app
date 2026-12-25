package com.termux.terminal;

import org.junit.Assert;
import org.junit.Test;

public class TerminalColorsTest {

    @Test
    public void contrastRatioUsesWcagRelativeLuminance() {
        Assert.assertEquals(0.0, TerminalColors.getRelativeLuminance(0xff000000), 0.0001);
        Assert.assertEquals(1.0, TerminalColors.getRelativeLuminance(0xffffffff), 0.0001);
        Assert.assertEquals(1.0, TerminalColors.getContrastRatio(0xff123456, 0xff123456), 0.0001);
        Assert.assertEquals(21.0, TerminalColors.getContrastRatio(0xffffffff, 0xff000000), 0.0001);
        Assert.assertEquals(21.0, TerminalColors.getContrastRatio(0xff000000, 0xffffffff), 0.0001);
        Assert.assertTrue(TerminalColors.getContrastRatio(0xff777777, 0xffffffff) < 4.5);
        Assert.assertTrue(TerminalColors.getContrastRatio(0xff1f1f1f, 0xffffffff) >= 4.5);
    }

    @Test
    public void blendsNeutralSelectionFromForegroundOverBackground() {
        Assert.assertEquals(0xff4d4d4d,
            TerminalColorScheme.deriveSelectionColor(0xffffffff, 0xff000000));
        Assert.assertEquals(0xffbcbcbc,
            TerminalColorScheme.deriveSelectionColor(0xff1f1f1f, 0xffffffff));
        Assert.assertEquals(0xffffb3b3,
            TerminalColorScheme.deriveSelectionColor(0xffff0000, 0xffffffff));
    }

    @Test
    public void resetsKeepSelectionAndOsc4IndexedOverrides() {
        int[] original = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        try {
            int[] scheme = TerminalColorScheme.builtinColors(true);
            scheme[1] = 0xff112233;
            scheme[TextStyle.COLOR_INDEX_SELECTION] = 0xff445566;
            TerminalColors.COLOR_SCHEME.setDefaultColors(scheme);

            TerminalColors colors = new TerminalColors();
            Assert.assertEquals(0xff112233, colors.mCurrentColors[1]);
            Assert.assertEquals(0xff445566, colors.mCurrentColors[TextStyle.COLOR_INDEX_SELECTION]);

            colors.tryParseColor(1, "#abcdef");
            Assert.assertEquals(0xffabcdef, colors.mCurrentColors[1]);
            colors.reset(1);
            Assert.assertEquals(0xff112233, colors.mCurrentColors[1]);

            colors.mCurrentColors[1] = 0xff010101;
            colors.mCurrentColors[TextStyle.COLOR_INDEX_SELECTION] = 0xff020202;
            colors.reset();
            Assert.assertEquals(0xff112233, colors.mCurrentColors[1]);
            Assert.assertEquals(0xff445566, colors.mCurrentColors[TextStyle.COLOR_INDEX_SELECTION]);
        } finally {
            TerminalColors.COLOR_SCHEME.setDefaultColors(original);
        }
    }

}
