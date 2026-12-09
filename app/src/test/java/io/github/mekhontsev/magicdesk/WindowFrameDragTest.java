package io.github.mekhontsev.magicdesk;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public final class WindowFrameDragTest {
    private static final ShellBounds WORK = new ShellBounds(0, 72, 3392, 2280);
    private static final ShellBounds WINDOW = new ShellBounds(400, 300, 1200, 900);
    private static final int MIN = 200;
    private static final int REACH = 120;

    private static ShellBounds drag(final ShellBounds start, final int edges, final int dx, final int dy) {
        return WindowFrameDrag.bounds(start, edges, dx, dy, WORK, MIN, MIN, REACH);
    }

    @Test public void moveKeepsTheWindowSize() {
        assertEquals(new ShellBounds(450, 330, 1250, 930), drag(WINDOW, WindowFrameDrag.MOVE, 50, 30));
    }

    @Test public void moveKeepsTheTitleBelowTheTopOfTheWorkArea() {
        assertEquals(new ShellBounds(400, 72, 1200, 672), drag(WINDOW, WindowFrameDrag.MOVE, 0, -1000));
    }

    @Test public void moveKeepsPartOfTheTitleInTheWorkArea() {
        assertEquals(new ShellBounds(3392 - REACH, 300, 3392 - REACH + 800, 900),
                drag(WINDOW, WindowFrameDrag.MOVE, 5000, 0));
        assertEquals(new ShellBounds(REACH - 800, 300, REACH, 900),
                drag(WINDOW, WindowFrameDrag.MOVE, -5000, 0));
        assertEquals(new ShellBounds(400, 2280 - REACH, 1200, 2280 - REACH + 600),
                drag(WINDOW, WindowFrameDrag.MOVE, 0, 5000));
    }

    @Test public void moveOfANarrowWindowKeepsAllOfIt() {
        final ShellBounds narrow = new ShellBounds(400, 300, 480, 340);
        assertEquals(new ShellBounds(3392 - 80, 300, 3392, 340),
                drag(narrow, WindowFrameDrag.MOVE, 5000, 0));
        assertEquals(new ShellBounds(400, 2280 - 40, 480, 2280),
                drag(narrow, WindowFrameDrag.MOVE, 0, 5000));
    }

    @Test public void resizeMovesOnlyTheDraggedEdges() {
        assertEquals(new ShellBounds(350, 300, 1200, 900), drag(WINDOW, WindowFrameDrag.LEFT, -50, 70));
        assertEquals(new ShellBounds(400, 300, 1260, 900), drag(WINDOW, WindowFrameDrag.RIGHT, 60, -40));
        assertEquals(new ShellBounds(400, 250, 1200, 900), drag(WINDOW, WindowFrameDrag.TOP, 30, -50));
        assertEquals(new ShellBounds(400, 300, 1200, 980), drag(WINDOW, WindowFrameDrag.BOTTOM, 0, 80));
        assertEquals(new ShellBounds(380, 300, 1200, 940),
                drag(WINDOW, WindowFrameDrag.LEFT | WindowFrameDrag.BOTTOM, -20, 40));
        assertEquals(new ShellBounds(400, 280, 1210, 900),
                drag(WINDOW, WindowFrameDrag.TOP | WindowFrameDrag.RIGHT, 10, -20));
    }

    @Test public void resizeKeepsTheMinimumSize() {
        assertEquals(new ShellBounds(1000, 300, 1200, 900), drag(WINDOW, WindowFrameDrag.LEFT, 5000, 0));
        assertEquals(new ShellBounds(400, 300, 600, 900), drag(WINDOW, WindowFrameDrag.RIGHT, -5000, 0));
        assertEquals(new ShellBounds(400, 700, 1200, 900), drag(WINDOW, WindowFrameDrag.TOP, 0, 5000));
        assertEquals(new ShellBounds(400, 300, 1200, 500), drag(WINDOW, WindowFrameDrag.BOTTOM, 0, -5000));
    }

    @Test public void aWindowSmallerThanTheMinimumDoesNotJumpToIt() {
        final ShellBounds small = new ShellBounds(400, 300, 500, 380);
        assertEquals(new ShellBounds(390, 300, 500, 380), drag(small, WindowFrameDrag.LEFT, -10, 0));
        assertEquals(new ShellBounds(400, 300, 500, 380), drag(small, WindowFrameDrag.LEFT, 10, 0));
        assertEquals(new ShellBounds(400, 300, 500, 390), drag(small, WindowFrameDrag.BOTTOM, 0, 10));
        assertEquals(new ShellBounds(400, 300, 500, 380), drag(small, WindowFrameDrag.BOTTOM, 0, -10));
    }

    @Test public void resizeStopsAtTheWorkArea() {
        assertEquals(new ShellBounds(0, 72, 1200, 900),
                drag(WINDOW, WindowFrameDrag.LEFT | WindowFrameDrag.TOP, -5000, -5000));
        assertEquals(new ShellBounds(400, 300, 3392, 2280),
                drag(WINDOW, WindowFrameDrag.RIGHT | WindowFrameDrag.BOTTOM, 5000, 5000));
    }

    @Test public void resizeOfAWindowBeyondTheWorkAreaNeitherPullsItInNorTakesItFurther() {
        final ShellBounds beyond = new ShellBounds(-300, 300, 3600, 900);
        assertEquals(new ShellBounds(-300, 300, 3600, 920), drag(beyond, WindowFrameDrag.BOTTOM, 0, 20));
        assertEquals(new ShellBounds(-300, 300, 3600, 900), drag(beyond, WindowFrameDrag.LEFT, -10, 0));
        assertEquals(new ShellBounds(-290, 300, 3600, 900), drag(beyond, WindowFrameDrag.LEFT, 10, 0));
        assertEquals(new ShellBounds(-300, 300, 3600, 900), drag(beyond, WindowFrameDrag.RIGHT, 10, 0));
    }

    @Test public void moveToAnEdgeSnaps() {
        assertEquals(WindowFrameDrag.Snap.MAXIMIZE, WindowFrameDrag.snap(WindowFrameDrag.MOVE, 1600, 74, WORK, 4));
        assertEquals(WindowFrameDrag.Snap.MAXIMIZE, WindowFrameDrag.snap(WindowFrameDrag.MOVE, 1600, 10, WORK, 4));
        assertEquals(WindowFrameDrag.Snap.LEFT, WindowFrameDrag.snap(WindowFrameDrag.MOVE, 2, 900, WORK, 4));
        assertEquals(WindowFrameDrag.Snap.RIGHT, WindowFrameDrag.snap(WindowFrameDrag.MOVE, 3390, 900, WORK, 4));
        assertEquals(WindowFrameDrag.Snap.NONE, WindowFrameDrag.snap(WindowFrameDrag.MOVE, 1600, 900, WORK, 4));
    }

    @Test public void bordersResizeAndTheTitleBarMoves() {
        // Window (400, 300)-(1200, 900) with a 16px border, an 8px top zone and 32px corners.
        assertEquals(WindowFrameDrag.MOVE, edges(800, 330));
        assertEquals(WindowFrameDrag.TOP, edges(800, 303));
        assertEquals(WindowFrameDrag.LEFT, edges(405, 600));
        assertEquals(WindowFrameDrag.RIGHT, edges(1190, 600));
        assertEquals(WindowFrameDrag.BOTTOM, edges(800, 895));
    }

    @Test public void cornersResizeBothEdges() {
        assertEquals(WindowFrameDrag.TOP | WindowFrameDrag.LEFT, edges(405, 320));
        assertEquals(WindowFrameDrag.TOP | WindowFrameDrag.LEFT, edges(420, 303));
        assertEquals(WindowFrameDrag.TOP | WindowFrameDrag.RIGHT, edges(1195, 310));
        assertEquals(WindowFrameDrag.BOTTOM | WindowFrameDrag.LEFT, edges(405, 880));
        assertEquals(WindowFrameDrag.BOTTOM | WindowFrameDrag.LEFT, edges(425, 895));
        assertEquals(WindowFrameDrag.BOTTOM | WindowFrameDrag.RIGHT, edges(1199, 899));
    }

    @Test public void aWindowWithoutABorderOnlyMoves() {
        assertEquals(WindowFrameDrag.MOVE, WindowFrameDrag.edgesAt(WINDOW, 400, 300, 0, 0, 32));
        assertEquals(WindowFrameDrag.MOVE, WindowFrameDrag.edgesAt(WINDOW, 1199, 899, 0, 0, 32));
    }

    private static int edges(final int x, final int y) {
        return WindowFrameDrag.edgesAt(WINDOW, x, y, 16, 8, 32);
    }

    @Test public void resizeNeverSnaps() {
        assertEquals(WindowFrameDrag.Snap.NONE, WindowFrameDrag.snap(WindowFrameDrag.LEFT, 0, 72, WORK, 4));
    }
}
