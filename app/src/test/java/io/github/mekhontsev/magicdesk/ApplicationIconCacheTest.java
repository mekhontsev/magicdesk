package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.Test;

public final class ApplicationIconCacheTest {
    private final List<List<String>> requests = new ArrayList<>();
    private final List<Consumer<Map<String, String>>> pending = new ArrayList<>();
    private final ArrayDeque<Runnable> dispatched = new ArrayDeque<>();
    private int changes;
    private final ApplicationIconCache<String, String> cache = new ApplicationIconCache<>(2, 2, (keys, complete) -> {
        requests.add(keys);
        pending.add(complete);
    }, dispatched::add);

    private Runnable watch(String key) { return cache.subscribe(key, () -> changes++); }
    private void drain() { while (!dispatched.isEmpty()) dispatched.remove().run(); }

    @Test public void brokenViewDoesNotSkipNeighboursRefreshOrNextBatch() {
        cache.subscribe("a", () -> { throw new IllegalStateException("view detached"); });
        watch("a"); watch("b"); watch("c");
        drain();
        pending.get(0).accept(Map.of()); drain();
        assertEquals(List.of("c"), requests.get(1));
        assertEquals(2, changes);
        cache.reset(); drain();
        assertEquals(5, changes);
        assertEquals(List.of("a", "b"), requests.get(2));
    }

    @Test public void rejectedSubscriptionLeavesNoDemandAndAllowsRetry() {
        var reject = new java.util.concurrent.atomic.AtomicBoolean(true);
        var cache = new ApplicationIconCache<String,String>(2, 0, (keys, done) -> requests.add(keys), run -> {
            if (reject.getAndSet(false)) throw new java.util.concurrent.RejectedExecutionException();
            dispatched.add(run);
        });
        assertThrows(java.util.concurrent.RejectedExecutionException.class,
                () -> cache.subscribe("unattached", () -> fail("leaked subscription")));
        cache.subscribe("current", () -> { }); drain();
        assertEquals(List.of(List.of("current")), requests);
    }

    @Test public void cancelledListenerInTheCurrentNotificationNeverRuns() {
        for (boolean reset : new boolean[]{false,true}) {
            Runnable[] closeSecond = new Runnable[1];
            Runnable closeFirst = cache.subscribe("same", () -> closeSecond[0].run());
            closeSecond[0] = cache.subscribe("same", () -> fail("released consumer notified"));
            drain();
            if (reset) cache.reset();
            else pending.get(pending.size() - 1).accept(Map.of("same","pixels"));
            closeFirst.run();
            cache.reset(); drain();
        }
    }

    @Test public void inlineOneShotUnsubscribesBeforeDeliveryEvenWhenNoArtworkExists() {
        var cache = new ApplicationIconCache<String,String>(1, 0, (keys, complete) -> {
            requests.add(keys); complete.accept(Map.of());
        }, Runnable::run);
        var values = new ArrayList<String>();
        var close = cache.request("absent", values::add);
        assertEquals(java.util.Collections.singletonList(null), values);
        assertTrue(cache.snapshot().isEmpty());
        close.run();
        cache.reset();
        assertEquals(List.of(List.of("absent")), requests);
    }

    @Test public void cancelledOneShotDoesNotPreventJoinedReadersFromReceivingTheResult() {
        cache.request("art", ignored -> fail("cancelled request")).run();
        var values = new ArrayList<String>();
        cache.request("art", values::add); drain();
        pending.get(0).accept(Map.of("art", "pixels")); drain();
        cache.request("art", values::add);
        assertEquals(List.of("pixels", "pixels"), values);
        assertEquals(1, requests.size());
    }

