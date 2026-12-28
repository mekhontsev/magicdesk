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

    @Test public void nativeFullscreenRestoresTheLastRectangleOfThisTaskOnly() {
        var states = new DesktopTaskRuntimeRegistry();
        var controller = controller(states);
        var previous = new Rect();
        previous.left = 76; previous.top = 110; previous.right = 1129; previous.bottom = 890;
        controller.observeWindowingModeChange(42, FREEFORM, FULLSCREEN, previous, false);
        previous.left = 999;
        var saved = states.state(42).fullscreenRestoreBounds();
        assertEquals(76, saved.left);
        assertEquals(110, saved.top);
        assertEquals(1129, saved.right);
        assertEquals(890, saved.bottom);
        controller.observeWindowingModeChange(43, FREEFORM, FULLSCREEN, null, false);
        org.junit.Assert.assertNull(states.state(43).fullscreenRestoreBounds());
        controller.observeWindowingModeChange(42, FULLSCREEN, FREEFORM, null, false);
        org.junit.Assert.assertNull(states.state(42).fullscreenRestoreBounds());
        controller.observeWindowingModeChange(42, FREEFORM, FULLSCREEN, previous, false);
        assertEquals(999, states.state(42).fullscreenRestoreBounds().left);
    }

    @Test public void nativeObservationCannotOverwriteCommandOrResurrectPendingRestore() {
        var states = new DesktopTaskRuntimeRegistry();
        var controller = controller(states);
        var state = states.state(42);
        var requested = new Rect();
        requested.left = 59; requested.right = 550; requested.bottom = 490;
        var observed = new Rect();
        observed.left = 200; observed.right = 700; observed.bottom = 550;
        state.setFullscreenRestoreBounds(requested);
        controller.observeWindowingModeChange(42, FREEFORM, FULLSCREEN, observed, false);
        assertEquals(59, state.fullscreenRestoreBounds().left);
        state.beginFullscreenRestoreTransition();
        state.clearFullscreenRestoreBounds();
        controller.observeWindowingModeChange(42, FREEFORM, FULLSCREEN, observed, false);
        org.junit.Assert.assertNull(state.fullscreenRestoreBounds());
    }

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
