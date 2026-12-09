package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.graphics.Rect;

import java.util.List;

import org.junit.Test;

/**
 * A window that MagicDesk frames is one task to Desktop: its application task, carrying the frame
 * task of its window root. Frame tasks are never windows of their own. Android's {@code Rect} has
 * no fields in local unit tests; {@link TaskEntryWindowTest} covers the geometry.
 */
public final class TaskRepositoryFrameTest {
    private static final String FRAME = BuildConfig.APPLICATION_ID + "/" + WindowFrameActivity.class.getName();
    private static final String SHORT_FRAME = BuildConfig.APPLICATION_ID + "/.WindowFrameActivity";

    private static FrameworkTaskSnapshot task(final int root, final int id, final String component) {
        final String pkg = component.substring(0, component.indexOf('/'));
        return new FrameworkTaskSnapshot(null, root, id, 0, 1, 0, 1, null, null,
                component, component, pkg, pkg, 10000, pkg, new Rect(), true, false, null);
    }

    /** A task in {@code mode}; a frame names the application {@code framed} frames, or -1. */
    private static FrameworkTaskSnapshot task(final int root, final int id, final String component,
            final int mode, final int framed) {
        final String pkg = component.substring(0, component.indexOf('/'));
        return new FrameworkTaskSnapshot(null, root, id, 0, 1, mode, 1, null, null,
                component, component, pkg, pkg, 10000, pkg, new Rect(), true, false, null, null,
                AppProfile.UNKNOWN_USER_ID, 1f, framed);
    }

    private static List<TaskRepository.TaskEntry> parse(final FrameworkTaskSnapshot... tasks) {
        return TaskRepository.parseTasks(tasks, 0);
    }

    @Test public void aFramedApplicationCarriesItsFrameAndTheFrameIsNoTask() {
        for (final String frame : new String[]{FRAME, SHORT_FRAME}) {
            final var tasks = parse(task(40, 41, frame), task(40, 42, "com.example/.Main"),
                    task(50, 50, "com.example/.Other"));
            assertEquals(2, tasks.size());
            assertEquals(42, tasks.get(0).taskId);
            assertEquals(41, tasks.get(0).frameTaskId);
            assertTrue(tasks.get(0).isFramedWindow());
            assertEquals(50, tasks.get(1).taskId);
            assertEquals(-1, tasks.get(1).frameTaskId);
        }
    }

    @Test public void theFrameIsFoundWhicheverOrderTheTasksArrive() {
        final var tasks = parse(task(40, 42, "com.example/.Main"), task(40, 41, FRAME));
        assertEquals(1, tasks.size());
        assertEquals(41, tasks.get(0).frameTaskId);
    }

    @Test public void aFrameWhoseApplicationLeftIsNoTask() {
        assertTrue(parse(task(40, 41, FRAME)).isEmpty());
        assertTrue(parse(task(60, 60, FRAME)).isEmpty());
    }

    @Test public void onlyTheFrameOfTheSameRootFramesATask() {
        final var tasks = parse(task(40, 41, FRAME), task(70, 71, "com.example/.SplitStage"),
                task(80, 80, "com.example/.Main"));
        assertEquals(2, tasks.size());
        for (final var task : tasks) assertEquals(-1, task.frameTaskId);
    }

    @Test public void anApplicationThatLeftItsRootIsStillTheWindowOfTheFrameThatNamesIt() {
        final var tasks = parse(task(40, 41, FRAME, 0, 42),
                task(42, 42, "com.example/.Main", FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW, -1));
        assertEquals(1, tasks.size());
        assertEquals(42, tasks.get(0).taskId);
        assertEquals(41, tasks.get(0).frameTaskId);
        assertEquals(40, tasks.get(0).rootTaskId);
        assertTrue(tasks.get(0).isFramedWindow());
    }

    @Test public void anApplicationInAFrameKeepsItWhenTheFrameNamesIt() {
        final var tasks = parse(task(40, 41, FRAME, 0, 42), task(40, 42, "com.example/.Main",
                FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW, -1));
        assertEquals(1, tasks.size());
        assertEquals(41, tasks.get(0).frameTaskId);
        assertEquals(40, tasks.get(0).rootTaskId);
    }

