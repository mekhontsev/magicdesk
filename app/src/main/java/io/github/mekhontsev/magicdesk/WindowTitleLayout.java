package io.github.mekhontsev.magicdesk;

/**
 * Where a title bar puts its controls and title under a theme's window frame: the controls on
 * the frame's side, and the title at its alignment, after the application's icon only at the
 * start. The title keeps clear of the controls, {@code controlsWidth} pixels wide, of
 * {@code leadingWidth} pixels of other controls that always precede it, such as a Back button,
 * and of a bare edge by {@code edge} pixels. A centered title keeps the same distance from both
 * sides, so it stays centered on the bar.
 */
record WindowTitleLayout(boolean controlsAtStart, boolean icon, ShellAppearance.Alignment title,
        int paddingStart, int paddingEnd) {
    static WindowTitleLayout of(final ShellWindowFrame frame, final int controlsWidth,
            final int leadingWidth, final int edge) {
        final boolean atStart = frame.controls() == ShellWindowFrame.Side.START;
        int start = Math.max(edge, (atStart ? controlsWidth : 0) + leadingWidth);
        int end = Math.max(edge, atStart ? 0 : controlsWidth);
        if (frame.title() == ShellAppearance.Alignment.CENTER) {
            start = Math.max(start, end);
            end = start;
        }
        return new WindowTitleLayout(atStart, frame.title() == ShellAppearance.Alignment.START,
                frame.title(), start, end);
    }
}
