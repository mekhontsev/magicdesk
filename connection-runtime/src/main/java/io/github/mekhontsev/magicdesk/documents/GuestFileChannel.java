package io.github.mekhontsev.magicdesk.documents;

import android.os.ParcelFileDescriptor;
import android.system.Os;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** One authenticated stream. A complete transaction owns the socket until its last
 * byte or SCM_RIGHTS receipt; cancellation closes it without waiting for the reader. */
public final class GuestFileChannel implements Closeable {
    private final byte[] token;
    private final Object requests = new Object();
    private Connection pending;
    private volatile Connection connection;
    private volatile boolean closed;
    private final java.util.concurrent.CompletableFuture<Void> ready = new java.util.concurrent.CompletableFuture<>();
    private final java.util.concurrent.atomic.AtomicBoolean offered = new java.util.concurrent.atomic.AtomicBoolean();

    public GuestFileChannel(String secret) throws IOException {
        token = secret.getBytes(StandardCharsets.US_ASCII);
        if (token.length != 64) throw new IOException("Invalid guest file authorization");
    }

    public boolean closed() { return closed; }
    public void failed(Throwable failure) { ready.completeExceptionally(failure); close(); }

    public void offer(ParcelFileDescriptor descriptor) {
        if (closed || connection != null || !offered.compareAndSet(false, true)) { discard(descriptor); return; }
        try {
            new Thread(() -> { try { admit(descriptor, false); } finally { offered.set(false); } }, "GuestFiles-authorization").start();
        } catch (RuntimeException | Error error) { offered.set(false); discard(descriptor); throw error; }
    }

    public boolean admit(ParcelFileDescriptor descriptor) {
        return admit(descriptor, true);
    }

    private boolean admit(ParcelFileDescriptor descriptor, boolean local) {
        if (descriptor == null) return false;
        Connection candidate;
        try { candidate = new Connection(descriptor, local); }
        catch (IOException error) { discard(descriptor); return false; }
        catch (RuntimeException | Error error) { discard(descriptor); throw error; }
        synchronized (this) {
            if (closed || pending != null || connection != null) { disconnect(candidate); return false; }
            pending = candidate;
        }
        try {
            // EVENT_WAIT: guest authorization/file reply; socket expiry rejects or disconnects the peer.
            byte[] supplied = candidate.getInputStream().readNBytes(64);
            if (!MessageDigest.isEqual(token, supplied)) return false;
            // The receipt and publication are one protocol step relative to file requests.
            synchronized (requests) {
                candidate.getOutputStream().write(0);
                synchronized (this) {
                    if (closed) return false;
                    pending = null;
                    connection = candidate;
                }
            }
            ready.complete(null);
            return true;
        } catch (IOException ignored) { return false; }
        finally {
            boolean rejected;
            synchronized (this) {
                rejected = pending == candidate;
                if (rejected) pending = null;
            }
            if (rejected) disconnect(candidate);
        }
    }

