package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.SystemClock;

import java.io.IOException;

/** Binder delivery for one operation. A later callback cannot revive a lost binding. */
final class OneShotServiceBinding implements ServiceConnection {
    private IBinder binder;
    private String failure;

    @Override public synchronized void onServiceConnected(ComponentName name, IBinder service) {
        if (failure != null) return;
        if (service == null) onNullBinding(name);
        else if (binder == null) {
            binder = service;
            notifyAll();
        }
    }

    @Override public void onServiceDisconnected(ComponentName name) { fail("service disconnected"); }
    @Override public void onNullBinding(ComponentName name) { fail("service rejected binding"); }
    @Override public void onBindingDied(ComponentName name) { fail("service binding died"); }

    private synchronized void fail(String message) {
        if (failure == null) failure = message;
        binder = null;
        notifyAll();
    }

    synchronized void checkConnection() throws IOException {
        if (failure != null) throw new IOException(failure);
    }

    synchronized IBinder await(long timeout, EventDrivenWaits.Reason reason)
            throws IOException, InterruptedException {
        final long deadline = SystemClock.uptimeMillis() + timeout;
        while (binder == null) {
            checkConnection();
            final long remaining = deadline - SystemClock.uptimeMillis();
            if (remaining <= 0) throw new IOException("service binding timed out");
            // EVENT_WAIT: Binder delivery or binding loss; expiry fails this attempt.
            EventDrivenWaits.await(this, reason, remaining);
        }
        return binder;
    }
}
