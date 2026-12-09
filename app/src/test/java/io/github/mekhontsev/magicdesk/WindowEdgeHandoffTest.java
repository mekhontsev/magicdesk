package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Test;

public class WindowEdgeHandoffTest {
    private static final DisplayArrangement SIDE_BY_SIDE = DisplayArrangement.of(List.of(
            new DisplayArrangement.Screen("phone", 0, 0, 3392, 2400),
            new DisplayArrangement.Screen("monitor", 3392, 600, 1920, 1080)));
    private static final DisplayArrangement.Edge RIGHT = DisplayArrangement.Edge.RIGHT;
    private static final DisplayArrangement.Edge LEFT = DisplayArrangement.Edge.LEFT;

    private static WindowEdgeHandoff.Window window(final int id, final int left, final int top,
            final int right, final int bottom) {
        return new WindowEdgeHandoff.Window(id, left, top, right, bottom);
    }

    @After
    public void reset() {
        WindowEdgeDrag.arrange(null, null);
    }

    @Test
    public void aCarriedWindowLiesAgainstTheArrivalEdgeAtItsPositionAlongIt() {
        final WindowEdgeHandoff.Decision decision = WindowEdgeHandoff.carry(SIDE_BY_SIDE, "phone", RIGHT, 930,
                window(7, 2392, 900, 3392, 1500));
        assertNotNull(decision);
        assertEquals(7, decision.taskId());
        assertEquals("monitor", decision.targetKey());
        assertEquals(LEFT, decision.arrivalEdge());
        final RelativeWindowBounds bounds = decision.bounds();
        assertEquals("against the arrival edge", 0, bounds.x);
        assertEquals(Math.round(1000 * 10_000f / 3392), bounds.width);
        assertEquals(2500, bounds.height);
        // Monitor height 1080, window 270 px; global top 900 -> monitor 300 of 810 travel.
        assertEquals(Math.round(300 * 10_000f / 810), bounds.y);
    }

    @Test
    public void onlySharedSegmentsAndNotTheTopEdgeCarryAWindow() {
        assertNull("no crossing outside the shared segment", WindowEdgeHandoff.carry(
                SIDE_BY_SIDE, "phone", RIGHT, 300, window(5, 2392, 250, 3392, 900)));
        final WindowEdgeHandoff.Decision back = WindowEdgeHandoff.carry(SIDE_BY_SIDE, "monitor", LEFT, 230,
                window(6, 0, 200, 1000, 700));
        assertNotNull(back);
        assertEquals("phone", back.targetKey());
        assertEquals(RelativeWindowBounds.SCALE, back.bounds().x);
        final DisplayArrangement stacked = DisplayArrangement.of(List.of(
                new DisplayArrangement.Screen("phone", 0, 0, 3392, 2400),
                new DisplayArrangement.Screen("below", 0, 2400, 3392, 2400)));
        final WindowEdgeHandoff.Decision down = WindowEdgeHandoff.carry(stacked, "phone",
                DisplayArrangement.Edge.BOTTOM, 1500, window(8, 1000, 1400, 2000, 2400));
        assertNotNull(down);
        assertEquals(DisplayArrangement.Edge.TOP, down.arrivalEdge());
        assertEquals(0, down.bounds().y);
        assertNull(WindowEdgeHandoff.carry(stacked, "below", DisplayArrangement.Edge.TOP, 1500,
                window(9, 1000, 0, 2000, 1000)));
    }

    @Test
    public void aReleasedDragIsClaimedOnlyByTheNextHoverOnItsEdge() {
        final WindowEdgeDrag.Released drag = new WindowEdgeDrag.Released(0, 7, RIGHT, window(7, 2392, 900, 3392, 1500));
        WindowEdgeDrag.released(drag);
        assertEquals(drag, WindowEdgeDrag.claim(0, RIGHT));
        assertNull("a drag is carried once", WindowEdgeDrag.claim(0, RIGHT));
        WindowEdgeDrag.released(drag);
        assertNull("another display's hover", WindowEdgeDrag.claim(2, LEFT));
        assertNull("that hover dropped the drag", WindowEdgeDrag.claim(0, RIGHT));
        WindowEdgeDrag.released(drag);
        assertNull("another edge's hover", WindowEdgeDrag.claim(0, DisplayArrangement.Edge.BOTTOM));
        assertNull(WindowEdgeDrag.claim(0, RIGHT));
        WindowEdgeDrag.released(drag);
        WindowEdgeDrag.clear();
        assertNull("a new drag drops the released one", WindowEdgeDrag.claim(0, RIGHT));
    }

    @Test
    public void framesCrossOnlyAtTheOutermostPixelOfASharedSegment() {
        assertNull("crossing off", WindowEdgeDrag.crossingEdge(0, 3391, 930));
        WindowEdgeDrag.arrange(SIDE_BY_SIDE, Map.of(
                0, new WindowEdgeDrag.Display("phone", 3392, 2400),
                2, new WindowEdgeDrag.Display("monitor", 1920, 1080)));
        assertEquals(RIGHT, WindowEdgeDrag.crossingEdge(0, 3391, 930));
        assertNull("inside the display", WindowEdgeDrag.crossingEdge(0, 3390, 930));
        assertNull("outside the shared segment", WindowEdgeDrag.crossingEdge(0, 3391, 300));
        assertNull("the left edge has no neighbor", WindowEdgeDrag.crossingEdge(0, 0, 930));
        assertEquals(LEFT, WindowEdgeDrag.crossingEdge(2, 0, 500));
        assertNull("unknown display", WindowEdgeDrag.crossingEdge(5, 0, 500));
        WindowEdgeDrag.released(new WindowEdgeDrag.Released(0, 7, RIGHT, window(7, 0, 0, 10, 10)));
        WindowEdgeDrag.arrange(null, null);
        assertNull("turning crossing off drops a released drag", WindowEdgeDrag.claim(0, RIGHT));
    }
}
