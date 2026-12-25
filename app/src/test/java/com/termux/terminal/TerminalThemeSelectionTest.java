package com.termux.terminal;

import com.termux.app.TerminalTestProperties;
import com.termux.app.TermuxActivity;
import com.termux.app.terminal.TerminalThemes;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.TermuxSessionsListViewController;
import com.termux.app.TermuxService;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.shell.TermuxShellManager;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.shared.shell.command.ExecutionCommand;
import com.termux.shared.theme.NightMode;
import com.termux.view.TerminalView;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

@RunWith(RobolectricTestRunner.class)
public class TerminalThemeSelectionTest {

    private static final class RecordingBackend implements SessionBackend {
        final List<Boolean> colorSchemeUpdates = new ArrayList<>();
        int[] lastColors;
        boolean dark;

        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() { }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public void setColorScheme(boolean dark) {
            this.dark = dark;
            colorSchemeUpdates.add(dark);
        }
        @Override public void setColors(int[] colors) { lastColors = colors.clone(); }
        @Override public String getTitle() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public void complete(int exitStatus) { }
        @Override public void close() { }
    }

    private static final class RecordingClient extends TermuxTerminalSessionClientBase { }

    private static final class OpenSession {
        final TerminalSession session;
        final RecordingBackend backend = new RecordingBackend();

        OpenSession() {
            session = new TerminalSession("/system/bin/sh", "/",
                new String[]{"/system/bin/sh"}, new String[0], 10, new RecordingClient(),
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

    private final List<File> mTempDirs = new ArrayList<>();
    private int[] mOriginalDefaults;
    private String mOriginalNightMode;

    private File tempDir() throws Exception {
        File dir = Files.createTempDirectory("termux-themes-test").toFile();
        mTempDirs.add(dir);
        return dir;
    }

    private File write(File file, String content) throws Exception {
        file.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes(StandardCharsets.US_ASCII));
        }
        return file;
    }

    private static String theme(String background, String color0) {
        return "foreground=#ffffff\nbackground=" + background + "\ncursor=#000000\ncolor0=" + color0 + "\n";
    }

    private static void setField(Class<?> clazz, Object target, String name, Object value) throws Exception {
        Field field = clazz.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static <T> T getField(Class<?> clazz, Object target, String name) throws Exception {
        Field field = clazz.getDeclaredField(name);
        field.setAccessible(true);
        return (T) field.get(target);
    }

    private static TermuxService attachService(TermuxActivity activity, TerminalSession session) throws Exception {
        return attachService(activity, session, null);
    }

    private static TermuxService attachService(TermuxActivity activity, TerminalSession session,
                                               TermuxService service) throws Exception {
        if (service == null) service = Robolectric.buildService(TermuxService.class).get();
        TermuxShellManager shellManager = new TermuxShellManager(activity);
        setField(TermuxService.class, service, "mShellManager", shellManager);
        setField(TermuxActivity.class, activity, "mTermuxService", service);
        ExecutionCommand command = new ExecutionCommand(1, "/system/bin/sh", new String[0], null, "/",
            "terminal-session", false);
        Constructor<TermuxSession> constructor = TermuxSession.class.getDeclaredConstructor(
            TerminalSession.class, ExecutionCommand.class, TermuxSession.TermuxSessionClient.class, boolean.class);
        constructor.setAccessible(true);
        shellManager.mTermuxSessions.add(constructor.newInstance(session, command, service, false));
        return service;
    }

    private static TermuxActivity buildActivity(TerminalSession session) throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        setField(TermuxActivity.class, activity, "mIsVisible", true);
        setField(TermuxActivity.class, activity, "mPreferences", TermuxAppSharedPreferences.build(activity, true));
        setField(TermuxActivity.class, activity, "mProperties", TermuxAppSharedProperties.init(activity));
        TerminalView view = new TerminalView(activity, null);
        if (session != null) setField(TerminalView.class, view, "mTermSession", session);
        setField(TermuxActivity.class, activity, "mTerminalView", view);
        return activity;
    }

