package com.termux.shared.termux.settings.properties;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.shared.file.FileUtils;
import com.termux.shared.file.filesystem.FileType;
import com.termux.shared.logger.Logger;
import com.termux.shared.termux.TermuxConstants;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * A minimal line based writer for a `.properties` file that preserves comments, blank lines and
 * unrelated keys. Only the requested keys are updated or removed.
 */
public final class TermuxPropertiesFile {

    private static final String LOG_TAG = "TermuxPropertiesFile";
    private static final String INCLUDE_KEY = "include";

    private final File mPropertiesFile;

    public TermuxPropertiesFile(@NonNull File propertiesFile) {
        mPropertiesFile = propertiesFile;
    }

    @NonNull
    public static TermuxPropertiesFile forPrimaryFile() {
        return new TermuxPropertiesFile(TermuxConstants.TERMUX_PROPERTIES_PRIMARY_FILE);
    }

    /**
     * Resolve the properties file to write to. Falls back to the primary path only when nothing
     * exists there at all, so symlinks, directories and unreadable files are never replaced.
     */
    @Nullable
    public static File getWritableFile(@Nullable File loadedPropertiesFile) {
        return getWritableFile(loadedPropertiesFile, TermuxConstants.TERMUX_PROPERTIES_PRIMARY_FILE);
    }

    @Nullable
    public static File getWritableFile(@Nullable File loadedPropertiesFile,
                                       @Nullable File primaryPropertiesFile) {
        if (loadedPropertiesFile != null) return loadedPropertiesFile;
        if (primaryPropertiesFile == null) return null;
        String primaryPath = primaryPropertiesFile.getPath();
        FileType primaryType = FileUtils.getFileType(primaryPath, false);
        // lstat reports symlinks as SYMLINK, including dangling ones. Some filesystems report a
        // non-NO_EXIST type for a missing path, so also require no directory entry at that path.
        boolean missing = primaryType == FileType.NO_EXIST
            || (primaryType != FileType.SYMLINK && !primaryPropertiesFile.exists()
                && !hasDirectoryEntry(primaryPropertiesFile));
        if (missing && !FileUtils.symlinkFileExists(primaryPath)) {
            return primaryPropertiesFile;
        }
        return null;
    }

    private static boolean hasDirectoryEntry(@NonNull File file) {
        File parent = file.getParentFile();
        String name = file.getName();
        if (parent == null || name.isEmpty()) return false;
        String[] entries = parent.list();
        if (entries == null) return false;
        for (String entry : entries) {
            if (name.equals(entry)) return true;
        }
        return false;
    }

    @NonNull
    public File getFile() {
        return mPropertiesFile;
    }

    /**
     * Set the value for a key in the properties file. Existing occurrences are replaced in place
     * and the key is appended if it does not exist yet. A {@code null} value removes the key.
     *
     * @param key The property key.
     * @param value The literal property value, or {@code null} to remove the key.
     * @return Returns {@code true} if the file was written successfully.
     */
    public synchronized boolean setProperty(@NonNull String key, @Nullable String value) {
        if (key.isEmpty()) return false;
        if (value == null) return removeProperty(key);
        return updateProperties(key, Collections.singletonList(value), false,
            Collections.<String>emptyList());
    }

    /**
     * Set an ordered array value for a key, writing one {@code key=value} line per entry and
     * replacing all existing occurrences of the key with that block. An empty list removes the key.
     *
     * @param key The property key.
     * @param values The ordered literal property values.
     * @return Returns {@code true} if the file was written successfully.
     */
    public synchronized boolean setPropertyArray(@NonNull String key, @NonNull List<String> values) {
        if (key.isEmpty()) return false;
        if (values.isEmpty()) return removeProperty(key);
        return updateProperties(key, values, true, Collections.<String>emptyList());
    }

    /**
     * Remove all occurrences of a key from the properties file.
     *
     * @param key The property key.
     * @return Returns {@code true} if the file was written successfully.
     */
    public synchronized boolean removeProperty(@NonNull String key) {
        if (key.isEmpty()) return false;
        return removeProperties(Collections.singletonList(key));
    }

