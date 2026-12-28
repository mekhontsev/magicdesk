package io.github.mekhontsev.magicdesk;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.system.Os;
import android.system.OsConstants;
import java.io.IOException;

/** Executor-owned admission only: accepted sockets leave this process before protocol IO. */
public final class UnixSocketEndpoint extends IUnixEndpoint.Stub {
    private final LocalServerSocket listener;
    private final LocalSocket packetSocket;
    private final IUnixConnectionReceiver receiver;
    private final int ownerUid = Binder.getCallingUid();
    private final int clientUid;
    private final int ioTimeoutMillis;
    private final Object state = new Object();
    private final Object handoff = new Object();
    private final java.util.function.Consumer<UnixSocketEndpoint> retired;
    private android.net.LocalSocket fileSocket;
    private android.net.LocalServerSocket fileListener;
    private java.nio.file.Path fileDirectory;
    private final IBinder.DeathRecipient died = this::release;
    private volatile boolean closed;
    private long offered;
    private java.util.concurrent.CompletableFuture<Void> pending;
    private final java.nio.file.Path temporaryDirectory;

    public UnixSocketEndpoint(String name, int uid, int ioTimeoutMillis, IUnixConnectionReceiver receiver,
            java.nio.file.Path temporaryDirectory) throws IOException {
        this(name, uid, ioTimeoutMillis, receiver, temporaryDirectory, endpoint -> { });
    }

    UnixSocketEndpoint(String name, int uid, int ioTimeoutMillis, IUnixConnectionReceiver receiver,
            java.nio.file.Path temporaryDirectory, java.util.function.Consumer<UnixSocketEndpoint> retired) throws IOException {
        this(name, uid, ioTimeoutMillis, receiver, java.util.Objects.requireNonNull(temporaryDirectory), retired, false);
    }

    public static UnixSocketEndpoint packets(String name, int uid, int ioTimeoutMillis,
            IUnixConnectionReceiver receiver) throws IOException {
        return new UnixSocketEndpoint(name, uid, ioTimeoutMillis, receiver, null, endpoint -> { }, true);
    }

    private UnixSocketEndpoint(String name, int uid, int ioTimeoutMillis, IUnixConnectionReceiver receiver,
            java.nio.file.Path temporaryDirectory, java.util.function.Consumer<UnixSocketEndpoint> retired,
            boolean packets) throws IOException {
        this.retired = retired;
        this.temporaryDirectory = temporaryDirectory;
        if (ioTimeoutMillis < 0 || ioTimeoutMillis > 60000) throw new IllegalArgumentException("Invalid socket IO bound");
        this.ioTimeoutMillis = ioTimeoutMillis;
        if (Os.getuid() != uid) throw new SecurityException("The command service identity changed");
        if (name == null || !name.matches("magicdesk-[a-z0-9-]{16,80}"))
            throw new IllegalArgumentException("Invalid Unix endpoint name");
        this.receiver = java.util.Objects.requireNonNull(receiver);
        clientUid = uid;
        packetSocket = packets ? new LocalSocket(LocalSocket.SOCKET_SEQPACKET) : null;
        if (packets) {
            try {
                packetSocket.bind(new LocalSocketAddress(name));
                listener = new LocalServerSocket(packetSocket.getFileDescriptor());
            } catch (IOException | RuntimeException | Error error) {
                packetSocket.close();
                throw error;
            }
        } else listener = new LocalServerSocket(name);
        try { receiver.asBinder().linkToDeath(died, 0); }
        catch (RemoteException error) { closeAbstract(); throw new IOException("Endpoint owner is gone", error); }
        catch (RuntimeException | Error error) { closeAbstract(); throw error; }
        try { new Thread(() -> accept(listener, false), "MagicDeskUnixAdmission").start(); }
        catch (RuntimeException | Error error) { release(); throw error; }
    }

