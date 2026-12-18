package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import org.junit.Test;

public final class WindowFrameSlotsTest {
    @Test public void delayedReleaseCannotRevokeNewFrameAfterResize() {
        var frames = new WindowFrameSlots(2);
        assertEquals(0, frames.take());
        assertEquals(1, frames.take());
        assertEquals(2, frames.take());
        assertEquals(-1, frames.take());
        assertFalse(frames.release(1, 0));
        assertEquals(-1, frames.take());
        assertTrue(frames.release(2, 1));
        assertThrows(IllegalArgumentException.class, () -> frames.release(2, 1));
        assertThrows(IllegalArgumentException.class, () -> frames.release(2, 32));
        assertEquals(1, frames.take());
        assertEquals(-1, frames.take());
    }
}
