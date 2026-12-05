package io.github.mekhontsev.magicdesk;

import android.os.DeadObjectException;
import android.os.IBinder;
import android.os.RemoteException;
import java.io.Closeable;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** A client subscription is published only after the service accepts its callback. */
final class ShellObserverRegistration implements Closeable, IBinder.DeathRecipient {
    interface Action { void run() throws RemoteException; }

    private final IBinder binder;
    private final Action stop;
    private final Runnable disconnected;
    private final AtomicBoolean closed = new AtomicBoolean();

    private ShellObserverRegistration(IBinder binder, Action stop, Runnable disconnected) {
        this.binder = binder;
        this.stop = stop;
        this.disconnected = disconnected;
    }

    static ShellObserverRegistration open(IBinder binder, Action start, Action stop,
            Runnable disconnected) throws RemoteException {
        var owner = new ShellObserverRegistration(binder, stop, disconnected);
        binder.linkToDeath(owner, 0);
        owner.requireLive();
        try {
            start.run();
        } catch (RemoteException | RuntimeException | Error failure) {
            // Even a lost reply can follow successful registration on a live service.
            if (failure instanceof DeadObjectException && !binder.isBinderAlive()) owner.binderDied();
            else ResourceCleanup.all(List.of(owner), ShellObserverRegistration::close, failure);
            throw failure;
        }
        owner.requireLive();
        return owner;
    }

    boolean isClosed() { return closed.get(); }

    private void requireLive() throws DeadObjectException {
        if (isClosed()) throw new DeadObjectException();
    }

    @Override public void binderDied() {
        if (closed.compareAndSet(false, true) && disconnected != null) disconnected.run();
    }

    void transportFailed(Throwable error) {
        if (error instanceof DeadObjectException && !binder.isBinderAlive()) { binderDied(); return; }
        if (closed.compareAndSet(false, true)) {
            try { unsubscribe(); }
            finally { if (disconnected != null) disconnected.run(); }
        }
    }

    private void unsubscribe() {
        try { stop.run(); }
        catch (RemoteException | RuntimeException ignored) { /* Already gone or never registered. */ }
        finally { binder.unlinkToDeath(this, 0); }
    }

    @Override public void close() {
        if (closed.compareAndSet(false, true)) unsubscribe();
    }
}
