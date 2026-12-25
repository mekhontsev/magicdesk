package io.github.mekhontsev.magicdesk.documents;

import static org.junit.Assert.*;

import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public final class LinuxFileAccessTest {
    private static final String STORE = "app:10100:/library/instance";

    @Test public void activeRequestRejectsTheWholeReservationWithoutClosingIdlePeers() throws Exception {
        var first = LinuxFileAccess.start(STORE, () -> fail("Closed idle peer"));
        var second = LinuxFileAccess.start(STORE, () -> fail("Closed active helper"));
        try {
            first.idle();
            assertThrows(IOException.class, () -> LinuxFileAccess.exclusive(STORE));
            assertTrue(first.resume());
            try (var otherUid = LinuxFileAccess.exclusive("shell:2000:/library/instance");
                 var otherStore = LinuxFileAccess.exclusive("app:10100:/library/other")) {
                assertThrows(IOException.class, () -> LinuxFileAccess.exclusive(STORE));
            }
        } finally {
            first.exited();
            second.exited();
        }
    }

    @Test public void admissionWaitsForEveryExitAndFencesRefreshUntilReleased() throws Exception {
        var disconnected = new CountDownLatch(2);
        var first = LinuxFileAccess.start(STORE, disconnected::countDown);
        var second = LinuxFileAccess.start(STORE, disconnected::countDown);
        first.idle();
        second.idle();
        var request = new FutureTask<>(() -> LinuxFileAccess.exclusive(STORE));
        new Thread(request).start();
        try {
            // EVENT_WAIT: both channels were closed, but processes still hold the native locks.
            assertTrue(disconnected.await(5, TimeUnit.SECONDS));
            assertFalse(first.resume());
            assertThrows(IOException.class, () -> LinuxFileAccess.start(STORE, () -> {}));
            first.exited();
            assertFalse(request.isDone());
            second.exited();
            // EVENT_WAIT: exit of the second helper completes admission.
            Closeable reservation = request.get(5, TimeUnit.SECONDS);
            try (reservation) {
                assertThrows(IOException.class, () -> LinuxFileAccess.start(STORE, () -> {}));
                assertThrows(IOException.class, () -> LinuxFileAccess.exclusive(STORE));
            }
            try (var next = LinuxFileAccess.exclusive(STORE)) {
                reservation.close();
                assertThrows(IOException.class, () -> LinuxFileAccess.start(STORE, () -> {}));
            }
            LinuxFileAccess.start(STORE, () -> {}).exited();
        } finally {
            first.exited();
            second.exited();
        }
    }

    @Test public void commandExitHandsOffToAnotherHelperOrCommandOnlyAfterEof() throws Exception {
        for (boolean helper : new boolean[]{false,true}) {
            try (var owner=LinuxFileAccess.command(STORE)) {
                var next=new FutureTask<Void>(() -> {
                    if (helper) LinuxFileAccess.start(STORE,()->{}).exited();
                    else try (var command=LinuxFileAccess.command(STORE)) { }
                    return null;
                });
                new Thread(next).start();
                // EVENT_WAIT: neither a grant nor a spurious busy error may precede EOF.
                assertThrows(java.util.concurrent.TimeoutException.class,()->next.get(50,TimeUnit.MILLISECONDS));
                try (var independent=LinuxFileAccess.exclusive("other")) { owner.close(); }
                // EVENT_WAIT: EOF makes the same scope available without a retry.
                next.get(5,TimeUnit.SECONDS);
            }
        }
    }

    @Test public void interruptReopensAdmissionButDoesNotReviveARetiredHelper() throws Exception {
        var helper = LinuxFileAccess.start(STORE, () -> Thread.currentThread().interrupt());
        helper.idle();
        try {
            assertThrows(IOException.class, () -> LinuxFileAccess.exclusive(STORE));
            assertTrue(Thread.interrupted());
            assertFalse(helper.resume());
            LinuxFileAccess.start(STORE, () -> {}).exited();
        } finally {
            Thread.interrupted();
            helper.exited();
        }
    }
}
