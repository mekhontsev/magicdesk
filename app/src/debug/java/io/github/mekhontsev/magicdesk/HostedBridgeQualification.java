package io.github.mekhontsev.magicdesk;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import io.github.mekhontsev.magicdesk.hosted.GuestFileBridge;
import io.github.mekhontsev.magicdesk.hosted.HostedAppearanceBridge;
import io.github.mekhontsev.magicdesk.hosted.HostedDataSource;
import io.github.mekhontsev.magicdesk.hosted.HostedFileExchange;
import io.github.mekhontsev.magicdesk.hosted.HostedNotification;
import io.github.mekhontsev.magicdesk.wayland.WaylandBroker;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;

/** Android socket close must retire the actual admission thread, not just its Java FD. */
final class HostedBridgeQualification {
    private static final String TOKEN = "1".repeat(64);
    /** The lifetime checks send no helper requests. */
    private static final HostedAppearanceBridge.Requests NO_REQUESTS = new HostedAppearanceBridge.Requests() {
        @Override public void openUri(int peer, int request, String uri) { }
        @Override public void postNotification(int peer, HostedNotification notification) { }
        @Override public void withdrawNotification(int peer, int id) { }
    };
    private interface Open { Closeable open(String name) throws Exception; }
    private interface IoOperation { void run() throws IOException; }

    static void verify(Path temporary) throws Exception {
        idle("LinuxAppearance-admission", name -> new HostedAppearanceBridge(name, TOKEN, 1, NO_REQUESTS));
        idle("GuestFiles-admission", name -> new GuestFileBridge(name, TOKEN));
        idle("WaylandBroker-admission", unused -> new WaylandBroker());
        if (android.os.Process.myUid() != 0) {
            try (var broker = new WaylandBroker()) {
                String address = broker.arguments("/unused", "/unused", android.os.Process.myUid(), "unused").get(5);
                // Each peer is synchronously refused; neither can consume the selected helper's admission.
                for (int i = 0; i < 2; i++) try (var peer = connect(address)) {
                    if (peer.getInputStream().read() != -1) throw new AssertionError("unselected peer admitted");
                }
                if (broker.ready().toCompletableFuture().isDone() || broker.ended().toCompletableFuture().isDone())
                    throw new AssertionError("unselected peer ended broker admission");
            }
        }
        String name = name();
        try (var bridge = new HostedAppearanceBridge(name, TOKEN, 1, NO_REQUESTS); var peer = connect(name)) {
            peer.getOutputStream().write(TOKEN.getBytes(StandardCharsets.US_ASCII));
            checkScheme(peer.getInputStream(), 1, "missing initial scheme");
            bridge.update(2);
            checkScheme(peer.getInputStream(), 2, "missing scheme update");
            bridge.close();
            if (peer.getInputStream().read() != -1) throw new AssertionError("appearance peer survived close");
        }
        name = name();
        try (var bridge = new GuestFileBridge(name, TOKEN)) {
            try (var unrelated = connect(name)) { rejectFilePeer(unrelated.getInputStream(), unrelated.getOutputStream()); }
            try (var peer = connect(name)) { fileRequests(bridge, peer.getInputStream(), peer.getOutputStream()); }
        }
        try (var bridge = GuestFileBridge.loopback(TOKEN)) {
            int port = Integer.parseInt(bridge.endpoint().substring(4));
            try (var unrelated = new Socket("127.0.0.1", port)) {
                unrelated.setSoTimeout(3000);
                rejectFilePeer(unrelated.getInputStream(), unrelated.getOutputStream());
            }
            try (var peer = new Socket("127.0.0.1", port)) {
                peer.setSoTimeout(3000);
                fileRequests(bridge, peer.getInputStream(), peer.getOutputStream());
            }
        }
        name = name();
        try (var bridge = new GuestFileBridge("", TOKEN); var listener = new LocalServerSocket(name);
             var peer = connect(name); var accepted = listener.accept()) {
            bridge.offer(ParcelFileDescriptor.dup(accepted.getFileDescriptor()));
            fileRequests(bridge, peer.getInputStream(), peer.getOutputStream());
        }
        Set<Thread> before = Thread.getAllStackTraces().keySet();
        name = name();
        try (var bridge = new GuestFileBridge(name, TOKEN); var peer = connect(name)) {
            peer.getOutputStream().write('1');
            var thread = inMethod(before, "GuestFiles-admission", ByteStreams.class, "readUpTo");
            bridge.close();
            IOException cancelled = mustFail(bridge::awaitReady);
            if (!(cancelled.getCause() instanceof java.util.concurrent.ExecutionException))
                throw new AssertionError("pending admission did not complete exceptionally", cancelled);
            terminated(thread);
        }
        name = name();
        var exchange = new HostedFileExchange("unused", null, name, TOKEN);
        try (var peer = connect(name)) {
            authorize(peer.getInputStream(), peer.getOutputStream());
            try (var source = HostedDataSource.bytes(new byte[] {42})) {
                peer.setFileDescriptorsForSend(new FileDescriptor[] {source.getFileDescriptor()});
                peer.getOutputStream().write(0);
                peer.setFileDescriptorsForSend(null);
            }
            try (var exported = new ParcelFileDescriptor.AutoCloseInputStream(exchange.open("file:///export"))) {
                if (exported.read() != 42 || exported.read() != -1) throw new AssertionError("lost exported descriptor");
            }
            checkRequest(peer.getInputStream(), 1, "/export");
        } finally { exchange.close(); }
        localImport(temporary, null);
        localImport(temporary, "/sharing");
    }

