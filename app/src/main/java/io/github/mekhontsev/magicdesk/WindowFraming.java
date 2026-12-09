package io.github.mekhontsev.magicdesk;

/**
 * Whether Desktop frames windows on a display, and with which title bar and border: it frames
 * them with {@code style}, frames none, or cannot say yet while the setup audit that decides it
 * runs, as after a privileged service restart. Only a decided framing settles the framed windows
 * that a service which ended left on the display.
 */
record WindowFraming(WindowFrameGeometry style, boolean decided) {
    static final WindowFraming UNFRAMED = new WindowFraming(null, true);
    static final WindowFraming UNDECIDED = new WindowFraming(null, false);

    WindowFraming {
        if (style != null && !decided) throw new IllegalArgumentException("Undecided window frame");
    }

    static WindowFraming framed(final WindowFrameGeometry style) {
        return new WindowFraming(java.util.Objects.requireNonNull(style), true);
    }

    /** The title bar this framing sends to the privileged service: 0 for none, -1 while undecided. */
    int encodedTitle() {
        return style != null ? style.title() : decided ? 0 : -1;
    }

    int encodedBorder() {
        return style != null ? style.border() : 0;
    }

    /** The framing that {@link #encodedTitle()} and {@link #encodedBorder()} sent. */
    static WindowFraming decode(final int title, final int border) {
        if (title < 0) return UNDECIDED;
        return title == 0 ? UNFRAMED : framed(new WindowFrameGeometry(title, border));
    }
}
