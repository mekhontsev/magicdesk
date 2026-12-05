package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public final class DbusSubscriptionsTest {
    private static class Peer implements DbusSubscriptions.Peer {
        final List<String> calls = new ArrayList<>();
        boolean live = true;
        @Override public boolean alive() { return live; }
        @Override public synchronized void changeMatch(boolean add, int bus, String rule, int timeout) throws IOException {
            calls.add((add ? "+" : "-") + bus + rule);
        }
    }

    @Test(timeout = 10000) public void pendingAddDoesNotBlockOtherPeersOrOutliveClosure() throws Exception {
        var started = new CountDownLatch(1);
        var reply = new CountDownLatch(1);
        var slow = new Peer() {
            @Override public void changeMatch(boolean add, int bus, String rule, int timeout) throws IOException {
                super.changeMatch(add, bus, rule, timeout);
                if (add) {
                    started.countDown();
                    try { assertTrue(reply.await(5, TimeUnit.SECONDS)); }
                    catch (InterruptedException e) { throw new AssertionError(e); }
                }
            }
        };
        var fast = new Peer();
        var worker = Executors.newSingleThreadExecutor();
        try (var scope = new DbusSubscriptions()) {
            var pending = worker.submit(() -> scope.subscribe(slow, 1, "slow", 5000));
            assertTrue(started.await(2, TimeUnit.SECONDS));
            var id = scope.subscribe(fast, 2, "fast", 1000);
            assertThrows(IllegalArgumentException.class, () -> scope.release(slow, id, 500));
            for (int i=1; i<31; ++i) scope.subscribe(fast, 2, "fast", 1000);
            assertThrows(IOException.class, () -> scope.subscribe(fast, 0, "over limit", 500));
            scope.close();
            assertEquals(62, fast.calls.size());
            assertThrows(IOException.class, () -> scope.subscribe(fast, 1, "closed", 500));
            reply.countDown();
            assertTrue(assertThrows(ExecutionException.class, () -> pending.get(2, TimeUnit.SECONDS)).getCause() instanceof IOException);
            assertEquals(List.of("+1slow","-1slow"), slow.calls);
        } finally {
            reply.countDown();
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(2, TimeUnit.SECONDS));
        }
    }

    @Test public void releaseRetriesOnlyItsOwnUnacknowledgedRule() throws Exception {
        var peer = new Peer() {
            boolean failed;
            @Override public void changeMatch(boolean add, int bus, String rule, int timeout) throws IOException {
                super.changeMatch(add, bus, rule, timeout);
                if (!add && !failed) { failed = true; throw new IOException("busy"); }
            }
        };
        try (var scope = new DbusSubscriptions()) {
            String id = scope.subscribe(peer, 1, "rule", 50);
            assertThrows(IOException.class, () -> scope.release(peer, id, 50));
            scope.release(peer, id, 50);
            assertThrows(IllegalArgumentException.class, () -> scope.release(peer, id, 50));
        }
        assertEquals(List.of("+1rule","-1rule","-1rule"), peer.calls);
    }
}
