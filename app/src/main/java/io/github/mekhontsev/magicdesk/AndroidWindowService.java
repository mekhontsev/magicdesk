package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** One executor's grant on a whole desktop. Borrowing its display does not borrow its grants. */
final class AndroidWindowService implements Closeable {
    private final ExecutorSocketEndpoint endpoint;
    private final String token, helper;
    private final Context context;
    final String graphicsId;
    final String callerPackage;
    private final boolean publishMenu;
    private boolean menuClaimed;
    private final Set<AndroidWindowTarget.Installation> permissions = new HashSet<>();
    private final Set<AndroidWindowPeer> peers = new HashSet<>();
    private HandlerThread thread;
    private Handler worker;
    private boolean closed;

    static boolean supports(GraphicalSessions.Session session) {
        return session != null && session.desktop() && !session.application();
    }

    AndroidWindowService(Context context, int uid, ExecutorSocketEndpoint.Factory factory,
            String graphicsId, GraphicalProtocol protocol) throws IOException {
        this(context, uid, factory, graphicsId, protocol, null);
    }

    AndroidWindowService(Context context, int uid, ExecutorSocketEndpoint.Factory factory,
            String graphicsId, GraphicalProtocol protocol, String callerPackage) throws IOException {
        this.context = context.getApplicationContext();
        this.graphicsId = graphicsId;
        this.callerPackage = callerPackage;
        publishMenu = callerPackage == null && GraphicalPreferences.androidMenu(context);
        byte[] random = new byte[32];
        new java.security.SecureRandom().nextBytes(random);
        token = Hex.encode(random);
        helper = context.getApplicationInfo().nativeLibraryDir + "/" + AndroidWindowEnvironment.helper(protocol);
        endpoint = new ExecutorSocketEndpoint(uid, 5000, factory,
                this::admit, error -> retire());
    }

    synchronized void describe(android.os.Bundle grant) {
        if (closed) throw new IllegalStateException("Android window connection closed");
        grant.putString("windowEndpoint", endpoint.name);
        grant.putString("windowToken", token);
    }

    synchronized String exports() {
        if (closed) return "";
        return TerminalLaunchEnvironment.exports(Map.of("MAGICDESK_WINDOW_SOCKET", endpoint.name,
                "MAGICDESK_WINDOW_TOKEN", token, "MAGICDESK_ANDROID", helper,
                "MAGICDESK_WINDOW_CATALOG", publishMenu ? "1" : "0"));
    }

    synchronized Context claimMenu() {
        if (closed || !publishMenu || menuClaimed || !GraphicalPreferences.androidMenu(context)) return null;
        menuClaimed = true;
        return context;
    }

    synchronized boolean allowed(AndroidWindowTarget target) {
        return !closed && target.task() == null && permissions.contains(target.installation());
    }

    synchronized void remember(AndroidWindowTarget target) {
        if (!closed && target.task() == null && target.installation().authority() != null)
            permissions.add(target.installation());
    }

    private synchronized void admit(ParcelFileDescriptor socket) throws IOException {
        if (closed || peers.size() >= 4) return;
        var owned = ParcelFileDescriptor.dup(socket.getFileDescriptor());
        if (worker == null) {
            thread = new HandlerThread("AndroidWindows");
            thread.start();
            worker = new Handler(thread.getLooper());
        }
        var peer = new AndroidWindowPeer(worker, owned, this);
        peers.add(peer);
        worker.post(() -> peer.start(token.getBytes(StandardCharsets.US_ASCII)));
    }

    // Called on the session worker. Never match by package alone or across sessions.
    synchronized AndroidWindowPeer hosting(TaskRepository.TaskEntry task) {
        if (task != null && !closed) for (var peer : peers) if (peer.hosts(task)) return peer;
        return null;
    }

    synchronized java.util.List<AndroidWindow.Link> links() {
        if (closed) return java.util.List.of();
        return peers.stream().map(AndroidWindowPeer::link).filter(java.util.Objects::nonNull).toList();
    }

    synchronized void forget(AndroidWindowPeer peer) {
        if (peers.remove(peer) && peers.isEmpty()) {
            thread.quitSafely();
            worker = null;
            thread = null;
        }
    }

    private synchronized void retire() {
        closed = true;
        permissions.clear();
        for (var peer : peers) worker.post(peer::close);
    }

    @Override public void close() {
        retire();
        endpoint.close();
    }
}
