package com.termux.app.terminal;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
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

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

/** Opt-in terminal clipboard policy (OSC 52 and Kitty OSC 5522), prompts and main-thread access. */
public final class TerminalClipboard {

    static final int MAX_PREVIEW_CHARS = 4096;
    private static final String LOG_TAG = "TerminalClipboard";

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
        CharSequence text = clip.getItemAt(0).getText();
        if (text == null) text = clip.getItemAt(0).coerceToText(context);
        // UTF-8 bytes are never fewer than UTF-16 units; skip materializing oversized text.
        if (text == null || text.length() > TerminalClipboardRequest.MAX_READ_REPLY_TEXT_BYTES) return null;
        return text.toString();
    }

}
