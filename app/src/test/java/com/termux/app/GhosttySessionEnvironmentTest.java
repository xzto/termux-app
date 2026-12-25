package com.termux.app;

import com.termux.shared.shell.command.environment.UnixShellEnvironment;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;

public class GhosttySessionEnvironmentTest {

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void ghosttyEnvironmentUsesTermuxSpecificNames() {
        HashMap<String, String> environment = GhosttySessionEnvironment.getEnvironment(true, "0.118.0");

        Assert.assertEquals("xterm-termux-ghostty", environment.get(UnixShellEnvironment.ENV_TERM));
        Assert.assertEquals(environment.get(UnixShellEnvironment.ENV_TERM), GhosttySessionEnvironment.getTerm(true));
        Assert.assertTrue(GhosttySessionEnvironment.getTerm(true).getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 128);
        Assert.assertEquals("truecolor", environment.get(UnixShellEnvironment.ENV_COLORTERM));
        Assert.assertEquals("termux-ghostty", environment.get("TERM_PROGRAM"));
        Assert.assertEquals("0.118.0", environment.get("TERM_PROGRAM_VERSION"));
        Assert.assertEquals(4, environment.size());
    }

    @Test
    public void missingTerminfoFallsBackToXterm256Color() {
        HashMap<String, String> environment = GhosttySessionEnvironment.getEnvironment(false, "0.118.0");

        Assert.assertEquals("xterm-256color", environment.get(UnixShellEnvironment.ENV_TERM));
        Assert.assertEquals(environment.get(UnixShellEnvironment.ENV_TERM), GhosttySessionEnvironment.getTerm(false));
        Assert.assertEquals("truecolor", environment.get(UnixShellEnvironment.ENV_COLORTERM));
        Assert.assertEquals("termux-ghostty", environment.get("TERM_PROGRAM"));
    }

    @Test
    public void environmentMergesWithoutMutatingDefaultsOrSharingMaps() {
        HashMap<String, String> defaults = new HashMap<>();
        defaults.put(UnixShellEnvironment.ENV_TERM, "xterm-256color");
        defaults.put(UnixShellEnvironment.ENV_COLORTERM, "truecolor");

        HashMap<String, String> first = GhosttySessionEnvironment.getEnvironment(true, "0.118.0");
        first.put("EXTRA", "value");

        HashMap<String, String> merged = new HashMap<>(defaults);
        merged.putAll(GhosttySessionEnvironment.getEnvironment(true, "0.118.0"));

        Assert.assertEquals("xterm-256color", defaults.get(UnixShellEnvironment.ENV_TERM));
        Assert.assertEquals(2, defaults.size());
        Assert.assertEquals("xterm-termux-ghostty", merged.get(UnixShellEnvironment.ENV_TERM));
        Assert.assertEquals(4, merged.size());
        Assert.assertNull(GhosttySessionEnvironment.getEnvironment(true, "0.118.0").get("EXTRA"));
    }

    @Test
    public void xtversionUsesBoundedTermuxIdentity() {
        Assert.assertEquals("Termux 0.118.0", GhosttySessionEnvironment.getXtversion("0.118.0"));
        Assert.assertEquals("Termux", GhosttySessionEnvironment.getXtversion("  "));
        Assert.assertEquals("Termux 0.118.0", GhosttySessionEnvironment.getXtversion("\n0.118.0\u0007"));
        String identity = GhosttySessionEnvironment.getXtversion(
            "0123456789012345678901234567890123456789012345678901234567890123456789012345678901234567890123456789012345678901234567890123456789");
        Assert.assertTrue(identity.length() <= GhosttySessionEnvironment.XTVERSION_LIMIT);
        Assert.assertTrue(identity.startsWith("Termux 0123"));
        Assert.assertFalse(identity.contains("ghostty"));
    }

    @Test
    public void findsTerminfoInPrefixOrHome() throws IOException {
        File prefix = temporaryFolder.newFolder("prefix");
        File home = temporaryFolder.newFolder("home");

        Assert.assertFalse(GhosttySessionEnvironment.hasTerminfoEntry(prefix.getAbsolutePath(), home.getAbsolutePath()));

        File entry = new File(home, ".terminfo/x/xterm-termux-ghostty");
        Assert.assertTrue(entry.getParentFile().mkdirs());
        Assert.assertTrue(entry.createNewFile());
        Assert.assertTrue(GhosttySessionEnvironment.hasTerminfoEntry(prefix.getAbsolutePath(), home.getAbsolutePath()));

        File prefixEntry = new File(prefix, "share/terminfo/x/xterm-termux-ghostty.gz");
        Assert.assertTrue(prefixEntry.getParentFile().mkdirs());
        Assert.assertTrue(prefixEntry.createNewFile());
        Assert.assertTrue(GhosttySessionEnvironment.hasTerminfoEntry(prefix.getAbsolutePath(), temporaryFolder.newFolder("empty-home").getAbsolutePath()));
    }

}
