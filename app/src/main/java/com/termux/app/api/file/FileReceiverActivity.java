package com.termux.app.api.file;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcelable;
import android.provider.OpenableColumns;
import android.text.Selection;
import android.util.Patterns;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.shared.android.PackageUtils;
import com.termux.shared.data.DataUtils;
import com.termux.shared.data.IntentUtils;
import com.termux.shared.net.uri.UriUtils;
import com.termux.shared.interact.MessageDialogUtils;
import com.termux.shared.net.uri.UriScheme;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.TermuxConstants.TERMUX_APP;
import com.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_SERVICE;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxService;
import com.termux.shared.logger.Logger;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

public class FileReceiverActivity extends AppCompatActivity {

    static String TERMUX_RECEIVEDIR = TermuxConstants.TERMUX_FILES_DIR_PATH + "/home/downloads";
    static final String EDITOR_PROGRAM = TermuxConstants.TERMUX_HOME_DIR_PATH + "/bin/termux-file-editor";
    static final String URL_OPENER_PROGRAM = TermuxConstants.TERMUX_HOME_DIR_PATH + "/bin/termux-url-opener";
    static final String FILE_SHARE_COPY_PATH_ACTIVITY_CLASS_NAME = TermuxConstants.TERMUX_PACKAGE_NAME + ".app.api.file.FileShareCopyPathReceiverActivity";
    static final String DEFAULT_SHARED_FILE_NAME = "shared-file";
    static final String DEFAULT_SHARED_FILES_DIR_NAME = "shared-files";
    static final int MAX_SHARED_FILES = 100;
    static final long MAX_SHARED_FILE_BYTES = 512L * 1024 * 1024;
    static final long MAX_SHARED_TOTAL_BYTES = 1024L * 1024 * 1024;
    private static final int MAX_SHARE_NAME_LENGTH = 200;
    private static final int MAX_SHARED_DIR_ATTEMPTS = 1000;
    private static final int MAX_SHARE_NAME_ATTEMPTS = 10000;

    /**
     * If the activity should be finished when the name input dialog is dismissed. This is disabled
     * before showing an error dialog, since the act of showing the error dialog will cause the
     * name input dialog to be implicitly dismissed, and we do not want to finish the activity directly
     * when showing the error dialog.
     */
    boolean mFinishOnDismissNameDialog = true;

    boolean mHandledShareCopyPath = false;

    private static final String API_TAG = TermuxConstants.TERMUX_APP_NAME + "FileReceiver";

    private static final String LOG_TAG = "FileReceiverActivity";

    static boolean isSharedTextAnUrl(String sharedText) {
        if (sharedText == null || sharedText.isEmpty()) return false;

        return Patterns.WEB_URL.matcher(sharedText).matches()
            || Pattern.matches("magnet:\\?xt=urn:btih:.*?", sharedText);
    }

