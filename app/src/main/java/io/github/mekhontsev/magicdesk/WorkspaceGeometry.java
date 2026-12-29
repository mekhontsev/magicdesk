package io.github.mekhontsev.magicdesk;

/** Workspace pixels are not display buffers. Only a committed size changes the source. */
final class WorkspaceGeometry {
    record Box(int left, int top, int width, int height) {
        Box move(int x, int y) { return new Box(x, y, width, height); }
    }

    private final int width, height, minWidth, minHeight;

    WorkspaceGeometry(int width, int height, int minWidth, int minHeight) {
        this.width = width;
        this.height = height;
        this.minWidth = Math.min(width, minWidth);
        this.minHeight = Math.min(height, minHeight);
    }

    Box full() { return new Box(0, 0, width, height); }

    Box initial(int offset) {
        int w = Math.max(minWidth, width * 2 / 3);
        int h = Math.max(minHeight, height * 3 / 4);
        return fit(new Box((width - w) / 2 + offset, (height - h) / 2 + offset, w, h));
    }

    Box fit(Box box) {
        int w = Math.max(minWidth, Math.min(width, box.width));
        int h = Math.max(minHeight, Math.min(height, box.height));
        return new Box(Math.max(0, Math.min(width - w, box.left)), Math.max(0, Math.min(height - h, box.top)), w, h);
    }

    static final int LEFT = 1, RIGHT = 2, TOP = 4, BOTTOM = 8;

    // Reach outside the frame, never into application controls or scrollbars.
    static int edges(int x, int y, int w, int h, int border, int reach) {
        if (x < -reach || y < -reach || x >= w + reach || y >= h + reach) return 0;
        if (x >= border && x < w - border && y >= border && y < h - border) return 0;
        int corner = 2 * reach;
        return (x < corner ? LEFT : x >= w - corner ? RIGHT : 0)
                | (y < corner ? TOP : y >= h - corner ? BOTTOM : 0);
    }

    Box resize(Box box, int edges, int dx, int dy) {
        int l = box.left, t = box.top, r = l + box.width, b = t + box.height;
        if ((edges & LEFT) != 0) l = Math.max(0, Math.min(r - minWidth, l + dx));
        if ((edges & RIGHT) != 0) r = Math.max(l + minWidth, Math.min(width, r + dx));
        if ((edges & TOP) != 0) t = Math.max(0, Math.min(b - minHeight, t + dy));
        if ((edges & BOTTOM) != 0) b = Math.max(t + minHeight, Math.min(height, b + dy));
        return new Box(l, t, r - l, b - t);
    }
}
