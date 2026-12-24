package io.github.mekhontsev.magicdesk;

import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;

/** One executor admission and one event channel per launch. No guest data crosses it. */
final class DeviceProvider implements Closeable {
    interface Device { void open(boolean readOnly, Reply reply) throws IOException; }
    interface Reply { void send(int fd, int error) throws IOException; }

    private static final int ADD=1, REMOVE=2, READY=3, RESULT=4, OPEN_RW=5, OPEN_RO=6;
    private record Node(String key, Device device) { }

    private final Closeable subscription;
    private final Map<String, Node> selected = new LinkedHashMap<>();
    private ParcelFileDescriptor wake;
    private boolean closed, pending;

    DeviceProvider(Closeable subscription) { this.subscription = subscription; }

    synchronized void update(String key, Device device) {
        if (closed) return;
        if (device == null) {
            if (selected.remove(key) == null) return;
        } else if (selected.putIfAbsent(key, new Node(key, device)) != null) return;
        // One outstanding byte at most. The map, not the pipe, owns changes.
        if (wake == null || pending) return;
        pending = true;
        try { Os.write(wake.getFileDescriptor(), new byte[]{1}, 0, 1); }
        catch (IOException | ErrnoException error) { close(); }
    }

    void serveClient(ParcelFileDescriptor offered) throws IOException {
        var socket = ParcelFileDescriptor.dup(offered.getFileDescriptor());
        try {
            new Thread(() -> {
                try (socket) { serve(socket); }
                catch (IOException | ErrnoException error) {
                    synchronized (this) {
                        if (!closed) android.util.Log.w("DeviceProvider", "Device connection ended", error);
                    }
                } finally { close(); }
            }, "Linux-DeviceProvider").start();
        } catch (RuntimeException | Error failure) {
            socket.close();
            throw failure;
        }
    }

    private synchronized boolean current(Node node) {
        return !closed && node != null && selected.get(node.key()) == node;
    }

    private void serve(ParcelFileDescriptor socket) throws IOException, ErrnoException {
        System.loadLibrary("magicdesk_descriptors");
        var pipe = ParcelFileDescriptor.createPipe();
        try (var changes = pipe[0]; var signal = pipe[1]) {
            synchronized (this) { wake = signal; }
            var peer = new StructPollfd();
            peer.fd = socket.getFileDescriptor();
            peer.events = (short)OsConstants.POLLIN;
            var watch = new StructPollfd();
            watch.fd = changes.getFileDescriptor();
            watch.events = (short)OsConstants.POLLIN;
            var events = new StructPollfd[]{peer, watch};
            var request = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN);
            var live = new LinkedHashMap<Integer, Node>();
            int channel = socket.getFd();
            int last = 0;
            boolean initial = true;
            for (;;) {
                if (initial || watch.revents != 0) {
                    Map<String, Node> snapshot;
                    synchronized (this) {
                        if (closed) return;
                        if (pending) Os.read(watch.fd, new byte[1], 0, 1);
                        pending = false;
                        snapshot = new LinkedHashMap<>(selected);
                    }
                    for (var it = live.entrySet().iterator(); it.hasNext();) {
                        var entry = it.next();
                        Node node = entry.getValue();
                        if (snapshot.get(node.key()) == node) snapshot.remove(node.key());
                        else {
                            sendFrame(channel, REMOVE, entry.getKey(), -1);
                            it.remove();
                        }
                    }
                    for (Node node : snapshot.values()) {
                        int id = Math.incrementExact(last);
                        last = id;
                        node.device().open(false, (fd, error) -> {
                            if (error != 0 || !current(node)) return;
                            sendFrame(channel, ADD, id, fd);
                            live.put(id, node);
                        });
                    }
                    if (initial) sendFrame(channel, READY, 0, -1);
                    initial = false;
                }
                // EVENT_WAIT: executor request, device set changed, or owner shutdown.
                try { Os.poll(events, -1); }
                catch (ErrnoException error) {
                    if (error.errno == OsConstants.EINTR) continue;
                    throw error;
                }
                if (peer.revents == 0) continue;
                int count = Os.read(peer.fd, request.array(), request.position(), request.remaining());
                if (count <= 0) return;
                request.position(request.position() + count);
                if (request.hasRemaining()) continue;
                request.flip();
                int op = request.get();
                Node node = live.get(request.getInt());
                request.clear();
                if (op != OPEN_RW && op != OPEN_RO) return;
                if (!current(node)) sendFrame(channel, RESULT, OsConstants.ENODEV, -1);
                else node.device().open(op == OPEN_RO, (fd, error) -> {
                    if (!current(node)) sendFrame(channel, RESULT, OsConstants.ENODEV, -1);
                    else sendFrame(channel, RESULT, error, fd);
                });
            }
        } finally {
            synchronized (this) { wake = null; }
        }
    }

    private static native void sendFrame(int socket, int op, int value, int file) throws IOException;

    @Override public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            // Wake the reader through our own pipe; it closes its socket after the last send.
            if (wake != null) try { wake.close(); } catch (IOException ignored) { }
        }
        try { subscription.close(); } catch (IOException ignored) { }
    }
}
