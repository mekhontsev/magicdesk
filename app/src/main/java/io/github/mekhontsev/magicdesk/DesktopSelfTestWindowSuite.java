package io.github.mekhontsev.magicdesk;

import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.check;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.require;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.usefulMessage;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.POLL_MILLIS;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.STEP_TIMEOUT_MILLIS;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.findTaskById;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.waitForFrontTask;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.waitForTask;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.waitForTaskAbsent;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Display;

import java.io.IOException;
import java.util.Collections;

import io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.AbortSelfTest;
import io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.CheckedSupplier;

/** Exercises window lifecycle, placement, and display transfers. */
final class DesktopSelfTestWindowSuite {
    private static final String PACKAGE_NAME =
            DesktopSelfTestComponents.PACKAGE_NAME;
    private static final String FIXTURE_CLASS =
            DesktopSelfTestComponents.FIXTURE_CLASS;
    /** The title strip's restore button, which a maximized window without a title bar has. */
    static final String TITLE_BAND_RESTORE = "title_band.restore";
    private static final String BROWSER_FIXTURE_CLASS =
            DesktopSelfTestComponents.BROWSER_FIXTURE_CLASS;
    private static final int SIMULATED_WIDTH = 1920;
    private static final int SIMULATED_HEIGHT = 1080;
    private static final int SIMULATED_DENSITY = 160;
    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private static final int WINDOWING_MODE_FREEFORM = 5;
    private static final int WINDOWING_MODE_MULTI_WINDOW =
            FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW;

    private DesktopSelfTestWindowSuite() {
    }

