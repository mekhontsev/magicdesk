package io.github.mekhontsev.magicdesk;

import org.junit.Test;

/**
 * Desktop restores its windows in one transition: a window that MagicDesk frames moves with its
 * frame and keeps its windowing mode, so Android's caption never replaces the frame; any other
 * window is restored as a freeform window. Both callers, the restore of parked windows and of the
 * last visible windows, restore through the Desktop that owns the frames.
 */
public final class DesktopWindowRestoreTest {
    private static final String RECT = """
            static final class Rect {
                final int left, top, right, bottom;
                Rect(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }
                public String toString() { return left + "," + top + "," + right + "," + bottom; }
            }
            static Rect at(int left) { return new Rect(left, 100, left + 500, 600); }
            """;

    private static final String LAYOUT_STUBS = RECT + """
            static final int WINDOWING_MODE_FREEFORM = 5;
            static final List<String> log = new ArrayList<>();
            static final Object SERVICE = new Object();
            static final class FrameworkWindowingApi {
                Object newTransaction() { return new ArrayList<String>(); }
                Class<?> transactionClass() { return ArrayList.class; }
                @SuppressWarnings("unchecked") static List<String> ops(Object t) { return (List<String>) t; }
                void setWindowingMode(Object t, Object token, int mode) { ops(t).add("mode " + token + "=" + mode); }
                void setForceTranslucent(Object t, Object token, boolean translucent) {
                    ops(t).add("translucent " + token + "=" + translucent);
                }
                void reorder(Object t, Object token, boolean onTop, boolean includingParents) {
                    ops(t).add("reorder " + token + " top=" + onTop + " parents=" + includingParents);
                }
            }
            static final FrameworkWindowingApi WINDOWING = new FrameworkWindowingApi();
            static final class FrameworkRuntime {
                static FrameworkRuntime current() { return new FrameworkRuntime(); }
                FrameworkWindowingApi windowing() { return WINDOWING; }
            }
            static final Set<Integer> missing = new HashSet<>();
            static final class HiddenTaskApi {
                static Object requireTask(Object service, int displayId, int taskId) {
                    if (missing.contains(taskId)) throw new IllegalStateException("task " + taskId + " is gone");
                    return "task" + taskId;
                }
                static Object getTaskToken(Object task) { return task; }
                record DisplayTasks(Object service, int displayId) {
                    Object require(int taskId) { return requireTask(service, displayId, taskId); }
                }
            }
            static final class FrameworkWindowGeometry {
                interface Plan { void apply(FrameworkWindowingApi windowing, Object t, Object token); }
                static Plan plan(Object task, Rect bounds) {
                    return (windowing, t, token) -> FrameworkWindowingApi.ops(t).add("bounds " + token + "=" + bounds);
                }
                static void finishPlacement(Object service, int displayId, int taskId, Rect bounds) {
                    log.add("finish " + taskId);
                }
            }
            static final class TaskCaptionInsetsCommand {
                static void addCaptionInsetOperation(Object t, Object token, boolean exclude) {
                    FrameworkWindowingApi.ops(t).add("caption " + token + " excluded=" + exclude);
                }
            }
            static final class ShellWindowTransitionExecutor {
                enum SystemTransition { CHANGE }
                static void startForShellAdoption(int displayId, SystemTransition transition, Class<?> type,
                        Object transaction, String reason) {
                    log.add(transition + " " + reason + " " + transaction);
                }
            }
            static final class FrameworkWindowCommitBarrier {
                static void awaitSystemTransitions() { log.add("commit"); }
            }
            static final class TaskDisplayAreaLaunchCommand {
                static void waitForTaskFreeformBounds(Object service, int displayId, int taskId, Rect bounds) {
                    log.add("settled " + taskId);
                }
            }
            """;

