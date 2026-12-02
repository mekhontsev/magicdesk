package io.github.mekhontsev.magicdesk.hosted;

import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/** Session file exchange through server-local paths or the explicitly selected guest. */
public final class HostedFileExchange {
    private static final long MAX_BYTES = 128L * 1024 * 1024, MAX_STORAGE = 256L * 1024 * 1024;
    private int fileCount;
    private volatile boolean closed;
    private File directory;
    private long used;
    private final SharedFileNamespace shared;
    private final String contentDirectory;
    private final GuestFileBridge guest;

    public HostedFileExchange(String directory, String guestAlias, String endpoint, String token) throws IOException {
        contentDirectory = java.util.Objects.requireNonNull(directory);
        shared = guestAlias == null ? null : new SharedFileNamespace(directory, guestAlias);
        guest = endpoint == null ? null : new GuestFileBridge(endpoint, token);
    }

    public ParcelFileDescriptor open(String value) throws IOException {
        if (closed) throw new IOException("File exchange closed");
        URI uri;
        try { uri = URI.create(value); }
        catch (IllegalArgumentException error) { throw new IOException("Invalid file URI", error); }
        if (!"file".equals(uri.getScheme()) || uri.getQuery() != null || uri.getFragment() != null ||
                (uri.getAuthority() != null && !uri.getAuthority().isEmpty() && !"localhost".equals(uri.getAuthority())))
            throw new IOException("Only local files can be exported");
        String path = uri.getPath();
        if (path == null || !path.startsWith("/") || path.indexOf('\0') >= 0) throw new IOException("Invalid file path");
        if (guest != null) {
            ParcelFileDescriptor file = guest.open(path);
            try {
                var stat = Os.fstat(file.getFileDescriptor());
                if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size < 0 || stat.st_size > MAX_BYTES)
                    throw new IOException("Only regular files up to 128 MiB can be exported");
                return file;
            } catch (ErrnoException | IOException | RuntimeException error) {
                file.close();
                throw new IOException("Invalid guest file", error);
            }
        }
        if (shared != null) path = shared.hostPath(path);
        FileDescriptor descriptor = null;
        try {
            descriptor = Os.open(path, OsConstants.O_RDONLY | OsConstants.O_CLOEXEC | OsConstants.O_NONBLOCK, 0);
            if (shared != null) try (var copy = ParcelFileDescriptor.dup(descriptor)) {
                shared.requireInside(Os.readlink("/proc/self/fd/" + copy.getFd()));
            }
            var stat = Os.fstat(descriptor);
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size < 0 || stat.st_size > MAX_BYTES)
                throw new IOException("Only regular files up to 128 MiB can be exported");
            return ParcelFileDescriptor.dup(descriptor);
        } catch (ErrnoException error) { throw new IOException("Cannot read file in the selected environment", error); }
        finally { if (descriptor != null) try { Os.close(descriptor); } catch (ErrnoException ignored) { } }
    }

    public void acceptGuest(ParcelFileDescriptor socket) {
        if (closed || guest == null) { HostedSocketAdmission.discard(socket); throw new IllegalStateException("Guest file exchange unavailable"); }
        guest.offer(socket);
    }

    public synchronized String importFile(ParcelFileDescriptor source, String name) throws IOException {
        if (source == null) throw new IOException("Missing file descriptor");
        try (source) {
            long size = source.getStatSize();
            if (closed) throw new IOException("File exchange closed");
            if (size < 0 || size > MAX_BYTES || size > MAX_STORAGE - used || fileCount >= 128)
                throw new IOException("File exchange storage is full or source is not seekable");
            if (name == null || name.isBlank() || name.equals(".") || name.equals("..") ||
                    name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0)
                throw new IOException("Invalid imported file name");
            byte[] encoded = name.getBytes(StandardCharsets.UTF_8);
            if (encoded.length > 240) throw new IOException("Imported file name is too long");
            if (guest != null) {
                String uri = guest.importFile(source, encoded, size);
                fileCount++; used += size;
                return uri;
            }
            if (directory == null) {
                File root = new File(contentDirectory);
                Files.createDirectories(root.toPath());
                if (shared != null) chmod(root, 01777);
                directory = root;
            }
            File container = new File(directory, UUID.randomUUID().toString());
            Files.createDirectory(container.toPath());
            File target = new File(container, name);
            File pending = null;
            try {
                if (shared != null) chmod(container, 0755);
                String uri = shared == null ? target.toURI().toASCIIString() : shared.guestUri(target.toString());
                pending = Files.createTempFile(container.toPath(), "transfer-", ".partial").toFile();
                try (var input = new ParcelFileDescriptor.AutoCloseInputStream(source);
                     var output = Files.newOutputStream(pending.toPath())) {
                    byte[] bytes = new byte[65536];
                    long copied = 0;
                    for (int count; (count = input.read(bytes)) >= 0;) {
                        if (closed) throw new IOException("File exchange closed");
                        copied += count;
                        if (copied > size) throw new IOException("Imported file changed while reading");
                        output.write(bytes, 0, count);
                    }
                    if (copied != size) throw new IOException("Incomplete file transfer");
                }
                if (shared != null) chmod(pending, 0644);
                Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
                fileCount++;
                used += size;
                return uri;
            } catch (IOException | RuntimeException | Error failure) {
                if (pending != null) removeAfterFailure(pending, failure);
                removeAfterFailure(container, failure);
                throw failure;
            }
        }
    }

    // The launcher owns this private directory and removes it after process exit.
    // Cancellation must not block server shutdown behind an in-flight Binder copy.
    public void close() { closed = true; if (guest != null) guest.close(); }

    private static void removeAfterFailure(File file, Throwable failure) {
        try { Files.deleteIfExists(file.toPath()); }
        catch (IOException | RuntimeException cleanup) { failure.addSuppressed(cleanup); }
    }

    private static void chmod(File file, int mode) throws IOException {
        try { Os.chmod(file.toString(), mode); }
        catch (ErrnoException error) { throw new IOException("Cannot prepare the shared content directory", error); }
    }
}
