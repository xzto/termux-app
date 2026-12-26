package com.termux.terminal;

import java.io.File;
import java.io.IOException;

/** Canonical containment checks for Termux config files that may be symlinks. */
public final class ConfigFilePolicy {

    private ConfigFilePolicy() {}

    /** Canonical allowed symlink target root, or null when no root is configured. */
    public static File canonicalRoot(File allowedRoot) {
        if (allowedRoot == null || !allowedRoot.isDirectory()) return null;
        try {
            return allowedRoot.getCanonicalFile();
        } catch (IOException e) {
            return null;
        }
    }

    /** True when the canonical file path is strictly inside the canonical root directory. */
    public static boolean isInside(File canonicalFile, File canonicalRoot) {
        String prefix = canonicalRoot.getPath();
        if (!prefix.endsWith(File.separator)) prefix += File.separator;
        return canonicalFile.getPath().startsWith(prefix);
    }

    /**
     * Canonicalize a config file and require it to be a readable regular file inside
     * {@code allowedRoot}. A null root, or a root that is missing/not a directory and therefore
     * cannot be canonicalized, skips containment and keeps legacy direct-file behavior.
     */
    public static File resolveAllowedFile(File file, File allowedRoot) {
        if (file == null) return null;
        try {
            File canonicalFile = file.getCanonicalFile();
            File canonicalRoot = canonicalRoot(allowedRoot);
            if (canonicalRoot != null && !isInside(canonicalFile, canonicalRoot)) return null;
            if (!canonicalFile.isFile() || !canonicalFile.canRead()) return null;
            return canonicalFile;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Canonicalize a config file path that may not exist yet and require it to stay inside
     * {@code allowedRoot} when the root canonicalizes. Same root fallback as
     * {@link #resolveAllowedFile(File, File)}.
     */
    public static File resolveAllowedCreateFile(File file, File allowedRoot) {
        if (file == null) return null;
        try {
            File canonicalFile = file.getCanonicalFile();
            File canonicalRoot = canonicalRoot(allowedRoot);
            if (canonicalRoot != null && !isInside(canonicalFile, canonicalRoot)) return null;
            return canonicalFile;
        } catch (IOException e) {
            return null;
        }
    }

}
