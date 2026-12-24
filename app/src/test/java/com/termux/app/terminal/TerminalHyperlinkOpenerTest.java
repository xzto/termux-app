package com.termux.app.terminal;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Parcelable;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;

import com.termux.app.TermuxOpenReceiver;
import com.termux.shared.termux.TermuxConstants;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Locale;

@RunWith(RobolectricTestRunner.class)
public class TerminalHyperlinkOpenerTest {

    private Context context;
    private File root;
    private String[] roots;

    @Before
    public void setUp() throws Exception {
        context = RuntimeEnvironment.getApplication();
        root = new File(context.getCacheDir(), "hyperlink-root");
        deleteRecursively(root);
        Assert.assertTrue(root.mkdirs());
        roots = new String[]{root.getCanonicalPath()};
        Shadows.shadowOf(MimeTypeMap.getSingleton())
            .addExtensionMimeTypMapping("txt", "text/plain");
        Shadows.shadowOf(MimeTypeMap.getSingleton())
            .addExtensionMimeTypMapping("gif", "image/gif");
    }

    @After
    public void tearDown() throws Exception {
        deleteRecursively(root);
    }

    private static void deleteRecursively(File file) {
        if (file == null) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteRecursively(child);
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static void assertReadOnlyGrant(Intent intent, Uri expectedUri) {
        Assert.assertNotNull(intent.getClipData());
        Assert.assertEquals(expectedUri, intent.getClipData().getItemAt(0).getUri());
        int flags = intent.getFlags();
        Assert.assertTrue("Missing read grant", (flags & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
        Assert.assertEquals("Unexpected write grant",
            0, flags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        Assert.assertEquals("Unexpected prefix grant",
            0, flags & Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
    }

    @Test
    public void resolveLocalFileRequiresExistingPathInsideProviderRoot() throws Exception {
        File note = new File(root, "note.txt");
        Assert.assertTrue(note.createNewFile());
        File directory = new File(root, "folder");
        Assert.assertTrue(directory.mkdir());
        File outside = new File(context.getCacheDir(), "hyperlink-outside.txt");
        Assert.assertTrue(outside.createNewFile());
        try {
            Assert.assertEquals(note.getCanonicalFile(),
                TerminalHyperlinkOpener.resolveLocalFile(note.getAbsolutePath(), roots));
            Assert.assertEquals(directory.getCanonicalFile(),
                TerminalHyperlinkOpener.resolveLocalFile(directory.getAbsolutePath(), roots));
            Assert.assertNull(TerminalHyperlinkOpener.resolveLocalFile(
                new File(root, "missing.txt").getAbsolutePath(), roots));
            Assert.assertNull(TerminalHyperlinkOpener.resolveLocalFile(
                outside.getAbsolutePath(), roots));
            Assert.assertNull(TerminalHyperlinkOpener.resolveLocalFile("relative/note.txt", roots));
            Assert.assertNull(TerminalHyperlinkOpener.resolveLocalFile(note.getAbsolutePath(), new String[0]));
            Assert.assertFalse(TermuxOpenReceiver.isPathUnderRoots(root.getCanonicalPath() + "2/note.txt", roots));

            File link = new File(root, "escape-link");
            try {
                Files.createSymbolicLink(link.toPath(), outside.toPath());
            } catch (UnsupportedOperationException | IOException ignored) {
                // Symlink creation may not be available on every test host.
            }
            if (Files.isSymbolicLink(link.toPath())) {
                Assert.assertNull(TerminalHyperlinkOpener.resolveLocalFile(link.getAbsolutePath(), roots));
            }
        } finally {
            //noinspection ResultOfMethodCallIgnored
            outside.delete();
        }
    }

    @Test
    public void directoryIntentUsesContentUriAndReadOnlyGrant() throws Exception {
        File directory = new File(root, "folder");
        Assert.assertTrue(directory.mkdir());
        Intent intent = TerminalHyperlinkOpener.buildDirectoryIntent(context, directory);

        Assert.assertEquals(Intent.ACTION_VIEW, intent.getAction());
        Assert.assertEquals(DocumentsContract.Document.MIME_TYPE_DIR, intent.getType());
        Uri uri = intent.getData();
        Assert.assertNotNull(uri);
        Assert.assertEquals(TermuxConstants.TERMUX_FILE_SHARE_URI_AUTHORITY, uri.getAuthority());
        Assert.assertEquals(directory.getCanonicalPath(), uri.getPath());
        assertReadOnlyGrant(intent, uri);
    }

    @Test
    public void fileChooserIntentOffersViewAsPrimaryWithEditAndSendInitialIntents() throws Exception {
        File file = new File(root, "note.txt");
        Assert.assertTrue(file.createNewFile());
        Intent chooser = TerminalHyperlinkOpener.buildFileChooserIntent(context, file);

        Uri uri = TerminalHyperlinkOpener.contentUriFor(file.getCanonicalFile());
        Assert.assertEquals(Intent.ACTION_CHOOSER, chooser.getAction());
        Assert.assertEquals(TermuxConstants.TERMUX_FILE_SHARE_URI_AUTHORITY, uri.getAuthority());
        Assert.assertEquals(file.getCanonicalPath(), uri.getPath());
        assertReadOnlyGrant(chooser, uri);

        Intent view = chooser.getParcelableExtra(Intent.EXTRA_INTENT);
        Assert.assertNotNull(view);
        Assert.assertEquals(Intent.ACTION_VIEW, view.getAction());
        Assert.assertEquals(uri, view.getData());
        Assert.assertEquals("text/plain", view.getType());
        assertReadOnlyGrant(view, uri);

        Parcelable[] initial = chooser.getParcelableArrayExtra(Intent.EXTRA_INITIAL_INTENTS);
        Assert.assertNotNull(initial);
        Assert.assertEquals(2, initial.length);
        Intent edit = (Intent) initial[0];
        Intent send = (Intent) initial[1];
        Assert.assertEquals(Intent.ACTION_EDIT, edit.getAction());
        Assert.assertEquals(uri, edit.getData());
        Assert.assertEquals("text/plain", edit.getType());
        assertReadOnlyGrant(edit, uri);
        Assert.assertEquals(Intent.ACTION_SEND, send.getAction());
        Assert.assertEquals("text/plain", send.getType());
        Assert.assertEquals(uri, send.getParcelableExtra(Intent.EXTRA_STREAM));
        assertReadOnlyGrant(send, uri);

        File unknown = new File(root, "blob");
        Assert.assertTrue(unknown.createNewFile());
        Intent unknownChooser = TerminalHyperlinkOpener.buildFileChooserIntent(context, unknown);
        Intent unknownView = unknownChooser.getParcelableExtra(Intent.EXTRA_INTENT);
        Assert.assertNotNull(unknownView);
        Assert.assertEquals(Intent.ACTION_VIEW, unknownView.getAction());
        Assert.assertEquals("application/octet-stream", unknownView.getType());
    }

    @Test
    public void mimeTypeLowercasingUsesRootLocale() throws Exception {
        File file = new File(root, "photo.GIF");
        Assert.assertTrue(file.createNewFile());
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            Assert.assertEquals("image/gif", TerminalHyperlinkOpener.mimeTypeFor(file));
        } finally {
            Locale.setDefault(previous);
        }
    }

}
