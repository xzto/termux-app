package com.termux.app.api.file;

import android.app.AlertDialog;
import android.app.Application;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;

import com.termux.R;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.fakes.BaseCursor;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowInstrumentation;
import org.robolectric.shadows.ShadowToast;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class FileReceiverActivityTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String mPreviousReceiveDir;

    @Before
    public void saveReceiveDir() {
        mPreviousReceiveDir = FileReceiverActivity.TERMUX_RECEIVEDIR;
    }

    @After
    public void restoreReceiveDir() {
        FileReceiverActivity.TERMUX_RECEIVEDIR = mPreviousReceiveDir;
    }

    @Test
    public void testIsSharedTextAnUrl() {
        List<String> validUrls = new ArrayList<>();
        validUrls.add("http://example.com");
        validUrls.add("https://example.com");
        validUrls.add("https://example.com/path/parameter=foo");
        validUrls.add("magnet:?xt=urn:btih:d540fc48eb12f2833163eed6421d449dd8f1ce1f&dn=Ubuntu+desktop+19.04+%2864bit%29&tr=udp%3A%2F%2Ftracker.openbittorrent.com%3A80&tr=udp%3A%2F%2Ftracker.publicbt.com%3A80&tr=udp%3A%2F%2Ftracker.ccc.de%3A80");
        for (String url : validUrls) {
            Assert.assertTrue(FileReceiverActivity.isSharedTextAnUrl(url));
        }

        List<String> invalidUrls = new ArrayList<>();
        invalidUrls.add("a test with example.com");
        invalidUrls.add("");
        invalidUrls.add(null);
        for (String url : invalidUrls) {
            Assert.assertFalse(FileReceiverActivity.isSharedTextAnUrl(url));
        }
    }

    @Test
    public void testIsShareCopyPathAliasIntent() {
        ComponentName copyPathAlias = new ComponentName("com.termux",
            FileReceiverActivity.FILE_SHARE_COPY_PATH_ACTIVITY_CLASS_NAME);
        Intent aliasIntent = new Intent(Intent.ACTION_SEND);
        aliasIntent.setComponent(copyPathAlias);
        Assert.assertTrue(FileReceiverActivity.isShareCopyPathAliasIntent(aliasIntent));

        Intent shareIntent = new Intent(Intent.ACTION_SEND);
        shareIntent.setComponent(new ComponentName("com.termux",
            "com.termux.app.api.file.FileShareReceiverActivity"));
        Assert.assertFalse(FileReceiverActivity.isShareCopyPathAliasIntent(shareIntent));

        Assert.assertFalse(FileReceiverActivity.isShareCopyPathAliasIntent(new Intent(Intent.ACTION_SEND)));
        Assert.assertFalse(FileReceiverActivity.isShareCopyPathAliasIntent(null));
    }

    @Test
    public void testSanitizeShareFileName() {
        Assert.assertEquals("shared-file", FileReceiverActivity.sanitizeShareFileName(null));
        Assert.assertEquals("shared-file", FileReceiverActivity.sanitizeShareFileName(""));
        Assert.assertEquals("shared-file", FileReceiverActivity.sanitizeShareFileName("   "));
        Assert.assertEquals("shared-file", FileReceiverActivity.sanitizeShareFileName("."));
        Assert.assertEquals("shared-file", FileReceiverActivity.sanitizeShareFileName(".."));
        Assert.assertEquals("shared-file", FileReceiverActivity.sanitizeShareFileName("../"));
        Assert.assertEquals("shared-file", FileReceiverActivity.sanitizeShareFileName("bad\0name"));
        Assert.assertEquals("passwd", FileReceiverActivity.sanitizeShareFileName("../../etc/passwd"));
        Assert.assertEquals("bar.txt", FileReceiverActivity.sanitizeShareFileName("foo/bar.txt"));
        Assert.assertEquals("bar.txt", FileReceiverActivity.sanitizeShareFileName("C:\\tmp\\bar.txt"));
        Assert.assertEquals("note.txt", FileReceiverActivity.sanitizeShareFileName(" note.txt "));
    }

    @Test
    public void testShareCopyPathAliasIsExportedShareTarget() {
        PackageManager packageManager = RuntimeEnvironment.getApplication().getPackageManager();
        Intent sendIntent = new Intent(Intent.ACTION_SEND);
        sendIntent.setType("text/plain");

        ResolveInfo copyPathInfo = null;
        for (ResolveInfo info : packageManager.queryIntentActivities(sendIntent, PackageManager.MATCH_DEFAULT_ONLY)) {
            if (FileReceiverActivity.FILE_SHARE_COPY_PATH_ACTIVITY_CLASS_NAME.equals(info.activityInfo.name)) {
                copyPathInfo = info;
                break;
            }
        }

        Assert.assertNotNull(copyPathInfo);
        Assert.assertEquals(RuntimeEnvironment.getApplication().getString(R.string.action_file_share_copy_path),
            copyPathInfo.loadLabel(packageManager).toString());
    }

    @Test
    public void testShareTextSavesAndCopiesPathWithoutStartingService() throws Exception {
        File receiveDir = tempFolder.newFolder("downloads");
        FileReceiverActivity.TERMUX_RECEIVEDIR = receiveDir.getAbsolutePath();

        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_SUBJECT, "notes");
        intent.putExtra(Intent.EXTRA_TEXT, "hello termux");
        FileReceiverActivity activity = launchShareCopyPath(intent);

        File saved = new File(receiveDir, "notes.txt");
        Assert.assertTrue(saved.exists());
        Assert.assertEquals("hello termux", readText(saved));
        Assert.assertTrue(activity.isFinishing());
        assertClipboardAndToast(activity, saved.getAbsolutePath());
        assertNoStartedServices();
    }

    @Test
    public void testShareContentUriSanitizesDisplayNameAndCopiesPath() throws Exception {
        File receiveDir = tempFolder.newFolder("downloads");
        FileReceiverActivity.TERMUX_RECEIVEDIR = receiveDir.getAbsolutePath();

        Uri uri = Uri.parse("content://com.example.shared/file/1");
        ShadowContentResolver contentResolver = Shadows.shadowOf(RuntimeEnvironment.getApplication().getContentResolver());
        contentResolver.setCursor(uri, new BaseCursor() {
            @Override
            public int getCount() {
                return 1;
            }

            @Override
            public boolean moveToFirst() {
                return true;
            }

            @Override
            public int getColumnIndex(String columnName) {
                return OpenableColumns.DISPLAY_NAME.equals(columnName) ? 0 : -1;
            }

            @Override
            public String getString(int columnIndex) {
                return "../../escape.txt";
            }

            @Override
            public void close() {
            }
        });
        contentResolver.registerInputStream(uri,
            new ByteArrayInputStream("content bytes".getBytes(StandardCharsets.UTF_8)));

        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        FileReceiverActivity activity = launchShareCopyPath(intent);

        File saved = new File(receiveDir, "escape.txt");
        Assert.assertTrue(saved.exists());
        Assert.assertEquals("content bytes", readText(saved));
        Assert.assertFalse(new File(tempFolder.getRoot(), "escape.txt").exists());
        Assert.assertTrue(activity.isFinishing());
        assertClipboardAndToast(activity, saved.getAbsolutePath());
        assertNoStartedServices();
    }

    @Test
    public void testShareFileUriSavesAndCopiesPath() throws Exception {
        File receiveDir = tempFolder.newFolder("downloads");
        FileReceiverActivity.TERMUX_RECEIVEDIR = receiveDir.getAbsolutePath();

        File source = new File(tempFolder.getRoot(), "source.txt");
        try (FileOutputStream out = new FileOutputStream(source)) {
            out.write("file bytes".getBytes(StandardCharsets.UTF_8));
        }

        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setData(Uri.fromFile(source));
        FileReceiverActivity activity = launchShareCopyPath(intent);

        File saved = new File(receiveDir, "source.txt");
        Assert.assertTrue(saved.exists());
        Assert.assertEquals("file bytes", readText(saved));
        Assert.assertTrue(activity.isFinishing());
        assertClipboardAndToast(activity, saved.getAbsolutePath());
        assertNoStartedServices();
    }

    @Test
    public void testNameDialogCopyPathSavesAndCopiesPathWithoutStartingService() throws Exception {
        File receiveDir = tempFolder.newFolder("downloads");
        FileReceiverActivity.TERMUX_RECEIVEDIR = receiveDir.getAbsolutePath();

        Uri uri = Uri.parse("content://com.example.shared/file/2");
        ShadowContentResolver contentResolver = Shadows.shadowOf(RuntimeEnvironment.getApplication().getContentResolver());
        contentResolver.registerInputStream(uri,
            new ByteArrayInputStream("image bytes".getBytes(StandardCharsets.UTF_8)));

        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("image/png");
        intent.putExtra(Intent.EXTRA_TITLE, "../../photo.png");
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        ActivityController<FileReceiverActivity> controller =
            Robolectric.buildActivity(FileReceiverActivity.class, intent).create().start().resume();
        FileReceiverActivity activity = controller.get();

        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        Assert.assertNotNull(dialog.getButton(DialogInterface.BUTTON_POSITIVE));
        Assert.assertNotNull(dialog.getButton(DialogInterface.BUTTON_NEUTRAL));
        Assert.assertNotNull(dialog.getButton(DialogInterface.BUTTON_NEGATIVE));

        Button copyPathButton = findButtonByText(dialog, activity.getString(R.string.action_file_received_copy_path));
        Assert.assertNotNull(copyPathButton);
        copyPathButton.performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        File saved = new File(receiveDir, "photo.png");
        Assert.assertTrue(saved.exists());
        Assert.assertEquals("image bytes", readText(saved));
        Assert.assertFalse(new File(tempFolder.getRoot(), "photo.png").exists());
        Assert.assertTrue(activity.isFinishing());
        assertClipboardAndToast(activity, saved.getAbsolutePath());
        assertNoStartedServices();
    }

    @Test
    public void testShareTextWithoutSubjectUsesFallbackFileName() throws Exception {
        File receiveDir = tempFolder.newFolder("downloads");
        FileReceiverActivity.TERMUX_RECEIVEDIR = receiveDir.getAbsolutePath();

        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TEXT, "untitled");
        launchShareCopyPath(intent);

        Assert.assertTrue(new File(receiveDir, FileReceiverActivity.DEFAULT_SHARED_FILE_NAME).exists());
    }

    private FileReceiverActivity launchShareCopyPath(Intent intent) {
        Application application = RuntimeEnvironment.getApplication();
        intent.setComponent(new ComponentName(application.getPackageName(),
            FileReceiverActivity.FILE_SHARE_COPY_PATH_ACTIVITY_CLASS_NAME));
        ActivityController<FileReceiverActivity> controller =
            Robolectric.buildActivity(FileReceiverActivity.class, intent).create().start().resume();
        return controller.get();
    }

    private void assertClipboardAndToast(FileReceiverActivity activity, String expectedPath) {
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        Assert.assertNotNull(clipboard.getPrimaryClip());
        Assert.assertEquals(expectedPath, clipboard.getPrimaryClip().getItemAt(0).getText().toString());
        Assert.assertEquals(expectedPath, ShadowToast.getTextOfLatestToast());
    }

    private static void assertNoStartedServices() throws Exception {
        Method getAllStartedServices = ShadowInstrumentation.class.getDeclaredMethod("getAllStartedServices");
        getAllStartedServices.setAccessible(true);
        List<?> services = (List<?>) getAllStartedServices.invoke(
            Shadows.shadowOf(ShadowInstrumentation.getInstrumentation()));
        Assert.assertTrue("Unexpected started services: " + services,
            services == null || services.isEmpty());
    }

    private static String readText(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static Button findButtonByText(AlertDialog dialog, String text) {
        return findButtonByText(dialog.getWindow().getDecorView(), text);
    }

    private static Button findButtonByText(View view, String text) {
        if (view instanceof Button && text.contentEquals(((Button) view).getText())) {
            return (Button) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                Button found = findButtonByText(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

}
