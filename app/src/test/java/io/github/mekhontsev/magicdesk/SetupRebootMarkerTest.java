package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import java.util.function.IntSupplier;
import org.junit.Test;

public final class SetupRebootMarkerTest {
    private static final String UNKNOWN = "unknown-current-boot";
    private static final IntSupplier UNUSED = () -> { throw new AssertionError("unexpected settings read"); };

    @Test public void firstEvidenceIsNotAReboot() {
        assertEquals("", SetupRebootMarker.observe("", "", UNUSED));
        assertEquals(UNKNOWN, SetupRebootMarker.observe(UNKNOWN, "", () -> -1));
        String first = SetupRebootMarker.observe(UNKNOWN, "boot-a", UNUSED);
        assertEquals("boot-a", first);
        assertEquals(first, SetupRebootMarker.observe(first, "", UNUSED));
        assertEquals(first, SetupRebootMarker.observe(first, "boot-a", UNUSED));
        assertEquals("", SetupRebootMarker.observe(first, "boot-b", UNUSED));
    }

    @Test public void countBaselineUsesOnlyCountEvenIfKernelIdBecomesReadable() {
        String first = SetupRebootMarker.observe(UNKNOWN, "", () -> 0);
        assertEquals("count:0", first);
        assertEquals(first, SetupRebootMarker.observe(first, "boot-a", () -> -1));
        assertEquals(first, SetupRebootMarker.observe(first, "boot-a", () -> 0));
        assertEquals("", SetupRebootMarker.observe(first, "boot-b", () -> 1));
    }
}
