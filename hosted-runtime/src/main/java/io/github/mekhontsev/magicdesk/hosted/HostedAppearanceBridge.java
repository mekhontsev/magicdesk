package io.github.mekhontsev.magicdesk.hosted;

import android.net.LocalSocket;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.concurrent.ArrayBlockingQueue;

/** Read-only preferences in the executor namespace. No guest configuration or graphics ownership. */
public final class HostedAppearanceBridge implements Closeable {
    private static final int MAX_PEERS = 16;
    private final HostedUnixListener listener;
    private final byte[] token;
    private final ArrayList<Peer> peers = new ArrayList<>();
    private volatile boolean closed;
    private int scheme;

    public static HostedAppearanceBridge fromEnvironment() {
        String endpoint = System.getenv("MAGICDESK_APPEARANCE_SOCKET");
        try { return endpoint == null ? null : new HostedAppearanceBridge(endpoint,
                System.getenv("MAGICDESK_APPEARANCE_TOKEN"),
                Integer.parseInt(System.getenv("MAGICDESK_COLOR_SCHEME"))); }
        catch (IOException | RuntimeException error) {
            android.util.Log.w("LinuxAppearance", "Settings bridge unavailable", error);
            return null;
        }
    }

    public HostedAppearanceBridge(String endpoint, String secret, int initial) throws IOException {
        scheme = HostedColorScheme.require(initial);
        if (secret == null || !secret.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Invalid appearance authorization");
        token = secret.getBytes(StandardCharsets.US_ASCII);
        listener = new HostedUnixListener(endpoint);
        try { new Thread(this::accept, "LinuxAppearance-admission").start(); }
        catch (RuntimeException | Error failure) { listener.close(); throw failure; }
    }

    public synchronized void update(int value) {
        HostedColorScheme.require(value);
        if (closed || scheme == value) return;
        scheme = value;
        for (Peer peer : peers) peer.offer(value);
    }

    private void accept() {
        try {
            while (!closed) {
                LocalSocket candidate = listener.accept();
                try { admit(candidate); }
                catch (IOException | RuntimeException error) {
                    if (!closed) android.util.Log.w("LinuxAppearance", "Settings peer unavailable", error);
                }
            }
        } catch (IOException error) {
            if (!closed) android.util.Log.w("LinuxAppearance", "Settings listener ended", error);
        } finally { listener.close(); }
    }

    private synchronized void admit(LocalSocket socket) throws IOException {
        if (closed || peers.size() >= MAX_PEERS) { socket.close(); return; }
        Peer peer = null;
        try {
            peer = new Peer(socket);
            peers.add(peer);
            peer.offer(scheme);
            peer.worker.start();
        } catch (RuntimeException | Error failure) {
            peers.remove(peer);
            try { socket.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private final class Peer implements Runnable {
        final LocalSocket socket;
        final ArrayBlockingQueue<Integer> pending = new ArrayBlockingQueue<>(1);
        final Thread worker = new Thread(this, "LinuxAppearance-peer");
        private boolean stopped;
        Peer(LocalSocket socket) { this.socket = socket; }
        void offer(int value) { pending.poll(); pending.offer(value); }
        @Override public void run() {
            try {
                // EVENT_WAIT: helper authorization and socket writes; expiry drops only this peer.
                socket.setSoTimeout(5_000);
                if (!MessageDigest.isEqual(token, socket.getInputStream().readNBytes(token.length))) return;
                socket.setSoTimeout(0);
                android.system.Os.setsockoptTimeval(socket.getFileDescriptor(), android.system.OsConstants.SOL_SOCKET,
                        android.system.OsConstants.SO_SNDTIMEO, android.system.StructTimeval.fromMillis(5_000));
                new Thread(() -> {
                    // EVENT_WAIT: helper/bus closure; release an idle subscription without polling.
                    try { socket.getInputStream().read(); } catch (IOException ignored) { }
                    finally { stop(); }
                }, "LinuxAppearance-lifetime").start();
                while (!closed) {
                    // EVENT_WAIT: a changed preference or session close; no periodic work.
                    int value = pending.take();
                    socket.getOutputStream().write(value);
                }
            } catch (IOException | android.system.ErrnoException ignored) {
                // The Linux bus/helper can end independently of its retained graphical server.
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            finally {
                stop();
                synchronized (HostedAppearanceBridge.this) { peers.remove(this); }
            }
        }
        synchronized void stop() {
            if (stopped) return;
            stopped = true;
            if (Thread.currentThread() != worker) worker.interrupt();
            try { socket.shutdownInput(); } catch (IOException ignored) { }
            try { socket.shutdownOutput(); } catch (IOException ignored) { }
            try { socket.close(); } catch (IOException ignored) { }
        }
    }

    @Override public void close() {
        ArrayList<Peer> closing;
        synchronized (this) { if (closed) return; closed = true; closing = new ArrayList<>(peers); }
        listener.close();
        for (Peer peer : closing) peer.stop();
    }
}
