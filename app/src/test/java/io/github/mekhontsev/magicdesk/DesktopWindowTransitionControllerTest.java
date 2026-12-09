package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.graphics.Rect;

import org.junit.Test;

public final class DesktopWindowTransitionControllerTest {
    private static final int FULLSCREEN = 1;
    private static final int FREEFORM = 5;

    @Test
    public void forgetsFullscreenStateOnlyAfterNativeRestore() {
        assertTrue(DesktopWindowTransitionController
                .shouldForgetManagedFullscreenState(
                        FULLSCREEN, FREEFORM, false, false));

        assertFalse(DesktopWindowTransitionController
                .shouldForgetManagedFullscreenState(
                        FULLSCREEN, FREEFORM, true, false));
        assertFalse(DesktopWindowTransitionController
                .shouldForgetManagedFullscreenState(
                        FULLSCREEN, FREEFORM, false, true));
        assertFalse(DesktopWindowTransitionController
                .shouldForgetManagedFullscreenState(
                        FREEFORM, FULLSCREEN, false, false));
    }

    @Test
    public void onlyASystemEntryUnderALegacyCaptionIsACaptionMaximize() {
        assertTrue(DesktopWindowTransitionController.isCaptionMaximize(FREEFORM, FULLSCREEN, true, true));
        // MagicDesk's own fullscreen already owned a plane for the task.
        assertFalse(DesktopWindowTransitionController.isCaptionMaximize(FREEFORM, FULLSCREEN, false, true));
        // Native Desktop captions maximize to the work area and offer fullscreen separately.
        assertFalse(DesktopWindowTransitionController.isCaptionMaximize(FREEFORM, FULLSCREEN, true, false));
        assertFalse(DesktopWindowTransitionController.isCaptionMaximize(FULLSCREEN, FREEFORM, true, true));
    }

    @Test
    public void captionMaximizeFollowsTheObservedModeChangeAndItsOwnership() throws Exception {
        final String observe = RuntimeSourceFixture.methods("DesktopWindowTransitionController",
                "observeWindowingModeChange");
        assertTrue(observe.indexOf("finishObservedAppFullscreenRestore(state)")
                < observe.indexOf("isCaptionMaximize(previousMode, currentMode, systemFullscreenEntry"));
        final String load = RuntimeSourceFixture.methods("DesktopWindowTransitionController",
                "maximizeCaptionFullscreen");
        assertTrue(load.contains("DesktopOperations.isSessionTransitionInProgress()"));
        assertTrue(load.contains("MagicDeskRuntime.selectDesktopTaskSnapshot(displayId, snapshot)"));
        final String geometry = RuntimeSourceFixture.methods("DesktopWindowTransitionController",
                "observeFreeformGeometry");
        assertTrue(geometry.indexOf("observeFreeformBounds(task.bounds)")
                < geometry.indexOf("FrameworkWindowGeometry.adapted()"));
        final String shell = RuntimeSourceFixture.methods("ShellTaskObserver", "onWindowingModeChanged");
        assertTrue(shell.indexOf("!mFullscreenTaskArea.ownsFullscreenTask(taskId)")
                < shell.indexOf("mFullscreenTaskArea.onWindowingModeChanged("));
        assertTrue(RuntimeSourceFixture.methods("DesktopTaskController", "onWindowingModeChanged")
                .contains("systemFullscreenEntry);"));
    }

    @Test
    public void appEntryOvertakenByPipDoesNotOwnFullscreenOrRestorePip() {
        final var states = new DesktopTaskRuntimeRegistry();
        final var state = states.state(42);
        state.updateImmersiveObservation(true, true);
        state.setAppRequestedFullscreen(true);
        state.beginFullscreenTransition();
        final var controller = controller(states);
        final var pip = observed("2");
        controller.reconcileImmersiveRequests(java.util.List.of(pip), java.util.List.of(), false);
        assertFalse(state.isFullscreenTransition());
        assertFalse(state.isAppRequestedFullscreen());
        state.updateImmersiveObservation(false, true);
        controller.reconcileImmersiveRequests(java.util.List.of(pip), java.util.List.of(), false);
    }

