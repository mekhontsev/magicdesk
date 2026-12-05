package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public final class OperationResourcesTest {
    @Test public void completionBeforeAttachAndRepeatedCloseReleaseOnce() {
        var resources = new OperationResources();
        var slot = resources.reserve();
        var calls = new AtomicInteger();
        slot.close();
        slot.attach(calls::incrementAndGet);
        resources.close();
        slot.close();
        assertEquals(1, calls.get());
    }

    @Test public void cancellationBeforeStartupOwnsTheLateResource() {
        var resources = new OperationResources();
        var slot = resources.reserve();
        var calls = new AtomicInteger();
        resources.close();
        slot.attach(calls::incrementAndGet);
        resources.reserve().attach(calls::incrementAndGet);
        resources.close();
        assertEquals(2, calls.get());
    }

    @Test public void lateAttachInsideDependentTeardownDoesNotJoinClosedScope() {
        var scope = new OperationResources();
        var pending = scope.reserve();
        var calls = new AtomicInteger();
        scope.reserve().attach(() -> {
            pending.attach(calls::incrementAndGet);
            assertEquals(1, calls.get());
        });
        scope.close();
        assertEquals(1, calls.get());
    }

    @Test public void completedResourcesAreRemovedAndDependentsCloseFirst() {
        var resources = new OperationResources();
        List<String> order = new ArrayList<>();
        resources.reserve().attach(() -> order.add("server"));
        var done = resources.reserve();
        done.attach(() -> order.add("done"));
        resources.reserve().attach(() -> order.add("client"));
        done.close();
        resources.close();
        assertEquals(List.of("done", "client", "server"), order);
    }

    @Test public void brokenCleanupReportsFailuresAfterReleasingEveryOwner() {
        var resources = new OperationResources();
        var calls = new AtomicInteger();
        var first = new AssertionError("first");
        var second = new IllegalStateException("second");
        resources.reserve().attach(calls::incrementAndGet);
        resources.reserve().attach(() -> { throw second; });
        resources.reserve().attach(() -> { throw first; });
        assertSame(first, assertThrows(AssertionError.class, resources::close));
        assertArrayEquals(new Throwable[]{second}, first.getSuppressed());
        resources.close();
        assertEquals(1, calls.get());
    }
}