    private File writeThemePair(File dir, File themes) throws Exception {
        write(new File(themes, "latte.properties"), theme("#eff1f5", "#5c5f77"));
        write(new File(themes, "mocha.properties"), theme("#1e1e2e", "#45475a"));
        return write(new File(dir, "colors.properties"),
            "theme-light=latte\ntheme-dark=mocha\n");
    }

    @After
    public void restorePalette() {
        if (mOriginalDefaults != null) {
            TerminalColors.COLOR_SCHEME.setDefaultColors(mOriginalDefaults);
            mOriginalDefaults = null;
        }
        if (mOriginalNightMode != null) {
            NightMode.setAppNightMode(mOriginalNightMode);
            mOriginalNightMode = null;
        }
        RuntimeEnvironment.setQualifiers("+notnight");
        for (File dir : mTempDirs) deleteRecursively(dir);
        mTempDirs.clear();
    }

    private static void deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        file.delete();
    }

    @Test
    public void resolvesThemeKeysFromColorsPropertiesAndFallsBackWithoutStalePalette() throws Exception {
        mOriginalDefaults = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        File dir = tempDir();
        File themes = new File(dir, "themes");
        File colors = writeThemePair(dir, themes);

        TerminalThemes.Result dark = TerminalThemes.apply(themes, colors, true);
        Assert.assertTrue(dark.dark);
        Assert.assertEquals(TextStyle.NUM_INDEXED_COLORS, dark.colors.length);
        Assert.assertEquals(0xff1e1e2e, dark.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
        Assert.assertEquals(0xff45475a, TerminalColors.COLOR_SCHEME.mDefaultColors[0]);

        TerminalThemes.Result light = TerminalThemes.apply(themes, colors, false);
        Assert.assertFalse(light.dark);
        Assert.assertEquals(0xffeff1f5, light.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
        Assert.assertEquals(0xff5c5f77, TerminalColors.COLOR_SCHEME.mDefaultColors[0]);

        File invalidThemeWithLooseColors = write(new File(dir, "fallback.properties"),
            "theme-dark=../escape\nbackground=#123456\ncolor0=#654321\n");
        TerminalThemes.Result fallback = TerminalThemes.apply(themes, invalidThemeWithLooseColors, true);
        Assert.assertEquals(0xff123456, fallback.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
        Assert.assertEquals(0xff654321, TerminalColors.COLOR_SCHEME.mDefaultColors[0]);

        File concreteOnly = write(new File(dir, "concrete.properties"),
            "foreground=#010203\nbackground=#040506\ncolor0=#070809\n");
        TerminalThemes.Result concrete = TerminalThemes.apply(themes, concreteOnly, false);
        Assert.assertEquals(0xff040506, concrete.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
        Assert.assertEquals(0xff070809, TerminalColors.COLOR_SCHEME.mDefaultColors[0]);

        TerminalThemes.Result defaults = TerminalThemes.apply(themes, new File(dir, "missing"), false);
        Assert.assertArrayEquals(TerminalColors.COLOR_SCHEME.mDefaultColors, defaults.colors);
        Assert.assertFalse(defaults.dark);
    }

    @Test
    public void nightModeTerminalStatesSelectMatchingPaletteAndDarkFlag() throws Exception {
        mOriginalDefaults = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        File dir = tempDir();
        File themes = new File(dir, "themes");
        File colors = writeThemePair(dir, themes);
        Properties props = new Properties();

        props.setProperty("night-mode-terminal", "light");
        props.setProperty("night-mode", "true");
        RuntimeEnvironment.setQualifiers("+night");
        TerminalThemes.Result fixedLight = TerminalThemes.apply(
            RuntimeEnvironment.getApplication(), props, themes, colors);
        Assert.assertFalse(fixedLight.dark);
        Assert.assertEquals(0xffeff1f5, fixedLight.colors[TextStyle.COLOR_INDEX_BACKGROUND]);

        props.setProperty("night-mode-terminal", "dark");
        props.setProperty("night-mode", "false");
        RuntimeEnvironment.setQualifiers("+notnight");
        TerminalThemes.Result fixedDark = TerminalThemes.apply(
            RuntimeEnvironment.getApplication(), props, themes, colors);
        Assert.assertTrue(fixedDark.dark);
        Assert.assertEquals(0xff1e1e2e, fixedDark.colors[TextStyle.COLOR_INDEX_BACKGROUND]);

        // system ignores the app UI night-mode property and follows Android uiMode.
        props.setProperty("night-mode-terminal", "system");
        props.setProperty("night-mode", "true");
        RuntimeEnvironment.setQualifiers("+notnight");
        TerminalThemes.Result systemLight = TerminalThemes.apply(
            RuntimeEnvironment.getApplication(), props, themes, colors);
        Assert.assertFalse(systemLight.dark);
        Assert.assertEquals(0xffeff1f5, systemLight.colors[TextStyle.COLOR_INDEX_BACKGROUND]);

        props.setProperty("night-mode", "false");
        RuntimeEnvironment.setQualifiers("+night");
        TerminalThemes.Result systemDark = TerminalThemes.apply(
            RuntimeEnvironment.getApplication(), props, themes, colors);
        Assert.assertTrue(systemDark.dark);
        Assert.assertEquals(0xff1e1e2e, systemDark.colors[TextStyle.COLOR_INDEX_BACKGROUND]);

        // follow-ui inherits the resolved UI night-mode (including a system UI mode).
        props.setProperty("night-mode-terminal", "follow-ui");
        props.setProperty("night-mode", "true");
        RuntimeEnvironment.setQualifiers("+notnight");
        TerminalThemes.Result followUiDark = TerminalThemes.apply(
            RuntimeEnvironment.getApplication(), props, themes, colors);
        Assert.assertTrue(followUiDark.dark);
        Assert.assertEquals(0xff1e1e2e, followUiDark.colors[TextStyle.COLOR_INDEX_BACKGROUND]);

        props.setProperty("night-mode", "false");
        RuntimeEnvironment.setQualifiers("+night");
        TerminalThemes.Result followUiLight = TerminalThemes.apply(
            RuntimeEnvironment.getApplication(), props, themes, colors);
        Assert.assertFalse(followUiLight.dark);
        Assert.assertEquals(0xffeff1f5, followUiLight.colors[TextStyle.COLOR_INDEX_BACKGROUND]);

        props.setProperty("night-mode", "system");
        RuntimeEnvironment.setQualifiers("+night");
        Assert.assertTrue(TerminalThemes.apply(
            RuntimeEnvironment.getApplication(), props, themes, colors).dark);
        RuntimeEnvironment.setQualifiers("+notnight");
        Assert.assertFalse(TerminalThemes.apply(
            RuntimeEnvironment.getApplication(), props, themes, colors).dark);

        props.clear();
        TerminalThemes.Result unset = TerminalThemes.apply(
            RuntimeEnvironment.getApplication(), props, themes, colors);
        Assert.assertTrue(unset.dark);
        Assert.assertEquals(0xff1e1e2e, unset.colors[TextStyle.COLOR_INDEX_BACKGROUND]);

        props.setProperty("night-mode-terminal", "true");
        TerminalThemes.Result invalid = TerminalThemes.apply(
            RuntimeEnvironment.getApplication(), props, themes, colors);
        Assert.assertTrue(invalid.dark);
        Assert.assertEquals(0xff1e1e2e, invalid.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
    }

    @Test
    public void ignoresStaleThemeKeysInTermuxProperties() throws Exception {
        mOriginalDefaults = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        File dir = tempDir();
        File themes = new File(dir, "themes");
        File colors = writeThemePair(dir, themes);
        Properties props = new Properties();
        props.setProperty("theme-light", "../escape");
        props.setProperty("theme-dark", "../escape");

        TerminalThemes.Result dark = TerminalThemes.apply(
            RuntimeEnvironment.getApplication(), props, themes, colors);
        Assert.assertTrue(dark.dark);
        Assert.assertEquals(0xff1e1e2e, dark.colors[TextStyle.COLOR_INDEX_BACKGROUND]);

        TerminalThemes.Result builtin = TerminalThemes.apply(
            RuntimeEnvironment.getApplication(), props, themes, new File(dir, "missing"));
        Assert.assertTrue(builtin.dark);
        Assert.assertEquals(TerminalColors.COLOR_SCHEME.mDefaultColors[TextStyle.COLOR_INDEX_BACKGROUND],
            builtin.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
    }

    @Test
    public void followUiFallsBackToAppNightModeWhenPropertyIsAbsent() throws Exception {
        mOriginalDefaults = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        mOriginalNightMode = NightMode.getAppNightMode().getName();
        File dir = tempDir();
        File themes = new File(dir, "themes");
        File colors = writeThemePair(dir, themes);
        Properties props = new Properties();
        props.setProperty("night-mode-terminal", "follow-ui");

        NightMode.setAppNightMode(NightMode.TRUE.getName());
        TerminalThemes.Result dark = TerminalThemes.apply(
            RuntimeEnvironment.getApplication(), props, themes, colors);
        Assert.assertTrue(dark.dark);

        NightMode.setAppNightMode(NightMode.FALSE.getName());
        TerminalThemes.Result light = TerminalThemes.apply(
            RuntimeEnvironment.getApplication(), props, themes, colors);
        Assert.assertFalse(light.dark);
    }

    @Test
    public void omittedCursorUsesBackgroundBrightness() throws Exception {
        mOriginalDefaults = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        File dir = tempDir();
        File themes = new File(dir, "themes");
        write(new File(themes, "darkauto.properties"),
            "mode=dark\nforeground=#eeeeee\nbackground=#111111\ncolor0=#222222\n");
        write(new File(themes, "lightauto.properties"),
            "mode=light\nforeground=#111111\nbackground=#eeeeee\ncolor0=#222222\n");
        File colors = write(new File(dir, "colors.properties"),
            "theme-dark=darkauto\ntheme-light=lightauto\n");

        TerminalThemes.Result dark = TerminalThemes.apply(themes, colors, true);
        Assert.assertEquals(0xff111111, dark.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
        Assert.assertEquals(0xffffffff, dark.colors[TextStyle.COLOR_INDEX_CURSOR]);

        TerminalThemes.Result light = TerminalThemes.apply(themes, colors, false);
        Assert.assertEquals(0xffeeeeee, light.colors[TextStyle.COLOR_INDEX_BACKGROUND]);
        Assert.assertEquals(0xff000000, light.colors[TextStyle.COLOR_INDEX_CURSOR]);
    }

    @Test
    public void refreshPushesSelectedPaletteToGhosttyBackendAndTerminalColorScheme() throws Exception {
        mOriginalDefaults = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        mOriginalNightMode = NightMode.getAppNightMode().getName();
        File dir = tempDir();
        File themes = new File(dir, "themes");
        File colors = writeThemePair(dir, themes);
        File propsFile = write(new File(dir, "termux.properties"),
            "night-mode=true\nnight-mode-terminal=light\n");
        TermuxAppSharedProperties properties = TerminalTestProperties.install(
            RuntimeEnvironment.getApplication(), propsFile);
        try {
            OpenSession open = new OpenSession();
            TermuxActivity activity = buildActivity(open.session);
            TermuxService service = attachService(activity, open.session);
            setField(TermuxService.class, service, "mThemesDir", themes);
            setField(TermuxService.class, service, "mFallbackColorsFile", colors);
            setField(TermuxService.class, service, "mProperties", properties);

            NightMode.setAppNightMode(NightMode.TRUE.getName());
            service.refreshTerminalColorScheme();
            Assert.assertEquals(0xffeff1f5, open.backend.lastColors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xff5c5f77, open.backend.lastColors[0]);
            Assert.assertEquals(TextStyle.NUM_INDEXED_COLORS, open.backend.lastColors.length);
            Assert.assertFalse(open.backend.dark);

            TerminalTestProperties.setProperty(properties, "night-mode-terminal", "dark");
            TerminalTestProperties.setProperty(properties, "night-mode", "false");
            service.refreshTerminalColorScheme();
            Assert.assertEquals(0xff1e1e2e, open.backend.lastColors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xff45475a, open.backend.lastColors[0]);
            Assert.assertTrue(open.backend.dark);
            Assert.assertEquals(Arrays.asList(false, true), open.backend.colorSchemeUpdates);
        } finally {
            TerminalTestProperties.restore();
        }
    }

    @Test
    public void serviceInitAppliesConfiguredThemeToColdSessions() throws Exception {
        mOriginalDefaults = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        mOriginalNightMode = NightMode.getAppNightMode().getName();
        File dir = tempDir();
        File themes = new File(dir, "themes");
        write(new File(themes, "mocha.properties"),
            "mode=dark\nforeground=#123456\nbackground=#1e1e2e\ncursor=#abcdef\ncolor0=#45475a\n");
        File colors = write(new File(dir, "colors.properties"), "theme-dark=mocha\n");
        File propsFile = write(new File(dir, "termux.properties"),
            "night-mode-terminal=dark\n");
        TermuxAppSharedProperties properties = TerminalTestProperties.install(
            RuntimeEnvironment.getApplication(), propsFile);
        try {
            NightMode.setAppNightMode(NightMode.FALSE.getName());
            TermuxService service = Robolectric.buildService(TermuxService.class).get();
            setField(TermuxService.class, service, "mThemesDir", themes);
            setField(TermuxService.class, service, "mFallbackColorsFile", colors);
            service.onCreate();

            Assert.assertEquals(0xff123456, TerminalColors.COLOR_SCHEME.mDefaultColors[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(0xff1e1e2e, TerminalColors.COLOR_SCHEME.mDefaultColors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xffabcdef, TerminalColors.COLOR_SCHEME.mDefaultColors[TextStyle.COLOR_INDEX_CURSOR]);
            Assert.assertEquals(0xff45475a, TerminalColors.COLOR_SCHEME.mDefaultColors[0]);

            OpenSession open = new OpenSession();
            Assert.assertNotNull(open.backend.lastColors);
            Assert.assertEquals(0xff123456, open.backend.lastColors[TextStyle.COLOR_INDEX_FOREGROUND]);
            Assert.assertEquals(0xff1e1e2e, open.backend.lastColors[TextStyle.COLOR_INDEX_BACKGROUND]);
            Assert.assertEquals(0xffabcdef, open.backend.lastColors[TextStyle.COLOR_INDEX_CURSOR]);
            Assert.assertEquals(0xff45475a, open.backend.lastColors[0]);

            TermuxActivity activity = buildActivity(open.session);
            attachService(activity, open.session, service);
            service.refreshTerminalColorScheme();
            Assert.assertTrue(open.backend.dark);
            Assert.assertEquals(0xff1e1e2e, open.backend.lastColors[TextStyle.COLOR_INDEX_BACKGROUND]);
        } finally {
            TerminalTestProperties.restore();
        }
    }

    @Test
    public void clientReloadAndStartReapplyDefaultColorsWithoutStalePalette() throws Exception {
        mOriginalDefaults = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        mOriginalNightMode = NightMode.getAppNightMode().getName();
        File dir = tempDir();
        File propsFile = write(new File(dir, "termux.properties"),
            "night-mode-terminal=follow-ui\nnight-mode=true\n");
        TermuxAppSharedProperties properties = TerminalTestProperties.install(
            RuntimeEnvironment.getApplication(), propsFile);
        try {
            OpenSession open = new OpenSession();
            TermuxActivity activity = buildActivity(open.session);
            TermuxService service = attachService(activity, open.session);
            TermuxShellManager shellManager = getField(TermuxService.class, service, "mShellManager");
            setField(TermuxActivity.class, activity, "mTermuxSessionListViewController",
                new TermuxSessionsListViewController(activity, shellManager.mTermuxSessions));
            TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
            setField(TermuxActivity.class, activity, "mTermuxTerminalSessionActivityClient", client);

            int[] changed = mOriginalDefaults.clone();
            changed[0] = 0xffabcdef;
            TerminalColors.COLOR_SCHEME.setDefaultColors(changed);
            NightMode.setAppNightMode(NightMode.TRUE.getName());

            client.onReloadActivityStyling();
            Assert.assertArrayEquals(mOriginalDefaults, open.backend.lastColors);
            Assert.assertEquals(true, open.backend.colorSchemeUpdates.get(open.backend.colorSchemeUpdates.size() - 1));

            TerminalTestProperties.setProperty(properties, "night-mode", "false");
            NightMode.setAppNightMode(NightMode.FALSE.getName());
            client.onStart();
            Assert.assertTrue(open.backend.colorSchemeUpdates.contains(false));
        } finally {
            TerminalTestProperties.restore();
        }
    }

}