    @Override
    protected void onResume() {
        super.onResume();

        final Intent intent = getIntent();
        if (isShareCopyPathAliasIntent(intent)) {
            if (!mHandledShareCopyPath) {
                mHandledShareCopyPath = true;
                Logger.logVerbose(LOG_TAG, "Intent Received:\n" + IntentUtils.getIntentString(intent));
                handleShareCopyPath(intent);
            }
            return;
        }

        final String action = intent.getAction();
        final String type = intent.getType();
        final String scheme = intent.getScheme();

        Logger.logVerbose(LOG_TAG, "Intent Received:\n" + IntentUtils.getIntentString(intent));

        final String sharedTitle = IntentUtils.getStringExtraIfSet(intent, Intent.EXTRA_TITLE, null);
        final boolean isSend = Intent.ACTION_SEND.equals(action);
        final boolean isSendMultiple = Intent.ACTION_SEND_MULTIPLE.equals(action);

        if ((isSend || isSendMultiple) && type != null) {
            final String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
            final List<Uri> sharedUris = collectSharedUris(intent);

            if (!sharedUris.isEmpty()) {
                if (isSendMultiple || sharedUris.size() > 1) {
                    handleSharedUris(sharedUris, getShareLabel(intent), false);
                } else {
                    handleContentUri(sharedUris.get(0), sharedTitle);
                }
            } else if (isSend && sharedText != null) {
                if (isSharedTextAnUrl(sharedText)) {
                    handleUrlAndFinish(sharedText);
                } else {
                    String subject = IntentUtils.getStringExtraIfSet(intent, Intent.EXTRA_SUBJECT, null);
                    if (subject == null) subject = sharedTitle;
                    if (subject != null) subject += ".txt";
                    promptNameAndSave(new ByteArrayInputStream(sharedText.getBytes(StandardCharsets.UTF_8)), subject);
                }
            } else {
                showErrorDialogAndQuit("Send action without content - nothing to save.");
            }
        } else {
            Uri dataUri = intent.getData();

            if (dataUri == null) {
                showErrorDialogAndQuit("Data uri not passed.");
                return;
            }

            if (UriScheme.SCHEME_CONTENT.equals(scheme)) {
                handleContentUri(dataUri, sharedTitle);
            } else if (UriScheme.SCHEME_FILE.equals(scheme)) {
                Logger.logVerbose(LOG_TAG, "uri: \"" + dataUri + "\", path: \"" + dataUri.getPath() + "\", fragment: \"" + dataUri.getFragment() + "\"");

                // Get full path including fragment (anything after last "#")
                String path = UriUtils.getUriFilePathWithFragment(dataUri);
                if (DataUtils.isNullOrEmpty(path)) {
                    showErrorDialogAndQuit("File path from data uri is null, empty or invalid.");
                    return;
                }

                File file = new File(path);
                try {
                    FileInputStream in = new FileInputStream(file);
                    promptNameAndSave(in, file.getName());
                } catch (FileNotFoundException e) {
                    showErrorDialogAndQuit("Cannot open file: " + e.getMessage() + ".");
                }
            } else {
                showErrorDialogAndQuit("Unable to receive any file or URL.");
            }
        }
    }

    static boolean isShareCopyPathAliasIntent(final Intent intent) {
        if (intent == null) return false;
        final ComponentName component = intent.getComponent();
        return component != null && FILE_SHARE_COPY_PATH_ACTIVITY_CLASS_NAME.equals(component.getClassName());
    }

    @NonNull
    static List<Uri> collectSharedUris(@NonNull final Intent intent) {
        final LinkedHashSet<Uri> uris = new LinkedHashSet<>();
        final Bundle extras = intent.getExtras();
        if (extras != null) {
            addSharedUriOrUris(uris, extras.get(Intent.EXTRA_STREAM));
        }
        final ClipData clipData = intent.getClipData();
        if (clipData != null) {
            for (int i = 0; i < clipData.getItemCount(); i++) {
                final Uri uri = clipData.getItemAt(i).getUri();
                if (uri != null) uris.add(uri);
            }
        }
        return new ArrayList<>(uris);
    }

    private static void addSharedUriOrUris(@NonNull final Set<Uri> uris, Object value) {
        if (value instanceof Uri) {
            uris.add((Uri) value);
        } else if (value instanceof Iterable) {
            for (Object item : (Iterable<?>) value) {
                if (item instanceof Uri) uris.add((Uri) item);
            }
        } else if (value instanceof Parcelable[]) {
            for (Parcelable item : (Parcelable[]) value) {
                if (item instanceof Uri) uris.add((Uri) item);
            }
        }
    }

    static String getShareLabel(@NonNull final Intent intent) {
        String label = IntentUtils.getStringExtraIfSet(intent, Intent.EXTRA_TITLE, null);
        if (DataUtils.isNullOrEmpty(label)) {
            label = IntentUtils.getStringExtraIfSet(intent, Intent.EXTRA_SUBJECT, null);
        }
        return label;
    }

    static String sanitizeShareFileName(String name) {
        return sanitizeShareName(name, DEFAULT_SHARED_FILE_NAME);
    }