    private static void verifyLayout(final String scenario) throws Exception {
        RuntimeSourceFixture.verify(LAYOUT_STUBS
                + RuntimeSourceFixture.methods("TaskWindowingCommand", "restoreLayout", "validateGeometry")
                + RuntimeSourceFixture.nestedClass("TaskWindowingCommand", "FramedWindows") + """
                /** Places window 11 through its frame. */
                static final FramedWindows FRAMES = new FramedWindows() {
                    public boolean frames(int taskId) { return taskId == 11; }
                    public boolean addPlacement(int taskId, Rect bounds, FrameworkWindowingApi windowing,
                            Object transaction) {
                        if (taskId != 11) return false;
                        FrameworkWindowingApi.ops(transaction).add("frame task" + taskId + "=" + bounds);
                        return true;
                    }
                };
                public static void verify() throws Exception {
                """ + scenario + "}\n");
    }

    @Test public void aFramedWindowKeepsItsFrameInTheRestoreTransition() throws Exception {
        verifyLayout("""
                restoreLayout(SERVICE, 7, new int[]{10, 11, 12}, new Rect[]{at(0), at(1000), at(2000)}, FRAMES);
                check(log.equals(List.of(
                        "CHANGE restore-desktop-tasks [mode task10=5, bounds task10=0,100,500,600,"
                                + " translucent task10=false, caption task10 excluded=false,"
                                + " reorder task10 top=true parents=true,"
                                + " frame task11=1000,100,1500,600,"
                                + " reorder task11 top=true parents=true,"
                                + " mode task12=5, bounds task12=2000,100,2500,600,"
                                + " translucent task12=false, caption task12 excluded=false,"
                                + " reorder task12 top=true parents=true]",
                        "commit", "finish 10", "settled 10", "finish 12", "settled 12")),
                        "a framed window became freeform, or the windows were not restored back"
                                + " to front in one transition: " + log);
                """);
    }

    @Test public void withoutFramesEveryWindowIsRestoredAsAFreeformWindow() throws Exception {
        verifyLayout("""
                restoreLayout(SERVICE, 7, new int[]{11}, new Rect[]{at(1000)}, null);
                check(log.get(0).equals("CHANGE restore-desktop-tasks [mode task11=5,"
                        + " bounds task11=1000,100,1500,600, translucent task11=false,"
                        + " caption task11 excluded=false, reorder task11 top=true parents=true]")
                        && log.subList(1, log.size()).equals(List.of("commit", "finish 11", "settled 11")),
                        "a display without a Desktop: " + log);
                """);
    }

    @Test public void anInvalidOrStaleRestoreChangesNothing() throws Exception {
        verifyLayout("""
                for (Runnable invalid : List.<Runnable>of(
                        () -> { try { restoreLayout(SERVICE, 7, new int[]{10, 10},
                                new Rect[]{at(0), at(0)}, FRAMES); } catch (ReflectiveOperationException e) {
                                throw new AssertionError(e); } },
                        () -> { try { restoreLayout(SERVICE, 7, new int[]{10},
                                new Rect[]{new Rect(5, 5, 5, 9)}, FRAMES); } catch (ReflectiveOperationException e) {
                                throw new AssertionError(e); } })) {
                    try {
                        invalid.run();
                        check(false, "an invalid restore was accepted");
                    } catch (IllegalArgumentException expected) { }
                }
                missing.add(12);
                try {
                    restoreLayout(SERVICE, 7, new int[]{10, 11, 12}, new Rect[]{at(0), at(1000), at(2000)}, FRAMES);
                    check(false, "a restore of a closed window succeeded");
                } catch (IllegalStateException expected) { }
                check(log.isEmpty(), "a failed restore moved windows: " + log);
                """);
    }

