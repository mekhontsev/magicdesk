package io.github.mekhontsev.magicdesk;

import org.junit.Test;
import static org.junit.Assert.*;

public final class ToolLaunchTargetTest {
    @Test public void autoUsesPhoneWithoutDesktop() {
        final var target = ToolLaunchTarget.resolve("auto", -1, java.util.Set.of());
        assertEquals(0, target.displayId);
        assertFalse(target.desktop);
    }

    @Test public void autoUsesOnlyMatchingDesktop() {
        assertTrue(ToolLaunchTarget.resolve("auto", -1, java.util.Set.of(4)).desktop);
        assertTrue(ToolLaunchTarget.resolve("auto", 4, java.util.Set.of(4)).desktop);
        assertFalse(ToolLaunchTarget.resolve("auto", 0, java.util.Set.of(4)).desktop);
        assertFalse(ToolLaunchTarget.resolve("auto", 5, java.util.Set.of(4)).desktop);
    }

    @Test public void ordinaryDisplayDoesNotNeedDesktop() {
        final var target = ToolLaunchTarget.resolve("display", 3, java.util.Set.of());
        assertEquals(3, target.displayId);
        assertFalse(target.desktop);
    }

    @Test public void independentAppsCanShareDisplayWithDesktop() {
        assertFalse(ToolLaunchTarget.resolve("display", 3, java.util.Set.of(3)).desktop);
        assertFalse(ToolLaunchTarget.resolve("phone", -1, java.util.Set.of(0)).desktop);
    }

    @Test public void managedLaunchRequiresDesktop() {
        assertThrows(IllegalStateException.class, () -> ToolLaunchTarget.resolve("desktop", 3, java.util.Set.of(4)));
        assertThrows(IllegalStateException.class, () -> ToolLaunchTarget.resolve("desktop", -1, java.util.Set.of()));
    }

    @Test public void requiresUnambiguousDestination() {
        assertThrows(IllegalArgumentException.class, () -> ToolLaunchTarget.resolve("auto", -2, java.util.Set.of()));
        assertThrows(IllegalArgumentException.class, () -> ToolLaunchTarget.resolve("display", -1, java.util.Set.of()));
        assertThrows(IllegalArgumentException.class, () -> ToolLaunchTarget.resolve("phone", 3, java.util.Set.of()));
        assertThrows(IllegalArgumentException.class, () -> ToolLaunchTarget.resolve("other", -1, java.util.Set.of()));
    }

    private static boolean failLookup() { throw new AssertionError("unexpected workspace lookup"); }

    @Test public void readsOnlyTheStateNeededForTheRequestedPlacement() {
        var reads = new java.util.ArrayList<Integer>();
        java.util.function.IntPredicate one = id -> { reads.add(id); return id == 4; };
        java.util.function.Supplier<java.util.Set<Integer>> all = () -> { reads.add(-1); return java.util.Set.of(4); };
        assertFalse(ToolLaunchTarget.resolve("display", 4, one, all).desktop);
        assertFalse(ToolLaunchTarget.resolve("phone", -1, one, all).desktop);
        assertThrows(IllegalArgumentException.class, () -> ToolLaunchTarget.resolve("other", -1, one, all));
        assertTrue(reads.isEmpty());
        assertTrue(ToolLaunchTarget.resolve("auto", 4, one, all).desktop);
        assertThrows(IllegalStateException.class, () -> ToolLaunchTarget.resolve("desktop", 7, one, all));
        assertEquals(java.util.List.of(4, 7), reads);
        assertTrue(ToolLaunchTarget.resolve("desktop", -1, one, all).desktop);
        assertTrue(ToolLaunchTarget.resolve("auto", -1, one, all).desktop);
        assertEquals(java.util.List.of(4, 7, -1, -1), reads);
    }

    @Test public void ownershipIsCheckedAgainBeforeDispatch() {
        final var ordinary = ToolLaunchTarget.resolve("auto", 0, java.util.Set.of());
        ordinary.requireCurrent(id -> failLookup());
        final var desktop = ToolLaunchTarget.resolve("desktop", 3, java.util.Set.of(3));
        desktop.requireCurrent(id -> id == 3);
        assertThrows(IllegalStateException.class, () -> desktop.requireCurrent(id -> false));
        assertThrows(IllegalStateException.class, () -> desktop.requireCurrent(id -> id == 0));
    }
}
