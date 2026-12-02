package io.github.mekhontsev.magicdesk;

import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import io.github.mekhontsev.magicdesk.hosted.HostedRenderer;
import io.github.mekhontsev.magicdesk.wayland.IWaylandEvents;
import io.github.mekhontsev.magicdesk.wayland.IWaylandServer;
import io.github.mekhontsev.magicdesk.wayland.WaylandSession;
import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

final class WaylandStartupQualification {
    enum Failure { LINK, RETAIN, DEATH_DURING_RETAIN, NONE }

    static void verify() throws Exception {
        for (var failure : Failure.values()) verify(failure);
    }

    private static void verify(Failure failure) throws Exception {
        var before = Thread.getAllStackTraces().keySet();
        var worker = new AtomicReference<Thread>();
        var link = new AtomicReference<IBinder.DeathRecipient>();
        var unlinks = new AtomicInteger();
        var stops = new AtomicInteger();
        var refused = new RemoteException("fixture: " + failure);
        var binder = (IBinder) Proxy.newProxyInstance(IBinder.class.getClassLoader(), new Class<?>[]{IBinder.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "linkToDeath" -> {
                            worker.set(controlThread(before));
                            if (failure == Failure.LINK) throw refused;
                            link.set((IBinder.DeathRecipient) args[0]);
                            return null;
                        }
                        case "unlinkToDeath" -> {
                            if (!link.compareAndSet((IBinder.DeathRecipient) args[0], null))
                                throw new java.util.NoSuchElementException("subscription was not owned");
                            unlinks.incrementAndGet();
                            return true;
                        }
                        default -> throw new AssertionError(method);
                    }
                });
        var server = new IWaylandServer.Default() {
            @Override public IBinder asBinder() { return binder; }
            @Override public void retain(IWaylandEvents events) throws RemoteException {
                if (failure == Failure.RETAIN) throw refused;
                if (failure == Failure.DEATH_DURING_RETAIN) link.getAndSet(null).binderDied();
            }
            @Override public void stop() { stops.incrementAndGet(); }
        };
        var listener = new WaylandSession.Listener() {
            @Override public void changed() { }
            @Override public void failed(long output, String message) { }
        };
        try (var session = new WaylandSession(server, android.os.Process.myUid(), HostedRenderer.SOFTWARE, listener)) {
            if (failure != Failure.NONE) throw new AssertionError("published a failed renderer: " + failure);
        } catch (RemoteException error) {
            if (failure != Failure.DEATH_DURING_RETAIN && error != refused) throw error;
        }
        // EVENT_WAIT: termination of the exact control thread created by this constructor.
        worker.get().join(3000);
        int expectedUnlinks = failure == Failure.NONE || failure == Failure.RETAIN ? 1 : 0;
        if (worker.get().isAlive() || link.get() != null || unlinks.get() != expectedUnlinks
                || stops.get() != (failure == Failure.NONE ? 1 : 0))
            throw new AssertionError("invalid control-thread or server lifetime: " + failure);
    }

    private static Thread controlThread(Set<Thread> before) {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> !before.contains(thread) && thread.getName().equals("WaylandControl"))
                .findFirst().orElseThrow();
    }

    public static void main(String[] args) {
        try {
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
            verify();
            System.out.println("PASS Wayland startup and teardown");
        } catch (Throwable error) { error.printStackTrace(); System.exit(1); }
    }
}