    @Test public void independentConsumersCoalesceWithoutCatalogAndCacheMisses() {
        watch("gimp"); watch("firefox"); watch("missing"); watch("gimp");
        assertTrue(requests.isEmpty());
        drain();
        assertEquals(List.of(List.of("gimp", "firefox")), requests);
        pending.get(0).accept(Map.of("gimp", "pixels", "firefox", "browser"));
        assertEquals(3, changes);
        drain();
        assertEquals(List.of("missing"), requests.get(1));
        pending.get(1).accept(Map.of()); drain();
        var snapshot = cache.snapshot();
        watch("missing");
        assertTrue("a cached miss scheduled more UI work", dispatched.isEmpty());
        drain();
        assertEquals(2, requests.size());
        assertSame(snapshot, cache.snapshot());
        assertEquals("pixels", snapshot.get("gimp"));
        assertTrue(snapshot.containsKey("missing"));
        assertNull(snapshot.get("missing"));
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
    }

    @Test public void resetRetainsDemandButDiscardsOldEndpointCompletion() {
        watch("gimp"); drain();
        cache.reset(); drain();
        int notifications = changes;
        pending.get(0).accept(Map.of("gimp", "wrong endpoint"));
        assertTrue(cache.snapshot().isEmpty());
        assertEquals(notifications, changes);
        pending.get(1).accept(Map.of("gimp", "current endpoint")); drain();
        assertEquals("current endpoint", cache.snapshot().get("gimp"));
        assertEquals(notifications + 1, changes);
    }

    @Test public void detachDoesNotCancelOtherConsumerOrDeliverToRecycledView() {
        Runnable detached = watch("gimp");
        watch("gimp"); drain();
        detached.run(); detached.run();
        pending.get(0).accept(Map.of("gimp", "pixels")); drain();
        assertEquals(1, changes);
        assertEquals("pixels", cache.snapshot().get("gimp"));
    }

    @Test public void detachBeforeDispatchDoesNotLoadAnything() {
        watch("gone").run(); drain();
        assertTrue(requests.isEmpty());
    }

    @Test public void refreshRetriesFailuresWithoutBusyLoop() {
        watch("temporary failure"); drain();
        pending.get(0).accept(Map.of()); drain();
        assertEquals(1, requests.size());
        cache.reset(); drain();
        pending.get(1).accept(Map.of("temporary failure", "pixels")); drain();
        assertEquals("pixels", cache.snapshot().get("temporary failure"));
    }

    @Test public void unusedCacheIsBoundedAndActiveArtworkRemainsPinned() {
        var active = watch("active"); drain();
        pending.get(0).accept(Map.of("active", "pixels")); drain();
        for (int i = 1; i <= 5; i++) {
            String key = "idle" + i;
            var release = watch(key); drain();
            pending.get(i).accept(Map.of(key, "pixels")); drain(); release.run();
        }
        assertEquals(3, cache.snapshot().size());
        assertTrue(cache.snapshot().containsKey("active"));
        assertTrue(cache.snapshot().containsKey("idle5"));
        assertFalse(cache.snapshot().containsKey("idle1"));
        active.run();
        assertEquals(2, cache.snapshot().size());
    }

    @Test public void duplicateCompletionCannotOverwritePixelsOrStartConcurrentBatch() {
        watch("first"); drain();
        pending.get(0).accept(Map.of("first", "correct")); drain();
        watch("second"); drain();
        pending.get(0).accept(Map.of("first", "stale")); drain();
        assertEquals("correct", cache.snapshot().get("first"));
        assertEquals(2, requests.size());
        pending.get(1).accept(Map.of("second", "correct")); drain();
        assertEquals("correct", cache.snapshot().get("second"));
    }

    @Test public void loaderFailureIsCachedUntilExplicitRefresh() {
        int[] attempts = {0};
        var failed = new ApplicationIconCache<String, String>(4, 2, (keys, complete) -> {
            attempts[0]++;
            throw new IllegalStateException("source lost");
        }, dispatched::add);
        failed.subscribe("one", () -> { }); drain();
        assertEquals(1, attempts[0]);
        assertTrue(failed.snapshot().containsKey("one"));
        failed.reset(); drain();
        assertEquals(2, attempts[0]);
    }
}
