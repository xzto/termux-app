package com.termux.shared.settings.properties;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.shared.file.FileUtils;
import com.termux.shared.file.filesystem.FileType;
import com.termux.shared.logger.Logger;
import com.termux.terminal.ConfigFilePolicy;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;

/**
 * Loads a `.properties` file and processes local `include = path` directives in order.
 * Included files are read as local regular files only, with depth, size and cycle limits.
 */
final class PropertiesFileLoader {

    static final String INCLUDE_KEY = "include";
    static final int MAX_INCLUDE_DEPTH = 8;
    static final int MAX_FILE_SIZE_BYTES = 256 * 1024;
    static final int MAX_TOTAL_SIZE_BYTES = 256 * 1024;

    private static final String LOG_TAG = "PropertiesFileLoader";

    private final Properties mProperties = new Properties();
    private final Set<String> mMultiValueKeys;
    private final Set<String> mActiveCanonicalPaths = new HashSet<>();
    private final File mAllowedCanonicalRoot;
    private long mTotalBytesRead;

    private PropertiesFileLoader(@NonNull Set<String> multiValueKeys, @Nullable File allowedRoot) {
        mMultiValueKeys = multiValueKeys;
        mAllowedCanonicalRoot = ConfigFilePolicy.canonicalRoot(allowedRoot);
    }

    @NonNull
    static Properties load(@NonNull File propertiesFile) throws IOException {
        return load(propertiesFile, Collections.emptySet(), null);
    }

    @NonNull
    static Properties load(@NonNull File propertiesFile, @NonNull Set<String> multiValueKeys) throws IOException {
        return load(propertiesFile, multiValueKeys, null);
    }

    @NonNull
    static Properties load(@NonNull File propertiesFile, @NonNull Set<String> multiValueKeys,
                           @Nullable File allowedRoot) throws IOException {
        PropertiesFileLoader loader = new PropertiesFileLoader(multiValueKeys, allowedRoot);
        File rootFile = propertiesFile;
        if (loader.mAllowedCanonicalRoot != null) {
            rootFile = ConfigFilePolicy.resolveAllowedFile(propertiesFile, allowedRoot);
            if (rootFile == null) {
                throw new IOException("Properties file is not an allowed regular file: \""
                    + propertiesFile.getPath() + "\"");
            }
        } else {
            // Includes resolve relative to the canonical root file, so a symlinked
            // termux.properties uses the directory of its real target.
            rootFile = propertiesFile.getCanonicalFile();
        }
        loader.loadFileContents(rootFile, rootFile.getCanonicalPath(), 0, loader.mProperties);
        return loader.mProperties;
    }

    private void loadFileContents(@NonNull File file, @NonNull String canonicalPath, int depth,
                                  @NonNull Properties target) throws IOException {
        if (!mActiveCanonicalPaths.add(canonicalPath))
            throw new IOException("Cyclic include: \"" + file.getPath() + "\"");
        try {
            byte[] bytes = readFileBytes(file);
            processContent(new String(bytes, StandardCharsets.UTF_8), file, depth, target);
        } finally {
            mActiveCanonicalPaths.remove(canonicalPath);
        }
    }