    public void awaitReady() throws IOException {
        // EVENT_WAIT: authenticated helper admission; expiry fails this attachment channel.
        try { ready.get(15, java.util.concurrent.TimeUnit.SECONDS); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IOException(error); }
        catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException error) { throw new IOException("File helper did not connect", error); }
    }

    public interface Exchange<T> { T run(Connection socket) throws IOException; }

    public <T> T exchange(Exchange<T> operation) throws IOException {
        synchronized (requests) {
            Connection socket = connection;
            if (closed || socket == null) throw new IOException("File helper is not connected");
            try { return operation.run(socket); }
            catch (Rejected error) { throw error; }
            catch (IOException | RuntimeException error) { close(); throw error; }
        }
    }

    /** The guest completed a request with an error. The stream is still synchronized. */
    public static final class Rejected extends IOException {
        public final int errno;
        public Rejected(String message) { this(message, 0); }
        public Rejected(String message, int errno) { super(message); this.errno = errno; }
    }

    private static void discard(ParcelFileDescriptor fd) {
        if (fd != null) try { fd.close(); } catch (IOException ignored) { }
    }

    @Override public void close() {
        Connection authorizing, active;
        synchronized (this) {
            if (closed) return;
            closed = true;
            authorizing = pending; pending = null;
            active = connection; connection = null;
        }
        ready.completeExceptionally(new IOException("File exchange closed"));
        disconnect(authorizing);
        disconnect(active);
    }

    private static void disconnect(Connection socket) {
        if (socket == null) return;
        try { socket.close(); } catch (IOException ignored) { }
    }

    /** Owns an admitted FD through public android.system APIs (also available on API 34). */
    public static final class Connection implements Closeable {
        // Linux UAPI constants omitted from the public OsConstants surface.
        private static final int MSG_CMSG_CLOEXEC = 0x40000000, SCM_RIGHTS = 1;
        final ParcelFileDescriptor descriptor;
        final java.io.InputStream input;
        final java.io.OutputStream output;
        Connection(ParcelFileDescriptor descriptor, boolean local) throws IOException {
            this.descriptor = descriptor;
            if (local) try {
                var timeout = android.system.StructTimeval.fromMillis(10_000);
                Os.setsockoptTimeval(descriptor.getFileDescriptor(), android.system.OsConstants.SOL_SOCKET, android.system.OsConstants.SO_RCVTIMEO, timeout);
                Os.setsockoptTimeval(descriptor.getFileDescriptor(), android.system.OsConstants.SOL_SOCKET, android.system.OsConstants.SO_SNDTIMEO, timeout);
            } catch (android.system.ErrnoException error) { throw new IOException(error); }
            input = new java.io.InputStream() {
                @Override public int read() throws IOException { byte[] b = new byte[1]; return read(b, 0, 1) == -1 ? -1 : b[0] & 255; }
                @Override public int read(byte[] b, int offset, int count) throws IOException {
                    if (count == 0) return 0;
                    try { int n = Os.read(descriptor.getFileDescriptor(), b, offset, count); return n == 0 ? -1 : n; }
                    catch (android.system.ErrnoException error) { throw new IOException(error); }
                }
            };
            output = new java.io.OutputStream() {
                @Override public void write(int b) throws IOException { write(new byte[] {(byte)b}); }
                @Override public void write(byte[] b, int offset, int count) throws IOException {
                    try { while (count > 0) { int n = Os.write(descriptor.getFileDescriptor(), b, offset, count); if (n == 0) throw new IOException("Socket write made no progress"); offset += n; count -= n; } }
                    catch (android.system.ErrnoException error) { throw new IOException(error); }
                }
            };
        }
        public java.io.InputStream getInputStream() { return input; }
        public java.io.OutputStream getOutputStream() { return output; }
        public ParcelFileDescriptor receiveFile() throws IOException {
            var reply = receive();
            if (reply.status == 0 && reply.descriptors.length == 1) return reply.descriptors[0];
            for (var fd : reply.descriptors) discard(fd);
            if (reply.status > 0) throw new Rejected("Guest cannot open file (errno " + reply.status + ")", reply.status);
            throw new IOException("Expected one guest file descriptor");
        }
        private record Reply(int status, ParcelFileDescriptor[] descriptors) { }
        private Reply receive() throws IOException {
            var data = java.nio.ByteBuffer.allocate(1);
            var message = new android.system.StructMsghdr(null, new java.nio.ByteBuffer[] {data}, null, 0);
            var fds = new java.util.ArrayList<ParcelFileDescriptor>();
            try {
                int count = Os.recvmsg(descriptor.getFileDescriptor(), message, MSG_CMSG_CLOEXEC);
                if (message.msg_control != null) for (var control : message.msg_control) {
                    if (control.cmsg_level != android.system.OsConstants.SOL_SOCKET || control.cmsg_type != SCM_RIGHTS) continue;
                    var bytes = java.nio.ByteBuffer.wrap(control.cmsg_data).order(java.nio.ByteOrder.nativeOrder());
                    while (bytes.remaining() >= 4) fds.add(ParcelFileDescriptor.adoptFd(bytes.getInt()));
                }
                if ((message.msg_flags & android.system.OsConstants.MSG_CTRUNC) != 0) throw new IOException("Truncated guest file descriptors");
                return new Reply(count == 1 ? data.get(0) & 255 : -1, fds.toArray(ParcelFileDescriptor[]::new));
            } catch (android.system.ErrnoException | IOException | RuntimeException error) {
                for (var fd : fds) discard(fd);
                throw new IOException("Cannot receive guest file descriptor", error);
            }
        }
        @Override public void close() throws IOException {
            try { Os.shutdown(descriptor.getFileDescriptor(), android.system.OsConstants.SHUT_RDWR); }
            catch (android.system.ErrnoException ignored) { }
            descriptor.close();
        }
    }
}
