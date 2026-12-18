package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class AutomationPointerTest {
    private static final class Mouse implements AutomationPointer.Target {
        final List<String> events = new ArrayList<>();
        final CountDownLatch ended = new CountDownLatch(1);
        boolean fail, retired;

        public boolean retired() { return retired; }
        public void press(int x, int y) throws IOException {
            events.add("down");
            if (fail) throw new IOException("lost reply");
        }
        public void move(int x, int y) throws IOException {
            events.add("move");
            if (fail) throw new IOException("display removed");
        }
        public void finish(boolean cancel) { events.add(cancel ? "cancel" : "up"); ended.countDown(); }
    }

    @Test public void onlyOriginalOwnerAndAttemptCanMoveOrFinish() throws Exception {
        var mouse = new Mouse();
        try (var pointer = new AutomationPointer()) {
            String id = pointer.press(this, mouse, 1, 2).getString("leaseId");
            assertThrows(IllegalArgumentException.class, () -> pointer.update(mouse, id, 3, 4, false, false));
            assertThrows(IllegalStateException.class, () -> pointer.press(this, mouse, 8, 8));
            pointer.update(this, id, 3, 4, false, false);
            var result = pointer.update(this, id, null, null, true, false);
            assertFalse(result.getBoolean("held"));
            assertEquals(3, result.getInt("x"));
            pointer.press(this, mouse, 1, 2);
            assertThrows(IllegalArgumentException.class, () -> pointer.update(this, id, null, null, true, false));
            assertTrue(pointer.held());
            assertEquals(List.of("down", "move", "up", "down"), mouse.events);
        }
    }

    @Test public void replacingOutputRetiresLeaseEvenWhenWindowIdIsReused() throws Exception {
        try (var pointer = new AutomationPointer()) {
            var old = new Mouse();
            var stale = pointer.press(this, old, 1, 2).getString("leaseId");
            old.finish(false);
            old.retired = true;
            var next = new Mouse();
            var current = pointer.press(this, next, 3, 4).getString("leaseId");
            assertThrows(IllegalArgumentException.class, () -> pointer.update(this, stale, null, null, true, false));
            assertTrue(pointer.held());
            pointer.update(this, current, null, null, true, false);
            assertEquals(List.of("down", "up"), old.events);
            assertEquals(List.of("down", "up"), next.events);
        }
    }

    @Test public void singleGestureAndHeldButtonCannotOverlapAndFailureReleasesReservation() throws Exception {
        try (var pointer = new AutomationPointer()) {
            var mouse = new Mouse();
            assertThrows(IllegalArgumentException.class, () -> pointer.once(() -> {
                assertThrows(IllegalStateException.class, () -> pointer.press(this, mouse, 1, 2));
                throw new IllegalArgumentException("gesture failed");
            }));
            var id = pointer.press(this, mouse, 3, 4).getString("leaseId");
            assertThrows(IllegalStateException.class, () -> pointer.once(() -> { throw new AssertionError(); }));
            pointer.update(this, id, null, null, true, false);
        }
    }

    @Test public void losingClientOrMoveCancelsOnceWithoutSendingUp() throws Exception {
        try (var pointer = new AutomationPointer()) {
            var mouse = new Mouse();
            var id = pointer.press(this, mouse, 1, 2).getString("leaseId");
            mouse.fail = true;
            assertThrows(IOException.class, () -> pointer.update(this, id, 2, 1, false, false));
            assertFalse(pointer.held());
            assertEquals(List.of("down", "move", "cancel"), mouse.events);
            var next = new Mouse();
            pointer.press(this, next, 1, 2);
            pointer.revoke(this);
            assertTrue(next.ended.await(2, TimeUnit.SECONDS));
            assertEquals(List.of("down", "cancel"), next.events);
            assertThrows(IOException.class, () -> pointer.press(this, mouse, 1, 2));
            assertFalse(pointer.held());
        }
    }
}
