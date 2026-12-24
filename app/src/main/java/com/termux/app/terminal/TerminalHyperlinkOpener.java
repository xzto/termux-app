package com.termux.app.terminal;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;

import androidx.annotation.Nullable;

import com.termux.R;
import com.termux.app.TermuxOpenReceiver;
import com.termux.shared.logger.Logger;
import com.termux.shared.net.uri.UriUtils;
import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/** Resolves validated local OSC 8 file links and opens them through the Termux file provider. */
final class TerminalHyperlinkOpener {

    private static final String LOG_TAG = "TerminalHyperlinkOpener";

    private TerminalHyperlinkOpener() {
    }

    /**
     * Canonicalizes a decoded local path, verifies it stays inside a provider root,
     * and requires an existing readable file or directory. Returns null on any failure.
     */
    @Nullable
    static File resolveLocalFile(@Nullable String path, @Nullable String[] canonicalRoots) {
        if (path == null || path.isEmpty() || canonicalRoots == null || canonicalRoots.length == 0) {
            return null;
        }
        try {
            File candidate = new File(path);
            if (!candidate.isAbsolute()) return null;
            String canonicalPath = candidate.getCanonicalPath();
            if (!TermuxOpenReceiver.isPathUnderRoots(canonicalPath, canonicalRoots)) return null;
            File canonicalFile = new File(canonicalPath);
            if (!canonicalFile.exists()) return null;
            if (canonicalFile.isDirectory()) return canonicalFile;
            if (!canonicalFile.isFile() || !canonicalFile.canRead()) return null;
            return canonicalFile;
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    static Uri contentUriFor(File canonicalFile) {
        return UriUtils.getContentUri(TermuxConstants.TERMUX_FILE_SHARE_URI_AUTHORITY,
            canonicalFile.getAbsolutePath());
    }

    static String mimeTypeFor(File file) {
        if (file.isDirectory()) return DocumentsContract.Document.MIME_TYPE_DIR;
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot + 1 < name.length()) {
            String mimeType = MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.ROOT));
            if (mimeType != null) return mimeType;
        }
        return "application/octet-stream";
    }

    static Intent buildDirectoryIntent(Context context, File directory) {
        Uri uri = contentUriFor(directory);
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR);
        intent.setClipData(ClipData.newUri(context.getContentResolver(), directory.getName(), uri));
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return intent;
    }

    static Intent buildFileChooserIntent(Context context, File file) {
        Uri uri = contentUriFor(file);
        String mimeType = mimeTypeFor(file);
        ClipData clipData = ClipData.newUri(context.getContentResolver(), file.getName(), uri);

        Intent view = new Intent(Intent.ACTION_VIEW);
        view.setDataAndType(uri, mimeType);
        view.setClipData(clipData);
        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

        Intent edit = new Intent(Intent.ACTION_EDIT);
        edit.setDataAndType(uri, mimeType);
        edit.setClipData(clipData);
        edit.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType(mimeType);
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.setClipData(clipData);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

        Intent chooser = Intent.createChooser(view, context.getString(R.string.title_open_file_with));
        chooser.setClipData(clipData);
        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{edit, send});
        return chooser;
    }

    static void openLocalFile(Context context, File file) {
        try {
            Intent intent = file.isDirectory()
                ? buildDirectoryIntent(context, file)
                : buildFileChooserIntent(context, file);
            context.startActivity(intent);
        } catch (RuntimeException e) {
            Logger.logStackTraceWithMessage(LOG_TAG,
                "Failed to open local target \"" + file.getAbsolutePath() + "\"", e);
            Logger.showToast(context, context.getString(R.string.msg_open_hyperlink_failed), true);
        }
    }
}
