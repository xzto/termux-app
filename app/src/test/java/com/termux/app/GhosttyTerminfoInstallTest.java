package com.termux.app;

import android.content.Context;

import com.termux.shared.shell.command.environment.UnixShellEnvironment;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;

@RunWith(RobolectricTestRunner.class)
public class GhosttyTerminfoInstallTest {

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = stream.read(buffer)) != -1) out.write(buffer, 0, read);
            return out.toByteArray();
        }
    }

    private static byte[] readAsset(Context context) throws IOException {
        return readAll(context.getAssets().open("terminfo/x/xterm-termux-ghostty"));
    }

    @Test
    public void installsBundledEntryAndSelectsGhosttyTerm() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File prefix = temporaryFolder.newFolder("prefix");
        File home = temporaryFolder.newFolder("home");

        Assert.assertFalse(GhosttySessionEnvironment.hasTerminfoEntry(prefix.getAbsolutePath(), home.getAbsolutePath()));
        Assert.assertTrue(GhosttySessionEnvironment.ensureTerminfoInstalled(context,
            prefix.getAbsolutePath(), home.getAbsolutePath()));

        File entry = new File(home, ".terminfo/x/xterm-termux-ghostty");
        Assert.assertTrue(entry.isFile());
        Assert.assertArrayEquals(readAsset(context), Files.readAllBytes(entry.toPath()));
        String[] installed = entry.getParentFile().list();
        Assert.assertNotNull(installed);
        Assert.assertEquals(1, installed.length);

        boolean terminfoAvailable = GhosttySessionEnvironment.hasTerminfoEntry(
            prefix.getAbsolutePath(), home.getAbsolutePath());
        Assert.assertTrue(terminfoAvailable);
        HashMap<String, String> environment =
            GhosttySessionEnvironment.getEnvironment(terminfoAvailable, "0.118.0");
        Assert.assertEquals("xterm-termux-ghostty", environment.get(UnixShellEnvironment.ENV_TERM));
    }

    @Test
    public void preservesExistingEntry() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File prefix = temporaryFolder.newFolder("prefix");
        File home = temporaryFolder.newFolder("home");
        File entry = new File(home, ".terminfo/x/xterm-termux-ghostty");
        Assert.assertTrue(entry.getParentFile().mkdirs());
        byte[] existing = "custom-terminfo".getBytes(StandardCharsets.UTF_8);
        Files.write(entry.toPath(), existing);

        Assert.assertTrue(GhosttySessionEnvironment.ensureTerminfoInstalled(context,
            prefix.getAbsolutePath(), home.getAbsolutePath()));
        Assert.assertArrayEquals(existing, Files.readAllBytes(entry.toPath()));
    }

    @Test
    public void respectsExistingGzEntry() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File prefix = temporaryFolder.newFolder("prefix");
        File home = temporaryFolder.newFolder("home");
        File gz = new File(home, ".terminfo/x/xterm-termux-ghostty.gz");
        Assert.assertTrue(gz.getParentFile().mkdirs());
        byte[] existing = "custom-gz-terminfo".getBytes(StandardCharsets.UTF_8);
        Files.write(gz.toPath(), existing);

        Assert.assertTrue(GhosttySessionEnvironment.ensureTerminfoInstalled(context,
            prefix.getAbsolutePath(), home.getAbsolutePath()));
        Assert.assertFalse(new File(home, ".terminfo/x/xterm-termux-ghostty").exists());
        Assert.assertArrayEquals(existing, Files.readAllBytes(gz.toPath()));
    }

    @Test
    public void handlesUnwritableTerminfoDirectoryGracefully() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File prefix = temporaryFolder.newFolder("prefix");
        File home = temporaryFolder.newFolder("home");
        Assert.assertTrue(new File(home, ".terminfo").createNewFile());

        Assert.assertFalse(GhosttySessionEnvironment.ensureTerminfoInstalled(context,
            prefix.getAbsolutePath(), home.getAbsolutePath()));
        Assert.assertFalse(GhosttySessionEnvironment.hasTerminfoEntry(
            prefix.getAbsolutePath(), home.getAbsolutePath()));
        Assert.assertEquals("xterm-256color", GhosttySessionEnvironment.getTerm(false));
    }

}
