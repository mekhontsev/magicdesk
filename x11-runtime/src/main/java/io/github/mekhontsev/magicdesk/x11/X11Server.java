package io.github.mekhontsev.magicdesk.x11;

import io.github.mekhontsev.magicdesk.hosted.HostedTrayMenu;
import io.github.mekhontsev.magicdesk.hosted.HostedTrayItem;
import android.app.BroadcastOptions;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import io.github.mekhontsev.magicdesk.hosted.HostedAppearanceBridge;
import io.github.mekhontsev.magicdesk.hosted.HostedNotification;
import io.github.mekhontsev.magicdesk.hosted.HostedProcessContext;
import io.github.mekhontsev.magicdesk.hosted.HostedServerLifecycle;

/** Isolated app_process under the selected executor UID, never the host's privileged service. */
public final class X11Server extends IX11Server.Stub {
    public static final String ACTION = "io.github.mekhontsev.magicdesk.x11.SERVER_READY";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final io.github.mekhontsev.magicdesk.hosted.HostedFileExchange files =
            new io.github.mekhontsev.magicdesk.hosted.HostedFileExchange(required("MAGICDESK_X11_CONTENT_DIR"),
                    "1".equals(System.getenv("MAGICDESK_X11_SHARED_FILES")) ? "/tmp/magicdesk-x11/content" : null,
                    System.getenv("MAGICDESK_GUEST_FILES_SOCKET"), System.getenv("MAGICDESK_GUEST_FILES_TOKEN"));
    private final Context context;
    private final HostedAppearanceBridge appearance = HostedAppearanceBridge.fromEnvironment(new LinuxRequests());
    private final String hostPackage, session, token;
    private final int hostUid;
    private final String[] arguments;
    private final HostedServerLifecycle lifecycle;
    private IX11Owner owner;
    private final IBinder.DeathRecipient ownerDied = this::requestStop;
    private final Runnable deadline = this::expireAdmission;
    private final io.github.mekhontsev.magicdesk.hosted.HostedSocketAdmission incoming =
            new io.github.mekhontsev.magicdesk.hosted.HostedSocketAdmission(handler,
                    this::acceptingClients, X11Server::nativeAcceptClient);
    private boolean acceptingClients() { return lifecycle.isReady(); }

    private X11Server(String[] arguments) throws Exception {
        this.arguments = arguments.clone();
        hostPackage = required("MAGICDESK_X11_PACKAGE");
        session = required("MAGICDESK_X11_SESSION");
        token = required("MAGICDESK_X11_TOKEN");
        context = HostedProcessContext.create(required("MAGICDESK_X11_EXECUTOR"));
        hostUid = context.getPackageManager().getPackageUid(hostPackage, 0);
        lifecycle = new HostedServerLifecycle(hostUid);
        System.load(required("MAGICDESK_X11_LIBRARY"));
    }

    public static void main(String[] arguments) throws Exception {
        Looper.prepareMainLooper();
        X11Server server = new X11Server(arguments);
        server.handler.postDelayed(server.deadline, 60_000);
        server.announce("attach", null);
        Looper.loop();
    }

    private void expireAdmission() { if (!lifecycle.retained()) System.exit(1); }

    @Override public synchronized void retain(IX11Owner next) throws RemoteException {
        lifecycle.checkCaller(Binder.getCallingUid());
        if (owner != null) {
            if (!owner.asBinder().equals(next.asBinder())) throw new SecurityException("X11 server already owned");
            return;
        }
        java.util.Objects.requireNonNull(next).asBinder().linkToDeath(ownerDied, 0);
        owner = next;
        lifecycle.retain();
        handler.removeCallbacks(deadline);
        handler.post(() -> {
            if (!lifecycle.beginStart()) return;
            if (!nativeStart(arguments)) System.exit(1);
        });
    }

    @Override public ParcelFileDescriptor openConnection() {
        lifecycle.checkReady(Binder.getCallingUid());
        int fd = nativeConnect();
        if (fd < 0) throw new IllegalStateException("Cannot open X11 connection");
        return ParcelFileDescriptor.adoptFd(fd);
    }

    @Override public void stop() {
        lifecycle.checkCaller(Binder.getCallingUid());
        requestStop();
    }

    @Override public void acceptClient(ParcelFileDescriptor socket) {
        try { lifecycle.checkReady(Binder.getCallingUid()); incoming.offer(socket); }
        catch (RuntimeException error) {
            io.github.mekhontsev.magicdesk.hosted.HostedSocketAdmission.discard(socket);
            throw error;
        }
    }

    @Override public void acceptAppearance(ParcelFileDescriptor socket) {
        try { lifecycle.checkReady(Binder.getCallingUid()); }
        catch (RuntimeException error) {
            io.github.mekhontsev.magicdesk.hosted.HostedSocketAdmission.discard(socket);
            throw error;
        }
        if (appearance == null) io.github.mekhontsev.magicdesk.hosted.HostedSocketAdmission.discard(socket);
        else appearance.offer(socket);
    }

    @Override public void acceptGuestFiles(ParcelFileDescriptor socket) {
        try { lifecycle.checkReady(Binder.getCallingUid()); files.acceptGuest(socket); }
        catch (RuntimeException error) { io.github.mekhontsev.magicdesk.hosted.HostedSocketAdmission.discard(socket); throw error; }
    }