    /**
     * Remove all occurrences of the keys from the properties file.
     *
     * @param keys The property keys.
     * @return Returns {@code true} if the file was written successfully.
     */
    public synchronized boolean removeProperties(@NonNull Collection<String> keys) {
        if (keys.isEmpty()) return true;
        return updateProperties(null, null, false, keys);
    }

    private boolean updateProperties(@Nullable String updateKey, @Nullable List<String> updateValues,
                                     boolean arrayMode, @NonNull Collection<String> removeKeys) {
        synchronized (TermuxPropertiesFile.class) {
            try {
                String oldContent = readFile();
                String newline = oldContent.contains("\r\n") ? "\r\n" : "\n";
                boolean hadTrailingNewline = oldContent.endsWith("\n");
                List<String> lines = splitLines(oldContent);

                // In-order include directives can override an earlier line, so an updated key
                // that precedes any include must be appended after them to keep the write effective.
                boolean moveUpdateToEnd = false;
                int lastUpdateIndex = -1;
                if (updateKey != null) {
                    int lastIncludeIndex = -1;
                    boolean inContinuation = false;
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i);
                        if (inContinuation) {
                            inContinuation = isContinuationLine(line);
                            continue;
                        }
                        String lineKey = parseKey(line);
                        if (lineKey == null) {
                            if (!isBlankOrComment(line)) inContinuation = isContinuationLine(line);
                            continue;
                        }
                        if (INCLUDE_KEY.equals(lineKey)) {
                            lastIncludeIndex = i;
                        } else if (updateKey.equals(lineKey)) {
                            lastUpdateIndex = i;
                        }
                        inContinuation = isContinuationLine(line);
                    }
                    moveUpdateToEnd = lastUpdateIndex >= 0 && lastIncludeIndex > lastUpdateIndex;
                }

                List<String> updateLines = new ArrayList<>();
                if (updateKey != null) {
                    for (String value : updateValues) {
                        updateLines.add(updateKey + "=" + escapeValue(value));
                    }
                }

                List<String> newLines = new ArrayList<>();
                boolean updated = false;
                boolean inContinuation = false;
                boolean skippingContinuation = false;

                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    if (inContinuation) {
                        if (!skippingContinuation) newLines.add(line);
                        inContinuation = isContinuationLine(line);
                        if (!inContinuation) skippingContinuation = false;
                        continue;
                    }

                    String lineKey = parseKey(line);
                    boolean updateLine = updateKey != null && lineKey != null
                        && lineKey.equals(updateKey);
                    if (lineKey != null && (removeKeys.contains(lineKey)
                        || (updateLine && (moveUpdateToEnd || arrayMode)))) {
                        if (arrayMode && updateLine && !moveUpdateToEnd
                            && i == lastUpdateIndex) {
                            newLines.addAll(updateLines);
                            updated = true;
                        }
                        inContinuation = isContinuationLine(line);
                        skippingContinuation = inContinuation;
                        continue;
                    }

                    if (updateLine && !moveUpdateToEnd && !arrayMode) {
                        newLines.addAll(updateLines);
                        updated = true;
                        inContinuation = isContinuationLine(line);
                        skippingContinuation = inContinuation;
                        continue;
                    }

                    newLines.add(line);
                    inContinuation = !isBlankOrComment(line) && isContinuationLine(line);
                }

                if (updateKey != null && (moveUpdateToEnd || !updated)) {
                    newLines.addAll(updateLines);
                }

                String newContent = joinLines(newLines, newline, hadTrailingNewline);
                // Keep a trailing newline so shell appends (echo ... >> termux.properties) start on a new line.
                if (!newContent.isEmpty() && !newContent.endsWith("\n")) newContent += newline;
                if (newContent.equals(oldContent)) return true;

