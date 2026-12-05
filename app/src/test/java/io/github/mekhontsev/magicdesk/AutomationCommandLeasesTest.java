package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.io.IOException;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

public class AutomationCommandLeasesTest {
    @Test public void closingOneOwnerRevokesOnlyItsClientsAndCleansOnce() throws Exception {
        try (var leases = new AutomationCommandLeases<Runnable>(Runnable::run)) {
            var closed = new AtomicInteger(); var owner = new Socket(); var client = new Socket();
            var first = leases.create(owner, () -> true, closed::incrementAndGet);
            var second = leases.create(new Socket(), () -> true, () -> {});
            assertNotEquals(first.key, second.key);
            assertSame(first, leases.acquire(first.key, client));
            first.close(); first.close();
            assertTrue(owner.isClosed()); assertTrue(client.isClosed()); assertEquals(1, closed.get());
            assertThrows(IOException.class, first::requireActive);
            assertThrows(IOException.class, () -> leases.acquire(first.key, new Socket()));
            second.requireActive();
        }
    }
    @Test public void serviceReplacementRejectsExistingAndNewRequests() throws Exception {
        try (var leases = new AutomationCommandLeases<Runnable>(Runnable::run)) {
            var valid = new AtomicBoolean(true);
            var lease = leases.create(new Socket(), valid::get, () -> {});
            lease.requireActive(); valid.set(false);
            assertThrows(IOException.class, lease::requireActive);
            assertThrows(IOException.class, () -> leases.acquire(lease.key, new Socket()));
        }
    }
    @Test public void lifetimeRegistryIsBoundedAndRuntimeClosureIsFinal() throws Exception {
        var leases = new AutomationCommandLeases<Runnable>(Runnable::run);
        for (int i=0;i<32;i++) leases.create(new Socket(), () -> true, () -> {});
        assertThrows(IOException.class, () -> leases.create(new Socket(), () -> true, () -> {}));
        leases.close();
        assertThrows(IOException.class, () -> leases.create(new Socket(), () -> true, () -> {}));
    }

    @Test public void failedOwnerCleanupDoesNotLeaveOtherOwnersOrSocketsLive() throws Exception {
        var leases = new AutomationCommandLeases<Runnable>(Runnable::run);
        var failures = new java.util.ArrayList<RuntimeException>();
        var owners = new java.util.ArrayList<Socket>();
        var clients = new java.util.ArrayList<Socket>();
        for (int i = 0; i < 3; i++) {
            var owner = new Socket(); owners.add(owner);
            var client = new Socket(); clients.add(client);
            var error = new IllegalStateException("owner " + i);
            var lease = leases.create(owner, () -> true, () -> { failures.add(error); throw error; });
            leases.acquire(lease.key, client);
        }
        var error = assertThrows(IllegalStateException.class, leases::close);
        assertEquals(3, failures.size());
        assertSame(failures.get(0), error);
        assertEquals(failures.subList(1, 3), java.util.List.of(error.getSuppressed()));
        assertTrue(owners.stream().allMatch(Socket::isClosed));
        assertTrue(clients.stream().allMatch(Socket::isClosed));
        leases.close();
        assertEquals(3, failures.size());
    }

    @Test public void closureRevokesAllKeysBeforeCallingAnyOwner() throws Exception {
        var leases = new AutomationCommandLeases<Runnable>(Runnable::run);
        var other = new java.util.concurrent.atomic.AtomicReference<AutomationCommandLeases<Runnable>.Lease>();
        var secondResource = new AtomicInteger();
        leases.create(new Socket(), () -> true, () -> {
            assertThrows(IOException.class, () -> other.get().requireActive());
            assertThrows(IOException.class, () -> leases.acquire(other.get().key, new Socket()));
        });
        Runnable resource = secondResource::incrementAndGet;
        other.set(leases.create(new Socket(), () -> true, resource));
        assertSame(resource, other.get().requireActive());
        leases.close();
        assertEquals(1, secondResource.get());
    }
}
