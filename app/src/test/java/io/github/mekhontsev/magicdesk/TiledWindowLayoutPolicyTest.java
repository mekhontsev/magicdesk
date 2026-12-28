package io.github.mekhontsev.magicdesk;

import static io.github.mekhontsev.magicdesk.WindowLayoutPolicy.*;
import static org.junit.Assert.*;

import java.util.List;
import org.junit.Test;

public class TiledWindowLayoutPolicyTest {
    private static final Bounds AREA = new Bounds(10, 20, 1011, 821);
    private static final Bounds LEFT = new Bounds(10, 20, 510, 821);
    private static final Bounds RIGHT = new Bounds(510, 20, 1011, 821);
    private static final Bounds TOP = new Bounds(510, 20, 1011, 420);
    private static final Bounds BOTTOM = new Bounds(510, 420, 1011, 821);
    private static final Request OBSERVE = Request.observe();
    private final WindowLayoutSession session = new WindowLayoutSession(new TiledWindowLayoutPolicy());

    private static Window window(int id, Bounds bounds) {
        return new Window(id, true, false, bounds, AREA);
    }

    private static Workspace workspace(Window... windows) {
        return new Workspace(7, AREA, List.of(windows), windows[0].taskId());
    }

    private Plan observe(Window... windows) {
        Plan plan = session.plan(workspace(windows), OBSERVE);
        session.acknowledge(plan);
        return plan;
    }

    private static Placement tile(int id, Bounds bounds) {
        return new Placement(id, bounds, Retention.LAYOUT);
    }

    @Test public void focusCannotSwapSlotsAndRejectedBatchDoesNotAdvancePolicy() {
        var first = workspace(window(1, AREA), window(2, AREA), new Window(3, false, false, AREA, null),
                new Window(4, true, true, LEFT, null));
        var failed = session.plan(first, OBSERVE);
        assertEquals(List.of(tile(1, LEFT), tile(2, RIGHT)), failed.placements());
        assertEquals(failed.placements(), session.plan(first, OBSERVE).placements());
        session.acknowledge(failed);
        assertTrue(observe(window(2, RIGHT), window(1, LEFT)).placements().isEmpty());
        assertTrue(observe(window(1, LEFT), window(2, RIGHT)).isEmpty());
        assertEquals(List.of(tile(1, AREA)), observe(window(1, LEFT)).placements());
    }

    @Test public void onlyAConfirmedSharedBoundaryCanResizePeers() {
        observe(window(1, AREA), window(2, AREA), window(3, AREA));
        var wider = window(1, new Bounds(10, 20, 620, 821));
        assertTrue(observe(wider, window(2, TOP), window(3, BOTTOM)).isEmpty());
        observe(window(1, LEFT), window(2, TOP), window(3, BOTTOM));
        assertTrue(observe(window(1, new Bounds(20, 20, 520, 821)), window(2, TOP), window(3, BOTTOM)).isEmpty());
        assertEquals(List.of(tile(2, new Bounds(620, 20, 1011, 420)), tile(3, new Bounds(620, 420, 1011, 821))),
                observe(wider, window(2, TOP), window(3, BOTTOM)).placements());
        assertTrue(observe(wider, window(2, TOP), window(3, BOTTOM)).isEmpty());
    }

    @Test public void temporaryAbsenceRetainsTheDividerAndOriginalSides() {
        for (boolean fullscreen : new boolean[]{true, false}) {
            session.replacePolicy(new TiledWindowLayoutPolicy());
            var wider = window(1, new Bounds(10, 20, 620, 821));
            var narrower = window(2, new Bounds(620, 20, 1011, 821));
            observe(window(1, LEFT), window(2, RIGHT));
            observe(wider, window(2, RIGHT));
            observe(wider, narrower);
            var absent = new Window(1, !fullscreen, !fullscreen, AREA, AREA);
            assertEquals(List.of(tile(2, AREA)), observe(absent, narrower).placements());
            observe(absent, window(2, AREA));
            assertEquals(List.of(tile(2, narrower.bounds())),
                    observe(wider, window(2, AREA)).placements());
            assertTrue(observe(narrower, wider).placements().isEmpty());
            // Closing a task really does release the slot.
            observe(narrower);
            assertEquals(List.of(tile(2, LEFT), tile(3, RIGHT)),
                    observe(window(3, AREA), window(2, AREA)).placements());
        }
    }

    @Test public void dividerStopsAtCornerAndDoesNotExpandIntoAnotherRow() {
        var a = window(1, new Bounds(10, 20, 510, 420));
        var b = window(2, new Bounds(10, 420, 510, 821));
        observe(a, b, window(3, TOP), window(4, BOTTOM));
        assertEquals(List.of(tile(3, new Bounds(600, 20, 1011, 420))),
                observe(window(1, new Bounds(10, 20, 600, 420)), b, window(3, TOP), window(4, BOTTOM)).placements());
    }

    @Test public void explicitPlacementLeavesAutoLayoutAndReleaseUsesOriginalBounds() {
        var windows = workspace(window(1, LEFT), window(2, RIGHT));
        observe(window(1, LEFT), window(2, RIGHT));
        var manual = new Placement(1, TOP, Retention.ARRANGEMENT);
        var snap = session.plan(windows, Request.place(manual));
        assertEquals(List.of(manual), snap.placements());
        session.acknowledge(snap);
        var placed = new Window(1, true, false, TOP, null, true);
        assertEquals(List.of(tile(2, AREA)), observe(placed, window(2, RIGHT)).placements());
        assertEquals(List.of(new Placement(2, AREA, Retention.RELEASE_LAYOUT)),
                session.plan(workspace(new Window(1, true, false, TOP, null), window(2, RIGHT)),
                        Request.release()).placements());
    }
}
