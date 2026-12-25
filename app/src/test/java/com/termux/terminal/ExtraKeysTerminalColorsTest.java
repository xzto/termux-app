package com.termux.terminal;

import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.util.AttributeSet;
import android.widget.Button;

import com.google.android.material.button.MaterialButton;
import com.termux.app.TermuxActivity;
import com.termux.app.TerminalTestProperties;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.io.ExtraKeysThemeColors;
import com.termux.shared.termux.extrakeys.ExtraKeyButton;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.extrakeys.SpecialButton;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.view.TerminalView;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.json.JSONObject;

import java.lang.reflect.Field;

@RunWith(RobolectricTestRunner.class)
public class ExtraKeysTerminalColorsTest {

    private int[] mOriginalDefaults;

    @After
    public void restorePalette() {
        if (mOriginalDefaults != null) {
            TerminalColors.COLOR_SCHEME.setDefaultColors(mOriginalDefaults);
            mOriginalDefaults = null;
        }
    }

    private static int[] palette(int foreground, int background, int cursor) {
        int[] colors = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        colors[TextStyle.COLOR_INDEX_FOREGROUND] = foreground;
        colors[TextStyle.COLOR_INDEX_BACKGROUND] = background;
        colors[TextStyle.COLOR_INDEX_CURSOR] = cursor;
        return colors;
    }

    @Test
    public void idlesUseTerminalColorsAndActiveColorsHaveReadableContrast() {
        ExtraKeysThemeColors dark = ExtraKeysThemeColors.fromPalette(
            palette(0xFFCDD6F4, 0xFF1E1E2E, 0xFFF5E0DC));
        Assert.assertNotNull(dark);
        Assert.assertEquals(0xFFCDD6F4, dark.textColor);
        Assert.assertEquals(0xFF1E1E2E, dark.backgroundColor);
        Assert.assertEquals(0xFFF5E0DC, dark.activeBackgroundColor);
        Assert.assertTrue(ExtraKeysThemeColors.contrastRatio(dark.activeTextColor, dark.activeBackgroundColor) >= 4.5);

        ExtraKeysThemeColors light = ExtraKeysThemeColors.fromPalette(
            palette(0xFF4C4F69, 0xFFEFF1F5, 0xFF000000));
        Assert.assertNotNull(light);
        Assert.assertEquals(0xFF4C4F69, light.textColor);
        Assert.assertEquals(0xFFEFF1F5, light.backgroundColor);
        Assert.assertEquals(0xFF000000, light.activeBackgroundColor);
        Assert.assertEquals(0xFFFFFFFF, light.activeTextColor);
        Assert.assertTrue(ExtraKeysThemeColors.contrastRatio(light.activeTextColor, light.activeBackgroundColor) >= 4.5);
    }

    @Test
    public void invalidPaletteFallsBackToThemeColors() {
        Assert.assertNull(ExtraKeysThemeColors.fromPalette(null));
        Assert.assertNull(ExtraKeysThemeColors.fromPalette(new int[0]));
        int[] transparent = palette(0x00FFFFFF, 0xFF000000, 0xFFFFFFFF);
        Assert.assertNull(ExtraKeysThemeColors.fromPalette(transparent));
        int[] same = palette(0xFF111111, 0xFF111111, 0xFFFFFFFF);
        Assert.assertNull(ExtraKeysThemeColors.fromPalette(same));
    }

