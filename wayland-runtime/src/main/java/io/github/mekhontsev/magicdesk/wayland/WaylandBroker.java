package io.github.mekhontsev.magicdesk.wayland;

import io.github.mekhontsev.magicdesk.ByteStreams;
import io.github.mekhontsev.magicdesk.FutureResults;
import io.github.mekhontsev.magicdesk.Hex;

import io.github.mekhontsev.magicdesk.hosted.HostedUnixListener;
import android.net.LocalSocket;
import android.os.Handler;
import android.os.Looper;
import android.system.Os;
import android.system.OsConstants;
import java.io.Closeable;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** App-owned readiness/lifetime channel; the captured root executor owns the native process. */
public final class WaylandBroker implements Closeable {
    private final HostedUnixListener listener;
    private final String endpoint = "magicdesk-wayland-" + UUID.randomUUID();
    private final byte[] token = new byte[32];
    private final CompletableFuture<String> ready = new CompletableFuture<>();
    private final CompletableFuture<Void> ended = new CompletableFuture<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable deadline = () -> finish(new IOException("Wayland broker admission deadline expired"), true);
    private LocalSocket connection;
    private boolean admitted, closed;

    public WaylandBroker() throws IOException {
        new SecureRandom().nextBytes(token);
        listener = new HostedUnixListener(endpoint);
        try {
            // EVENT_WAIT: authenticated broker connection and actual buffer receipt; expiry cancels startup.
            if (!handler.postDelayed(deadline, 10_000)) throw new IOException("Wayland broker looper unavailable");
            new Thread(this::accept, "WaylandBroker-admission").start();
        } catch (IOException | RuntimeException | Error failure) { finish(failure); throw failure; }
    }

    public List<String> arguments(String helper, String socket, int serverUid, String bufferLabel) {
        if (serverUid <= 0 || helper == null || !helper.startsWith("/") || socket == null || !socket.startsWith("/")
                || bufferLabel == null || bufferLabel.isBlank() || bufferLabel.length() >= 512)
            throw new IllegalArgumentException("Missing Wayland broker endpoint identity");
        return List.of(helper, "--broker", socket, Integer.toString(serverUid), bufferLabel,
                endpoint, Hex.encode(token));
    }

    public CompletionStage<String> ready() { return FutureResults.view(ready); }
    public CompletionStage<Void> ended() { return FutureResults.view(ended); }

    private void accept() {
        try {
            for (;;) {
                LocalSocket candidate = listener.accept();
                synchronized (this) {
                    if (closed) { candidate.close(); return; }
                    connection = candidate;
                }
                if (!authorize(candidate)) {
                    synchronized (this) {
                        if (closed) return;
                        connection = null;
                    }
                    disconnect(candidate);
                    continue;
                }
                String name = readEndpoint(candidate);
                candidate.getOutputStream().write(0);
                candidate.setSoTimeout(0);
                synchronized (this) {
                    if (closed) return;
                    admitted = true;
                }
                handler.removeCallbacks(deadline);
                listener.close();
                ready.complete(name);
                // EVENT_WAIT: retained owner channel; EOF is broker loss, explicit close cancels the read.
                candidate.getInputStream().read();
                throw new IOException("Wayland root broker disconnected");
            }
        } catch (Exception failure) { finish(failure); }
    }

    private boolean authorize(LocalSocket candidate) throws IOException, android.system.ErrnoException {
        FileDescriptor[] descriptors = null;
        try {
            try {
                if (candidate.getPeerCredentials().getUid() != 0) return false;
                // EVENT_WAIT: complete startup proof; expiry rejects this candidate.
                candidate.setSoTimeout(10_000);
                var input = candidate.getInputStream();
                byte[] expected = Hex.encode(token).getBytes(StandardCharsets.US_ASCII);
                int first = input.read();
                descriptors = candidate.getAncillaryFileDescriptors();
                if (first < 0) return false;
                byte[] received = new byte[expected.length];
                received[0] = (byte)first;
                if (ByteStreams.readUpTo(input, received, 1, received.length - 1) != received.length - 1
                        || !MessageDigest.isEqual(received, expected)) return false;
            } catch (IOException rejected) {
                return false;
            }
            // From here on a failure is the selected helper's startup failure, not an unrelated peer.
            if (descriptors == null || descriptors.length != 1)
                throw new IOException("Invalid Wayland broker memory descriptor");
            byte[] probe = new byte[4];
            if (Os.pread(descriptors[0], probe, 0, probe.length, 0) != probe.length
                    || !java.util.Arrays.equals(probe, new byte[]{'M', 'D', 'W', 'B'}))
                throw new IOException("Wayland guest shared-memory admission failed");
            long mapped = Os.mmap(0, probe.length, OsConstants.PROT_READ | OsConstants.PROT_WRITE,
                    OsConstants.MAP_SHARED, descriptors[0], 0);
            Os.munmap(mapped, probe.length);
            return true;
        } finally {
            if (descriptors != null) for (FileDescriptor fd : descriptors) {
                try { Os.close(fd); } catch (android.system.ErrnoException ignored) { }
            }
        }
    }

    private static String readEndpoint(LocalSocket socket) throws IOException {
        StringBuilder name = new StringBuilder();
        var input = socket.getInputStream();
        for (int n = 0; n < 32; ++n) {
            int value = input.read();
            if (value == '\n') break;
            if (value < 0 || value > 127 || n == 31) throw new IOException("Invalid Wayland broker endpoint");
            name.append((char)value);
        }
        if (!name.toString().matches("wayland-[0-9]+")) throw new IOException("Invalid Wayland broker socket");
        return name.toString();
    }

    private void finish(Throwable failure) { finish(failure, false); }

    private void finish(Throwable failure, boolean admissionOnly) {
        LocalSocket socket;
        synchronized (this) {
            if (closed || admissionOnly && admitted) return;
            closed = true; socket = connection; connection = null;
        }
        handler.removeCallbacks(deadline);
        listener.close();
        if (socket != null) disconnect(socket);
        ready.completeExceptionally(failure);
        ended.completeExceptionally(failure);
    }

    private static void disconnect(LocalSocket socket) {
        try { socket.shutdownInput(); } catch (IOException ignored) { }
        try { socket.shutdownOutput(); } catch (IOException ignored) { }
        try { socket.close(); } catch (IOException ignored) { }
    }

    @Override public void close() { finish(new IOException("Wayland broker closed")); }
}
