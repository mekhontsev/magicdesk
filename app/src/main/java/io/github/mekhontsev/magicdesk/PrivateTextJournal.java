package io.github.mekhontsev.magicdesk;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** One bounded record per path. The owning service serializes writes to that path. */
final class PrivateTextJournal {
    static String read(Path path, int limit) throws IOException {
        try (var input = Files.newInputStream(path)) {
            byte[] bytes = ByteStreams.readUpTo(input, limit + 1);
            checkSize(bytes.length, limit);
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    static void write(Path path, String text, int limit) throws IOException {
        checkSize(text.length(), limit);
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        checkSize(bytes.length, limit);
        Path pending = path.resolveSibling(path.getFileName() + ".new");
        try {
            try (var stream = new FileOutputStream(pending.toFile())) {
                stream.write(bytes);
                stream.getFD().sync();
            }
            Files.move(pending, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException failure) {
            try { Files.deleteIfExists(pending); }
            catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private static void checkSize(int bytes, int limit) throws IOException {
        if (bytes > limit) throw new IOException("journal exceeds " + limit + " bytes");
    }

    private PrivateTextJournal() { }
}