    @NonNull
    private byte[] readFileBytes(@NonNull File file) throws IOException {
        long fileLength = file.length();
        if (fileLength > MAX_FILE_SIZE_BYTES)
            throw new IOException("File exceeds maximum size of " + MAX_FILE_SIZE_BYTES + " bytes");
        if (mTotalBytesRead + fileLength > MAX_TOTAL_SIZE_BYTES)
            throw new IOException("Properties files exceed total maximum size of " + MAX_TOTAL_SIZE_BYTES + " bytes");

        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            long total = mTotalBytesRead;
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (out.size() + (long) read > MAX_FILE_SIZE_BYTES)
                    throw new IOException("File exceeds maximum size of " + MAX_FILE_SIZE_BYTES + " bytes");
                if (total + read > MAX_TOTAL_SIZE_BYTES)
                    throw new IOException("Properties files exceed total maximum size of " + MAX_TOTAL_SIZE_BYTES + " bytes");
                out.write(buffer, 0, read);
                total += read;
            }
            mTotalBytesRead = total;
            return out.toByteArray();
        }
    }

    private void processContent(@NonNull String content, @NonNull File file, int depth,
                                @NonNull Properties target) throws IOException {
        int length = content.length();
        int pos = 0;
        int segmentStart = 0;
        boolean continuation = false;

        while (pos < length) {
            int lineEnd = findLineEnd(content, pos);
            int next = nextLineStart(content, lineEnd);
            String line = content.substring(pos, lineEnd);

            if (!continuation) {
                if (isBlankOrComment(line)) {
                    pos = next;
                    continue;
                }

                if (isIncludeDirective(line)) {
                    loadProperties(target, content.substring(segmentStart, pos));

                    StringBuilder logicalLine = new StringBuilder(line);
                    String currentLine = line;
                    int logicalEnd = next;
                    while (hasContinuationBackslash(currentLine) && logicalEnd < length) {
                        int continuationEnd = findLineEnd(content, logicalEnd);
                        int continuationNext = nextLineStart(content, continuationEnd);
                        currentLine = content.substring(logicalEnd, continuationEnd);
                        logicalLine.append('\n').append(currentLine);
                        logicalEnd = continuationNext;
                    }

                    processIncludeDirective(logicalLine.toString(), file, depth, target);
                    pos = logicalEnd;
                    segmentStart = logicalEnd;
                    continuation = false;
                    continue;
                }
            }

            continuation = hasContinuationBackslash(line);
            pos = next;
        }

        loadProperties(target, content.substring(segmentStart));
    }

    private void processIncludeDirective(@NonNull String logicalLine, @NonNull File includingFile,
                                         int depth, @NonNull Properties target) {
        if (depth >= MAX_INCLUDE_DEPTH) {
            Logger.logWarn(LOG_TAG, "Ignoring include in \"" + includingFile.getAbsolutePath()
                + "\": maximum include depth (" + MAX_INCLUDE_DEPTH + ") exceeded");
            return;
        }

        String includeValue = parseIncludeValue(logicalLine, includingFile);
        if (includeValue == null) return;

        File includeFile = resolveIncludeFile(includeValue, includingFile);
        if (includeFile == null) return;

        String canonicalPath;
        boolean symlink;
        try {
            canonicalPath = includeFile.getCanonicalPath();
            symlink = isFinalSymlink(includeFile, canonicalPath);
        } catch (IOException e) {
            Logger.logWarn(LOG_TAG, "Ignoring include \"" + includeFile.getPath() + "\" in \""
                + includingFile.getAbsolutePath() + "\": " + e.getMessage());
            return;
        }

        if (mActiveCanonicalPaths.contains(canonicalPath)) {
            Logger.logWarn(LOG_TAG, "Ignoring cyclic include \"" + includeFile.getPath() + "\" in \""
                + includingFile.getAbsolutePath() + "\"");
            return;
        }

        if (mAllowedCanonicalRoot != null) {
            if (!ConfigFilePolicy.isInside(new File(canonicalPath), mAllowedCanonicalRoot)) {
                Logger.logWarn(LOG_TAG, "Ignoring include \"" + includeFile.getPath() + "\" in \""
                    + includingFile.getAbsolutePath() + "\": target is outside the allowed directory");
                return;
            }
        } else if (symlink) {
            Logger.logWarn(LOG_TAG, "Ignoring include \"" + includeFile.getPath() + "\" in \""
                + includingFile.getAbsolutePath() + "\": symlinks require an allowed root");
            return;
        }

        File resolvedInclude = new File(canonicalPath);
        FileType fileType = FileUtils.getFileType(canonicalPath, false);
        if (fileType != FileType.REGULAR) {
            Logger.logWarn(LOG_TAG, "Ignoring include \"" + includeFile.getPath() + "\" in \""
                + includingFile.getAbsolutePath() + "\": not a regular file (" + fileType.getName() + ")");
            return;
        }

        if (!resolvedInclude.canRead()) {
            Logger.logWarn(LOG_TAG, "Ignoring include \"" + includeFile.getPath() + "\" in \""
                + includingFile.getAbsolutePath() + "\": not readable");
            return;
        }

        Properties included = new Properties();
        try {
            loadFileContents(resolvedInclude, canonicalPath, depth + 1, included);
            target.putAll(included);
        } catch (Exception e) {
            Logger.logWarn(LOG_TAG, "Ignoring include \"" + includeFile.getPath() + "\" in \""
                + includingFile.getAbsolutePath() + "\": " + e.getMessage());
        }
    }

    @Nullable
    private static String parseIncludeValue(@NonNull String logicalLine, @NonNull File includingFile) {
        Properties directive = new Properties();
        try {
            directive.load(new StringReader(logicalLine));
        } catch (IOException | IllegalArgumentException e) {
            Logger.logWarn(LOG_TAG, "Ignoring malformed include directive in \""
                + includingFile.getAbsolutePath() + "\": " + e.getMessage());
            return null;
        }

        String value = directive.getProperty(INCLUDE_KEY);
        if (value == null) return null;
        value = value.trim();
        if (value.isEmpty()) {
            Logger.logWarn(LOG_TAG, "Ignoring empty include directive in \"" + includingFile.getAbsolutePath() + "\"");
            return null;
        }
        return value;
    }

    @Nullable
    private static File resolveIncludeFile(@NonNull String value, @NonNull File includingFile) {
        if (value.startsWith("~") || value.startsWith("$") || value.startsWith("`")) {
            Logger.logWarn(LOG_TAG, "Ignoring include \"" + value + "\" in \"" + includingFile.getAbsolutePath()
                + "\": shell expansion is not supported");
            return null;
        }

        if (isUriLike(value) || value.contains("://")) {
            Logger.logWarn(LOG_TAG, "Ignoring include \"" + value + "\" in \"" + includingFile.getAbsolutePath()
                + "\": only local file paths are supported");
            return null;
        }

        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                Logger.logWarn(LOG_TAG, "Ignoring include \"" + value + "\" in \"" + includingFile.getAbsolutePath()
                    + "\": invalid path");
                return null;
            }
        }

        File file = new File(value);
        if (file.isAbsolute()) return file;

        File parent = includingFile.getAbsoluteFile().getParentFile();
        if (parent == null) {
            Logger.logWarn(LOG_TAG, "Ignoring relative include \"" + value + "\" in \""
                + includingFile.getAbsolutePath() + "\": no parent directory");
            return null;
        }
        return new File(parent, value);
    }

    private static boolean isFinalSymlink(@NonNull File file, @NonNull String canonicalPath) throws IOException {
        File parent = file.getAbsoluteFile().getParentFile();
        if (parent == null) return false;
        String lexicalPath = new File(parent.getCanonicalPath(), file.getName()).getAbsolutePath();
        return !canonicalPath.equals(lexicalPath);
    }

    private static boolean isUriLike(@NonNull String value) {
        int colon = value.indexOf(':');
        if (colon <= 0) return false;
        char first = value.charAt(0);
        if (!((first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z'))) return false;
        for (int i = 0; i < colon; i++) {
            char c = value.charAt(i);
            boolean schemeChar = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '+' || c == '-' || c == '.';
            if (!schemeChar) return false;
        }
        return true;
    }

    private static boolean isIncludeDirective(@NonNull String line) {
        int length = line.length();
        int i = 0;
        while (i < length && isPropertiesWhitespace(line.charAt(i))) i++;
        if (!line.regionMatches(i, INCLUDE_KEY, 0, INCLUDE_KEY.length())) return false;
        i += INCLUDE_KEY.length();
        if (i == length) return true;
        char c = line.charAt(i);
        return c == '=' || c == ':' || isPropertiesWhitespace(c);
    }

    private static boolean isBlankOrComment(@NonNull String line) {
        int length = line.length();
        int i = 0;
        while (i < length && isPropertiesWhitespace(line.charAt(i))) i++;
        if (i == length) return true;
        char c = line.charAt(i);
        return c == '#' || c == '!';
    }

    private static boolean isPropertiesWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\f';
    }

    private static boolean hasContinuationBackslash(@NonNull CharSequence line) {
        int backslashes = 0;
        for (int i = line.length() - 1; i >= 0 && line.charAt(i) == '\\'; i--) backslashes++;
        return backslashes % 2 == 1;
    }

    private static int findLineEnd(@NonNull String content, int start) {
        int length = content.length();
        int i = start;
        while (i < length) {
            char c = content.charAt(i);
            if (c == '\n' || c == '\r') break;
            i++;
        }
        return i;
    }

    private static int nextLineStart(@NonNull String content, int lineEnd) {
        int length = content.length();
        if (lineEnd >= length) return length;
        if (content.charAt(lineEnd) == '\r' && lineEnd + 1 < length && content.charAt(lineEnd + 1) == '\n')
            return lineEnd + 2;
        return lineEnd + 1;
    }

    private void loadProperties(@NonNull Properties target, @NonNull String raw) throws IOException {
        if (raw.isEmpty()) return;
        // Parse each segment separately so repeated multi-value keys accumulate within the
        // segment while an include still replaces the key as a whole via putAll.
        Properties segment = new MultiValueProperties(mMultiValueKeys);
        segment.load(new StringReader(raw));
        target.putAll(segment);
    }

    private static final class MultiValueProperties extends Properties {
        private final Set<String> mMultiValueKeys;

        MultiValueProperties(@NonNull Set<String> multiValueKeys) {
            mMultiValueKeys = multiValueKeys;
        }

        @Override
        public synchronized Object put(Object key, Object value) {
            if (mMultiValueKeys.contains(key) && value instanceof String) {
                Object existing = get(key);
                if (existing instanceof String) value = existing + "\n" + value;
            }
            return super.put(key, value);
        }
    }

}
