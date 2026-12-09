package io.github.mekhontsev.magicdesk;

/**
 * Places a window that a frame drag carries across a display edge on the neighbor.
 * {@link WindowEdgeDrag} decides which window that is; this class only computes geometry.
 */
final class WindowEdgeHandoff {
    /** A window in source display coordinates. */
    record Window(int taskId, int left, int top, int right, int bottom) { }

    record Decision(int taskId, String targetKey, DisplayArrangement.Edge arrivalEdge,
            RelativeWindowBounds bounds) { }

    private WindowEdgeHandoff() {
    }

    /**
     * The neighbor and bounds for {@code window} when the pointer leaves {@code key} at
     * {@code edge}, or null outside the shared segment. The top edge never carries a window.
     */
    static Decision carry(final DisplayArrangement arrangement, final String key,
            final DisplayArrangement.Edge edge, final int along, final Window window) {
        final DisplayArrangement.Screen source = arrangement.screen(key);
        final DisplayArrangement.Crossing crossing = arrangement.cross(key, edge, along);
        if (source == null || crossing == null || window == null || edge == DisplayArrangement.Edge.TOP) return null;
        final DisplayArrangement.Screen target = arrangement.screen(crossing.key());
        return target == null ? null : new Decision(window.taskId(), target.key(),
                crossing.arrivalEdge(), place(source, target, crossing.arrivalEdge(), window));
    }

    /**
     * Keeps the window's size relative to its display and its global position along the
     * shared edge, and lays it against the arrival edge.
     */
    static RelativeWindowBounds place(final DisplayArrangement.Screen source,
            final DisplayArrangement.Screen target, final DisplayArrangement.Edge arrival, final Window window) {
        final int scale = RelativeWindowBounds.SCALE;
        final int width = window.right() - window.left();
        final int height = window.bottom() - window.top();
        final int relativeWidth = ratio(Math.min(width, source.width()), source.width());
        final int relativeHeight = ratio(Math.min(height, source.height()), source.height());
        final boolean vertical = arrival == DisplayArrangement.Edge.LEFT || arrival == DisplayArrangement.Edge.RIGHT;
        final int targetLength = vertical ? target.height() : target.width();
        final int windowLength = (int) ((long) (vertical ? relativeHeight : relativeWidth) * targetLength / scale);
        final int start = vertical
                ? source.y() + window.top() - target.y()
                : source.x() + window.left() - target.x();
        final int travel = Math.max(0, targetLength - windowLength);
        final int along = travel == 0 ? 0 : ratio(Math.max(0, Math.min(travel, start)), travel);
        final int across = arrival == DisplayArrangement.Edge.RIGHT || arrival == DisplayArrangement.Edge.BOTTOM
                ? scale : 0;
        return new RelativeWindowBounds(vertical ? across : along, vertical ? along : across,
                relativeWidth, relativeHeight);
    }

    private static int ratio(final int value, final int range) {
        return range <= 0 ? 0 : (int) Math.round((double) value * RelativeWindowBounds.SCALE / range);
    }
}