    static String sanitizeShareDirName(String name) {
        return sanitizeShareName(name, DEFAULT_SHARED_FILES_DIR_NAME);
    }

    private static String sanitizeShareName(String name, String fallback) {
        if (name == null) return fallback;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.trim();
        if (name.isEmpty() || name.contains("\0") || ".".equals(name) || "..".equals(name)) {
            return fallback;
        }
        if (name.length() > MAX_SHARE_NAME_LENGTH) {
            name = name.substring(0, MAX_SHARE_NAME_LENGTH);
        }
        return name;
    }

    static String uniqueShareFileName(@NonNull final String fileName, @NonNull final Set<String> usedNames) {
        final String sanitized = sanitizeShareFileName(fileName);
        if (!usedNames.contains(sanitized)) return sanitized;

        final int dot = sanitized.lastIndexOf('.');
        final String base = dot > 0 ? sanitized.substring(0, dot) : sanitized;
        final String extension = dot > 0 ? sanitized.substring(dot) : "";
        for (int i = 1; i < MAX_SHARE_NAME_ATTEMPTS; i++) {
            final String candidate = base + "-" + i + extension;
            if (!usedNames.contains(candidate)) return candidate;
        }
        return base + "-" + System.nanoTime() + extension;
    }

    static File createUniqueShareDir(@NonNull final File receiveDir, String baseName) throws IOException {
        if (!receiveDir.isDirectory() && !receiveDir.mkdirs()) {
            throw new IOException("Cannot create directory: " + receiveDir.getAbsolutePath());
        }
        final String base = sanitizeShareDirName(baseName);
        for (int i = 0; i < MAX_SHARED_DIR_ATTEMPTS; i++) {
            final String name = i == 0 ? base : base + "-" + i;
            final File dir = new File(receiveDir, name);
            if (dir.mkdir()) return dir;
            if (!dir.exists()) {
                throw new IOException("Cannot create directory: " + dir.getAbsolutePath());
            }
        }
        throw new IOException("Cannot create a unique directory for shared files in " + receiveDir.getAbsolutePath());
    }

    static void deleteShareDir(@NonNull final File dir) {
        final File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory()) deleteShareDir(child);
                else {
                    //noinspection ResultOfMethodCallIgnored
                    child.delete();
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
    }

    static long copyStreamToFileWithLimit(@NonNull final InputStream in, @NonNull final File outFile,
                                          final long maxBytes) throws IOException {
        final File parent = outFile.getParentFile();
        if (parent == null) throw new IOException("Invalid output path: " + outFile.getAbsolutePath());
        if (!parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Cannot create directory: " + parent.getAbsolutePath());
        }
        final File tempFile = File.createTempFile("received-", ".tmp", parent);
        long totalBytes = 0;
        try {
            try (FileOutputStream out = new FileOutputStream(tempFile)) {
                final byte[] buffer = new byte[4096];
                int readBytes;
                while ((readBytes = in.read(buffer)) != -1) {
                    totalBytes += readBytes;
                    if (totalBytes > maxBytes) {
                        throw new IOException("Shared file exceeds size limit of " + maxBytes + " bytes.");
                    }
                    out.write(buffer, 0, readBytes);
                }
            }
            if (!tempFile.renameTo(outFile)) {
                throw new IOException("Cannot rename temporary file to " + outFile.getName());
            }
            return totalBytes;
        } catch (IOException | RuntimeException e) {
            //noinspection ResultOfMethodCallIgnored
            tempFile.delete();
            throw e;
        }
    }

    static String formatShellQuotedPathList(@NonNull final List<File> files) {
        final StringBuilder builder = new StringBuilder();
        for (File file : files) {
            if (builder.length() > 0) builder.append(' ');
            builder.append(shellQuotePath(file.getAbsolutePath()));
        }
        return builder.toString();
    }

    static String shellQuotePath(@NonNull final String path) {
        return "'" + path.replace("'", "'\\''") + "'";
    }

