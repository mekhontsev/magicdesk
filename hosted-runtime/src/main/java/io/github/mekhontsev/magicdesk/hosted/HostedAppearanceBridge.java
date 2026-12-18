package io.github.mekhontsev.magicdesk.hosted;

import io.github.mekhontsev.magicdesk.ByteStreams;

import android.net.LocalSocket;
import android.os.ParcelFileDescriptor;
import io.github.mekhontsev.magicdesk.ExecutorSocketChannel;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Preferences for, and requests from, the Linux settings helpers in the executor namespace.
 * The server forwards notifications and OpenURI addresses to its host and returns the
 * host's notification events and dispatch results; it does not open Android content itself
 * or own guest configuration.
 *
 * <p>Both directions use frames of a kind byte, a big-endian 16-bit length and a payload
 * (see native/linux-settings/main.c).
 */
public final class HostedAppearanceBridge implements Closeable {
    /** Requests of one helper, delivered in order on that helper's reader thread. */
    public interface Requests {
        /**
         * An OpenURI address from helper {@code peer}. The host validates it again and must
         * answer through {@link #uriOpened} whether Android dispatched it.
         */
        void openUri(int peer, int request, String uri);
        void postNotification(int peer, HostedNotification notification);
        /** The application withdrew its notification. */
        void withdrawNotification(int peer, int id);
        default void trayItem(int peer, HostedTrayItem item) { }
        default void trayRemoved(int peer, int id) { }
        default void trayMenu(int peer, HostedTrayMenu menu) { }
        default void trayPeerClosed(int peer) { }
        /** The notification name or helper was lost; its notifications no longer receive actions. */
        default void peerClosed(int peer) { }
    }

    private static final int MAX_PEERS = 16;
    /** Helper to host. */
    static final int NOTIFY = 2, WITHDRAW = 3, NOTIFICATIONS_ENDED = 4, OPEN_URI = 5, TRAY_ITEM = 6, TRAY_REMOVED = 7, TRAY_MENU = 8;
    /** Host to helper. */
    static final int SCHEME = 1, ACTION = 2, CLOSED = 3, URI_RESULT = 4, TRAY_ACTION = 5, TRAY_MENU_SHOWN = 6, TRAY_MENU_EVENT = 7;
    /** Matches the helper's MD_URI_LIMIT. */
    static final int MAX_URI_BYTES = 8192;
    /** Matches the helper's MD_NOTIFY_FRAME_BYTES. */
    static final int MAX_NOTIFICATION_BYTES = 8192;
    /** Frames waiting for one helper; a helper that stops reading cannot hold more. */
    private static final int MAX_PENDING = 64;
    private final HostedUnixListener listener;
    private final byte[] token;
    private final Requests requests;
    private final ArrayList<Peer> peers = new ArrayList<>();
    private volatile boolean closed;
    private int scheme, nextPeer;

    public static HostedAppearanceBridge fromEnvironment(Requests requests) {
        String endpoint = System.getenv("MAGICDESK_APPEARANCE_SOCKET");
        try { return endpoint == null ? null : new HostedAppearanceBridge(endpoint,
                System.getenv("MAGICDESK_APPEARANCE_TOKEN"),
                Integer.parseInt(System.getenv("MAGICDESK_COLOR_SCHEME")), requests); }
        catch (IOException | RuntimeException error) {
            android.util.Log.w("LinuxAppearance", "Settings bridge unavailable", error);
            return null;
        }
    }

