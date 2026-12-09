package io.github.mekhontsev.magicdesk.hosted;

import android.net.LocalSocket;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Preferences for, and requests from, the Linux settings helpers in the executor namespace.
 * The server forwards addresses, notifications and tray icons to its host and returns the
 * host's notification and tray events; it does not open Android content or own guest
 * configuration.
 *
 * <p>Both directions use frames of a kind byte, a big-endian 16-bit length and a payload
 * (see native/linux-settings/main.c).
 */
public final class HostedAppearanceBridge implements Closeable {
    /** Requests of one helper, delivered in order on that helper's reader thread. */
    public interface Requests {
        /** A web or mail address; the host validates it again. */
        void openUri(String uri);
        void postNotification(int peer, HostedNotification notification);
        /** The application withdrew its notification. */
        void withdrawNotification(int peer, int id);
        /** A tray icon was added or changed. */
        default void trayItem(int peer, HostedTrayItem item) { }
        /** The application removed tray icon {@code id}. */
        default void trayRemoved(int peer, int id) { }
        /** The current menu of a tray icon. */
        default void trayMenu(int peer, HostedTrayMenu menu) { }
        /** The helper ended; its notifications and tray icons can no longer report events. Called last. */
        default void peerClosed(int peer) { }
    }

    private static final int MAX_PEERS = 16;
    /** Helper to host. */
    static final int OPEN_URI = 1, NOTIFY = 2, WITHDRAW = 3, TRAY_ITEM = 4, TRAY_REMOVED = 5, TRAY_MENU = 6;
    /** Host to helper. */
    static final int SCHEME = 1, ACTION = 2, CLOSED = 3, TRAY_ACTION = 4, TRAY_MENU_SHOWN = 5, TRAY_MENU_EVENT = 6;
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
        listener = new HostedUnixListener(endpoint);
        try { new Thread(this::accept, "LinuxAppearance-admission").start(); }
        catch (RuntimeException | Error failure) { listener.close(); throw failure; }
    }

    /**
     * Reads helper frames until the helper closes. A malformed or unknown frame ends the
     * connection after the requests before it; the host validates each request again.
     */
    static void readRequests(InputStream input, int peer, Requests requests) throws IOException {
        for (;;) {
            int kind = input.read();
            if (kind < 0) return;
            int high = input.read(), low = input.read();
            if (high < 0 || low < 0) throw new IOException("Truncated Linux settings request");
            int length = high << 8 | low;
            int limit = switch (kind) {
                case OPEN_URI -> MAX_URI_BYTES;
                case NOTIFY -> MAX_NOTIFICATION_BYTES;
                case WITHDRAW, TRAY_REMOVED -> 4;
                case TRAY_ITEM -> HostedTrayItem.FRAME_BYTES;
                case TRAY_MENU -> HostedTrayMenu.FRAME_BYTES;
                default -> throw new IOException("Unknown Linux settings request");
            };
            if (length == 0 || length > limit) throw new IOException("Invalid Linux settings request length");
            byte[] bytes = input.readNBytes(length);
            if (bytes.length != length) throw new IOException("Truncated Linux settings request");
            switch (kind) {
                case OPEN_URI -> requests.openUri(text(bytes));
                case NOTIFY -> requests.postNotification(peer, HostedNotification.decode(bytes));
                case TRAY_ITEM -> requests.trayItem(peer, HostedTrayItem.decode(bytes));
                case TRAY_MENU -> requests.trayMenu(peer, HostedTrayMenu.decode(bytes));
                default -> {
                    if (length != 4) throw new IOException("Invalid Linux settings identifier");
                    int id = ByteBuffer.wrap(bytes).getInt();
                    if (id == 0) throw new IOException("Invalid Linux settings identifier");
                    if (kind == WITHDRAW) requests.withdrawNotification(peer, id);
                    else requests.trayRemoved(peer, id);
                }
            }
        }
    }

    private static String text(byte[] bytes) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException error) {
            throw new IOException("Linux address is not UTF-8", error);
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

    /** Activates, scrolls or opens the context of a tray icon of the given helper. */
    public synchronized void trayAction(int peer, int id, int action) {
        Peer target = find(peer);
        if (target != null) target.offer(trayActionFrame(id, action));
    }

    /** The tray icon's menu is showing: a menu filled on demand refreshes. */
    public synchronized void trayMenuShown(int peer, int id) {
        Peer target = find(peer);
        if (target != null) target.offer(trayMenuShownFrame(id));
    }

    /** A chosen tray menu entry. */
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
            peer = new Peer(++nextPeer, socket);
            peers.add(peer);
            peer.scheme(scheme);
            peer.worker.start();
        } catch (RuntimeException | Error failure) {
            peers.remove(peer);
            try { socket.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private final class Peer implements Runnable {
        final int number;
        final LocalSocket socket;
        final LinkedBlockingQueue<byte[]> pending = new LinkedBlockingQueue<>(MAX_PENDING);
        final Thread worker = new Thread(this, "LinuxAppearance-peer");
        private boolean stopped;
        Peer(int number, LocalSocket socket) { this.number = number; this.socket = socket; }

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
                socket.setSoTimeout(5_000);
                if (!MessageDigest.isEqual(token, socket.getInputStream().readNBytes(token.length))) return;
                socket.setSoTimeout(0);
                android.system.Os.setsockoptTimeval(socket.getFileDescriptor(), android.system.OsConstants.SOL_SOCKET,
                        android.system.OsConstants.SO_SNDTIMEO, android.system.StructTimeval.fromMillis(5_000));
                new Thread(() -> {
                    // EVENT_WAIT: helper requests or helper/bus closure; no periodic work.
                    try { readRequests(socket.getInputStream(), number, requests); } catch (IOException ignored) { }
                    finally {
                        stop();
                        // After the last request of this helper, on the same thread.
                        requests.peerClosed(number);
                    }
                }, "LinuxAppearance-requests").start();
                while (!closed) {
                    // EVENT_WAIT: a changed preference, notification event or session close; no periodic work.
                    socket.getOutputStream().write(pending.take());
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
