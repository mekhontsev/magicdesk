package io.github.mekhontsev.magicdesk;

import java.util.List;

/**
 * Geometry of a window that MagicDesk frames: a title bar {@code title} pixels high across its top
 * and a border {@code border} pixels wide on its other three sides. A framed window's bounds are
 * its outer edges, which its window root and frame task fill; the application task fills the
 * content area inside them. A maximized window whose controls the title strip hosts has neither.
 */
record WindowFrameGeometry(int title, int border) {
    static final WindowFrameGeometry NONE = new WindowFrameGeometry(0, 0);

    WindowFrameGeometry {
        if (title < 0 || border < 0) throw new IllegalArgumentException("Invalid window frame");
    }

    /** The application's bounds in a window at {@code window}, or null when the frame leaves none. */
    ShellBounds content(final ShellBounds window) {
        final long left = (long) window.left() + border;
        final long top = (long) window.top() + title;
        final long right = (long) window.right() - border;
        final long bottom = (long) window.bottom() - border;
        return left < right && top < bottom
                ? new ShellBounds((int) left, (int) top, (int) right, (int) bottom) : null;
    }

    /** The title bar across the top of a window at {@code window}, empty without one. */
    ShellBounds titleBar(final ShellBounds window) {
        return new ShellBounds(window.left(), window.top(), window.right(),
                (int) Math.min(window.bottom(), (long) window.top() + title));
    }

    /**
     * The borders of a window at {@code window} beside and below its application, as its frame
     * places them: left, right and bottom. None without a border, or where the frame leaves the
     * application no room.
     */
    List<ShellBounds> borders(final ShellBounds window) {
        if (border == 0 || window.width() <= 2L * border
                || window.height() <= (long) title + border) {
            return List.of();
        }
        final int top = window.top() + title;
        final int bottom = window.bottom() - border;
        return List.of(
                new ShellBounds(window.left(), top, window.left() + border, bottom),
                new ShellBounds(window.right() - border, top, window.right(), bottom),
                new ShellBounds(window.left(), bottom, window.right(), window.bottom()));
    }

    /** The window whose application fills {@code content}, or null when it exceeds the coordinate space. */
    ShellBounds window(final ShellBounds content) {
        final long left = (long) content.left() - border;
        final long top = (long) content.top() - title;
        final long right = (long) content.right() + border;
        final long bottom = (long) content.bottom() + border;
        return left >= Integer.MIN_VALUE && top >= Integer.MIN_VALUE
                && right <= Integer.MAX_VALUE && bottom <= Integer.MAX_VALUE
                && right - left <= Integer.MAX_VALUE && bottom - top <= Integer.MAX_VALUE
                ? new ShellBounds((int) left, (int) top, (int) right, (int) bottom) : null;
    }

    /**
     * The frame of a window at {@code window} whose application fills {@code content}, or null
     * when the content does not sit in a frame: inside the window, with equal left, right and
     * bottom borders and nothing but the title above it.
     */
    static WindowFrameGeometry between(final ShellBounds window, final ShellBounds content) {
        final long border = (long) content.left() - window.left();
        final long title = (long) content.top() - window.top();
        if (border < 0 || title < 0 || content.isEmpty()
                || (long) window.right() - content.right() != border
                || (long) window.bottom() - content.bottom() != border) {
            return null;
        }
        return new WindowFrameGeometry((int) title, (int) border);
    }
}
