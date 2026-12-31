package com.termux.app.api.file;

import android.app.AlertDialog;
import android.app.Application;
import android.content.ClipData;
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
import android.widget.EditText;
import android.widget.TextView;

import com.termux.R;
import com.termux.app.TermuxActivity;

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
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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
        assertClipboardAndToast(activity, saved.getAbsolutePath(), "Copied path to clipboard");
        assertTermuxActivityStarted(activity);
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
        assertClipboardAndToast(activity, saved.getAbsolutePath(), "Copied path to clipboard");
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
        assertClipboardAndToast(activity, saved.getAbsolutePath(), "Copied path to clipboard");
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
        Assert.assertNotNull(dialog.findViewById(R.id.dialog_edit));
        Assert.assertNotNull(dialog.findViewById(R.id.dialog_open_directory));
        Assert.assertNotNull(dialog.findViewById(R.id.dialog_cancel));

        Button copyPathButton = findButtonByText(dialog, activity.getString(R.string.action_file_received_copy_path));
        Assert.assertNotNull(copyPathButton);
        copyPathButton.performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        File saved = new File(receiveDir, "photo.png");
        Assert.assertTrue(saved.exists());
        Assert.assertEquals("image bytes", readText(saved));
        Assert.assertFalse(new File(tempFolder.getRoot(), "photo.png").exists());
        Assert.assertTrue(activity.isFinishing());
        assertClipboardAndToast(activity, saved.getAbsolutePath(), "Copied path to clipboard");
        assertTermuxActivityStarted(activity);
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

    @Test
    public void testShareTargetsAcceptSendMultiple() {
        PackageManager packageManager = RuntimeEnvironment.getApplication().getPackageManager();
        Intent intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
        intent.setType("text/plain");

        Set<String> resolvedNames = new HashSet<>();
        for (ResolveInfo info : packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)) {
            resolvedNames.add(info.activityInfo.name);
        }

        Assert.assertTrue(resolvedNames.contains("com.termux.app.api.file.FileShareReceiverActivity"));
        Assert.assertTrue(resolvedNames.contains(FileReceiverActivity.FILE_SHARE_COPY_PATH_ACTIVITY_CLASS_NAME));
    }

    @Test
    public void testSanitizeShareDirNameAndUniqueFileNames() {
        Assert.assertEquals("shared-files", FileReceiverActivity.sanitizeShareDirName(null));
        Assert.assertEquals("shared-files", FileReceiverActivity.sanitizeShareDirName(""));
        Assert.assertEquals("shared-files", FileReceiverActivity.sanitizeShareDirName("../"));
        Assert.assertEquals("shared-files", FileReceiverActivity.sanitizeShareDirName(".."));
        Assert.assertEquals("batch", FileReceiverActivity.sanitizeShareDirName(" ../../batch "));
        Assert.assertEquals("batch", FileReceiverActivity.sanitizeShareDirName("C:\\tmp\\batch"));

        Set<String> usedNames = new HashSet<>();
        Assert.assertEquals("same.txt", FileReceiverActivity.uniqueShareFileName("same.txt", usedNames));
        usedNames.add("same.txt");
        Assert.assertEquals("same-1.txt", FileReceiverActivity.uniqueShareFileName("same.txt", usedNames));
        usedNames.add("same-1.txt");
        Assert.assertEquals("same-2.txt", FileReceiverActivity.uniqueShareFileName("same.txt", usedNames));
        Assert.assertEquals("noext", FileReceiverActivity.uniqueShareFileName("noext", usedNames));
        usedNames.add("noext");
        Assert.assertEquals("noext-1", FileReceiverActivity.uniqueShareFileName("noext", usedNames));
        Assert.assertEquals("shared-file", FileReceiverActivity.uniqueShareFileName("../", usedNames));
    }

    @Test
    public void testCreateUniqueShareDirAddsSuffixOnCollision() throws Exception {
        File receiveDir = tempFolder.newFolder("downloads");

        File first = FileReceiverActivity.createUniqueShareDir(receiveDir, "batch");
        File second = FileReceiverActivity.createUniqueShareDir(receiveDir, "batch");
        File third = FileReceiverActivity.createUniqueShareDir(receiveDir, "../batch");

        Assert.assertEquals("batch", first.getName());
        Assert.assertEquals("batch-1", second.getName());
        Assert.assertEquals("batch-2", third.getName());
        Assert.assertTrue(first.isDirectory());
        Assert.assertTrue(second.isDirectory());
        Assert.assertTrue(third.isDirectory());
    }

    @Test
    public void testShellQuotedPathList() {
        File dir = new File("/tmp/termux share");
        List<File> files = Arrays.asList(new File(dir, "a.txt"), new File(dir, "it's got space.txt"));

        Assert.assertEquals("'/tmp/termux share/a.txt' '/tmp/termux share/it'\\''s got space.txt'",
            FileReceiverActivity.formatShellQuotedPathList(files));
        Assert.assertEquals("'it'\\''s'", FileReceiverActivity.shellQuotePath("it's"));
        Assert.assertEquals("''", FileReceiverActivity.shellQuotePath(""));
    }

    @Test
    public void testCollectSharedUrisFromExtraStreamAndClipData() {
        Uri uri1 = Uri.parse("content://com.example.multi/1");
        Uri uri2 = Uri.parse("content://com.example.multi/2");
        Uri uri3 = Uri.parse("content://com.example.multi/3");

        ArrayList<Uri> streamUris = new ArrayList<>();
        streamUris.add(uri1);
        streamUris.add(uri2);
        Intent intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
        intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, streamUris);
        ClipData clipData = ClipData.newRawUri("shared", uri2);
        clipData.addItem(new ClipData.Item(uri3));
        intent.setClipData(clipData);

        Assert.assertEquals(Arrays.asList(uri1, uri2, uri3), FileReceiverActivity.collectSharedUris(intent));

        Intent singleIntent = new Intent(Intent.ACTION_SEND);
        singleIntent.putExtra(Intent.EXTRA_STREAM, uri1);
        Assert.assertEquals(Arrays.asList(uri1), FileReceiverActivity.collectSharedUris(singleIntent));
    }

    @Test
    public void testMultiShareCopyPathSavesToUniqueSubdirAndCopiesQuotedPaths() throws Exception {
        File receiveDir = tempFolder.newFolder("downloads");
        FileReceiverActivity.TERMUX_RECEIVEDIR = receiveDir.getAbsolutePath();

        Uri uri1 = registerContentUri("content://com.example.multi/one", "../../one.txt", "first");
        Uri uri2 = registerContentUri("content://com.example.multi/two", "two.txt", "second");
        Intent intent = buildMultiFileIntent("batch", uri1, uri2);
        FileReceiverActivity activity = launchShareCopyPath(intent);

        File subdir = new File(receiveDir, "batch");
        File saved1 = new File(subdir, "one.txt");
        File saved2 = new File(subdir, "two.txt");
        Assert.assertTrue(saved1.exists());
        Assert.assertTrue(saved2.exists());
        Assert.assertEquals("first", readText(saved1));
        Assert.assertEquals("second", readText(saved2));
        Assert.assertFalse(new File(tempFolder.getRoot(), "one.txt").exists());
        Assert.assertTrue(activity.isFinishing());
        assertClipboardAndToast(activity,
            FileReceiverActivity.formatShellQuotedPathList(Arrays.asList(saved1, saved2)),
            "Copied 2 paths to clipboard");
        assertTermuxActivityStarted(activity);
        assertNoStartedServices();
    }

    @Test
    public void testMultiShareSanitizesDirAndResolvesFilenameCollisions() throws Exception {
        File receiveDir = tempFolder.newFolder("downloads");
        FileReceiverActivity.TERMUX_RECEIVEDIR = receiveDir.getAbsolutePath();

        Uri uri1 = registerContentUri("content://com.example.multi/a", "../../same.txt", "first");
        Uri uri2 = registerContentUri("content://com.example.multi/b", "same.txt", "second");
        Intent intent = buildMultiFileIntent("../videos", uri1, uri2);
        launchShareCopyPath(intent);

        File subdir = new File(receiveDir, "videos");
        Assert.assertTrue(new File(subdir, "same.txt").exists());
        Assert.assertTrue(new File(subdir, "same-1.txt").exists());
        Assert.assertEquals("first", readText(new File(subdir, "same.txt")));
        Assert.assertEquals("second", readText(new File(subdir, "same-1.txt")));
        Assert.assertFalse(new File(tempFolder.getRoot(), "videos").exists());
    }

    @Test
    public void testMultiShareUsesClipDataWhenExtraStreamIsAbsent() throws Exception {
        File receiveDir = tempFolder.newFolder("downloads");
        FileReceiverActivity.TERMUX_RECEIVEDIR = receiveDir.getAbsolutePath();

        Uri uri1 = registerContentUri("content://com.example.multi/clip1", "clip1.txt", "one");
        Uri uri2 = registerContentUri("content://com.example.multi/clip2", "clip2.txt", "two");
        Intent intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
        intent.setType("text/plain");
        ClipData clipData = ClipData.newRawUri("shared", uri1);
        clipData.addItem(new ClipData.Item(uri2));
        intent.setClipData(clipData);
        launchShareCopyPath(intent);

        File subdir = new File(receiveDir, FileReceiverActivity.DEFAULT_SHARED_FILES_DIR_NAME);
        Assert.assertTrue(new File(subdir, "clip1.txt").exists());
        Assert.assertTrue(new File(subdir, "clip2.txt").exists());
    }

    @Test
    public void testMultiShareShowsDialogAndCopiesPaths() throws Exception {
        File receiveDir = tempFolder.newFolder("downloads");
        FileReceiverActivity.TERMUX_RECEIVEDIR = receiveDir.getAbsolutePath();

        Uri uri1 = registerContentUri("content://com.example.multi/dialog1", "first.txt", "one");
        Uri uri2 = registerContentUri("content://com.example.multi/dialog2", "second.txt", "two");
        Intent intent = buildMultiFileIntent("dialog-batch", uri1, uri2);
        ActivityController<FileReceiverActivity> controller =
            Robolectric.buildActivity(FileReceiverActivity.class, intent).create().start().resume();
        FileReceiverActivity activity = controller.get();

        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        Button copyPathsButton = findButtonByText(dialog, activity.getString(R.string.action_file_received_copy_paths));
        Assert.assertNotNull(copyPathsButton);
        copyPathsButton.performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        File subdir = new File(receiveDir, "dialog-batch");
        File saved1 = new File(subdir, "first.txt");
        File saved2 = new File(subdir, "second.txt");
        Assert.assertTrue(saved1.exists());
        Assert.assertTrue(saved2.exists());
        Assert.assertTrue(activity.isFinishing());
        assertClipboardAndToast(activity,
            FileReceiverActivity.formatShellQuotedPathList(Arrays.asList(saved1, saved2)),
            "Copied 2 paths to clipboard");
        assertTermuxActivityStarted(activity);
        assertNoStartedServices();
    }

    @Test
    public void testSingleShareDialogShowsConsistentTitleAndActions() throws Exception {
        File receiveDir = tempFolder.newFolder("downloads");
        FileReceiverActivity.TERMUX_RECEIVEDIR = receiveDir.getAbsolutePath();

        Uri uri = registerContentUri("content://com.example.single/dialog", "photo.png", "image");
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("image/png");
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        ActivityController<FileReceiverActivity> controller =
            Robolectric.buildActivity(FileReceiverActivity.class, intent).create().start().resume();
        FileReceiverActivity activity = controller.get();

        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        TextView titleView = dialog.findViewById(R.id.dialog_title);
        Assert.assertNotNull(titleView);
        Assert.assertEquals(activity.getString(R.string.title_file_received), titleView.getText().toString());
        EditText input = dialog.findViewById(R.id.dialog_input);
        Assert.assertNotNull(input);
        Assert.assertEquals("photo.png", input.getText().toString());
        Assert.assertEquals(0, input.getSelectionStart());
        Assert.assertEquals("photo.png".length(), input.getSelectionEnd());
        Button editButton = dialog.findViewById(R.id.dialog_edit);
        Assert.assertNotNull(editButton);
        Assert.assertEquals(activity.getString(R.string.action_file_received_edit),
            editButton.getText().toString());
        Button openDirectoryButton = dialog.findViewById(R.id.dialog_open_directory);
        Assert.assertNotNull(openDirectoryButton);
        Assert.assertEquals(activity.getString(R.string.action_file_received_open_directory),
            openDirectoryButton.getText().toString());
        Button cancelButton = dialog.findViewById(R.id.dialog_cancel);
        Assert.assertNotNull(cancelButton);
        Assert.assertEquals(activity.getString(android.R.string.cancel),
            cancelButton.getText().toString());
        Button copyPathButton = dialog.findViewById(R.id.dialog_copy_path);
        Assert.assertNotNull(copyPathButton);
        Assert.assertEquals(activity.getString(R.string.action_file_received_copy_path),
            copyPathButton.getText().toString());
    }

    @Test
    public void testMultiShareDialogShowsDestinationAndFileNames() throws Exception {
        File receiveDir = tempFolder.newFolder("downloads");
        FileReceiverActivity.TERMUX_RECEIVEDIR = receiveDir.getAbsolutePath();

        Uri uri1 = registerContentUri("content://com.example.multi/title1", "first.txt", "one");
        Uri uri2 = registerContentUri("content://com.example.multi/title2", "second.txt", "two");
        Intent intent = buildMultiFileIntent("dialog-batch", uri1, uri2);
        ActivityController<FileReceiverActivity> controller =
            Robolectric.buildActivity(FileReceiverActivity.class, intent).create().start().resume();
        FileReceiverActivity activity = controller.get();

        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        Assert.assertNotNull(findTextViewContaining(dialog, activity.getString(R.string.title_files_received)));
        TextView messageView = findTextViewContaining(dialog, "first.txt");
        Assert.assertNotNull(messageView);
        String message = messageView.getText().toString();
        Assert.assertTrue(message.contains("~/downloads/dialog-batch/"));
        Assert.assertTrue(message.contains("first.txt"));
        Assert.assertTrue(message.contains("second.txt"));
        Assert.assertEquals(activity.getString(R.string.action_file_received_open_directory),
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).getText().toString());
        Assert.assertEquals(activity.getString(R.string.action_file_received_copy_paths),
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE).getText().toString());
    }

    @Test
    public void testFormatSavedFilesMessageListsDestinationAndNames() {
        File dir = new File(tempFolder.getRoot(), "downloads/batch");
        List<File> files = Arrays.asList(new File(dir, "first.txt"), new File(dir, "second.txt"));
        Assert.assertEquals("~/downloads/batch/\n  first.txt\n  second.txt",
            FileReceiverActivity.formatSavedFilesMessage(files));
    }

    @Test
    public void testMultiShareFailureCleansUpPartialDirectory() throws Exception {
        File receiveDir = tempFolder.newFolder("downloads");
        FileReceiverActivity.TERMUX_RECEIVEDIR = receiveDir.getAbsolutePath();

        Uri uri1 = registerContentUri("content://com.example.multi/ok", "ok.txt", "one");
        Uri uri2 = Uri.parse("content://com.example.multi/fail");
        ShadowContentResolver contentResolver = Shadows.shadowOf(RuntimeEnvironment.getApplication().getContentResolver());
        contentResolver.registerInputStream(uri2, new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("read failed");
            }
        });

        Intent intent = buildMultiFileIntent("broken", uri1, uri2);
        FileReceiverActivity activity = launchShareCopyPath(intent);

        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        Assert.assertTrue(clipboard == null || clipboard.getPrimaryClip() == null);
        Assert.assertEquals(0, receiveDir.listFiles().length);
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        Button okButton = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        Assert.assertNotNull(okButton);
        okButton.performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertTrue(activity.isFinishing());
        assertNoStartedServices();
    }

    @Test
    public void testMultiShareRejectsTooManyFilesBeforeCreatingDirectory() throws Exception {
        File receiveDir = tempFolder.newFolder("downloads");
        FileReceiverActivity.TERMUX_RECEIVEDIR = receiveDir.getAbsolutePath();

        ArrayList<Uri> uris = new ArrayList<>();
        for (int i = 0; i <= FileReceiverActivity.MAX_SHARED_FILES; i++) {
            uris.add(Uri.parse("content://com.example.multi/too-many/" + i));
        }
        Intent intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TITLE, "too-many");
        intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        launchShareCopyPath(intent);

        Assert.assertEquals(0, receiveDir.listFiles().length);
        Assert.assertNotNull(ShadowAlertDialog.getLatestAlertDialog());
    }

    @Test
    public void testCopyStreamToFileWithLimitRejectsOversizedAndCleansTemp() throws Exception {
        File dir = tempFolder.newFolder("limit");
        File outFile = new File(dir, "large.bin");

        try {
            FileReceiverActivity.copyStreamToFileWithLimit(
                new ByteArrayInputStream(new byte[10]), outFile, 4);
            Assert.fail("Expected IOException for oversized stream");
        } catch (IOException expected) {
        }

        Assert.assertFalse(outFile.exists());
        Assert.assertEquals(0, dir.listFiles().length);
    }

    private static Intent buildMultiFileIntent(String title, Uri... uris) {
        Intent intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TITLE, title);
        ArrayList<Uri> uriList = new ArrayList<>();
        uriList.addAll(Arrays.asList(uris));
        intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uriList);
        return intent;
    }

    private static Uri registerContentUri(String uriString, String displayName, String content) {
        Uri uri = Uri.parse(uriString);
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
                return displayName;
            }

            @Override
            public void close() {
            }
        });
        contentResolver.registerInputStream(uri,
            new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
        return uri;
    }

    private FileReceiverActivity launchShareCopyPath(Intent intent) {
        Application application = RuntimeEnvironment.getApplication();
        intent.setComponent(new ComponentName(application.getPackageName(),
            FileReceiverActivity.FILE_SHARE_COPY_PATH_ACTIVITY_CLASS_NAME));
        ActivityController<FileReceiverActivity> controller =
            Robolectric.buildActivity(FileReceiverActivity.class, intent).create().start().resume();
        return controller.get();
    }

    private void assertTermuxActivityStarted(FileReceiverActivity activity) {
        Intent started = Shadows.shadowOf(activity).getNextStartedActivity();
        Assert.assertNotNull("Expected TermuxActivity to be started", started);
        Assert.assertNotNull(started.getComponent());
        Assert.assertEquals(TermuxActivity.class.getName(), started.getComponent().getClassName());
        Assert.assertTrue((started.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
    }

    private void assertClipboardAndToast(FileReceiverActivity activity, String expectedClipboard,
                                         String expectedToast) {
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        Assert.assertNotNull(clipboard.getPrimaryClip());
        Assert.assertEquals(expectedClipboard, clipboard.getPrimaryClip().getItemAt(0).getText().toString());
        Assert.assertEquals(expectedToast, ShadowToast.getTextOfLatestToast());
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

    private static TextView findTextViewContaining(AlertDialog dialog, String text) {
        return findTextViewContaining(dialog.getWindow().getDecorView(), text);
    }

    private static TextView findTextViewContaining(View view, String text) {
        if (view instanceof TextView && ((TextView) view).getText().toString().contains(text)) {
            return (TextView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findTextViewContaining(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

}