                writeFile(newContent);
                return true;
            } catch (Exception e) {
                Logger.logStackTraceWithMessage(LOG_TAG,
                    "Error updating properties file \"" + mPropertiesFile.getAbsolutePath() + "\"", e);
                return false;
            }
        }
    }

    private String readFile() throws IOException {
        if (!mPropertiesFile.exists()) return "";
        try (InputStream in = new FileInputStream(mPropertiesFile)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private void writeFile(String content) throws IOException {
        File parent = mPropertiesFile.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create directory \"" + parent.getAbsolutePath() + "\"");
        }

        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        File tempFile = new File(parent, mPropertiesFile.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tempFile)) {
            out.write(bytes);
        }

        if (!tempFile.renameTo(mPropertiesFile)) {
            // Some filesystems do not support replacing an existing file with renameTo.
            try (FileOutputStream out = new FileOutputStream(mPropertiesFile)) {
                out.write(bytes);
            }
            //noinspection ResultOfMethodCallIgnored
            tempFile.delete();
        }
    }

    private static List<String> splitLines(@NonNull String content) {
        List<String> lines = new ArrayList<>();
        if (content.isEmpty()) return lines;

        int start = 0;
        int length = content.length();
        for (int i = 0; i < length; i++) {
            if (content.charAt(i) != '\n') continue;

            int end = i;
            if (end > start && content.charAt(end - 1) == '\r') end--;
            lines.add(content.substring(start, end));
            start = i + 1;
        }
        if (start < length) {
            lines.add(content.substring(start));
        }
        return lines;
    }

    private static String joinLines(@NonNull List<String> lines, @NonNull String newline,
                                    boolean hadTrailingNewline) {
        if (lines.isEmpty()) return "";
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) builder.append(newline);
            builder.append(lines.get(i));
        }
        if (hadTrailingNewline) builder.append(newline);
        return builder.toString();
    }

    // shortcut: line-based matching does not unescape encoded keys; update this if termux.properties
    // keys ever contain escapes beyond the simple keys defined in TermuxPropertyConstants.
    @Nullable
    private static String parseKey(@NonNull String line) {
        int length = line.length();
        int start = 0;
        while (start < length && Character.isWhitespace(line.charAt(start))) start++;
        if (start >= length) return null;

        char first = line.charAt(start);
        if (first == '#' || first == '!') return null;

        StringBuilder key = new StringBuilder();
        for (int i = start; i < length; i++) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < length) {
                key.append(c).append(line.charAt(i + 1));
                i++;
                continue;
            }
            if (c == '=' || c == ':' || Character.isWhitespace(c)) break;
            key.append(c);
        }
        return key.length() == 0 ? null : key.toString();
    }

    private static boolean isContinuationLine(@NonNull String line) {
        int backslashes = 0;
        for (int i = line.length() - 1; i >= 0 && line.charAt(i) == '\\'; i--) {
            backslashes++;
        }
        return backslashes % 2 == 1;
    }

    private static boolean isBlankOrComment(@NonNull String line) {
        int i = 0;
        while (i < line.length() && Character.isWhitespace(line.charAt(i))) i++;
        return i == line.length() || line.charAt(i) == '#' || line.charAt(i) == '!';
    }

    @NonNull
    static String escapeValue(@NonNull String value) {
        StringBuilder builder = new StringBuilder();
        boolean leading = true;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\':
                    builder.append("\\\\");
                    leading = false;
                    break;
                case '\t':
                    builder.append("\\t");
                    leading = false;
                    break;
                case '\n':
                    builder.append("\\n");
                    leading = false;
                    break;
                case '\r':
                    builder.append("\\r");
                    leading = false;
                    break;
                case '\f':
                    builder.append("\\f");
                    leading = false;
                    break;
                case ' ':
                    if (leading) {
                        builder.append("\\ ");
                    } else {
                        builder.append(' ');
                    }
                    break;
                default:
                    leading = false;
                    if (c < 0x20) {
                        builder.append(String.format("\\u%04x", (int) c));
                    } else {
                        builder.append(c);
                    }
                    break;
            }
        }
        return builder.toString();
    }

}
