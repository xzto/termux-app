package com.termux.app.terminal;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Looper;

import com.termux.app.TerminalTestProperties;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.preferences.TermuxPreferenceConstants;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.terminal.TerminalClipboardRequest;
import com.termux.terminal.TerminalSession;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.shadows.ShadowAlertDialog;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
public class TermuxTerminalSessionActivityClientClipboardTest {

    private TermuxAppSharedProperties mProperties;

    @Before
    public void setUp() throws Exception {
        mProperties = TerminalTestProperties.install(RuntimeEnvironment.getApplication());
    }

    @After
    public void tearDown() throws Exception {
        TerminalTestProperties.restore();
    }

    private static TermuxActivity buildVisibleActivity() throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        Field visible = TermuxActivity.class.getDeclaredField("mIsVisible");
        visible.setAccessible(true);
        visible.setBoolean(activity, true);
        Field preferences = TermuxActivity.class.getDeclaredField("mPreferences");
        preferences.setAccessible(true);
        preferences.set(activity, TermuxAppSharedPreferences.build(activity, true));
        return activity;
    }

    private static TerminalSession newSession(TermuxTerminalSessionActivityClient client) {
        return new TerminalSession("/system/bin/sh", "/", new String[0], new String[0], 10, client);
    }

    private static long enqueuePendingWrite(TerminalSession session, TerminalClipboardRequest request)
            throws Exception {
        Field policyField = TerminalSession.class.getDeclaredField("mProtocolPolicy");
        policyField.setAccessible(true);
        Object policy = policyField.get(session);
        Method setWrites = policy.getClass().getDeclaredMethod("setClipboardWritesEnabled", boolean.class);
        setWrites.setAccessible(true);
        setWrites.invoke(policy, true);
        Method evaluate = policy.getClass().getDeclaredMethod("evaluateClipboardRequest",
            TerminalClipboardRequest.class);
        evaluate.setAccessible(true);
        Object decision = evaluate.invoke(policy, request);
        Field id = decision.getClass().getDeclaredField("pendingRequestId");
        id.setAccessible(true);
        return id.getLong(decision);
    }

    private static boolean policyBoolean(TerminalSession session, String fieldName) throws Exception {
        Field policyField = TerminalSession.class.getDeclaredField("mProtocolPolicy");
        policyField.setAccessible(true);
        Object policy = policyField.get(session);
        Field field = policy.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        return field.getBoolean(policy);
    }

    private static ClipboardManager clipboard(Context context) {
        return (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
    }

    private static byte[] png(int width, int height) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}, 0, 8);
        writeInt(out, 13);
        out.write('I');
        out.write('H');
        out.write('D');
        out.write('R');
        writeInt(out, width);
        writeInt(out, height);
        out.write(8);
        out.write(6);
        out.write(0);
        out.write(0);
        out.write(0);
        writeInt(out, 0);
        return out.toByteArray();
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static ClipData imageClip(Context context, Uri uri, String mime) {
        return new ClipData("image", new String[]{mime}, new ClipData.Item(uri));
    }

    private static void registerContent(Context context, Uri uri, byte[] data) {
        Shadows.shadowOf(context.getContentResolver())
            .registerInputStream(uri, new ByteArrayInputStream(data));
    }

    @Test
    public void writeConfirmationShowsSelectionContentAndWritesOnlyWhenAllowed() throws Exception {
        TermuxActivity activity = buildVisibleActivity();
        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
        TerminalSession session = newSession(client);
        ClipboardManager manager = clipboard(activity);
        manager.setPrimaryClip(ClipData.newPlainText("before", "before"));

        TerminalClipboardRequest request = new TerminalClipboardRequest("c",
            TerminalClipboardRequest.Kind.WRITE, "Hello\nWorld");
        long id = enqueuePendingWrite(session, request);
        client.onClipboardWriteRequested(session, id, request);

        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        String message = Shadows.shadowOf(dialog).getMessage().toString();
        Assert.assertTrue(message.contains("Selection: c"));
        Assert.assertTrue(message.contains("Hello\nWorld"));
        Assert.assertTrue(message.contains("11 bytes"));

        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertEquals("Hello\nWorld",
            manager.getPrimaryClip().getItemAt(0).getText().toString());
        Assert.assertFalse(session.confirmClipboardWrite(id));
    }

    @Test
    public void cancelDismissAndClearRequestsNeverWriteUnexpectedly() throws Exception {
        TermuxActivity activity = buildVisibleActivity();
        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
        TerminalSession session = newSession(client);
        ClipboardManager manager = clipboard(activity);
        manager.setPrimaryClip(ClipData.newPlainText("before", "before"));

        TerminalClipboardRequest cancel = new TerminalClipboardRequest("c",
            TerminalClipboardRequest.Kind.WRITE, "cancelled");
        long cancelId = enqueuePendingWrite(session, cancel);
        client.onClipboardWriteRequested(session, cancelId, cancel);
        AlertDialog cancelDialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(cancelDialog);
        cancelDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertEquals("before", manager.getPrimaryClip().getItemAt(0).getText().toString());
        Assert.assertFalse(session.confirmClipboardWrite(cancelId));

        TerminalClipboardRequest dismiss = new TerminalClipboardRequest("c",
            TerminalClipboardRequest.Kind.WRITE, "dismissed");
        long dismissId = enqueuePendingWrite(session, dismiss);
        client.onClipboardWriteRequested(session, dismissId, dismiss);
        AlertDialog dismissDialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dismissDialog);
        dismissDialog.dismiss();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertEquals("before", manager.getPrimaryClip().getItemAt(0).getText().toString());
        Assert.assertFalse(session.confirmClipboardWrite(dismissId));

        TerminalClipboardRequest clear = new TerminalClipboardRequest("c",
            TerminalClipboardRequest.Kind.CLEAR, null);
        long clearId = enqueuePendingWrite(session, clear);
        client.onClipboardWriteRequested(session, clearId, clear);
        AlertDialog clearDialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(clearDialog);
        String clearMessage = Shadows.shadowOf(clearDialog).getMessage().toString();
        Assert.assertTrue(clearMessage.contains("Selection: c"));
        Assert.assertTrue(clearMessage.contains("clear"));
        clearDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertNotNull(manager.getPrimaryClip());
        Assert.assertEquals("", manager.getPrimaryClip().getItemAt(0).getText().toString());
    }

    @Test
    public void backgroundDisableAndClearedRequestsDismissDialogs() throws Exception {
        TermuxActivity activity = buildVisibleActivity();
        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
        TerminalSession session = newSession(client);

        TerminalClipboardRequest request = new TerminalClipboardRequest("c",
            TerminalClipboardRequest.Kind.WRITE, "pending");
        long id = enqueuePendingWrite(session, request);
        client.onClipboardWriteRequested(session, id, request);
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        Assert.assertTrue(dialog.isShowing());

        client.onStop();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertFalse(dialog.isShowing());
        Assert.assertFalse(session.confirmClipboardWrite(id));

        long secondId = enqueuePendingWrite(session, request);
        client.onClipboardWriteRequested(session, secondId, request);
        AlertDialog second = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(second);
        session.setClipboardWritesEnabled(false);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertFalse(second.isShowing());
    }

    @Test
    public void dialogPreviewIsBoundedAndSanitized() throws Exception {
        TermuxActivity activity = buildVisibleActivity();
        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
        TerminalSession session = newSession(client);

        StringBuilder large = new StringBuilder();
        for (int i = 0; i < TerminalClipboard.MAX_PREVIEW_CHARS + 1000; i++) large.append('a');
        String payload = large.toString() + "\u202E\u2066";
        TerminalClipboardRequest request = new TerminalClipboardRequest("c",
            TerminalClipboardRequest.Kind.WRITE, payload);
        String message = TerminalClipboard.promptMessage(activity, request);
        Assert.assertTrue(message.contains("Selection: c"));
        Assert.assertTrue(message.contains("[truncated: showing first " + TerminalClipboard.MAX_PREVIEW_CHARS));
        Assert.assertFalse(message.contains("\u202E"));
        Assert.assertTrue(message.length() < TerminalClipboard.MAX_PREVIEW_CHARS + 256);

        TerminalClipboardRequest sanitized = new TerminalClipboardRequest("c",
            TerminalClipboardRequest.Kind.WRITE, "Hi\u0007\u009B\u202EThere\r\nLine");
        String sanitizedMessage = TerminalClipboard.promptMessage(activity, sanitized);
        Assert.assertTrue(sanitizedMessage.contains("HiThere"));
        Assert.assertTrue(sanitizedMessage.contains("Line"));
        Assert.assertFalse(sanitizedMessage.contains("\u0007"));
        Assert.assertFalse(sanitizedMessage.contains("\u009B"));
        Assert.assertFalse(sanitizedMessage.contains("\u202E"));

        long id = enqueuePendingWrite(session, request);
        client.onClipboardWriteRequested(session, id, request);
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        Assert.assertTrue(Shadows.shadowOf(dialog).getMessage().toString()
            .contains("Selection: c"));
    }

    @Test
    public void readClipboardRejectsOversizedTextBeforeMaterializing() throws Exception {
        TermuxActivity activity = buildVisibleActivity();
        ClipboardManager manager = clipboard(activity);
        AtomicInteger toStringCalls = new AtomicInteger();
        CharSequence huge = new CharSequence() {
            @Override public int length() {
                return TerminalClipboardRequest.MAX_READ_REPLY_TEXT_BYTES + 1;
            }
            @Override public char charAt(int index) {
                throw new AssertionError("charAt must not be called before rejecting oversized text");
            }
            @Override public CharSequence subSequence(int start, int end) {
                throw new AssertionError("subSequence must not be called before rejecting oversized text");
            }
            @Override public String toString() {
                toStringCalls.incrementAndGet();
                return "materialized";
            }
        };
        ClipData oversized = new ClipData("test", new String[]{ClipDescription.MIMETYPE_TEXT_PLAIN},
            new ClipData.Item(huge));
        manager.setPrimaryClip(oversized);
        Assert.assertNull(TerminalClipboard.read(activity));
        Assert.assertEquals(0, toStringCalls.get());

        manager.setPrimaryClip(ClipData.newPlainText("test", "clip"));
        Assert.assertEquals("clip", TerminalClipboard.read(activity));
    }

    @Test
    public void readClipboardRequiresVisibleActivityAndPreferencesDefaultOff() throws Exception {
        TermuxActivity activity = buildVisibleActivity();
        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
        TerminalSession session = newSession(client);
        ClipboardManager manager = clipboard(activity);
        manager.setPrimaryClip(ClipData.newPlainText("test", "clip"));

        Assert.assertEquals("clip", client.readClipboardForOsc52(session, "c"));
        Field visible = TermuxActivity.class.getDeclaredField("mIsVisible");
        visible.setAccessible(true);
        visible.setBoolean(activity, false);
        Assert.assertNull(client.readClipboardForOsc52(session, "c"));
        Assert.assertFalse(client.canConfirmClipboardWrites(session));

        Assert.assertFalse(mProperties.areTerminalClipboardReadsEnabled());
        Assert.assertFalse(mProperties.areTerminalClipboardWritesEnabled());
        Assert.assertFalse(mProperties.areTerminalClipboardWritesAlwaysAllowed());
        TerminalClipboard.applyPolicy(activity, session);
        Assert.assertFalse(policyBoolean(session, "clipboardReadsEnabled"));
        Assert.assertFalse(policyBoolean(session, "clipboardWritesEnabled"));
        Assert.assertFalse(policyBoolean(session, "clipboardWritesAlwaysAllowed"));

        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS, "true");
        TerminalClipboard.applyPolicy(activity, session);
        Assert.assertTrue(mProperties.areTerminalClipboardWritesAlwaysAllowed());
        Assert.assertFalse(policyBoolean(session, "clipboardWritesEnabled"));
        Assert.assertFalse(policyBoolean(session, "clipboardWritesAlwaysAllowed"));

        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_READS, "true");
        TerminalTestProperties.setProperty(mProperties,
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES, "true");
        Assert.assertTrue(mProperties.areTerminalClipboardReadsEnabled());
        Assert.assertTrue(mProperties.areTerminalClipboardWritesEnabled());
        TerminalClipboard.applyPolicy(activity, session);
        Assert.assertTrue(policyBoolean(session, "clipboardReadsEnabled"));
        Assert.assertTrue(policyBoolean(session, "clipboardWritesEnabled"));
        Assert.assertTrue(policyBoolean(session, "clipboardWritesAlwaysAllowed"));
    }


    @Test
    public void kittyWriteReportsBusyThenWritesAfterConfirmation() throws Exception {
        TermuxActivity activity = buildVisibleActivity();
        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
        TerminalSession session = newSession(client);
        ClipboardManager manager = clipboard(activity);
        manager.setPrimaryClip(ClipData.newPlainText("before", "before"));

        Field policyField = TerminalSession.class.getDeclaredField("mProtocolPolicy");
        policyField.setAccessible(true);
        Object policy = policyField.get(session);
        Method setWrites = policy.getClass().getDeclaredMethod("setClipboardWritesEnabled", boolean.class);
        setWrites.setAccessible(true);
        setWrites.invoke(policy, true);

        Method write = TerminalSession.class.getDeclaredMethod("writeClipboardForKitty",
            int.class, String[].class, byte[][].class, String.class, boolean.class, boolean.class);
        write.setAccessible(true);
        Object result = write.invoke(session, 0, new String[]{"text/plain"},
            new byte[][]{new byte[]{'H', 'i'}}, "app", false, false);
        Field statusField = result.getClass().getDeclaredField("status");
        statusField.setAccessible(true);
        Assert.assertEquals(3, statusField.getInt(result));

        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        String message = Shadows.shadowOf(dialog).getMessage().toString();
        Assert.assertTrue(message.contains("Hi"));
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertEquals("Hi", manager.getPrimaryClip().getItemAt(0).getText().toString());
    }

    @Test
    public void alwaysAllowButtonPersistsAndSkipsFuturePrompts() throws Exception {
        TermuxActivity activity = buildVisibleActivity();
        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
        TerminalSession session = newSession(client);
        ClipboardManager manager = clipboard(activity);
        manager.setPrimaryClip(ClipData.newPlainText("before", "before"));

        TerminalClipboardRequest request = new TerminalClipboardRequest("c",
            TerminalClipboardRequest.Kind.WRITE, "First");
        long id = enqueuePendingWrite(session, request);
        client.onClipboardWriteRequested(session, id, request);
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        Assert.assertEquals("Always allow",
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).getText().toString());
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertEquals("First", manager.getPrimaryClip().getItemAt(0).getText().toString());
        Assert.assertTrue(mProperties.areTerminalClipboardWritesAlwaysAllowed());
        String content = new String(Files.readAllBytes(
            mProperties.getPropertiesFile().toPath()), StandardCharsets.UTF_8);
        Assert.assertTrue(content.contains(
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS + "=true"));
        SharedPreferences legacy = RuntimeEnvironment.getApplication().getSharedPreferences(
            TermuxConstants.TERMUX_DEFAULT_PREFERENCES_FILE_BASENAME_WITHOUT_EXTENSION,
            Context.MODE_PRIVATE);
        Assert.assertFalse(legacy.contains(
            TermuxPreferenceConstants.TERMUX_APP.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS));
        Assert.assertTrue(policyBoolean(session, "clipboardWritesAlwaysAllowed"));

        Method write = TerminalSession.class.getDeclaredMethod("writeClipboardForKitty",
            int.class, String[].class, byte[][].class, String.class, boolean.class, boolean.class);
        write.setAccessible(true);
        Object result = write.invoke(session, 0, new String[]{"text/plain"},
            new byte[][]{new byte[]{'S', 'e', 'c', 'o', 'n', 'd'}}, "app", false, false);
        Field status = result.getClass().getDeclaredField("status");
        status.setAccessible(true);
        Assert.assertEquals(0, status.getInt(result));
        Assert.assertEquals("Second", manager.getPrimaryClip().getItemAt(0).getText().toString());
    }

    @Test
    public void alwaysAllowButtonDoesNotBypassWhenPropertyWriteFails() throws Exception {
        File propertiesFile = mProperties.getPropertiesFile();
        File blockedTemp = new File(propertiesFile.getParentFile(), propertiesFile.getName() + ".tmp");
        Assert.assertTrue(blockedTemp.mkdirs());
        try {
            TermuxActivity activity = buildVisibleActivity();
            TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
            TerminalSession session = newSession(client);
            ClipboardManager manager = clipboard(activity);
            manager.setPrimaryClip(ClipData.newPlainText("before", "before"));

            TerminalClipboardRequest request = new TerminalClipboardRequest("c",
                TerminalClipboardRequest.Kind.WRITE, "First");
            long id = enqueuePendingWrite(session, request);
            client.onClipboardWriteRequested(session, id, request);
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            Assert.assertNotNull(dialog);
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            Assert.assertEquals("First", manager.getPrimaryClip().getItemAt(0).getText().toString());
            Assert.assertFalse(mProperties.areTerminalClipboardWritesAlwaysAllowed());
            Assert.assertFalse(policyBoolean(session, "clipboardWritesAlwaysAllowed"));

            Method write = TerminalSession.class.getDeclaredMethod("writeClipboardForKitty",
                int.class, String[].class, byte[][].class, String.class, boolean.class, boolean.class);
            write.setAccessible(true);
            Object result = write.invoke(session, 0, new String[]{"text/plain"},
                new byte[][]{new byte[]{'S', 'e', 'c', 'o', 'n', 'd'}}, "app", false, false);
            Field status = result.getClass().getDeclaredField("status");
            status.setAccessible(true);
            Assert.assertEquals(3, status.getInt(result));
        } finally {
            Assert.assertTrue(blockedTemp.delete());
        }
    }

    @Test
    public void alwaysAllowRejectsExistingPrimaryPathsAndDoesNotReplaceThem() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File dir = Files.createTempDirectory("termux-clipboard-primary").toFile();

        File target = new File(dir, "target.properties");
        Files.write(target.toPath(), "keep=1\n".getBytes(StandardCharsets.UTF_8));
        File symlink = new File(dir, "symlink.properties");
        Files.createSymbolicLink(symlink.toPath(), target.toPath());
        assertAlwaysAllowRejected(context, dir, symlink);
        Assert.assertTrue(Files.isSymbolicLink(symlink.toPath()));
        Assert.assertEquals("keep=1\n", readText(target));

        File missingTarget = new File(dir, "missing-target.properties");
        File dangling = new File(dir, "dangling.properties");
        Files.createSymbolicLink(dangling.toPath(), missingTarget.toPath());
        assertAlwaysAllowRejected(context, dir, dangling);
        Assert.assertTrue(Files.isSymbolicLink(dangling.toPath()));
        Assert.assertFalse(missingTarget.exists());

        File directory = new File(dir, "directory.properties");
        Assert.assertTrue(directory.mkdirs());
        assertAlwaysAllowRejected(context, dir, directory);
        Assert.assertTrue(directory.isDirectory());
        Assert.assertEquals(0, directory.listFiles().length);

        File unreadable = new File(dir, "unreadable.properties");
        Files.write(unreadable.toPath(), "keep=2\n".getBytes(StandardCharsets.UTF_8));
        Assert.assertTrue(unreadable.setReadable(false));
        try {
            assertAlwaysAllowRejected(context, dir, unreadable);
        } finally {
            Assert.assertTrue(unreadable.setReadable(true));
        }
        Assert.assertEquals("keep=2\n", readText(unreadable));
    }

    private void assertAlwaysAllowRejected(Context context, File dir, File primary) throws Exception {
        File missingLoaded = new File(dir, "missing.properties");
        TerminalTestProperties.setPropertiesFile(mProperties, missingLoaded);
        Assert.assertNull(mProperties.getPropertiesFile());
        Assert.assertFalse(TerminalClipboard.setWritesAlwaysAllowed(context, true, primary));
        Assert.assertFalse(mProperties.areTerminalClipboardWritesAlwaysAllowed());
        Assert.assertFalse(missingLoaded.exists());
        Assert.assertFalse(new File(primary.getPath() + ".tmp").exists());
    }

    private static String readText(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void backgroundAndUnavailableClipboardWritesFail() throws Exception {
        TermuxActivity activity = buildVisibleActivity();
        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
        TerminalSession session = newSession(client);
        ClipboardManager manager = clipboard(activity);
        manager.setPrimaryClip(ClipData.newPlainText("before", "before"));
        TerminalClipboardRequest request = new TerminalClipboardRequest("c",
            TerminalClipboardRequest.Kind.WRITE, "Background");

        Field visible = TermuxActivity.class.getDeclaredField("mIsVisible");
        visible.setAccessible(true);
        visible.setBoolean(activity, false);
        Assert.assertFalse(client.onClipboardWrite(session, request));
        Assert.assertEquals("before", manager.getPrimaryClip().getItemAt(0).getText().toString());

        Context noClipboard = new ContextWrapper(activity) {
            @Override
            public Object getSystemService(String name) {
                if (Context.CLIPBOARD_SERVICE.equals(name)) return null;
                return super.getSystemService(name);
            }
        };
        Assert.assertFalse(TerminalClipboard.apply(noClipboard, request));

        boolean[] offMainResult = new boolean[1];
        Thread worker = new Thread(() ->
            offMainResult[0] = TerminalClipboard.apply(activity, request));
        worker.start();
        worker.join();
        Assert.assertFalse(offMainResult[0]);
        Assert.assertEquals("before", manager.getPrimaryClip().getItemAt(0).getText().toString());
    }

    @Test
    public void readImagePngAcceptsContentPngForImageAndUriListMimes() throws Exception {
        TermuxActivity activity = buildVisibleActivity();
        ClipboardManager manager = clipboard(activity);
        byte[] png = png(2, 3);

        Uri imageUri = Uri.parse("content://com.termux.test/image/1");
        registerContent(activity, imageUri, png);
        manager.setPrimaryClip(imageClip(activity, imageUri, "image/png"));
        Assert.assertArrayEquals(png, TerminalClipboard.readImagePng(activity));

        Uri listUri = Uri.parse("content://com.termux.test/image/2");
        registerContent(activity, listUri, png);
        manager.setPrimaryClip(imageClip(activity, listUri,
            ClipDescription.MIMETYPE_TEXT_URILIST));
        Assert.assertArrayEquals(png, TerminalClipboard.readImagePng(activity));
    }

    @Test
    public void readImagePngRejectsInvalidOversizedAndNonContentClips() throws Exception {
        TermuxActivity activity = buildVisibleActivity();
        ClipboardManager manager = clipboard(activity);

        Uri notPngUri = Uri.parse("content://com.termux.test/image/not-png");
        registerContent(activity, notPngUri, "not a png".getBytes(StandardCharsets.UTF_8));
        manager.setPrimaryClip(imageClip(activity, notPngUri, "image/png"));
        Assert.assertNull(TerminalClipboard.readImagePng(activity));

        byte[] oversized = new byte[TerminalClipboard.MAX_IMAGE_PNG_BYTES + 1];
        System.arraycopy(png(1, 1), 0, oversized, 0, png(1, 1).length);
        Uri oversizedUri = Uri.parse("content://com.termux.test/image/oversized");
        registerContent(activity, oversizedUri, oversized);
        manager.setPrimaryClip(imageClip(activity, oversizedUri, "image/png"));
        Assert.assertNull(TerminalClipboard.readImagePng(activity));

        Uri wideUri = Uri.parse("content://com.termux.test/image/wide");
        registerContent(activity, wideUri, png(4097, 1));
        manager.setPrimaryClip(imageClip(activity, wideUri, "image/png"));
        Assert.assertNull(TerminalClipboard.readImagePng(activity));

        Uri pixelsUri = Uri.parse("content://com.termux.test/image/pixels");
        registerContent(activity, pixelsUri, png(2048, 2048));
        manager.setPrimaryClip(imageClip(activity, pixelsUri, "image/png"));
        Assert.assertNull(TerminalClipboard.readImagePng(activity));

        Uri fileUri = Uri.parse("file:///tmp/image.png");
        manager.setPrimaryClip(imageClip(activity, fileUri, "image/png"));
        Assert.assertNull(TerminalClipboard.readImagePng(activity));

        Uri missingUri = Uri.parse("content://com.termux.test/image/missing");
        manager.setPrimaryClip(imageClip(activity, missingUri, "image/png"));
        Assert.assertNull(TerminalClipboard.readImagePng(activity));

        Assert.assertNull(TerminalClipboard.readImagePng(null));
    }

    @Test
    public void readTextNeverCoercesImageClipUris() throws Exception {
        TermuxActivity activity = buildVisibleActivity();
        ClipboardManager manager = clipboard(activity);
        Uri uri = Uri.parse("content://com.termux.test/image/1");
        manager.setPrimaryClip(imageClip(activity, uri, "image/png"));
        Assert.assertNull(TerminalClipboard.read(activity));

        manager.setPrimaryClip(imageClip(activity, uri, ClipDescription.MIMETYPE_TEXT_URILIST));
        Assert.assertNull(TerminalClipboard.read(activity));
    }

    @Test
    public void readClipboardImageForKittyRespectsVisibilityThreadAndPolicy() throws Exception {
        TermuxActivity activity = buildVisibleActivity();
        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
        TerminalSession session = newSession(client);
        byte[] png = png(1, 1);
        Uri uri = Uri.parse("content://com.termux.test/image/kitty");
        registerContent(activity, uri, png);
        clipboard(activity).setPrimaryClip(imageClip(activity, uri, "image/png"));

        Assert.assertArrayEquals(png, client.readClipboardImageForKitty(session, "c"));

        AtomicReference<byte[]> offMain = new AtomicReference<>(new byte[0]);
        Thread worker = new Thread(() ->
            offMain.set(client.readClipboardImageForKitty(session, "c")));
        worker.start();
        worker.join();
        Assert.assertNull(offMain.get());

        Field visible = TermuxActivity.class.getDeclaredField("mIsVisible");
        visible.setAccessible(true);
        visible.setBoolean(activity, false);
        Assert.assertNull(client.readClipboardImageForKitty(session, "c"));

        Method read = TerminalSession.class.getDeclaredMethod("readClipboardForKitty",
            int.class, String[].class, boolean.class, String.class, boolean.class, boolean.class);
        read.setAccessible(true);
        Object denied = read.invoke(session, 0, new String[]{"image/png"}, false, "app", false, false);
        Field status = denied.getClass().getDeclaredField("status");
        status.setAccessible(true);
        Assert.assertEquals(1, status.getInt(denied));

        visible.setBoolean(activity, true);
        session.setClipboardReadsEnabled(true);
        registerContent(activity, uri, png);
        Object allowed = read.invoke(session, 0, new String[]{"image/png"}, false, "app", false, false);
        Assert.assertEquals(0, status.getInt(allowed));
        Field imagePng = allowed.getClass().getDeclaredField("imagePng");
        imagePng.setAccessible(true);
        Assert.assertArrayEquals(png, (byte[]) imagePng.get(allowed));
    }

}
