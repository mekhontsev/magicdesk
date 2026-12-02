package io.github.mekhontsev.magicdesk;

import android.os.Binder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Captured executor admission shared by protocol servers; no graphics or protocol proxy. */
public final class ExecutorSocketEndpoint implements Closeable {
    public interface Sink { void accept(ParcelFileDescriptor socket) throws RemoteException, IOException; }
    public interface Factory { IUnixEndpoint open(String name, int uid, int timeout, IUnixConnectionReceiver receiver) throws IOException, RemoteException; }
    public final String name;
    private final CompletableFuture<IUnixEndpoint> endpoint = new CompletableFuture<>();
    private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();
    private final android.os.IBinder.DeathRecipient died;

    public ExecutorSocketEndpoint(int uid, int ioTimeoutMillis, Factory factory, Sink sink, Consumer<Throwable> failure) throws IOException {
        byte[] nonce = new byte[32]; new java.security.SecureRandom().nextBytes(nonce);
        name = "magicdesk-" + java.util.HexFormat.of().formatHex(nonce);
        died = () -> fail(new IOException("Unix endpoint service died"), failure);
        var receiver = new IUnixConnectionReceiver.Stub() {
            @Override public void accepted(long serial, ParcelFileDescriptor socket) {
                if (Binder.getCallingUid() != uid) {
                    discard(socket);
                    throw new SecurityException("Wrong socket admission identity");
                }
                // An in-process Binder call lends its FD only until accepted() returns.
                final ParcelFileDescriptor offered;
                if (endpoint.isDone()) offered = socket;
                else try (socket) { offered = ParcelFileDescriptor.dup(socket.getFileDescriptor()); }
                catch (IOException error) { fail(error, failure); return; }
                endpoint.whenComplete((owner, error) -> {
                    try (offered) {
                        if (error != null || closed.get()) return;
                        sink.accept(offered);
                        owner.acknowledge(serial);
                    } catch (IOException | RemoteException | RuntimeException problem) {
                        fail(problem, failure);
                    }
                });
            }
            @Override public void failed(String message) {
                if (Binder.getCallingUid() != uid) throw new SecurityException("Wrong endpoint identity");
                fail(new IOException(message), failure);
            }
        };
        IUnixEndpoint owner = null;
        try {
            owner = factory.open(name, uid, ioTimeoutMillis, receiver);
            owner.asBinder().linkToDeath(died, 0);
            endpoint.complete(owner);
        } catch (IOException | RemoteException | RuntimeException error) {
            endpoint.completeExceptionally(error);
            if (owner != null) try { owner.close(); } catch (RemoteException ignored) { }
            throw new IOException("Cannot open executor socket endpoint", error);
        }
        if (closed.get()) throw new IOException("Executor socket endpoint closed during startup");
    }

    String filesystemPath() throws IOException {
        try { return endpoint.join().filesystemPath(); }
        catch (RemoteException | RuntimeException error) { throw new IOException("Cannot expose Unix endpoint", error); }
    }

    private void fail(Throwable problem, Consumer<Throwable> failure) {
        if (retire()) failure.accept(problem);
    }

    @Override public void close() { retire(); }

    private boolean retire() {
        if (!closed.compareAndSet(false, true)) return false;
        endpoint.thenAccept(owner -> {
            try { owner.asBinder().unlinkToDeath(died, 0); }
            finally { try { owner.close(); } catch (RemoteException ignored) { } }
        });
        return true;
    }

    private static void discard(ParcelFileDescriptor socket) {
        if (socket != null) try { socket.close(); } catch (IOException ignored) { }
    }
}
