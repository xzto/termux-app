package com.termux.terminal;

import org.junit.Assert;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class ConfigFilePolicyTest {

    private static File write(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        Files.write(file.toPath(), content.getBytes(StandardCharsets.US_ASCII));
        return file;
    }

    @Test
    public void isInsideRejectsSiblingPrefixPaths() {
        File root = new File("/home/user/files");
        Assert.assertTrue(ConfigFilePolicy.isInside(new File("/home/user/files/termux.properties"), root));
        Assert.assertFalse(ConfigFilePolicy.isInside(new File("/home/user/files2/termux.properties"), root));
        Assert.assertFalse(ConfigFilePolicy.isInside(new File("/home/user/files"), root));
    }

    @Test
    public void missingOrNonDirectoryAllowedRootKeepsLegacyDirectFileBehavior() throws Exception {
        File dir = Files.createTempDirectory("config-policy-test").toFile();
        try {
            File font = write(new File(dir, "font.ttf"), "font");
            Assert.assertEquals(font.getCanonicalFile(),
                ConfigFilePolicy.resolveAllowedFile(font, null));
            // Documented fail-open: a root that cannot be canonicalized skips containment.
            Assert.assertEquals(font.getCanonicalFile(),
                ConfigFilePolicy.resolveAllowedFile(font, new File(dir, "missing-root")));
            Assert.assertEquals(font.getCanonicalFile(),
                ConfigFilePolicy.resolveAllowedFile(font, write(new File(dir, "not-a-dir"), "x")));
        } finally {
            deleteRecursively(dir);
        }
    }

    @Test
    public void resolvesSymlinkChainsInsideAllowedRootAndRejectsDanglingOrEscaping() throws Exception {
        File dir = Files.createTempDirectory("config-policy-test").toFile();
        try {
            File root = new File(dir, "files");
            File home = new File(root, "home");
            File dotfiles = new File(home, "dotfiles");
            Assert.assertTrue(dotfiles.mkdirs());
            File outside = write(new File(dir, "outside.ttf"), "outside");
            File font = write(new File(dotfiles, "font.ttf"), "font");

            File chain = new File(home, ".termux/font.ttf");
            chain.getParentFile().mkdirs();
            Files.createSymbolicLink(chain.toPath(), new File(dotfiles, "font-link.ttf").toPath());
            Files.createSymbolicLink(new File(dotfiles, "font-link.ttf").toPath(), font.toPath());
            Assert.assertEquals(font.getCanonicalFile(),
                ConfigFilePolicy.resolveAllowedFile(chain, root));
            File outsideRoot = new File(dir, "outside-root");
            Assert.assertTrue(outsideRoot.mkdir());
            Assert.assertNull(ConfigFilePolicy.resolveAllowedFile(chain, outsideRoot));

            File escaping = new File(home, ".termux/escaping.ttf");
            Files.createSymbolicLink(escaping.toPath(), outside.toPath());
            Assert.assertNull(ConfigFilePolicy.resolveAllowedFile(escaping, root));

            File dangling = new File(home, ".termux/dangling.ttf");
            Files.createSymbolicLink(dangling.toPath(), new File(dotfiles, "missing.ttf").toPath());
            Assert.assertNull(ConfigFilePolicy.resolveAllowedFile(dangling, root));
            Assert.assertNull(ConfigFilePolicy.resolveAllowedFile(
                new File(dotfiles, "missing.ttf"), root));
        } finally {
            deleteRecursively(dir);
        }
    }

    private static void deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        file.delete();
    }

}
