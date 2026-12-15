package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class DesktopAutomationStateReaderTest {
    @Test public void keyboardStateSeparatesObservationFromFailure() throws Exception {
        var local = KeyboardPlacement.Policy.LOCAL;
        var idle = DesktopAutomationStateReader.keyboardPlacementJson(KeyboardPlacement.INACTIVE);
        assertEquals("inactive", idle.getString("status"));
        assertEquals(1, idle.length());
        var hidden = DesktopAutomationStateReader.keyboardPlacementJson(new KeyboardPlacement(5, local, 2, ""));
        assertEquals("different", hidden.getString("status"));
        assertEquals(5, hidden.getInt("displayId"));
        assertEquals("local", hidden.getString("requested"));
        assertEquals("hide", hidden.getString("observed"));
        assertEquals(2, hidden.getInt("observedCode"));
        assertEquals("", hidden.getString("error"));
        var unknown = DesktopAutomationStateReader.keyboardPlacementJson(new KeyboardPlacement(5, local, 77, ""));
        assertEquals("unknown", unknown.getString("status"));
        assertEquals("unknown", unknown.getString("observed"));
        assertEquals(77, unknown.getInt("observedCode"));
        var failed = DesktopAutomationStateReader.keyboardPlacementJson(new KeyboardPlacement(5, local, null, "denied"));
        assertEquals("failed", failed.getString("status"));
        assertTrue(failed.has("observedCode") && failed.isNull("observedCode"));
        assertEquals("denied", failed.getString("error"));
    }

    @Test
    public void cursorBeyondEndCannotOverflowIntoANegativeNextCursor() {
        assertEquals(5, DesktopAutomationStateReader.pageEnd(5, Integer.MAX_VALUE, 200));
        assertEquals(0, DesktopAutomationStateReader.pageEnd(0, Integer.MAX_VALUE, 200));
        assertEquals(5, DesktopAutomationStateReader.pageEnd(5, 4, 2));
        assertEquals(4, DesktopAutomationStateReader.pageEnd(5, 2, 2));
    }
}
