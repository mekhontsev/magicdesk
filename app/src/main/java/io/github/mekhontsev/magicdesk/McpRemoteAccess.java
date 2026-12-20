package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ThreadLocalRandom;

/** Owns one outbound SSH forward and its private, independently authorized TLS listener. */
final class McpRemoteAccess implements Closeable {
    enum State { OFF, CONNECTING, READY, RETRY, REJECTED, IDENTITY }
    record Status(State state, String endpoint) {
        static final Status OFF = new Status(State.OFF, "");
    }
    static final CopyOnWriteArraySet<Runnable> observers = new CopyOnWriteArraySet<>();

    private final Context context;
    private final ConnectivityManager connectivity;
    private final String invitation;
    private final McpRemotePair pair;
    private final MagicDeskMcpBackend backend;
    private final Thread worker;
    private final ConnectivityManager.NetworkCallback changes = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) { changed(network); }
        @Override public void onLost(Network network) { lost(network); }
    };
    private Network network;
    private boolean observing;
    private volatile boolean closed;
    private volatile Status status;
    private Process tunnel;
    private MagicDeskMcpHttpServer server;

    static McpRemoteAccess reconcile(Context context, McpRemoteAccess current,
            MagicDeskMcpPreferences.Values settings) {
        if (current != null) {
            if (settings.remoteEnabled && current.invitation.equals(settings.remotePair)) {
                if (!settings.remoteAccess.allows("input.pointer_down")) current.backend.revokePointer();
                return current;
            }
            current.close();
        }
        if (!settings.remoteEnabled || settings.remotePair.isEmpty()) return null;
        try {
            var next = new McpRemoteAccess(context, settings.remotePair);
            next.start();
            return next;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static McpRemoteSsh ssh(Context context) {
        return new McpRemoteSsh(Path.of(context.getApplicationInfo().nativeLibraryDir, AndroidShell.SSH_LIBRARY),
                context.getNoBackupFilesDir().toPath().resolve("mcp-ssh"));
    }

    static String phoneKey(Context context) throws Exception {
        return ssh(context).publicKey() + " magicdesk:" + McpRemoteIdentity.load().fingerprint;
    }

    private McpRemoteAccess(Context context, String invitation) {
        this.context = context;
        this.invitation = invitation;
        pair = new McpRemotePair(invitation);
        connectivity = context.getSystemService(ConnectivityManager.class);
        backend = new MagicDeskMcpBackend(context);
        worker = TcpListener.daemon(this::run, "MagicDeskMcpSsh");
        status = new Status(State.CONNECTING, pair.endpoint());
    }

    private void start() {
        try {
            network = connectivity.getActiveNetwork();
            connectivity.registerDefaultNetworkCallback(changes);
            observing = true;
        } catch (RuntimeException unavailable) {
            // SSH keepalives and bounded reconnect also work without network callbacks.
        }
        worker.start();
    }

    private synchronized void lost(Network old) {
        if (old.equals(network)) changed(null);
    }

    private synchronized void changed(Network next) {
        if (closed || java.util.Objects.equals(network, next)) return;
        network = next;
        if (tunnel != null) tunnel.destroyForcibly();
        else if (server != null) worker.interrupt();
    }

    private void state(State state) {
        if (closed || status.state() == state) return;
        status = new Status(state, pair.endpoint());
        for (Runnable observer : observers) observer.run();
    }

    Status status() { return status; }

    private void run() {
        final ProcessBuilder forward;
        try {
            var identity = McpRemoteIdentity.load();
            var handler = new McpJsonRpcHandler(backend.scoped(MagicDeskMcpPreferences.Scope.REMOTE));
            synchronized (this) {
                if (closed) return;
                server = MagicDeskMcpHttpServer.remote(handler, identity.tls, header ->
                        !closed && pair.authorized(header) && MagicDeskMcpPreferences.remoteActive(context, invitation));
                server.start(MagicDeskMcpPreferences.HOST, 0);
            }
            forward = ssh(context).forward(pair, server.snapshot().boundPort, android.os.Process.myPid());
        } catch (Exception failure) {
            synchronized (this) { if (server != null) server.close(); }
            state(State.IDENTITY);
            return;
        }
        long backoff = 1000;
        while (!closed) {
            boolean ready = false;
            try {
                Process child = forward.start();
                synchronized (this) {
                    if (closed) { child.destroyForcibly(); return; }
                    tunnel = child;
                }
                // EVENT_WAIT: Dropbear reports SSH request success or EOF on failure/timeout.
                // Closing the transport or changing networks also terminates this child.
                if (child.getInputStream().read() == 'R') {
                    ready = true;
                    state(State.READY);
                    backoff = 1000;
                    child.waitFor();
                }
            } catch (IOException | InterruptedException failure) {
                // Retry the transport only. No pending MCP command is replayed.
            } finally {
                synchronized (this) {
                    if (tunnel != null && tunnel.isAlive()) tunnel.destroyForcibly();
                    tunnel = null;
                }
            }
            if (closed) break;
            state(ready ? State.RETRY : State.REJECTED);
            try {
                RuntimeDelays.pauseInterruptibly(RuntimeDelays.Reason.MCP_RECONNECT,
                        ThreadLocalRandom.current().nextLong(backoff / 2, backoff + 1));
                backoff = Math.min(60000, backoff * 2);
            } catch (InterruptedException networkChanged) {
                backoff = 1000;
            }
        }
    }

    @Override public void close() {
        synchronized (this) {
            closed = true;
            if (tunnel != null) tunnel.destroyForcibly();
            if (server != null) server.close();
        }
        worker.interrupt();
        backend.revokePointer();
        if (observing) {
            try { connectivity.unregisterNetworkCallback(changes); } catch (RuntimeException ignored) { }
        }
    }
}