    @Test
    public void disablingBorderRestoresOriginalBackgroundAndPadding() throws Exception {
        AttributeSet attrs = Robolectric.buildAttributeSet()
            .addAttribute(android.R.attr.background, "@android:color/white")
            .addAttribute(android.R.attr.paddingLeft, "4px")
            .addAttribute(android.R.attr.paddingTop, "5px")
            .addAttribute(android.R.attr.paddingRight, "6px")
            .addAttribute(android.R.attr.paddingBottom, "7px")
            .build();
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        ExtraKeysView view = new ExtraKeysView(activity, attrs);
        Assert.assertNotNull(view.getBackground());
        Assert.assertFalse(view.getBackground() instanceof ColorDrawable);

        view.setBorderColor(0);
        Assert.assertTrue(view.getBackground() instanceof ColorDrawable);
        Assert.assertEquals(Color.WHITE, ((ColorDrawable) view.getBackground()).getColor());
        Assert.assertEquals(4, view.getPaddingLeft());
        Assert.assertEquals(5, view.getPaddingTop());
        Assert.assertEquals(6, view.getPaddingRight());
        Assert.assertEquals(7, view.getPaddingBottom());

        view.setBorderColor(0xFF123456);
        Assert.assertFalse(view.getBackground() instanceof ColorDrawable);
        Assert.assertTrue(view.getPaddingLeft() > 0);

        view.setBorderColor(0);
        Assert.assertTrue(view.getBackground() instanceof ColorDrawable);
        Assert.assertEquals(Color.WHITE, ((ColorDrawable) view.getBackground()).getColor());
        Assert.assertEquals(4, view.getPaddingLeft());
        Assert.assertEquals(5, view.getPaddingTop());
        Assert.assertEquals(6, view.getPaddingRight());
        Assert.assertEquals(7, view.getPaddingBottom());
    }

    @Test
    public void extraKeysViewAppliesBothRowsAndBorder() throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        ExtraKeysView view = new ExtraKeysView(activity, null);
        int themeText = view.getButtonTextColor();
        int themeBackground = view.getButtonBackgroundColor();
        int themeBorder = view.getButtonBorderColor();
        ExtraKeysThemeColors colors = ExtraKeysThemeColors.fromPalette(
            palette(0xFFCDD6F4, 0xFF1E1E2E, 0xFFF5E0DC));
        Assert.assertNotNull(colors);
        view.setButtonColors(colors.textColor, colors.activeTextColor, colors.backgroundColor, colors.activeBackgroundColor);
        view.setBorderColor(colors.borderColor);
        view.reload(extraKeysInfo(), 100f);

        Assert.assertEquals(4, view.getChildCount());
        for (int i = 0; i < view.getChildCount(); i++) {
            Button button = (Button) view.getChildAt(i);
            Assert.assertEquals(colors.textColor, button.getTextColors().getDefaultColor());
        }
        Assert.assertEquals(colors.backgroundColor, view.getButtonBackgroundColor());
        Assert.assertEquals(colors.borderColor, view.getButtonBorderColor());
        Assert.assertNotNull(view.getBackground());
        Assert.assertTrue(view.getPaddingTop() > 0);

