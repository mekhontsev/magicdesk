package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * A reused fullscreen task returns to Desktop with its remembered bounds as a Desktop window:
 * framed by MagicDesk, a freeform window, or a captionless one when it is maximized. Reuse reads
 * tasks as Desktop presents them, so a framed window is the window it is looking for.
 */
public final class ExistingTaskDesktopWindowTest {
    @Test
    public void aReusedTaskSettlesAsAFramedWindow() throws Exception {
        verify("""
                observed.add(entry(7, 7, 0, "fullscreen"));
                // The window root 30 holds the frame task and the application.
                observed.add(framed(30, 7, 0));
                waitForDesktopWindow(7, 0);
                """);
    }

    @Test
    public void aReusedTaskSettlesAsACaptionlessWindow() throws Exception {
        verify("""
                observed.add(entry(7, 7, 0, "fullscreen"));
                observed.add(entry(7, 7, 0, "multi-window"));
                waitForDesktopWindow(7, 0);
                """);
    }

    @Test
    public void aReusedTaskSettlesAsAFreeformWindow() throws Exception {
        verify("""
                observed.add(entry(7, 7, 0, "freeform"));
                waitForDesktopWindow(7, 0);
                """);
    }

    @Test
    public void otherPresentationsAreNotDesktopWindows() throws Exception {
        verify("""
                // A split screen's child shares the mode inside its organizer root.
                rejects(entry(3, 7, 0, "multi-window"), "a split-screen child");
                rejects(entry(7, 7, 2, "multi-window"), "a window on another display");
                rejects(entry(7, 7, 0, "fullscreen"), "a fullscreen task");
                rejects(null, "a removed task");
                """);
    }

    @Test
    public void aFramedWindowIsTheReusedWindowOfItsApplication() throws Exception {
        verify("""
                // The application's fullscreen task and its framed window on the same display.
                tasks.add(entry(5, 5, 0, "fullscreen"));
                tasks.add(framed(30, 7, 0));
                check(findBestTask(0, TARGET, 0, true).taskId == 7,
                        "reuse took a fullscreen task over the application's framed window");
                check(findBestTask(0, TARGET, 0, false).taskId == 5,
                        "reuse took the framed window for a fullscreen request");
                check(matchesWindowingMode(framed(30, 7, 0), true)
                        && !matchesWindowingMode(framed(30, 7, 0), false),
                        "a framed window is a Desktop window, not a fullscreen task");
                """);
    }

    @Test
    public void attachingAFullscreenTaskAsAWindowAwaitsEitherPresentation() throws Exception {
        final String reuse = RuntimeSourceFixture.methods("ExistingTaskController", "reuseIfExists");
        final int attach = reuse.indexOf("setFreeform(");
        assertTrue("reuse no longer attaches a fullscreen task as a window", attach >= 0);
        final String afterAttach = reuse.substring(attach);
        final int wait = afterAttach.indexOf("waitFor");
        assertTrue("reuse must await a Desktop window after attaching it",
                wait >= 0 && afterAttach.startsWith("waitForDesktopWindow(", wait));
    }

    @Test
    public void reuseReadsTasksAsDesktopPresentsThem() throws Exception {
        final String candidates = RuntimeSourceFixture.methods("ExistingTaskController", "findTasks");
        final String task = RuntimeSourceFixture.methods("ExistingTaskController", "findTask");
        assertTrue("reuse must read folded tasks, in which a framed window is its application"
                        + " and the frame task is no application of its own",
                candidates.contains("TaskRepository.parseTasks(")
                        && task.contains("TaskRepository.findLiveTask("));
    }

    private static void verify(final String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static final long TASK_STATE_TIMEOUT_MILLIS = 6000;
                static final long TASK_STATE_POLL_MILLIS = 100;
                static final class Rect {
                    final int left, top, right, bottom;
                    Rect() { this(0, 0, 0, 0); }
                    Rect(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }
                }
                static final class TaskRepository {
                    static final String MULTI_WINDOW_MODE = "multi-window";
                    static final class TaskEntry {
                        final int rootTaskId, taskId, displayId, userId, frameTaskId;
                        final String packageName = "app", windowingMode;
                        final boolean home = false, visible = true;
                        final Rect bounds, contentBounds;
                        TaskEntry(int root, int task, int display, String mode, Rect bounds, int frame,
                                Rect content) {
                            rootTaskId = root; taskId = task; displayId = display; userId = 0;
                            windowingMode = mode; this.bounds = bounds; frameTaskId = frame;
                            contentBounds = content;
                        }
                """ + RuntimeSourceFixture.methods("TaskRepository", "isFreeform", "isFullscreen",
                        "isCaptionlessWindow", "isFramedWindow", "frameGeometry", "isDesktopWindow",
                        "hasBounds") + """
                    }
                }
                static TaskRepository.TaskEntry entry(int root, int task, int display, String mode) {
                    return new TaskRepository.TaskEntry(root, task, display, mode,
                            new Rect(0, 105, 3392, 2273), -1, new Rect(0, 105, 3392, 2273));
                }
                /** An application in its window root, below its frame's title bar. */
                static TaskRepository.TaskEntry framed(int root, int task, int display) {
                    return new TaskRepository.TaskEntry(root, task, display, "multi-window",
                            new Rect(200, 300, 1400, 1300), 32, new Rect(216, 371, 1384, 1284));
                }
                static final class AppLaunchTarget {
                    boolean matchesTask(TaskRepository.TaskEntry task) { return "app".equals(task.packageName); }
                }
                static final AppLaunchTarget TARGET = new AppLaunchTarget();
                static final List<TaskRepository.TaskEntry> tasks = new ArrayList<>();
                static List<TaskRepository.TaskEntry> findTasks(int userId, AppLaunchTarget target) {
                    return tasks;
                }
                static final ArrayDeque<TaskRepository.TaskEntry> observed = new ArrayDeque<>();
                static TaskRepository.TaskEntry current;
                static TaskRepository.TaskEntry findTask(int displayId, int taskId) {
                    if (!observed.isEmpty()) current = observed.removeFirst();
                    return current;
                }
                static class BoundedStateAwaiter {
                    enum Reason { TASK_WINDOWING_MODE }
                    interface IoProbe<T> { T get() throws IOException; }
                    interface Condition<T> { boolean test(T value); }
                    // Each probe reads the next observed state; the last one stays current.
                    static <T> T awaitIo(Reason reason, long timeout, long interval, IoProbe<T> probe,
                            Condition<T> condition) throws IOException {
                        T value = probe.get();
                        while (!condition.test(value) && !observed.isEmpty()) value = probe.get();
                        return value;
                    }
                }
                static void rejects(TaskRepository.TaskEntry task, String name) {
                    observed.clear();
                    current = task;
                    try {
                        waitForDesktopWindow(7, 0);
                    } catch (IOException expected) {
                        check(expected.getMessage().contains("did not become a desktop window"), name);
                        return;
                    }
                    throw new AssertionError(name + " was accepted as a desktop window");
                }
                public static void verify() throws Exception {
                """ + scenario + """
                }
                """ + RuntimeSourceFixture.methods("ExistingTaskController",
                        "waitForDesktopWindow", "matchesWindowingMode", "findBestTask"),
                "WindowFrameGeometry", "ShellBounds");
    }
}
