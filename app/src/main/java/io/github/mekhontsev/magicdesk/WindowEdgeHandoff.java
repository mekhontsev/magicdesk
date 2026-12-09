package io.github.mekhontsev.magicdesk;

import java.util.List;

/**
 * Decides whether the pointer carries a dragged window across a display edge.
 *
 * <p>Android's window drag keeps the cursor on its display, so the cursor stops at the edge
 * while the window extends past it. Once the button is released the cursor crosses there.
 * If the cursor then rests on the title band of the topmost window under it, and that
 * window extends past the same edge, the window was dragged against the edge and moves with
 * the pointer. A window merely parked across an edge stays unless the pointer crosses on its
 * title. Android clamps windows at the top edge, so that edge never carries one.
 */
final class WindowEdgeHandoff {
    /** A window in source display coordinates. */
    record Window(int taskId, int left, int top, int right, int bottom) { }

    record Decision(int taskId, String targetKey, DisplayArrangement.Edge arrivalEdge,
            RelativeWindowBounds bounds) { }

    // Android lets a window go down until little more than its caption shows above the
    // bottom edge, so the cursor there may lie somewhat below the title band.
    static final int BOTTOM_BAND_CAPTIONS = 3;

    private WindowEdgeHandoff() {
    }

    /**
     * @param windows the source display's freeform windows, topmost first
     * @param captionHeight the title band height in source pixels
     */
    static Decision decide(final DisplayArrangement arrangement, final String key,
            final DisplayArrangement.Edge edge, final int along, final List<Window> windows,
            final int captionHeight) {
        final DisplayArrangement.Screen source = arrangement.screen(key);
        final DisplayArrangement.Crossing crossing = arrangement.cross(key, edge, along);
        if (source == null || crossing == null || edge == DisplayArrangement.Edge.TOP) return null;
        final int pointerX = switch (edge) {
            case LEFT -> 0;
            case RIGHT -> source.width() - 1;
            default -> along;
        };
        final int pointerY = edge == DisplayArrangement.Edge.BOTTOM ? source.height() - 1 : along;
        for (final Window window : windows) {
            if (pointerX < window.left() || pointerX >= window.right()
                    || pointerY < window.top() || pointerY >= window.bottom()) {
                continue;
            }
            // The topmost window under the pointer decides; another window never qualifies.
            final boolean beyond = switch (edge) {
                case LEFT -> window.left() < 0;
                case RIGHT -> window.right() > source.width();
                case BOTTOM -> window.bottom() > source.height();
                case TOP -> false;
            };
            final int band = edge == DisplayArrangement.Edge.BOTTOM
                    ? captionHeight * BOTTOM_BAND_CAPTIONS : captionHeight;
            if (!beyond || pointerY - window.top() >= band) return null;
            final DisplayArrangement.Screen target = arrangement.screen(crossing.key());
            return target == null ? null : new Decision(window.taskId(), target.key(),
                    crossing.arrivalEdge(), place(source, target, crossing.arrivalEdge(), window));
        }
        return null;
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
