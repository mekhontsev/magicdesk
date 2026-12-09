package io.github.mekhontsev.magicdesk;

/**
 * Where a drag of a framed window's title bar or border takes the window. A move keeps enough of
 * the title bar in the work area to reach it again; a resize keeps a minimum size and stops at
 * the work area, unless the window already extends beyond it. A move that brings the pointer to
 * the left or right edge of the work area snaps the window to that half, and one that brings it
 * to the top maximizes the window.
 */
final class WindowFrameDrag {
    /** Edges a drag moves; none moves the whole window. */
    static final int MOVE = 0;
    static final int LEFT = 1;
    static final int TOP = 2;
    static final int RIGHT = 4;
    static final int BOTTOM = 8;

    enum Snap { NONE, LEFT, RIGHT, MAXIMIZE }

    private WindowFrameDrag() {
    }

    /**
     * The bounds of a window at {@code start} after a drag of {@code edges} by {@code dx} and
     * {@code dy}. {@code reach} is how much of a moved window's title bar stays in the work area.
     */
    static ShellBounds bounds(final ShellBounds start, final int edges, final int dx, final int dy,
            final ShellBounds work, final int minWidth, final int minHeight, final int reach) {
        if (edges == MOVE) {
            final int width = start.width();
            final int height = start.height();
            final long left = clamp((long) start.left() + dx,
                    (long) work.left() - width + Math.min(reach, width), (long) work.right() - Math.min(reach, width));
            final long top = clamp((long) start.top() + dy,
                    work.top(), (long) work.bottom() - Math.min(reach, height));
            return new ShellBounds((int) left, (int) top, (int) (left + width), (int) (top + height));
        }
        long left = start.left();
        long top = start.top();
        long right = start.right();
        long bottom = start.bottom();
        // A window already smaller than the minimum may grow, but never jumps to it.
        final int width = Math.min(minWidth, start.width());
        final int height = Math.min(minHeight, start.height());
        if ((edges & LEFT) != 0) {
            left = clamp(left + dx, Math.min(work.left(), start.left()), right - width);
        } else if ((edges & RIGHT) != 0) {
            right = clamp(right + dx, left + width, Math.max(work.right(), start.right()));
        }
        if ((edges & TOP) != 0) {
            top = clamp(top + dy, Math.min(work.top(), start.top()), bottom - height);
        } else if ((edges & BOTTOM) != 0) {
            bottom = clamp(bottom + dy, top + height, Math.max(work.bottom(), start.bottom()));
        }
        return new ShellBounds((int) left, (int) top, (int) right, (int) bottom);
    }

    /**
     * The edges a press at ({@code x}, {@code y}) on the frame of a window at {@code window}
     * resizes, or {@link #MOVE} for its title bar. The {@code border} on the left, right and
     * bottom and the top {@code topZone} of the title bar resize the window; within
     * {@code corner} of a corner, an edge resizes both edges that meet there.
     */
    static int edgesAt(final ShellBounds window, final int x, final int y, final int border,
            final int topZone, final int corner) {
        final boolean left = (long) x < (long) window.left() + border;
        final boolean right = !left && (long) x >= (long) window.right() - border;
        final boolean top = (long) y < (long) window.top() + topZone;
        final boolean bottom = !top && (long) y >= (long) window.bottom() - border;
        int edges = (left ? LEFT : 0) | (right ? RIGHT : 0) | (top ? TOP : 0) | (bottom ? BOTTOM : 0);
        if ((left || right) && (edges & (TOP | BOTTOM)) == 0) {
            if ((long) y < (long) window.top() + corner) edges |= TOP;
            else if ((long) y >= (long) window.bottom() - corner) edges |= BOTTOM;
        }
        if ((top || bottom) && (edges & (LEFT | RIGHT)) == 0) {
            if ((long) x < (long) window.left() + corner) edges |= LEFT;
            else if ((long) x >= (long) window.right() - corner) edges |= RIGHT;
        }
        return edges;
    }

    /** Where a move snaps the window with the pointer at ({@code x}, {@code y}). */
    static Snap snap(final int edges, final int x, final int y, final ShellBounds work,
            final int threshold) {
        if (edges != MOVE) return Snap.NONE;
        if (y <= (long) work.top() + threshold) return Snap.MAXIMIZE;
        if (x <= (long) work.left() + threshold) return Snap.LEFT;
        if (x >= (long) work.right() - 1 - threshold) return Snap.RIGHT;
        return Snap.NONE;
    }

    private static long clamp(final long value, final long min, final long max) {
        return max < min ? min : Math.max(min, Math.min(max, value));
    }
}