    @Test
    public void onlyFullscreenObservationConfirmsEntryAndLateSnapCannotOwnReplacement() {
        final var states = new DesktopTaskRuntimeRegistry();
        final var state = states.state(42);
        final var controller = controller(states);
        state.updateImmersiveObservation(true, true);
        state.setAppRequestedFullscreen(true);
        state.beginFullscreenTransition();
        controller.reconcileImmersiveRequests(java.util.List.of(observed("freeform")), java.util.List.of(), false);
        assertTrue(state.isFullscreenEntryTransition());
        controller.reconcileImmersiveRequests(java.util.List.of(observed("fullscreen")), java.util.List.of(), false);
        assertFalse(state.isFullscreenTransition());
        assertTrue(state.isAppRequestedFullscreen());
        final var snap = state.beginFullscreenRestoreTransition();
        state.setPendingSnapBounds(new Rect());
        controller.reconcileImmersiveRequests(java.util.List.of(observed("2")), java.util.List.of(), false);
        org.junit.Assert.assertNull(state.pendingSnapBounds());
        state.beginFullscreenTransition();
        assertFalse(snap.finish(true));
        assertTrue(state.isFullscreenEntryTransition());
    }

    private static TaskRepository.TaskEntry observed(String mode) {
        return new TaskRepository.TaskEntry(42, 42, 7, "example.video",
                "example.video/.Main", "example.video/.Main", mode, new Rect(), false, true, true);
    }

    private static DesktopWindowTransitionController controller(DesktopTaskRuntimeRegistry states) {
        final var runtime = new DesktopWindowTransitionController.RuntimeState() {
            public int displayId() { return 7; }
            public boolean isRunning() { return true; }
            public void focusTask(int id) { throw new AssertionError("unexpected focus"); }
            public void demoteTask(int id) { throw new AssertionError("unexpected demotion"); }
            public void scheduleRefresh() {}
            public Boolean hostsWindowControls() { return null; }
        };
        return new DesktopWindowTransitionController(null, null, null,
                new DesktopDisplayTaskState(() -> {}), states, runtime, null);
    }

    @Test
    public void semanticRequestDoesNotExposeItsBoundsInstance() {
        final Rect source = new Rect(10, 20, 800, 600);
        final DesktopWindowTransitionRequest request =
                DesktopWindowTransitionRequest.restoreFreeform(
                        3,
                        42,
                        source,
                        DesktopTaskDensity.INHERIT,
                        "test");

        final Rect first = request.bounds();
        final Rect second = request.bounds();

        assertNotSame(source, first);
        assertNotSame(first, second);
        assertEquals(
                DesktopWindowTransitionRequest.Operation.RESTORE_FREEFORM,
                request.operation);
    }

    @Test
    public void semanticRequestValidatesRequiredGeometry() {
        assertThrows(
                IllegalArgumentException.class,
                () -> DesktopWindowTransitionRequest.restoreFreeform(
                        3,
                        42,
                        null,
                        DesktopTaskDensity.INHERIT,
                        "test"));
        assertThrows(
                IllegalArgumentException.class,
                () -> DesktopWindowTransitionRequest.enterFullscreen(
                        -1,
                        42,
                        DesktopTaskDensity.INHERIT,
                        "test"));
        assertThrows(
                IllegalArgumentException.class,
                () -> DesktopWindowTransitionRequest.enterFullscreen(
                        3,
                        42,
                        DesktopTaskDensity.UNCHANGED,
                        "test"));
    }

    @Test
    public void restoreCanTargetAFullscreenTaskDirectly() {
        assertTrue(DesktopWindowAction.RESTORE.supportsFullscreenTask());
        assertTrue(DesktopWindowAction.SNAP_TOP_LEFT.supportsFullscreenTask());
        assertTrue(DesktopWindowAction.SNAP_TOP_RIGHT.supportsFullscreenTask());
        assertTrue(DesktopWindowAction.SNAP_BOTTOM_LEFT.supportsFullscreenTask());
        assertTrue(DesktopWindowAction.SNAP_BOTTOM_RIGHT.supportsFullscreenTask());
    }

    @Test
    public void expandMaximizesFirstAndOnlyAMaximizedWindowBecomesFullscreen() {
        for (final var axes : io.github.mekhontsev.magicdesk.hosted.HostedMaximization.values()) {
            assertEquals(axes.name(), axes
                            == io.github.mekhontsev.magicdesk.hosted.HostedMaximization.BOTH
                            ? DesktopWindowAction.FULLSCREEN : DesktopWindowAction.MAXIMIZE,
                    DesktopWindowTransitionController.expandStep(true, axes));
            // Fullscreen is the top of the ladder; restore walks back down.
            assertEquals(null, DesktopWindowTransitionController.expandStep(false, axes));
        }
        assertFalse(DesktopWindowAction.EXPAND.supportsFullscreenTask());
    }

