package io.github.mekhontsev.magicdesk.documents;

import io.github.mekhontsev.magicdesk.Hex;

import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import io.github.mekhontsev.magicdesk.ExecutorSocketEndpoint;
import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One serial command stream per publication, never one Linux process per document.
 * The provider may revoke a root while a Binder thread is waiting for its helper. */
final class LinuxShareSession implements Closeable {
    interface Operation<T> { T run(LinuxTree tree) throws IOException; }
    interface Executor { LinuxFileExecutor select(String scope) throws IOException; }

    private static final ScheduledThreadPoolExecutor IDLE = new ScheduledThreadPoolExecutor(1,
            r -> new Thread(r, "LinuxFiles-idle"));
    static {
        IDLE.setRemoveOnCancelPolicy(true);
        IDLE.setKeepAliveTime(30, TimeUnit.SECONDS);
        IDLE.allowCoreThreadTimeOut(true);
    }

    final LinuxShare share;
    private volatile GuestFileChannel channel;
    private LinuxFileAccess.Helper helper;
    private Closeable command;
    private LinuxTree tree;
    private ScheduledFuture<?> idle;
    private volatile boolean revoked;
    private long generation;

    LinuxShareSession(LinuxShare share) { this.share = share; }

    synchronized <T> T use(Executor executor, CancellationSignal cancellation,
                           Operation<T> operation) throws IOException {
        if (revoked) throw new IOException("Folder is no longer shared");
        if (cancellation != null) cancellation.throwIfCanceled();
        if (idle != null) idle.cancel(false);
        long lease = ++generation;
        try {
            boolean start = channel == null || channel.closed() || !helper.resume();
            String secret = null;
            if (start) {
                disconnect();
                byte[] nonce = new byte[32];
                new java.security.SecureRandom().nextBytes(nonce);
                secret = Hex.encode(nonce);
                channel = new GuestFileChannel(secret);
            }
            if (revoked) throw new IOException("Folder is no longer shared");
            if (cancellation != null) cancellation.setOnCancelListener(channel::close);
            if (start) connect(executor.select(share.scope()), secret);
            if (cancellation != null) cancellation.throwIfCanceled();
            return operation.run(tree);
        } catch (IOException e) {
            if (cancellation != null) cancellation.throwIfCanceled();
            throw e;
        } finally {
            if (cancellation != null) cancellation.setOnCancelListener(null);
            if (helper != null) helper.idle();
            if (tree == null || channel.closed()) disconnect();
            else idle = IDLE.schedule(() -> expire(lease), 15, TimeUnit.SECONDS);
        }
    }

    private void connect(LinuxFileExecutor executor, String secret) throws IOException {
        var current = channel;
        try (var endpoint = new ExecutorSocketEndpoint(executor.uid(), 10000, executor.endpoints(),
                socket -> current.offer(ParcelFileDescriptor.dup(socket.getFileDescriptor())), current::failed)) {
            var registered = LinuxFileAccess.start(share.scope(), current::close);
            helper = registered;
            try {
                command = executor.launcher().start(executor.arguments(share, endpoint.name, secret), () -> {
                    registered.exited();
                    current.close();
                });
            } catch (IOException | RuntimeException | Error failure) {
                registered.exited();
                throw failure;
            }
            var candidate = new LinuxTree(current);
            if (share.inode() != 0 && candidate.root.inode() != share.inode())
                throw new IOException("The shared Linux folder was replaced");
            tree = candidate;
        }
    }

    private synchronized void expire(long lease) {
        if (generation == lease) disconnect();
    }

    private void disconnect() {
        if (channel != null) channel.close();
        if (command != null) try { command.close(); } catch (IOException ignored) { }
        command = null;
        helper = null;
        channel = null;
        tree = null;
    }

    @Override public void close() {
        revoked = true;
        var current = channel;
        if (current != null) current.close();
        synchronized (this) {
            if (idle != null) idle.cancel(false);
            disconnect();
        }
    }
}