    @Test public void theObserverRecordsFramedPlacementsOnlyOnceTheRestoreCommitted() throws Exception {
        RuntimeSourceFixture.verify(RECT + """
                static final List<String> log = new ArrayList<>();
                static final Object SERVICE = new Object();
                static final class FrameworkWindowingApi { }
                static final FrameworkWindowingApi WINDOWING = new FrameworkWindowingApi();
                static final class ShellWindowFrames {
                    static final class Placement {
                        final int taskId;
                        Placement(int taskId) { this.taskId = taskId; }
                        public String toString() { return "placement" + taskId; }
                    }
                    final Set<Integer> framed = new HashSet<>();
                    boolean isFramed(int taskId) { return framed.contains(taskId); }
                    Placement addPlacement(int displayId, int taskId, Rect bounds, boolean keepUnmoved,
                            FrameworkWindowingApi windowing, Object transaction) {
                        if (!framed.contains(taskId)) return null;
                        log.add("frame " + taskId + "=" + bounds + (keepUnmoved ? " keepUnmoved" : ""));
                        return new Placement(taskId);
                    }
                    void placed(List<Placement> placements) { log.add("placed " + placements); }
                }
                static boolean restoreFails;
                static final class TaskWindowingCommand {
                    interface FramedWindows {
                        boolean frames(int taskId);
                        boolean addPlacement(int taskId, Rect bounds, FrameworkWindowingApi windowing,
                                Object transaction) throws ReflectiveOperationException;
                    }
                    static void restoreLayout(Object service, int displayId, int[] taskIds, Rect[] bounds,
                            FramedWindows framed) throws ReflectiveOperationException {
                        check(service == SERVICE && displayId == 7, "restored elsewhere");
                        for (int i = 0; i < taskIds.length; i++) {
                            if (!framed.addPlacement(taskIds[i], bounds[i], WINDOWING, "transaction")) {
                                log.add("freeform " + taskIds[i]);
                            }
                        }
                        if (restoreFails) throw new IllegalStateException("transition did not commit");
                        log.add("committed");
                    }
                }
                static final class ShellDesktopFocusController {
                    static final class FocusTransfer implements AutoCloseable {
                        public void close() { log.add("focus settled"); }
                    }
                    FocusTransfer beginFocusTransfer() { log.add("focus transfer"); return new FocusTransfer(); }
                }
                static final class FullscreenTaskArea {
                    final Set<Integer> planes = new HashSet<>();
                    boolean ownsFullscreenTask(int taskId) { return planes.contains(taskId); }
                }
                final ShellWindowFrames mWindowFrames = new ShellWindowFrames();
                final FullscreenTaskArea mFullscreenTaskArea = new FullscreenTaskArea();
                final ShellDesktopFocusController mFocusController = new ShellDesktopFocusController();
                final Object mService = SERVICE;
                final int mConfiguredDisplayId = 7;
                boolean mClosed;
                static String usefulMessage(Throwable error) { return error.getMessage(); }
                """ + RuntimeSourceFixture.methods("ShellTaskObserver", "restoreDesktopWindows",
                        "framedWindows", "isFramedWindow") + """
                public static void verify() {
                    Fixture observer = new Fixture();
                    // 12 left its frame for a fullscreen plane.
                    observer.mWindowFrames.framed.addAll(List.of(11, 12));
                    observer.mFullscreenTaskArea.planes.add(12);
                    observer.restoreDesktopWindows(7, new int[]{10, 11, 12},
                            new Rect[]{at(0), at(1000), at(2000)});
                    check(log.equals(List.of("focus transfer", "freeform 10",
                            "frame 11=1000,100,1500,600 keepUnmoved",
                            "freeform 12", "committed", "placed [placement11]", "focus settled")),
                            "a framed window was not restored through its frame, or was recorded"
                                    + " before its transition committed: " + log);

                    log.clear();
                    restoreFails = true;
                    try {
                        observer.restoreDesktopWindows(7, new int[]{11}, new Rect[]{at(1000)});
                        check(false, "a failed restore succeeded");
                    } catch (IllegalStateException expected) {
                        check(expected.getMessage().contains("transition did not commit"), "lost the cause");
                    }
                    check(!log.contains("placed [placement11]"), "a failed restore recorded its placement");
                    restoreFails = false;

                    try {
                        observer.restoreDesktopWindows(3, new int[]{11}, new Rect[]{at(0)});
                        check(false, "a window of another display was restored by this Desktop");
                    } catch (IllegalArgumentException expected) { }
                    observer.mClosed = true;
                    try {
                        observer.restoreDesktopWindows(7, new int[]{11}, new Rect[]{at(0)});
                        check(false, "a closed observer restored windows");
                    } catch (IllegalStateException expected) { }
                }
                """);
    }

