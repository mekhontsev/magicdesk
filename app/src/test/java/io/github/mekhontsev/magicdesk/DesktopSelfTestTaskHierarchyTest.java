package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import java.io.IOException;

public final class DesktopSelfTestTaskHierarchyTest {
    @Test
    public void parseReadsExactHierarchyFields() throws Exception {
        final DesktopSelfTestTaskHierarchy.Snapshot snapshot =
                DesktopSelfTestTaskHierarchy.parse(
                        "task-hierarchy task=42 display=7 feature=20001"
                                + " mode=5 visible=true focused=true\n");

        assertEquals(42, snapshot.taskId);
        assertEquals(7, snapshot.displayId);
        assertEquals(20001, snapshot.featureId);
        assertEquals(5, snapshot.windowingMode);
        assertTrue(snapshot.visible);
        assertTrue(snapshot.focused);
    }

    @Test public void unknownAreaCannotProveAChangeOfParent() {
        assertThrows(IOException.class, () -> DesktopSelfTestTaskHierarchy.parse(
                "task-hierarchy task=42 display=7 feature=-1 mode=5 visible=true focused=true"));
    }

    @Test public void unknownObservationIsNotEvidenceThatTaskIsHiddenOrUnfocused() throws IOException {
        final String prefix = "task-hierarchy task=42 display=7 feature=20001 mode=5 ";
        final var hidden = DesktopSelfTestTaskHierarchy.parse(prefix + "visible=false focused=false");
        assertFalse(hidden.visible);
        assertFalse(hidden.focused);
        assertThrows(IOException.class, () -> DesktopSelfTestTaskHierarchy.parse(
                prefix + "visible=unknown focused=false"));
        assertThrows(IOException.class, () -> DesktopSelfTestTaskHierarchy.parse(
                prefix + "visible=true focused=0"));
    }
}