    @Test
    public void presentationFollowsTheWorkAreaAndTheStripCapability() throws Exception {
        RuntimeSourceFixture.verify("""
                static final class Rect {
                    final int left, top, right, bottom;
                    Rect(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }
                    @Override public boolean equals(Object o) {
                        return o instanceof Rect r && left == r.left && top == r.top
                                && right == r.right && bottom == r.bottom;
                    }
                    @Override public int hashCode() { return left + 31 * top + 961 * right + 29791 * bottom; }
                }
                public static void verify() {
                    Rect workArea = new Rect(0, 105, 3392, 2273);
                    Rect filling = new Rect(0, 105, 3392, 2273);
                    Rect smaller = new Rect(100, 205, 1700, 1300);
                    // A freeform window filling the work area drops its caption while the strip
                    // hosts controls.
                    check(Boolean.TRUE.equals(presentationTarget(false, filling, workArea, true)),
                            "a maximized window kept Android's caption");
                    check(presentationTarget(false, filling, workArea, false) == null,
                            "a window dropped its caption without strip controls");
                    check(presentationTarget(false, smaller, workArea, true) == null,
                            "a floating window lost its caption");
                    // A captionless window regains its caption when the strip can no longer host
                    // controls, and follows a changed work area by staying captionless.
                    check(Boolean.FALSE.equals(presentationTarget(true, filling, workArea, false)),
                            "a captionless window stayed without controls");
                    check(presentationTarget(true, filling, workArea, true) == null,
                            "a settled captionless window changed presentation");
                    check(Boolean.TRUE.equals(presentationTarget(true, new Rect(0, 80, 3392, 2273),
                            workArea, true)), "a captionless window did not follow the work area");
                }
                """ + RuntimeSourceFixture.methods("DesktopWindowTransitionController",
                "presentationTarget"));
    }

