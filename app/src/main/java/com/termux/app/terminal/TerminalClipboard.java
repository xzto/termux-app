package com.termux.app.terminal;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.net.Uri;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.R;
import com.termux.shared.logger.Logger;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertiesFile;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.shell.TermuxShellManager;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.terminal.TerminalClipboardRequest;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.graphics.ImagePixels;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

/** Opt-in terminal clipboard policy (OSC 52 and Kitty OSC 5522), prompts and main-thread access. */
public final class TerminalClipboard {

    static final int MAX_PREVIEW_CHARS = 4096;
    static final int MAX_IMAGE_PNG_BYTES = 1024 * 1024;
    private static final String LOG_TAG = "TerminalClipboard";
    private static final String MIME_IMAGE_PNG = "image/png";
    private static final byte[] PNG_SIGNATURE = {
        (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'
    };

    private TerminalClipboard() {
    }

    static boolean isMainThread() {
        return Looper.myLooper() == Looper.getMainLooper();
    }

    public static void applyPolicy(@NonNull Context context, @NonNull TerminalSession session) {
        TermuxAppSharedProperties properties = TermuxAppSharedProperties.init(context);
        boolean writesEnabled = properties.areTerminalClipboardWritesEnabled();
        session.setClipboardReadsEnabled(properties.areTerminalClipboardReadsEnabled());
        session.setClipboardWritesEnabled(writesEnabled);
        session.setClipboardWritesAlwaysAllowed(writesEnabled
            && properties.areTerminalClipboardWritesAlwaysAllowed());
    }

    static boolean setWritesAlwaysAllowed(@NonNull Context context, boolean value) {
        return setWritesAlwaysAllowed(context, value, TermuxConstants.TERMUX_PROPERTIES_PRIMARY_FILE);
    }

    static boolean setWritesAlwaysAllowed(@NonNull Context context, boolean value,
                                          @Nullable File primaryPropertiesFile) {
        TermuxAppSharedProperties properties = TermuxAppSharedProperties.init(context);
        File file = TermuxPropertiesFile.getWritableFile(properties.getPropertiesFile(),
            primaryPropertiesFile);
        if (file == null) return false;
        if (!new TermuxPropertiesFile(file).setProperty(
            TermuxPropertyConstants.KEY_TERMINAL_CLIPBOARD_WRITES_ALWAYS, String.valueOf(value))) {
            return false;
        }
        properties.loadTermuxPropertiesFromDisk();
        return true;
    }

    /** Reapply the opt-in clipboard settings to live sessions and cancel pending prompts when disabled. */
    public static void onPreferenceChanged(@NonNull Context context) {
        TermuxShellManager shellManager = TermuxShellManager.getShellManager();
        if (shellManager == null) return;
        for (TermuxSession termuxSession : new ArrayList<>(shellManager.mTermuxSessions)) {
            TerminalSession session = termuxSession.getTerminalSession();
            if (session != null) applyPolicy(context, session);
        }
    }

    static String promptTitle(Context context, TerminalClipboardRequest request) {
        return context.getString(request.kind == TerminalClipboardRequest.Kind.CLEAR
            ? R.string.termux_terminal_clipboard_clear_title
            : R.string.termux_terminal_clipboard_write_title);
    }

    static String promptMessage(Context context, TerminalClipboardRequest request) {
        StringBuilder message = new StringBuilder();
        message.append(context.getString(R.string.termux_terminal_clipboard_prompt_selection,
            request.selection));
        if (request.kind == TerminalClipboardRequest.Kind.CLEAR) {
            message.append('\n').append(context.getString(R.string.termux_terminal_clipboard_prompt_clear));
            return message.toString();
        }
        String text = request.text == null ? "" : request.text;
        int bytes = text.getBytes(StandardCharsets.UTF_8).length;
        message.append('\n').append(context.getString(R.string.termux_terminal_clipboard_prompt_bytes, bytes));
        message.append("\n\n").append(previewText(context, text));
        return message.toString();
    }

    static String previewText(Context context, String text) {
        String value = text == null ? "" : text;
        boolean truncated = value.length() > MAX_PREVIEW_CHARS;
        String shown = truncated ? value.substring(0, MAX_PREVIEW_CHARS) : value;
        StringBuilder out = new StringBuilder(shown.length() + 32);
        for (int i = 0; i < shown.length(); ) {
            int codePoint = shown.codePointAt(i);
            i += Character.charCount(codePoint);
            if (codePoint == '\r') {
                if (i < shown.length() && shown.charAt(i) == '\n') i++;
                out.append('\n');
                continue;
            }
            if (codePoint == '\n') {
                out.append('\n');
                continue;
            }
            if (codePoint == '\t') {
                out.append(' ');
                continue;
            }
            if (codePoint < 0x20 || (codePoint >= 0x7F && codePoint <= 0x9F)) continue;
            if (codePoint == 0x2028 || codePoint == 0x2029) {
                out.append('\n');
                continue;
            }
            if (isBidiControl(codePoint)) continue;
            int type = Character.getType(codePoint);
            if (type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
                || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR) continue;
            out.appendCodePoint(codePoint);
        }
        if (truncated) {
            out.append('\n').append(context.getString(R.string.termux_terminal_clipboard_prompt_truncated,
                MAX_PREVIEW_CHARS, value.length()));
        }
        return out.toString();
    }

    private static boolean isBidiControl(int codePoint) {
        return codePoint == 0x061C || codePoint == 0x200E || codePoint == 0x200F
            || (codePoint >= 0x202A && codePoint <= 0x202E)
            || (codePoint >= 0x2066 && codePoint <= 0x2069);
    }

    static boolean apply(@Nullable Context context, @NonNull TerminalClipboardRequest request) {
        if (context == null || request == null) return false;
        if (!isMainThread()) {
            Logger.logWarn(LOG_TAG, "Ignored terminal clipboard write off the main thread");
            return false;
        }
        try {
            ClipboardManager manager = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (manager == null) return false;
            if (request.kind == TerminalClipboardRequest.Kind.CLEAR) {
                manager.setPrimaryClip(ClipData.newPlainText("", ""));
            } else if (request.kind == TerminalClipboardRequest.Kind.WRITE && request.text != null) {
                manager.setPrimaryClip(ClipData.newPlainText("Terminal clipboard", request.text));
            } else {
                return false;
            }
            return true;
        } catch (RuntimeException e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed terminal clipboard write", e);
            return false;
        }
    }

    @Nullable
    static String read(Context context) {
        if (context == null || !isMainThread()) return null;
        ClipboardManager manager = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (manager == null) return null;
        ClipData clip = manager.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return null;
        ClipData.Item item = clip.getItemAt(0);
        if (item == null) return null;
        // Never coerce URIs or binary clips: image clipboard items must not paste as text.
        CharSequence text = item.getText();
        // UTF-8 bytes are never fewer than UTF-16 units; skip materializing oversized text.
        if (text == null || text.length() > TerminalClipboardRequest.MAX_READ_REPLY_TEXT_BYTES) return null;
        return text.toString();
    }

    /** Paste clipboard text when present, otherwise bounded image/png bytes; main thread only. */
    static boolean pasteFromClipboard(@NonNull Context context, @NonNull TerminalSession session) {
        if (!isMainThread()) return false;
        String text = read(context);
        if (text != null && !text.isEmpty()) {
            return TermuxTerminalSessionActivityClient.pasteText(session, text);
        }
        byte[] imagePng = readImagePng(context);
        return imagePng != null && session.pasteImage(imagePng);
    }

    /**
     * Read a bounded image/png clipboard item from a content:// URI without decoding it.
     * Returns null for non-image clips, non-content URIs, oversized or invalid PNG data.
     */
    @Nullable
    static byte[] readImagePng(@Nullable Context context) {
        if (context == null || !isMainThread()) return null;
        try {
            ClipboardManager manager = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (manager == null) return null;
            ClipData clip = manager.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return null;
            ClipDescription description = clip.getDescription();
            if (description == null) return null;
            if (!description.hasMimeType(MIME_IMAGE_PNG)
                && !description.hasMimeType(ClipDescription.MIMETYPE_TEXT_URILIST)) return null;
            ClipData.Item item = clip.getItemAt(0);
            if (item == null) return null;
            Uri uri = item.getUri();
            if (uri == null || !"content".equals(uri.getScheme())) return null;
            byte[] data = readBounded(context, uri);
            if (data == null || !isValidPng(data)) return null;
            return data;
        } catch (IOException | RuntimeException e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed terminal clipboard image read", e);
            return null;
        }
    }

    @Nullable
    private static byte[] readBounded(Context context, Uri uri) throws IOException {
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_IMAGE_PNG_BYTES) return null;
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static boolean isValidPng(byte[] data) {
        // Signature + IHDR length/type + 13-byte IHDR body.
        if (data == null || data.length < 29) return false;
        for (int i = 0; i < PNG_SIGNATURE.length; i++) {
            if (data[i] != PNG_SIGNATURE[i]) return false;
        }
        long chunkLength = readUnsignedInt(data, 8);
        if (chunkLength != 13) return false;
        if (data[12] != 'I' || data[13] != 'H' || data[14] != 'D' || data[15] != 'R') return false;
        long width = readUnsignedInt(data, 16);
        long height = readUnsignedInt(data, 20);
        if (width <= 0 || height <= 0
            || width > ImagePixels.MAX_DIMENSION || height > ImagePixels.MAX_DIMENSION) return false;
        long pixels = width * height;
        if (pixels > ImagePixels.MAX_PIXEL_COUNT) return false;
        if (pixels * 4 > ImagePixels.MAX_DATA_BYTES) return false;
        return true;
    }

    private static long readUnsignedInt(byte[] data, int offset) {
        return ((long) (data[offset] & 0xFF) << 24)
            | ((long) (data[offset + 1] & 0xFF) << 16)
            | ((long) (data[offset + 2] & 0xFF) << 8)
            | (long) (data[offset + 3] & 0xFF);
    }

}
