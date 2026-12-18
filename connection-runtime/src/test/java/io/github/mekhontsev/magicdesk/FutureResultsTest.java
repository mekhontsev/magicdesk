package io.github.mekhontsev.magicdesk;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.Test;
import static org.junit.Assert.*;

public class FutureResultsTest {
    @Test public void observersCannotSetOrCancelTheOwnersResult() {
        var owner = new CompletableFuture<String>();
        var observer = FutureResults.view(owner);
        assertTrue(FutureResults.view(owner).cancel(false));
        assertTrue(FutureResults.view(owner).complete("unrelated"));
        assertFalse(owner.isDone());
        owner.complete("ready");
        assertEquals("ready", observer.join());
        assertEquals("ready", FutureResults.view(owner).join());
    }

    @Test public void observersSeeEarlyAndLateFailuresWithOriginalCause() {
        var cause = new IllegalStateException();
        var owner = new CompletableFuture<Void>();
        var observer = FutureResults.view(owner);
        owner.completeExceptionally(cause);
        assertSame(cause, assertThrows(CompletionException.class, observer::join).getCause());
        assertSame(cause, assertThrows(CompletionException.class, FutureResults.view(FutureResults.failed(cause))::join).getCause());
    }
}
