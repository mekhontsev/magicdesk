package io.github.mekhontsev.magicdesk;

import android.os.ParcelFileDescriptor;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import io.github.mekhontsev.magicdesk.AutomationFileTransfers.FileIdentity;

/** Android host transfers use the same verified file operations locally or over Binder. */
final class ShellAutomationTransferStorage implements AutomationFileTransfers.Storage {
    private final ShellFileSystem local;
    private final Integer shellUid;
    private final String scope;

    ShellAutomationTransferStorage() {
        local = null;
        shellUid = null;
        scope = "shell";
    }

    ShellAutomationTransferStorage(CommandExecution execution, ShellFileSystem appFiles) {
        if (execution == null || execution.backend == DesktopExecBackend.TERMUX)
            throw new IllegalArgumentException("File transfers require an app or shell host console");
        execution.requireCurrent();
        scope = execution.scope;
        local = execution.backend == DesktopExecBackend.APP ? java.util.Objects.requireNonNull(appFiles) : null;
        shellUid = local == null ? execution.uid : null;
    }

    @Override public String scope() { return scope; }

    @Override public FileIdentity stat(String path) throws IOException {
        return identity(local != null ? local.info(path) : ShellAccess.getShellFileInfo(path, shellUid));
    }

    @Override public FileIdentity create(String target, String id) throws IOException {
        final Path path = Path.of(target);
        String parent = path.getParent().toString(), name = ".magicdesk-upload-" + id;
        if (local != null) return identity(local.createAvailable(parent, name, false));
        try (ShellFileCreation creation = ShellAccess.beginShellFileCreation(parent, name, shellUid)) {
            final FileIdentity identity = identity(creation.file);
            creation.commit();
            return identity;
        }
    }

    static ParcelFileDescriptor openReadOnly(FileIdentity file) throws IOException {
        return ShellAccess.openVerifiedShellFile(file.path(), "r", file.device(), file.inode(), false);
    }

    static ParcelFileDescriptor openReadOnly(String path) throws IOException {
        return openReadOnly(identity(ShellAccess.getShellFileInfo(path)));
    }

    private ParcelFileDescriptor open(FileIdentity file, String mode) throws IOException {
        return local != null ? local.openVerified(file.path(), mode, file.device(), file.inode(), false)
                : ShellAccess.openVerifiedShellFile(file.path(), mode, file.device(), file.inode(), false, shellUid);
    }

    @Override public InputStream read(FileIdentity file, long offset) throws IOException {
        if (offset < 0) throw new IllegalArgumentException("negative file offset");
        final var stream = new ParcelFileDescriptor.AutoCloseInputStream(open(file, "r"));
        try {
            stream.getChannel().position(offset);
            return stream;
        } catch (IOException | RuntimeException | Error failure) {
            try (stream) { throw failure; }
        }
    }

    @Override public void write(FileIdentity file, long offset, byte[] data) throws IOException {
        try (var stream = new ParcelFileDescriptor.AutoCloseOutputStream(open(file, "rw"))) {
            final var channel = stream.getChannel();
            channel.position(offset);
            final ByteBuffer buffer = ByteBuffer.wrap(data);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
    }

    @Override public FileIdentity publish(FileIdentity file, String target, boolean overwrite) throws IOException {
        return identity(local != null
                ? local.publishVerifiedFile(file.path(), file.device(), file.inode(), target, overwrite)
                : ShellAccess.publishVerifiedShellFile(file.path(), file.device(), file.inode(), target, overwrite, shellUid));
    }

    @Override public void delete(FileIdentity file) throws IOException {
        // The shell verifies identity and treats an already absent file as completed cleanup.
        if (local != null) local.deleteVerifiedFile(file.path(), file.device(), file.inode());
        else ShellAccess.deleteVerifiedShellFile(file.path(), file.device(), file.inode(), shellUid);
    }

    private static FileIdentity identity(ShellFileInfo file) throws IOException {
        if (file == null || !file.isDirectRegularFile()) throw new IOException("ordinary file required");
        return new FileIdentity(file.absolutePath, file.deviceId, file.inode, file.size, file.modified);
    }
}
