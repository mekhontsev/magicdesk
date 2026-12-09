package io.github.mekhontsev.magicdesk;

import java.util.Map;

/**
 * The window a MagicDesk frame drag released on an edge shared with another display.
 *
 * <p>A window crosses only with an observed drag: the frame that moved it records its task
 * here when the button is released on the outermost pixel of a shared edge, and the next
 * hover on an edge strip either claims it for that crossing or drops it. Android's own
 * caption drags are not observed, so they move only the pointer. The pointer route and the
 * frame never call each other; this record is the only state they share.
 */
final class WindowEdgeDrag {
    /** A display's arrangement key and size, in its own pixels. */
    record Display(String key, int width, int height) { }

    record Released(int displayId, int taskId, DisplayArrangement.Edge edge, WindowEdgeHandoff.Window window) { }

    private static DisplayArrangement sArrangement;
    private static Map<Integer, Display> sDisplays = Map.of();
    private static Released sReleased;

    private WindowEdgeDrag() {
    }

    /** Publishes the arrangement in which the pointer crosses, or none while crossing is off. */
    static synchronized void arrange(final DisplayArrangement arrangement, final Map<Integer, Display> displays) {
        sArrangement = arrangement;
        sDisplays = arrangement == null || displays == null ? Map.of() : Map.copyOf(displays);
        if (arrangement == null) sReleased = null;
    }

    /**
     * The edge at which the pointer at {@code (x, y)} leaves {@code displayId} for a neighbor,
     * or null. The top edge never carries a window, matching Android's clamp there.
     */
    static synchronized DisplayArrangement.Edge crossingEdge(final int displayId, final int x, final int y) {
        final Display display = sDisplays.get(displayId);
        if (sArrangement == null || display == null) return null;
        final DisplayArrangement.Edge edge;
        if (x <= 0) edge = DisplayArrangement.Edge.LEFT;
        else if (x >= display.width() - 1) edge = DisplayArrangement.Edge.RIGHT;
        else if (y >= display.height() - 1) edge = DisplayArrangement.Edge.BOTTOM;
        else return null;
        final int along = edge == DisplayArrangement.Edge.BOTTOM ? x : y;
        return sArrangement.cross(display.key(), edge, along) == null ? null : edge;
    }

    static synchronized void released(final Released drag) {
        sReleased = drag;
    }

    static synchronized void clear() {
        sReleased = null;
    }

    /**
     * Takes the released drag for a crossing from {@code displayId}'s {@code edge}. Every
     * strip hover consumes the record, so a later crossing never carries an earlier drag.
     */
    static synchronized Released claim(final int displayId, final DisplayArrangement.Edge edge) {
        final Released drag = sReleased;
        sReleased = null;
        return drag != null && drag.displayId() == displayId && drag.edge() == edge ? drag : null;
    }
}
