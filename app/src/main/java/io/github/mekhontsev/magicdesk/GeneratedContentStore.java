package io.github.mekhontsev.magicdesk;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import java.util.function.ToLongFunction;
import java.util.regex.Pattern;

/** App-private, finite-lived exports. Publishing never evicts a still-valid recipient's file. */
final class GeneratedContentStore {
    static final long LIFETIME_MILLIS = 24L * 60 * 60 * 1000;
    static final long MAX_BYTES = 256L * 1024 * 1024;
    private static final int MAX_FILES = 128;
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    static final GeneratedContentStore CONTENT = new GeneratedContentStore("generated-content", dir -> MAX_BYTES);
    static final GeneratedContentStore ARCHIVES = new GeneratedContentStore("environment-exports", dir -> dir.getUsableSpace() / 2);

    interface Writer { void write(OutputStream output) throws IOException; }

    private final String name;
    private final ToLongFunction<File> capacity;
    private boolean writing;

    GeneratedContentStore(String name, ToLongFunction<File> capacity) {
        this.name = name;
        this.capacity = capacity;
    }

    File directory(File cache) { return new File(cache, name); }

    synchronized String publish(File cache, Writer writer, long now) throws IOException {
        // A writer callback cannot reserve the same quota or staging file recursively.
        if (writing) throw new IOException("export writer is already active");
        writing = true;
        try { return write(directory(cache), writer, now); }
        finally { writing = false; }
    }

    private String write(File directory, Writer writer, long now) throws IOException {
        Files.createDirectories(directory.toPath());
        ContentStreamCopy.checkCancelled(null);
        // One writer owns this namespace. A staging file left by process death has no readers.
        var pending = directory.toPath().resolve(".pending");
        long used = 0;
        int count = 0;
        File[] files = directory.listFiles();
        if (files == null) throw new IOException("export directory is unavailable");
        for (File file : files) {
            if (file.getName().equals(".pending") || expired(file, now)) Files.deleteIfExists(file.toPath());
            else { used += file.length(); count++; }
        }
        long quota = capacity.applyAsLong(directory);
        if (used >= quota || count >= MAX_FILES) throw new IOException("temporary export storage is full");
        String id = UUID.randomUUID().toString();
        File target = new File(directory, id);
        try {
            final long available = quota - used;
            try (OutputStream stream = Files.newOutputStream(pending)) {
                writer.write(new OutputStream() {
                    private long written;
                    private void reserve(int length) throws IOException {
                        ContentStreamCopy.checkCancelled(null);
                        if (length > available - written) throw new IOException("temporary export storage is full");
                        written += length;
                    }
                    @Override public void write(int value) throws IOException { reserve(1); stream.write(value); }
                    @Override public void write(byte[] data, int offset, int length) throws IOException {
                        java.util.Objects.checkFromIndexSize(offset, length, data.length);
                        reserve(length); stream.write(data, offset, length);
                    }
                    @Override public void flush() throws IOException { stream.flush(); }
                });
            }
            ContentStreamCopy.checkCancelled(null);
            Files.setLastModifiedTime(pending, java.nio.file.attribute.FileTime.fromMillis(now));
            Files.move(pending, target.toPath(), StandardCopyOption.ATOMIC_MOVE);
            return id;
        } catch (IOException | RuntimeException | Error failure) {
            try { Files.deleteIfExists(pending); }
            catch (IOException | RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    File resolve(File cache, String id, long now) throws FileNotFoundException {
        if (id == null || !ID.matcher(id).matches()) {
            throw new FileNotFoundException("invalid export id");
        }
        File file = new File(directory(cache), id);
        if (!file.isFile() || expired(file, now)) throw new FileNotFoundException("export has expired");
        return file;
    }

    private static boolean expired(File file, long now) {
        return now - file.lastModified() >= LIFETIME_MILLIS;
    }
}
