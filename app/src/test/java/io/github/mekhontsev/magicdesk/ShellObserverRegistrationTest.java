package io.github.mekhontsev.magicdesk;

import android.os.IBinder;
import android.os.RemoteException;
import java.io.Closeable;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ShellObserverRegistrationTest {
    enum Fault { NONE, LINK_REJECTED, DEAD_DURING_LINK, DEAD_DURING_START, PARTIAL_START }

    static <T> T fake(Class<T> type, InvocationHandler calls) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, calls));
    }

    static final class Remote {
        final Fault fault;
        final IBinder binder;
        IBinder.DeathRecipient death;
        int starts, stops, unlinks, notifications;
        boolean liveObserver;
        boolean binderAlive = true;

        Remote(Fault fault) {
            this.fault = fault;
            binder = fake(IBinder.class, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "linkToDeath" -> {
                        if (fault == Fault.LINK_REJECTED) throw new RemoteException("link");
                        death = (IBinder.DeathRecipient) args[0];
                        if (fault == Fault.DEAD_DURING_LINK) die();
                        return null;
                    }
                    case "unlinkToDeath" -> { unlinks++; return true; }
                    case "isBinderAlive" -> { return binderAlive; }
                    default -> throw new AssertionError(method);
                }
            });
        }
        void die() { binderAlive = false; liveObserver = false; death.binderDied(); }
        void start() {
            starts++;
            liveObserver = true;
            if (fault == Fault.DEAD_DURING_START) die();
            if (fault == Fault.PARTIAL_START) throw new IllegalStateException("partial");
        }
        void stop() { stops++; liveObserver = false; }

        Closeable open() throws RemoteException {
            return ShellObserverRegistration.open(binder, this::start, this::stop, () -> notifications++);
        }
    }

    @Test public void deathDuringLinkDoesNotStartAgainstDeadService() {
        var remote = new Remote(Fault.DEAD_DURING_LINK);
        assertThrows(RemoteException.class, remote::open);
        assertEquals(1, remote.notifications);
        assertEquals(0, remote.starts);
        assertEquals(0, remote.stops);
    }
    @Test public void deathDuringStartDoesNotIssueRollbackToDeadService() {
        var remote = new Remote(Fault.DEAD_DURING_START);
        assertThrows(RemoteException.class, remote::open);
        assertEquals(1, remote.starts);
        assertEquals(1, remote.notifications);
        assertEquals(0, remote.stops);
        assertFalse(remote.liveObserver);
    }
    @Test public void failedLinkHasNothingToUndo() {
        var remote = new Remote(Fault.LINK_REJECTED);
        assertThrows(RemoteException.class, remote::open);
        assertEquals(0, remote.starts + remote.stops + remote.unlinks + remote.notifications);
    }
    @Test public void partialRemoteStartIsRolledBackExactlyOnce() {
        var remote = new Remote(Fault.PARTIAL_START);
        assertThrows(IllegalStateException.class, remote::open);
        assertFalse(remote.liveObserver);
        assertEquals(1, remote.starts);
        assertEquals(1, remote.stops);
        assertEquals(1, remote.unlinks);
        assertEquals(0, remote.notifications);
    }
    @Test public void closeAndLateDeathDoNotRepeatDisposal() throws Exception {
        var remote = new Remote(Fault.NONE);
        var handle = remote.open();
        assertTrue(remote.liveObserver);
        handle.close(); remote.die(); handle.close();
        assertEquals(0, remote.notifications);
        assertEquals(1, remote.stops);
        assertEquals(1, remote.unlinks);
    }
    @Test public void oversizedTaskReplyDoesNotDisconnectLiveObserver() throws Exception {
        var remote = new Remote(Fault.NONE);
        var service = fake(IShellCommandService.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "asBinder" -> { return remote.binder; }
                case "startTaskObserver" -> remote.start();
                case "stopTaskObserver" -> remote.stop();
                case "inspectTaskWindow" -> throw new android.os.TransactionTooLargeException();
                default -> throw new AssertionError(method);
            }
            return null;
        });
        try (var handle = ShellTaskObserverHandle.open(service, 1, null, null, () -> remote.notifications++)) {
            assertThrows(java.io.IOException.class, () -> handle.inspectTaskWindow(1, 3));
            assertFalse(handle.isClosed());
            assertTrue(remote.liveObserver);
        }
        assertEquals(0, remote.notifications);
        assertEquals(1, remote.stops);
    }
    @Test public void lostTransportDropsALiveRegistrationButDoesNotCallADeadPeer() throws Exception {
        for (boolean alive : new boolean[]{true, false}) {
            var remote = new Remote(Fault.NONE);
            var owner = (ShellObserverRegistration) remote.open();
            remote.binderAlive = alive;
            owner.transportFailed(new android.os.DeadObjectException());
            remote.die();
            owner.close();
            assertTrue(owner.isClosed());
            assertEquals(1, remote.notifications);
            assertEquals(alive ? 1 : 0, remote.stops);
            assertEquals(alive ? 1 : 0, remote.unlinks);
        }
    }
}
