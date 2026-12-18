package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import java.io.IOException;

/** Explicit foreign-UID capabilities. No command, storage or privileged-service delegation. */
final class LinuxConnections {
    private static final java.util.Set<Connection> LIVE=java.util.concurrent.ConcurrentHashMap.newKeySet();

    record Access(boolean media, boolean internet, boolean automation, boolean windows) {
        void validate(GraphicalSessions.Session graphics) {
            if (!media && !internet && !automation) throw new IllegalArgumentException("No Linux service selected");
            if (graphics != null && !media) throw new IllegalArgumentException("Display requires a graphics connection");
            if (windows && !AndroidWindowService.supports(graphics))
                throw new IllegalArgumentException("Android windows require a Linux desktop");
        }
    }

    static java.util.List<AndroidWindow.Link> androidWindows(GraphicalSessions.Session session) {
        var links = new java.util.ArrayList<>(session.androidWindows());
        for (var connection : LIVE) {
            var service = connection.windows;
            if (service != null && service.graphicsId.equals(session.id()) && !connection.closed.get())
                links.addAll(service.links());
        }
        return links;
    }

    static Connection acquire(Context context,int uid,IExecutorUnixEndpoints endpoints,GraphicalSessions.Session graphics,
            Access access,String caller,OperationResources operation) throws IOException {
        access.validate(graphics);
        var result=new Connection(uid, caller, graphics != null && graphics.desktop() && !graphics.application()
                ? graphics.id() : null);
        operation.reserve().attach(result::release);
        try {
            result.requireOpen();
            endpoints.asBinder().linkToDeath(result.died,0);
            result.resources.reserve().attach(() -> endpoints.asBinder().unlinkToDeath(result.died,0));
            endpoints.retain(result.lifetime);
            result.resources.reserve().attach(() -> { try { endpoints.close(); } catch (RemoteException ignored) { } });
            if (access.media()) {
                var owner=result.resources.reserve();
                result.audio=LinuxAudio.acquireRouted(context,uid,endpoints::open);
                owner.attach(result.audio);
            }
            if (graphics!=null) {
                var graphicsOwner=result.resources.reserve();
                result.graphics=graphics.connect(uid,endpoints::open,result::release);
                graphicsOwner.attach(result.graphics);
            }
            if (access.windows()) {
                var owner = result.resources.reserve();
                result.windows = new AndroidWindowService(context, uid, endpoints::open, graphics.id(),
                        graphics.protocol(), java.util.Objects.requireNonNull(caller));
                owner.attach(result.windows);
            }
            if (access.internet()) {
                var owner=result.resources.reserve();
                result.proxy=new LinuxInternetProxy(context,uid,endpoints::open,result::release);
                owner.attach(result.proxy);
            }
            if (access.automation()) {
                var owner=result.resources.reserve();
                result.automation=new LinuxAutomationLaunch(uid,endpoints::open,graphics==null ? "" : graphics.id(),caller);
                owner.attach(result.automation);
            }
            result.requireOpen();
            LIVE.add(result);
            if (result.closed.get()) { LIVE.remove(result); throw new IOException("Connection cancelled"); }
            return result;
        } catch (RemoteException | IOException | RuntimeException error) {
            result.release(); throw new IOException("Cannot connect Linux services",error);
        }
    }

    // Only the original Activity caller can present its live grant. Never accept a session ID from outside.
    static GraphicalSessions.Session viewer(IBinder token, int uid, String caller) {
        if (!(token instanceof Connection grant) || grant.uid != uid || !caller.equals(grant.caller)
                || grant.viewerId == null || !LIVE.contains(grant) || grant.closed.get())
            throw new SecurityException("No active display grant for this caller");
        var session = GraphicalSessions.find(grant.viewerId);
        if (session == null || !session.ready()) throw new IllegalStateException("Display is no longer available");
        return session;
    }

    static final class Connection extends ILinuxConnection.Stub {
        final int uid;
        private final String caller, viewerId;
        final Binder lifetime=new Binder();
        final OperationResources resources=new OperationResources();
        final java.util.concurrent.atomic.AtomicBoolean closed=new java.util.concurrent.atomic.AtomicBoolean();
        final IBinder.DeathRecipient died=this::release;
        private LinuxAudio audio;
        private GraphicalConnection graphics;
        private AndroidWindowService windows;
        private LinuxInternetProxy proxy;
        private LinuxAutomationLaunch automation;
        Connection(int uid, String caller, String viewerId) {
            this.uid=uid; this.caller=caller; this.viewerId=viewerId;
        }
        void requireOpen() throws IOException { if (closed.get()) throw new IOException("Linux connection is closed"); }
        private void checkOwner() { if (Binder.getCallingUid()!=uid) throw new SecurityException("Wrong Linux connection owner"); }
        @Override public Bundle describe() {
            checkOwner();
            if (closed.get()) throw new IllegalStateException("Linux connection is closed");
            var result=new Bundle(); result.putInt("format",LinuxConnectionContract.FORMAT);
            if (audio!=null) {
                var environment=audio.environment();
                result.putString("pipewire",environment.get("MAGICDESK_AUDIO_NATIVE_ENDPOINT"));
                result.putString("pulse",environment.get("MAGICDESK_AUDIO_PULSE_ENDPOINT"));
            }
            if (graphics!=null) result.putAll(graphics.describe());
            if (viewerId!=null) result.putBoolean(LinuxConnectionContract.VIEWER_AVAILABLE,true);
            if (windows!=null) windows.describe(result);
            if (proxy!=null) result.putString("internetEndpoint",proxy.name());
            if (automation!=null) automation.describe(result);
            return result;
        }
        @Override public void close() { checkOwner(); release(); }
        void release() {
            if (!closed.compareAndSet(false,true)) return;
            LIVE.remove(this); resources.close();
        }
    }
    private LinuxConnections() { }
}
