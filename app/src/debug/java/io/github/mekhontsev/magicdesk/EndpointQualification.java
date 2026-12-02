package io.github.mekhontsev.magicdesk;

import android.os.Binder;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

final class EndpointQualification {
    private static final IUnixConnectionReceiver RECEIVER = new IUnixConnectionReceiver.Stub() {
        @Override public void accepted(long serial, ParcelFileDescriptor fd) { throw new AssertionError("unexpected client"); }
        @Override public void failed(String message) { throw new AssertionError(message); }
    };

    private static IUnixEndpoint open(UnixEndpointBroker broker) {
        return broker.open("magicdesk-" + UUID.randomUUID(), Process.myUid(), 0, RECEIVER);
    }

    static void verify(Path temporary) throws Exception {
        var ended = new AtomicInteger();
        var broker = new UnixEndpointBroker(Process.myUid(), temporary, ended::incrementAndGet);
        broker.retain(new Binder());
        try {
            var live = new IUnixEndpoint[64];
            for (int i = 0; i < live.length; i++) live[i] = open(broker);
            try { open(broker); throw new AssertionError("allowed 65 live endpoints"); }
            catch (IllegalStateException expected) {
                if (!"Too many connection endpoints".equals(expected.getMessage())) throw expected;
            }
            live[0].close();
            for (int i = 0; i <= live.length; i++) open(broker).close();
            for (var endpoint : live) endpoint.close();
        } finally { broker.release(); }
        broker.release();
        if (ended.get() != 1) throw new AssertionError("broker released more than once");
        verifyFileSocket(temporary);
        verifyEarlyHandoff();
    }

    private static Set<String> sockets() throws Exception {
        var result = new HashSet<String>();
        try (var fds = Files.newDirectoryStream(Path.of("/proc/self/fd"))) {
            for (var fd : fds) {
                try {
                    var target = Files.readSymbolicLink(fd).toString();
                    if (target.startsWith("socket:[")) result.add(target);
                } catch (java.nio.file.NoSuchFileException ignored) { }
            }
        }
        return result;
    }

    private static void verifyFileSocket(Path temporary) throws Exception {
        var broker = new UnixEndpointBroker(Process.myUid(), temporary, () -> { });
        broker.retain(new Binder());
        var received = new java.util.concurrent.CompletableFuture<Integer>();
        try (var endpoint = new ExecutorSocketEndpoint(Process.myUid(), 0, broker::open,
                fd -> received.complete(readByte(fd)), received::completeExceptionally)) {
            var before = sockets();
            Path path = Path.of(endpoint.filesystemPath());
            var allocated = sockets();
            allocated.removeAll(before);
            if (allocated.size() != 1) throw new AssertionError("filesystem sockets: " + allocated);
            try (var client = new android.net.LocalSocket()) {
                client.connect(new android.net.LocalSocketAddress(path.toString(), android.net.LocalSocketAddress.Namespace.FILESYSTEM));
                client.getOutputStream().write(42);
                // EVENT_WAIT: actual executor FD handoff; expiry fails the transport check.
                if (received.get(5, java.util.concurrent.TimeUnit.SECONDS) != 42) throw new AssertionError("invalid socket data");
            }
            endpoint.close();
            if (Files.exists(path.getParent()) || !java.util.Collections.disjoint(allocated, sockets()))
                throw new AssertionError("filesystem socket survived endpoint close: " + allocated);
        } finally { broker.release(); }
    }

    private static void verifyEarlyHandoff() throws Exception {
        var closed = new AtomicInteger();
        var acknowledged = new AtomicInteger();
        var owner = new IUnixEndpoint.Stub() {
            @Override public String filesystemPath() { throw new AssertionError(); }
            @Override public void acknowledge(long serial) { acknowledged.set(Math.toIntExact(serial)); }
            @Override public void close() { closed.incrementAndGet(); }
        };
        var receiver = new java.util.concurrent.atomic.AtomicReference<IUnixConnectionReceiver>();
        var notified = new AtomicInteger();
        try (var endpoint = new ExecutorSocketEndpoint(Process.myUid(), 0, (name, uid, timeout, sink) -> {
            receiver.set(sink);
            var pipe = ParcelFileDescriptor.createPipe();
            try (var read = pipe[0]; var write = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                write.write(42);
                sink.accepted(7, read);
            }
            return owner;
        }, fd -> {
            if (readByte(fd) != 42) throw new AssertionError("invalid early handoff");
        }, error -> {
            notified.incrementAndGet();
            throw new IllegalStateException("test observer");
        })) {
            if (acknowledged.get() != 7) throw new AssertionError("early handoff not acknowledged");
            try { receiver.get().failed("first"); throw new AssertionError("observer not called"); }
            catch (IllegalStateException error) { if (!"test observer".equals(error.getMessage())) throw error; }
            receiver.get().failed("second");
            if (closed.get() != 1 || notified.get() != 1) throw new AssertionError("non-exclusive retirement");
        }
    }

    private static int readByte(ParcelFileDescriptor fd) throws java.io.IOException {
        byte[] value = new byte[1];
        try { return android.system.Os.read(fd.getFileDescriptor(), value, 0, 1) == 1 ? value[0] & 255 : -1; }
        catch (android.system.ErrnoException error) { throw new java.io.IOException(error); }
    }

    public static void main(String[] args) {
        try { verify(Path.of(args[0])); System.out.println("PASS endpoint lifetime"); }
        catch (Throwable error) { error.printStackTrace(); System.exit(1); }
    }
}
