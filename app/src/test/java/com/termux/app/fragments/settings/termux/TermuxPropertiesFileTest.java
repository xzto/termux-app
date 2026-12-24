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
    public void preservesCrLfLineEndings() throws Exception {
        File file = tempPropertiesFile();
        write(file, "a=1\r\nb=2\r\n");

        Assert.assertTrue(new TermuxPropertiesFile(file).setProperty("b", "3"));

        Assert.assertEquals("a=1\r\nb=3\r\n", read(file));
    }

}