    private void requestStop() {
        incoming.close();
        if (appearance != null) appearance.close();
        files.close();
        handler.post(() -> {
            HostedServerLifecycle.Stop action = lifecycle.stop();
            if (action == HostedServerLifecycle.Stop.EXIT) System.exit(0);
            if (action == HostedServerLifecycle.Stop.NATIVE) nativeStop();
        });
    }

    @Override public void setColorScheme(int value) {
        lifecycle.checkReady(Binder.getCallingUid());
        if (appearance != null) appearance.update(value);
    }

    @Override public void notificationAction(int peer, int id, String key) {
        lifecycle.checkReady(Binder.getCallingUid());
        if (appearance != null) appearance.notificationAction(peer, id, key);
    }

    @Override public void notificationClosed(int peer, int id, int reason) {
        lifecycle.checkReady(Binder.getCallingUid());
        if (appearance != null) appearance.notificationClosed(peer, id, reason);
    }

    @Override public void trayAction(int peer, int id, int action) {
        lifecycle.checkReady(Binder.getCallingUid());
        if (appearance != null) appearance.trayAction(peer, id, action);
    }
    @Override public void trayMenuShown(int peer, int id) {
        lifecycle.checkReady(Binder.getCallingUid());
        if (appearance != null) appearance.trayMenuShown(peer, id);
    }
    @Override public void trayMenuEvent(int peer, int id, int entry) {
        lifecycle.checkReady(Binder.getCallingUid());
        if (appearance != null) appearance.trayMenuEvent(peer, id, entry);
    }
    @Override public void uriOpened(int peer, int request, boolean opened) {
        lifecycle.checkReady(Binder.getCallingUid());
        if (appearance != null) appearance.uriOpened(peer, request, opened);
    }

    private interface OwnerCall { void run(IX11Owner owner) throws RemoteException; }

    /** Settings helper requests, forwarded to the retaining host, which validates them again. */
    private final class LinuxRequests implements HostedAppearanceBridge.Requests {
        @Override public void openUri(int peer, int request, String uri) {
            // Without a retaining host, nothing can dispatch the address.
            if (!forward(owner -> owner.openUri(peer, request, uri)) && appearance != null)
                appearance.uriOpened(peer, request, false);
        }
        @Override public void postNotification(int peer, HostedNotification notification) {
            forward(owner -> owner.postNotification(peer, notification.id(), notification.urgency(),
                    notification.flags(), notification.timeout(), notification.app(), notification.summary(),
                    notification.body(), notification.actions()));
        }
        @Override public void withdrawNotification(int peer, int id) {
            forward(owner -> owner.withdrawNotification(peer, id));
        }
        @Override public void trayItem(int peer, HostedTrayItem item) {
            byte[] payload = item.encode();
            forward(owner -> owner.trayItem(peer, payload));
        }
        @Override public void trayRemoved(int peer, int id) { forward(owner -> owner.trayRemoved(peer, id)); }
        @Override public void trayMenu(int peer, HostedTrayMenu menu) {
            byte[] payload = menu.encode();
            forward(owner -> owner.trayMenu(peer, payload));
        }
        @Override public void trayPeerClosed(int peer) { forward(owner -> owner.trayPeerClosed(peer)); }
        @Override public void peerClosed(int peer) { forward(owner -> owner.notificationPeerClosed(peer)); }
    }

    private boolean forward(OwnerCall call) {
        IX11Owner current;
        synchronized (this) { current = owner; }
        if (current == null || !lifecycle.isReady()) return false;
        try { call.run(current); return true; }
        catch (RemoteException ended) { requestStop(); return false; }
    }

    // Called once at ddxReady, after display allocation and input initialization.
    private void onNativeReady(String display) {
        handler.post(() -> {
            if (lifecycle.ready()) announce("ready", display);
            else nativeStop();
        });
    }

    @Override public ParcelFileDescriptor openContentFile(String uri) {
        lifecycle.checkReady(Binder.getCallingUid());
        try { return files.open(uri); }
        catch (java.io.IOException error) { throw new IllegalArgumentException(error.getMessage(), error); }
    }

    @Override public String importContentFile(ParcelFileDescriptor source, String name) {
        try {
            lifecycle.checkReady(Binder.getCallingUid());
            return files.importFile(source, name);
        } catch (java.io.IOException error) {
            throw new IllegalArgumentException(error.getMessage(), error);
        } catch (RuntimeException error) {
            if (source != null) try { source.close(); } catch (java.io.IOException ignored) { }
            throw error;
        }
    }

    private void announce(String phase, String display) {
        android.os.Bundle extras = new android.os.Bundle();
        extras.putBinder("server", this);
        extras.putString("session", session);
        extras.putString("token", token);
        extras.putString("phase", phase);
        extras.putString("display", display);
        context.sendBroadcast(new Intent(ACTION).setPackage(hostPackage).putExtras(extras), null,
                BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing " + name);
        return value;
    }

    private native boolean nativeStart(String[] arguments);
    private static native int nativeConnect();
    private static native void nativeAcceptClient(int fd);
    private static native void nativeStop();
}
