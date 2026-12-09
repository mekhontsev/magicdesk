package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.util.List;
import org.junit.Test;

public class WindowEdgeHandoffTest {
    private static final DisplayArrangement SIDE_BY_SIDE = DisplayArrangement.of(List.of(
            new DisplayArrangement.Screen("phone", 0, 0, 3392, 2400),
            new DisplayArrangement.Screen("monitor", 3392, 600, 1920, 1080)));
    private static final int CAPTION = 100;
    private static final DisplayArrangement.Edge RIGHT = DisplayArrangement.Edge.RIGHT;

    private static WindowEdgeHandoff.Window window(final int id, final int left, final int top,
            final int right, final int bottom) {
        return new WindowEdgeHandoff.Window(id, left, top, right, bottom);
    }

    @Test
    public void aWindowDraggedAgainstTheEdgeByItsTitleFollowsThePointer() {
        // Dragged by the title near its left end: only 200 of 1000 px lie beyond the edge.
        final WindowEdgeHandoff.Decision decision = WindowEdgeHandoff.decide(SIDE_BY_SIDE, "phone", RIGHT, 930,
                List.of(window(7, 3192, 900, 4192, 1500)), CAPTION);
        assertNotNull(decision);
        assertEquals(7, decision.taskId());
        assertEquals("monitor", decision.targetKey());
        assertEquals(DisplayArrangement.Edge.LEFT, decision.arrivalEdge());
        final RelativeWindowBounds bounds = decision.bounds();
        assertEquals("against the arrival edge", 0, bounds.x);
        assertEquals(Math.round(1000 * 10_000f / 3392), bounds.width);
        assertEquals(2500, bounds.height);
        // Monitor height 1080, window 270 px; global top 900 -> monitor 300 of 810 travel.
        assertEquals(Math.round(300 * 10_000f / 810), bounds.y);
    }

    @Test
    public void onlyTheTopmostWindowUnderThePointerQualifies() {
        final List<WindowEdgeHandoff.Window> covered = List.of(
                window(1, 2800, 850, 3392, 1600), // on top, inside the display
                window(2, 3192, 900, 4192, 1500));
        assertNull(WindowEdgeHandoff.decide(SIDE_BY_SIDE, "phone", RIGHT, 930, covered, CAPTION));
    }

    @Test
    public void thePointerMustRestOnTheTitleOfAWindowBeyondTheEdge() {
        final List<WindowEdgeHandoff.Window> parked = List.of(window(3, 3192, 900, 4192, 1500));
        assertNull("crossing below the title band", WindowEdgeHandoff.decide(
                SIDE_BY_SIDE, "phone", RIGHT, 1200, parked, CAPTION));
        assertNull("window inside the display", WindowEdgeHandoff.decide(SIDE_BY_SIDE, "phone", RIGHT, 930,
                List.of(window(4, 2392, 900, 3392, 1500)), CAPTION));
        assertNull("no crossing outside the shared segment", WindowEdgeHandoff.decide(
                SIDE_BY_SIDE, "phone", RIGHT, 300, List.of(window(5, 3192, 250, 4192, 900)), CAPTION));
    }

    @Test
    public void leftAndBottomEdgesCarryWindowsButTheClampedTopDoesNot() {
        final WindowEdgeHandoff.Decision back = WindowEdgeHandoff.decide(SIDE_BY_SIDE, "monitor",
                DisplayArrangement.Edge.LEFT, 230, List.of(window(6, -300, 200, 700, 700)), CAPTION);
        assertNotNull(back);
        assertEquals("phone", back.targetKey());
        assertEquals(RelativeWindowBounds.SCALE, back.bounds().x);
        final DisplayArrangement stacked = DisplayArrangement.of(List.of(
                new DisplayArrangement.Screen("phone", 0, 0, 3392, 2400),
                new DisplayArrangement.Screen("below", 0, 2400, 3392, 2400)));
        // Android stops a window with its title just above the bottom edge.
        final WindowEdgeHandoff.Decision down = WindowEdgeHandoff.decide(stacked, "phone",
                DisplayArrangement.Edge.BOTTOM, 1500, List.of(window(8, 1000, 2274, 2000, 4196)), CAPTION);
        assertNotNull(down);
        assertEquals(DisplayArrangement.Edge.TOP, down.arrivalEdge());
        assertEquals(0, down.bounds().y);
        assertNull(WindowEdgeHandoff.decide(stacked, "below", DisplayArrangement.Edge.TOP, 1500,
                List.of(window(9, 1000, 0, 2000, 1000)), CAPTION));
    }
}
