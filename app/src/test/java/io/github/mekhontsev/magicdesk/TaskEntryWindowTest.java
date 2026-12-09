package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/**
 * Runs TaskEntry's window predicates against value rectangles: Android's {@code Rect} has no
 * fields in local unit tests.
 */
public final class TaskEntryWindowTest {
    @Test
    public void freeformAndCaptionlessRootsAreDesktopWindows() throws Exception {
        verify("""
                Entry freeform = new Entry(5, 5, "freeform", false, new Rect(10, 20, 300, 400));
                check(freeform.isDesktopWindow() && freeform.isBoundedDesktopWindow()
                        && !freeform.isCaptionlessWindow(), "a freeform window");
                Entry captionless = new Entry(6, 6, "multi-window", false, new Rect(0, 105, 3392, 2273));
                check(captionless.isCaptionlessWindow() && captionless.isDesktopWindow()
                        && captionless.isBoundedDesktopWindow(), "a captionless window");
                check(!captionless.isFreeform() && !captionless.isBoundedFreeform(),
                        "freeform geometry commands would change a captionless window's presentation");
                """);
    }

    @Test
    public void otherMultiWindowTasksAreNotCaptionlessWindows() throws Exception {
        verify("""
                // A split screen's child shares the mode inside its organizer root.
                check(!new Entry(2, 7, "multi-window", false, new Rect(0, 0, 10, 10)).isCaptionlessWindow(),
                        "a split-screen child");
                check(!new Entry(8, 8, "multi-window", true, new Rect(0, 0, 10, 10)).isCaptionlessWindow(),
                        "a home task");
                check(!new Entry(9, 9, "fullscreen", false, new Rect()).isDesktopWindow(), "a fullscreen task");
                check(!new Entry(4, 4, "multi-window", false, new Rect()).isBoundedDesktopWindow(),
                        "a window without bounds");
                """);
    }

    @Test
    public void framedWindowsAreDesktopWindowsPresentedByTheirFrame() throws Exception {
        verify("""
                // The window root holds the frame task and the application, which inherits its mode.
                Entry titled = new Entry(30, 31, "undefined", false, new Rect(200, 300, 1400, 1300),
                        32, new Rect(200, 340, 1400, 1300));
                check(titled.isFramedWindow() && titled.isDesktopWindow() && titled.isBoundedDesktopWindow(),
                        "a framed window");
                check(titled.isFreeform() && titled.isBoundedFreeform() && !titled.isCaptionlessWindow(),
                        "window commands must move and resize a framed window with a title bar");
                Entry maximized = new Entry(30, 31, "undefined", false, new Rect(0, 105, 3392, 2273),
                        32, new Rect(0, 105, 3392, 2273));
                check(maximized.isCaptionlessWindow() && maximized.isDesktopWindow()
                        && !maximized.isFreeform(),
                        "a maximized framed window without a title bar has its controls in the strip");
                check(!new Entry(31, 31, "freeform", false, new Rect(0, 0, 10, 10)).isFramedWindow(),
                        "an unframed window");
                """);
    }

    private static void verify(final String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static final class Rect {
                    final int left, top, right, bottom;
                    Rect() { this(0, 0, 0, 0); }
                    Rect(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }
                }
                static final class Entry {
                    static final String MULTI_WINDOW_MODE = "multi-window";
                    final int rootTaskId, taskId, frameTaskId; final String windowingMode; final boolean home;
                    final Rect bounds, contentBounds;
                    Entry(int root, int task, String mode, boolean home, Rect bounds) {
                        this(root, task, mode, home, bounds, -1, bounds);
                    }
                    Entry(int root, int task, String mode, boolean home, Rect bounds, int frame, Rect content) {
                        rootTaskId = root; taskId = task; windowingMode = mode; this.home = home;
                        this.bounds = bounds; frameTaskId = frame; contentBounds = content;
                    }
                """ + RuntimeSourceFixture.methods("TaskRepository", "isFreeform", "isFullscreen",
                        "isCaptionlessWindow", "isFramedWindow", "frameGeometry", "isDesktopWindow",
                        "hasBounds", "isBoundedFreeform", "isBoundedDesktopWindow") + """
                }
                public static void verify() {
                """ + scenario + """
                }
                """, "WindowFrameGeometry", "ShellBounds");
    }
}