    private static void localImport(Path temporary, String alias) throws Exception {
        Path root = Files.createTempFile(temporary, "exchange-", ".test");
        var exchange = new HostedFileExchange(root.toString(), alias, null, null);
        try {
            mustFail(() -> exchange.importFile(HostedDataSource.bytes(new byte[0]), "retry"));
            Files.delete(root);
            try (var incomplete = HostedDataSource.bytes(new byte[] {42})) {
                android.system.Os.lseek(incomplete.getFileDescriptor(), 1, android.system.OsConstants.SEEK_SET);
                mustFail(() -> exchange.importFile(incomplete, "incomplete"));
            }
            try (var entries = Files.list(root)) {
                if (entries.findAny().isPresent()) throw new AssertionError("unpublished import survived");
            }
            String uri = exchange.importFile(HostedDataSource.bytes(new byte[] {53}), "file with space");
            try (var file = new ParcelFileDescriptor.AutoCloseInputStream(exchange.open(uri))) {
                if (file.read() != 53 || file.read() != -1) throw new AssertionError("invalid imported file");
            }
        } finally {
            exchange.close();
            if (Files.exists(root)) try (var paths = Files.walk(root)) {
                for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    private static IOException mustFail(IoOperation op) throws Exception {
        try { op.run(); } catch (IOException expected) { return expected; }
        throw new AssertionError("expected operation to fail");
    }

    private static void authorize(InputStream in, OutputStream out) throws IOException {
        out.write(TOKEN.getBytes(StandardCharsets.US_ASCII));
        if (in.read() != 0) throw new AssertionError("missing authorization receipt");
    }

    private static void rejectFilePeer(InputStream in, OutputStream out) throws IOException {
        out.write(new byte[64]);
        if (in.read() != -1) throw new AssertionError("unexpected receipt for a rejected file peer");
    }

    /** A scheme frame: kind 1, a big-endian 16-bit length of 1 and the scheme (native/linux-settings/main.c). */
    private static void checkScheme(InputStream in, int scheme, String failure) throws IOException {
        if (!java.util.Arrays.equals(ByteStreams.readUpTo(in, 4), new byte[] {1, 0, 1, (byte) scheme})) throw new AssertionError(failure);
    }

    private static void checkRequest(InputStream in, int opcode, String path) throws IOException {
        var request = new DataInputStream(in);
        var bytes = path.getBytes(StandardCharsets.UTF_8);
        if (request.readUnsignedByte() != opcode || request.readInt() != bytes.length ||
                !java.util.Arrays.equals(bytes, ByteStreams.readUpTo(request, bytes.length))) throw new AssertionError("unexpected file request");
    }

    private static void fileRequests(GuestFileBridge bridge, InputStream in, OutputStream out) throws Exception {
        authorize(in, out);
        mustFail(() -> bridge.put("file", null));
        var pipe = ParcelFileDescriptor.createPipe();
        try (var read = pipe[0]; var write = pipe[1]) {
            mustFail(() -> bridge.put("file", read));
        }
        var reply = new DataOutputStream(out);
        reply.writeByte(0); reply.writeInt(4); reply.writeBytes("/tmp");
        if (!bridge.directory().equals("/tmp")) throw new AssertionError("file helper lost after invalid source");
        checkRequest(in, 6, ".");
        bridge.close();
        if (in.read() != -1) throw new AssertionError("file peer survived close");
    }

    private static String name() { return "magicdesk-test-" + UUID.randomUUID(); }

    private static LocalSocket connect(String name) throws Exception {
        var socket = new LocalSocket();
        try {
            socket.connect(new LocalSocketAddress(name));
            socket.setSoTimeout(3000);
            return socket;
        } catch (Exception error) { socket.close(); throw error; }
    }

    private static void idle(String threadName, Open open) throws Exception {
        Set<Thread> before = Thread.getAllStackTraces().keySet();
        String name = name();
        try (var bridge = open.open(name)) {
            var thread = inMethod(before, threadName, LocalServerSocket.class, "accept");
            bridge.close();
            terminated(thread);
        }
        try (var reopened = open.open(name)) { /* Reuse after admission has terminated. */ }
    }

    private static Thread inMethod(Set<Thread> before, String threadName, Class<?> type, String method) {
        var thread = BoundedStateAwaiter.awaitUnchecked(BoundedStateAwaiter.Reason.RUNTIME_READY, 3000, 10,
                    () -> Thread.getAllStackTraces().entrySet().stream()
                            .filter(entry -> threadName.equals(entry.getKey().getName()) && !before.contains(entry.getKey()))
                            .filter(entry -> java.util.Arrays.stream(entry.getValue()).anyMatch(frame ->
                                    frame.getClassName().equals(type.getName()) && frame.getMethodName().equals(method)))
                            .map(java.util.Map.Entry::getKey).findFirst().orElse(null), java.util.Objects::nonNull);
        if (thread == null) throw new AssertionError(threadName + " did not reach " + method);
        return thread;
    }

    private static void terminated(Thread thread) throws InterruptedException {
        // EVENT_WAIT: termination of the blocked admission; timeout identifies a leaked worker.
        thread.join(3000);
        if (thread.isAlive()) throw new AssertionError(thread.getName() + " remained blocked after close");
    }

    public static void main(String[] args) {
        try {
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
            verify(Path.of(args[0]));
            System.out.println("PASS hosted socket bridge lifetime");
        } catch (Throwable error) { error.printStackTrace(); System.exit(1); }
    }
}
