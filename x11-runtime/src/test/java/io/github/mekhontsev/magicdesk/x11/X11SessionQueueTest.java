package io.github.mekhontsev.magicdesk.x11;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import static org.junit.Assert.*;

public final class X11SessionQueueTest {
    @Test public void ownerClosePreservesOrderAndDrainsBeforeDestroy() {
        var pending = new java.util.ArrayDeque<Runnable>();
        var order = new ArrayList<String>();
        var commands = new X11SessionQueue(() -> true, pending::add, () -> order.add("destroy"));
        commands.post(() -> order.add("accepted"));
        commands.close();
        commands.post(() -> order.add("too late"));
        assertThrows(IllegalStateException.class, () -> commands.dispatch(() -> null, false));
        assertTrue(order.isEmpty());
        while (!pending.isEmpty()) pending.remove().run();
        assertEquals(List.of("accepted", "destroy"), order);
    }

    @Test public void externalCloseWaitsButOwnerCanReenterDuringTeardown() throws Exception {
        var owner = new AtomicReference<Thread>();
        var pending = new LinkedBlockingQueue<Runnable>();
        var ref = new AtomicReference<X11SessionQueue>();
        var count = new AtomicInteger();
        var queue = new X11SessionQueue(() -> Thread.currentThread() == owner.get(), pending::add, () -> {
            ref.get().close();
            ref.get().dispatch(() -> { throw new AssertionError("closed resource reused"); }, true);
            count.incrementAndGet();
        });
        ref.set(queue);
        var closed = start(() -> { Thread.currentThread().interrupt(); queue.close(); return Thread.interrupted(); });
        var destroy = pending.poll(3, TimeUnit.SECONDS);
        assertNotNull(destroy);
        assertFalse(closed.isDone());
        var drained = start(() -> {
            owner.set(Thread.currentThread());
            queue.close();
            destroy.run();
            return true;
        });
        assertTrue(drained.get(3, TimeUnit.SECONDS));
        assertTrue(closed.get(3, TimeUnit.SECONDS));
        queue.close();
        assertEquals(1, count.get());
    }

    private static <T> FutureTask<T> start(java.util.concurrent.Callable<T> work) {
        var task = new FutureTask<>(work);
        var thread = new Thread(task);
        thread.setDaemon(true);
        thread.start();
        return task;
    }
}
