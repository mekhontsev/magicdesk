package io.github.mekhontsev.magicdesk;

import android.os.FileObserver;
import android.os.ParcelFileDescriptor;
import android.os.RemoteCallbackList;
import android.os.RemoteException;
import android.provider.DocumentsContract;
import android.util.Log;
import android.webkit.MimeTypeMap;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class ShellDesktopDirectory implements AutoCloseable {
    static final String METADATA_DIRECTORY = ".magicdesk";
    static final String STATE_RELATIVE_PATH = METADATA_DIRECTORY + "/desktop.json";
    static final String WALLPAPER_RELATIVE_PATH = METADATA_DIRECTORY + "/wallpaper";

    private static final int OBSERVED_EVENTS = FileObserver.CREATE
            | FileObserver.DELETE
            | FileObserver.MOVED_FROM
            | FileObserver.MOVED_TO
            | FileObserver.CLOSE_WRITE
            | FileObserver.ATTRIB;
    private static final String BINARY_MIME = "application/octet-stream";
    private static final int MAX_STATE_BYTES = 2 * 1024 * 1024;
    static final long MAX_WALLPAPER_BYTES = 64L * 1024L * 1024L;

    private final Object mLock = new Object();
    private final Path mRoot;
    private final Path mMetadata;
    private final Path mState;
    private final Path mWallpaper;
    private final RemoteCallbackList<IDesktopFolderObserverCallback> mCallbacks =
            new RemoteCallbackList<>() {
                @Override
                public void onCallbackDied(
                        final IDesktopFolderObserverCallback callback,
                        final Object cookie) {
                    synchronized (mLock) {
                        if (getRegisteredCallbackCount() == 0) {
                            stopObserverLocked();
                        }
                    }
                }
            };
    private FileObserver mRootObserver;
    private FileObserver mMetadataObserver;

    ShellDesktopDirectory(Path root) {
        mRoot = root.toAbsolutePath().normalize();
        mMetadata = mRoot.resolve(METADATA_DIRECTORY);
        mState = mMetadata.resolve("desktop.json");
        mWallpaper = mMetadata.resolve("wallpaper");
    }

    void ensureDirectory() {
        try {
            Files.createDirectories(mRoot);
            if (Files.isSymbolicLink(mRoot)
                    || !Files.isDirectory(mRoot)) {
                throw new IOException("desktop path is not a directory");
            }
        } catch (IOException error) {
            throw failure("cannot create desktop directory", error);
        }
    }

    DesktopFileInfo[] list() {
        ensureDirectory();
        try (var entries = Files.newDirectoryStream(mRoot)) {
            return readEntries(mRoot, entries);
        } catch (IOException error) {
            throw failure("cannot list desktop directory", error);
        }
    }

    static DesktopFileInfo[] readEntries(Path root, Iterable<Path> entries) throws IOException {
        final List<DesktopFileInfo> files = new ArrayList<>();
        for (Path path : entries) {
            if (METADATA_DIRECTORY.equals(path.getFileName().toString())) continue;
            try {
                var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attributes.isSymbolicLink()) files.add(toInfo(root, path, attributes));
            } catch (NoSuchFileException removed) {
                // Only a vanished entry establishes absence for layout reconciliation.
            }
        }
        return files.toArray(new DesktopFileInfo[0]);
    }

    ParcelFileDescriptor open(final String relativePath, final String mode) {
        final Path path = existingEntry(relativePath);
        try {
            return OrdinaryFileDescriptor.open(path, mode, false, null);
        } catch (IOException error) {
            throw failure("cannot open desktop file", error);
        }
    }

    DesktopFileInfo info(final String relativePath) {
        final Path path = existingEntry(relativePath);
        try {
            return toInfo(path);
        } catch (IOException error) {
            throw failure("cannot read desktop entry", error);
        }
    }

    DesktopFileInfo create(final String requestedName, final boolean directory) {
        ensureDirectory();
        final String name = DesktopPathPolicy.validateName(requestedName);
        final Path path = childOf(mRoot, name);
        try {
            if (directory) {
                Files.createDirectory(path);
            } else {
                Files.createFile(path);
            }
            return toInfo(path);
        } catch (IOException error) {
            throw failure("cannot create desktop entry", error);
        }
    }

    DesktopFileInfo rename(
            final String relativePath, final String requestedName) {
        final Path source = existingEntry(relativePath);
        final String name = DesktopPathPolicy.validateName(requestedName);
        final Path target = childOf(source.getParent(), name);
        if (source.equals(target)) {
            try {
                return toInfo(source);
            } catch (IOException error) {
                throw failure("cannot read desktop entry", error);
            }
        }
        try {
            Files.move(source, target);
            return toInfo(target);
        } catch (IOException error) {
            throw failure("cannot rename desktop entry", error);
        }
    }

    void delete(final String relativePath) {
        final Path target = existingEntry(relativePath);
        try {
            Files.walkFileTree(target, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(
                        final Path file,
                        final BasicFileAttributes attributes)
                        throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(
                        final Path directory, final IOException error)
                        throws IOException {
                    if (error != null) {
                        throw error;
                    }
                    Files.delete(directory);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException error) {
            throw failure("cannot delete desktop entry", error);
        }
    }

    void startObserver(final IDesktopFolderObserverCallback callback) {
        if (callback == null) {
            throw new IllegalArgumentException("missing desktop folder observer");
        }
        synchronized (mLock) {
            if (!mCallbacks.register(callback)) {
                throw new IllegalStateException("desktop folder observer is unavailable");
            }
            if (mRootObserver != null) {
                return;
            }
            try {
                ensureDirectory();
                mRootObserver = new FileObserver(mRoot.toFile(), OBSERVED_EVENTS) {
                    @Override public void onEvent(int event, String path) {
                        notifyChanged(this, event, path);
                    }
                };
                mRootObserver.startWatching();
                restartMetadataObserverLocked();
            } catch (RuntimeException | Error error) {
                ResourceCleanup.all(List.of(callback), this::stopObserver, error);
                throw error;
            }
        }
    }

    byte[] readState() {
        try {
            if (!hasMetadataDirectory() || !hasMetadataFile(mState, MAX_STATE_BYTES)) return null;
            try (InputStream input = Files.newInputStream(mState, LinkOption.NOFOLLOW_LINKS)) {
                return readState(input);
            }
        } catch (IOException error) {
            throw failure("cannot read desktop state", error);
        }
    }

    static byte[] readState(final InputStream input) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ContentStreamCopy.copy(input, bytes, null, MAX_STATE_BYTES);
        return bytes.toByteArray();
    }

    void writeState(final byte[] bytes) {
        if (bytes == null) {
            throw new IllegalArgumentException("missing desktop state");
        }
        if (bytes.length > MAX_STATE_BYTES) {
            throw new IllegalArgumentException("desktop state is too large");
        }
        ensureMetadataDirectory();
        writeAtomically(mState, output -> output.write(bytes));
    }

    ParcelFileDescriptor openWallpaper() {
        try {
            if (!hasMetadataDirectory() || !hasMetadataFile(mWallpaper, MAX_WALLPAPER_BYTES)) return null;
            return ParcelFileDescriptor.open(
                    mWallpaper.toFile(), ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (IOException error) {
            throw failure("cannot open desktop wallpaper", error);
        }
    }

    void writeWallpaper(final ParcelFileDescriptor source) {
        if (source == null) {
            throw new IllegalArgumentException("missing desktop wallpaper");
        }
        // Own the incoming Binder descriptor even when directory preparation fails.
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(source)) {
            ensureMetadataDirectory();
            writeAtomically(mWallpaper, output -> {
                if (ContentStreamCopy.copy(input, output, null, MAX_WALLPAPER_BYTES) == 0) {
                    throw new IOException("desktop wallpaper is empty");
                }
            });
        } catch (IOException error) {
            throw failure("cannot write desktop wallpaper", error);
        }
    }

    boolean deleteWallpaper() {
        try {
            return hasMetadataDirectory() && Files.deleteIfExists(mWallpaper);
        } catch (IOException error) {
            throw failure("cannot delete desktop wallpaper", error);
        }
    }

    void stopObserver(final IDesktopFolderObserverCallback callback) {
        if (callback == null) {
            return;
        }
        synchronized (mLock) {
            mCallbacks.unregister(callback);
            if (mCallbacks.getRegisteredCallbackCount() == 0) {
                stopObserverLocked();
            }
        }
    }

    @Override
    public void close() {
        synchronized (mLock) {
            stopObserverLocked();
            mCallbacks.kill();
        }
    }

    private DesktopFileInfo toInfo(final Path path) throws IOException {
        return toInfo(mRoot, path, Files.readAttributes(path, BasicFileAttributes.class));
    }

    private static DesktopFileInfo toInfo(Path root, Path path, BasicFileAttributes attributes) {
        final boolean directory = attributes.isDirectory();
        final String name = path.getFileName().toString();
        return new DesktopFileInfo(
                root.relativize(path).toString(),
                name,
                directory ? DocumentsContract.Document.MIME_TYPE_DIR
                        : mimeType(name),
                attributes.lastModifiedTime().toMillis(),
                directory ? 0L : attributes.size(),
                directory);
    }

    private Path existingEntry(final String relativePath) {
        ensureDirectory();
        final Path path = resolveRelative(relativePath);
        if (path.equals(mRoot)) {
            throw new IllegalArgumentException("desktop root cannot be modified");
        }
        if (!Files.exists(path) || Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException("desktop entry does not exist");
        }
        rejectSymbolicParents(path);
        return path;
    }

    private Path resolveRelative(final String relativePath) {
        final Path resolved = DesktopPathPolicy.resolve(mRoot, relativePath);
        final Path relative = mRoot.relativize(resolved);
        if (relative.getNameCount() > 0
                && METADATA_DIRECTORY.equals(
                        relative.getName(0).toString())) {
            throw new IllegalArgumentException(
                    "MagicDesk metadata is not a desktop entry");
        }
        return resolved;
    }

    private void rejectSymbolicParents(final Path path) {
        Path current = mRoot;
        final Path relative = mRoot.relativize(path);
        for (final Path part : relative) {
            current = current.resolve(part);
            if (Files.isSymbolicLink(current)) {
                throw new IllegalArgumentException("symbolic links are not supported");
            }
        }
    }

    private Path childOf(final Path parent, final String name) {
        final Path child = parent.resolve(name).normalize();
        if (!child.startsWith(mRoot) || child.equals(mRoot)) {
            throw new IllegalArgumentException("invalid desktop entry name");
        }
        rejectSymbolicParents(parent);
        if (child.startsWith(mMetadata)) {
            throw new IllegalArgumentException(
                    "MagicDesk metadata is not a desktop entry");
        }
        return child;
    }

    private void ensureMetadataDirectory() {
        ensureDirectory();
        try {
            Files.createDirectories(mMetadata);
            if (Files.isSymbolicLink(mMetadata)
                    || !Files.isDirectory(mMetadata)) {
                throw new IOException("metadata path is not a directory");
            }
        } catch (IOException error) {
            throw failure("cannot create MagicDesk metadata directory", error);
        }
    }

    private boolean hasMetadataDirectory() throws IOException {
        return directoryPresent(mRoot) && directoryPresent(mMetadata);
    }

    private static boolean directoryPresent(Path path) throws IOException {
        try {
            if (Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isDirectory())
                return true;
            throw new IOException("not a directory: " + path);
        } catch (NoSuchFileException absent) {
            return false;
        }
    }

    static boolean hasMetadataFile(final Path path, final long maximumSize) throws IOException {
        final BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException absent) {
            return false;
        }
        if (!attributes.isRegularFile() || attributes.size() > maximumSize)
            throw new IOException("invalid MagicDesk metadata file");
        return true;
    }

    static void writeAtomically(
            final Path destination,
            final FileWriter writer) {
        try {
            // Binder writers can overlap. Each owns its staging file until
            // publication; a later successful publication replaces earlier data.
            final Path pending = Files.createTempFile(
                    destination.toAbsolutePath().getParent(),
                    destination.getFileName() + ".",
                    ".pending");
            try {
                try (OutputStream output = Files.newOutputStream(
                        pending, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                    writer.write(output);
                }
                try {
                    Files.move(
                            pending,
                            destination,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ignored) {
                    Files.move(
                            pending,
                            destination,
                            StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException | RuntimeException | Error error) {
                try {
                    Files.deleteIfExists(pending);
                } catch (IOException | RuntimeException cleanupError) {
                    error.addSuppressed(cleanupError);
                }
                throw error;
            }
        } catch (IOException error) {
            throw failure("cannot update MagicDesk metadata", error);
        }
    }

    private static String mimeType(final String name) {
        final int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return BINARY_MIME;
        }
        final String extension = name.substring(dot + 1)
                .toLowerCase(Locale.ROOT);
        final String mime = MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(extension);
        return mime == null ? BINARY_MIME : mime;
    }

    private void notifyChanged(FileObserver source, int event, String path) {
        final String relativePath;
        final int count;
        synchronized (mLock) {
            if (source == mRootObserver) {
                if (METADATA_DIRECTORY.equals(path)
                        && ((event & (FileObserver.CREATE | FileObserver.DELETE
                                | FileObserver.MOVED_FROM | FileObserver.MOVED_TO)) != 0
                            || mMetadataObserver == null && (event & FileObserver.ATTRIB) != 0)) {
                    try { restartMetadataObserverLocked(); }
                    catch (RuntimeException error) {
                        // The root subscription still owns this invalidation and subsequent replacements.
                        Log.w("MagicDeskDesktop", "Cannot observe replaced metadata directory", error);
                    }
                }
                relativePath = path == null ? "" : path;
            } else if (source == mMetadataObserver) {
                relativePath = path == null ? METADATA_DIRECTORY : METADATA_DIRECTORY + "/" + path;
                if (!isPublishedMetadataPath(relativePath)) return;
            } else return;
            // Capture the matching subscriptions now, deliver outside the owner lock.
            count = mCallbacks.beginBroadcast();
        }
        try {
            for (int index = 0; index < count; index++) {
                try {
                    mCallbacks.getBroadcastItem(index)
                            .onDesktopFolderChanged(relativePath);
                } catch (RemoteException ignored) {
                    // RemoteCallbackList removes dead callback binders.
                }
            }
        } finally {
            mCallbacks.finishBroadcast();
        }
    }

    private void stopObserverLocked() {
        var root = mRootObserver;
        var metadata = mMetadataObserver;
        mRootObserver = null;
        mMetadataObserver = null;
        try { if (root != null) root.stopWatching(); }
        finally { if (metadata != null) metadata.stopWatching(); }
    }

    private void restartMetadataObserverLocked() {
        if (mMetadataObserver != null) {
            var previous = mMetadataObserver;
            mMetadataObserver = null;
            previous.stopWatching();
        }
        if (!Files.isDirectory(mMetadata, LinkOption.NOFOLLOW_LINKS)) return;
        var next = new FileObserver(
                mMetadata.toFile(), OBSERVED_EVENTS) {
            @Override
            public void onEvent(final int event, final String path) {
                notifyChanged(this, event, path);
            }
        };
        try {
            next.startWatching();
        } catch (RuntimeException | Error failure) {
            ResourceCleanup.all(List.of(next), FileObserver::stopWatching, failure);
            throw failure;
        }
        mMetadataObserver = next;
    }

    static boolean isPublishedMetadataPath(final String relativePath) {
        return METADATA_DIRECTORY.equals(relativePath)
                || STATE_RELATIVE_PATH.equals(relativePath)
                || WALLPAPER_RELATIVE_PATH.equals(relativePath);
    }

    @FunctionalInterface
    interface FileWriter {
        void write(OutputStream output) throws IOException;
    }

    private static IllegalStateException failure(
            final String operation, final IOException error) {
        final String message = error.getMessage();
        return new IllegalStateException(
                operation + (message == null ? "" : ": " + message), error);
    }
}