    @Test
    public void captionEntryStaysAWindowUntilDesktopWindowsOrDeclinesIt() throws Exception {
        RuntimeSourceFixture.verify("""
                static final long CAPTION_WINDOWING_BOUND_MILLIS = 5_000L;
                static boolean caption = true, session;
                static final class Handler {
                    final List<Runnable> posted = new ArrayList<>();
                    void postDelayed(Runnable action, long delay) {
                        check(delay == CAPTION_WINDOWING_BOUND_MILLIS, "unbounded entry wait");
                        posted.add(action);
                    }
                    void removeCallbacks(Runnable action) { posted.remove(action); }
                }
                static final class RuntimeState {
                    int refreshes;
                    int displayId() { return 3; }
                    void scheduleRefresh() { refreshes++; }
                }
                static final class Ownership {
                    boolean owned;
                    boolean isOwned() { return owned; }
                }
                static final class DesktopTaskRuntimeState {
                    boolean transition, appRequested;
                    Object restore;
                    final Ownership layout = new Ownership();
                    boolean isFullscreenTransition() { return transition; }
                    boolean isAppRequestedFullscreen() { return appRequested; }
                    Object fullscreenRestoreBounds() { return restore; }
                    Ownership layoutOwnership() { return layout; }
                }
                static final class Registry {
                    final Map<Integer, DesktopTaskRuntimeState> states = new HashMap<>();
                    DesktopTaskRuntimeState find(int taskId) { return states.get(taskId); }
                }
                static final class TaskRepository {
                    static final class TaskEntry {
                        final int taskId, displayId;
                        final String windowingMode;
                        final boolean crossPackage;
                        TaskEntry(int taskId, int displayId, String mode, boolean crossPackage) {
                            this.taskId = taskId; this.displayId = displayId;
                            windowingMode = mode; this.crossPackage = crossPackage;
                        }
                        boolean isFullscreen() { return "fullscreen".equals(windowingMode); }
                        boolean isCaptionlessWindow() { return "multi-window".equals(windowingMode); }
                        boolean hasCrossPackageTopActivity() { return crossPackage; }
                    }
                }
                static final class DesktopManagedTaskPolicy {
                    static boolean isControllableApplicationTask(TaskRepository.TaskEntry task) {
                        return task.taskId != 99;
                    }
                }
                static final class DesktopOperations {
                    static boolean isSessionTransitionInProgress() { return session; }
                }
                static boolean captionMaximizesToFullscreen() { return caption; }
                final Handler mHandler = new Handler();
                final RuntimeState mRuntimeState = new RuntimeState();
                final Registry mTaskStates = new Registry();
                final Map<Integer, Runnable> mCaptionWindowingExpiries = new HashMap<>();
                Map<Integer, String> mObservedWindowingModes = Map.of();
                Set<Integer> mCaptionWindowing = Set.of();
                Set<Integer> mCaptionlessWindows = Set.of();
                static TaskRepository.TaskEntry task(int taskId, String mode) {
                    return new TaskRepository.TaskEntry(taskId, 3, mode, false);
                }
                void observe(String first, String second) {
                    observeCaptionFullscreenEntries(List.of(task(7, first), task(8, second)));
                }
                public static void verify() {
                    Fixture f = new Fixture();
                    f.observe("fullscreen", "freeform");
                    check(f.captionWindowingTasks().isEmpty(), "a task fullscreen from the start was windowed");
                    f.observe("freeform", "freeform");
                    f.observe("fullscreen", "freeform");
                    check(f.captionWindowingTasks().equals(Set.of(7)), "the caption entry left its window");
                    check(f.mHandler.posted.size() == 1, "the entry had no bounded wait");
                    // Windowing records restore bounds and runs MagicDesk transitions for the task.
                    DesktopTaskRuntimeState windowing = new DesktopTaskRuntimeState();
                    windowing.restore = new Object();
                    windowing.transition = true;
                    f.mTaskStates.states.put(7, windowing);
                    f.observe("fullscreen", "freeform");
                    check(f.captionWindowingTasks().equals(Set.of(7)), "windowing ended its own entry");
                    f.observe("freeform", "freeform");
                    check(f.captionWindowingTasks().isEmpty() && f.mHandler.posted.isEmpty(),
                            "a returned window kept its entry");
                    check(f.mRuntimeState.refreshes == 0, "a windowed entry refreshed the chrome");
                    // MagicDesk's own fullscreen already owns the task.
                    f.observe("fullscreen", "freeform");
                    check(f.captionWindowingTasks().isEmpty(), "MagicDesk fullscreen stayed a window");
                    // The snapshot after the mode event is read once Desktop's windowing began,
                    // so Desktop marks an entry no earlier snapshot saw.
                    f.observe("freeform", "freeform");
                    f.beginCaptionWindowing(7);
                    f.observe("fullscreen", "freeform");
                    check(f.captionWindowingTasks().equals(Set.of(7)) && f.mHandler.posted.size() == 1,
                            "Desktop's windowing lost an entry no snapshot saw");
                    f.observe("freeform", "freeform");
                    check(f.captionWindowingTasks().isEmpty() && f.mHandler.posted.isEmpty(),
                            "a window Desktop returned kept its entry");
                    f.mTaskStates.states.clear();
                    // A declined entry hands the chrome to the fullscreen application at once.
                    f.observe("freeform", "freeform");
                    f.observe("fullscreen", "freeform");
                    f.endCaptionWindowing(7);
                    check(f.captionWindowingTasks().isEmpty() && f.mHandler.posted.isEmpty()
                            && f.mRuntimeState.refreshes == 1, "a declined entry kept the taskbar");
                    f.observe("fullscreen", "freeform");
                    check(f.captionWindowingTasks().isEmpty(), "a declined entry came back");
                    // Without its mode event the entry expires to the fullscreen application.
                    f.observe("freeform", "freeform");
                    f.observe("freeform", "fullscreen");
                    check(f.captionWindowingTasks().equals(Set.of(8)), "a second window missed its entry");
                    f.mHandler.posted.remove(0).run();
                    check(f.captionWindowingTasks().isEmpty() && f.mRuntimeState.refreshes == 2,
                            "an expired entry kept the taskbar");
                    // Only an unowned entry from a window under a legacy caption is windowed.
                    f.observe("freeform", "freeform");
                    caption = false;
                    f.observe("fullscreen", "freeform");
                    caption = true;
                    check(f.captionWindowingTasks().isEmpty(), "a native caption's fullscreen was windowed");
                    f.observe("freeform", "freeform");
                    session = true;
                    f.observe("fullscreen", "freeform");
                    session = false;
                    check(f.captionWindowingTasks().isEmpty(), "a session transition was windowed");
                    f.observe("freeform", "freeform");
                    DesktopTaskRuntimeState layout = new DesktopTaskRuntimeState();
                    layout.layout.owned = true;
                    f.mTaskStates.states.put(7, layout);
                    f.observe("fullscreen", "freeform");
                    check(f.captionWindowingTasks().isEmpty(), "a layout-owned window was windowed");
                    f.mTaskStates.states.clear();
                    f.observeCaptionFullscreenEntries(List.of(task(99, "freeform"),
                            new TaskRepository.TaskEntry(5, 3, "freeform", true),
                            new TaskRepository.TaskEntry(6, 4, "freeform", false)));
                    f.observeCaptionFullscreenEntries(List.of(task(99, "fullscreen"),
                            new TaskRepository.TaskEntry(5, 3, "fullscreen", true),
                            new TaskRepository.TaskEntry(6, 4, "fullscreen", false)));
                    check(f.captionWindowingTasks().isEmpty(),
                            "an uncontrollable, cross-package or other-display task was windowed");
                    check(f.mHandler.posted.isEmpty(), "an ended entry left its wait");
                    // A captionless window is a window to the chrome, without an entry or its wait.
                    f.observe("multi-window", "freeform");
                    check(f.windowingTasks().equals(Set.of(7)) && f.captionWindowingTasks().isEmpty()
                            && f.mHandler.posted.isEmpty(), "the chrome missed a captionless window");
                    f.observe("freeform", "freeform");
                    f.observe("multi-window", "fullscreen");
                    check(f.windowingTasks().equals(Set.of(7, 8)), "an entry hid a captionless window");
                    f.observe("freeform", "freeform");
                    check(f.windowingTasks().isEmpty(), "a freeform window stayed captionless");
                }
                """ + RuntimeSourceFixture.methods("DesktopWindowTransitionController",
                        "observeCaptionFullscreenEntries", "awaitsCaptionWindowing",
                        "captionWindowingTasks", "windowingTasks", "publishCaptionWindowing",
                        "beginCaptionWindowing", "endCaptionWindowing"));
    }

