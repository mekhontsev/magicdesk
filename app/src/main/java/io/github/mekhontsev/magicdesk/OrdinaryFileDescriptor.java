package io.github.mekhontsev.magicdesk;

import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.file.Path;

/** Open an existing ordinary file; truncate only after validating the opened inode. */
final class OrdinaryFileDescriptor {
    record Identity(long device, long inode) {}

    private record OpenFd(FileDescriptor fd) implements AutoCloseable {
        @Override public void close() throws ErrnoException { Os.close(fd); }
    }

    static ParcelFileDescriptor open(Path path, String mode, boolean followLink, Identity identity)
            throws IOException {
        int parsed = ParcelFileDescriptor.parseMode(mode);
        int flags = switch (parsed & ParcelFileDescriptor.MODE_READ_WRITE) {
            case ParcelFileDescriptor.MODE_READ_ONLY -> OsConstants.O_RDONLY;
            case ParcelFileDescriptor.MODE_WRITE_ONLY -> OsConstants.O_WRONLY;
            case ParcelFileDescriptor.MODE_READ_WRITE -> OsConstants.O_RDWR;
            default -> throw new IllegalArgumentException("Invalid file access mode");
        };
        // A replaced FIFO must not park a Binder worker before fstat can reject it.
        flags |= OsConstants.O_CLOEXEC | OsConstants.O_NONBLOCK | OsConstants.O_NOCTTY;
        if (!followLink) flags |= OsConstants.O_NOFOLLOW;
        if ((parsed & ParcelFileDescriptor.MODE_APPEND) != 0) flags |= OsConstants.O_APPEND;
        ParcelFileDescriptor result = null;
        try (var opened = new OpenFd(Os.open(path.toString(), flags, 0))) {
            var stat = Os.fstat(opened.fd);
            if (!OsConstants.S_ISREG(stat.st_mode)
                    || identity != null && (stat.st_dev != identity.device || stat.st_ino != identity.inode)) {
                throw new IOException("Not the expected ordinary file: " + path);
            }
            if ((parsed & ParcelFileDescriptor.MODE_TRUNCATE) != 0) Os.ftruncate(opened.fd, 0);
            result = ParcelFileDescriptor.dup(opened.fd);
            return result;
        } catch (ErrnoException error) {
            IOException failure = new IOException("Cannot open ordinary file: " + path, error);
            // If releasing the original fd failed after dup, no caller owns the duplicate.
            if (result != null) try (ParcelFileDescriptor unclaimed = result) { throw failure; }
            throw failure;
        }
    }

    private OrdinaryFileDescriptor() {}
}
