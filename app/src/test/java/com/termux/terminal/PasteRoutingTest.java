package com.termux.terminal;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ClipDescription;
import android.net.Uri;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;

@RunWith(RobolectricTestRunner.class)
public class PasteRoutingTest {

    private static final class RecordingBackend implements SessionBackend {
        String pastedText;
        byte[] pastedImage;
        int pasteCalls;
        int pasteImageCalls;

        @Override public void feed(byte[] bytes, int length) { }
        @Override public void resize(int columns, int rows, int cellWidth, int cellHeight) { }
        @Override public void reset() { }
        @Override public void updateTerminalSessionClient(TerminalSessionClient client) { }
        @Override public String getTitle() { return null; }
        @Override public TerminalViewport getViewport() { return null; }
        @Override public SessionFrame getFrame() { return null; }
        @Override public byte[] drainReplies() { return new byte[0]; }
        @Override public boolean pasteText(String text) {
            pasteCalls++;
            pastedText = text;
            return true;
        }
        @Override public boolean pasteImage(byte[] imagePng) {
            pasteImageCalls++;
            pastedImage = imagePng;
            return true;
        }
        @Override public void complete(int exitStatus) { }
        @Override public void close() { }
    }

    private static TerminalSession openSession(RecordingBackend backend) {
        TerminalSession session = new TerminalSession("/system/bin/sh", "/",
            new String[]{"/system/bin/sh"}, new String[0], 10,
            (TerminalSessionClient) java.lang.reflect.Proxy.newProxyInstance(
                TerminalSessionClient.class.getClassLoader(),
                new Class<?>[]{TerminalSessionClient.class},
                (proxy, method, args) -> {
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == int.class) return 0;
                    return null;
                }),
            (output, columns, rows, cellWidth, cellHeight, transcriptRows, client) -> backend);
        try {
            session.updateSize(80, 24, 8, 16);
            Assert.fail("Native spawn must fail in JVM unit tests");
        } catch (RuntimeException | Error expected) {
            // Expected before the fake backend can be used without a PTY.
        }
        session.mBackendClosed = false;
        session.mOutboundSink = (data, offset, count) -> ByteQueue.OfferResult.ACCEPTED;
        session.mShellPid = 1234;
        return session;
    }

    private static void appPaste(TerminalSession session, String text) throws Exception {
        Class<?> client = Class.forName("com.termux.app.terminal.TermuxTerminalSessionActivityClient");
        Method paste = client.getDeclaredMethod("pasteText", TerminalSession.class, String.class);
        paste.setAccessible(true);
        paste.invoke(null, session, text);
    }

    private static boolean clipboardPaste(Context context, TerminalSession session) throws Exception {
        Class<?> clipboard = Class.forName("com.termux.app.terminal.TerminalClipboard");
        Method paste = clipboard.getDeclaredMethod("pasteFromClipboard", Context.class, TerminalSession.class);
        paste.setAccessible(true);
        return (Boolean) paste.invoke(null, context, session);
    }

    private static byte[] png(int width, int height) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}, 0, 8);
        writeInt(out, 13);
        out.write('I');
        out.write('H');
        out.write('D');
        out.write('R');
        writeInt(out, width);
        writeInt(out, height);
        out.write(new byte[]{8, 6, 0, 0, 0}, 0, 5);
        writeInt(out, 0);
        return out.toByteArray();
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    @Test
    public void appPasteRoutesRawTextOnceAndRejectsOversized() throws Exception {
        RecordingBackend backend = new RecordingBackend();
        TerminalSession session = openSession(backend);

        appPaste(session, "line\ncontrol\u001b");
        Assert.assertEquals(1, backend.pasteCalls);
        Assert.assertEquals("line\ncontrol\u001b", backend.pastedText);

        StringBuilder oversized = new StringBuilder(64 * 1024 + 1);
        for (int i = 0; i < 64 * 1024 + 1; i++) oversized.append('a');
        appPaste(session, oversized.toString());
        Assert.assertEquals(1, backend.pasteCalls);
    }

    @Test
    public void imageOnlyClipboardPastesImageAndPrefersTextWhenBothExist() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        ClipboardManager manager = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        Uri uri = Uri.parse("content://com.termux.test/image/paste");
        byte[] png = png(2, 2);
        Shadows.shadowOf(context.getContentResolver())
            .registerInputStream(uri, new ByteArrayInputStream(png));

        RecordingBackend imageBackend = new RecordingBackend();
        TerminalSession imageSession = openSession(imageBackend);
        manager.setPrimaryClip(new ClipData("image", new String[]{"image/png"},
            new ClipData.Item(uri)));
        Assert.assertTrue(clipboardPaste(context, imageSession));
        Assert.assertEquals(0, imageBackend.pasteCalls);
        Assert.assertEquals(1, imageBackend.pasteImageCalls);
        Assert.assertArrayEquals(png, imageBackend.pastedImage);

        RecordingBackend bothBackend = new RecordingBackend();
        TerminalSession bothSession = openSession(bothBackend);
        ClipData both = new ClipData("both", new String[]{
            ClipDescription.MIMETYPE_TEXT_PLAIN, "image/png"}, new ClipData.Item("text wins"));
        both.addItem(new ClipData.Item(uri));
        manager.setPrimaryClip(both);
        Assert.assertTrue(clipboardPaste(context, bothSession));
        Assert.assertEquals(1, bothBackend.pasteCalls);
        Assert.assertEquals("text wins", bothBackend.pastedText);
        Assert.assertEquals(0, bothBackend.pasteImageCalls);
    }

}
