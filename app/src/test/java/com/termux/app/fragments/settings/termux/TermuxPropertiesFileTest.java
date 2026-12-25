package com.termux.app.fragments.settings.termux;

import com.termux.shared.termux.settings.properties.TermuxPropertiesFile;

import org.junit.Assert;
import org.junit.Test;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.Properties;

public class TermuxPropertiesFileTest {

    private static File tempPropertiesFile() throws Exception {
        File dir = Files.createTempDirectory("termux-properties-test").toFile();
        dir.deleteOnExit();
        File file = new File(dir, "termux.properties");
        file.deleteOnExit();
        return file;
    }

    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static void write(File file, String content) throws Exception {
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void updatesExistingKeyAndPreservesCommentsAndOtherKeys() throws Exception {
        File file = tempPropertiesFile();
        write(file, "# comment\nfoo=old\nbar = keep\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).setProperty("foo", "new"));

        Assert.assertEquals("# comment\nfoo=new\nbar = keep\n", read(file));
    }

    @Test
    public void appendsMissingKeyAndCreatesParentDirectory() throws Exception {
        File dir = Files.createTempDirectory("termux-properties-test").toFile();
        dir.deleteOnExit();
        File file = new File(dir, "nested/.termux/termux.properties");
        file.deleteOnExit();

        Assert.assertTrue(new TermuxPropertiesFile(file).setProperty("extra-keys", "[['ESC']]"));

        Assert.assertEquals("extra-keys=[['ESC']]\n", read(file));
    }

    @Test
    public void appendsNewKeyAfterFileWithoutTrailingNewline() throws Exception {
        File file = tempPropertiesFile();
        write(file, "foo=bar");

        Assert.assertTrue(new TermuxPropertiesFile(file).setProperty("baz", "1"));

        Assert.assertEquals("foo=bar\nbaz=1\n", read(file));
    }

    @Test
    public void removesKeysAndContinuationLines() throws Exception {
        File file = tempPropertiesFile();
        write(file, "# comment\nfoo=bar\\\ncontinued\nextra=1\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).removeProperty("foo"));

        Assert.assertEquals("# comment\nextra=1\n", read(file));
    }

    @Test
    public void updatesKeyWithContinuationLine() throws Exception {
        File file = tempPropertiesFile();
        write(file, "foo=old\\\ncontinued\nextra=1\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).setProperty("foo", "new"));

        Assert.assertEquals("foo=new\nextra=1\n", read(file));
    }

    @Test
    public void removesMultipleKeysAndKeepsMissingFileAbsent() throws Exception {
        File file = tempPropertiesFile();
        Assert.assertTrue(new TermuxPropertiesFile(file).removeProperties(Arrays.asList("a", "b")));
        Assert.assertFalse(file.exists());

        write(file, "a=1\nb=2\nc=3\n");
        Assert.assertTrue(new TermuxPropertiesFile(file).removeProperties(Arrays.asList("a", "b")));
        Assert.assertEquals("c=3\n", read(file));
    }

    @Test
    public void escapesValuesForPropertiesLoad() throws Exception {
        File file = tempPropertiesFile();
        String value = "  space: = # ! leader\t tab\nnew line\\back";
        TermuxPropertiesFile writer = new TermuxPropertiesFile(file);

        Assert.assertTrue(writer.setProperty("complex", value));

        Properties properties = new Properties();
        try (InputStreamReader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        Assert.assertEquals(value, properties.getProperty("complex"));
    }

    @Test
    public void setPropertyPreservesIncludeDirectiveAndIncludedValuesAreNotCopied() throws Exception {
        File file = tempPropertiesFile();
        write(file, "# comment\ninclude = extra.properties\nfoo=old\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).setProperty("foo", "new"));

        Assert.assertEquals("# comment\ninclude = extra.properties\nfoo=new\n", read(file));
    }

    @Test
    public void setPropertyAppendsAfterTrailingIncludeDirective() throws Exception {
        File file = tempPropertiesFile();
        write(file, "include = extra.properties\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).setProperty("foo", "bar"));

        Assert.assertEquals("include = extra.properties\nfoo=bar\n", read(file));
    }

    @Test
    public void setPropertyMovesValueBeforeIncludeAfterTheIncludeDirective() throws Exception {
        File file = tempPropertiesFile();
        write(file, "foo=old\ninclude = extra.properties\nbar=keep\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).setProperty("foo", "new"));

        Assert.assertEquals("include = extra.properties\nbar=keep\nfoo=new\n", read(file));
    }

    @Test
    public void setPropertyAfterIncludeStaysInPlace() throws Exception {
        File file = tempPropertiesFile();
        write(file, "include = extra.properties\nfoo=old\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).setProperty("foo", "new"));

        Assert.assertEquals("include = extra.properties\nfoo=new\n", read(file));
    }

    @Test
    public void setPropertySkipsContinuationLinesWhenCheckingIncludeOrder() throws Exception {
        File file = tempPropertiesFile();
        write(file, "foo=old\ninclude = extra.properties\nbar=value\\\nfoo=text\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).setProperty("foo", "new"));

        Assert.assertEquals("include = extra.properties\nbar=value\\\nfoo=text\nfoo=new\n", read(file));
    }

    @Test
    public void setPropertySkipsContinuationLinesAfterInclude() throws Exception {
        File file = tempPropertiesFile();
        write(file, "include = extra.properties\nbar=value\\\nfoo=text\nfoo=old\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).setProperty("foo", "new"));

        Assert.assertEquals("include = extra.properties\nbar=value\\\nfoo=text\nfoo=new\n", read(file));
    }

    @Test
    public void removePropertySkipsContinuationLinesAfterInclude() throws Exception {
        File file = tempPropertiesFile();
        write(file, "include = extra.properties\nbar=value\\\nfoo=text\nfoo=old\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).removeProperty("foo"));

        Assert.assertEquals("include = extra.properties\nbar=value\\\nfoo=text\n", read(file));
    }

    @Test
    public void preservesCrLfLineEndings() throws Exception {
        File file = tempPropertiesFile();
        write(file, "a=1\r\nb=2\r\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).setProperty("b", "3"));

        Assert.assertEquals("a=1\r\nb=3\r\n", read(file));
    }

    @Test
    public void movingValueAfterIncludePreservesCrLf() throws Exception {
        File file = tempPropertiesFile();
        write(file, "foo=old\r\ninclude = extra.properties\r\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).setProperty("foo", "new"));

        Assert.assertEquals("include = extra.properties\r\nfoo=new\r\n", read(file));
    }

    @Test
    public void setPropertyCollapsesDuplicateLinesToSingleValueAtLastOccurrence() throws Exception {
        File file = tempPropertiesFile();
        write(file, "foo=old1\nbar=keep\nfoo=old2\nbaz=keep\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).setProperty("foo", "new"));

        Assert.assertEquals("bar=keep\nfoo=new\nbaz=keep\n", read(file));
    }

    @Test
    public void setPropertyCollapsesDuplicateLinesAfterInclude() throws Exception {
        File file = tempPropertiesFile();
        write(file, "foo=old1\ninclude = extra.properties\nfoo=old2\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).setProperty("foo", "new"));

        Assert.assertEquals("include = extra.properties\nfoo=new\n", read(file));
    }

    @Test
    public void setPropertyArrayMovesAfterIncludeAndRemovesStaleLines() throws Exception {
        File file = tempPropertiesFile();
        write(file,
            "key-remap=old1\nkey-remap: old2\ninclude = extra.properties\nfoo=keep\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).setPropertyArray("key-remap",
            Arrays.asList("ctrl+backspace=alt+backspace", "ctrl+shift+c=copy")));

        Assert.assertEquals(
            "include = extra.properties\nfoo=keep\n"
                + "key-remap=ctrl+backspace=alt+backspace\n"
                + "key-remap=ctrl+shift+c=copy\n",
            read(file));
    }

    @Test
    public void setPropertyArrayReplacesAllOccurrencesAfterIncludeInPlace() throws Exception {
        File file = tempPropertiesFile();
        write(file,
            "include = extra.properties\nkey-remap=old1\nbar=keep\nkey-remap=old2\nbaz=keep\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).setPropertyArray("key-remap",
            Arrays.asList("ctrl+backspace=alt+backspace", "ctrl+shift+v=paste")));

        Assert.assertEquals(
            "include = extra.properties\nbar=keep\n"
                + "key-remap=ctrl+backspace=alt+backspace\n"
                + "key-remap=ctrl+shift+v=paste\n"
                + "baz=keep\n",
            read(file));
    }

    @Test
    public void setPropertyArrayWritesSingleLineAndRemovesAllForEmptyList() throws Exception {
        File file = tempPropertiesFile();
        write(file, "key-remap=old1\nfoo=keep\nkey-remap=old2\n");
        TermuxPropertiesFile writer = new TermuxPropertiesFile(file);

        Assert.assertTrue(writer.setPropertyArray("key-remap",
            Collections.singletonList("disabled")));
        Assert.assertEquals("foo=keep\nkey-remap=disabled\n", read(file));

        Assert.assertTrue(writer.setPropertyArray("key-remap", Collections.<String>emptyList()));
        Assert.assertEquals("foo=keep\n", read(file));
    }

}
