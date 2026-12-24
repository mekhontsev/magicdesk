package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class TermuxCommandWrappersTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private int setup(String libraries) throws Exception {
        String setup = CommandShellEnvironment.termuxSetup("12345:fixture", "/example/base.apk", libraries);
        Path bash = Path.of(System.getenv().getOrDefault("PREFIX", "/usr"), "bin/bash");
        ProcessBuilder builder = new ProcessBuilder(bash.toString(), "--noprofile", "--norc", "-c",
                setup + "test -z \"${MAGICDESK_CONSOLE+x}\" && "
                        + "test -z \"${MAGICDESK_EXEC_ROOT+x}\" && "
                        + "test \"$(command -v magicdesk-connect)\" = \"$HOME/.local/libexec/magicdesk/magicdesk-connect\"");
        builder.environment().put("MAGICDESK_CONSOLE", "1");
        builder.environment().put(CommandShellEnvironment.EXEC_ROOT, "/private");
        builder.environment().put("HOME", temporary.getRoot().toString());
        return FixtureCommand.run(builder.redirectErrorStream(true), 10_000).exitCode;
    }

    private Path bin() { return temporary.getRoot().toPath().resolve(".local/libexec/magicdesk"); }

    @Test public void unchangedPairIsReusedAndAnApkMoveReplacesBoth() throws Exception {
        assertEquals(0, setup("/apk/old"));
        var stamp = FileTime.fromMillis(1000);
        for (String name : new String[]{"magicdesk", "magicdesk-connect"})
            Files.setLastModifiedTime(bin().resolve(name), stamp);
        assertEquals(0, setup("/apk/old"));
        for (String name : new String[]{"magicdesk", "magicdesk-connect"})
            assertEquals(name, stamp, Files.getLastModifiedTime(bin().resolve(name)));
        assertEquals(0, setup("/apk/new"));
        for (String name : new String[]{"magicdesk", "magicdesk-connect"}) {
            Path path = bin().resolve(name);
            assertTrue(Files.readString(path).startsWith("#!/apk/new/"));
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(path)));
        }
    }

    @Test public void existingContentWithoutExecutePermissionIsRepaired() throws Exception {
        assertEquals(0, setup("/apk/lib"));
        Path cli = bin().resolve("magicdesk");
        Files.setPosixFilePermissions(cli, PosixFilePermissions.fromString("rw-------"));
        assertEquals(0, setup("/apk/lib"));
        assertTrue(Files.isExecutable(cli));
    }

    @Test public void directoryAtDestinationIsNotUsedAsAnInstallDirectory() throws Exception {
        var blocked = bin().resolve("magicdesk-connect");
        Files.createDirectories(blocked);
        assertNotEquals(0, setup("/apk/lib"));
        try (var files = Files.list(blocked)) { assertEquals(0, files.count()); }
        try (var files = Files.list(bin())) { assertFalse(files.anyMatch(p -> p.getFileName().toString().startsWith("."))); }
    }

    @Test public void repairsExtraNewlineAndEmbeddedNulEvenWhenPrefixMatches() throws Exception {
        assertEquals(0, setup("/apk/lib"));
        Path cli = bin().resolve("magicdesk");
        byte[] expected = Files.readAllBytes(cli);
        for (byte b : new byte[]{0, '\n'}) {
            Files.write(cli, new byte[]{b}, java.nio.file.StandardOpenOption.APPEND);
            assertEquals(0, setup("/apk/lib"));
            assertArrayEquals(expected, Files.readAllBytes(cli));
        }
    }
}
