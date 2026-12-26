package com.termux.app.terminal;

import android.app.AlertDialog;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.view.MotionEvent;

import com.termux.app.TerminalTestProperties;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalViewport;
import com.termux.view.TerminalView;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowToast;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;

@RunWith(RobolectricTestRunner.class)
public class TermuxTerminalViewClientHyperlinkTest {

    private static TermuxActivity buildActivity() {
        return Robolectric.buildActivity(TermuxActivity.class).get();
    }

    private static void assertReadOnlyGrant(Intent intent, Uri uri) {
        Assert.assertNotNull(intent.getClipData());
        Assert.assertEquals(uri, intent.getClipData().getItemAt(0).getUri());
        Assert.assertTrue((intent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
        Assert.assertEquals(0, intent.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
    }

    @Test
    public void httpHyperlinkTapShowsActionsAndOpenLaunchesWithoutSecondDialog() {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        Assert.assertTrue(client.onHyperlinkClick("HTTPS://EXAMPLE.COM/path?q=1"));
        AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(prompt);
        Assert.assertEquals("https://example.com/path?q=1",
            Shadows.shadowOf(prompt).getMessage().toString());
        Assert.assertNull("Tap must not launch directly", shadowActivity.peekNextStartedActivity());

        prompt.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        Intent started = shadowActivity.getNextStartedActivity();
        Assert.assertNotNull(started);
        Assert.assertEquals(Intent.ACTION_VIEW, started.getAction());
        Assert.assertEquals("https://example.com/path?q=1", started.getData().toString());
        Assert.assertNull(shadowActivity.getNextStartedActivity());
        Assert.assertSame("Open must not show a second confirmation dialog",
            prompt, ShadowAlertDialog.getLatestAlertDialog());
    }

    @Test
    public void httpHyperlinkCancelDoesNotLaunch() {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        Assert.assertTrue(client.onHyperlinkClick("https://example.com/cancel"));
        AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(prompt);
        prompt.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertNull("Prompt cancel must not launch", shadowActivity.peekNextStartedActivity());
        Assert.assertSame(prompt, ShadowAlertDialog.getLatestAlertDialog());
    }

    @Test
    public void rejectedHyperlinksShowFailureToastWithoutDialogOrLaunch() {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        String[] rejected = {
            "javascript:alert(1)",
            "https://user:pass@example.com/",
            "https://example.com/\u202Eevil",
            "file://example.com/etc/passwd",
            "file://user@localhost/etc/passwd",
            "file:///etc/../passwd",
            "file:///etc/%2e%2e/passwd",
            "file:///etc/%00",
            "file:///etc/a%E2%80%AEb",
            "file:///etc/a%ZZb"
        };
        for (String uri : rejected) {
            Assert.assertTrue(uri, client.onHyperlinkClick(uri));
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            Assert.assertEquals("No app can open this link.", ShadowToast.getTextOfLatestToast());
        }
        Assert.assertNull(ShadowAlertDialog.getLatestAlertDialog());
        Assert.assertNull(shadowActivity.peekNextStartedActivity());
    }

    @Test
    public void rejectedEncodedHyperlinksShowFailureToast() {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        String[] rejected = {
            "https://example.com/a%0Ab",
            "https://example.com/a%E2%80%AEb",
            "https://example.com/a%00b"
        };
        for (String uri : rejected) {
            Assert.assertTrue(uri, client.onHyperlinkClick(uri));
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            Assert.assertEquals("No app can open this link.", ShadowToast.getTextOfLatestToast());
        }
        Assert.assertNull(ShadowAlertDialog.getLatestAlertDialog());
        Assert.assertNull(shadowActivity.peekNextStartedActivity());
    }

    @Test
    public void fileHyperlinkPromptShowsNormalizedUriAndCancelDoesNotLaunch() throws Exception {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        File target = createAllowedFile("cancel link.txt");
        try {
            String uri = "file://" + target.getAbsolutePath().replace(" ", "%20");
            Assert.assertTrue(client.onHyperlinkClick(uri));
            AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();
            Assert.assertNotNull(prompt);
            Assert.assertEquals(uri, Shadows.shadowOf(prompt).getMessage().toString());
            Assert.assertNull(shadowActivity.peekNextStartedActivity());

            prompt.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            Assert.assertNull(shadowActivity.peekNextStartedActivity());
            Assert.assertSame(prompt, ShadowAlertDialog.getLatestAlertDialog());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
        }
    }

    @Test
    public void fileHyperlinkOpenDirectlyOpensChooserWithReadOnlyContentGrant() throws Exception {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        File target = createAllowedFile("open link.txt");
        try {
            String uri = "file://" + target.getAbsolutePath().replace(" ", "%20");
            Assert.assertTrue(client.onHyperlinkClick(uri));
            AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();
            Assert.assertNotNull(prompt);
            prompt.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            Intent started = shadowActivity.getNextStartedActivity();
            Assert.assertNotNull(started);
            Assert.assertEquals(Intent.ACTION_CHOOSER, started.getAction());
            Assert.assertSame("Open must not show a second confirmation dialog",
                prompt, ShadowAlertDialog.getLatestAlertDialog());
            Uri contentUri = TerminalHyperlinkOpener.contentUriFor(target.getCanonicalFile());
            assertReadOnlyGrant(started, contentUri);
            Intent view = started.getParcelableExtra(Intent.EXTRA_INTENT);
            Assert.assertNotNull(view);
            Assert.assertEquals(Intent.ACTION_VIEW, view.getAction());
            Assert.assertEquals(contentUri, view.getData());
            assertReadOnlyGrant(view, contentUri);
            Intent[] initial = (Intent[]) started.getParcelableArrayExtra(Intent.EXTRA_INITIAL_INTENTS);
            Assert.assertNotNull(initial);
            Assert.assertEquals(2, initial.length);
            Assert.assertEquals(Intent.ACTION_EDIT, initial[0].getAction());
            Assert.assertEquals(Intent.ACTION_SEND, initial[1].getAction());
            Assert.assertEquals(contentUri, initial[1].getParcelableExtra(Intent.EXTRA_STREAM));
            assertReadOnlyGrant(initial[0], contentUri);
            assertReadOnlyGrant(initial[1], contentUri);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
        }
    }

    @Test
    public void directoryHyperlinkOpenDirectlyOpensFileManagerWithReadOnlyGrant() throws Exception {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        File target = createAllowedDirectory("open dir");
        try {
            String uri = "file://" + target.getAbsolutePath().replace(" ", "%20");
            Assert.assertTrue(client.onHyperlinkClick(uri));
            AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();
            Assert.assertNotNull(prompt);
            prompt.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            Intent started = shadowActivity.getNextStartedActivity();
            Assert.assertNotNull(started);
            Assert.assertEquals(Intent.ACTION_VIEW, started.getAction());
            Assert.assertEquals(DocumentsContract.Document.MIME_TYPE_DIR, started.getType());
            Assert.assertSame("Open must not show a second confirmation dialog",
                prompt, ShadowAlertDialog.getLatestAlertDialog());
            Uri contentUri = TerminalHyperlinkOpener.contentUriFor(target.getCanonicalFile());
            Assert.assertEquals(contentUri, started.getData());
            assertReadOnlyGrant(started, contentUri);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
        }
    }

    @Test
    public void missingOrOutsideProviderRootFileHyperlinkFailsClosed() {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        Assert.assertTrue(client.onHyperlinkClick("file:///etc/passwd"));
        AlertDialog firstPrompt = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(firstPrompt);
        firstPrompt.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertEquals("No app can open this link.", ShadowToast.getTextOfLatestToast());

        Assert.assertTrue(client.onHyperlinkClick(
            "file://" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/missing-osc8-target"));
        AlertDialog secondPrompt = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(secondPrompt);
        secondPrompt.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertEquals("No app can open this link.", ShadowToast.getTextOfLatestToast());
        Assert.assertNull(shadowActivity.peekNextStartedActivity());
    }

    @Test
    public void hyperlinkPromptCopyCopiesUriWithoutOpening() {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        Assert.assertTrue(client.onHyperlinkLongPress("https://example.com/prompt?q=1"));
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        Assert.assertEquals("https://example.com/prompt?q=1",
            Shadows.shadowOf(dialog).getMessage().toString());

        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        Assert.assertNotNull(clipboard.getPrimaryClip());
        Assert.assertEquals("https://example.com/prompt?q=1",
            clipboard.getPrimaryClip().getItemAt(0).getText().toString());
        Assert.assertNull(shadowActivity.peekNextStartedActivity());
    }

    @Test
    public void hyperlinkPromptOpenLaunchesWithoutSecondDialog() {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        Assert.assertTrue(client.onHyperlinkClick("https://example.com/prompt-open"));
        AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(prompt);
        Assert.assertEquals("https://example.com/prompt-open",
            Shadows.shadowOf(prompt).getMessage().toString());
        prompt.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        Intent started = shadowActivity.getNextStartedActivity();
        Assert.assertNotNull(started);
        Assert.assertEquals(Intent.ACTION_VIEW, started.getAction());
        Assert.assertEquals("https://example.com/prompt-open", started.getData().toString());
        Assert.assertSame("Open must not show a second confirmation dialog",
            prompt, ShadowAlertDialog.getLatestAlertDialog());
    }

    @Test
    public void hyperlinkPromptOpenForUnresolvableFileShowsFailureToast() {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        String uri = "file://" + TermuxConstants.TERMUX_HOME_DIR_PATH + "/missing-prompt-target";
        Assert.assertTrue(client.onHyperlinkLongPress(uri));
        AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(prompt);
        Assert.assertEquals(uri, Shadows.shadowOf(prompt).getMessage().toString());
        prompt.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertEquals("No app can open this link.", ShadowToast.getTextOfLatestToast());
        Assert.assertNull(shadowActivity.peekNextStartedActivity());
        Assert.assertSame(prompt, ShadowAlertDialog.getLatestAlertDialog());
    }

    @Test
    public void rejectedTapAndLongPressPromptsNeverExposeRawUriOrClipboard() {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);

        String[] rejected = {
            "https://example.com/\u202Eevil",
            "https://example.com/a\nb",
            "https://example.com/a\u0000b",
            "https://example.com/a\u0007b"
        };
        for (String uri : rejected) {
            Assert.assertTrue(uri, client.onHyperlinkLongPress(uri));
            Assert.assertTrue(uri, client.onHyperlinkClick(uri));
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            Assert.assertNull(uri, ShadowAlertDialog.getLatestAlertDialog());
            Assert.assertNull(uri, clipboard.getPrimaryClip());
            Assert.assertEquals(uri, "No app can open this link.",
                ShadowToast.getTextOfLatestToast());
        }
    }

    @Test
    public void hyperlinkPromptDialogDismissedOnDestroyAndViewDetach() {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);

        Assert.assertTrue(client.onHyperlinkLongPress("https://example.com/destroy"));
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        Assert.assertTrue(dialog.isShowing());
        client.onDestroy();
        Assert.assertFalse(dialog.isShowing());

        Assert.assertTrue(client.onHyperlinkClick("https://example.com/detach"));
        AlertDialog second = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(second);
        client.onTerminalViewDetached();
        Assert.assertFalse(second.isShowing());
    }

    @Test
    public void hyperlinkPromptCancelDoesNothing() {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        Assert.assertTrue(client.onHyperlinkLongPress("https://example.com/prompt-cancel"));
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(dialog);
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertFalse(dialog.isShowing());
        Assert.assertNull(shadowActivity.peekNextStartedActivity());
    }

    @Test
    public void plainUrlTapShowsConfirmationDialogAndOpensOnlyAfterConfirm() throws Exception {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        tapTranscriptWord(activity, client, "see HTTPS://EXAMPLE.COM/plain?x=1 now");
        AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(prompt);
        Assert.assertEquals("https://example.com/plain?x=1",
            Shadows.shadowOf(prompt).getMessage().toString());
        Assert.assertNull("Plain URL tap must not launch directly", shadowActivity.peekNextStartedActivity());

        prompt.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Intent started = shadowActivity.getNextStartedActivity();
        Assert.assertNotNull(started);
        Assert.assertEquals(Intent.ACTION_VIEW, started.getAction());
        Assert.assertEquals("https://example.com/plain?x=1", started.getData().toString());
        Assert.assertSame("Open must not show a second confirmation dialog",
            prompt, ShadowAlertDialog.getLatestAlertDialog());
    }

    @Test
    public void plainUrlTapCancelDoesNotLaunch() throws Exception {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        tapTranscriptWord(activity, client, "https://example.com/plain-cancel");
        AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();
        Assert.assertNotNull(prompt);
        prompt.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertNull("Prompt cancel must not launch", shadowActivity.peekNextStartedActivity());
        Assert.assertSame(prompt, ShadowAlertDialog.getLatestAlertDialog());
    }

    @Test
    public void plainUrlTapRejectedByPolicyShowsFailureToastWithoutDialogOrLaunch() throws Exception {
        TermuxActivity activity = buildActivity();
        TermuxTerminalViewClient client = new TermuxTerminalViewClient(activity, null);
        ShadowActivity shadowActivity = Shadows.shadowOf(activity);

        tapTranscriptWord(activity, client, "ftp://example.com/archive");
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Assert.assertEquals("No app can open this link.", ShadowToast.getTextOfLatestToast());
        Assert.assertNull(ShadowAlertDialog.getLatestAlertDialog());
        Assert.assertNull(shadowActivity.peekNextStartedActivity());
    }

    private static void tapTranscriptWord(TermuxActivity activity, TermuxTerminalViewClient client,
                                          String wordAtTap) throws Exception {
        TerminalView view = new TerminalView(activity, null);
        setField(activity, "mTerminalView", view);
        TermuxAppSharedProperties properties = TerminalTestProperties.install(activity);
        TerminalTestProperties.setProperty(properties,
            TermuxPropertyConstants.KEY_TERMINAL_ONCLICK_URL_OPEN, "true");
        setField(activity, "mProperties", properties);

        TerminalViewport viewport = (TerminalViewport) Proxy.newProxyInstance(
            TerminalViewport.class.getClassLoader(),
            new Class<?>[]{TerminalViewport.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "getColumns": return 80;
                    case "getRows": return 24;
                    case "getActiveTranscriptRows": return 0;
                    case "getActiveRows": return 24;
                    case "getWordAtLocation": return wordAtTap;
                    case "isMouseTrackingActive": return false;
                    default:
                        Class<?> returnType = method.getReturnType();
                        if (returnType == boolean.class) return false;
                        if (returnType == int.class) return 0;
                        return null;
                }
            });

        TerminalSession session = new TerminalSession("/bin/sh", "/", null, null, 100, null);
        Class<?> backendInterface = Class.forName("com.termux.terminal.SessionBackend");
        Object backend = Proxy.newProxyInstance(
            backendInterface.getClassLoader(),
            new Class<?>[]{backendInterface},
            (proxy, method, args) -> "getViewport".equals(method.getName()) ? viewport : null);
        setField(session, "mBackend", backend);
        setField(view, "mTermSession", session);
        Assert.assertSame(viewport, session.getViewport());
        Assert.assertTrue(activity.getProperties().shouldOpenTerminalTranscriptURLOnClick());

        view.setTextSize(12);
        Object renderer = getField(view, "mRenderer");
        Assert.assertNotNull(renderer);
        setField(renderer, "mFontWidth", 10f);
        setField(renderer, "mFontLineSpacing", 20);
        setField(renderer, "mFontLineSpacingAndAscent", 0);

        MotionEvent event = MotionEvent.obtain(0, 0, MotionEvent.ACTION_UP, 5, 5, 0);
        try {
            client.onSingleTapUp(event);
        } finally {
            event.recycle();
        }
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @After
    public void restoreProperties() throws Exception {
        TerminalTestProperties.restore();
    }

    private static File createAllowedFile(String name) throws Exception {
        File storage = Environment.getExternalStorageDirectory();
        Assert.assertTrue(storage.isDirectory() || storage.mkdirs());
        File file = new File(storage, name);
        Assert.assertTrue(file.exists() || file.createNewFile());
        return file;
    }

    private static File createAllowedDirectory(String name) throws Exception {
        File storage = Environment.getExternalStorageDirectory();
        Assert.assertTrue(storage.isDirectory() || storage.mkdirs());
        File directory = new File(storage, name);
        Assert.assertTrue(directory.exists() || directory.mkdir());
        return directory;
    }

}
