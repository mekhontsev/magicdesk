package io.github.mekhontsev.magicdesk;

/** Grid capacity is local to the Start viewport, including IME resizing. */
final class StartMenuLayout {
    private StartMenuLayout() { }

    static int columns(final int width, final int preferredWidth, final int minimumWidth, final int gap) {
        int desired = Math.round((width + gap) / (float) Math.max(1, preferredWidth + gap));
        int capacity = (width + gap) / Math.max(1, minimumWidth + gap);
        return Math.max(1, Math.min(desired, capacity));
    }

    static int rowHeight(final int iconSizeDp) {
        return Math.max(58, iconSizeDp + 12);
    }

    static int rows(final int viewportHeight, final int measuredCellHeight, final int gap) {
        return Math.max(1, (viewportHeight + gap) / Math.max(1, measuredCellHeight + gap));
    }

    /**
     * Splits rows of the given heights into pages that fit the viewport. A page holds at least one
     * row, and a section header never ends a page while the rows it introduces follow on the next:
     * a page that would hold only headers also takes the first row they introduce.
     */
    static java.util.List<Integer> pageStarts(int[] heights, boolean[] headers, int viewport, int gap) {
        final java.util.List<Integer> starts = new java.util.ArrayList<>();
        int start = 0;
        while (start < heights.length) {
            starts.add(start);
            int used = 0;
            int end = start;
            while (end < heights.length && (end == start || used + gap + heights[end] <= viewport)) {
                used += (end == start ? 0 : gap) + heights[end];
                end++;
            }
            while (end - 1 > start && end < heights.length && headers[end - 1]) end--;
            while (end < heights.length && headers[end - 1]) end++;
            start = end;
        }
        return starts;
    }
}