    @Test
    public void captionEntriesFollowTheSnapshotBeforeTheChrome() throws Exception {
        // The chrome follows the snapshot through the workspace publication owner.
        assertBefore(RuntimeSourceFixture.methods("DesktopTaskController", "applySnapshot"),
                "mWindowTransitions.observeCaptionFullscreenEntries(workspace.tasks)",
                "publishWorkspaceTasks(snapshot, workspace)");
        assertTrue(RuntimeSourceFixture.methods("DesktopTaskController", "publishWorkspaceTasks")
                .contains("DesktopRuntimeBridge.syncTaskbarWithSnapshot(mDisplayId, display, workspace)"));
        final String sync = RuntimeSourceFixture.methods("DesktopTaskSnapshotController", "sync");
        assertTrue(sync.contains("MagicDeskRuntime.windowingTasks("));
        // Every path on which Desktop does not window the entry ends it.
        assertBefore(RuntimeSourceFixture.methods("DesktopWindowTransitionController",
                "observeWindowingModeChange"),
                "maximizeCaptionFullscreen(taskId)", "endCaptionWindowing(taskId)");
        final String load = RuntimeSourceFixture.methods("DesktopWindowTransitionController",
                "maximizeCaptionFullscreen");
        assertEquals(2, load.split("endCaptionWindowing\\(taskId\\)", -1).length - 1);
        assertBefore(RuntimeSourceFixture.methods("DesktopWindowTransitionController",
                "windowCaptionFullscreen"),
                "endCaptionWindowing(task.taskId)", "getTaskbarMaximizedBounds()");
        // A failed restore leaves the window fullscreen.
        final String restore = RuntimeSourceFixture.methods("DesktopWindowTransitionController",
                "finishFullscreenRestore");
        assertBefore(restore, "if (!success)", "endCaptionWindowing(task.taskId)");
        assertBefore(restore, "endCaptionWindowing(task.taskId)", "state.clearFullscreenRestoreBounds()");
        assertTrue(RuntimeSourceFixture.methods("DesktopWindowTransitionController",
                "forgetTaskState").contains("endCaptionWindowing(taskId)"));
        assertTrue(RuntimeSourceFixture.methods("DesktopWindowTransitionController",
                "cancelPendingTransitions").contains("publishCaptionWindowing(Set.of())"));
    }

    private static void assertBefore(final String source, final String first, final String second) {
        final int firstIndex = source.indexOf(first);
        assertTrue("missing " + first, firstIndex >= 0);
        assertTrue(first + " does not precede " + second,
                firstIndex < source.indexOf(second, firstIndex + first.length()));
    }

    @Test
    public void restoreShortcutPreservesThreeDistinctStages() {
        assertEquals(
                DesktopWindowTransitionController.RestoreShortcutAction
                        .RESTORE_FULLSCREEN,
                DesktopWindowTransitionController.classifyRestoreShortcut(
                        true, true));
        assertEquals(
                DesktopWindowTransitionController.RestoreShortcutAction
                        .RESTORE_WINDOW_BOUNDS,
                DesktopWindowTransitionController.classifyRestoreShortcut(
                        false, true));
        assertEquals(
                DesktopWindowTransitionController.RestoreShortcutAction
                        .DEMOTE,
                DesktopWindowTransitionController.classifyRestoreShortcut(
                        false, false));
    }
}