        view.resetButtonColorsToTheme();
        Assert.assertEquals(themeText, view.getButtonTextColor());
        Assert.assertEquals(themeBackground, view.getButtonBackgroundColor());
        Assert.assertEquals(themeBorder, view.getButtonBorderColor());
        Assert.assertNotEquals(colors.borderColor, view.getButtonBorderColor());
    }

    @Test
    public void shiftToggleUsesActiveTerminalColorsAndRefreshesLive() throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        ExtraKeysView view = new ExtraKeysView(activity, null);
        ExtraKeysThemeColors colors = ExtraKeysThemeColors.fromPalette(
            palette(0xFFCDD6F4, 0xFF1E1E2E, 0xFFF5E0DC));
        Assert.assertNotNull(colors);
        view.setButtonColors(colors.textColor, colors.activeTextColor, colors.backgroundColor, colors.activeBackgroundColor);
        view.reload(new ExtraKeysInfo("[[\"SHIFT\"]]",
            ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
            ExtraKeysConstants.CONTROL_CHARS_ALIASES), 100f);

        MaterialButton button = (MaterialButton) view.getChildAt(0);
        ExtraKeyButton shift = new ExtraKeyButton(new JSONObject().put("key", "SHIFT"),
            ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
            ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        Assert.assertEquals(colors.textColor, button.getTextColors().getDefaultColor());
        view.onAnyExtraKeyButtonClick(button, shift, button);
        Assert.assertTrue(view.readSpecialButton(SpecialButton.SHIFT, false));
        Assert.assertEquals(colors.activeTextColor, button.getTextColors().getDefaultColor());

        view.onAnyExtraKeyButtonClick(button, shift, button);
        Assert.assertFalse(view.readSpecialButton(SpecialButton.SHIFT, false));
        Assert.assertEquals(colors.textColor, button.getTextColors().getDefaultColor());
    }

    @Test
    public void extraKeysColorsFollowSessionSwitchAndSessionColorChanges() throws Exception {
        mOriginalDefaults = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        String previousNightMode = com.termux.shared.theme.NightMode.getAppNightMode().getName();
        int[] original = mOriginalDefaults.clone();
        try {
            TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
            setField(TermuxActivity.class, activity, "mIsVisible", true);
            setField(TermuxActivity.class, activity, "mPreferences", TermuxAppSharedPreferences.build(activity, true));
            setField(TermuxActivity.class, activity, "mProperties", TermuxAppSharedProperties.init(activity));
            TerminalView terminalView = new TerminalView(activity, null);
            setField(TermuxActivity.class, activity, "mTerminalView", terminalView);

            ExtraKeysView extraKeysView = new ExtraKeysView(activity, null);
            activity.setExtraKeysView(extraKeysView);
            extraKeysView.reload(extraKeysInfo(), 100f);
            TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);

            int[] darkPalette = palette(0xFFCDD6F4, 0xFF1E1E2E, 0xFFF5E0DC);
            int[] lightPalette = palette(0xFF4C4F69, 0xFFEFF1F5, 0xFF000000);
            OpenSession dark = new OpenSession(darkPalette);
            OpenSession light = new OpenSession(lightPalette);

            client.setCurrentSession(dark.session);
            Assert.assertEquals(0xFF1E1E2E, extraKeysView.getButtonBackgroundColor());
            Assert.assertEquals(0xFFCDD6F4, extraKeysView.getButtonTextColor());
            Assert.assertEquals(0xFFF5E0DC, extraKeysView.getButtonActiveBackgroundColor());
            Assert.assertTrue(ExtraKeysThemeColors.contrastRatio(
                extraKeysView.getButtonActiveTextColor(), extraKeysView.getButtonActiveBackgroundColor()) >= 4.5);
            Assert.assertEquals(0x80CDD6F4, extraKeysView.getButtonBorderColor());

            client.setCurrentSession(light.session);
            Assert.assertEquals(0xFFEFF1F5, extraKeysView.getButtonBackgroundColor());
            Assert.assertEquals(0xFF4C4F69, extraKeysView.getButtonTextColor());
            Assert.assertEquals(0xFF000000, extraKeysView.getButtonActiveBackgroundColor());
            Assert.assertEquals(0x804C4F69, extraKeysView.getButtonBorderColor());

            dark.colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND] = 0xFF000000;
            dark.colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND] = 0xFFFFFFFF;
            client.setCurrentSession(dark.session);
            client.onColorsChanged(dark.session);
            Assert.assertEquals(0xFF000000, extraKeysView.getButtonBackgroundColor());
            Assert.assertEquals(0xFFFFFFFF, extraKeysView.getButtonTextColor());

            int[] changed = original.clone();
            TerminalColors.COLOR_SCHEME.setDefaultColors(changed);
            dark.colors.reset();
            client.onColorsChanged(dark.session);
            Assert.assertEquals(original[TextStyle.COLOR_INDEX_BACKGROUND],
                extraKeysView.getButtonBackgroundColor());
        } finally {
            com.termux.shared.theme.NightMode.setAppNightMode(previousNightMode);
            TerminalTestProperties.restore();
        }
    }

    private static ExtraKeysInfo extraKeysInfo() throws Exception {
        return new ExtraKeysInfo(
            "[[\"ESC\",\"CTRL\"],[\"ALT\",\"SHIFT\"]]",
            ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
            ExtraKeysConstants.CONTROL_CHARS_ALIASES);
    }

    private static void setField(Class<?> clazz, Object target, String name, Object value) throws Exception {
        Field field = clazz.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static final class FakeViewport implements TerminalViewport {
        final TerminalColors colors;

        FakeViewport(int[] palette) {
            TerminalColors.COLOR_SCHEME.setDefaultColors(palette);
            colors = new TerminalColors();
        }

        @Override public int getColumns() { return 80; }
        @Override public int getRows() { return 24; }
        @Override public int getActiveTranscriptRows() { return 0; }
        @Override public int getActiveRows() { return 24; }
        @Override public TerminalCellRow getRow(int externalRow) { return null; }
        @Override public String getSelectedText(int selX1, int selY1, int selX2, int selY2) { return ""; }
        @Override public String getSelectedText(int selX1, int selY1, int selX2, int selY2, boolean joinBackLines) { return ""; }
        @Override public String getSelectedText(int selX1, int selY1, int selX2, int selY2, boolean joinBackLines, boolean joinFullLines) { return ""; }
        @Override public String getTranscriptTextWithoutJoinedLines() { return ""; }
        @Override public String getTranscriptTextWithFullLinesJoined() { return ""; }
        @Override public String getWordAtLocation(int x, int y) { return ""; }
        @Override public TerminalColors getColors() { return colors; }
        @Override public boolean isReverseVideo() { return false; }
        @Override public int getCursorCol() { return 0; }
        @Override public int getCursorRow() { return 0; }
        @Override public int getCursorStyle() { return 0; }
        @Override public boolean shouldCursorBeVisible() { return true; }
        @Override public boolean isCursorEnabled() { return true; }
        @Override public boolean isAlternateBufferActive() { return false; }
        @Override public boolean isMouseTrackingActive() { return false; }
        @Override public boolean isCursorKeysApplicationMode() { return false; }
        @Override public boolean isKeypadApplicationMode() { return false; }
        @Override public boolean isBracketedPasteMode() { return false; }
        @Override public int getTopRow() { return 0; }
        @Override public void setTopRow(int topRow) { }
        @Override public int getScrollCounter() { return 0; }
        @Override public void clearScrollCounter() { }
        @Override public boolean isAutoScrollDisabled() { return false; }
        @Override public void toggleAutoScrollDisabled() { }
        @Override public void setCursorBlinkingEnabled(boolean enabled) { }
        @Override public void setCursorBlinkState(boolean state) { }
        @Override public void sendMouseEvent(int button, int column, int row, boolean pressed) { }
        @Override public TerminalBitmap getTerminalBitmap(long style) { return null; }
        @Override public Rect getSixelRect(long style) { return null; }
        @Override public Rect getSixelRect(long style, TerminalBitmap terminalBitmap) { return new Rect(); }
        @Override public void setSixelRect(long style, TerminalBitmap terminalBitmap, Rect rect) { }
    }

    private static final class RecordingBackend implements SessionBackend {
        final FakeViewport viewport;

        RecordingBackend(FakeViewport viewport) {
            this.viewport = viewport;
        }

        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() { }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public void setColorScheme(boolean dark) { }
        @Override public void setColors(int[] colors) { }
        @Override public String getTitle() { return null; }
        @Override public TerminalEmulator getEmulator() { return null; }
        @Override public TerminalViewport getViewport() { return viewport; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public void complete(int exitStatus) { }
        @Override public void close() { }
    }

    private static final class OpenSession {
        final TerminalSession session;
        final TerminalColors colors;

        OpenSession(int[] palette) {
            FakeViewport viewport = new FakeViewport(palette);
            this.colors = viewport.colors;
            RecordingBackend backend = new RecordingBackend(viewport);
            session = new TerminalSession("/system/bin/sh", "/",
                new String[]{"/system/bin/sh"}, new String[0], 10, new TermuxTerminalSessionClientBase(),
                (output, columns, rows, cellWidth, cellHeight, transcriptRows, client) -> backend);
            try {
                session.updateSize(80, 24, 8, 16);
            } catch (RuntimeException | Error expected) {
                // Native spawn must fail in JVM unit tests.
            }
            session.mBackendClosed = false;
            session.mShellPid = 1234;
        }
    }

}