    @Test public void aDisplayWithoutADesktopRestoresFreeformWindows() throws Exception {
        RuntimeSourceFixture.verify(RECT + """
                static final List<String> log = new ArrayList<>();
                static final Object SERVICE = new Object();
                interface FramedWindows { }
                static final class TaskWindowingCommand {
                    static void restoreLayout(Object service, int displayId, int[] taskIds, Rect[] bounds,
                            FramedWindows framed) {
                        log.add("freeform display=" + displayId + " frames=" + framed);
                    }
                }
                static final class Observer {
                    void restoreDesktopWindows(int displayId, int[] taskIds, Rect[] bounds) {
                        log.add("desktop display=" + displayId);
                    }
                }
                static final class Session {
                    final int displayId;
                    final Observer observer = new Observer();
                    Session(int displayId) { this.displayId = displayId; }
                }
                final Object mLock = new Object();
                final Map<Object, Session> mSessions = new HashMap<>();
                """ + RuntimeSourceFixture.methods("ShellTaskObserverManager", "restoreDesktopWindows") + """
                public static void verify() throws Exception {
                    Fixture manager = new Fixture();
                    manager.mSessions.put("callback", new Session(7));
                    manager.restoreDesktopWindows(SERVICE, 7, new int[]{11}, new Rect[]{at(0)});
                    manager.restoreDesktopWindows(SERVICE, 3, new int[]{11}, new Rect[]{at(0)});
                    check(log.equals(List.of("desktop display=7", "freeform display=3 frames=null")),
                            "restores: " + log);
                }
                """);
    }

    @Test public void parkedWindowsAreRestoredByTheirDesktopBackToFront() throws Exception {
        RuntimeSourceFixture.verify(RECT + """
                static final List<String> log = new ArrayList<>();
                static final class ParkedTask {
                    final int taskId; final boolean fullscreen; final Rect bounds;
                    ParkedTask(int taskId, boolean fullscreen, Rect bounds) {
                        this.taskId = taskId; this.fullscreen = fullscreen; this.bounds = bounds;
                    }
                }
                static final class DesktopDisplayTarget {
                    final int workspaceDisplayId;
                    DesktopDisplayTarget(int displayId) { workspaceDisplayId = displayId; }
                }
                static final class FloatingWindowController {
                    static Rect getWindowBounds(int displayId, Rect bounds) { return bounds; }
                }
                static final class ShellAccess {
                    static void restoreDesktopWindows(int displayId, int[] taskIds, Rect[] bounds) {
                        log.add(displayId + " " + Arrays.toString(taskIds) + " " + Arrays.toString(bounds));
                    }
                    static String run(String command) {
                        throw new AssertionError("restored windows outside the Desktop: " + command);
                    }
                }
                """ + RuntimeSourceFixture.methods("DesktopTaskParkingController", "restoreWindowLayout") + """
                public static void verify() throws Exception {
                    // Saved top first: 12 is the top window, 13 a fullscreen task, 14 was not restored.
                    restoreWindowLayout(new DesktopDisplayTarget(7), List.of(
                            new ParkedTask(12, false, at(2000)), new ParkedTask(13, true, at(0)),
                            new ParkedTask(10, false, at(0)), new ParkedTask(14, false, at(4000))),
                            List.of(10, 12, 13));
                    check(log.equals(List.of("7 [10, 12] [0,100,500,600, 2000,100,2500,600]")),
                            "parked windows: " + log);
                    log.clear();
                    restoreWindowLayout(new DesktopDisplayTarget(7), List.of(new ParkedTask(13, true, at(0))),
                            List.of(13));
                    check(log.isEmpty(), "a restore without windows: " + log);
                }
                """);
    }

