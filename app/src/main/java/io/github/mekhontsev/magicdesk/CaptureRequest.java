package io.github.mekhontsev.magicdesk;

/** Explicit source and source-pixel selection, independent of UI or automation. */
record CaptureRequest(Target target, int id, Region region) {
    private static final int MAX_DISPLAY_EDGE = 8192;
    private static final int MAX_POINTS = 64;
    enum Target { DISPLAY, TASK }

    record Output(int maxWidth, int maxHeight, String baseline, boolean metadataOnly) {
        boolean needsImage(String digest) { return !metadataOnly && !baseline.equals(digest); }
    }

    CaptureRequest {
        if (target == null || id < 0) throw new IllegalArgumentException("invalid capture target");
    }

    Region regionFor(final int displayWidth, final int displayHeight) {
        if (displayWidth <= 0 || displayHeight <= 0) {
            throw new IllegalArgumentException("invalid capture dimensions");
        }
        final Region selected = region == null ? new Region(0, 0, displayWidth, displayHeight) : region;
        if (selected.right() > displayWidth || selected.bottom() > displayHeight) {
            throw new IllegalArgumentException("capture region is outside the source image");
        }
        return selected;
    }

    static void requireDisplayOutput(int width, int height) {
        if (width <= 0 || height <= 0 || width > MAX_DISPLAY_EDGE || height > MAX_DISPLAY_EDGE)
            throw new IllegalArgumentException("capture dimensions must be between 1 and " + MAX_DISPLAY_EDGE);
    }

    static void requirePointCount(int count) {
        if (count <= 0 || count > MAX_POINTS)
            throw new IllegalArgumentException("points must contain 1 to " + MAX_POINTS + " coordinates");
    }

    static Region pixelBounds(int[] x, int[] y) {
        if (x == null || y == null || x.length != y.length)
            throw new IllegalArgumentException("invalid pixel coordinates");
        requirePointCount(x.length);
        int left = Integer.MAX_VALUE, top = Integer.MAX_VALUE, right = 0, bottom = 0;
        for (int index = 0; index < x.length; index++) {
            if (x[index] < 0 || y[index] < 0 || x[index] == Integer.MAX_VALUE || y[index] == Integer.MAX_VALUE)
                throw new IllegalArgumentException("invalid pixel coordinate");
            left = Math.min(left, x[index]);
            top = Math.min(top, y[index]);
            right = Math.max(right, x[index] + 1);
            bottom = Math.max(bottom, y[index] + 1);
        }
        Region bounds = new Region(left, top, right, bottom);
        requireDisplayOutput(bounds.width(), bounds.height());
        return bounds;
    }

    /** Left/top inclusive, right/bottom exclusive, in the selected source's pixels. */
    record Region(int left, int top, int right, int bottom) {
        Region {
            if (left < 0 || top < 0 || right <= left || bottom <= top) {
                throw new IllegalArgumentException("capture region must be a nonempty nonnegative rectangle");
            }
        }

        int width() { return right - left; }
        int height() { return bottom - top; }
    }
}
