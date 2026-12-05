package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class ShellScriptFileTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private Path path(String name) { return temporary.getRoot().toPath().resolve(name); }

    @Test public void reuseRequiresBothExactContentsAndFinalMode() throws Exception {
        Path target = path("command");
        for (boolean executable : new boolean[]{true, false}) {
            ShellScriptFile.install(target, "first\n", executable);
            assertEquals(executable ? "rwx------" : "rw-------",
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(target)));
            var unchanged = FileTime.fromMillis(12000);
            Files.setLastModifiedTime(target, unchanged);
            ShellScriptFile.install(target, "first\n", executable);
            assertEquals(unchanged, Files.getLastModifiedTime(target));
            ShellScriptFile.install(target, "fresh\n", executable);
            assertEquals("fresh\n", Files.readString(target));
        }
    }

    @Test public void linkIsReplacedWithoutChangingItsReferentAndFailedPublishLeavesNoTemp() throws Exception {
        Path other = path("other"), target = path("command");
        ShellScriptFile.install(other, "owned\n", false);
        Files.createSymbolicLink(target, other);
        ShellScriptFile.install(target, "owned\n", false);
        assertFalse(Files.isSymbolicLink(target));
        ShellScriptFile.install(target, "replacement", true);
        assertEquals("owned\n", Files.readString(other));
        Path dir = Files.createDirectory(path("dir"));
        assertThrows(IOException.class, () -> ShellScriptFile.install(dir, "rejected", false));
        try (var files = Files.list(temporary.getRoot().toPath())) { assertEquals(3, files.count()); }
    }
}