    public HostedAppearanceBridge(String endpoint, String secret, int initial, Requests requests)
            throws IOException {
        scheme = HostedColorScheme.require(initial);
        if (secret == null || !secret.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Invalid appearance authorization");
        token = secret.getBytes(StandardCharsets.US_ASCII);
        this.requests = java.util.Objects.requireNonNull(requests);
        listener = endpoint.isEmpty() ? null : new HostedUnixListener(endpoint);
        if (listener != null) {
            try { new Thread(this::accept, "LinuxAppearance-admission").start(); }
            catch (RuntimeException | Error failure) { listener.close(); throw failure; }
        }
    }

    /**
     * Reads helper frames until the helper closes. A malformed or unknown frame ends the
     * connection after the requests before it; the host validates each request again.
     */
    static void readRequests(InputStream input, int peer, Requests requests) throws IOException {
        readRequests(input, peer, requests, ignored -> { });
    }

    private static void readRequests(InputStream input, int peer, Requests requests,
            java.util.function.IntConsumer deadline) throws IOException {
        for (;;) {
            deadline.accept(0);
            int kind = input.read();
            if (kind < 0) return;
            deadline.accept(5000);
            int high = input.read(), low = input.read();
            if (high < 0 || low < 0) throw new IOException("Truncated Linux settings request");
            int length = high << 8 | low;
            int limit = switch (kind) {
                case NOTIFY -> MAX_NOTIFICATION_BYTES;
                case WITHDRAW, TRAY_REMOVED -> 4;
                case TRAY_ITEM -> HostedTrayItem.FRAME_BYTES;
                case TRAY_MENU -> HostedTrayMenu.FRAME_BYTES;
                case NOTIFICATIONS_ENDED -> 0;
                case OPEN_URI -> 4 + MAX_URI_BYTES;
                default -> throw new IOException("Unknown Linux settings request");
            };
            if ((length == 0 && limit != 0) || length > limit) throw new IOException("Invalid Linux settings request length");
            byte[] bytes = ByteStreams.readUpTo(input, length);
            if (bytes.length != length) throw new IOException("Truncated Linux settings request");
            switch (kind) {
                case NOTIFICATIONS_ENDED -> requests.peerClosed(peer);
                case TRAY_ITEM -> requests.trayItem(peer, HostedTrayItem.decode(bytes));
                case TRAY_MENU -> requests.trayMenu(peer, HostedTrayMenu.decode(bytes));
                case NOTIFY -> requests.postNotification(peer, HostedNotification.decode(bytes));
                case OPEN_URI -> {
                    if (length <= 4) throw new IOException("Invalid Linux settings address");
                    requests.openUri(peer, identifier(bytes), address(bytes));
                }
                default -> {
                    if (length != 4) throw new IOException("Invalid Linux settings identifier");
                    if (kind == WITHDRAW) requests.withdrawNotification(peer, identifier(bytes));
                    else requests.trayRemoved(peer, identifier(bytes));
                }
            }
        }
    }

    private static int identifier(byte[] bytes) throws IOException {
        int id = ByteBuffer.wrap(bytes).getInt();
        if (id == 0) throw new IOException("Invalid Linux settings identifier");
        return id;
    }

    /** Strict UTF-8 without NUL after the identifier. */
    private static String address(byte[] bytes) throws IOException {
        for (int i = 4; i < bytes.length; i++) if (bytes[i] == 0) throw new IOException("Invalid Linux settings address");
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 4, bytes.length - 4)).toString();
        } catch (java.nio.charset.CharacterCodingException error) {
            throw new IOException("Linux settings address is not UTF-8", error);
        }
    }

    static byte[] frame(int kind, byte[] payload) {
        if (payload.length > 0xffff) throw new IllegalArgumentException("Frame too large");
        byte[] frame = new byte[payload.length + 3];
        frame[0] = (byte) kind;
        frame[1] = (byte) (payload.length >> 8);
        frame[2] = (byte) payload.length;
        System.arraycopy(payload, 0, frame, 3, payload.length);
        return frame;
    }

    static byte[] schemeFrame(int value) {
        return frame(SCHEME, new byte[] {(byte) HostedColorScheme.require(value)});
    }

    static byte[] actionFrame(int id, String key) {
        byte[] bytes = HostedNotification.requireActionKey(key).getBytes(StandardCharsets.UTF_8);
        return frame(ACTION, ByteBuffer.allocate(4 + bytes.length).putInt(id).put(bytes).array());
    }

    static byte[] closedFrame(int id, int reason) {
        if (reason < HostedNotification.EXPIRED || reason > 4) throw new IllegalArgumentException("Invalid closure reason");
        return frame(CLOSED, ByteBuffer.allocate(5).putInt(id).put((byte) reason).array());
    }

    static byte[] uriResultFrame(int request, boolean opened) {
        if (request == 0) throw new IllegalArgumentException("Invalid OpenURI request");
        return frame(URI_RESULT, ByteBuffer.allocate(5).putInt(request).put((byte) (opened ? 1 : 0)).array());
    }

    public synchronized void update(int value) {
        HostedColorScheme.require(value);
        if (closed || scheme == value) return;
        scheme = value;
        for (Peer peer : peers) peer.scheme(value);
    }

    /** Reports an invoked notification action to the helper that posted the notification. */
    public synchronized void notificationAction(int peer, int id, String key) {
        Peer target = find(peer);
        if (target != null) target.offer(actionFrame(id, key));
    }

    /** Reports a notification closed in Android, with a specification closure reason. */
    public synchronized void notificationClosed(int peer, int id, int reason) {
        Peer target = find(peer);
        if (target != null) target.offer(closedFrame(id, reason));
    }

    /**
     * Reports whether Android dispatched an OpenURI address of the given helper. The helper
     * answers the portal request with success only when {@code opened} is true.
     */
    public synchronized void uriOpened(int peer, int request, boolean opened) {
        Peer target = find(peer);
        if (target != null) target.offer(uriResultFrame(request, opened));
    }

    static byte[] trayActionFrame(int id, int action) {
        if (id == 0 || !HostedTrayItem.validAction(action)) throw new IllegalArgumentException("Invalid tray action");
        return frame(TRAY_ACTION, ByteBuffer.allocate(5).putInt(id).put((byte) action).array());
    }
    static byte[] trayMenuShownFrame(int id) {
        if (id == 0) throw new IllegalArgumentException("Invalid tray item");
        return frame(TRAY_MENU_SHOWN, ByteBuffer.allocate(4).putInt(id).array());
    }
    static byte[] trayMenuEventFrame(int id, int entry) {
        if (id == 0) throw new IllegalArgumentException("Invalid tray item");
        return frame(TRAY_MENU_EVENT, ByteBuffer.allocate(8).putInt(id).putInt(entry).array());
    }
    public synchronized void trayAction(int peer, int id, int action) {
        Peer target = find(peer);
        if (target != null) target.offer(trayActionFrame(id, action));
    }
    public synchronized void trayMenuShown(int peer, int id) {
        Peer target = find(peer);
        if (target != null) target.offer(trayMenuShownFrame(id));
    }
    public synchronized void trayMenuEvent(int peer, int id, int entry) {
        Peer target = find(peer);
        if (target != null) target.offer(trayMenuEventFrame(id, entry));
    }

    private Peer find(int number) {
        for (Peer peer : peers) if (peer.number == number) return peer;
        return null;
    }

    private void accept() {
        try {
            while (!closed) {
                LocalSocket candidate = listener.accept();
                try (candidate) {
                    candidate.setSoTimeout(5000);
                    admit(ParcelFileDescriptor.dup(candidate.getFileDescriptor()));
                }
                catch (IOException | RuntimeException error) {
                    if (!closed) android.util.Log.w("LinuxAppearance", "Settings peer unavailable", error);
                }
            }
        } catch (IOException error) {
            if (!closed) android.util.Log.w("LinuxAppearance", "Settings listener ended", error);
        } finally { listener.close(); }
    }

    public void offer(ParcelFileDescriptor descriptor) {
        if (listener != null) {
            HostedSocketAdmission.discard(descriptor);
            throw new IllegalStateException("Local admission owns this bridge");
        }
        try { admit(descriptor); }
        catch (IOException error) { android.util.Log.w("LinuxAppearance", "Cannot admit settings peer", error); }
    }

    private synchronized void admit(ParcelFileDescriptor descriptor) throws IOException {
        if (closed || peers.size() >= MAX_PEERS) { descriptor.close(); return; }
        Peer peer = null;
        try {
            peer = new Peer(++nextPeer, new ExecutorSocketChannel(descriptor));
            peers.add(peer);
            peer.scheme(scheme);
            peer.worker.start();
        } catch (IOException | RuntimeException | Error failure) {
            peers.remove(peer);
            if (peer != null) peer.stop(); else HostedSocketAdmission.discard(descriptor);
            throw failure;
        }
    }

    private final class Peer implements Runnable {
        final int number;
        final ExecutorSocketChannel socket;
        final LinkedBlockingQueue<byte[]> pending = new LinkedBlockingQueue<>(MAX_PENDING);
        final Thread worker = new Thread(this, "LinuxAppearance-peer");
        private boolean stopped;
        Peer(int number, ExecutorSocketChannel socket) { this.number = number; this.socket = socket; }

        /** Bridge lock held. Only the latest unsent color scheme matters. */
        void scheme(int value) {
            pending.removeIf(frame -> frame[0] == SCHEME);
            offer(schemeFrame(value));
        }

        /** Bridge lock held. */
        void offer(byte[] frame) {
            if (!pending.offer(frame)) {
                android.util.Log.w("LinuxAppearance", "Linux settings helper is not reading; ending it");
                stop();
            }
        }

        @Override public void run() {
            try {
                // EVENT_WAIT: helper authorization and socket writes; expiry drops only this peer.
                socket.readTimeout(5_000);
                if (!MessageDigest.isEqual(token, ByteStreams.readUpTo(socket.input, token.length))) return;
                new Thread(() -> {
                    // EVENT_WAIT: helper requests or helper/bus closure; no periodic work.
                    try { readRequests(socket.input, number, requests, socket::readTimeout); } catch (IOException ignored) { }
                    finally {
                        stop();
                        // After the last request of this helper, on the same thread.
                        requests.peerClosed(number);
                        requests.trayPeerClosed(number);
                    }
                }, "LinuxAppearance-requests").start();
                while (!closed) {
                    // EVENT_WAIT: a changed preference, notification event or session close; no periodic work.
                    socket.output.write(pending.take());
                }
            } catch (IOException ignored) {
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
            socket.close();
        }
    }

    @Override public void close() {
        ArrayList<Peer> closing;
        synchronized (this) { if (closed) return; closed = true; closing = new ArrayList<>(peers); }
        if (listener != null) listener.close();
        for (Peer peer : closing) peer.stop();
    }
}
