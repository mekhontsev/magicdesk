package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.Test;

public class DisplayArrangementTest {
    private static final DisplayArrangement.Size PHONE = new DisplayArrangement.Size("phone", 3392, 2400);
    private static final DisplayArrangement.Size MONITOR = new DisplayArrangement.Size("monitor", 1920, 1080);

    @Test
    public void unsavedDisplaysAppendToTheRightTopAligned() {
        final DisplayArrangement arrangement = DisplayArrangement.resolve(List.of(PHONE, MONITOR), Map.of());
        assertEquals(new DisplayArrangement.Screen("phone", 0, 0, 3392, 2400), arrangement.screen("phone"));
        assertEquals(new DisplayArrangement.Screen("monitor", 3392, 0, 1920, 1080), arrangement.screen("monitor"));
    }

    @Test
    public void savedPositionsSurviveAndOverlapsAreReplaced() {
        final DisplayArrangement kept = DisplayArrangement.resolve(List.of(PHONE, MONITOR), Map.of(
                "phone", new DisplayArrangement.Position(1920, 0),
                "monitor", new DisplayArrangement.Position(0, 600)));
        assertEquals(0, kept.screen("monitor").x());
        assertEquals(600, kept.screen("monitor").y());
        final DisplayArrangement replaced = DisplayArrangement.resolve(List.of(PHONE, MONITOR), Map.of(
                "phone", new DisplayArrangement.Position(0, 0),
                "monitor", new DisplayArrangement.Position(100, 100)));
        assertEquals(3392, replaced.screen("monitor").x());
        assertEquals(0, replaced.screen("monitor").y());
    }

    @Test
    public void spansCoverOnlyTheSharedSegmentAndIgnoreCorners() {
        final DisplayArrangement arrangement = DisplayArrangement.of(List.of(
                new DisplayArrangement.Screen("phone", 0, 0, 3392, 2400),
                new DisplayArrangement.Screen("monitor", 3392, 2000, 1920, 1080),
                new DisplayArrangement.Screen("corner", 3392 + 1920, 2000 + 1080, 800, 600)));
        assertEquals(List.of(new DisplayArrangement.Span(DisplayArrangement.Edge.RIGHT, 2000, 2400, "monitor")),
                arrangement.spans("phone"));
        assertEquals(List.of(new DisplayArrangement.Span(DisplayArrangement.Edge.LEFT, 0, 400, "phone")),
                arrangement.spans("monitor"));
        assertTrue(arrangement.spans("corner").isEmpty());
    }

    @Test
    public void crossingMapsTheGlobalCoordinateToTheArrivalEdge() {
        final DisplayArrangement arrangement = DisplayArrangement.of(List.of(
                new DisplayArrangement.Screen("phone", 0, 0, 3392, 2400),
                new DisplayArrangement.Screen("monitor", 3392, 600, 1920, 1080),
                new DisplayArrangement.Screen("below", 0, 2400, 1920, 1080)));
        assertEquals(new DisplayArrangement.Crossing("monitor", DisplayArrangement.Edge.LEFT, 0, 400),
                arrangement.cross("phone", DisplayArrangement.Edge.RIGHT, 1000));
        assertEquals(new DisplayArrangement.Crossing("phone", DisplayArrangement.Edge.RIGHT, 3391, 1000),
                arrangement.cross("monitor", DisplayArrangement.Edge.LEFT, 400));
        assertEquals(new DisplayArrangement.Crossing("below", DisplayArrangement.Edge.TOP, 500, 0),
                arrangement.cross("phone", DisplayArrangement.Edge.BOTTOM, 500));
        assertEquals(new DisplayArrangement.Crossing("phone", DisplayArrangement.Edge.BOTTOM, 500, 2399),
                arrangement.cross("below", DisplayArrangement.Edge.TOP, 500));
        assertNull("outside the shared segment", arrangement.cross("phone", DisplayArrangement.Edge.RIGHT, 100));
        assertNull("beyond the narrower neighbor", arrangement.cross("phone", DisplayArrangement.Edge.BOTTOM, 3000));
        assertNull(arrangement.cross("phone", DisplayArrangement.Edge.LEFT, 100));
    }

    @Test
    public void placementTouchesANeighborWithoutOverlapAndSnapsAlignment() {
        final DisplayArrangement start = DisplayArrangement.resolve(List.of(PHONE, MONITOR), Map.of());
        final DisplayArrangement dropped = start.place("monitor", 3500, 1310, 40);
        assertEquals(3392, dropped.screen("monitor").x());
        assertEquals("bottom edges align within the snap distance", 1320, dropped.screen("monitor").y());
        final DisplayArrangement left = start.place("monitor", -2100, 20, 40);
        assertEquals(-1920, left.screen("monitor").x());
        assertEquals(0, left.screen("monitor").y());
        final DisplayArrangement above = start.place("monitor", 600, -1500, 40);
        assertEquals(-1080, above.screen("monitor").y());
        assertEquals(600, above.screen("monitor").x());
        final DisplayArrangement far = start.place("monitor", 9000, 9000, 40);
        assertEquals("never detaches: keeps one shared pixel", 1, far.spans("monitor").size());
        final DisplayArrangement.Span span = far.spans("monitor").get(0);
        assertEquals(1, span.end() - span.start());
    }
}
