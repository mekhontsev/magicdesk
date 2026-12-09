package io.github.mekhontsev.magicdesk;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public final class WindowFrameGeometryTest {
    private static final WindowFrameGeometry FRAME = new WindowFrameGeometry(40, 6);

    @Test public void contentSitsBelowTheTitleInsideTheBorder() {
        assertEquals(new ShellBounds(106, 240, 894, 794),
                FRAME.content(new ShellBounds(100, 200, 900, 800)));
    }

    @Test public void windowIsTheInverseOfContent() {
        final ShellBounds window = new ShellBounds(-30, 12, 1200, 900);
        assertEquals(window, FRAME.window(FRAME.content(window)));
    }

    @Test public void frameIsRecoveredFromAWindowAndItsContent() {
        final ShellBounds window = new ShellBounds(100, 200, 900, 800);
        assertEquals(FRAME, WindowFrameGeometry.between(window, FRAME.content(window)));
    }

    @Test public void maximizedWindowWithoutTitleOrBorderHasItsOwnBoundsAsContent() {
        final ShellBounds work = new ShellBounds(0, 72, 3392, 2280);
        assertEquals(work, WindowFrameGeometry.NONE.content(work));
        assertEquals(WindowFrameGeometry.NONE, WindowFrameGeometry.between(work, work));
    }

    @Test public void frameThatLeavesNoContentHasNone() {
        assertNull(FRAME.content(new ShellBounds(0, 0, 12, 400)));
        assertNull(FRAME.content(new ShellBounds(0, 0, 400, 46)));
    }

    @Test public void unevenBordersAreNoFrame() {
        final ShellBounds window = new ShellBounds(100, 200, 900, 800);
        assertNull(WindowFrameGeometry.between(window, new ShellBounds(106, 240, 890, 794)));
        assertNull(WindowFrameGeometry.between(window, new ShellBounds(106, 240, 894, 790)));
        assertNull(WindowFrameGeometry.between(window, new ShellBounds(90, 240, 910, 810)));
        assertNull(WindowFrameGeometry.between(window, new ShellBounds(100, 190, 900, 800)));
    }

    @Test public void windowBeyondTheCoordinateSpaceIsUnavailable() {
        assertNull(FRAME.window(new ShellBounds(Integer.MIN_VALUE + 2, 0, Integer.MIN_VALUE + 102, 10)));
        assertNull(FRAME.window(new ShellBounds(0, Integer.MIN_VALUE + 20, 10, Integer.MIN_VALUE + 120)));
        assertNull(FRAME.window(new ShellBounds(Integer.MAX_VALUE - 102, 0, Integer.MAX_VALUE - 2, 10)));
        assertNull(FRAME.window(new ShellBounds(0, 0, Integer.MAX_VALUE - 2, 10)));
    }

    @Test public void negativeFrameIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new WindowFrameGeometry(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> new WindowFrameGeometry(0, -1));
    }

    @Test public void titleBarSpansTheTopOfTheWindow() {
        assertEquals(new ShellBounds(100, 200, 900, 240),
                FRAME.titleBar(new ShellBounds(100, 200, 900, 800)));
        assertEquals(new ShellBounds(100, 200, 900, 220),
                FRAME.titleBar(new ShellBounds(100, 200, 900, 220)));
        assertEquals(new ShellBounds(0, 72, 3392, 72),
                WindowFrameGeometry.NONE.titleBar(new ShellBounds(0, 72, 3392, 2280)));
    }

    @Test public void bordersFlankAndUnderlieTheContent() {
        final ShellBounds window = new ShellBounds(1096, 809, 2296, 1569);
        final WindowFrameGeometry frame = new WindowFrameGeometry(71, 16);
        final ShellBounds content = frame.content(window);
        assertEquals(java.util.List.of(
                        new ShellBounds(1096, 880, 1112, 1553),
                        new ShellBounds(2280, 880, 2296, 1553),
                        new ShellBounds(1096, 1553, 2296, 1569)),
                frame.borders(window));
        for (final ShellBounds border : frame.borders(window)) {
            assertEquals(true, border.intersect(content).isEmpty());
        }
    }

    @Test public void aFrameWithoutBorderOrRoomHasNoBorders() {
        assertEquals(0, new WindowFrameGeometry(40, 0)
                .borders(new ShellBounds(0, 0, 400, 400)).size());
        assertEquals(0, FRAME.borders(new ShellBounds(0, 0, 12, 400)).size());
        assertEquals(0, FRAME.borders(new ShellBounds(0, 0, 400, 46)).size());
    }
}
