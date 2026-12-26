package com.termux.shared.settings.properties;

import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.settings.properties.TermuxSharedProperties;

import org.junit.After;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

@RunWith(RobolectricTestRunner.class)
public class SharedPropertiesIncludeTest {

    private final List<File> mTempDirs = new ArrayList<>();

    @After
    public void tearDown() {
        for (File dir : mTempDirs) deleteRecursively(dir);
        mTempDirs.clear();
    }

    private File newDir() throws Exception {
        File dir = Files.createTempDirectory("termux-properties-include").toFile();
        mTempDirs.add(dir);
        return dir;
    }

    private static File write(File dir, String name, String content) throws Exception {
        File file = new File(dir, name);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) Assert.assertTrue(parent.mkdirs());
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private static Properties load(File file) {
        return SharedProperties.getPropertiesFromFile(null, file, null);
    }

    private static Properties loadKeyRemap(File file) {
        return SharedProperties.getPropertiesFromFile(null, file,
            new TermuxSharedProperties.SharedPropertiesParserClient());
    }

    private static void deleteRecursively(File file) {
        if (file == null) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteRecursively(child);
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static String repeat(char c, int count) {
        char[] chars = new char[count];
        java.util.Arrays.fill(chars, c);
        return new String(chars);
    }

    @Test
    public void basicRelativeIncludeIsMergedAndDirectiveIsNotAProperty() throws Exception {
        File dir = newDir();
        File root = write(dir, "termux.properties",
            "# root\ncolor=red\ninclude = extra.properties\n");
        write(dir, "extra.properties", "bell=beep\nfont=mono\n");

        Properties properties = load(root);

        Assert.assertNotNull(properties);
        Assert.assertEquals("red", properties.getProperty("color"));
        Assert.assertEquals("beep", properties.getProperty("bell"));
        Assert.assertEquals("mono", properties.getProperty("font"));
        Assert.assertFalse(properties.containsKey("include"));
    }

    @Test
    public void includeIsProcessedInOrderAndLaterAssignmentsOverrideEarlier() throws Exception {
        File dir = newDir();
        File root = write(dir, "termux.properties",
            "a=before\ninclude=one.properties\na=after\ninclude=two.properties\n");
        write(dir, "one.properties", "a=one\nb=one\nx=one\n");
        write(dir, "two.properties", "b=two\nc=two\n");

        Properties properties = load(root);

        Assert.assertEquals("after", properties.getProperty("a"));
        Assert.assertEquals("two", properties.getProperty("b"));
        Assert.assertEquals("two", properties.getProperty("c"));
        Assert.assertEquals("one", properties.getProperty("x"));
    }

    @Test
    public void laterIncludeOverridesEarlierAssignment() throws Exception {
        File dir = newDir();
        File root = write(dir, "termux.properties", "x=root\ninclude=extra.properties\n");
        write(dir, "extra.properties", "x=include\n");

        Properties properties = load(root);

        Assert.assertEquals("include", properties.getProperty("x"));
    }

    @Test
    public void nestedIncludesResolveRelativeToIncludingFile() throws Exception {
        File dir = newDir();
        File root = write(dir, "termux.properties", "include=sub/one.properties\n");
        write(dir, "sub/one.properties", "one=1\ninclude=two.properties\n");
        write(dir, "sub/two.properties", "two=2\ninclude=../three.properties\n");
        write(dir, "three.properties", "three=3\n");

        Properties properties = load(root);

        Assert.assertEquals("1", properties.getProperty("one"));
        Assert.assertEquals("2", properties.getProperty("two"));
        Assert.assertEquals("3", properties.getProperty("three"));
    }

    @Test
    public void absoluteLocalPathIncludeIsSupported() throws Exception {
        File dir = newDir();
        File otherDir = newDir();
        File extra = write(otherDir, "extra.properties", "absolute=yes\n");
        File root = write(dir, "termux.properties",
            "include = " + extra.getAbsolutePath() + "\n");

        Properties properties = load(root);

        Assert.assertEquals("yes", properties.getProperty("absolute"));
    }

    @Test
    public void selfIncludeCycleIsIgnored() throws Exception {
        File dir = newDir();
        File root = write(dir, "termux.properties",
            "stay=yes\ninclude=termux.properties\nafter=yes\n");

        Properties properties = load(root);

        Assert.assertNotNull(properties);
        Assert.assertEquals("yes", properties.getProperty("stay"));
        Assert.assertEquals("yes", properties.getProperty("after"));
    }

    @Test
    public void mutualIncludeCycleIsIgnored() throws Exception {
        File dir = newDir();
        File root = write(dir, "a.properties", "a=1\ninclude=b.properties\na2=2\n");
        write(dir, "b.properties", "b=1\ninclude=a.properties\nb2=2\n");

        Properties properties = load(root);

        Assert.assertEquals("1", properties.getProperty("a"));
        Assert.assertEquals("2", properties.getProperty("a2"));
        Assert.assertEquals("1", properties.getProperty("b"));
        Assert.assertEquals("2", properties.getProperty("b2"));
    }

    @Test
    public void symlinkCycleIncludeIsIgnored() throws Exception {
        File dir = newDir();
        File loop = new File(dir, "loop.properties");
        try {
            Files.createSymbolicLink(loop.toPath(), loop.toPath().getFileName());
        } catch (UnsupportedOperationException | java.io.IOException e) {
            Assume.assumeNoException(e);
        }
        File root = write(dir, "termux.properties", "root=ok\ninclude=loop.properties\n");

        Properties properties = load(root);

        Assert.assertNotNull(properties);
        Assert.assertEquals("ok", properties.getProperty("root"));
    }

    @Test
    public void includeThroughSymlinkedDirectoryResolves() throws Exception {
        File dir = newDir();
        File realDir = new File(dir, "real");
        Assert.assertTrue(realDir.mkdir());
        write(realDir, "extra.properties", "viaSymlinkDir=yes\n");
        File linkDir = new File(dir, "linkdir");
        try {
            Files.createSymbolicLink(linkDir.toPath(), realDir.toPath());
        } catch (UnsupportedOperationException | java.io.IOException e) {
            Assume.assumeNoException(e);
        }
        File root = write(dir, "termux.properties", "include=linkdir/extra.properties\n");

        Properties properties = load(root);

        Assert.assertEquals("yes", properties.getProperty("viaSymlinkDir"));
    }

    @Test
    public void includeDepthIsLimited() throws Exception {
        File dir = newDir();
        File root = write(dir, "termux.properties", "include=f1.properties\n");
        for (int i = 1; i <= 9; i++) {
            String next = i < 9 ? "include=f" + (i + 1) + ".properties\n" : "";
            write(dir, "f" + i + ".properties", "level" + i + "=yes\n" + next);
        }

        Properties properties = load(root);

        for (int i = 1; i <= PropertiesFileLoader.MAX_INCLUDE_DEPTH; i++) {
            Assert.assertEquals("level" + i, "yes", properties.getProperty("level" + i));
        }
        Assert.assertNull(properties.getProperty("level9"));
    }

    @Test
    public void oversizedIncludedFileIsIgnored() throws Exception {
        File dir = newDir();
        File root = write(dir, "termux.properties", "root=ok\ninclude=big.properties\n");
        StringBuilder big = new StringBuilder("included=no\n");
        big.append('#').append(repeat('x', PropertiesFileLoader.MAX_FILE_SIZE_BYTES)).append('\n');
        write(dir, "big.properties", big.toString());

        Properties properties = load(root);

        Assert.assertEquals("ok", properties.getProperty("root"));
        Assert.assertNull(properties.getProperty("included"));
    }

    @Test
    public void oversizedRootFileFailsLikeReadError() throws Exception {
        File dir = newDir();
        StringBuilder big = new StringBuilder("root=ok\n");
        big.append('#').append(repeat('x', PropertiesFileLoader.MAX_FILE_SIZE_BYTES)).append('\n');
        File root = write(dir, "termux.properties", big.toString());

        Assert.assertNull(load(root));
    }

    @Test
    public void totalSizeLimitIsEnforcedAcrossFiles() throws Exception {
        File dir = newDir();
        int half = PropertiesFileLoader.MAX_TOTAL_SIZE_BYTES * 2 / 3;
        StringBuilder rootContent = new StringBuilder("root=ok\n#").append(repeat('r', half)).append('\n');
        rootContent.append("include=big.properties\n");
        File root = write(dir, "termux.properties", rootContent.toString());
        StringBuilder includeContent = new StringBuilder("included=no\n#").append(repeat('i', half)).append('\n');
        write(dir, "big.properties", includeContent.toString());

        Properties properties = load(root);

        Assert.assertEquals("ok", properties.getProperty("root"));
        Assert.assertNull(properties.getProperty("included"));
    }

    @Test
    public void missingDirectoryUnreadableAndSymlinkIncludesAreIgnored() throws Exception {
        File dir = newDir();
        File target = write(dir, "target.properties", "target=no\n");
        File dirTarget = new File(dir, "as-directory.properties");
        Assert.assertTrue(dirTarget.mkdir());
        File unreadable = write(dir, "unreadable.properties", "unreadable=no\n");
        Assert.assertTrue(unreadable.setReadable(false, false));
        File symlink = new File(dir, "link.properties");
        try {
            Files.createSymbolicLink(symlink.toPath(), target.toPath());
        } catch (UnsupportedOperationException | java.io.IOException e) {
            Assume.assumeNoException(e);
        }

        File root = write(dir, "termux.properties",
            "root=ok\n"
                + "include=missing.properties\n"
                + "include=as-directory.properties\n"
                + "include=unreadable.properties\n"
                + "include=link.properties\n");

        Properties properties = load(root);

        Assert.assertEquals("ok", properties.getProperty("root"));
        Assume.assumeFalse("File stays readable when running with elevated privileges", unreadable.canRead());
        Assert.assertNull(properties.getProperty("unreadable"));
        Assert.assertNull(properties.getProperty("target"));
    }

    @Test
    public void symlinkedPropertiesAndIncludesInsideAllowedRootOnly() throws Exception {
        File rootDir = newDir();
        File outsideDir = newDir();
        File allowedRoot = new File(rootDir, "files");
        File termuxDir = new File(allowedRoot, "home/.termux");
        File dotfiles = new File(allowedRoot, "home/dotfiles/termux");
        Assert.assertTrue(termuxDir.mkdirs());
        Assert.assertTrue(dotfiles.mkdirs());
        File includedTarget = write(dotfiles, "extra.properties", "included=yes\n");
        File includedLink = new File(termuxDir, "extra.properties");
        File outsideInclude = write(outsideDir, "outside.properties", "outside=no\n");
        File escapingInclude = new File(termuxDir, "escaping.properties");
        try {
            Files.createSymbolicLink(includedLink.toPath(), includedTarget.toPath());
            Files.createSymbolicLink(escapingInclude.toPath(), outsideInclude.toPath());
        } catch (UnsupportedOperationException | java.io.IOException e) {
            Assume.assumeNoException(e);
        }
        File rootTarget = write(dotfiles, "termux.properties",
            "base=yes\ninclude = extra.properties\ninclude = escaping.properties\n");
        File rootLink = new File(termuxDir, "termux.properties");
        File outsideRoot = write(outsideDir, "termux.properties", "outsideRoot=no\n");
        File escapingRootLink = new File(termuxDir, "escaping-root.properties");
        try {
            Files.createSymbolicLink(rootLink.toPath(), rootTarget.toPath());
            Files.createSymbolicLink(escapingRootLink.toPath(), outsideRoot.toPath());
        } catch (UnsupportedOperationException | java.io.IOException e) {
            Assume.assumeNoException(e);
        }

        Properties properties = SharedProperties.getPropertiesFromFile(null, rootLink, null, allowedRoot);
        Assert.assertNotNull(properties);
        Assert.assertEquals("yes", properties.getProperty("base"));
        Assert.assertEquals("yes", properties.getProperty("included"));
        Assert.assertNull(properties.getProperty("outside"));

        Assert.assertNull(SharedProperties.getPropertiesFromFile(null, escapingRootLink, null, allowedRoot));
        Assert.assertNull(SharedProperties.getPropertiesFromFile(null, rootLink, null, outsideDir));
    }

    @Test
    public void symlinkedRootResolvesRelativeIncludesFromCanonicalTarget() throws Exception {
        File rootDir = newDir();
        File allowedRoot = new File(rootDir, "files");
        File home = new File(allowedRoot, "home");
        File termuxDir = new File(home, ".termux");
        File dotfiles = new File(home, "dotfiles/termux");
        Assert.assertTrue(termuxDir.mkdirs());
        Assert.assertTrue(dotfiles.mkdirs());
        write(dotfiles, "extra.properties", "source=canonical\n");
        write(termuxDir, "extra.properties", "source=symlink-dir\n");
        File rootTarget = write(dotfiles, "termux.properties",
            "base=yes\ninclude=extra.properties\n");
        File rootLink = new File(termuxDir, "termux.properties");
        try {
            Files.createSymbolicLink(rootLink.toPath(), rootTarget.toPath());
        } catch (UnsupportedOperationException | java.io.IOException e) {
            Assume.assumeNoException(e);
        }

        Properties properties = SharedProperties.getPropertiesFromFile(null, rootLink, null,
            allowedRoot);
        Assert.assertNotNull(properties);
        Assert.assertEquals("yes", properties.getProperty("base"));
        Assert.assertEquals("canonical", properties.getProperty("source"));
    }

    @Test
    public void uriAndShellExpansionIncludesAreIgnored() throws Exception {
        File dir = newDir();
        File fileTarget = write(dir, "file-target.properties", "fileUri=no\n");
        write(dir, "valid.properties", "valid=yes\n");
        File root = write(dir, "termux.properties",
            "root=ok\n"
                + "include=https://example.com/extra.properties\n"
                + "include=file://" + fileTarget.getAbsolutePath() + "\n"
                + "include=content://example/extra.properties\n"
                + "include=~/extra.properties\n"
                + "include=$HOME/extra.properties\n"
                + "include=`echo extra.properties`\n"
                + "include=valid.properties\n");

        Properties properties = load(root);

        Assert.assertEquals("ok", properties.getProperty("root"));
        Assert.assertEquals("yes", properties.getProperty("valid"));
        Assert.assertNull(properties.getProperty("fileUri"));
    }

    @Test
    public void commentsWhitespaceCrlfAndUtf8MatchPropertiesParser() throws Exception {
        File dir = newDir();
        write(dir, "commented.properties", "bad=comment\n");
        write(dir, "bang-comment.properties", "bangComment=no\n");
        write(dir, "bang.properties", "bang=colon\n");
        write(dir, "my file.properties", "note=café\n");
        File root = write(dir, "termux.properties",
            "# include = commented.properties\r\n"
                + "! include = bang-comment.properties\r\n"
                + "include = \r\n"
                + "include = " + '\\' + "uZZZZ\r\n"
                + "  include = my\\ file.properties  \r\n"
                + "name=值\r\n"
                + "includes=plain-property\r\n"
                + "include: bang.properties\r\n");

        Properties properties = load(root);

        Assert.assertNotNull(properties);
        Assert.assertEquals("café", properties.getProperty("note"));
        Assert.assertEquals("值", properties.getProperty("name"));
        Assert.assertEquals("plain-property", properties.getProperty("includes"));
        Assert.assertNull(properties.getProperty("bad"));
        Assert.assertNull(properties.getProperty("bangComment"));
        Assert.assertEquals("colon", properties.getProperty("bang"));
    }

    @Test
    public void continuationLineIsNotTreatedAsIncludeDirective() throws Exception {
        File dir = newDir();
        write(dir, "extra.properties", "extra=no\n");
        File root = write(dir, "termux.properties",
            "continued=foo\\\ninclude = extra.properties\n");

        Properties properties = load(root);

        Assert.assertNotNull(properties);
        Assert.assertFalse(properties.containsKey("include"));
        Assert.assertEquals("fooinclude = extra.properties", properties.getProperty("continued"));
        Assert.assertNull(properties.getProperty("extra"));
    }

    @Test
    public void malformedNonDirectiveLineFailsLikeExistingParser() throws Exception {
        File dir = newDir();
        File root = write(dir, "termux.properties", "bad=" + '\\' + "uZZZZ\nok=yes\n");

        Assert.assertNull(load(root));
    }

    @Test
    public void repeatedKeyRemapLinesArePreservedWithPropertiesSyntax() throws Exception {
        File dir = newDir();
        File root = write(dir, "termux.properties",
            "foo=one\n"
                + "foo=two\n"
                + "  key-remap   = ctrl+backspace=alt+backspace\n"
                + "key-remap : ctrl+shift+c=copy\n"
                + "key-remap = ctrl+shift+v=\\\n"
                + "paste\n");

        Properties properties = loadKeyRemap(root);

        Assert.assertEquals("two", properties.getProperty("foo"));
        Assert.assertEquals(
            "ctrl+backspace=alt+backspace\nctrl+shift+c=copy\nctrl+shift+v=paste",
            properties.getProperty(TermuxPropertyConstants.KEY_KEY_REMAP));

        Properties defaultProperties = load(root);
        Assert.assertEquals("ctrl+shift+v=paste", defaultProperties.getProperty("key-remap"));
    }

    @Test
    public void includedKeyRemapArrayOverridesEarlierValuesAsWholeKey() throws Exception {
        File dir = newDir();
        write(dir, "extra.properties",
            "key-remap=ctrl+shift+c=copy\nkey-remap=ctrl+shift+v=paste\n");
        File root = write(dir, "termux.properties",
            "key-remap=ctrl+backspace=alt+backspace\n"
                + "key-remap=ctrl+a=alt+b\n"
                + "include = extra.properties\n");

        Properties properties = loadKeyRemap(root);

        Assert.assertEquals("ctrl+shift+c=copy\nctrl+shift+v=paste",
            properties.getProperty(TermuxPropertyConstants.KEY_KEY_REMAP));
    }

    @Test
    public void laterKeyRemapLineOverridesIncludedArray() throws Exception {
        File dir = newDir();
        write(dir, "extra.properties",
            "key-remap=ctrl+shift+c=copy\nkey-remap=ctrl+shift+v=paste\n");
        File disabledRoot = write(dir, "disabled.properties",
            "include = extra.properties\nkey-remap=disabled\n");
        File repeatedRoot = write(dir, "repeated.properties",
            "include = extra.properties\n"
                + "key-remap=ctrl+x=alt+y\n"
                + "key-remap=ctrl+z=alt+w\n");

        Assert.assertEquals("disabled",
            loadKeyRemap(disabledRoot).getProperty(TermuxPropertyConstants.KEY_KEY_REMAP));
        Assert.assertEquals("ctrl+x=alt+y\nctrl+z=alt+w",
            loadKeyRemap(repeatedRoot).getProperty(TermuxPropertyConstants.KEY_KEY_REMAP));
    }

}