    static void run(
            final Context appContext,
            final DesktopSelfTestTarget target,
            final DesktopDisplayTarget displayTarget,
            final DesktopSelfTestResult result,
            final WorkspaceIsolationLease workspaceLease)
            throws AbortSelfTest {
        final int displayId = displayTarget.workspaceDisplayId;
        verifyDisplayGeometry(appContext, displayId, target, result);

        final int targetDisplayId = displayId;
        DesktopSelfTestHostObserver.expectWorkspace(targetDisplayId);
        DesktopSelfTestPhoneUiObserver.begin(targetDisplayId);
        samplePhoneUiBestEffort();
        final TaskStackParser.Entry preparedDesktop = require(
                result, "DESKTOP-001", "Prepare desktop session", () -> {
            if (workspaceLease == null) {
                throw new IOException("workspace isolation lease is unavailable");
            }
            workspaceLease.showReady(displayTarget);
            final DesktopSessionSnapshot session =
                    DesktopRuntimeBridge.getSessionSnapshot(targetDisplayId);
            if (session.activeWorkspaceDisplayId() != targetDisplayId
                    || session.hostTaskId() < 0) {
                throw new IOException(
                        "desktop runtime has no host on display "
                                + targetDisplayId);
            }
            return waitForTask(
                    targetDisplayId, session.hostTaskId(), null);
        });
        final TaskStackParser.Entry desktopTask = require(result,
                "DESKTOP-002", "Configure desktop host", () -> {
                    final TaskStackParser.Entry task = waitForTask(
                            targetDisplayId, preparedDesktop.taskId,
                            entry -> "fullscreen".equals(entry.windowingMode));
                    return task;
                }, "fullscreen host ready");
        if (target != DesktopSelfTestTarget.PHONE) {
            require(result,
                    "PHONEUI-000",
                    "Protect the phone during the self-test",
                    () -> DesktopSelfTestPhoneInputGuard.begin(
                            appContext, result.runId()));
        }
        final DisplayCaptureSource captureSource =
                DesktopCaptureTarget.sourceForWorkspace(
                targetDisplayId);
        DesktopSelfTestPhoneUiObserver.refreshTouchpadExpectation(
                targetDisplayId);
        samplePhoneUiBestEffort();
        final DesktopSelfTestGeometry geometry = verifyDesktopViewport(
                appContext, targetDisplayId, captureSource, result);
        verifyDesktopWallpaper(targetDisplayId, result);
        if (target != DesktopSelfTestTarget.PHONE) {
            check(result, "INPUT-VIRTUAL-001", "Verify phone virtual pointer readiness",
                    () -> DesktopSelfTestInputSuite.awaitVirtualPointer(targetDisplayId));
        }
        DesktopSelfTestHostObserver.markReady();
        DesktopSelfTestTaskStackGuard.begin(
                targetDisplayId, desktopTask.taskId, "WINDOW-000");
        require(result, "WINDOW-000", "Clear stale self-test windows", () -> {
            DesktopSelfTestCleanup.removeFixtureTasks();
            return "ready";
        });
        final SurfaceReferenceResult surfaceReference =
                captureSurfaceReference(captureSource, geometry);
        final DesktopTransitionSurfaceProbe.Observation
                initialSurfaceObservation = beginSurfaceObservation(
                        surfaceReference);
        DesktopSelfTestFixtureState.clearLaunchMarkers(appContext);
        final String token = Long.toHexString(System.nanoTime());
        final Rect requestedWindowBounds = geometry.primaryWindow();
        final DesktopSelfTestInputSuite.CaptionReference
                requestedCaptionReference =
                DesktopSelfTestInputSuite.captureCaptionReference(
                        targetDisplayId,
                        captureSource,
                        requestedWindowBounds,
                        geometry);
        final DesktopTaskLaunchProbe.Observation initialLaunch = require(
                result,
                "WINDOW-001", "Launch test window directly as freeform",
                () -> preservePhoneTouchpad(() -> launchFixtureAndObserve(
                        targetDisplayId,
                        token,
                        requestedWindowBounds,
                        DesktopSelfTestFixtureAppearance.PRIMARY)));
        sampleDesktopSurface(
                initialSurfaceObservation, surfaceReference, "front");
        final int targetFixtureTaskId = initialLaunch.taskId;
        check(result,
                "WINDOW-007",
                "Initial rendered task window state",
                () -> {
                    final String expected = token + "|"
                            + targetDisplayId + "|freeform";
                    DesktopSelfTestFixtureState.awaitFirstFrame(
                            appContext, token, targetDisplayId);
                    sampleDesktopSurface(
                            initialSurfaceObservation,
                            surfaceReference,
                            "first-frame");
                    return "first-frame=" + expected
                            + ", first-callback=" + initialLaunch
                            + ", requested="
                            + DesktopSelfTestGeometry.format(
                                    requestedWindowBounds);
                });
        final TaskStackParser.Entry settledWindow = require(result,
                "WINDOW-010",
                "Verify direct launch settles as a floating window",
                () -> {
                    final DesktopSelfTestTasks.WindowPresentation presentation =
                            presentation(targetDisplayId);
                    final TaskStackParser.Entry task = waitForTask(
                            targetDisplayId,
                            FIXTURE_CLASS,
                            entry -> entry.taskId == targetFixtureTaskId
                                    && presentation.floating(entry)
                                    && geometry.containsWindow(
                                            DesktopSelfTestGeometry.toRect(
                                                    entry.bounds)));
                    sampleDesktopSurface(
                            initialSurfaceObservation,
                            surfaceReference,
                            "settled");
                    return task;
                });
        recordDesktopSurfaceObservation(
                result,
                "WINDOW-SURFACE-001",
                "Keep desktop background during initial window launch",
                surfaceReference,
                initialSurfaceObservation);
        final Rect windowBounds = DesktopSelfTestGeometry.toRect(
                settledWindow.bounds);
        final DesktopSelfTestGeometry settledGeometry =
                geometry.withObservedWindow(windowBounds);
        runNativeFullscreenPeerPreflight(appContext, result, targetDisplayId,
                desktopTask.taskId, targetFixtureTaskId, windowBounds,
                settledGeometry);
        runFullscreenPlaneExitPreflight(
                result,
                targetDisplayId,
                targetFixtureTaskId,
                windowBounds,
                surfaceReference);
        final DesktopSelfTestInputSuite.CaptionReference captionReference =
                DesktopSelfTestInputSuite.alignCaptionReference(
                        targetDisplayId,
                        requestedCaptionReference,
                        windowBounds,
                        settledGeometry);
        if (target == DesktopSelfTestTarget.PHONE) {
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    "WINDOW-009",
                    "Move existing task to phone fullscreen",
                    "the selected desktop already uses display 0");
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    "WINDOW-008",
                    "Move phone task directly to external freeform",
                    "an external display was not selected");
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    "WINDOW-014",
                    "Preserve desktop surface during task transfer",
                    "an external display was not selected");
        } else {
            DesktopSelfTestPhoneUiObserver.expectPhoneFixture(targetFixtureTaskId);
            require(result,
                    "WINDOW-009",
                    "Move existing task to phone fullscreen",
                    () -> withPhoneGuardDisplacement(
                            appContext,
                            result.runId(),
                            "WINDOW-009",
                            () -> preservePhoneTouchpad(() -> reopenTask(
                                    Display.DEFAULT_DISPLAY,
                                    targetFixtureTaskId,
                                    null))));
            samplePhoneUiBestEffort();
            require(result,
                    "WINDOW-OWNERSHIP-001",
                    "Keep the transferred phone task independent",
                    () -> verifyFixtureOwnership(
                            Display.DEFAULT_DISPLAY, targetFixtureTaskId, false));
            final TaskTransferObservation taskTransfer = require(result,
                    "WINDOW-008",
                    "Move phone task directly to external freeform",
                    () -> preservePhoneTouchpad(() -> observeTaskTransfer(
                            targetDisplayId,
                            targetFixtureTaskId,
                            desktopTask.taskId,
                            windowBounds,
                            captureSource,
                            settledGeometry)));
            DesktopSelfTestPhoneUiObserver.expectPhoneFixture(-1);
            samplePhoneUiBestEffort();
            if (!taskTransfer.probeError.isEmpty()) {
                result.add(DesktopSelfTestResult.State.NOT_TESTED,
                        "WINDOW-014",
                        "Preserve desktop surface during task transfer",
                        taskTransfer.probeError);
            } else {
                check(result,
                        "WINDOW-014",
                        "Preserve desktop surface during task transfer",
                        () -> {
                    // The transferred window's first front state is already its final
                    // presentation: freeform at its bounds, or its application inside the frame
                    // that Desktop gives it.
                    final DesktopSelfTestTasks.WindowPresentation transferred =
                            presentation(targetDisplayId);
                    final boolean directWindowFront =
                            taskTransfer.firstFront.windowingMode
                                    == transferredWindowingMode(transferred)
                                    && taskTransfer.firstFront.displayId
                                            == targetDisplayId
                                    && equalsObservationBounds(
                                            taskTransfer.firstFront,
                                            transferred.applicationBounds(windowBounds));
                    final String observed = "first-front=" + taskTransfer.firstFront
                            + ", pixels=" + taskTransfer.pixelSamples
                            + ", requested="
                            + DesktopSelfTestGeometry.format(windowBounds);
                    if (taskTransfer.surfaceChanged || !directWindowFront) {
                        throw new IOException(observed);
                    }
                    return observed;
                });
            }
            require(result,
                    "WINDOW-OWNERSHIP-002",
                    "Automatically adopt a direct freeform transfer",
                    () -> awaitFixtureOwnership(
                            targetDisplayId, targetFixtureTaskId));
            require(result,
                    "WINDOW-OWNERSHIP-003",
                    "Activate the automatically adopted window",
                    () -> activateTransferredFixture(
                            targetDisplayId, targetFixtureTaskId));
        }
        check(result,
                "WINDOW-013",
                "Keep desktop background rendered after task move",
                () -> {
                    if (!DesktopRuntimeBridge.isDesktopWallpaperRendered(
                            targetDisplayId)) {
                        throw new IOException(
                                "desktop wallpaper is not rendered");
                    }
                    return "rendered";
                });
        require(result, "WINDOW-002", "Apply window bounds", () -> {
            final DesktopSelfTestTasks.WindowPresentation presentation =
                    presentation(targetDisplayId);
            if (presentation.framesWindows()) {
                // Android's mode change would leave the application inside its frame,
                // under Android's caption; Desktop's window commands move the frame with it.
                DesktopSelfTestInputSuite.setWindowedBounds(
                        targetDisplayId, targetFixtureTaskId, windowBounds);
                DesktopSelfTestInputSuite.focusTaskThroughDesktop(
                        targetDisplayId, targetFixtureTaskId);
            } else {
                ShellAccess.run(TaskRepository.createFreeformTransitionCommand(
                        targetDisplayId, targetFixtureTaskId, windowBounds));
                ShellAccess.run(TaskFocusCommands.createShellCommand(
                        targetDisplayId,
                        Collections.singletonList(
                                Integer.valueOf(targetFixtureTaskId))));
            }
            final TaskStackParser.Entry task = waitForTask(
                    targetDisplayId, targetFixtureTaskId,
                    entry -> presentation.floating(entry)
                            && entry.visible
                            && DesktopSelfTestGeometry.matches(
                                    entry.bounds, windowBounds));
            waitForFrontTask(
                    targetDisplayId, targetFixtureTaskId);
            return DesktopSelfTestGeometry.format(task.bounds);
        });
        DesktopSelfTestInputSuite.runInitialWindowChecks(
                result,
                appContext,
                targetDisplayId,
                captureSource,
                targetFixtureTaskId,
                token,
                windowBounds,
                settledGeometry,
                captionReference);
        require(result, "WINDOW-003", "Enter true fullscreen", () -> {
            final int initialArea = DesktopSelfTestTaskHierarchy.inspect(
                    targetDisplayId, targetFixtureTaskId).featureId;
            if (DesktopWindowTransitionController.captionMaximizesToFullscreen()) {
                // Desktop windows a system entry under a legacy caption (NATIVE-FULLSCREEN);
                // true fullscreen is its own command there.
                final DesktopSelfTestTaskHierarchy.Snapshot owned = arrangeTaskAndWaitForHierarchy(
                        targetDisplayId, targetFixtureTaskId, DesktopWindowAction.FULLSCREEN,
                        WINDOWING_MODE_FULLSCREEN, null, null);
                if (owned.featureId == initialArea) {
                    throw new IOException("fullscreen stayed in the ordinary parent: " + owned);
                }
                return "task=" + targetFixtureTaskId + ", feature=" + owned.featureId;
            }
            ShellAccess.run(TaskRepository.createFullscreenTransitionCommand(
                    targetDisplayId, targetFixtureTaskId));
            final TaskStackParser.Entry task = waitForTask(
                    targetDisplayId, targetFixtureTaskId,
                    entry -> "fullscreen".equals(entry.windowingMode));
            // The command bypasses the plane owner, as a native caption does.
            // Its fullscreen hierarchy exists only after the observer adopts it.
            final DesktopSelfTestTaskHierarchy.Snapshot adopted =
                    awaitNativeFullscreenAdoption(
                            targetDisplayId, task.taskId, initialArea);
            return "task=" + task.taskId + ", feature=" + adopted.featureId;
        });
        require(result,
                "TASKBAR-003",
                "Keep concealed desktop chrome out of fullscreen",
                () -> DesktopSelfTestInputSuite
                        .verifyConcealedTaskbarSurface(
                                targetDisplayId,
                                captureSource,
                                DesktopSelfTestFixtureAppearance.PRIMARY));
        require(result, "WINDOW-004", "Restore a floating window outside Desktop", () -> {
            // Android's own mode change; a Desktop that frames windows adopts the
            // restored window into a frame at the same window bounds.
            final DesktopSelfTestTasks.WindowPresentation presentation =
                    presentation(targetDisplayId);
            ShellAccess.run(TaskRepository.createFreeformTransitionCommand(
                    targetDisplayId, targetFixtureTaskId, windowBounds));
            final TaskStackParser.Entry task = waitForTask(
                    targetDisplayId, targetFixtureTaskId,
                    entry -> presentation.floating(entry)
                            && DesktopSelfTestGeometry.matches(
                                    entry.bounds, windowBounds));
            return DesktopSelfTestGeometry.format(task.bounds);
        });
        DesktopSelfTestInputSuite.verifyCaptionStructure(
                result,
                "CAPTION-002",
                "Verify restored caption structure",
                targetDisplayId,
                targetFixtureTaskId,
                windowBounds);
        DesktopSelfTestInputSuite.verifyCaptionSurface(
                result,
                "CAPTION-SURFACE-002",
                "Verify restored caption surface",
                targetDisplayId,
                targetFixtureTaskId,
                windowBounds);
        DesktopSelfTestInputSuite.verifyCaptionRendering(
                result,
                "CAPTION-004",
                "Verify restored caption rendering",
                targetDisplayId,
                captureSource,
                targetFixtureTaskId,
                windowBounds,
                captionReference);
        final Rect browserBounds = settledGeometry.browserWindow();
        final SurfaceReferenceResult browserSurfaceReference =
                target == DesktopSelfTestTarget.PHONE
                        ? SurfaceReferenceResult.unavailable(
                                "the selected desktop uses display 0")
                        : captureSurfaceReferenceOutsideWindow(
                                captureSource,
                                settledGeometry,
                                browserBounds);
        final DesktopSelfTestInputSuite.CaptionReference
                browserCaptionReference =
                DesktopSelfTestInputSuite.alignCaptionReference(
                        targetDisplayId,
                        captionReference,
                        browserBounds,
                        settledGeometry);
        DesktopSelfTestSteps.scenario(
                result, "WINDOW-APP", "Application fullscreen",
                () -> verifyAppRequestedFullscreenRestore(
                        appContext,
                        result,
                        targetDisplayId,
                        targetFixtureTaskId,
                        windowBounds,
                        browserBounds,
                        captureSource,
                        browserSurfaceReference,
                        browserCaptionReference,
                        settledGeometry),
                () -> restorePrimaryFixture(
                        targetDisplayId, targetFixtureTaskId, windowBounds));
        require(result, "WINDOW-005", "Minimize window behind desktop", () -> {
            ShellAccess.run(AppProcessCommand.run(
                    "io.github.mekhontsev.magicdesk.TaskWindowingCommand",
                    "minimize " + targetDisplayId + " "
                            + targetFixtureTaskId + " " + desktopTask.taskId));
            waitForWindowFocus(targetDisplayId, true);
            return "task=" + targetFixtureTaskId;
        });
        require(result, "WINDOW-006", "Restore minimized window", () -> {
            return DesktopSelfTestInputSuite.restoreTaskFocus(
                    targetDisplayId, targetFixtureTaskId);
        });
        runTwoWindowFocusTests(
                appContext,
                result,
                targetDisplayId,
                captureSource,
                targetFixtureTaskId,
                token,
                settledGeometry);
        DesktopSelfTestTaskStackGuard.finish(result);
    }

    private static void verifyAppRequestedFullscreenRestore(
            final Context appContext,
            final DesktopSelfTestResult result,
            final int displayId,
            final int peerTaskId,
            final Rect peerRestoreBounds,
            final Rect expectedBounds,
            final DisplayCaptureSource captureSource,
            final SurfaceReferenceResult surfaceReference,
            final DesktopSelfTestInputSuite.CaptionReference captionReference,
            final DesktopSelfTestGeometry geometry)
            throws AbortSelfTest {
        final String token = Long.toHexString(System.nanoTime());
        final SettledWindowLaunch launch = require(
                result,
                "WINDOW-017",
                "Launch application fullscreen test window",
                () -> {
                    final DesktopTaskLaunchProbe.Observation observation =
                            preservePhoneTouchpad(() ->
                                    launchBrowserFixtureAndObserve(
                                            displayId,
                                            token,
                                            expectedBounds));
                    if (observation.taskId == peerTaskId) {
                        throw new IOException(
                                "Android reused the primary test task");
                    }
                    final DesktopSelfTestTasks.WindowPresentation presentation =
                            presentation(displayId);
                    final TaskStackParser.Entry settled = waitForTask(
                            displayId,
                            BROWSER_FIXTURE_CLASS,
                            entry -> entry.taskId == observation.taskId
                                    && presentation.floating(entry)
                                    && DesktopSelfTestGeometry.matches(
                                            entry.bounds, expectedBounds));
                    return new SettledWindowLaunch(observation, settled);
                });
        final int immersiveTaskId = launch.settled.taskId;
        final String additionalPeerToken =
                Long.toHexString(System.nanoTime());
        final SettledWindowLaunch additionalPeerLaunch = require(
                result,
                "WINDOW-020-PEER",
                "Launch another fullscreen switching peer",
                () -> {
                    final DesktopTaskLaunchProbe.Observation observation =
                            preservePhoneTouchpad(() ->
                                    launchFixtureAndObserve(
                                            displayId,
                                            additionalPeerToken,
                                            expectedBounds,
                                            DesktopSelfTestFixtureAppearance
                                                    .SECONDARY));
                    if (observation.taskId == peerTaskId
                            || observation.taskId == immersiveTaskId) {
                        throw new IOException(
                                "Android reused an existing test task");
                    }
                    final DesktopSelfTestTasks.WindowPresentation presentation =
                            presentation(displayId);
                    final TaskStackParser.Entry settled = waitForTask(
                            displayId,
                            FIXTURE_CLASS,
                            entry -> entry.taskId == observation.taskId
                                    && presentation.floating(entry)
                                    && DesktopSelfTestGeometry.matches(
                                            entry.bounds,
                                            expectedBounds));
                    return new SettledWindowLaunch(observation, settled);
                });
        final int secondPeerTaskId = additionalPeerLaunch.settled.taskId;
        require(result,
                "WINDOW-020-PREPARE",
                "Prepare two fullscreen peers around app fullscreen",
                () -> prepareAppFullscreenPeers(
                        displayId,
                        new int[]{peerTaskId, secondPeerTaskId}));
        require(result,
                "WINDOW-015",
                "Enter application-requested fullscreen",
                () -> {
                    final Rect expectedDisplayBounds = new Rect(
                            geometry.displayBounds);
                    final int expectedRotation = displayRotation(
                            appContext, displayId);
                    final DesktopSelfTestTasks.WindowPresentation presentation =
                            presentation(displayId);
                    DesktopSelfTestInputSuite.focusTaskThroughDesktop(
                            displayId, immersiveTaskId);
                    waitForTask(
                            displayId,
                            BROWSER_FIXTURE_CLASS,
                            entry -> entry.taskId == immersiveTaskId
                                    && entry.visible
                                    && presentation.floating(entry));
                    waitForFrontTask(displayId, immersiveTaskId);
                    DesktopSelfTestFixtureState.clearImmersive(appContext);
                    DesktopSelfTestActivity.requestImmersive(appContext, token, true);
                    DesktopSelfTestFixtureState.awaitImmersive(
                            appContext, token, displayId, true);
                    final Rect immersiveSurfaceBounds =
                            DesktopSelfTestFixtureState
                                    .awaitImmersiveSurface(
                                            appContext,
                                            token,
                                            displayId);
                    final TaskStackParser.Entry task = waitForTask(
                            displayId,
                            BROWSER_FIXTURE_CLASS,
                            entry -> entry.taskId == immersiveTaskId
                                    && "fullscreen".equals(
                                            entry.windowingMode)
                                    && DesktopSelfTestGeometry.matches(
                                            entry.bounds,
                                            expectedDisplayBounds));
                    final Rect actualDisplayBounds =
                            currentDesktopBounds(displayId);
                    final int actualRotation = displayRotation(
                            appContext, displayId);
                    if (!expectedDisplayBounds.equals(actualDisplayBounds)
                            || actualRotation != expectedRotation) {
                        throw new IOException(
                                "application orientation request changed"
                                        + " desktop viewport: expected="
                                        + DesktopSelfTestGeometry.format(
                                                expectedDisplayBounds)
                                        + "/rotation=" + expectedRotation
                                        + ", actual="
                                        + DesktopSelfTestGeometry.format(
                                                actualDisplayBounds)
                                        + "/rotation=" + actualRotation);
                    }
                    final String surface = verifyFullscreenFixtureSurface(
                            captureSource,
                            new Rect(
                                    task.bounds.left,
                                    task.bounds.top,
                                    task.bounds.right,
                                    task.bounds.bottom),
                            immersiveSurfaceBounds);
                    // The application request and MagicDesk's task
                    // transition are asynchronous. Exiting before both
                    // settle creates an artificial transition race that a
                    // real browser video does not exercise.
                    return "task=" + task.taskId
                            + ", mode=" + task.windowingMode
                            + ", bounds="
                            + DesktopSelfTestGeometry.format(task.bounds)
                            + ", rotation=" + actualRotation
                            + ", " + surface;
                });
        DesktopSelfTestFixtureState.clearWindowModeTransitions(
                appContext);
        require(result,
                "WINDOW-020",
                "Preserve application fullscreen across three tasks",
                () -> verifyAppFullscreenTaskSwitch(
                        appContext,
                        token,
                        displayId,
                        immersiveTaskId,
                        new int[]{peerTaskId, secondPeerTaskId},
                        captureSource));
        require(result,
                "WINDOW-022",
                "Preserve application fullscreen after Activity recreation",
                () -> {
                    // Clear the old instance's acknowledgement: success must
                    // come from the recreated client and its rendered surface.
                    DesktopSelfTestFixtureState.clearImmersive(appContext);
                    DesktopSelfTestActivity.requestRecreation(appContext, token);
                    DesktopSelfTestFixtureState.awaitImmersive(
                            appContext, token, displayId, true);
                    final Rect surfaceBounds = DesktopSelfTestFixtureState
                            .awaitImmersiveSurface(appContext, token, displayId);
                    final TaskStackParser.Entry task = waitForTask(
                            displayId, BROWSER_FIXTURE_CLASS,
                            entry -> entry.taskId == immersiveTaskId
                                    && entry.visible
                                    && "fullscreen".equals(entry.windowingMode)
                                    && DesktopSelfTestGeometry.matches(
                                            entry.bounds, geometry.displayBounds));
                    waitForFrontTask(displayId, immersiveTaskId);
                    DesktopSelfTestInputSuite.waitForTaskInputFocus(
                            displayId, immersiveTaskId);
                    return "task=" + task.taskId + ", "
                            + verifyFullscreenFixtureSurface(captureSource,
                                    geometry.displayBounds, surfaceBounds);
                });
        require(result,
                "WINDOW-016",
                "Restore application-requested window bounds",
                () -> {
                    DesktopSelfTestFixtureState.clearImmersive(appContext);
                    DesktopSelfTestActivity.requestImmersive(appContext, token, false);
                    DesktopSelfTestFixtureState.awaitImmersive(
                            appContext, token, displayId, false);
                    final DesktopSelfTestTasks.WindowPresentation presentation =
                            presentation(displayId);
                    final TaskStackParser.Entry task = waitForTask(
                            displayId,
                            BROWSER_FIXTURE_CLASS,
                            entry -> entry.taskId == immersiveTaskId
                                    && presentation.floating(entry)
                                    && DesktopSelfTestGeometry.matches(
                                            entry.bounds,
                                            expectedBounds));
                    final String caption = DesktopSelfTestInputSuite
                            .awaitCaptionStructure(
                                    displayId, immersiveTaskId, expectedBounds);
                    return DesktopSelfTestGeometry.format(task.bounds)
                            + ", " + caption;
                });
        require(result,
                "WINDOW-019",
                "Repeat application fullscreen restoration",
                () -> repeatAppRequestedFullscreenRestore(
                        appContext,
                        token,
                        displayId,
                        immersiveTaskId,
                        expectedBounds,
                        surfaceReference,
                        DesktopSelfTestFixtureAppearance.SECONDARY,
                        2));
        require(result,
                "WINDOW-020-CLEANUP",
                "Restore fullscreen peers after app fullscreen",
                () -> restoreAppFullscreenPeers(
                        displayId,
                        immersiveTaskId,
                        expectedBounds,
                        new int[]{peerTaskId, secondPeerTaskId},
                        new Rect[]{peerRestoreBounds, expectedBounds}));
        verifyDesktopSurfaceMatches(
                result,
                "WINDOW-018",
                "Restore desktop surface after application fullscreen",
                surfaceReference);
        DesktopSelfTestInputSuite.verifyCaptionStructure(
                result,
                "CAPTION-005",
                "Verify application fullscreen restored caption",
                displayId,
                immersiveTaskId,
                expectedBounds);
        DesktopSelfTestInputSuite.verifyCaptionSurface(
                result,
                "CAPTION-SURFACE-003",
                "Verify application fullscreen restored caption surface",
                displayId,
                immersiveTaskId,
                expectedBounds);
        DesktopSelfTestInputSuite.verifyCaptionRendering(
                result,
                "CAPTION-006",
                "Verify application fullscreen restored caption rendering",
                displayId,
                captureSource,
                immersiveTaskId,
                expectedBounds,
                captionReference);
    }

    private static String prepareAppFullscreenPeers(
            final int displayId,
            final int[] peerTaskIds) throws IOException {
        for (final int peerTaskId : peerTaskIds) {
            DesktopSelfTestInputSuite.enterFullscreenThroughShortcut(
                    displayId, peerTaskId);
            waitForTask(
                    displayId,
                    FIXTURE_CLASS,
                    entry -> entry.taskId == peerTaskId
                            && entry.visible
                            && "fullscreen".equals(
                                    entry.windowingMode));
            waitForFrontTask(displayId, peerTaskId);
        }
        return "tasks=" + formatTaskIds(peerTaskIds)
                + "/fullscreen";
    }

    private static String verifyAppFullscreenTaskSwitch(
            final Context appContext,
            final String token,
            final int displayId,
            final int immersiveTaskId,
            final int[] peerTaskIds,
            final DisplayCaptureSource captureSource) throws IOException {
        for (int index = 0; index < peerTaskIds.length; index++) {
            final int peerTaskId = peerTaskIds[index];
            DesktopSelfTestHostObserver.stage(
                    "WINDOW-020-PEER-" + (index + 1));
            DesktopSelfTestInputSuite.focusTaskThroughDesktop(
                    displayId, peerTaskId);
            waitForFrontTask(displayId, peerTaskId);
            waitForTask(
                    displayId,
                    FIXTURE_CLASS,
                    entry -> entry.taskId == peerTaskId
                            && entry.visible
                            && "fullscreen".equals(entry.windowingMode));
            DesktopSelfTestInputSuite.waitForTaskInputFocus(
                    displayId, peerTaskId);
            requireFullscreenTasks(
                    displayId, immersiveTaskId, peerTaskIds);
        }

        DesktopSelfTestHostObserver.stage("WINDOW-020-RETURN");
        DesktopSelfTestInputSuite.focusTaskThroughDesktop(
                displayId, immersiveTaskId);
        final TaskStackParser.Entry restored = waitForTask(
                displayId,
                BROWSER_FIXTURE_CLASS,
                entry -> entry.taskId == immersiveTaskId
                        && entry.visible
                        && "fullscreen".equals(entry.windowingMode));
        waitForFrontTask(displayId, immersiveTaskId);
        DesktopSelfTestInputSuite.waitForTaskInputFocus(
                displayId, immersiveTaskId);
        requireFullscreenTasks(displayId, immersiveTaskId, peerTaskIds);
        DesktopSelfTestFixtureState.awaitImmersive(
                appContext, token, displayId, true);
        final Rect immersiveSurfaceBounds = DesktopSelfTestFixtureState
                .awaitImmersiveSurface(appContext, token, displayId);
        DesktopSelfTestFixtureState.assertNoWindowModeTransition(
                appContext, token, displayId);
        final String surface = verifyFullscreenFixtureSurface(
                captureSource,
                new Rect(
                        restored.bounds.left,
                        restored.bounds.top,
                        restored.bounds.right,
                        restored.bounds.bottom),
                immersiveSurfaceBounds);
        return "task=" + restored.taskId + "/fullscreen/visible"
                + ", peers=" + formatTaskIds(peerTaskIds)
                + "/fullscreen, " + surface;
    }

    private static void requireFullscreenTasks(
            final int displayId,
            final int immersiveTaskId,
            final int[] peerTaskIds) throws IOException {
        waitForTask(
                displayId,
                BROWSER_FIXTURE_CLASS,
                entry -> entry.taskId == immersiveTaskId
                        && "fullscreen".equals(entry.windowingMode));
        for (final int peerTaskId : peerTaskIds) {
            waitForTask(
                    displayId,
                    FIXTURE_CLASS,
                    entry -> entry.taskId == peerTaskId
                            && "fullscreen".equals(entry.windowingMode));
        }
    }

    private static String restoreAppFullscreenPeers(
            final int displayId,
            final int immersiveTaskId,
            final Rect immersiveBounds,
            final int[] peerTaskIds,
            final Rect[] peerRestoreBounds) throws IOException {
        DesktopSelfTestHostObserver.stage("WINDOW-020-CLEANUP");
        final DesktopSelfTestTasks.WindowPresentation presentation = presentation(displayId);
        for (int index = peerTaskIds.length - 1; index >= 0; index--) {
            final int peerTaskId = peerTaskIds[index];
            final Rect restoreBounds = peerRestoreBounds[index];
            DesktopSelfTestInputSuite.restoreFullscreenTaskThroughDesktop(
                    displayId, peerTaskId);
            waitForTask(
                    displayId,
                    FIXTURE_CLASS,
                    entry -> entry.taskId == peerTaskId
                            && presentation.floating(entry)
                            && DesktopSelfTestGeometry.matches(
                                    entry.bounds, restoreBounds));
        }
        // Restoring a peer correctly brings that peer forward, which may
        // detach the hidden target's caption surface. Reactivate the target
        // through the same focus route a user action takes before inspecting
        // its visible native decoration.
        DesktopSelfTestInputSuite.focusTaskThroughDesktop(
                displayId, immersiveTaskId);
        waitForTask(
                displayId,
                BROWSER_FIXTURE_CLASS,
                entry -> entry.taskId == immersiveTaskId
                        && entry.visible
                        && presentation.floating(entry)
                        && DesktopSelfTestGeometry.matches(
                                entry.bounds, immersiveBounds));
        waitForFrontTask(displayId, immersiveTaskId);
        DesktopSelfTestInputSuite.waitForTaskInputFocus(
                displayId, immersiveTaskId);
        return "peers=" + formatTaskIds(peerTaskIds)
                + "/floating, task=" + immersiveTaskId
                + "/floating/visible";
    }

    private static String restorePrimaryFixture(
            final int displayId,
            final int taskId,
            final Rect bounds) throws IOException {
        DesktopSelfTestCleanup.removeFixtureTasksExcept(
                Collections.singleton(Integer.valueOf(taskId)));
        DesktopSelfTestInputSuite.restoreFullscreenTaskThroughDesktop(
                displayId, taskId);
        final DesktopSelfTestTasks.WindowPresentation presentation = presentation(displayId);
        final TaskStackParser.Entry task = waitForTask(
                displayId, taskId,
                entry -> DesktopSelfTestComponents.isFixtureTask(entry)
                        && presentation.floating(entry)
                        && DesktopSelfTestGeometry.matches(entry.bounds, bounds));
        DesktopSelfTestInputSuite.focusTaskThroughDesktop(displayId, taskId);
        waitForFrontTask(displayId, taskId);
        DesktopSelfTestInputSuite.waitForTaskInputFocus(displayId, taskId);
        return "task=" + taskId + "/floating, bounds="
                + DesktopSelfTestGeometry.format(task.bounds)
                + "; temporary fixtures closed";
    }

    private static String formatTaskIds(final int[] taskIds) {
        final StringBuilder result = new StringBuilder();
        for (final int taskId : taskIds) {
            if (result.length() > 0) {
                result.append(',');
            }
            result.append(taskId);
        }
        return result.toString();
    }

    private static String repeatAppRequestedFullscreenRestore(
            final Context appContext,
            final String token,
            final int displayId,
            final int taskId,
            final Rect expectedBounds,
            final SurfaceReferenceResult surfaceReference,
            final DesktopSelfTestFixtureAppearance underlyingFixture,
            final int repetitions) throws IOException {
        final StringBuilder surfaceSamples = new StringBuilder();
        final DesktopSelfTestTasks.WindowPresentation presentation = presentation(displayId);
        for (int index = 0; index < repetitions; index++) {
            DesktopSelfTestHostObserver.stage(
                    "WINDOW-019-ENTER-" + (index + 1));
            DesktopSelfTestInputSuite.focusTaskThroughDesktop(
                    displayId, taskId);
            waitForFrontTask(displayId, taskId);
            DesktopSelfTestInputSuite.waitForTaskInputFocus(
                    displayId, taskId);
            DesktopSelfTestFixtureState.clearImmersive(appContext);
            DesktopSelfTestActivity.requestImmersive(appContext, token, true);
            DesktopSelfTestFixtureState.awaitImmersive(
                    appContext, token, displayId, true);
            waitForTask(
                    displayId,
                    BROWSER_FIXTURE_CLASS,
                    entry -> entry.taskId == taskId
                            && "fullscreen".equals(entry.windowingMode));

            DesktopSelfTestHostObserver.stage(
                    "WINDOW-019-RESTORE-" + (index + 1));
            DesktopSelfTestFixtureState.clearImmersive(appContext);
            DesktopSelfTestActivity.requestImmersive(appContext, token, false);
            DesktopSelfTestFixtureState.awaitImmersive(
                    appContext, token, displayId, false);
            waitForTask(
                    displayId,
                    BROWSER_FIXTURE_CLASS,
                    entry -> entry.taskId == taskId
                            && entry.visible
                            && presentation.floating(entry)
                            && DesktopSelfTestGeometry.matches(
                                    entry.bounds, expectedBounds));
            waitForFrontTask(displayId, taskId);
            DesktopSelfTestInputSuite.waitForTaskInputFocus(
                    displayId, taskId);
            appendStableUnderlyingSurfaceSample(
                    surfaceSamples,
                    surfaceReference,
                    underlyingFixture,
                    "restore-" + (index + 1));
        }
        return "task=" + taskId + ", cycles=" + repetitions
                + ", bounds="
                + DesktopSelfTestGeometry.format(expectedBounds)
                + (surfaceSamples.length() == 0
                        ? ", surface=" + surfaceReference.error
                        : ", surface=" + surfaceSamples);
    }

    private static void appendStableUnderlyingSurfaceSample(
            final StringBuilder samples,
            final SurfaceReferenceResult surfaceReference,
            final DesktopSelfTestFixtureAppearance fixture,
            final String stage) throws IOException {
        if (surfaceReference.reference == null) {
            return;
        }
        final DesktopTransitionSurfaceProbe.Reference expected =
                surfaceReference.reference;
        final int actual = ShellAccess.captureDisplayPixel(expected.captureSource, expected.x, expected.y);
        if (!fixture.matchesRenderedColor(actual)) {
            throw new IOException("underlying fullscreen surface changed after "
                    + stage
                    + ": expected="
                    + DesktopTransitionSurfaceProbe.formatColor(fixture.color())
                    + ", actual="
                    + DesktopTransitionSurfaceProbe.formatColor(actual));
        }
        if (samples.length() > 0) {
            samples.append(',');
        }
        samples.append(stage).append(':').append(
                DesktopTransitionSurfaceProbe.formatColor(actual));
    }

    private static String verifyFullscreenFixtureSurface(
            final DisplayCaptureSource captureSource,
            final Rect fullscreenBounds,
            final Rect contentBounds) throws IOException {
        if (fullscreenBounds == null || fullscreenBounds.isEmpty()
                || contentBounds == null || contentBounds.isEmpty()) {
            throw new IOException(
                    "fullscreen fixture or content has no bounds");
        }
        final int edgeTolerance = 2;
        if (Math.abs((long) contentBounds.left - fullscreenBounds.left) > edgeTolerance
                || Math.abs((long) contentBounds.right - fullscreenBounds.right) > edgeTolerance
                || contentBounds.top < fullscreenBounds.top - edgeTolerance
                || contentBounds.bottom > fullscreenBounds.bottom + edgeTolerance) {
            throw new IOException("fullscreen fixture content is outside its"
                    + " task: task="
                    + DesktopSelfTestGeometry.format(fullscreenBounds)
                    + ", content="
                    + DesktopSelfTestGeometry.format(contentBounds));
        }
        final int contentX = contentBounds.left
                + Math.max(1, contentBounds.width() / 4);
        final int markerX = contentBounds.left
                + Math.max(1, contentBounds.width() * 7 / 8);
        final int contentCenterY = contentBounds.centerY();
        final int contentTopY = contentBounds.top
                + Math.min(20, Math.max(1, contentBounds.height() / 8));
        final int topGap = Math.max(
                0, contentBounds.top - fullscreenBounds.top);
        final int bottomGap = Math.max(
                0, fullscreenBounds.bottom - contentBounds.bottom);
        final int unoccupiedHeight = topGap + bottomGap;
        final int letterboxThreshold = Math.max(
                edgeTolerance, fullscreenBounds.height() / 8);
        final boolean letterboxed = unoccupiedHeight > letterboxThreshold;
        if (letterboxed && fullscreenBounds.width()
                >= fullscreenBounds.height()) {
            throw new IOException("landscape desktop unexpectedly letterboxed"
                    + " landscape fixture: task="
                    + DesktopSelfTestGeometry.format(fullscreenBounds)
                    + ", content="
                    + DesktopSelfTestGeometry.format(contentBounds));
        }
        // A verdict describes one composed frame, including any letterbox.
        final int[] x, y;
        if (letterboxed) {
            final int gapStart = topGap >= bottomGap ? fullscreenBounds.top : contentBounds.bottom;
            final int gapLength = Math.max(topGap, bottomGap);
            x = new int[]{contentX, contentX, markerX, fullscreenBounds.centerX(), fullscreenBounds.centerX()};
            y = new int[]{contentTopY, contentCenterY, contentCenterY,
                    gapStart + Math.max(1, gapLength / 3), gapStart + Math.max(1, gapLength * 2 / 3)};
        } else {
            x = new int[]{contentX, contentX, markerX, contentX};
            y = new int[]{contentTopY, contentCenterY, contentCenterY,
                    fullscreenBounds.top + Math.min(20, Math.max(1, fullscreenBounds.height() / 8))};
        }
        int contentTopColor = 0;
        int contentCenterColor = 0;
        int markerColor = 0;
        int frameTopColor = 0;
        int gapFirstColor = 0;
        int gapSecondColor = 0;
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        do {
            DesktopSelfTestRunState.checkpoint();
            final int[] frame = ShellAccess.captureDisplayPixels(captureSource, x, y);
            contentTopColor = frame[0];
            contentCenterColor = frame[1];
            markerColor = frame[2];
            boolean settled = isTransitionFixtureColor(contentCenterColor)
                    && DesktopTransitionSurfaceProbe.sameColor(
                            contentTopColor, contentCenterColor)
                    && isSurfaceMarkerColor(markerColor);
            if (!letterboxed) {
                frameTopColor = frame[3];
                settled &= isTransitionFixtureColor(frameTopColor);
            } else {
                gapFirstColor = frame[3];
                gapSecondColor = frame[4];
                settled &= !DesktopTransitionSurfaceProbe.sameColor(
                                contentCenterColor, gapFirstColor)
                        && DesktopTransitionSurfaceProbe.sameColor(
                                gapFirstColor, gapSecondColor);
            }
            if (settled) {
                return "surface=content:"
                        + DesktopTransitionSurfaceProbe.formatColor(
                                contentCenterColor)
                        + ",marker:"
                        + DesktopTransitionSurfaceProbe.formatColor(
                                markerColor)
                        + (letterboxed
                                ? ",letterbox:"
                                        + DesktopTransitionSurfaceProbe
                                                .formatColor(gapFirstColor)
                                        + ",contentBounds="
                                        + DesktopSelfTestGeometry.format(
                                                contentBounds)
                                : ",full,frameTop:"
                                        + DesktopTransitionSurfaceProbe
                                                .formatColor(frameTopColor));
            }
            BoundedStateAwaiter.pause(
                    BoundedStateAwaiter.Reason.TASK_VISIBILITY,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        if (!isTransitionFixtureColor(contentCenterColor)) {
            throw new IOException("fullscreen fixture content is not rendered: "
                    + DesktopTransitionSurfaceProbe.formatColor(
                            contentCenterColor)
                    + " at " + DesktopSelfTestGeometry.format(contentBounds));
        }
        if (!DesktopTransitionSurfaceProbe.sameColor(
                contentCenterColor, contentTopColor)) {
            throw new IOException("fullscreen fixture leaves a top gap: top="
                    + DesktopTransitionSurfaceProbe.formatColor(
                            contentTopColor)
                    + ", center="
                    + DesktopTransitionSurfaceProbe.formatColor(
                            contentCenterColor));
        }
        if (!isSurfaceMarkerColor(markerColor)) {
            throw new IOException("fullscreen fixture surface marker is not"
                    + " rendered: "
                    + DesktopTransitionSurfaceProbe.formatColor(markerColor));
        }
        if (!letterboxed && !isTransitionFixtureColor(frameTopColor)) {
            throw new IOException("fullscreen fixture leaves a visible top"
                    + " gap: top="
                    + DesktopTransitionSurfaceProbe.formatColor(frameTopColor)
                    + ", content="
                    + DesktopTransitionSurfaceProbe.formatColor(
                            contentCenterColor));
        }
        if (letterboxed) {
            throw new IOException("fixed-orientation letterbox is not uniform: "
                    + DesktopTransitionSurfaceProbe.formatColor(gapFirstColor)
                    + " vs "
                    + DesktopTransitionSurfaceProbe.formatColor(
                            gapSecondColor));
        }
        throw new IOException("fullscreen fixture surface did not settle");
    }

    private static boolean isTransitionFixtureColor(final int color) {
        final int red = (color >>> 16) & 0xFF;
        final int green = (color >>> 8) & 0xFF;
        final int blue = color & 0xFF;
        return blue >= green + 24 && green >= red + 16;
    }

    private static boolean isSurfaceMarkerColor(final int color) {
        return ((color >>> 16) & 0xFF) >= 200
                && ((color >>> 8) & 0xFF) >= 200
                && (color & 0xFF) >= 200;
    }

    private static void verifyDesktopSurfaceMatches(
            final DesktopSelfTestResult result,
            final String code,
            final String label,
            final SurfaceReferenceResult surfaceReference) {
        DesktopSelfTestHostObserver.stage(code);
        if (surfaceReference.reference == null) {
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    code, label, surfaceReference.error);
            return;
        }
        check(result, code, label, () -> {
            final DesktopTransitionSurfaceProbe.Reference expected = surfaceReference.reference;
            final int actual = ShellAccess.captureDisplayPixel(expected.captureSource, expected.x, expected.y);
            final String detail = "expected=" + DesktopTransitionSurfaceProbe.formatColor(expected.color)
                    + ", actual=" + DesktopTransitionSurfaceProbe.formatColor(actual);
            if (!isStableDesktopPixel(expected.color, actual)) throw new IOException(detail);
            return detail;
        });
    }

    private static DesktopTransitionSurfaceProbe.Observation
            beginSurfaceObservation(
                    final SurfaceReferenceResult surfaceReference) {
        return surfaceReference.reference == null
                ? null : DesktopTransitionSurfaceProbe.begin(
                        surfaceReference.reference);
    }

    private static void sampleDesktopSurface(
            final DesktopTransitionSurfaceProbe.Observation observation,
            final SurfaceReferenceResult surfaceReference,
            final String stage) {
        if (observation == null || surfaceReference.reference == null) {
            return;
        }
        final DesktopTransitionSurfaceProbe.Reference expected =
                surfaceReference.reference;
        try {
            observation.sample(stage,
                    ShellAccess.captureDisplayPixel(expected.captureSource, expected.x, expected.y));
        } catch (IOException | IllegalArgumentException error) {
            observation.recordError(usefulMessage(error));
        }
    }

    private static void recordDesktopSurfaceObservation(
            final DesktopSelfTestResult result,
            final String code,
            final String label,
            final SurfaceReferenceResult surfaceReference,
            final DesktopTransitionSurfaceProbe.Observation observation) {
        DesktopSelfTestHostObserver.stage(code);
        if (observation == null || surfaceReference.reference == null) {
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    code, label, surfaceReference.error);
            return;
        }
        final DesktopTransitionSurfaceProbe.Result captured =
                observation.finish();
        final String details = String.join(",", captured.samples);
        if (!captured.error.isEmpty()) {
            result.add(DesktopSelfTestResult.State.FAIL,
                    code, label, captured.error + "; " + details);
            return;
        }
        result.add(captured.surfaceChanged
                        ? DesktopSelfTestResult.State.FAIL
                        : DesktopSelfTestResult.State.PASS,
                code,
                label,
                details);
    }

    private static boolean isStableDesktopPixel(
            final int expected,
            final int actual) {
        // A recomposed wallpaper can move a few RGB levels through color
        // conversion. A broken task transition replaces it with a different
        // solid surface, which is far outside this tolerance.
        final int tolerance = 12;
        return Math.abs(((expected >>> 16) & 0xFF)
                        - ((actual >>> 16) & 0xFF)) <= tolerance
                && Math.abs(((expected >>> 8) & 0xFF)
                        - ((actual >>> 8) & 0xFF)) <= tolerance
                && Math.abs((expected & 0xFF) - (actual & 0xFF))
                        <= tolerance;
    }

    private static void verifyDisplayGeometry(
            final Context context,
            final int displayId,
            final DesktopSelfTestTarget target,
            final DesktopSelfTestResult result) throws AbortSelfTest {
        require(result, "DISPLAY-003", "Verify selected display geometry", () -> {
            final DisplayManager manager = context.getSystemService(DisplayManager.class);
            if (manager == null) {
                throw new IOException("DisplayManager unavailable");
            }
            final int expectedDensityDpi = expectedDisplayDensity(
                    context, displayId, target);
            final long deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MILLIS;
            do {
                final Display display = manager.getDisplay(displayId);
                if (display != null) {
                    final DisplayMetrics metrics = new DisplayMetrics();
                    display.getRealMetrics(metrics);
                    final boolean expected =
                            target != DesktopSelfTestTarget.SIMULATED
                            || (metrics.widthPixels == SIMULATED_WIDTH
                                    && metrics.heightPixels
                                            == SIMULATED_HEIGHT);
                    if (metrics.widthPixels > 0
                            && metrics.heightPixels > 0
                            && metrics.densityDpi > 0
                            && (expectedDensityDpi <= 0
                                    || metrics.densityDpi
                                            == expectedDensityDpi)
                            && expected) {
                        return metrics.widthPixels + "x" + metrics.heightPixels
                                + "/" + metrics.densityDpi
                                + " name=" + display.getName();
                    }
                }
                BoundedStateAwaiter.pause(
                        BoundedStateAwaiter.Reason.DISPLAY_STATE,
                        POLL_MILLIS);
            } while (SystemClock.uptimeMillis() < deadline);
            throw new IOException(target == DesktopSelfTestTarget.SIMULATED
                    ? "expected " + SimulatedDisplayLease.SPEC
                    : "selected display geometry or density is unavailable"
                            + (expectedDensityDpi > 0
                                    ? "; expected density="
                                            + expectedDensityDpi
                                    : ""));
        });
    }

    private static int expectedDisplayDensity(
            final Context context,
            final int displayId,
            final DesktopSelfTestTarget target) {
        if (target == DesktopSelfTestTarget.SIMULATED) {
            return SIMULATED_DENSITY;
        }
        if (target != DesktopSelfTestTarget.EXTERNAL) {
            return 0;
        }
        final DisplayProfileStore.Profile profile =
                DisplayProfileController.loadPreparedProfile(
                        context,
                        DesktopRuntimeBridge.getDesktopTarget(displayId));
        return profile == null ? 0 : profile.dpi;
    }

    private static void samplePhoneUiBestEffort() {
        try {
            DesktopSelfTestPhoneUiObserver.sampleCurrentTasks();
        } catch (IOException ignored) {
            // Runtime task callbacks continue observing phone visibility.
        }
    }

    private static <T> T preservePhoneTouchpad(
            final CheckedSupplier<T> operation) throws Exception {
        try (var scope = WindowedTaskLaunchLease.acquire(MagicDeskRuntime.inputDisplayId())) {
            return operation.run();
        }
    }

    private static <T> T withPhoneGuardDisplacement(
            final Context context,
            final long runId,
            final String reason,
            final CheckedSupplier<T> operation) throws Exception {
        DesktopSelfTestPhoneInputGuard.expectWindowDisplacement(reason);
        T value = null;
        Exception operationError = null;
        try {
            value = operation.run();
        } catch (Exception error) {
            operationError = error;
        }
        try {
            DesktopSelfTestPhoneInputGuard.restoreAfterExpectedDisplacement(
                    context, runId);
        } catch (IOException restoreError) {
            if (operationError == null) {
                throw restoreError;
            }
            operationError.addSuppressed(restoreError);
        }
        if (operationError != null) {
            throw operationError;
        }
        return value;
    }

    private static DesktopSelfTestGeometry verifyDesktopViewport(
            final Context context,
            final int displayId,
            final DisplayCaptureSource captureSource,
            final DesktopSelfTestResult result)
            throws AbortSelfTest {
        return require(result,
                "DESKTOP-003",
                "Verify desktop viewport and shell panels",
                () -> {
            final long deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MILLIS;
            String lastDetail = "desktop runtime state unavailable";
            do {
                final DesktopViewport viewport =
                        DesktopRuntimeBridge.getDesktopViewport(displayId);
                final Rect workArea =
                        DesktopRuntimeBridge.getDesktopWorkAreaBounds(displayId);
                final DesktopUiSnapshot ui =
                        DesktopRuntimeBridge.getAutomationUiSnapshot(displayId);
                if (viewport != null && workArea != null && ui != null) {
                    final Rect display = viewport.displayBounds();
                    final String mismatch = DesktopSelfTestShellProbe.mismatch(viewport, workArea, ui);
                    final int densityDpi = displayDensity(context, displayId);
                    final int rotation = displayRotation(context, displayId);
                    lastDetail = "display="
                            + DesktopSelfTestGeometry.format(display)
                            + ", content="
                            + DesktopSelfTestGeometry.format(
                                    viewport.contentBounds())
                            + ", insets=" + viewport.insetLeft()
                            + "," + viewport.insetTop()
                            + "," + viewport.insetRight()
                            + "," + viewport.insetBottom()
                            + ", work="
                            + DesktopSelfTestGeometry.format(workArea)
                            + ", panels=" + ui.panels
                            + ", layout=" + (mismatch == null ? "matched" : mismatch)
                            + ", uiAvailable=" + ui.available
                            + ", uiVisible=" + ui.taskbarVisible
                            + ", density=" + densityDpi
                            + ", rotation=" + rotation;
                    if (display.width() > 0
                            && display.height() > 0
                            && ui.available
                            && ui.displayId == displayId
                            && ui.taskbarVisible
                            && mismatch == null
                            && densityDpi > 0
                            && rotation >= 0) {
                        return DesktopSelfTestViewportProbe.withCaptureOutput(
                                context,
                                displayId,
                                captureSource,
                                new DesktopSelfTestGeometry(
                                        display,
                                        workArea,
                                        densityDpi,
                                        rotation));
                    }
                }
                BoundedStateAwaiter.pause(
                        BoundedStateAwaiter.Reason.DISPLAY_STATE,
                        POLL_MILLIS);
            } while (SystemClock.uptimeMillis() < deadline);
            throw new IOException("desktop viewport did not settle: "
                    + lastDetail);
        }, null);
    }

    private static int displayDensity(
            final Context context, final int displayId) {
        final DisplayManager manager = context.getSystemService(
                DisplayManager.class);
        final Display display = manager == null
                ? null : manager.getDisplay(displayId);
        if (display == null) {
            return 0;
        }
        return context.createDisplayContext(display)
                .getResources().getDisplayMetrics().densityDpi;
    }

    private static Rect currentDesktopBounds(final int displayId) {
        final DesktopViewport viewport =
                DesktopRuntimeBridge.getDesktopViewport(displayId);
        return viewport == null ? new Rect() : viewport.displayBounds();
    }

    private static int displayRotation(
            final Context context, final int displayId) {
        final DisplayManager manager = context.getSystemService(
                DisplayManager.class);
        final Display display = manager == null
                ? null : manager.getDisplay(displayId);
        return display == null ? -1 : display.getRotation();
    }

    private static void verifyDesktopWallpaper(
            final int displayId,
            final DesktopSelfTestResult result) throws AbortSelfTest {
        require(result,
                "DESKTOP-004",
                "Render desktop background",
                () -> {
                    final long deadline = SystemClock.uptimeMillis()
                            + STEP_TIMEOUT_MILLIS;
                    do {
                        if (DesktopRuntimeBridge.isDesktopWallpaperRendered(
                                displayId)) {
                            if (DesktopRuntimeBridge
                                    .isUsingFallbackDesktopWallpaper(
                                            displayId)) {
                                throw new IOException(
                                        "emergency solid-color fallback rendered"
                                                + " instead of wallpaper");
                            }
                            return "wallpaper rendered";
                        }
                        BoundedStateAwaiter.pause(
                                BoundedStateAwaiter.Reason.DISPLAY_STATE,
                                POLL_MILLIS);
                    } while (SystemClock.uptimeMillis() < deadline);
                    throw new IOException(
                            "desktop wallpaper did not finish rendering");
                });
    }

    private static DesktopTaskLaunchProbe.Observation launchFixtureAndObserve(
            final int displayId,
            final String token,
            final Rect bounds,
            final DesktopSelfTestFixtureAppearance appearance)
            throws IOException {
        return launchFixtureAndObserve(
                displayId,
                bounds,
                FIXTURE_CLASS,
                TaskDisplayAreaLaunchCommand.createSelfTestIntent(
                        displayId, token, false, appearance));
    }

    private static DesktopTaskLaunchProbe.Observation
            launchBrowserFixtureAndObserve(
                    final int displayId,
                    final String token,
                    final Rect bounds) throws IOException {
        return launchFixtureAndObserve(
                displayId,
                bounds,
                BROWSER_FIXTURE_CLASS,
                TaskDisplayAreaLaunchCommand.createSelfTestIntent(
                        displayId,
                        token,
                        true,
                        DesktopSelfTestFixtureAppearance.TRANSITION));
    }

    private static DesktopTaskLaunchProbe.Observation launchFixtureAndObserve(
            final int displayId,
            final Rect bounds,
            final String fixtureClass,
            final Intent launchIntent) throws IOException {
        return DesktopSelfTestTasks.launchWindowedAndObserve(
                displayId, bounds, fixtureClass, launchIntent);
    }

    private static TaskTransferObservation observeTaskTransfer(
            final int displayId,
            final int taskId,
            final int desktopTaskId,
            final Rect bounds,
            final DisplayCaptureSource captureSource,
            final DesktopSelfTestGeometry geometry) throws IOException {
        DesktopSelfTestInputSuite.showDesktopThroughRuntime(
                displayId, desktopTaskId);
        waitForWindowFocus(displayId, true);
        // Measure the settled destination immediately before the transfer,
        // not the earlier desktop with the source window and its shadow.
        final SurfaceReferenceResult surfaceReference =
                captureSurfaceReferenceOutsideWindow(captureSource, geometry, bounds);
        return reopenTask(displayId, taskId, bounds, surfaceReference);
    }

    private static String verifyFixtureOwnership(
            final int displayId, final int taskId, final boolean managed)
            throws IOException {
        final TaskRepository.Snapshot snapshot = TaskRepository.loadNow(displayId);
        if (!snapshot.available) {
            throw new IOException(snapshot.error);
        }
        for (final TaskRepository.TaskEntry task : snapshot.tasks) {
            if (task.taskId == taskId && task.displayId == displayId
                    && DesktopSelfTestTasks.hasClass(task.componentName, FIXTURE_CLASS)) {
                final boolean actual = ApplicationTaskPlacement.isManaged(task);
                if (actual != managed) {
                    throw new IOException("fixture ownership mismatch: task=" + taskId
                            + ", expected=" + (managed ? "desktop" : "independent")
                            + ", actual=" + (actual ? "desktop" : "independent"));
                }
                return "task=" + taskId + "/display=" + displayId
                        + "/" + (managed ? "desktop" : "independent");
            }
        }
        throw new IOException("fixture " + taskId + " is unavailable on display " + displayId);
    }

    private static String awaitFixtureOwnership(
            final int displayId, final int taskId) throws IOException {
        // Ownership reaches the application through the existing observer callback.
        // This bounded test read must not explicitly attach the task it is verifying.
        final String result = BoundedStateAwaiter.awaitIo(
                BoundedStateAwaiter.Reason.TASK_HIERARCHY,
                DesktopSelfTestTasks.STEP_TIMEOUT_MILLIS, DesktopSelfTestTasks.POLL_MILLIS,
                () -> {
                    try { return verifyFixtureOwnership(displayId, taskId, true); }
                    catch (IOException pending) { return null; }
                }, value -> value != null);
        return result != null ? result : verifyFixtureOwnership(displayId, taskId, true);
    }

    private static String activateTransferredFixture(
            final int displayId, final int taskId) throws IOException {
        verifyFixtureOwnership(displayId, taskId, true);
        DesktopSelfTestInputSuite.focusTaskThroughDesktop(displayId, taskId);
        return verifyFixtureOwnership(displayId, taskId, true);
    }

    private static DesktopTaskLaunchProbe.Observation reopenTask(
            final int displayId,
            final int taskId,
            final Rect bounds) throws IOException {
        return reopenTask(
                displayId,
                taskId,
                bounds,
                SurfaceReferenceResult.unavailable(
                        "surface observation was not requested")).firstFront;
    }

    private static TaskTransferObservation reopenTask(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final SurfaceReferenceResult surfaceReference) throws IOException {
        final ComponentName component =
                new ComponentName(PACKAGE_NAME, FIXTURE_CLASS);
        final boolean freeform = bounds != null;
        final TaskStackParser.Entry currentTask = findTaskById(DesktopSelfTestTasks.readStack(), taskId);
        if (currentTask == null || !(DesktopSelfTestTasks.hasClass(currentTask.componentName, FIXTURE_CLASS)
                || DesktopSelfTestTasks.hasClass(currentTask.topActivityName, FIXTURE_CLASS))) {
            throw new IOException("task " + taskId + " is unavailable");
        }
        if (!freeform) {
            if (currentTask.displayId != displayId) {
                DesktopTaskTransfer.moveFullscreen(
                        taskId,
                        currentTask.displayId,
                        displayId,
                        DesktopTaskDensity.UNCHANGED);
            } else {
                ShellAccess.run(
                        TaskRepository.createFullscreenTransitionCommand(
                                displayId, taskId));
            }
            final TaskStackParser.Entry fullscreenTask = waitForTask(
                    displayId,
                    FIXTURE_CLASS,
                    entry -> entry.taskId == taskId
                            && "fullscreen".equals(entry.windowingMode));
            return new TaskTransferObservation(
                    new DesktopTaskLaunchProbe.Observation(
                            taskId,
                            displayId,
                            WINDOWING_MODE_FULLSCREEN,
                            fullscreenTask.bounds.left,
                            fullscreenTask.bounds.top,
                            fullscreenTask.bounds.right,
                            fullscreenTask.bounds.bottom),
                    false,
                    "",
                    "");
        }
        try (DesktopTaskLaunchProbe probe =
                     DesktopTaskLaunchProbe.open(
                             taskId, component, displayId)) {
            final String output = DesktopTaskTransfer.moveFreeform(
                    taskId,
                    currentTask.displayId,
                    displayId,
                    bounds,
                    surfaceReference.reference,
                    DesktopTaskDensity.UNCHANGED);
            final DesktopTaskLaunchProbe.Observation observation =
                    probe.awaitObservation();
            // A Desktop that frames its windows shows the application inside its frame.
            final DesktopSelfTestTasks.WindowPresentation presentation =
                    presentation(displayId);
            if (observation.taskId != taskId
                    || observation.displayId != displayId
                    || observation.windowingMode != transferredWindowingMode(presentation)
                    || !equalsObservationBounds(
                            observation, presentation.applicationBounds(bounds))) {
                throw new IOException(
                        "unexpected task front-state: " + observation);
            }
            return buildTaskTransferObservation(
                    observation, surfaceReference, output);
        }
    }

    private static TaskTransferObservation buildTaskTransferObservation(
            final DesktopTaskLaunchProbe.Observation firstFront,
            final SurfaceReferenceResult surfaceReference,
            final String output) throws IOException {
        if (surfaceReference.reference == null) {
            return new TaskTransferObservation(
                    firstFront, false, "", surfaceReference.error);
        }
        final DesktopTransitionSurfaceProbe.Reference reference =
                surfaceReference.reference;
        boolean changed = DesktopTransitionSurfaceProbe
                .parseReportedSurfaceChange(output);
        String samples = DesktopTransitionSurfaceProbe
                .parseReportedSamples(output);
        String error = DesktopTransitionSurfaceProbe
                .parseReportedError(output);
        if (error.isEmpty()) {
            try {
                final int visible = ShellAccess.captureDisplayPixel(reference.captureSource, reference.x, reference.y);
                samples += ",visible:" + DesktopTransitionSurfaceProbe.formatColor(visible);
                changed |= !DesktopTransitionSurfaceProbe.sameColor(reference.color, visible);
            } catch (IOException captureError) {
                error = "visible desktop pixel unavailable: "
                        + usefulMessage(captureError);
            }
        }
        return new TaskTransferObservation(
                firstFront, changed, samples, error);
    }

    private static final class TaskTransferObservation {
        final DesktopTaskLaunchProbe.Observation firstFront;
        final boolean surfaceChanged;
        final String pixelSamples;
        final String probeError;

        TaskTransferObservation(
                final DesktopTaskLaunchProbe.Observation firstFront,
                final boolean surfaceChanged,
                final String pixelSamples,
                final String probeError) {
            this.firstFront = firstFront;
            this.surfaceChanged = surfaceChanged;
            this.pixelSamples = pixelSamples == null ? "" : pixelSamples;
            this.probeError = probeError == null ? "" : probeError;
        }

        @Override
        public String toString() {
            return firstFront + ", pixels=" + pixelSamples
                    + (probeError.isEmpty()
                            ? "" : ", probe-error=" + probeError);
        }
    }

    private static final class SettledWindowLaunch {
        final DesktopTaskLaunchProbe.Observation firstFront;
        final TaskStackParser.Entry settled;

        SettledWindowLaunch(
                final DesktopTaskLaunchProbe.Observation observedFirstFront,
                final TaskStackParser.Entry observedSettled) {
            firstFront = observedFirstFront;
            settled = observedSettled;
        }

        @Override
        public String toString() {
            return "first-front=" + firstFront
                    + ", settled=task=" + settled.taskId
                    + "/display=" + settled.displayId
                    + "/mode=" + settled.windowingMode
                    + "/bounds="
                    + DesktopSelfTestGeometry.format(settled.bounds);
        }
    }

    private static SurfaceReferenceResult captureSurfaceReference(
            final DisplayCaptureSource captureSource,
            final DesktopSelfTestGeometry geometry) {
        return captureSurfaceReference(
                captureSource,
                geometry.workArea.centerX(),
                geometry.workArea.top
                        + geometry.workArea.height() * 90 / 100);
    }

    private static SurfaceReferenceResult captureSurfaceReferenceOutsideWindow(
            final DisplayCaptureSource captureSource,
            final DesktopSelfTestGeometry geometry,
            final Rect windowBounds) {
        if (windowBounds == null
                || windowBounds.right >= geometry.workArea.right) {
            return SurfaceReferenceResult.unavailable(
                    "no desktop sample area remains outside the test window");
        }
        return captureSurfaceReference(
                captureSource,
                windowBounds.right
                        + (geometry.workArea.right - windowBounds.right) / 2,
                windowBounds.centerY());
    }

    private static SurfaceReferenceResult captureSurfaceReference(
            final DisplayCaptureSource captureSource,
            final int x,
            final int y) {
        try {
            return SurfaceReferenceResult.available(new DesktopTransitionSurfaceProbe.Reference(
                    captureSource, x, y, ShellAccess.captureDisplayPixel(captureSource, x, y)));
        } catch (IOException | IllegalArgumentException
                | IllegalStateException error) {
            return SurfaceReferenceResult.unavailable(
                    "desktop pixel observation unavailable: "
                            + usefulMessage(error));
        }
    }

    private static final class SurfaceReferenceResult {
        final DesktopTransitionSurfaceProbe.Reference reference;
        final String error;

        private SurfaceReferenceResult(
                final DesktopTransitionSurfaceProbe.Reference reference,
                final String error) {
            this.reference = reference;
            this.error = error == null ? "" : error;
        }

        static SurfaceReferenceResult available(
                final DesktopTransitionSurfaceProbe.Reference reference) {
            return new SurfaceReferenceResult(reference, "");
        }

        static SurfaceReferenceResult unavailable(final String error) {
            return new SurfaceReferenceResult(null, error);
        }
    }

    private static void runNativeFullscreenPeerPreflight(
            final Context context,
            final DesktopSelfTestResult result,
            final int displayId,
            final int hostTaskId,
            final int peerTaskId,
            final Rect peerBounds,
            final DesktopSelfTestGeometry geometry) throws AbortSelfTest {
        final int[] temporaryTask = {-1};
        final Rect[] windowedBounds = {null};
        DesktopSelfTestSteps.scenario(result, "NATIVE-FULLSCREEN",
                "Native fullscreen peer order", () -> {
            final String token = "native-fullscreen-" + Long.toHexString(System.nanoTime());
            final int taskId = require(result, "NATIVE-FULLSCREEN-001",
                    "Prepare native fullscreen beside another window", () -> {
                final DesktopTaskLaunchProbe.Observation launch =
                        preservePhoneTouchpad(() -> launchFixtureAndObserve(
                                displayId, token, geometry.rightWindow(),
                                DesktopSelfTestFixtureAppearance.SECONDARY));
                temporaryTask[0] = launch.taskId;
                if (launch.taskId == peerTaskId) {
                    throw new IOException("Android reused the peer task");
                }
                DesktopSelfTestFixtureState.awaitFirstFrame(context, token, displayId);
                waitForFrontTask(displayId, launch.taskId);
                awaitFreeformPeerOrder(displayId, hostTaskId, peerTaskId,
                        launch.taskId, peerBounds);
                windowedBounds[0] = taskBounds(displayId, launch.taskId);
                return launch.taskId;
            });
            final int initialArea = require(result, "NATIVE-FULLSCREEN-AREA",
                    "Capture native task's original parent", () ->
                    DesktopSelfTestTaskHierarchy.inspect(displayId, taskId).featureId);
            // Legacy captions have only a fullscreen maximize; Desktop keeps it windowed.
            final boolean captionMaximize = DesktopWindowTransitionController.captionMaximizesToFullscreen();
            boolean framedWithoutCaptionMaximize;
            try {
                framedWithoutCaptionMaximize =
                        !captionMaximize && presentation(displayId).framesWindows();
            } catch (IOException undecided) {
                // The steps below report an undecided framing themselves.
                framedWithoutCaptionMaximize = false;
            }
            if (framedWithoutCaptionMaximize) {
                // WMShell enters its native fullscreen from its own caption, which a framed
                // window does not have; the frame's maximize is the caption-maximize branch.
                for (final String prefix : new String[] {
                        "NATIVE-FULLSCREEN-FRESH", "NATIVE-FULLSCREEN-REUSED"}) {
                    final String reason = "Desktop frames its windows, which have no"
                            + " native caption to enter native fullscreen";
                    result.add(DesktopSelfTestResult.State.NOT_TESTED, prefix + "-ENTER",
                            "Adopt a system fullscreen task", reason);
                    result.add(DesktopSelfTestResult.State.NOT_TESTED, prefix + "-RESTORE",
                            "Restore native fullscreen through Win+Down", reason);
                    result.add(DesktopSelfTestResult.State.NOT_TESTED, prefix + "-PEER",
                            "Keep the neighboring window above HOME after restore", reason);
                }
                return;
            }
            for (int attempt = 1; attempt <= 2; attempt++) {
                final String prefix = "NATIVE-FULLSCREEN-" + (attempt == 1 ? "FRESH" : "REUSED");
                if (captionMaximize) {
                    final boolean throughCaption = attempt == 1;
                    // While the title strip hosts its controls, a maximized window drops
                    // Android's caption and the strip restores it.
                    final boolean[] captionless = {false};
                    require(result, prefix + "-CAPTION-MAXIMIZE",
                            "Maximize a window through its title bar into the work area", () -> {
                        final Rect workArea = DesktopRuntimeBridge.getDesktopWorkAreaBounds(displayId);
                        if (workArea == null || workArea.isEmpty()) {
                            throw new IOException("desktop work area is unavailable");
                        }
                        captionless[0] = captionlessWindows(displayId);
                        final int taskbarHidden = DesktopSelfTestHostObserver.taskbarHiddenGeneration();
                        runCaptionMaximize(displayId, taskId, hostTaskId, false);
                        final DesktopSelfTestTaskHierarchy.Snapshot maximized = awaitTaskHierarchy(
                                displayId, taskId,
                                captionless[0] ? WINDOWING_MODE_MULTI_WINDOW : WINDOWING_MODE_FREEFORM,
                                workArea, initialArea);
                        if (captionless[0]) {
                            awaitWindowControl(displayId, taskId, TITLE_BAND_RESTORE);
                        }
                        requireTaskbarStayedVisible(taskbarHidden, "caption maximize");
                        return maximized;
                    });
                    final boolean stripRestore = throughCaption && captionless[0];
                    require(result, prefix + (stripRestore ? "-STRIP-RESTORE"
                                    : throughCaption ? "-CAPTION-RESTORE" : "-RESTORE"),
                            stripRestore
                            ? "Restore the maximized window through the title strip"
                            : throughCaption
                            ? "Restore the maximized window through its title bar"
                            : "Restore the maximized window through Win+Down", () -> {
                        if (!throughCaption) {
                            return arrangeTaskAndWaitForHierarchy(displayId, taskId,
                                    DesktopWindowAction.RESTORE, WINDOWING_MODE_FREEFORM,
                                    windowedBounds[0], initialArea);
                        }
                        final int taskbarHidden = DesktopSelfTestHostObserver.taskbarHiddenGeneration();
                        if (stripRestore) {
                            pressWindowControl(displayId, taskId, TITLE_BAND_RESTORE);
                        } else {
                            runCaptionMaximize(displayId, taskId, hostTaskId, true);
                        }
                        final DesktopSelfTestTaskHierarchy.Snapshot restored = awaitTaskHierarchy(
                                displayId, taskId, WINDOWING_MODE_FREEFORM, windowedBounds[0],
                                initialArea);
                        requireTaskbarStayedVisible(taskbarHidden,
                                stripRestore ? "strip restore" : "caption restore");
                        return restored;
                    });
                    require(result, prefix + "-PEER",
                            "Keep the neighboring window above HOME after restore", () ->
                            awaitFreeformPeerOrder(displayId, hostTaskId, peerTaskId,
                                    taskId, peerBounds));
                    continue;
                }
                require(result, prefix + "-ENTER",
                        "Adopt a system fullscreen task", () -> {
                    // Enter outside MagicDesk's semantic gateway, as native
                    // captions do. Only the production observer may adopt it.
                    ShellAccess.run(AppProcessCommand.run(
                            DesktopSelfTestNativeFullscreenCommand.class.getName(),
                            displayId + " " + taskId + " " + hostTaskId));
                    final DesktopSelfTestTaskHierarchy.Snapshot observed =
                            awaitNativeFullscreenAdoption(displayId, taskId, initialArea);
                    DesktopSelfTestInputSuite.waitForTaskInputFocus(displayId, taskId);
                    return observed;
                });
                require(result, prefix + "-RESTORE",
                        "Restore native fullscreen through Win+Down", () ->
                        arrangeTaskAndWaitForHierarchy(displayId, taskId,
                                DesktopWindowAction.RESTORE,
                                WINDOWING_MODE_FREEFORM, null, initialArea));
                require(result, prefix + "-PEER",
                        "Keep the neighboring window above HOME after restore", () ->
                        awaitFreeformPeerOrder(displayId, hostTaskId, peerTaskId,
                                taskId, peerBounds));
            }
        }, () -> {
            if (temporaryTask[0] >= 0 && temporaryTask[0] != peerTaskId) {
                closeTaskThroughDesktop(displayId, temporaryTask[0]);
            }
            DesktopSelfTestInputSuite.focusTaskThroughDesktop(displayId, peerTaskId);
            waitForFrontTask(displayId, peerTaskId);
            return "temporary window closed; original window retained";
        });
    }

    /** A caption's maximize passes through fullscreen only until Desktop windows it. */
    private static void requireTaskbarStayedVisible(final int initialGeneration,
            final String operation) throws IOException {
        final int hidden = DesktopSelfTestHostObserver.taskbarHiddenGeneration() - initialGeneration;
        if (hidden != 0) {
            throw new IOException("taskbar became hidden " + hidden + " time(s) during " + operation);
        }
    }

    /**
     * Whether a maximized window drops Android's caption on this display. The title strip
     * reports whether it hosts window controls once Desktop is prepared; unknown fails the stage.
     */
    static boolean captionlessWindows(final int displayId) throws IOException {
        final Boolean captionless = DesktopWindowTransitionController.captionlessWindows(
                DesktopRuntimeBridge.hostsWindowControls(displayId));
        if (captionless == null) {
            throw new IOException("the title strip did not report whether it hosts window controls");
        }
        return captionless.booleanValue();
    }

    /**
     * Presses a window control that Desktop publishes, the title strip's or a frame's, with
     * the production pointer route, as a user would.
     */
    static void pressWindowControl(final int displayId, final int taskId,
            final String elementId) throws IOException {
        final Rect control = awaitWindowControl(displayId, taskId, elementId);
        DesktopSelfTestInputSuite.requireProductionPointerClick(
                displayId, control.centerX(), control.centerY());
    }

    /** Waits until Desktop shows {@code elementId} for the task and returns its bounds. */
    static Rect awaitWindowControl(final int displayId, final int taskId,
            final String elementId) throws IOException {
        final Rect control = BoundedStateAwaiter.awaitIo(
                BoundedStateAwaiter.Reason.DISPLAY_STATE,
                STEP_TIMEOUT_MILLIS, POLL_MILLIS,
                () -> windowControl(displayId, taskId, elementId),
                bounds -> bounds != null);
        if (control == null) {
            throw new IOException("Desktop did not show " + elementId
                    + " for task " + taskId);
        }
        return control;
    }

    /** Where Desktop shows {@code elementId} for the task, or null while it does not. */
    static Rect windowControl(final int displayId, final int taskId,
            final String elementId) throws IOException {
        final DesktopAutomationUiRegistry.Snapshot snapshot =
                DesktopRuntimeBridge.getAutomationUiElements(displayId, elementId, false);
        if (!snapshot.available) {
            return null;
        }
        try {
            for (int index = 0; index < snapshot.elements.length(); index++) {
                final org.json.JSONObject element = snapshot.elements.getJSONObject(index);
                if (!elementId.equals(element.optString("id"))
                        || element.optInt("taskId", -1) != taskId
                        || !element.optBoolean("visible")
                        || !element.optBoolean("enabled")) {
                    continue;
                }
                final org.json.JSONObject bounds = element.getJSONObject("bounds");
                final Rect control = new Rect(bounds.getInt("left"), bounds.getInt("top"),
                        bounds.getInt("right"), bounds.getInt("bottom"));
                return control.isEmpty() ? null : control;
            }
        } catch (org.json.JSONException error) {
            throw new IOException("unreadable Desktop UI elements", error);
        }
        return null;
    }

    /**
     * Presses the maximize button of a window's title bar, or its restore button while the
     * window is maximized, as a user would: MagicDesk's frame through the production pointer,
     * or a legacy caption outside MagicDesk.
     */
    private static void runCaptionMaximize(final int displayId, final int taskId,
            final int hostTaskId, final boolean maximized) throws IOException {
        if (presentation(displayId).framesWindows()) {
            pressWindowControl(displayId, taskId, frameControl(taskId,
                    maximized ? "restore" : "maximize"));
            return;
        }
        ShellAccess.run(AppProcessCommand.run(
                DesktopSelfTestNativeFullscreenCommand.class.getName(),
                displayId + " " + taskId + " " + hostTaskId + " caption"));
    }

    /** The automation id of a framed window's title bar control; see WindowFrameActivity. */
    static String frameControl(final int taskId, final String action) {
        return "window_frame.task." + taskId + "." + action;
    }

    /** How Desktop presents the windows of the display; see WindowPresentation. */
    private static DesktopSelfTestTasks.WindowPresentation presentation(final int displayId)
            throws IOException {
        return DesktopSelfTestTasks.WindowPresentation.of(displayId);
    }

    /**
     * The windowing mode of a task that a freeform transfer brings to a display: inside the
     * window root of its frame while Desktop frames windows, freeform otherwise.
     */
    private static int transferredWindowingMode(
            final DesktopSelfTestTasks.WindowPresentation presentation) {
        return presentation.framesWindows()
                ? WINDOWING_MODE_MULTI_WINDOW : WINDOWING_MODE_FREEFORM;
    }

    private static Rect taskBounds(final int displayId, final int taskId) throws IOException {
        final TaskRepository.Snapshot snapshot = TaskRepository.loadNow(displayId);
        for (final TaskRepository.TaskEntry task : snapshot.tasks) {
            if (task.taskId == taskId && task.bounds != null && !task.bounds.isEmpty()) {
                return new Rect(task.bounds);
            }
        }
        throw new IOException("task bounds are unavailable: task=" + taskId
                + " snapshot=" + snapshot.error);
    }

    /**
     * Waits for the production observer to move a task that entered fullscreen
     * outside the plane owner out of its original workspace area.
     */
    private static DesktopSelfTestTaskHierarchy.Snapshot awaitNativeFullscreenAdoption(
            final int displayId, final int taskId, final int initialArea) throws IOException {
        final DesktopSelfTestTaskHierarchy.Snapshot observed = BoundedStateAwaiter.awaitIo(
                BoundedStateAwaiter.Reason.TASK_HIERARCHY,
                STEP_TIMEOUT_MILLIS, POLL_MILLIS,
                () -> DesktopSelfTestTaskHierarchy.inspect(displayId, taskId),
                task -> task.windowingMode == WINDOWING_MODE_FULLSCREEN
                        && task.featureId != initialArea && task.visible);
        if (observed.windowingMode != WINDOWING_MODE_FULLSCREEN
                || observed.featureId == initialArea || !observed.visible) {
            throw new IOException("native fullscreen was not adopted: " + observed);
        }
        return observed;
    }

    private static String awaitFreeformPeerOrder(
            final int displayId, final int hostTaskId, final int peerTaskId,
            final int foregroundTaskId, final Rect peerBounds) throws IOException {
        final TaskRepository.Snapshot snapshot = BoundedStateAwaiter.awaitIo(
                BoundedStateAwaiter.Reason.TASK_HIERARCHY,
                STEP_TIMEOUT_MILLIS, POLL_MILLIS,
                () -> TaskRepository.loadNow(displayId),
                tasks -> freeformPeerOrderMatches(tasks, hostTaskId, peerTaskId,
                        foregroundTaskId, peerBounds));
        final StringBuilder order = new StringBuilder("top-first=");
        for (final TaskRepository.TaskEntry task : snapshot.tasks) {
            order.append(task.taskId).append('/').append(task.windowingMode)
                    .append(task.visible ? "/visible " : "/covered ");
        }
        if (!freeformPeerOrderMatches(snapshot, hostTaskId, peerTaskId,
                foregroundTaskId, peerBounds)) {
            throw new IOException("peer=" + peerTaskId + " must remain freeform above HOME="
                    + hostTaskId + " and below restored task=" + foregroundTaskId
                    + "; " + order + "; snapshot=" + snapshot.error);
        }
        return order.toString();
    }

    private static boolean freeformPeerOrderMatches(
            final TaskRepository.Snapshot snapshot, final int hostTaskId,
            final int peerTaskId, final int foregroundTaskId, final Rect peerBounds) {
        if (!snapshot.available) return false;
        int host = -1;
        int peer = -1;
        int foreground = -1;
        boolean unchangedPeer = false;
        for (int index = 0; index < snapshot.tasks.size(); index++) {
            final TaskRepository.TaskEntry task = snapshot.tasks.get(index);
            if (task.taskId == hostTaskId) host = index;
            if (task.taskId == foregroundTaskId && task.visible && task.isFreeform()) {
                foreground = index;
            }
            if (task.taskId == peerTaskId) {
                peer = index;
                unchangedPeer = task.visible && task.isFreeform()
                        && peerBounds.equals(task.bounds);
            }
        }
        return foreground >= 0 && foreground < peer && peer < host && unchangedPeer;
    }

    private static void runFullscreenPlaneExitPreflight(
            final DesktopSelfTestResult result,
            final int displayId,
            final int taskId,
            final Rect restoreBounds,
            final SurfaceReferenceResult surfaceReference)
            throws AbortSelfTest {
        final DesktopSelfTestTaskHierarchy.Snapshot initial = require(
                result,
                "FULLSCREEN-PLANE-EXIT-001",
                "Capture initial task hierarchy",
                () -> DesktopSelfTestTaskHierarchy.inspect(
                        displayId, taskId));
        final DesktopTransitionSurfaceProbe.Observation surfaceObservation =
                beginSurfaceObservation(surfaceReference);
        sampleDesktopSurface(
                surfaceObservation, surfaceReference, "before");

        final DesktopSelfTestTaskHierarchy.Snapshot firstFullscreen = require(
                result,
                "FULLSCREEN-PLANE-EXIT-002",
                "Enter fullscreen through the desktop transition gateway",
                () -> arrangeTaskAndWaitForHierarchy(
                        displayId,
                        taskId,
                        DesktopWindowAction.FULLSCREEN,
                        WINDOWING_MODE_FULLSCREEN,
                        null,
                        null));
        final DesktopSelfTestTaskHierarchy.Snapshot firstRestored = require(
                result,
                "FULLSCREEN-PLANE-EXIT-003",
                "Leave fullscreen and restore the original task parent",
                () -> arrangeTaskAndWaitForHierarchy(
                        displayId,
                        taskId,
                        DesktopWindowAction.RESTORE,
                        WINDOWING_MODE_FREEFORM,
                        restoreBounds,
                        Integer.valueOf(initial.featureId)));
        sampleDesktopSurface(
                surfaceObservation, surfaceReference, "first-restored");

        require(
                result,
                "FULLSCREEN-PLANE-EXIT-004",
                "Repeat fullscreen parent creation and release",
                () -> {
                    final DesktopSelfTestTaskHierarchy.Snapshot fullscreen =
                            arrangeTaskAndWaitForHierarchy(
                                    displayId,
                                    taskId,
                                    DesktopWindowAction.FULLSCREEN,
                                    WINDOWING_MODE_FULLSCREEN,
                                    null,
                                    null);
                    DesktopSelfTestHostObserver.stage(
                            "FULLSCREEN-PLANE-EXIT-004-RESTORE");
                    final DesktopSelfTestTaskHierarchy.Snapshot restored =
                            arrangeTaskAndWaitForHierarchy(
                                    displayId,
                                    taskId,
                                    DesktopWindowAction.RESTORE,
                                    WINDOWING_MODE_FREEFORM,
                                    restoreBounds,
                                    Integer.valueOf(initial.featureId));
                    if (!DesktopRuntimeBridge.isDesktopWallpaperRendered(
                            displayId)) {
                        throw new IOException(
                                "desktop wallpaper is not rendered after"
                                        + " fullscreen plane release");
                    }
                    return "first=" + firstFullscreen.featureId
                            + "->" + firstRestored.featureId
                            + ", second=" + fullscreen.featureId
                            + "->" + restored.featureId
                            + ", initial=" + initial.featureId;
                });
        sampleDesktopSurface(
                surfaceObservation, surfaceReference, "second-restored");
        recordDesktopSurfaceObservation(
                result,
                "FULLSCREEN-PLANE-EXIT-SURFACE-001",
                "Preserve the desktop surface across fullscreen plane release",
                surfaceReference,
                surfaceObservation);
    }

    private static DesktopSelfTestTaskHierarchy.Snapshot
            arrangeTaskAndWaitForHierarchy(
                    final int displayId,
                    final int taskId,
                    final DesktopWindowAction shortcut,
                    final int expectedMode,
                    final Rect expectedBounds,
                    final Integer expectedFeatureId) throws IOException {
        if (!MagicDeskRuntime.arrangeTask(displayId, taskId, shortcut)) {
            throw new IOException("desktop task transition is unavailable");
        }
        return awaitTaskHierarchy(displayId, taskId, expectedMode,
                expectedBounds, expectedFeatureId);
    }

    /** Waits for a task's mode, bounds, focus and parent area after a transition. */
    private static DesktopSelfTestTaskHierarchy.Snapshot awaitTaskHierarchy(
            final int displayId,
            final int taskId,
            final int expectedMode,
            final Rect expectedBounds,
            final Integer expectedFeatureId) throws IOException {
        // FREEFORM asks for a window with its title bar and MULTI_WINDOW for a captionless one,
        // each as the display presents it at the expected bounds: a framed window filling the
        // work area keeps its title bar alone. Without expected bounds FREEFORM asks for a
        // floating window. A framed window's application is in its window root.
        final DesktopSelfTestTasks.WindowPresentation presentation = presentation(displayId);
        final int hierarchyMode = expectedMode == WINDOWING_MODE_FULLSCREEN
                || !presentation.framesWindows() ? expectedMode : WINDOWING_MODE_MULTI_WINDOW;
        waitForTask(
                displayId,
                FIXTURE_CLASS,
                entry -> entry.taskId == taskId
                        && (expectedMode == WINDOWING_MODE_FULLSCREEN
                                ? "fullscreen".equals(entry.windowingMode)
                                : expectedMode == WINDOWING_MODE_MULTI_WINDOW
                                ? presentation.captionless(entry)
                                : expectedBounds == null
                                ? presentation.floating(entry)
                                : presentation.presents(entry))
                        && (expectedBounds == null
                                || DesktopSelfTestGeometry.matches(
                                        entry.bounds, expectedBounds)));
        waitForFrontTask(displayId, taskId);
        // An organized child can own the display's input focus while Nubia
        // still reports TaskInfo.isFocused on its structural backstop. Verify
        // the user-visible focus contract against InputDispatcher instead.
        DesktopSelfTestInputSuite.waitForTaskInputFocus(displayId, taskId);

        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        DesktopSelfTestTaskHierarchy.Snapshot observed = null;
        do {
            observed = DesktopSelfTestTaskHierarchy.inspect(
                    displayId, taskId);
            if (observed.displayId == displayId
                    && observed.windowingMode == hierarchyMode
                    && observed.visible
                    && (expectedFeatureId == null
                            || observed.featureId
                                    == expectedFeatureId.intValue())) {
                return observed;
            }
            BoundedStateAwaiter.pause(
                    BoundedStateAwaiter.Reason.TASK_HIERARCHY,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("task hierarchy did not settle: observed="
                + observed
                + ", expected-mode=" + hierarchyMode
                + (expectedFeatureId == null
                        ? "" : ", expected-feature=" + expectedFeatureId));
    }

    private static void runTwoWindowFocusTests(
            final Context context,
            final DesktopSelfTestResult result,
            final int displayId,
            final DisplayCaptureSource captureSource,
            final int firstTaskId,
            final String firstToken,
            final DesktopSelfTestGeometry geometry) throws AbortSelfTest {
        final DesktopSelfTestGeometry currentInputGeometry = require(
                result,
                "DISPLAY-004",
                "Refresh input viewport after application fullscreen",
                () -> DesktopSelfTestViewportProbe.awaitInputViewport(
                        context, displayId, captureSource, geometry));
        final Rect leftBounds = geometry.leftWindow();
        final Rect rightBounds = geometry.rightWindow();
        final SurfaceReferenceResult surfaceReference =
                captureSurfaceReference(captureSource, geometry);
        final DesktopTransitionSurfaceProbe.Observation surfaceObservation =
                beginSurfaceObservation(surfaceReference);
        final String secondToken = Long.toHexString(System.nanoTime());
        final DesktopTaskLaunchProbe.Observation secondLaunch = require(
                result,
                "WINDOW-011",
                "Launch second floating test window",
                () -> {
                    final DesktopTaskLaunchProbe.Observation observation =
                            preservePhoneTouchpad(() ->
                                    launchFixtureAndObserve(
                                            displayId,
                                            secondToken,
                                            rightBounds,
                                            DesktopSelfTestFixtureAppearance
                                                    .SECONDARY));
                    if (observation.taskId == firstTaskId) {
                        throw new IOException(
                                "Android reused task " + firstTaskId);
                    }
                    return observation;
                });
        sampleDesktopSurface(
                surfaceObservation, surfaceReference, "front");
        final int secondTaskId = secondLaunch.taskId;
        require(result, "WINDOW-012", "Place two floating test windows", () -> {
            DesktopSelfTestFixtureState.awaitFirstFrame(
                    context, secondToken, displayId);
            sampleDesktopSurface(
                    surfaceObservation, surfaceReference, "first-frame");
            final DesktopSelfTestTasks.WindowPresentation presentation =
                    presentation(displayId);
            ShellAccess.resizeTaskBounds(displayId, firstTaskId, leftBounds);
            ShellAccess.resizeTaskBounds(displayId, secondTaskId, rightBounds);
            waitForTask(displayId, FIXTURE_CLASS,
                    entry -> entry.taskId == firstTaskId
                            && presentation.floating(entry)
                            && entry.visible
                            && DesktopSelfTestGeometry.matches(
                                    entry.bounds, leftBounds));
            waitForTask(displayId, FIXTURE_CLASS,
                    entry -> entry.taskId == secondTaskId
                            && presentation.floating(entry)
                            && entry.visible
                            && DesktopSelfTestGeometry.matches(
                                    entry.bounds, rightBounds));
            sampleDesktopSurface(
                    surfaceObservation, surfaceReference, "settled");
            return "left=" + firstTaskId + ", right=" + secondTaskId;
        });
        recordDesktopSurfaceObservation(
                result,
                "WINDOW-SURFACE-002",
                "Keep desktop background during second window launch",
                surfaceReference,
                surfaceObservation);

        DesktopSelfTestLayoutSuite.run(result, displayId, firstTaskId, secondTaskId,
                leftBounds, rightBounds);

        DesktopSelfTestInputSuite.runWindowFocusTests(
                context,
                result,
                displayId,
                firstTaskId,
                firstToken,
                leftBounds,
                secondTaskId,
                secondToken,
                rightBounds,
                currentInputGeometry);
        DesktopSelfTestFrameSuite.run(
                context,
                result,
                displayId,
                captureSource,
                firstTaskId,
                firstToken,
                secondTaskId,
                leftBounds,
                DesktopSelfTestFixtureAppearance.PRIMARY,
                currentInputGeometry);
        final FocusWindowPair freshPair = require(
                result,
                "WINDOW-021",
                "Recreate floating windows for maximized and fullscreen tests",
                () -> recreateFocusWindowPair(
                        context,
                        displayId,
                        firstTaskId,
                        secondTaskId,
                        currentInputGeometry));
        DesktopSelfTestInputSuite.runMaximizedAndFullscreenTests(
                context,
                result,
                displayId,
                captureSource,
                freshPair.firstTaskId,
                freshPair.firstToken,
                freshPair.secondTaskId,
                freshPair.secondToken,
                currentInputGeometry);
        DesktopSelfTestBackNavigationSuite.run(
                context, result, displayId, geometry);
        DesktopSelfTestInputSuite.runMixedFullscreenFreeformTest(
                context,
                result,
                displayId,
                captureSource,
                currentInputGeometry);
        DesktopSelfTestRecentsSuite.run(context, result, displayId, geometry);
        DesktopSelfTestWindowCloseSuite.run(context, result, displayId, geometry);
    }

    private static FocusWindowPair recreateFocusWindowPair(
            final Context context,
            final int displayId,
            final int previousFirstTaskId,
            final int previousSecondTaskId,
            final DesktopSelfTestGeometry geometry) throws Exception {
        // Native snap state belongs to WMShell. Close the old pair through the
        // same desktop lifecycle as a user action before creating ordinary
        // freeform tasks; the emergency cleanup route intentionally performs
        // stronger phone-repository recovery and is not a normal close.
        closeTaskThroughDesktop(displayId, previousSecondTaskId);
        closeTaskThroughDesktop(displayId, previousFirstTaskId);
        DesktopSelfTestFixtureState.clearLaunchMarkers(context);

        final String firstToken = Long.toHexString(System.nanoTime());
        final Rect firstBounds = geometry.captionControlsWindow(false);
        final DesktopTaskLaunchProbe.Observation first =
                preservePhoneTouchpad(() -> launchFixtureAndObserve(
                        displayId,
                        firstToken,
                        firstBounds,
                        DesktopSelfTestFixtureAppearance.PRIMARY));
        DesktopSelfTestFixtureState.awaitFirstFrame(
                context, firstToken, displayId);

        final String secondToken = Long.toHexString(System.nanoTime());
        final Rect secondBounds = geometry.captionControlsWindow(true);
        final DesktopTaskLaunchProbe.Observation second =
                preservePhoneTouchpad(() -> launchFixtureAndObserve(
                        displayId,
                        secondToken,
                        secondBounds,
                        DesktopSelfTestFixtureAppearance.SECONDARY));
        if (second.taskId == first.taskId) {
            throw new IOException("Android reused fresh task " + first.taskId);
        }
        DesktopSelfTestFixtureState.awaitFirstFrame(
                context, secondToken, displayId);
        final DesktopSelfTestTasks.WindowPresentation presentation = presentation(displayId);
        waitForTask(
                displayId,
                FIXTURE_CLASS,
                task -> task.taskId == first.taskId
                        && task.visible
                        && presentation.floating(task)
                        && DesktopSelfTestGeometry.matches(
                                task.bounds, firstBounds));
        waitForTask(
                displayId,
                FIXTURE_CLASS,
                task -> task.taskId == second.taskId
                        && task.visible
                        && presentation.floating(task)
                        && DesktopSelfTestGeometry.matches(
                                task.bounds, secondBounds));
        return new FocusWindowPair(
                first.taskId,
                firstToken,
                second.taskId,
                secondToken);
    }

    private static void closeTaskThroughDesktop(
            final int displayId,
            final int taskId) throws IOException {
        requestCloseThroughDesktop(displayId, taskId);
        waitForTaskAbsent(taskId);
    }

    /**
     * Has Desktop close the task as its taskbar does, and returns once Desktop accepted the
     * close, before the window has gone.
     */
    static void requestCloseThroughDesktop(
            final int displayId,
            final int taskId) throws IOException {
        final TaskRepository.Snapshot snapshot =
                TaskRepository.loadNow(displayId);
        if (!snapshot.available) {
            throw new IOException("desktop task snapshot unavailable: "
                    + snapshot.error);
        }
        for (final TaskRepository.TaskEntry task : snapshot.tasks) {
            if (task.taskId == taskId && task.displayId == displayId
                    && DesktopSelfTestComponents.isFixtureTask(task)) {
                DesktopSelfTestCleanup.closeFixture(task);
                return;
            }
        }
        throw new IOException("fixture task " + taskId + " not found on display " + displayId);
    }

    private static final class FocusWindowPair {
        final int firstTaskId;
        final String firstToken;
        final int secondTaskId;
        final String secondToken;

        FocusWindowPair(
                final int firstTaskId,
                final String firstToken,
                final int secondTaskId,
                final String secondToken) {
            this.firstTaskId = firstTaskId;
            this.firstToken = firstToken;
            this.secondTaskId = secondTaskId;
            this.secondToken = secondToken;
        }

        @Override
        public String toString() {
            return "first=" + firstTaskId + ", second=" + secondTaskId;
        }
    }

    private static void waitForWindowFocus(
            final int displayId,
            final boolean desktopFocused) throws IOException {
        final long deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MILLIS;
        do {
            if (DesktopRuntimeBridge.isDesktopWindowFocused(displayId)
                    == desktopFocused) {
                return;
            }
            BoundedStateAwaiter.pause(
                    BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException(desktopFocused
                ? "desktop window did not receive focus"
                : "restored window did not receive focus");
    }

    private static boolean equalsObservationBounds(
            final DesktopTaskLaunchProbe.Observation actual,
            final Rect expected) {
        return actual != null
                && expected != null
                && actual.left == expected.left
                && actual.top == expected.top
                && actual.right == expected.right
                && actual.bottom == expected.bottom;
    }

}