    @Test public void lastVisibleWindowsAreRestoredByTheirDesktopBackToFront() throws Exception {
        RuntimeSourceFixture.verify("""
                static final class Rect {
                    final int left, top, right, bottom;
                    Rect(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }
                    Rect(Rect r) { this(r.left, r.top, r.right, r.bottom); }
                    public String toString() { return left + "," + top + "," + right + "," + bottom; }
                }
                static final List<String> log = new ArrayList<>();
                static final class FrameworkTaskSnapshot { }
                static RuntimeException restoreFailure;
                static final class ShellAccess {
                    static FrameworkTaskSnapshot[] readTaskInventory(int displayId)
                            throws IOException {
                        return new FrameworkTaskSnapshot[0];
                    }
                    static void restoreDesktopWindows(int displayId, int[] taskIds, Rect[] bounds)
                            throws IOException {
                        if (restoreFailure != null) throw restoreFailure;
                        log.add(displayId + " " + Arrays.toString(taskIds) + " " + Arrays.toString(bounds));
                    }
                    static String run(String command) {
                        throw new AssertionError("restored windows outside the Desktop: " + command);
                    }
                }
                static final class TaskCommandQueue { static void execute(Runnable task) { task.run(); } }
                /** A Desktop window, such as a framed one, or another task. */
                static final class TaskEntry {
                    final int taskId; final boolean window; final Rect bounds;
                    TaskEntry(int taskId, boolean window, Rect bounds) {
                        this.taskId = taskId; this.window = window; this.bounds = bounds;
                    }
                    boolean isDesktopWindow() { return window; }
                    boolean hasBounds() { return bounds.right > bounds.left && bounds.bottom > bounds.top; }
                }
                static List<TaskEntry> current = new ArrayList<>();
                static List<TaskEntry> parseTasks(FrameworkTaskSnapshot[] snapshots, int displayId) {
                    return current;
                }
                static TaskEntry findMatchingTask(List<TaskEntry> currentTasks, TaskEntry savedTask) {
                    return currentTasks.stream().filter(task -> task.taskId == savedTask.taskId)
                            .findFirst().orElse(null);
                }
                static final class ActionResult {
                    final boolean success; final String message;
                    ActionResult(boolean success, String message) { this.success = success; this.message = message; }
                }
                interface ActionCallback { void onComplete(ActionResult result); }
                static String usefulMessage(Throwable error) { return error.getMessage(); }
                """ + RuntimeSourceFixture.methods("TaskRepository", "restoreFreeformStack", "complete")
                        + RuntimeSourceFixture.nestedClass("TaskRepository", "RestoredTask") + """
                public static void verify() {
                    final List<ActionResult> results = new ArrayList<>();
                    current = List.of(new TaskEntry(10, true, new Rect(0, 0, 9, 9)),
                            new TaskEntry(11, false, new Rect(0, 0, 9, 9)),
                            new TaskEntry(12, true, new Rect(0, 0, 9, 9)));
                    // Saved top first: 12 is the top window; 11 is no longer a window.
                    restoreFreeformStack(7, List.of(new TaskEntry(12, true, new Rect(200, 0, 300, 90)),
                            new TaskEntry(11, true, new Rect(100, 0, 200, 90)),
                            new TaskEntry(10, true, new Rect(0, 0, 100, 90))), results::add);
                    check(log.equals(List.of("7 [10, 12] [0,0,100,90, 200,0,300,90]")),
                            "last visible windows: " + log);
                    check(results.size() == 1 && results.get(0).success, "the restore did not complete");

                    restoreFailure = new IllegalArgumentException("invalid geometry placement");
                    results.clear();
                    restoreFreeformStack(7, List.of(new TaskEntry(10, true, new Rect(0, 0, 100, 90))),
                            results::add);
                    check(results.size() == 1 && !results.get(0).success
                            && results.get(0).message.equals("invalid geometry placement"),
                            "a failed restore left the Desktop waiting for its windows");
                }
                """);
    }
}