    void handleSharedUris(@NonNull final List<Uri> uris, String shareLabel, final boolean copyPath) {
        final List<File> savedFiles;
        try {
            savedFiles = saveSharedFiles(uris, shareLabel);
        } catch (IOException | RuntimeException e) {
            showErrorDialogAndQuit("Unable to handle shared content:\n\n" + e.getMessage());
            Logger.logStackTraceWithMessage(LOG_TAG, "handleSharedUris failed", e);
            return;
        }
        if (copyPath) {
            copyPathsToClipboardAndQuit(savedFiles);
        } else {
            promptOpenSharedFiles(savedFiles);
        }
    }

    List<File> saveSharedFiles(@NonNull final List<Uri> uris, String shareLabel) throws IOException {
        if (uris.isEmpty()) throw new IOException("No shared files to save.");
        if (uris.size() > MAX_SHARED_FILES) {
            throw new IOException("Too many files shared (max " + MAX_SHARED_FILES + ").");
        }
        final File receiveDir = new File(TERMUX_RECEIVEDIR);
        final File shareDir = createUniqueShareDir(receiveDir, shareLabel);
        final List<File> savedFiles = new ArrayList<>();
        final Set<String> usedNames = new HashSet<>();
        long totalBytes = 0;
        try {
            for (Uri uri : uris) {
                final String scheme = uri.getScheme();
                final String sourceName;
                InputStream in = null;
                try {
                    if (UriScheme.SCHEME_FILE.equals(scheme)) {
                        final String path = UriUtils.getUriFilePathWithFragment(uri);
                        if (DataUtils.isNullOrEmpty(path)) {
                            throw new IOException("File path from data uri is null, empty or invalid.");
                        }
                        final File sourceFile = new File(path);
                        sourceName = sourceFile.getName();
                        in = new FileInputStream(sourceFile);
                    } else {
                        sourceName = resolveContentUriFileName(uri, shareLabel);
                        in = getContentResolver().openInputStream(uri);
                        if (in == null) {
                            throw new IOException("Cannot open content stream for " + uri);
                        }
                    }
                    final long allowedBytes = Math.min(MAX_SHARED_FILE_BYTES, MAX_SHARED_TOTAL_BYTES - totalBytes);
                    if (allowedBytes <= 0) {
                        throw new IOException("Shared files exceed total size limit of " + MAX_SHARED_TOTAL_BYTES + " bytes.");
                    }
                    final String fileName = uniqueShareFileName(sourceName, usedNames);
                    final File outFile = new File(shareDir, fileName);
                    final long writtenBytes = copyStreamToFileWithLimit(in, outFile, allowedBytes);
                    usedNames.add(fileName);
                    savedFiles.add(outFile);
                    totalBytes += writtenBytes;
                } finally {
                    if (in != null) {
                        try {
                            in.close();
                        } catch (IOException ignored) {
                        }
                    }
                }
            }
            return savedFiles;
        } catch (IOException | RuntimeException e) {
            deleteShareDir(shareDir);
            throw e;
        }
    }

    void handleShareCopyPath(final Intent intent) {
        final String action = intent.getAction();
        final String sharedTitle = IntentUtils.getStringExtraIfSet(intent, Intent.EXTRA_TITLE, null);
        final boolean isSend = Intent.ACTION_SEND.equals(action);
        final boolean isSendMultiple = Intent.ACTION_SEND_MULTIPLE.equals(action);

        if (isSend || isSendMultiple) {
            final List<Uri> sharedUris = collectSharedUris(intent);
            final String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);

            if (!sharedUris.isEmpty()) {
                if (isSendMultiple || sharedUris.size() > 1) {
                    handleSharedUris(sharedUris, getShareLabel(intent), true);
                } else {
                    final Uri sharedUri = sharedUris.get(0);
                    if (UriScheme.SCHEME_FILE.equals(sharedUri.getScheme())) {
                        handleFileUriAndCopyPath(sharedUri);
                    } else {
                        handleContentUriAndCopyPath(sharedUri, sharedTitle);
                    }
                }
            } else if (isSend && sharedText != null) {
                String subject = IntentUtils.getStringExtraIfSet(intent, Intent.EXTRA_SUBJECT, null);
                if (subject == null) subject = sharedTitle;
                if (subject != null) subject += ".txt";
                saveStreamAndCopyPath(new ByteArrayInputStream(sharedText.getBytes(StandardCharsets.UTF_8)), subject);
            } else {
                showErrorDialogAndQuit("Send action without content - nothing to save.");
            }
            return;
        }