    @Test public void onlyAWindowOfItsOwnIsTheWindowOfTheFrameItLeft() {
        // A fullscreen plane holds the application, or it is fullscreen on its own.
        for (final FrameworkTaskSnapshot application : new FrameworkTaskSnapshot[]{
                task(90, 42, "com.example/.Main", FrameworkTaskSnapshot.WINDOWING_MODE_FULLSCREEN, -1),
                task(90, 42, "com.example/.Main", FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW, -1),
                task(42, 42, "com.example/.Main", FrameworkTaskSnapshot.WINDOWING_MODE_FULLSCREEN, -1)}) {
            final var tasks = parse(task(40, 41, FRAME, 0, 42), application);
            assertEquals(1, tasks.size());
            assertEquals(-1, tasks.get(0).frameTaskId);
            assertEquals(application.rootTaskId, tasks.get(0).rootTaskId);
        }
    }

    @Test public void aFrameThatLostItsApplicationFramesNoOtherWindow() {
        final var tasks = parse(task(40, 41, FRAME, 0, 43),
                task(42, 42, "com.example/.Main", FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW, -1));
        assertEquals(1, tasks.size());
        assertEquals(-1, tasks.get(0).frameTaskId);
        // A frame whose root still holds its application names no other window either.
        final var held = parse(task(40, 41, FRAME, 0, 42), task(40, 44, "com.example/.Main",
                FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW, -1),
                task(42, 42, "com.example/.Other", FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW, -1));
        assertEquals(2, held.size());
        assertEquals(41, held.get(0).frameTaskId);
        assertEquals(-1, held.get(1).frameTaskId);
    }

    @Test public void anotherPackagesActivityNamedLikeTheFrameIsAnApplication() {
        final var tasks = parse(task(40, 41, "com.example/" + WindowFrameActivity.class.getName()),
                task(40, 42, "com.example/.Main"));
        assertEquals(2, tasks.size());
        for (final var task : tasks) assertEquals(-1, task.frameTaskId);
    }

    @Test public void aLiveLookupReadsAWindowAsDesktopPresentsIt() throws Exception {
        RuntimeSourceFixture.verify("""
                static final String MULTI_WINDOW_MODE = "multi-window";
                static final class TaskEntry {
                    final int taskId, displayId, frameTaskId; final String windowingMode;
                    TaskEntry(int taskId, int displayId, String mode, int frameTaskId) {
                        this.taskId = taskId; this.displayId = displayId;
                        this.windowingMode = mode; this.frameTaskId = frameTaskId;
                    }
                }
                static final class FrameworkTaskSnapshot {
                    final TaskEntry entry;
                    FrameworkTaskSnapshot(TaskEntry entry) { this.entry = entry; }
                }
                static TaskEntry entry(FrameworkTaskSnapshot snapshot) {
                    return snapshot == null ? null : snapshot.entry;
                }
                static TaskEntry live;
                static List<TaskEntry> folded = List.of();
                static int inventoryReads;
                static final class ShellAccess {
                    static FrameworkTaskSnapshot findLiveTask(int displayId, int taskId) {
                        return live == null ? null : new FrameworkTaskSnapshot(live);
                    }
                    static FrameworkTaskSnapshot[] readTaskInventory(int displayId) {
                        check(displayId == 3, "read the inventory of another display");
                        inventoryReads++;
                        return new FrameworkTaskSnapshot[0];
                    }
                }
                static List<TaskEntry> parseTasks(FrameworkTaskSnapshot[] tasks, int displayId) {
                    check(displayId == 3, "folded the tasks of another display");
                    return folded;
                }
                public static void verify() throws Exception {
                    // A freeform window is read as Android reports it, without the inventory.
                    live = new TaskEntry(42, 3, "freeform", -1);
                    check(findLiveTask(-1, 42) == live && inventoryReads == 0, "freeform window");
                    // A framed application is the window that carries its frame.
                    final TaskEntry window = new TaskEntry(42, 3, MULTI_WINDOW_MODE, 41);
                    folded = List.of(window);
                    live = new TaskEntry(42, 3, MULTI_WINDOW_MODE, -1);
                    check(findLiveTask(-1, 42) == window, "framed application lost its frame");
                    // A frame task is no window of its own.
                    live = new TaskEntry(41, 3, MULTI_WINDOW_MODE, -1);
                    check(findLiveTask(-1, 41) == null, "a frame task was read as a window");
                    live = null;
                    check(findLiveTask(-1, 42) == null, "a removed task was found");
                }
                """ + RuntimeSourceFixture.methods("TaskRepository", "findLiveTask"));
    }
}