    @Override public String filesystemPath() {
        checkOwner();
        if (packetSocket != null) throw new UnsupportedOperationException("Packet endpoints are abstract");
        synchronized (state) {
            if (closed) throw new IllegalStateException("Unix endpoint closed");
            if (fileDirectory != null) return fileDirectory.resolve("socket").toString();
            try {
                java.nio.file.Files.createDirectories(temporaryDirectory);
                fileDirectory = java.nio.file.Files.createTempDirectory(temporaryDirectory, ".md-unix-");
                Os.chmod(fileDirectory.toString(), 0700);
                String path = fileDirectory.resolve("socket").toString();
                if (path.getBytes(java.nio.charset.StandardCharsets.UTF_8).length >= 108)
                    throw new IOException("Unix endpoint path too long");
                fileSocket = new android.net.LocalSocket();
                fileSocket.bind(new android.net.LocalSocketAddress(path, android.net.LocalSocketAddress.Namespace.FILESYSTEM));
                // LocalServerSocket borrows this descriptor; fileSocket owns it until release.
                fileListener = new LocalServerSocket(fileSocket.getFileDescriptor());
                // Root may explicitly bind this socket (not its private parent) into a chroot for a guest user.
                if (clientUid == 0) Os.chmod(path, 0666);
                var selected = fileListener;
                new Thread(() -> accept(selected, clientUid == 0), "MagicDeskUnixFileAdmission").start();
                return path;
            } catch (IOException | android.system.ErrnoException | RuntimeException error) {
                closeFilesystem();
                throw new IllegalStateException("Cannot create filesystem endpoint", error);
            } catch (Error error) {
                closeFilesystem();
                throw error;
            }
        }
    }

    private void accept(LocalServerSocket selected, boolean delegatedRootSocket) {
        try {
            while (!closed) {
                // EVENT_WAIT: incoming kernel connection; owner death/close shuts down the listener.
                try (var client = selected.accept()) {
                    if (closed) break;
                    if (client.getPeerCredentials().getUid() != clientUid && !delegatedRootSocket) continue;
                    // Configure under the socket owner's SELinux identity, before handing off its FD.
                    client.setSoTimeout(ioTimeoutMillis);
                    synchronized (handoff) {
                    final long serial;
                    final java.util.concurrent.CompletableFuture<Void> receipt;
                    synchronized (state) {
                        if (closed) break;
                        serial = ++offered;
                        receipt = pending = new java.util.concurrent.CompletableFuture<>();
                    }
                    try (var descriptor = ParcelFileDescriptor.dup(client.getFileDescriptor())) {
                        receiver.accepted(serial, descriptor);
                    }
                    // EVENT_WAIT: exact Binder FD handoff acknowledgement; expiry closes admission.
                    try { receipt.get(10, java.util.concurrent.TimeUnit.SECONDS); }
                    catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException error) {
                        throw new IOException("Unix connection handoff did not complete", error);
                    }
                    }
                }
            }
        } catch (IOException | RemoteException | InterruptedException error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            if (!closed) try { receiver.failed(error.toString()); } catch (RemoteException ignored) { }
        } finally { release(); }
    }

    @Override public void acknowledge(long serial) {
        checkOwner();
        synchronized (state) {
            if (!closed && offered == serial && pending != null) pending.complete(null);
        }
    }

    @Override public void close() { checkOwner(); release(); }
    private void checkOwner() {
        if (Binder.getCallingUid() != ownerUid) throw new SecurityException("Wrong Unix endpoint owner");
    }
    public void release() {
        synchronized (state) {
            if (closed) return;
            closed = true;
            if (pending != null) pending.completeExceptionally(new IOException("Unix endpoint closed"));
        }
        try { receiver.asBinder().unlinkToDeath(died, 0); }
        finally {
            closeAbstract();
            closeFilesystem();
            retired.accept(this);
        }
    }

    private void closeAbstract() {
        closeListener(listener);
        if (packetSocket != null) try { packetSocket.close(); } catch (IOException ignored) { }
    }

    private static void closeListener(LocalServerSocket socket) {
        try { Os.shutdown(socket.getFileDescriptor(), OsConstants.SHUT_RDWR); }
        catch (android.system.ErrnoException ignored) { }
        try { socket.close(); } catch (IOException ignored) { }
    }

    private void closeFilesystem() {
        if (fileListener != null) { closeListener(fileListener); fileListener = null; }
        if (fileSocket != null) {
            try { fileSocket.close(); } catch (IOException ignored) { }
            fileSocket = null;
        }
        if (fileDirectory != null) {
            try { java.nio.file.Files.deleteIfExists(fileDirectory.resolve("socket")); java.nio.file.Files.deleteIfExists(fileDirectory); }
            catch (IOException ignored) { }
            fileDirectory = null;
        }
    }
}