        final Uri dataUri = intent.getData();
        if (dataUri == null) {
            showErrorDialogAndQuit("Data uri not passed.");
            return;
        }

        final String scheme = intent.getScheme();
        if (UriScheme.SCHEME_CONTENT.equals(scheme)) {
            handleContentUriAndCopyPath(dataUri, sharedTitle);
        } else if (UriScheme.SCHEME_FILE.equals(scheme)) {
            handleFileUriAndCopyPath(dataUri);
        } else {
            showErrorDialogAndQuit("Unable to receive any file or URL.");
        }
    }

    void handleFileUriAndCopyPath(@NonNull final Uri dataUri) {
        final String path = UriUtils.getUriFilePathWithFragment(dataUri);
        if (DataUtils.isNullOrEmpty(path)) {
            showErrorDialogAndQuit("File path from data uri is null, empty or invalid.");
            return;
        }

        final File file = new File(path);
        InputStream in = null;
        try {
            in = new FileInputStream(file);
            saveStreamAndCopyPath(in, file.getName());
        } catch (IOException e) {
            showErrorDialogAndQuit("Cannot open file: " + e.getMessage() + ".");
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    void handleContentUriAndCopyPath(@NonNull final Uri uri, String subjectFromIntent) {
        InputStream in = null;
        try {
            final String attachmentFileName = resolveContentUriFileName(uri, subjectFromIntent);
            in = getContentResolver().openInputStream(uri);
            if (in == null) {
                showErrorDialogAndQuit("Unable to handle shared content:\n\nCannot open content stream.");
                return;
            }
            saveStreamAndCopyPath(in, attachmentFileName);
        } catch (Exception e) {
            showErrorDialogAndQuit("Unable to handle shared content:\n\n" + e.getMessage());
            Logger.logStackTraceWithMessage(LOG_TAG, "handleContentUriAndCopyPath(uri=" + uri + ") failed", e);
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    void saveStreamAndCopyPath(final InputStream in, final String attachmentFileName) {
        final File outFile = saveStreamWithName(in, sanitizeShareFileName(attachmentFileName));
        if (outFile == null) return;
        copyPathToClipboardAndQuit(outFile);
    }

    void copyPathToClipboardAndQuit(@NonNull final File outFile) {
        copyTextToClipboardAndQuit(outFile.getAbsolutePath(), "Termux path",
            getString(R.string.msg_file_path_copied_to_clipboard));
    }

    void copyPathsToClipboardAndQuit(@NonNull final List<File> savedFiles) {
        copyTextToClipboardAndQuit(formatShellQuotedPathList(savedFiles), "Termux paths",
            getResources().getQuantityString(R.plurals.msg_file_paths_copied_to_clipboard,
                savedFiles.size(), savedFiles.size()));
    }

    void copyTextToClipboardAndQuit(@NonNull final String text, @NonNull final String clipLabel,
                                    @NonNull final String toastMessage) {
        try {
            final ClipboardManager clipboardManager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboardManager != null) {
                clipboardManager.setPrimaryClip(ClipData.newPlainText(clipLabel, text));
            }
        } catch (RuntimeException e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to copy path to clipboard", e);
        }
        Toast.makeText(this, toastMessage, Toast.LENGTH_SHORT).show();
        // Focus Termux instead of the app that started the share so the copied paths can be pasted.
        TermuxActivity.startTermuxActivity(this);
        finish();
    }

    static String formatSavedFilesMessage(@NonNull final List<File> savedFiles) {
        if (savedFiles.isEmpty()) return "";
        final File shareDir = savedFiles.get(0).getParentFile();
        final String dirName = shareDir != null ? shareDir.getName() : DEFAULT_SHARED_FILES_DIR_NAME;
        final StringBuilder message = new StringBuilder("~/downloads/").append(dirName).append('/');
        for (File savedFile : savedFiles) {
            message.append("\n  ").append(savedFile.getName());
        }
        return message.toString();
    }

    void promptOpenSharedFiles(@NonNull final List<File> savedFiles) {
        final File shareDir = savedFiles.get(0).getParentFile();
        final String shareDirPath = shareDir != null ? shareDir.getAbsolutePath() : TERMUX_RECEIVEDIR;
        MessageDialogUtils.showMessage(this,
            getString(R.string.title_files_received),
            formatSavedFilesMessage(savedFiles),
            getString(R.string.action_file_received_open_directory),
            (dialog, which) -> openReceivedDirectoryAndQuit(shareDirPath),
            getString(R.string.action_file_received_copy_paths),
            (dialog, which) -> copyPathsToClipboardAndQuit(savedFiles),
            dialog -> finish());
    }

    void openReceivedDirectoryAndQuit(@NonNull final String directoryPath) {
        Intent executeIntent = new Intent(TERMUX_SERVICE.ACTION_SERVICE_EXECUTE);
        executeIntent.putExtra(TERMUX_SERVICE.EXTRA_WORKDIR, directoryPath);
        executeIntent.setClass(FileReceiverActivity.this, TermuxService.class);
        startService(executeIntent);
        finish();
    }

    void showErrorDialogAndQuit(String message) {
        mFinishOnDismissNameDialog = false;
        MessageDialogUtils.showMessage(this,
            API_TAG, message,
            null, (dialog, which) -> finish(),
            null, null,
            dialog -> finish());
    }

    void handleContentUri(@NonNull final Uri uri, String subjectFromIntent) {
        try {
            final String attachmentFileName = resolveContentUriFileName(uri, subjectFromIntent);
            InputStream in = getContentResolver().openInputStream(uri);
            promptNameAndSave(in, attachmentFileName);
        } catch (Exception e) {
            showErrorDialogAndQuit("Unable to handle shared content:\n\n" + e.getMessage());
            Logger.logStackTraceWithMessage(LOG_TAG, "handleContentUri(uri=" + uri + ") failed", e);
        }
    }

    String resolveContentUriFileName(@NonNull final Uri uri, String subjectFromIntent) {
        Logger.logVerbose(LOG_TAG, "uri: \"" + uri + "\", path: \"" + uri.getPath() + "\", fragment: \"" + uri.getFragment() + "\"");

        String attachmentFileName = null;

        String[] projection = new String[]{OpenableColumns.DISPLAY_NAME};
        try (Cursor c = getContentResolver().query(uri, projection, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                final int fileNameColumnId = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (fileNameColumnId >= 0) attachmentFileName = c.getString(fileNameColumnId);
            }
        }

        if (attachmentFileName == null) attachmentFileName = subjectFromIntent;
        if (attachmentFileName == null) attachmentFileName = UriUtils.getUriFileBasename(uri, true);
        return attachmentFileName;
    }

    void promptNameAndSave(final InputStream in, final String attachmentFileName) {
        final View view = LayoutInflater.from(this).inflate(R.layout.dialog_file_received_save, null);
        ((TextView) view.findViewById(R.id.dialog_title)).setText(R.string.title_file_received);

        final EditText input = view.findViewById(R.id.dialog_input);
        input.setSingleLine();
        if (attachmentFileName != null) {
            input.setText(attachmentFileName);
            Selection.setSelection(input.getText(), 0, attachmentFileName.length());
        }

        final AlertDialog[] dialogHolder = new AlertDialog[1];
        input.setImeActionLabel(getString(R.string.action_file_received_edit), KeyEvent.KEYCODE_ENTER);
        input.setOnEditorActionListener((v, actionId, event) -> {
            saveAndEdit(in, input.getText().toString());
            dialogHolder[0].dismiss();
            return true;
        });

        final Button copyPathButton = view.findViewById(R.id.dialog_copy_path);
        copyPathButton.setOnClickListener(v -> {
            saveStreamAndCopyPath(in, input.getText().toString());
            dialogHolder[0].dismiss();
        });

        final Button openDirectoryButton = view.findViewById(R.id.dialog_open_directory);
        openDirectoryButton.setOnClickListener(v -> {
            saveAndOpenDirectory(in, input.getText().toString());
            dialogHolder[0].dismiss();
        });

        final Button editButton = view.findViewById(R.id.dialog_edit);
        editButton.setOnClickListener(v -> {
            saveAndEdit(in, input.getText().toString());
            dialogHolder[0].dismiss();
        });

        final Button cancelButton = view.findViewById(R.id.dialog_cancel);
        cancelButton.setOnClickListener(v -> dialogHolder[0].dismiss());

        final AlertDialog dialog = new AlertDialog.Builder(this, androidx.appcompat.R.style.Theme_AppCompat_Light_Dialog)
            .setView(view)
            .setOnDismissListener(d -> {
                if (mFinishOnDismissNameDialog) finish();
            })
            .create();
        dialogHolder[0] = dialog;
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
    }

    private void saveAndEdit(final InputStream in, final String fileName) {
        File outFile = saveStreamWithName(in, fileName);
        if (outFile == null) return;

        final File editorProgramFile = new File(EDITOR_PROGRAM);
        if (!editorProgramFile.isFile()) {
            showErrorDialogAndQuit("The following file does not exist:\n$HOME/bin/termux-file-editor\n\n"
                + "Create this file as a script or a symlink - it will be called with the received file as only argument.");
            return;
        }

        // Do this for the user if necessary:
        //noinspection ResultOfMethodCallIgnored
        editorProgramFile.setExecutable(true);

        final Uri scriptUri = UriUtils.getFileUri(EDITOR_PROGRAM);

        Intent executeIntent = new Intent(TERMUX_SERVICE.ACTION_SERVICE_EXECUTE, scriptUri);
        executeIntent.setClass(FileReceiverActivity.this, TermuxService.class);
        executeIntent.putExtra(TERMUX_SERVICE.EXTRA_ARGUMENTS, new String[]{outFile.getAbsolutePath()});
        startService(executeIntent);
        finish();
    }

    private void saveAndOpenDirectory(final InputStream in, final String fileName) {
        if (saveStreamWithName(in, fileName) == null) return;
        openReceivedDirectoryAndQuit(TERMUX_RECEIVEDIR);
    }

    public File saveStreamWithName(InputStream in, String attachmentFileName) {
        File receiveDir = new File(TERMUX_RECEIVEDIR);

        if (DataUtils.isNullOrEmpty(attachmentFileName)) {
            showErrorDialogAndQuit("File name cannot be null or empty");
            return null;
        }

        if (!receiveDir.isDirectory() && !receiveDir.mkdirs()) {
            showErrorDialogAndQuit("Cannot create directory: " + receiveDir.getAbsolutePath());
            return null;
        }

        File tempFile = null;
        try {
            tempFile = File.createTempFile("received-", ".tmp", receiveDir);
            try (FileOutputStream f = new FileOutputStream(tempFile)) {
                byte[] buffer = new byte[4096];
                int readBytes;
                while ((readBytes = in.read(buffer)) > 0) {
                    f.write(buffer, 0, readBytes);
                }
            }
            final File outFile = new File(receiveDir, attachmentFileName);
            if (!tempFile.renameTo(outFile)) {
                //noinspection ResultOfMethodCallIgnored
                tempFile.delete();
                showErrorDialogAndQuit("Error saving file: Cannot rename temporary file to " + attachmentFileName);
                return null;
            }
            return outFile;
        } catch (IOException e) {
            if (tempFile != null) {
                //noinspection ResultOfMethodCallIgnored
                tempFile.delete();
            }
            showErrorDialogAndQuit("Error saving file:\n\n" + e);
            Logger.logStackTraceWithMessage(LOG_TAG, "Error saving file", e);
            return null;
        }
    }

    void handleUrlAndFinish(final String url) {
        final File urlOpenerProgramFile = new File(URL_OPENER_PROGRAM);
        if (!urlOpenerProgramFile.isFile()) {
            showErrorDialogAndQuit("The following file does not exist:\n$HOME/bin/termux-url-opener\n\n"
                + "Create this file as a script or a symlink - it will be called with the shared URL as the first argument.");
            return;
        }

        // Do this for the user if necessary:
        //noinspection ResultOfMethodCallIgnored
        urlOpenerProgramFile.setExecutable(true);

        final Uri urlOpenerProgramUri = UriUtils.getFileUri(URL_OPENER_PROGRAM);

        Intent executeIntent = new Intent(TERMUX_SERVICE.ACTION_SERVICE_EXECUTE, urlOpenerProgramUri);
        executeIntent.setClass(FileReceiverActivity.this, TermuxService.class);
        executeIntent.putExtra(TERMUX_SERVICE.EXTRA_ARGUMENTS, new String[]{url});
        startService(executeIntent);
        finish();
    }

    /**
     * Update {@link TERMUX_APP#FILE_SHARE_RECEIVER_ACTIVITY_CLASS_NAME} and
     * {@link #FILE_SHARE_COPY_PATH_ACTIVITY_CLASS_NAME} component state depending on
     * {@link TermuxPropertyConstants#KEY_DISABLE_FILE_SHARE_RECEIVER} value and
     * {@link TERMUX_APP#FILE_VIEW_RECEIVER_ACTIVITY_CLASS_NAME} component state depending on
     * {@link TermuxPropertyConstants#KEY_DISABLE_FILE_VIEW_RECEIVER} value.
     */
    public static void updateFileReceiverActivityComponentsState(@NonNull Context context) {
        new Thread() {
            @Override
            public void run() {
                TermuxAppSharedProperties properties = TermuxAppSharedProperties.getProperties();

                String errmsg;
                boolean state;

                state = !properties.isFileShareReceiverDisabled();
                Logger.logVerbose(LOG_TAG, "Setting " + TERMUX_APP.FILE_SHARE_RECEIVER_ACTIVITY_CLASS_NAME + " component state to " + state);
                errmsg = PackageUtils.setComponentState(context,TermuxConstants.TERMUX_PACKAGE_NAME,
                    TERMUX_APP.FILE_SHARE_RECEIVER_ACTIVITY_CLASS_NAME,
                    state, null, false, false);
                if (errmsg != null)
                    Logger.logError(LOG_TAG, errmsg);

                Logger.logVerbose(LOG_TAG, "Setting " + FILE_SHARE_COPY_PATH_ACTIVITY_CLASS_NAME + " component state to " + state);
                errmsg = PackageUtils.setComponentState(context, TermuxConstants.TERMUX_PACKAGE_NAME,
                    FILE_SHARE_COPY_PATH_ACTIVITY_CLASS_NAME,
                    state, null, false, false);
                if (errmsg != null)
                    Logger.logError(LOG_TAG, errmsg);

                state = !properties.isFileViewReceiverDisabled();
                Logger.logVerbose(LOG_TAG, "Setting " + TERMUX_APP.FILE_VIEW_RECEIVER_ACTIVITY_CLASS_NAME + " component state to " + state);
                errmsg = PackageUtils.setComponentState(context,TermuxConstants.TERMUX_PACKAGE_NAME,
                    TERMUX_APP.FILE_VIEW_RECEIVER_ACTIVITY_CLASS_NAME,
                    state, null, false, false);
                if (errmsg != null)
                    Logger.logError(LOG_TAG, errmsg);

            }
        }.start();
    }

}
