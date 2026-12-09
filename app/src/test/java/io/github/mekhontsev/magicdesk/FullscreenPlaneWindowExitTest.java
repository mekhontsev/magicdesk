package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/**
 * A task that Android takes out of its fullscreen plane, as with a direct mode change, leaves the
 * plane as the window Desktop shows: a freeform task through the observer's window exit, which
 * frames it where Desktop frames windows; any other mode, or a window exit that declines, as a
 * freeform window at the task's bounds.
 */
public final class FullscreenPlaneWindowExitTest {
    @Test
    public void aFreeformTaskLeavesItsPlaneThroughTheWindowExit() throws Exception {
        verify("""
                check(!f.onWindowingModeChanged(f, 4, 42, 5, true, List.of()),
                        "a focused task released app fullscreen");
                check(f.shown == window && f.shownTask == 42 && f.shownDisplay == 4,
                        "the window exit did not show the task at its bounds");
                check(f.mPlanes.restored == null, "the plane restored a window its exit showed");
                """);
    }

    @Test
    public void aDeclinedWindowExitLeavesTheTaskAFreeformWindow() throws Exception {
        verify("""
                f.frames = false;
                f.onWindowingModeChanged(f, 4, 42, 5, true, List.of());
                check(f.shown == window, "the window exit was not offered the task");
                check(f.mPlanes.restored == window && f.mPlanes.restoredMode == 5
                                && f.mPlanes.restoredTarget == null,
                        "a declined exit did not leave the task a freeform window");
                """);
    }

    @Test
    public void anotherModeLeavesItsPlaneAsAFreeformWindowWithoutTheExit() throws Exception {
        verify("""
                f.onWindowingModeChanged(f, 4, 42, 6, true, List.of());
                check(f.shown == null, "a MULTI_WINDOW task went through the window exit");
                check(f.mPlanes.restored == window && f.mPlanes.restoredMode == 5,
                        "the task did not leave its plane");
                """);
    }

    @Test
    public void fullscreenAdoptsWithoutLeavingAPlane() throws Exception {
        verify("""
                f.onWindowingModeChanged(f, 4, 42, 1, true, List.of());
                check(f.mPlanes.adopted == 1, "a fullscreen task was not adopted");
                check(f.shown == null && f.mPlanes.restored == null,
                        "a fullscreen task left its plane");
                """);
    }

    @Test
    public void aTaskInNoPlaneOrOnAnotherDisplayStaysWhereItIs() throws Exception {
        verify("""
                f.mPlanes.left = null;
                f.onWindowingModeChanged(f, 4, 42, 5, true, List.of());
                check(f.shown == null && f.mPlanes.restored == null, "a task in no plane moved");
                f = new Fixture();
                f.mPlanes.left = window;
                check(!f.onWindowingModeChanged(f, 9, 42, 5, false, List.of()),
                        "another display's task released app fullscreen");
                check(f.shown == null && f.mPlanes.restored == null && f.mPlanes.queries == 0,
                        "another display's task moved");
                """);
    }

    @Test
    public void aBackgroundAppFullscreenIsReleasedWhetherOrNotItsWindowIsFramed() throws Exception {
        verify("""
                f.mAppRestoreBounds.put(42, new Rect());
                f.mExitRemovesRestoreBounds = true;
                check(f.onWindowingModeChanged(f, 4, 42, 5, false, List.of()),
                        "a framed background app fullscreen was not released");
                check(f.mAppRestoreBounds.isEmpty(), "released restore bounds remained");
                f = new Fixture();
                f.mPlanes.left = window;
                f.frames = false;
                f.mAppRestoreBounds.put(42, new Rect());
                check(f.onWindowingModeChanged(f, 4, 42, 5, false, List.of()),
                        "a freeform background app fullscreen was not released");
                """);
    }

    private static void verify(final String scenario) throws Exception {
        RuntimeSourceFixture.verify("""
                static class Rect { }
                static class FrameworkTaskSnapshot { }
                static class Planes {
                    Rect left, restored;
                    Object restoredTarget;
                    int adopted, queries, restoredMode = -1;
                    void adoptFullscreenTask(Object service, int display, int task, Object ownership,
                            java.util.List<FrameworkTaskSnapshot> previous) {
                        adopted++;
                    }
                    Rect leftFullscreenBounds(Object service, int display, int task, int mode) {
                        queries++;
                        return mode == 1 ? null : left;
                    }
                    boolean restoreWindow(Object service, int display, int task, Rect bounds, int density,
                            int mode, Object target) {
                        check(task == 42 && display == 4, "the plane restored another task");
                        restored = bounds;
                        restoredMode = mode;
                        restoredTarget = target;
                        return true;
                    }
                }
                interface WindowExit { boolean show(int displayId, int taskId, Rect bounds); }
                static class DesktopTaskDensity { static final int UNCHANGED = 0; }
                static class Log { static void i(String tag, String message) {} }
                static final String TAG = "fixture";
                static final int WINDOWING_MODE_FULLSCREEN = 1;
                static final int WINDOWING_MODE_FREEFORM = 5;
                final Map<Integer, Rect> mAppRestoreBounds = new HashMap<>();
                final Planes mPlanes = new Planes();
                final Object mOwnership = new Object();
                final int mDisplayId = 4;
                boolean frames = true, mExitRemovesRestoreBounds;
                Rect shown;
                int shownTask = -1, shownDisplay = -1;
                final WindowExit mWindowExit = (display, task, bounds) -> {
                    shown = bounds;
                    shownTask = task;
                    shownDisplay = display;
                    if (frames && mExitRemovesRestoreBounds) mAppRestoreBounds.remove(task);
                    return frames;
                };
                public static void verify() {
                    Fixture f = new Fixture();
                    Rect window = new Rect();
                    f.mPlanes.left = window;
                """ + scenario + "}\n" + RuntimeSourceFixture.methods(
                "ShellFullscreenTaskArea", "onWindowingModeChanged"));
    }
}
