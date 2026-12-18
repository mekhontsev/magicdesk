package io.github.mekhontsev.magicdesk;

import android.os.ParcelFileDescriptor;
import android.system.Os;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Exercise the service's real descriptor semantics under an ordinary UID. */
final class OrdinaryFileDescriptorChecks {
    static void verify(Path parent) throws Exception {
        Path directory = Files.createTempDirectory(parent, "ordinary-file-");
        try {
            Path file = Files.write(directory.resolve("text"), new byte[]{'a','b','c'});
            var stat = Os.stat(file.toString());
            var identity = new OrdinaryFileDescriptor.Identity(stat.st_dev, stat.st_ino);
            Path link = Files.createSymbolicLink(directory.resolve("link"), file.getFileName());
            try (var files = new ShellFileSystem()) {
                var resolved = files.info(link.toString());
                if (!resolved.symbolicLink || resolved.isDirectRegularFile() || !resolved.isRegularFile()
                        || resolved.size != 3 || resolved.inode != stat.st_ino
                        || resolved.modified != Files.getLastModifiedTime(file).toMillis())
                    throw new AssertionError("Link grant metadata must describe the opened target");
                var broken = files.info(Files.createSymbolicLink(directory.resolve("broken"),
                        Path.of("missing")).toString());
                if (!broken.symbolicLink || broken.isRegularFile()) throw new AssertionError("Broken link grant");
            }
            reject(link, "w", identity);
            reject(file, "w", new OrdinaryFileDescriptor.Identity(stat.st_dev, stat.st_ino + 1));
            reject(directory.resolve("absent"), "w", null);
            if (Files.exists(directory.resolve("absent"))) throw new AssertionError("Created absent file");
            try (var in = new ParcelFileDescriptor.AutoCloseInputStream(
                    OrdinaryFileDescriptor.open(link, "r", true, identity))) {
                if (!java.util.Arrays.equals(new byte[]{'a','b','c'}, ByteStreams.readAll(in)))
                    throw new AssertionError("Wrong target or destructive rejection");
            }
            try (var out = new ParcelFileDescriptor.AutoCloseOutputStream(
                    OrdinaryFileDescriptor.open(file, "wa", false, identity))) { out.write('d'); }
            if (!java.util.Arrays.equals(Files.readAllBytes(file), new byte[]{'a','b','c','d'}))
                throw new AssertionError("Lost append mode");
            try (var out = new ParcelFileDescriptor.AutoCloseOutputStream(
                    OrdinaryFileDescriptor.open(file, "wt", false, identity))) { out.write('x'); }
            if (!java.util.Arrays.equals(Files.readAllBytes(file), new byte[]{'x'}))
                throw new AssertionError("Lost truncate mode");
            reject(directory, "r", null);
            Path fifo = directory.resolve("pipe");
            Os.mkfifo(fifo.toString(), 0600);
            reject(fifo, "r", null);
        } finally {
            FileTreeDeletion.deleteIfExists(directory);
        }
    }

    private static void reject(Path path, String mode, OrdinaryFileDescriptor.Identity identity) throws Exception {
        try (var fd = OrdinaryFileDescriptor.open(path, mode, false, identity)) {
            throw new AssertionError("Opened " + path + " as an ordinary file");
        } catch (IOException expected) { }
    }

    private OrdinaryFileDescriptorChecks() {}
}
