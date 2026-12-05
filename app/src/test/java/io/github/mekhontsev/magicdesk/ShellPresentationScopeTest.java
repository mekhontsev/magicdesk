package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ShellPresentationScopeTest {
    @Test public void commitsAreImmutableDistinctAndWorkspaceLocal() {
        var scope = new ShellPresentationScope();
        var other = new ShellPresentationScope();
        var calls = new ArrayList<Boolean>();
        Runnable listener = () -> calls.add(scope.visible(ShellSurface.Layer.TOP));
        scope.listen(listener);
        scope.listen(listener);
        var next = new java.util.HashSet<ShellSurface.Layer>();
        next.add(ShellSurface.Layer.BOTTOM);
        scope.update(next);
        next.add(ShellSurface.Layer.TOP);
        assertFalse(scope.visible(ShellSurface.Layer.TOP));
        assertTrue(other.visible(ShellSurface.Layer.TOP));
        scope.update(Set.of(ShellSurface.Layer.BOTTOM));
        scope.unlisten(listener);
        scope.update(next);
        assertEquals(List.of(false), calls);
    }

    @Test public void reentrantClosureDoesNotDeliverSupersededEmptyState() {
        var scope = new ShellPresentationScope();
        var calls = new ArrayList<Boolean>();
        scope.listen(scope::close);
        scope.listen(() -> calls.add(scope.isClosed()));
        scope.update(Set.of());
        scope.close();
        assertEquals(List.of(true), calls);
        assertThrows(IllegalStateException.class, () -> scope.update(Set.of()));
        assertThrows(IllegalStateException.class, () -> scope.listen(() -> {}));
    }

    @Test public void failingCloseListenerCannotStrandOtherOwners() {
        var scope = new ShellPresentationScope();
        var first = new IllegalStateException("first");
        var last = new AssertionError("last");
        var calls = new ArrayList<Boolean>();
        scope.listen(() -> { throw first; });
        scope.listen(() -> calls.add(scope.isClosed()));
        scope.listen(() -> { throw last; });
        assertSame(first, assertThrows(IllegalStateException.class, scope::close));
        assertArrayEquals(new Throwable[] { last }, first.getSuppressed());
        scope.close();
        assertEquals(List.of(true), calls);
    }

    @Test public void replacedRegistrationDoesNotReceiveOldPublication() {
        var scope = new ShellPresentationScope();
        var calls = new ArrayList<Boolean>();
        Runnable subscriber = () -> calls.add(scope.isClosed());
        Runnable replace = () -> { scope.unlisten(subscriber); scope.listen(subscriber); };
        scope.listen(replace);
        scope.listen(subscriber);
        scope.update(Set.of());
        scope.unlisten(replace);
        scope.close();
        assertEquals(List.of(true), calls);
    }
}
