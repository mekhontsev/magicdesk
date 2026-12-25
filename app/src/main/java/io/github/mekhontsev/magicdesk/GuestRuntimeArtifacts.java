package io.github.mekhontsev.magicdesk;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.List;

/** Immutable content-addressed helpers; no collection while guest processes may still exec. */
public final class GuestRuntimeArtifacts {
    // Static helpers can retain debug information in development APKs.
    static final int MAX_ARTIFACT_BYTES = 64 * 1024 * 1024;
    static final List<String> HOST = List.of("libshroot_guest_bootstrap.so", "libshroot_guest_supervisor.so",
            "libshroot_guest_image.so", "libshroot_cli.so");
    static final List<String> LINUX = List.of("libshroot_guest_run.so", "libshroot_guest_service.so");
    public static final List<String> FILES = java.util.stream.Stream.of(HOST, LINUX, List.of("libmagicdesk_command_client.so"))
            .flatMap(List::stream).toList();

    static Path packaged(Path source) throws IOException {
        if (!source.isAbsolute()) throw new IOException("Absolute APK library directory required");
        for (String name : FILES) {
            Path file = source.resolve(name);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !Files.isExecutable(file))
                throw new IOException("Packaged guest helper is unavailable: " + file);
        }
        return source;
    }

    public static Path prepare(Path source, Path root) throws IOException {
        return prepare(source, root, FILES);
    }

    static Path commands(Path source, Path root) throws IOException {
        return prepare(source, root, List.of("libmagicdesk_command_client.so")).resolve("commands");
    }

    private static Path prepare(Path source, Path root, List<String> files) throws IOException {
        if (!source.isAbsolute() || !root.isAbsolute()) throw new IOException("Absolute runtime paths required");
        var hashes = new LinkedHashMap<String, String>();
        MessageDigest digest = sha256();
        for (String name : files) {
            String hash = hash(source.resolve(name));
            hashes.put(name, hash);
            digest.update(hash.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        }
        Files.createDirectories(root, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid runtime store");
        Path target = root.resolve(Hex.encode(digest.digest()));
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            verify(target, hashes);
            return target;
        }
        Path temporary = Files.createTempDirectory(root, ".prepare-",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        try {
            Files.createDirectory(temporary.resolve("commands"));
            for (String name : files) {
                Path file = artifact(temporary, name);
                try (InputStream input = open(source.resolve(name));
                     var output = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    var bytes = new byte[32768];
                    int total = 0;
                    for (int n; (n = input.read(bytes)) >= 0;) {
                        if ((total += n) > MAX_ARTIFACT_BYTES) throw new IOException("Runtime artifact grew beyond the size limit during preparation");
                        var buffer = java.nio.ByteBuffer.wrap(bytes, 0, n);
                        while (buffer.hasRemaining()) output.write(buffer);
                    }
                    output.force(true);
                }
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r-x------"));
            }
            verify(temporary, hashes);
            try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE); }
            catch (java.nio.file.FileSystemException conflict) {
                if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw conflict;
                verify(target, hashes);
            }
            return target;
        } finally {
            for (String name : files) Files.deleteIfExists(artifact(temporary, name));
            Files.deleteIfExists(temporary.resolve("commands"));
            Files.deleteIfExists(temporary);
        }
    }

    private static void verify(Path directory, LinkedHashMap<String, String> hashes) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid runtime bundle");
        for (var entry : hashes.entrySet()) {
            Path file = artifact(directory, entry.getKey());
            if (!entry.getValue().equals(hash(file)) || !Files.isExecutable(file))
                throw new IOException("Guest runtime bundle is incomplete or modified: " + file);
        }
        if (!Files.isDirectory(directory.resolve("commands"), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Invalid guest command directory");
    }

    private static Path artifact(Path directory, String name) {
        return directory.resolve(name.equals("libmagicdesk_command_client.so") ? "commands/magicdesk" : name);
    }

    private static InputStream open(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Invalid guest runtime artifact: " + file);
        if (Files.size(file) > MAX_ARTIFACT_BYTES)
            throw new IOException("Guest runtime artifact exceeds " + MAX_ARTIFACT_BYTES + " bytes: " + file);
        return Channels.newInputStream(Files.newByteChannel(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
    }

    private static String hash(Path file) throws IOException {
        MessageDigest digest = sha256();
        try (InputStream stream = open(file)) {
            byte[] bytes = new byte[32768];
            int total = 0;
            for (int n; (n = stream.read(bytes)) >= 0;) {
                if ((total += n) > MAX_ARTIFACT_BYTES) throw new IOException("Runtime artifact grew beyond the size limit during preparation");
                digest.update(bytes, 0, n);
            }
        }
        return Hex.encode(digest.digest());
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private GuestRuntimeArtifacts() { }
}
