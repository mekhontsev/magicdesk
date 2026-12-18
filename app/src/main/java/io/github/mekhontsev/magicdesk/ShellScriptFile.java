package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Set;

/** Publish a complete executor-owned script with its final access mode. */
final class ShellScriptFile {
    private static final Set<PosixFilePermission> PRIVATE = PosixFilePermissions.fromString("rw-------");
    private static final Set<PosixFilePermission> EXECUTABLE = PosixFilePermissions.fromString("rwx------");

    private ShellScriptFile() { }

    static void install(Path target, String contents, boolean executable) throws IOException {
        install(target, contents, executable ? EXECUTABLE : PRIVATE);
    }

    static void installReadable(Path target, String contents) throws IOException {
        install(target, contents, PosixFilePermissions.fromString("r--r--r--"));
    }

    private static void install(Path target, String contents, Set<PosixFilePermission> mode) throws IOException {
        byte[] bytes = contents.getBytes(StandardCharsets.UTF_8);
        if (matches(target, bytes, mode)) return;
        Path temporary = Files.createTempFile(target.getParent(), ".magicdesk-script-", ".tmp");
        try {
            Files.write(temporary, bytes);
            Files.setPosixFilePermissions(temporary, mode);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static boolean matches(Path target, byte[] bytes, Set<PosixFilePermission> mode) throws IOException {
        try {
            var attr = Files.readAttributes(target, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attr.isRegularFile() || attr.size() != bytes.length || !mode.equals(attr.permissions()))
                return false;
            try (var input = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
                return Arrays.equals(ByteStreams.readUpTo(input, bytes.length), bytes) && input.read() == -1;
            }
        } catch (NoSuchFileException missing) {
            return false;
        }
    }
}
