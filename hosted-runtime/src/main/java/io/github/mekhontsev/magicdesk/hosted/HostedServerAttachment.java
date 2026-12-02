package io.github.mekhontsev.magicdesk.hosted;

import android.os.DeadObjectException;
import android.os.IBinder;
import android.os.RemoteException;

/** One host-side death subscription and the corresponding protocol retain. */
public final class HostedServerAttachment implements IBinder.DeathRecipient {
    @FunctionalInterface public interface Retain { void run() throws RemoteException; }

    private final Runnable disconnected;
    private IBinder linked;
    private boolean ended;

    public HostedServerAttachment(Runnable disconnected) { this.disconnected = disconnected; }

    public void attach(IBinder binder, Retain retain) throws RemoteException {
        synchronized (this) {
            if (ended || linked != null) throw new IllegalStateException("Server attachment is unavailable");
            binder.linkToDeath(this, 0);
            linked = binder;
        }
        try {
            retain.run();
            synchronized (this) { if (ended) throw new DeadObjectException(); }
        } catch (RemoteException | RuntimeException error) {
            try { detach(); } catch (RuntimeException cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }
    }

    /** Returns true only to the caller revoking a live subscription. */
    public boolean detach() {
        IBinder binder;
        synchronized (this) {
            ended = true;
            binder = linked;
            linked = null;
        }
        return binder != null && binder.unlinkToDeath(this, 0);
    }

    @Override public void binderDied() {
        synchronized (this) {
            if (linked == null) return;
            ended = true;
            linked = null;
        }
        disconnected.run();
    }
}
