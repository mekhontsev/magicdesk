package io.github.mekhontsev.magicdesk;

import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.check;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.usefulMessage;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.POLL_MILLIS;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.STEP_TIMEOUT_MILLIS;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.waitForFrontTask;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.waitForTask;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.waitForTaskAbsent;

import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Exercises native input windows, pointer behavior, and task focus. */
final class DesktopSelfTestInputSuite {
    private static final String FIXTURE_CLASS =
            DesktopSelfTestComponents.FIXTURE_CLASS;
    private static final int RESIZE_EDGE_OUTSET_PX = 8;
    // Verified native snap scenario only; not a portable caption layout.
    private static final int CAPTION_BUTTON_CENTER_Y_PX = 20;
    private static final int MAXIMIZE_BUTTON_CENTER_FROM_RIGHT_PX = 82;
    private static final int SNAP_LEFT_CENTER_FROM_MENU_RIGHT_DP = 96;
    private static final int SNAP_RIGHT_CENTER_FROM_MENU_RIGHT_DP = 44;
    private static final int SNAP_BUTTON_CENTER_FROM_MENU_TOP_DP = 46;
    private static final String FRAME_SIDE_BY_SIDE_LABEL =
            "Verify side-by-side placement through title bars";
    private static final String FRAME_FOCUS_MOUSE_LABEL =
            "Switch mouse focus after title bar placement";
    private static final String FRAME_FOCUS_DESKTOP_LABEL =
            "Restore focus after title bar placement";

    private enum InputCoordinateSpace {
        DISPLAY,
        NATURAL,
        OUTPUT,
        NATURAL_OUTPUT,
        TASK_LOCAL
    }

    private DesktopSelfTestInputSuite() {
    }

    static String awaitVirtualPointer(final int displayId) throws IOException {
        final long deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MILLIS;
        long eventId = DesktopAutomationEventJournal.latestId();
        // Injected test input bypasses the phone touchpad's virtual device.
        // Observe its production readiness separately, without moving the cursor.
        while (true) {
            DesktopSelfTestRunState.checkpoint();
            if (DesktopRuntimeBridge.hasWorkspace(displayId)
                    && MagicDeskRuntime.isPointerTransportReady(displayId)) {
                return "display=" + displayId + ", virtual mouse and routing ready";
            }
            final long remaining = deadline - SystemClock.uptimeMillis();
            if (remaining <= 0L) {
                throw new IOException("virtual phone pointer did not become ready on display "
                        + displayId);
            }
            try {
                eventId = DesktopAutomationEventJournal.awaitChange(eventId, remaining);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IOException("virtual phone pointer readiness wait interrupted", error);
            }
        }
    }

    static void runInitialWindowChecks(
            final DesktopSelfTestResult result,
            final Context context,
            final int displayId,
            final DisplayCaptureSource captureSource,
            final int taskId,
            final String token,
            final Rect bounds,
            final DesktopSelfTestGeometry geometry,
            final CaptionReference captionReference) {
        verifyCaptionStructure(
                result,
                "CAPTION-001",
                "Verify caption structure",
                displayId,
                taskId,
                bounds);
        verifyCaptionSurface(
                result,
                "CAPTION-SURFACE-001",
                "Verify caption surface",
                displayId,
                taskId,
                bounds);
        verifyCaptionRendering(
                result,
                "CAPTION-003",
                "Verify caption rendering",
                displayId,
                captureSource,
                taskId,
                bounds,
                captionReference);
        check(result,
                "TASKBAR-002",
                "Keep taskbar rendered before desktop input",
                () -> waitForRenderedTaskbar(
                        displayId, captureSource));
        check(result, "INPUT-001", "Route input to selected display", () -> {
            DesktopSelfTestFixtureState.clearText(context);
            final int x = bounds.centerX();
            final int y = bounds.centerY();
            requirePointerHover(displayId, x, y);
            ShellAccess.run("/system/bin/input mouse -d "
                    + displayId + " tap " + x + " " + y);
            typeAndVerifyText(context, displayId, taskId, token, "0");
            return "tap=" + x + "," + y;
        });
        verifyNativeInputWindows(
                result, displayId, taskId, bounds, geometry);
        verifyResizeCursor(result, displayId, taskId, geometry);
    }

    /**
     * Verifies the caption of {@code taskId}'s window at window {@code bounds}: the title bar and
     * border of its frame while Desktop frames the windows of {@code displayId}, otherwise
     * Android's caption.
     */
    static void verifyCaptionStructure(
            final DesktopSelfTestResult result,
            final String code,
            final String label,
            final int displayId,
            final int taskId,
            final Rect bounds) {
        check(result, code, label, () ->
                awaitCaptionStructure(displayId, taskId, bounds));
    }

    static void verifyCaptionSurface(
            final DesktopSelfTestResult result,
            final String code,
            final String label,
            final int displayId,
            final int taskId,
            final Rect bounds) {
        check(result, code, label, () -> {
            final WindowFrameGeometry frame = windowFrame(displayId);
            return frame != null
                    ? waitForVisibleFrameSurfaces(bounds, frame)
                    : waitForVisibleCaptionSurface(taskId);
        });
    }

    static void verifyCaptionRendering(
            final DesktopSelfTestResult result,
            final String code,
            final String label,
            final int displayId,
            final DisplayCaptureSource captureSource,
            final int taskId,
            final Rect bounds,
            final CaptionReference reference) {
        DesktopSelfTestHostObserver.stage(code);
        final WindowFrameGeometry frame;
        try {
            frame = windowFrame(displayId);
            if (frame != null && !insideFrameTitleBar(reference.crop, bounds, frame)) {
                throw new IOException("caption sample " + reference.crop.toShortString()
                        + " is outside the title bar " + frame + " of "
                        + DesktopSelfTestGeometry.format(bounds));
            }
        } catch (IOException error) {
            result.add(DesktopSelfTestResult.State.FAIL,
                    code, label, usefulMessage(error));
            return;
        }
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        String lastDetail = "caption remained visually uniform";
        do {
            final ShellCommandResult response;
            try {
                // A frame's title bar is MagicDesk's own window, which the structure check
                // placed; Android's caption is sampled where its caption source says it is.
                response = ShellAccess.executeCommand(frame != null
                        ? TaskCaptionRenderCommand.createReferenceCommand(
                                captureSource, reference.crop)
                        : TaskCaptionRenderCommand.createCommand(
                                captureSource,
                                taskId,
                                bounds,
                                reference.crop));
            } catch (IOException error) {
                result.add(DesktopSelfTestResult.State.FAIL,
                        code, label, usefulMessage(error));
                return;
            }
            if (response.exitCode == 2) {
                result.add(DesktopSelfTestResult.State.NOT_TESTED,
                        code, label, response.output.trim());
                return;
            }
            if (response.exitCode == 0) {
                try {
                    final TaskCaptionRenderCommand.Observation observation =
                            TaskCaptionRenderCommand.parseObservation(
                                    response.completeOutput());
                    final DisplayPixelProbe.RegionDifference difference =
                            reference.observation == null
                                    ? null : observation.signature.compare(
                                            reference.observation.signature);
                    lastDetail = observation.detail()
                            + reference.detail(difference);
                    if (observation.visuallyVaried
                            && (difference == null
                                    || difference.materiallyDifferent)) {
                        result.add(DesktopSelfTestResult.State.PASS,
                                code, label, lastDetail);
                        return;
                    }
                } catch (IOException error) {
                    lastDetail = usefulMessage(error);
                }
            } else {
                lastDetail = response.output.trim();
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        result.add(DesktopSelfTestResult.State.FAIL,
                code, label, lastDetail);
    }

    /**
     * Where the rendering checks sample the caption of a window at {@code windowBounds}: the
     * middle of its frame's title bar while Desktop frames the windows of {@code displayId},
     * otherwise the controls of Android's caption.
     */
    static Rect captionRenderSample(
            final int displayId,
            final Rect windowBounds,
            final DesktopSelfTestGeometry geometry) throws IOException {
        final WindowFrameGeometry frame = windowFrame(displayId);
        return frame != null
                ? geometry.frameTitleRenderSample(windowBounds, frame.title(), frame.border())
                : geometry.captionRenderSample(windowBounds);
    }

    static CaptionReference captureCaptionReference(
            final int displayId,
            final DisplayCaptureSource captureSource,
            final Rect windowBounds,
            final DesktopSelfTestGeometry geometry) {
        final Rect crop;
        try {
            crop = captionRenderSample(displayId, windowBounds, geometry);
        } catch (IOException | IllegalArgumentException error) {
            return CaptionReference.unavailable(
                    geometry.captionRenderSample(windowBounds), usefulMessage(error));
        }
        try {
            final ShellCommandResult response =
                    ShellAccess.executeCommand(
                            TaskCaptionRenderCommand.createReferenceCommand(
                                    captureSource, crop));
            if (response.exitCode != 0) {
                return CaptionReference.unavailable(
                        crop, response.output.trim());
            }
            return CaptionReference.available(
                    crop,
                    TaskCaptionRenderCommand.parseObservation(
                            response.completeOutput()));
        } catch (IOException | IllegalArgumentException error) {
            return CaptionReference.unavailable(
                    crop, usefulMessage(error));
        }
    }

    static CaptionReference alignCaptionReference(
            final int displayId,
            final CaptionReference reference,
            final Rect windowBounds,
            final DesktopSelfTestGeometry geometry) {
        final Rect crop;
        try {
            crop = captionRenderSample(displayId, windowBounds, geometry);
        } catch (IOException | IllegalArgumentException error) {
            return CaptionReference.unavailable(
                    geometry.captionRenderSample(windowBounds), usefulMessage(error));
        }
        if (reference != null && crop.equals(reference.crop)) {
            return reference;
        }
        return CaptionReference.unavailable(
                crop,
                "window bounds changed after the desktop background sample");
    }

    static String restoreTaskFocus(
            final int displayId,
            final int taskId) throws IOException {
        focusTaskThroughDesktop(displayId, taskId);
        final DesktopSelfTestTasks.WindowPresentation presentation =
                DesktopSelfTestTasks.WindowPresentation.of(displayId);
        waitForTask(displayId, FIXTURE_CLASS,
                entry -> entry.taskId == taskId
                        && presentation.presents(entry));
        waitForFrontTask(displayId, taskId);
        waitForTaskInputFocus(displayId, taskId);
        return "task=" + taskId;
    }

    static final class CaptionReference {
        final Rect crop;
        final TaskCaptionRenderCommand.Observation observation;
        final String error;

        private CaptionReference(
                final Rect crop,
                final TaskCaptionRenderCommand.Observation observation,
                final String error) {
            this.crop = new Rect(crop);
            this.observation = observation;
            this.error = error == null ? "" : error;
        }

        static CaptionReference available(
                final Rect crop,
                final TaskCaptionRenderCommand.Observation observation) {
            return new CaptionReference(crop, observation, "");
        }

        static CaptionReference unavailable(
                final Rect crop,
                final String error) {
            return new CaptionReference(crop, null, error);
        }

        String detail(final DisplayPixelProbe.RegionDifference difference) {
            if (difference == null) {
                return error.isEmpty()
                        ? ", desktop comparison unavailable"
                        : ", desktop comparison unavailable: " + error;
            }
            return ", changed-from-desktop=" + difference.changedPixels
                    + "/" + difference.totalPixels;
        }
    }

    /**
     * Waits until {@code taskId}'s window at window {@code bounds} has its caption: the session's
     * frame while Desktop frames the windows of {@code displayId}, otherwise Android's caption.
     */
    static String awaitCaptionStructure(
            final int displayId, final int taskId, final Rect bounds) throws IOException {
        final WindowFrameGeometry frame = windowFrame(displayId);
        if (frame != null) {
            return awaitFrameStructure(displayId, taskId, bounds, frame);
        }
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        IOException lastFailure = null;
        do {
            try {
                return ShellAccess.run(AppProcessCommand.run(
                        "io.github.mekhontsev.magicdesk"
                                + ".TaskCaptionStructureCommand",
                        taskId + " "
                                + bounds.left + " " + bounds.top + " "
                                + bounds.right + " " + bounds.bottom)).trim();
            } catch (IOException error) {
                lastFailure = error;
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw lastFailure == null
                ? new IOException("caption structure is unavailable")
                : lastFailure;
    }

    /**
     * The frame with which Desktop frames the windows of {@code displayId}, or null while it
     * frames none and Android captions them.
     */
    private static WindowFrameGeometry windowFrame(final int displayId) throws IOException {
        return DesktopSelfTestTasks.WindowPresentation.windowFrame(displayId);
    }

    /**
     * Waits until the window of {@code taskId} at {@code bounds} has the session's {@code frame}:
     * its application in a window root with its frame task, which fills the window, and the
     * application inside the frame's title bar and border.
     */
    private static String awaitFrameStructure(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final WindowFrameGeometry frame) throws IOException {
        if (frame.title() <= 0) {
            throw new IOException("the session's window frame has no title bar: " + frame);
        }
        final TaskStackParser.Entry task = waitForTask(displayId, taskId,
                entry -> entry.isFramedWindow()
                        && entry.rootTaskId != entry.taskId
                        && TaskRepository.MULTI_WINDOW_MODE.equals(entry.windowingMode)
                        && DesktopSelfTestGeometry.matches(entry.bounds, bounds)
                        && frame.equals(entry.frameGeometry()));
        return "root=" + task.rootTaskId
                + ", frame-task=" + task.frameTaskId
                + ", window=" + DesktopSelfTestGeometry.format(task.bounds)
                + ", content=" + DesktopSelfTestGeometry.format(task.contentBounds)
                + ", title=" + frame.title()
                + ", border=" + frame.border();
    }

    /**
     * Waits until SurfaceFlinger composes the frame of the window at {@code bounds}: its title
     * bar window across the window's top and its border windows beside and below the application.
     */
    private static String waitForVisibleFrameSurfaces(
            final Rect bounds,
            final WindowFrameGeometry frame) throws IOException {
        final ShellBounds window = shellBounds(bounds);
        final List<ShellBounds> windows = new ArrayList<>();
        windows.add(frame.titleBar(window));
        windows.addAll(frame.borders(window));
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        Map<ShellBounds, TaskCaptionSurfaceCommand.State> states = Map.of();
        do {
            final ShellCommandResult response =
                    ShellAccess.executeCommand(
                            TaskCaptionSurfaceCommand.createFrameCommand(windows));
            if (response.exitCode != 0) {
                throw new IOException(response.output.trim());
            }
            states = TaskCaptionSurfaceCommand.parseFrameResult(
                    response.completeOutput(), windows);
            if (!states.containsValue(TaskCaptionSurfaceCommand.State.HIDDEN)
                    && !states.containsValue(TaskCaptionSurfaceCommand.State.ABSENT)) {
                return "title-bar=" + format(windows.get(0))
                        + ", borders=" + (windows.size() - 1) + ", surfaces=visible";
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        final StringBuilder detail = new StringBuilder("frame surfaces are not all visible:");
        for (final Map.Entry<ShellBounds, TaskCaptionSurfaceCommand.State> state
                : states.entrySet()) {
            detail.append(' ').append(format(state.getKey()))
                    .append('=').append(state.getValue().label);
        }
        throw new IOException(detail.toString());
    }

    /** Whether {@code sample} lies inside the title bar of {@code frame} at {@code bounds}. */
    private static boolean insideFrameTitleBar(
            final Rect sample,
            final Rect bounds,
            final WindowFrameGeometry frame) {
        final ShellBounds titleBar = frame.titleBar(shellBounds(bounds));
        return sample != null
                && sample.right > sample.left && sample.bottom > sample.top
                && sample.left >= titleBar.left() && sample.top >= titleBar.top()
                && sample.right <= titleBar.right() && sample.bottom <= titleBar.bottom();
    }

    private static ShellBounds shellBounds(final Rect bounds) {
        return new ShellBounds(bounds.left, bounds.top, bounds.right, bounds.bottom);
    }

    private static String format(final ShellBounds bounds) {
        return "[" + bounds.left() + "," + bounds.top() + "]["
                + bounds.right() + "," + bounds.bottom() + "]";
    }

    private static String waitForVisibleCaptionSurface(
            final int taskId) throws IOException {
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        TaskCaptionSurfaceCommand.State lastState =
                TaskCaptionSurfaceCommand.State.ABSENT;
        do {
            final ShellCommandResult response =
                    ShellAccess.executeCommand(
                            TaskCaptionSurfaceCommand.createCommand(taskId));
            if (response.exitCode != 0) {
                throw new IOException(response.output.trim());
            }
            lastState = TaskCaptionSurfaceCommand.parseResult(
                    response.completeOutput(), taskId).get(Integer.valueOf(taskId));
            if (lastState == TaskCaptionSurfaceCommand.State.VISIBLE) {
                return "task=" + taskId + ", surface=" + lastState.label;
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("caption surface is " + lastState.label
                + " for task " + taskId);
    }

    /**
     * Verifies the input windows of {@code taskId}'s caption: the title bar and border windows
     * of its frame while Desktop frames the windows of {@code displayId}, otherwise the caption
     * and resize windows of Android's caption.
     */
    private static void verifyNativeInputWindows(
            final DesktopSelfTestResult result,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final DesktopSelfTestGeometry geometry) {
        final String captionLabel = "Verify caption input window";
        final String resizeLabel = "Verify resize input window";
        final WindowFrameGeometry frame;
        final int frameTaskId;
        final String dump;
        try {
            frame = windowFrame(displayId);
            frameTaskId = frame == null ? -1 : waitForTask(displayId, taskId,
                    entry -> entry.isFramedWindow()
                            && DesktopSelfTestGeometry.matches(entry.bounds, bounds))
                    .frameTaskId;
            dump = FrameworkInputSnapshotSource.readRemote();
        } catch (IOException error) {
            final String detail = usefulMessage(error);
            result.add(DesktopSelfTestResult.State.FAIL,
                    "INPUT-002", captionLabel, detail);
            result.add(DesktopSelfTestResult.State.FAIL,
                    "INPUT-003", resizeLabel, detail);
            return;
        }
        if (frame == null) {
            check(result, "INPUT-002", captionLabel, () ->
                    inspectCaptionInputWindow(
                            dump, displayId, taskId, bounds, geometry));
            check(result, "INPUT-003", resizeLabel, () ->
                    inspectResizeInputWindow(
                            dump, displayId, taskId, bounds, geometry));
            return;
        }
        final ShellBounds window = shellBounds(bounds);
        check(result, "INPUT-002", captionLabel, () ->
                inspectFrameInputWindows(dump, displayId, frameTaskId, window,
                        List.of(frame.titleBar(window)),
                        WindowFrameActivity::isFrameComponentName, "title bar", geometry));
        final List<ShellBounds> borders = frame.borders(window);
        if (borders.isEmpty()) {
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    "INPUT-003", resizeLabel,
                    "the session's window frame " + frame + " has no border");
            return;
        }
        check(result, "INPUT-003", resizeLabel, () ->
                inspectFrameInputWindows(dump, displayId, frameTaskId, window, borders,
                        WindowFrameEdges.WINDOW_TITLE::equals, "border", geometry));
    }

    /**
     * Verifies that a frame resolves the resize cursor beside its window, as Android's caption
     * does outside it: the right border of a framed window, or the resize band right of a window
     * under Android's caption.
     */
    private static void verifyResizeCursor(
            final DesktopSelfTestResult result,
            final int displayId,
            final int taskId,
            final DesktopSelfTestGeometry geometry) {
        final String label = "Show mouse resize cursor";
        final WindowFrameGeometry frame;
        final TaskStackParser.Entry task;
        try {
            frame = windowFrame(displayId);
            final DesktopSelfTestTasks.WindowPresentation presentation =
                    DesktopSelfTestTasks.WindowPresentation.of(displayId);
            task = waitForTask(displayId, FIXTURE_CLASS,
                    entry -> entry.taskId == taskId
                            && presentation.floating(entry)
                            && entry.visible
                            && !entry.bounds.isEmpty());
        } catch (IOException error) {
            result.add(DesktopSelfTestResult.State.FAIL,
                    "INPUT-004", label, usefulMessage(error));
            return;
        }
        if (frame != null && frame.border() == 0) {
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    "INPUT-004", label,
                    "the session's window frame " + frame + " has no border to resize from");
            return;
        }
        final int centerX = (task.bounds.left + task.bounds.right) / 2;
        final int centerY = (task.bounds.top + task.bounds.bottom) / 2;
        // A frame's border lies inside the window; Android's resize band lies outside it.
        final int edgeX = frame != null
                ? task.bounds.right - 1 - frame.border() / 2
                : task.bounds.right + geometry.scaleFrom160Dpi(RESIZE_EDGE_OUTSET_PX);
        try (DesktopCursorTraceProbe probe = DesktopCursorTraceProbe.open(frame != null)) {
            requirePointerHover(displayId, centerX, centerY);
            requirePointerHover(displayId, edgeX, centerY);
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
            final String transition = probe.readPointerTransition();
            if (transition == null) {
                result.add(DesktopSelfTestResult.State.NOT_TESTED,
                        "INPUT-004", label,
                        "the selected display exposes no visual cursor state and "
                                + (frame != null ? "the window frame"
                                        : "WMShell")
                                + " did not expose a cursor trace");
            } else if (!DesktopCursorTraceProbe.isPointerType(
                    transition,
                    DesktopCursorTraceProbe.HORIZONTAL_RESIZE_POINTER_TYPE)) {
                result.add(DesktopSelfTestResult.State.FAIL,
                        "INPUT-004", label,
                        "unexpected cursor transition: " + transition);
            } else {
                result.add(DesktopSelfTestResult.State.PASS,
                    "INPUT-004", label, transition + ", hover=" + edgeX + "," + centerY);
            }
        } catch (IOException | RuntimeException error) {
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    "INPUT-004", label,
                    usefulMessage(error));
        }
    }

    static void runWindowFocusTests(
            final Context context,
            final DesktopSelfTestResult result,
            final int displayId,
            final int firstTaskId,
            final String firstToken,
            final Rect leftBounds,
            final int secondTaskId,
            final String secondToken,
            final Rect rightBounds,
            final DesktopSelfTestGeometry geometry) {
        check(result,
                "FOCUS-001",
                "Activate and focus right text window",
                () -> focusFieldThroughDesktop(
                        context,
                        displayId,
                        secondTaskId,
                        secondToken,
                        "1"));
        check(result, "FOCUS-010", "Return keyboard input to the application after Start closes", () -> {
            DesktopSelfTestFixtureState.clearText(context);
            if (!DesktopRuntimeBridge.showStart(displayId)) throw new IOException("Start is unavailable");
            boolean focused = BoundedStateAwaiter.awaitIo(BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    STEP_TIMEOUT_MILLIS, POLL_MILLIS, () -> {
                        var window = TaskInputWindowParser.readWindowSnapshot(
                                FrameworkInputSnapshotSource.readRemote()).focusedWindow(displayId);
                        return window != null && window.title.contains("MagicDesk Start");
                    }, Boolean.TRUE::equals);
            if (!focused) throw new IOException("Start did not receive input focus");
            DisplayOperations.sendKeys(displayId, android.view.KeyEvent.KEYCODE_ESCAPE);
            typeAndVerifyText(context, displayId, secondTaskId, secondToken, "0");
            return "Start dismissed; input received by task=" + secondTaskId;
        });
        check(result,
                "FOCUS-002",
                "Activate and focus left text window",
                () -> focusFieldThroughMouse(
                        context,
                        displayId,
                        firstTaskId,
                        firstToken,
                        leftBounds, rightBounds, geometry, "2"));
        check(result,
                "FOCUS-003",
                "Restore right text focus through desktop focus service",
                () -> focusFieldThroughDesktop(
                        context, displayId, secondTaskId, secondToken, "3"));
        check(result,
                "FOCUS-004",
                "Restore left text focus through desktop focus service",
                () -> focusFieldThroughDesktop(
                        context, displayId, firstTaskId, firstToken, "4"));
        check(result,
                "FOCUS-005",
                "Switch mouse focus back to right window",
                () -> focusFieldThroughMouse(
                        context, displayId, secondTaskId,
                        secondToken, rightBounds, leftBounds, geometry, "5"));
        runNativeCaptionPlacementFocusTests(
                context,
                result,
                displayId,
                firstTaskId,
                firstToken,
                secondTaskId,
                secondToken,
                geometry);
        check(result,
                "FOCUS-008",
                "Switch text focus through Alt+Tab",
                () -> focusFieldThroughAltTab(
                        context,
                        displayId,
                        firstTaskId,
                        firstToken,
                        "8"));
        check(result,
                "FOCUS-009",
                "Switch text focus back through Alt+Tab",
                () -> focusFieldThroughAltTab(
                        context,
                        displayId,
                        secondTaskId,
                        secondToken,
                        "9"));
    }

    static void runMaximizedAndFullscreenTests(
            final Context context,
            final DesktopSelfTestResult result,
            final int displayId,
            final DisplayCaptureSource captureSource,
            final int firstTaskId,
            final String firstToken,
            final int secondTaskId,
            final String secondToken,
            final DesktopSelfTestGeometry geometry) {
        runMaximizedAltTabTests(
                context,
                result,
                displayId,
                firstTaskId,
                firstToken,
                secondTaskId,
                secondToken,
                geometry);
        runFullscreenTaskbarTest(
                context,
                result,
                displayId,
                firstTaskId,
                secondTaskId,
                secondToken);
        runFullscreenAltTabTests(
                context,
                result,
                displayId,
                captureSource,
                firstTaskId,
                firstToken,
                secondTaskId,
                secondToken,
                geometry);
    }

    private static void runMaximizedAltTabTests(
            final Context context,
            final DesktopSelfTestResult result,
            final int displayId,
            final int firstTaskId,
            final String firstToken,
            final int secondTaskId,
            final String secondToken,
            final DesktopSelfTestGeometry geometry) {
        final String preparationCode = "MAXIMIZED-ALT-TAB-001";
        final MaximizedTaskPair pair = check(result, preparationCode, "Prepare two maximized windows", () -> {
            // Native caption maximize uses the live WMS work area, so refresh
            // geometry after the preceding focus operations have settled.
            final DesktopSelfTestGeometry currentGeometry =
                    DesktopSelfTestViewportProbe.await(
                            context, displayId, geometry);
            return prepareMaximizedPair(
                    displayId,
                    firstTaskId,
                    secondTaskId,
                    currentGeometry);
        }, MaximizedTaskPair::describe);
        if (pair == null) {
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    "MAXIMIZED-ALT-TAB-002",
                    "Switch between two maximized windows",
                    "maximized pair preparation failed");
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    "MAXIMIZED-ALT-TAB-003",
                    "Switch back between two maximized windows",
                    "maximized pair preparation failed");
            return;
        }
        check(result,
                "MAXIMIZED-ALT-TAB-002",
                "Switch between two maximized windows",
                () -> focusMaximizedPairThroughAltTab(
                        context,
                        displayId,
                        firstTaskId,
                        firstToken,
                        secondTaskId,
                        pair.firstBounds,
                        pair.secondBounds,
                        pair.presentation,
                        "0"));
        check(result,
                "MAXIMIZED-ALT-TAB-003",
                "Switch back between two maximized windows",
                () -> focusMaximizedPairThroughAltTab(
                        context,
                        displayId,
                        secondTaskId,
                        secondToken,
                        firstTaskId,
                        pair.secondBounds,
                        pair.firstBounds,
                        pair.presentation,
                        "1"));
    }

    private static MaximizedTaskPair prepareMaximizedPair(
            final int displayId,
            final int firstTaskId,
            final int secondTaskId,
            final DesktopSelfTestGeometry geometry) throws IOException {
        // This phase receives freshly launched freeform tasks. Do not reuse
        // native-snapped tasks here: resizeTask changes their visible bounds
        // without reliably removing Nubia's WMShell tiling membership. On an
        // ordinary task the native caption button changes the child to
        // fullscreen, so it is not a valid way to prepare this freeform focus
        // scenario either. While the title strip hosts window controls, a
        // window filling the work area is captionless rather than floating.
        final MaximizedPresentation presentation = MaximizedPresentation.of(displayId);
        setWindowedBounds(
                displayId,
                firstTaskId,
                geometry.workArea);
        setWindowedBounds(
                displayId,
                secondTaskId,
                geometry.workArea);
        focusTaskThroughDesktop(displayId, secondTaskId);
        waitForFrontTask(displayId, secondTaskId);
        waitForTaskInputFocus(displayId, secondTaskId);
        return waitForMaximizedPair(
                displayId,
                firstTaskId,
                secondTaskId,
                geometry,
                presentation);
    }

    private static void waitForWmShellTransitionsIdle() throws IOException {
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        WmShellTransitionStateParser.Snapshot lastState;
        do {
            lastState = WindowTransitionHealthDiagnostics.captureShellTransitions();
            if (lastState.state == WmShellTransitionStateParser.State.IDLE) {
                return;
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.TRANSITION_HEALTH,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("WMShell transitions did not become idle; last="
                + lastState);
    }

    private static MaximizedTaskPair waitForMaximizedPair(
            final int displayId,
            final int firstTaskId,
            final int secondTaskId,
            final DesktopSelfTestGeometry geometry,
            final MaximizedPresentation presentation) throws IOException {
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        MaximizedTaskPair previous = null;
        do {
            final MaximizedTaskPair current = readMaximizedPair(
                    displayId,
                    firstTaskId,
                    secondTaskId,
                    geometry,
                    presentation);
            if (current != null && current.sameBounds(previous)) {
                return current;
            }
            previous = current;
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException(
                "both tasks did not settle maximized as " + presentation + " windows");
    }

    private static String focusMaximizedPairThroughAltTab(
            final Context context,
            final int displayId,
            final int targetTaskId,
            final String targetToken,
            final int otherTaskId,
            final Rect targetBounds,
            final Rect otherBounds,
            final MaximizedPresentation presentation,
            final String digit) throws IOException {
        final String focus = focusFieldThroughAltTab(
                context,
                displayId,
                targetTaskId,
                targetToken,
                digit);
        return focus + ", " + inspectMaximizedPair(
                displayId,
                targetTaskId,
                otherTaskId,
                targetBounds,
                otherBounds,
                presentation);
    }

    private static String inspectMaximizedPair(
            final int displayId,
            final int targetTaskId,
            final int otherTaskId,
            final Rect targetBounds,
            final Rect otherBounds,
            final MaximizedPresentation presentation) throws IOException {
        TaskStackParser.Entry target = null;
        TaskStackParser.Entry other = null;
        for (final TaskStackParser.Entry task : DesktopSelfTestTasks.readStack()) {
            if (task.displayId != displayId) {
                continue;
            }
            if (task.taskId == targetTaskId) {
                target = task;
            } else if (task.taskId == otherTaskId) {
                other = task;
            }
        }
        if (target == null || other == null) {
            throw new IOException("maximized task pair is incomplete");
        }
        if (!presentation.presents(target) || !presentation.presents(other)) {
            throw new IOException("maximized windows are no longer " + presentation
                    + ": target=" + target.windowingMode
                    + (target.isFramedWindow() ? "/framed " + target.frameGeometry() : "")
                    + ", other=" + other.windowingMode
                    + (other.isFramedWindow() ? "/framed " + other.frameGeometry() : ""));
        }
        if (!DesktopSelfTestGeometry.matches(target.bounds, targetBounds)
                || !DesktopSelfTestGeometry.matches(other.bounds, otherBounds)) {
            throw new IOException("maximized bounds changed: target="
                    + DesktopSelfTestGeometry.format(target.bounds) + ", other="
                    + DesktopSelfTestGeometry.format(other.bounds));
        }
        if (!target.visible) {
            throw new IOException("maximized target is not visible");
        }
        return "target=" + targetTaskId + "/maximized/visible"
                + ", other=" + otherTaskId + "/maximized";
    }

    private static MaximizedTaskPair readMaximizedPair(
            final int displayId,
            final int firstTaskId,
            final int secondTaskId,
            final DesktopSelfTestGeometry geometry,
            final MaximizedPresentation presentation) throws IOException {
        final DesktopSelfTestGeometry current =
                DesktopSelfTestViewportProbe.current(geometry, displayId);
        TaskStackParser.Entry first = null;
        TaskStackParser.Entry second = null;
        for (final TaskStackParser.Entry task : DesktopSelfTestTasks.readStack()) {
            if (task.displayId != displayId) {
                continue;
            }
            if (task.taskId == firstTaskId) {
                first = task;
            } else if (task.taskId == secondTaskId) {
                second = task;
            }
        }
        if (first == null || second == null
                || !presentation.presents(first)
                || !presentation.presents(second)
                || !isMaximizedBounds(first.bounds, current)
                || !isMaximizedBounds(second.bounds, current)) {
            return null;
        }
        return new MaximizedTaskPair(
                DesktopSelfTestGeometry.toRect(first.bounds),
                DesktopSelfTestGeometry.toRect(second.bounds),
                presentation);
    }

    /**
     * How Desktop presents a window that fills the work area: captionless while the title strip
     * hosts window controls, a framed captionless window or its own MULTI_WINDOW root rather than
     * a split-screen stage; otherwise floating, as the display presents its other windows.
     */
    private static final class MaximizedPresentation {
        private final boolean mCaptionless;
        private final DesktopSelfTestTasks.WindowPresentation mWindows;

        private MaximizedPresentation(final boolean captionless,
                final DesktopSelfTestTasks.WindowPresentation windows) {
            mCaptionless = captionless;
            mWindows = windows;
        }

        static MaximizedPresentation of(final int displayId) throws IOException {
            return new MaximizedPresentation(
                    DesktopSelfTestWindowSuite.captionlessWindows(displayId),
                    DesktopSelfTestTasks.WindowPresentation.of(displayId));
        }

        boolean presents(final TaskStackParser.Entry task) {
            return mWindows.maximized(task);
        }

        @Override
        public String toString() {
            return mCaptionless ? "captionless" + (mWindows.framesWindows() ? " framed" : "")
                    : mWindows.framesWindows() ? "title-bar framed" : "floating";
        }
    }

    private static boolean isMaximizedBounds(
            final TaskStackParser.Bounds bounds,
            final DesktopSelfTestGeometry geometry) {
        if (bounds == null) {
            return false;
        }
        final Rect workArea = geometry.workArea;
        final int tolerance = geometry.placementAlignmentTolerance();
        return bounds.left <= workArea.left + tolerance
                && bounds.top <= workArea.top + tolerance
                && bounds.right >= workArea.right - tolerance
                && bounds.bottom >= workArea.bottom - tolerance;
    }

    private static void runFullscreenAltTabTests(
            final Context context,
            final DesktopSelfTestResult result,
            final int displayId,
            final DisplayCaptureSource captureSource,
            final int firstTaskId,
            final String firstToken,
            final int secondTaskId,
            final String secondToken,
            final DesktopSelfTestGeometry geometry) {
        final String preparationCode = "FULLSCREEN-ALT-TAB-001";
        if (check(result, preparationCode, "Prepare two fullscreen windows",
                () -> prepareFullscreenPair(displayId, firstTaskId, secondTaskId, geometry)) == null) {
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    "FULLSCREEN-ALT-TAB-002",
                    "Switch between two fullscreen windows",
                    "fullscreen pair preparation failed");
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    "FULLSCREEN-ALT-TAB-003",
                    "Switch back between two fullscreen windows",
                    "fullscreen pair preparation failed");
            return;
        }
        check(result,
                "FULLSCREEN-ALT-TAB-002",
                "Switch between two fullscreen windows",
                () -> focusFullscreenPairThroughAltTab(
                        context,
                        displayId,
                        captureSource,
                        geometry,
                        firstTaskId,
                        firstToken,
                        secondTaskId,
                        "2"));
        check(result,
                "FULLSCREEN-ALT-TAB-003",
                "Switch back between two fullscreen windows",
                () -> focusFullscreenPairThroughAltTab(
                        context,
                        displayId,
                        captureSource,
                        geometry,
                        secondTaskId,
                        secondToken,
                        firstTaskId,
                        "3"));
        runFullscreenTaskbarConcealmentTests(
                result, displayId, firstTaskId, secondTaskId);
        runFullscreenTaskAreaLifecycleTests(
                context,
                result,
                displayId,
                captureSource,
                firstTaskId,
                firstToken,
                secondTaskId,
                secondToken,
                geometry);
    }

    private static void runFullscreenTaskbarConcealmentTests(
            final DesktopSelfTestResult result,
            final int displayId,
            final int firstTaskId,
            final int secondTaskId) {
        check(result,
                "FULLSCREEN-TASKBAR-002",
                "Conceal the active fullscreen task behind its peer",
                () -> {
                    toggleTaskbarTaskThroughDesktop(displayId, secondTaskId);
                    waitForFrontTask(displayId, firstTaskId);
                    waitForTaskInputFocus(displayId, firstTaskId);
                    return inspectFullscreenPair(
                            displayId, firstTaskId, secondTaskId);
                });
        check(result,
                "FULLSCREEN-TASKBAR-003",
                "Conceal the remaining fullscreen task to the desktop",
                () -> {
                    toggleTaskbarTaskThroughDesktop(displayId, firstTaskId);
                    final DesktopSessionSnapshot session =
                            DesktopRuntimeBridge.getSessionSnapshot(displayId);
                    if (session.activeWorkspaceDisplayId() != displayId
                            || session.hostTaskId() < 0) {
                        throw new IOException("desktop host is unavailable");
                    }
                    final String desktop =
                            DesktopSelfTestTasks.waitForDesktopHostAboveTasks(
                                    displayId,
                                    session.hostTaskId(),
                                    firstTaskId,
                                    secondTaskId);
                    waitForTaskInputFocus(
                            displayId, session.hostTaskId());
                    inspectFullscreenModes(
                            displayId,
                            firstTaskId,
                            secondTaskId,
                            "after taskbar concealment");
                    return desktop + ", concealed="
                            + firstTaskId + ',' + secondTaskId;
                });
        check(result,
                "FULLSCREEN-TASKBAR-004",
                "Restore a concealed fullscreen task explicitly",
                () -> {
                    focusTaskThroughDesktop(displayId, secondTaskId);
                    waitForFrontTask(displayId, secondTaskId);
                    waitForTaskInputFocus(displayId, secondTaskId);
                    return inspectFullscreenPair(
                            displayId, secondTaskId, firstTaskId);
                });
    }

    static void runMixedFullscreenFreeformTest(
            final Context context,
            final DesktopSelfTestResult result,
            final int displayId,
            final DisplayCaptureSource captureSource,
            final DesktopSelfTestGeometry geometry) throws DesktopSelfTestSteps.AbortSelfTest {
        final String code = "FULLSCREEN-MIXED-001";
        final String observed = check(result, code, "Activate selected fullscreen above covering freeform", () -> {
            DesktopSelfTestHostObserver.stage(
                    "FULLSCREEN-MIXED-001-LAUNCH-FREEFORM");
            final MixedFreeformFixture fixture = launchMixedFreeformFixture(
                    context,
                    displayId,
                    geometry.primaryWindow(),
                    DesktopSelfTestFixtureAppearance.TRANSITION);
            DesktopSelfTestRunState.checkpoint();
            DesktopSelfTestHostObserver.stage(
                    "FULLSCREEN-MIXED-001-LAUNCH-FIRST");
            final MixedFreeformFixture first = launchMixedFreeformFixture(
                    context,
                    displayId,
                    geometry.captionControlsWindow(false),
                    DesktopSelfTestFixtureAppearance.PRIMARY);
            DesktopSelfTestRunState.checkpoint();
            DesktopSelfTestHostObserver.stage(
                    "FULLSCREEN-MIXED-001-LAUNCH-SECOND");
            final MixedFreeformFixture second = launchMixedFreeformFixture(
                    context,
                    displayId,
                    geometry.captionControlsWindow(true),
                    DesktopSelfTestFixtureAppearance.SECONDARY);
            if (fixture.taskId == first.taskId
                    || fixture.taskId == second.taskId
                    || first.taskId == second.taskId) {
                throw new IOException("Android reused a mixed-stack task");
            }
            DesktopSelfTestHostObserver.stage(
                    "FULLSCREEN-MIXED-001-PREPARE");
            prepareFullscreenPair(
                    displayId, first.taskId, second.taskId, geometry);

            DesktopSelfTestRunState.checkpoint();
            DesktopSelfTestHostObserver.stage(
                    "FULLSCREEN-MIXED-001-SWITCH");
            // Keep Alt held while selecting the freeform task from the live
            // task switcher order. Only the final selection is committed.
            final String freeformFocus = focusFieldThroughAltTabSelection(
                    context,
                    displayId,
                    fixture.taskId,
                    fixture.token,
                    "5");
            inspectFullscreenModes(
                    displayId,
                    second.taskId,
                    first.taskId,
                    "behind freeform after Alt+Tab");
            waitForFreeformState(displayId, fixture, true);
            waitForTaskbarVisibility(displayId, true);

            final int freeformSampleX = fixture.bounds.left + Math.min(
                    24, Math.max(1, fixture.bounds.width() / 8));
            final int freeformSampleY = fixture.bounds.centerY();
            final int initialFreeformColor = awaitFixtureColor(
                    captureSource,
                    freeformSampleX,
                    freeformSampleY,
                    DesktopSelfTestFixtureAppearance.TRANSITION);

            final int sampleX = fixture.bounds.right
                    + Math.max(1,
                            (geometry.workArea.right - fixture.bounds.right)
                                    / 2);
            final int sampleY = geometry.workArea.centerY();
            final int initialBackgroundColor = awaitFixtureColor(
                    captureSource,
                    sampleX,
                    sampleY,
                    DesktopSelfTestFixtureAppearance.SECONDARY);

            DesktopSelfTestRunState.checkpoint();
            toggleTaskbarTaskThroughDesktop(displayId, first.taskId);
            waitForCoveredFreeformTopology(displayId, fixture);
            waitForFrontTask(displayId, first.taskId);
            waitForTaskInputFocus(displayId, first.taskId);
            waitForTaskbarVisibility(displayId, false);
            inspectFullscreenModes(
                    displayId,
                    first.taskId,
                    second.taskId,
                    "after selecting the older fullscreen task");
            final int firstBackgroundColor = awaitFixtureColor(
                    captureSource,
                    sampleX,
                    sampleY,
                    DesktopSelfTestFixtureAppearance.PRIMARY);
            final int firstForegroundColor = awaitFixtureColor(
                    captureSource,
                    freeformSampleX,
                    freeformSampleY,
                    DesktopSelfTestFixtureAppearance.PRIMARY);
            final int concealedTaskbarColor =
                    awaitFullscreenColorInPanelAreas(
                            displayId,
                            captureSource,
                            DesktopSelfTestFixtureAppearance.PRIMARY);

            DesktopSelfTestRunState.checkpoint();
            focusTaskThroughDesktop(displayId, second.taskId);
            waitForCoveredFreeformTopology(displayId, fixture);
            waitForFrontTask(displayId, second.taskId);
            waitForTaskInputFocus(displayId, second.taskId);
            waitForTaskbarVisibility(displayId, false);
            inspectFullscreenModes(
                    displayId,
                    second.taskId,
                    first.taskId,
                    "after selecting the newer fullscreen task");
            final int secondBackgroundColor = awaitFixtureColor(
                    captureSource,
                    sampleX,
                    sampleY,
                    DesktopSelfTestFixtureAppearance.SECONDARY);
            final int secondForegroundColor = awaitFixtureColor(
                    captureSource,
                    freeformSampleX,
                    freeformSampleY,
                    DesktopSelfTestFixtureAppearance.SECONDARY);

            DesktopSelfTestRunState.checkpoint();
            // Leave the formerly covered task focused and fullscreen before display removal.
            focusTaskThroughDesktop(displayId, fixture.taskId);
            waitForFrontTask(displayId, fixture.taskId);
            waitForTaskInputFocus(displayId, fixture.taskId);
            enterFullscreenThroughShortcut(displayId, fixture.taskId);
            return freeformFocus
                            + ", backgrounds="
                            + DesktopTransitionSurfaceProbe.formatColor(
                                    initialBackgroundColor)
                            + "/"
                            + DesktopTransitionSurfaceProbe.formatColor(
                                    firstBackgroundColor)
                            + "/"
                            + DesktopTransitionSurfaceProbe.formatColor(
                                    secondBackgroundColor)
                            + ", foregrounds="
                            + DesktopTransitionSurfaceProbe.formatColor(
                                    initialFreeformColor)
                            + "/"
                            + DesktopTransitionSurfaceProbe.formatColor(
                                    firstForegroundColor)
                            + "/"
                            + DesktopTransitionSurfaceProbe.formatColor(
                                    secondForegroundColor)
                            + ", concealed-taskbar-area="
                            + DesktopTransitionSurfaceProbe.formatColor(
                                    concealedTaskbarColor)
                            + ", fullscreen=" + second.taskId
                            + ", older=" + first.taskId
                            + ", freeform-on-fullscreen=occluded";
        });
        if (observed == null) {
            DesktopSelfTestSteps.require(result, "FULLSCREEN-MIXED-CLEANUP",
                    "Close fixtures after a failed mixed-window check", () -> {
                DesktopSelfTestCleanup.removeFixtureTasks();
                return "closed";
            });
        }
    }

    private static MixedFreeformFixture launchMixedFreeformFixture(
            final Context context,
            final int displayId,
            final Rect bounds,
            final DesktopSelfTestFixtureAppearance appearance)
            throws IOException {
        final String token = "mixed-"
                + Long.toHexString(System.nanoTime());
        final Intent intent = TaskDisplayAreaLaunchCommand
                .createSelfTestIntent(
                        displayId,
                        token,
                        false,
                        appearance);
        final DesktopTaskLaunchProbe.Observation launch =
                DesktopSelfTestTasks.launchWindowedAndObserve(
                        displayId, bounds, FIXTURE_CLASS, intent);
        DesktopSelfTestFixtureState.awaitFirstFrame(
                context, token, displayId);
        final DesktopSelfTestTasks.WindowPresentation presentation =
                DesktopSelfTestTasks.WindowPresentation.of(displayId);
        waitForTask(
                displayId,
                FIXTURE_CLASS,
                task -> task.taskId == launch.taskId
                        && task.visible
                        && presentation.floating(task)
                        && DesktopSelfTestGeometry.matches(
                                task.bounds, bounds));
        return new MixedFreeformFixture(launch.taskId, token, bounds);
    }

    private static void waitForFreeformState(
            final int displayId,
            final MixedFreeformFixture fixture,
            final boolean visible) throws IOException {
        final DesktopSelfTestTasks.WindowPresentation presentation =
                DesktopSelfTestTasks.WindowPresentation.of(displayId);
        waitForTask(
                displayId,
                FIXTURE_CLASS,
                task -> task.taskId == fixture.taskId
                        && task.visible == visible
                        && presentation.floating(task)
                        && DesktopSelfTestGeometry.matches(
                                task.bounds, fixture.bounds));
    }

    private static void waitForCoveredFreeformTopology(
            final int displayId,
            final MixedFreeformFixture fixture) throws IOException {
        // A fullscreen plane can visually cover a freeform root in a sibling
        // task display area while TaskInfo continues to report both roots as
        // visible. Preserve the freeform topology here; the color assertions
        // below verify that the selected fullscreen surface really occludes it.
        final DesktopSelfTestTasks.WindowPresentation presentation =
                DesktopSelfTestTasks.WindowPresentation.of(displayId);
        waitForTask(
                displayId,
                FIXTURE_CLASS,
                task -> task.taskId == fixture.taskId
                        && presentation.floating(task)
                        && DesktopSelfTestGeometry.matches(
                                task.bounds, fixture.bounds));
    }

    static int awaitFixtureColor(
            final DisplayCaptureSource captureSource,
            final int x,
            final int y,
            final DesktopSelfTestFixtureAppearance fixture) throws IOException {
        return awaitDisplayColor(captureSource, x, y,
                fixture.color(), fixture::matchesRenderedColor);
    }

    private static int awaitDisplayColor(
            final DisplayCaptureSource captureSource,
            final int x,
            final int y,
            final int expectedColor,
            final java.util.function.IntPredicate matches) throws IOException {
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        int actualColor = 0;
        do {
            DesktopSelfTestRunState.checkpoint();
            actualColor = ShellAccess.captureDisplayPixel(captureSource, x, y);
            if (matches.test(actualColor)) {
                return actualColor;
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("display color did not match: expected="
                + DesktopTransitionSurfaceProbe.formatColor(expectedColor)
                + ", actual="
                + DesktopTransitionSurfaceProbe.formatColor(actualColor)
                + ", sample=" + x + "," + y);
    }

    static String verifyConcealedTaskbarSurface(
            final int displayId,
            final DisplayCaptureSource captureSource,
            final DesktopSelfTestFixtureAppearance fixture) throws IOException {
        waitForTaskbarVisibility(displayId, false);
        final int color = awaitFullscreenColorInPanelAreas(
                displayId, captureSource, fixture);
        return "chrome=concealed, color="
                + DesktopTransitionSurfaceProbe.formatColor(color);
    }

    private static int awaitFullscreenColorInPanelAreas(
            final int displayId,
            final DisplayCaptureSource captureSource,
            final DesktopSelfTestFixtureAppearance fixture) throws IOException {
        final long deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MILLIS;
        String detail = "panel bounds unavailable";
        do {
            DesktopSelfTestRunState.checkpoint();
            final DesktopUiSnapshot ui = DesktopRuntimeBridge.getAutomationUiSnapshot(displayId);
            final DesktopViewport viewport = DesktopRuntimeBridge.getDesktopViewport(displayId);
            final Rect workArea = DesktopRuntimeBridge.getDesktopWorkAreaBounds(displayId);
            if (ui != null && ui.available && ui.displayId == displayId && viewport != null && workArea != null) {
                detail = DesktopSelfTestShellProbe.mismatch(viewport, workArea, ui);
                if (detail == null) {
                    final var points = DesktopSelfTestShellProbe.concealedSamples(
                            DesktopSelfTestShellProbe.panels(ui), viewport.contentGeometry());
                    final int[] colors = ShellAccess.captureDisplayPixels(captureSource,
                            points.stream().mapToInt(DesktopSelfTestShellProbe.Point::x).toArray(),
                            points.stream().mapToInt(DesktopSelfTestShellProbe.Point::y).toArray());
                    boolean matched = colors.length == points.size();
                    detail = "capture sample count differs";
                    for (int i = 0; i < colors.length && i < points.size(); i++) {
                        if (!fixture.matchesRenderedColor(colors[i])) {
                            matched = false;
                            detail = "sample=" + points.get(i) + ", color="
                                    + DesktopTransitionSurfaceProbe.formatColor(colors[i]);
                            break;
                        }
                    }
                    if (matched) return colors[0];
                }
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.DISPLAY_STATE, POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("fullscreen did not cover all shell panels: " + detail);
    }

    private static void waitForTaskbarVisibility(
            final int displayId,
            final boolean expectedVisible) throws IOException {
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        boolean actualVisible = false;
        do {
            actualVisible = DesktopRuntimeBridge.isTaskbarVisibleOnDisplay(
                    displayId);
            if (actualVisible == expectedVisible) {
                return;
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("taskbar visibility did not match: expected="
                + expectedVisible + ", actual=" + actualVisible);
    }

    private static String waitForRenderedTaskbar(
            final int displayId,
            final DisplayCaptureSource captureSource) throws IOException {
        waitForTaskbarVisibility(displayId, true);
        return awaitRenderedPanel(displayId, captureSource, false);
    }

    private static String awaitRenderedPanel(int displayId, DisplayCaptureSource source, boolean popup) throws IOException {
        long deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MILLIS;
        String detail = "content reference unavailable";
        do {
            DesktopSelfTestRunState.checkpoint();
            var reference = DesktopRuntimeBridge.getPanelRenderReference(displayId, popup);
            if (reference.size() >= 8) {
                int[] x = reference.stream().mapToInt(PanelPixelReference.Point::x).toArray();
                int[] y = reference.stream().mapToInt(PanelPixelReference.Point::y).toArray();
                int[] actual = ShellAccess.captureDisplayPixels(source, x, y);
                if (PanelPixelReference.matches(reference, actual)) return "rendered-content-pixels=" + reference.size();
                for (int i = 0; i < actual.length; i++) {
                    var expected = reference.get(i);
                    if (!PanelPixelReference.matches(expected.color(), actual[i], 12)) {
                        detail = "sample=" + expected.x() + "," + expected.y() + ", expected="
                                + DesktopTransitionSurfaceProbe.formatColor(expected.color()) + ", actual="
                                + DesktopTransitionSurfaceProbe.formatColor(actual[i]);
                        break;
                    }
                }
            } else detail = "opaque content witnesses=" + reference.size();
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.DISPLAY_STATE, POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException((popup ? "panel" : "taskbar") + " was not rendered before input: " + detail);
    }

    private static void runFullscreenTaskAreaLifecycleTests(
            final Context context,
            final DesktopSelfTestResult result,
            final int displayId,
            final DisplayCaptureSource captureSource,
            final int firstTaskId,
            final String firstToken,
            final int secondTaskId,
            final String secondToken,
            final DesktopSelfTestGeometry geometry) {
        final String restoreCode = "FULLSCREEN-LIFECYCLE-001";
        if (check(result, restoreCode, "Restore one task without changing its fullscreen peer", () -> {
            inspectFullscreenPair(displayId, secondTaskId, firstTaskId);
            if (!MagicDeskRuntime.handleActiveTaskShortcut(
                    DesktopWindowAction.RESTORE)) {
                throw new IOException(
                        "MagicDesk fullscreen restore is unavailable");
            }
            final DesktopSelfTestTasks.WindowPresentation presentation =
                    DesktopSelfTestTasks.WindowPresentation.of(displayId);
            final TaskStackParser.Entry restored = waitForTask(
                    displayId,
                    FIXTURE_CLASS,
                    task -> task.taskId == secondTaskId
                            && presentation.floating(task)
                            && task.bounds != null
                            && !task.bounds.isEmpty());
            final TaskStackParser.Entry peer = waitForTask(
                    displayId,
                    FIXTURE_CLASS,
                    task -> task.taskId == firstTaskId
                            && "fullscreen".equals(task.windowingMode));
            return "restored=" + secondTaskId + "/floating/"
                    + DesktopSelfTestGeometry.format(restored.bounds)
                    + ", peer=" + peer.taskId + "/fullscreen";
        }) == null) {
            addSkippedFullscreenLifecycleResults(
                    result, "fullscreen restore failed");
            return;
        }

        final String closeCode = "FULLSCREEN-LIFECYCLE-002";
        if (check(result, closeCode, "Close the active task inside a fullscreen task area", () -> {
            enterFullscreenThroughShortcut(displayId, secondTaskId);
            focusFullscreenPairThroughAltTab(
                    context,
                    displayId,
                    captureSource,
                    geometry,
                    firstTaskId,
                    firstToken,
                    secondTaskId,
                    "4");
            if (!MagicDeskRuntime.handleActiveTaskShortcut(
                    DesktopWindowAction.CLOSE)) {
                throw new IOException(
                        "MagicDesk fullscreen close is unavailable");
            }
            waitForTaskAbsent(firstTaskId);
            return "closed=" + firstTaskId;
        }) == null) {
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    "FULLSCREEN-LIFECYCLE-003",
                    "Keep the surviving fullscreen task focused",
                    "fullscreen close failed");
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    "FULLSCREEN-LIFECYCLE-004",
                    "Return to the desktop after system Back",
                    "fullscreen close failed");
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    "FULLSCREEN-LIFECYCLE-005",
                    "Launch a fullscreen task directly",
                    "fullscreen close failed");
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    "FULLSCREEN-LIFECYCLE-006",
                    "Return from a directly launched fullscreen task",
                    "fullscreen close failed");
            return;
        }

        check(result,
                "FULLSCREEN-LIFECYCLE-003",
                "Keep the surviving fullscreen task focused",
                () -> {
                    waitForFrontTask(displayId, secondTaskId);
                    waitForTaskInputFocus(displayId, secondTaskId);
                    typeAndVerifyText(
                            context,
                            displayId,
                            secondTaskId,
                            secondToken,
                            "5");
                    final TaskStackParser.Entry survivor = waitForTask(
                            displayId,
                            FIXTURE_CLASS,
                            task -> task.taskId == secondTaskId
                                    && "fullscreen".equals(
                                            task.windowingMode));
                    return "task=" + survivor.taskId
                            + "/fullscreen/visible";
                });
        check(result,
                "FULLSCREEN-LIFECYCLE-004",
                "Return to the desktop after system Back",
                () -> finishFullscreenTaskThroughSystemBack(
                        displayId, secondTaskId));
        runDirectFullscreenBackTest(result, displayId);
    }

    private static void addSkippedFullscreenLifecycleResults(
            final DesktopSelfTestResult result,
            final String reason) {
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "FULLSCREEN-LIFECYCLE-002",
                "Close the active task inside a fullscreen task area",
                reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "FULLSCREEN-LIFECYCLE-003",
                "Keep the surviving fullscreen task focused",
                reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "FULLSCREEN-LIFECYCLE-004",
                "Return to the desktop after system Back",
                reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "FULLSCREEN-LIFECYCLE-005",
                "Launch a fullscreen task directly",
                reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "FULLSCREEN-LIFECYCLE-006",
                "Return from a directly launched fullscreen task",
                reason);
    }

    private static void runDirectFullscreenBackTest(
            final DesktopSelfTestResult result,
            final int displayId) {
        final String launchCode = "FULLSCREEN-LIFECYCLE-005";
        final Integer taskId = check(result, launchCode, "Launch a fullscreen task directly", () -> {
            final String token = "direct-fullscreen-"
                    + Long.toHexString(System.nanoTime());
            final Intent intent = TaskDisplayAreaLaunchCommand
                    .createSelfTestIntent(
                            displayId,
                            token,
                            false,
                            DesktopSelfTestFixtureAppearance.TRANSITION);
            final int launchedId = MagicDeskRuntime.launchFullscreenTask(
                    displayId, intent, DesktopTaskDensity.INHERIT);
            waitForTask(
                    displayId,
                    FIXTURE_CLASS,
                    task -> task.taskId == launchedId
                            && task.visible
                            && "fullscreen".equals(task.windowingMode));
            waitForFrontTask(displayId, launchedId);
            return launchedId;
        }, id -> "task=" + id + "/fullscreen/visible");
        if (taskId == null) {
            result.add(DesktopSelfTestResult.State.NOT_TESTED,
                    "FULLSCREEN-LIFECYCLE-006",
                    "Return from a directly launched fullscreen task",
                    "direct fullscreen launch failed");
            return;
        }
        check(result,
                "FULLSCREEN-LIFECYCLE-006",
                "Return from a directly launched fullscreen task",
                () -> finishFullscreenTaskThroughSystemBack(
                        displayId, taskId));
    }

    private static String finishFullscreenTaskThroughSystemBack(
            final int displayId,
            final int taskId) throws IOException {
        final DesktopSessionSnapshot session =
                DesktopRuntimeBridge.getSessionSnapshot(displayId);
        if (session.activeWorkspaceDisplayId() != displayId
                || session.hostTaskId() < 0) {
            throw new IOException("desktop host is unavailable");
        }
        final int hostTaskId = session.hostTaskId();
        DesktopSelfTestTasks.sendSystemBack(displayId);
        waitForTaskAbsent(taskId);
        return "closed=" + taskId + ", "
                + DesktopSelfTestTasks.waitForReadyDesktopHost(
                        displayId, hostTaskId);
    }

    private static String prepareFullscreenPair(
            final int displayId,
            final int firstTaskId,
            final int secondTaskId,
            final DesktopSelfTestGeometry geometry) throws IOException {
        // Earlier phases intentionally leave both tasks maximized. Establish
        // a normal freeform baseline before Win+Up exercises true fullscreen.
        setWindowedBounds(
                displayId,
                firstTaskId,
                geometry.captionControlsWindow(false));
        setWindowedBounds(
                displayId,
                secondTaskId,
                geometry.captionControlsWindow(true));
        // Restoring a captionless maximized window changes its mode, so
        // entering fullscreen is a separate transition of its own.
        DesktopSelfTestHostObserver.stage("FULLSCREEN-ALT-TAB-001-ENTER");
        enterFullscreenThroughShortcut(displayId, firstTaskId);
        enterFullscreenThroughShortcut(displayId, secondTaskId);
        waitForFrontTask(displayId, secondTaskId);
        waitForTaskInputFocus(displayId, secondTaskId);
        return inspectFullscreenPair(
                displayId, secondTaskId, firstTaskId);
    }

    static void setWindowedBounds(
            final int displayId,
            final int taskId,
            final Rect bounds) throws IOException {
        // A window filling the work area drops Android's caption while the
        // title strip hosts window controls.
        final DesktopSelfTestTasks.WindowPresentation presentation =
                DesktopSelfTestTasks.WindowPresentation.of(displayId);
        try {
            awaitDesktopAction("desktop task resize", callback ->
                    MagicDeskRuntime.setWindowBounds(displayId, taskId, bounds, callback));
            waitForTask(
                    displayId,
                    FIXTURE_CLASS,
                    task -> task.taskId == taskId
                            && presentation.presents(task)
                            && DesktopSelfTestGeometry.matches(
                                    task.bounds, bounds));
            waitForWmShellTransitionsIdle();
            waitForTask(
                    displayId,
                    FIXTURE_CLASS,
                    task -> task.taskId == taskId
                            && presentation.presents(task)
                            && DesktopSelfTestGeometry.matches(
                                    task.bounds, bounds));
        } catch (IOException error) {
            throw new IOException("could not establish windowed bounds for task "
                    + taskId + ": " + usefulMessage(error), error);
        }
    }

    static void enterFullscreenThroughShortcut(
            final int displayId,
            final int taskId) throws IOException {
        focusTaskThroughDesktop(displayId, taskId);
        final DesktopSelfTestTasks.WindowPresentation presentation =
                DesktopSelfTestTasks.WindowPresentation.of(displayId);
        waitForTask(
                displayId,
                FIXTURE_CLASS,
                entry -> entry.taskId == taskId
                        && entry.visible
                        && presentation.presents(entry));
        waitForFrontTask(displayId, taskId);
        waitForTaskInputFocus(displayId, taskId);
        if (!MagicDeskRuntime.handleActiveTaskShortcut(
                DesktopWindowAction.FULLSCREEN)) {
            throw new IOException(
                    "MagicDesk fullscreen shortcut is unavailable");
        }
        try {
            waitForTask(
                    displayId,
                    FIXTURE_CLASS,
                    entry -> entry.taskId == taskId
                            && "fullscreen".equals(entry.windowingMode));
        } catch (IOException error) {
            throw new IOException("task=" + taskId
                    + " did not enter fullscreen through MagicDesk Win+Up");
        }
    }

    private static String concealFullscreenBehindWorkspace(
            final Context context,
            final int displayId,
            final int fullscreenTaskId,
            final int windowedTaskId,
            final String windowedToken) throws IOException {
        final TaskRepository.Snapshot snapshot =
                TaskRepository.loadNow(displayId);
        final TaskRepository.TaskEntry activeFullscreen =
                DesktopShellActivity.findTask(snapshot, fullscreenTaskId);
        if (activeFullscreen == null
                || !activeFullscreen.active
                || !activeFullscreen.isFullscreen()) {
            throw new IOException(
                    "taskbar fullscreen task is not active: task="
                            + fullscreenTaskId);
        }
        final DesktopSelfTestTaskHierarchy.Snapshot before =
                DesktopSelfTestTaskHierarchy.inspect(
                        displayId, fullscreenTaskId);
        toggleTaskbarTaskThroughDesktop(displayId, fullscreenTaskId);

        waitForFrontTask(displayId, windowedTaskId);
        waitForTaskInputFocus(displayId, windowedTaskId);
        DesktopSelfTestFixtureState.clearText(context);
        typeAndVerifyText(
                context,
                displayId,
                windowedTaskId,
                windowedToken,
                "4");
        final DesktopSelfTestTaskHierarchy.Snapshot demoted =
                DesktopSelfTestTasks.waitForStableFullscreenTask(
                        displayId,
                        fullscreenTaskId,
                        before.featureId);
        final DesktopSelfTestTasks.WindowPresentation presentation =
                DesktopSelfTestTasks.WindowPresentation.of(displayId);
        final TaskStackParser.Entry workspace = waitForTask(
                displayId,
                FIXTURE_CLASS,
                task -> task.taskId == windowedTaskId
                        && task.visible
                        && presentation.presents(task));
        return "demoted=" + demoted.taskId + "/fullscreen/feature="
                + demoted.featureId
                + "/plane-local-focus=" + demoted.focused
                + ", workspace=" + workspace.taskId + "/"
                + workspace.windowingMode;
    }

    private static void runFullscreenTaskbarTest(
            final Context context,
            final DesktopSelfTestResult result,
            final int displayId,
            final int fullscreenTaskId,
            final int windowedTaskId,
            final String windowedToken) {
        check(result,
                "FULLSCREEN-TASKBAR-001",
                "Conceal fullscreen behind the saved window workspace",
                () -> {
                    final DesktopSelfTestTasks.WindowPresentation presentation =
                            DesktopSelfTestTasks.WindowPresentation.of(displayId);
                    final TaskStackParser.Entry initial = waitForTask(
                            displayId,
                            FIXTURE_CLASS,
                            task -> task.taskId == fullscreenTaskId
                                    && task.visible
                                    && presentation.presents(task));
                    final Rect restoreBounds =
                            DesktopSelfTestGeometry.toRect(initial.bounds);
                    final int restoreFeatureId =
                            DesktopSelfTestTaskHierarchy.inspect(
                                    displayId,
                                    fullscreenTaskId).featureId;
                    try {
                        enterFullscreenThroughShortcut(
                                displayId, fullscreenTaskId);
                        DesktopSelfTestHostObserver.stage(
                                "FULLSCREEN-TASKBAR-001-CONCEAL");
                        return concealFullscreenBehindWorkspace(
                                context,
                                displayId,
                                fullscreenTaskId,
                                windowedTaskId,
                                windowedToken);
                    } finally {
                        // Leave the pair in the windowed baseline consumed
                        // by the following maximize/fullscreen tests.
                        DesktopSelfTestHostObserver.stage(
                                "FULLSCREEN-TASKBAR-001-RESTORE");
                        restoreFullscreenTaskThroughDesktop(
                                displayId, fullscreenTaskId);
                        waitForRestoredTask(
                                displayId,
                                fullscreenTaskId,
                                restoreBounds,
                                restoreFeatureId);
                    }
                });
    }

    private static void waitForRestoredTask(
            final int displayId,
            final int taskId,
            final Rect expectedBounds,
            final int expectedFeatureId) throws IOException {
        final DesktopSelfTestTasks.WindowPresentation presentation =
                DesktopSelfTestTasks.WindowPresentation.of(displayId);
        final TaskStackParser.Entry restored = waitForTask(
                displayId,
                FIXTURE_CLASS,
                entry -> entry.taskId == taskId
                        && presentation.presents(entry)
                        && (expectedBounds == null
                                || DesktopSelfTestGeometry.matches(
                                        entry.bounds, expectedBounds)));
        final int expectedMode = presentation.windowingMode(
                DesktopSelfTestGeometry.toRect(restored.bounds));
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        DesktopSelfTestTaskHierarchy.Snapshot hierarchy = null;
        do {
            hierarchy = DesktopSelfTestTaskHierarchy.inspect(
                    displayId, taskId);
            if (hierarchy.windowingMode == expectedMode
                    && hierarchy.featureId == expectedFeatureId
                    && hierarchy.visible
                    && hierarchy.focused) {
                return;
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("restored task hierarchy did not settle: task="
                + taskId + ", expected-feature=" + expectedFeatureId
                + ", observed=" + hierarchy);
    }

    static void restoreFullscreenTaskThroughDesktop(
            final int displayId,
            final int taskId) throws IOException {
        final TaskRepository.Snapshot snapshot =
                TaskRepository.loadNow(displayId);
        final TaskRepository.TaskEntry task =
                DesktopShellActivity.findTask(snapshot, taskId);
        if (task == null) {
            throw new IOException("fullscreen task is unavailable: " + taskId);
        }
        if (task.isDesktopWindow()) {
            return;
        }
        if (!task.isFullscreen()) {
            throw new IOException("unexpected task mode during restore: "
                    + task.windowingMode);
        }
        final DesktopSelfTestTasks.WindowPresentation presentation =
                DesktopSelfTestTasks.WindowPresentation.of(displayId);
        if (!MagicDeskRuntime.arrangeTask(
                displayId,                 taskId, DesktopWindowAction.RESTORE)) {
            throw new IOException(
                    "MagicDesk fullscreen restore is unavailable");
        }
        waitForTask(
                displayId,
                FIXTURE_CLASS,
                entry -> entry.taskId == taskId
                        && presentation.presents(entry));
    }

    private static void commitTaskFocusThroughDesktop(
            final int displayId,
            final int taskId) throws IOException {
        awaitDesktopAction("desktop task focus", callback ->
                MagicDeskRuntime.focusDesktopTask(displayId, taskId, callback));
    }

    static void showDesktopThroughRuntime(
            final int displayId,
            final int hostTaskId) throws IOException {
        awaitDesktopAction("desktop presentation", callback ->
                MagicDeskRuntime.showDesktop(displayId, hostTaskId, callback));
    }

    private static void awaitDesktopAction(
            final String operation,
            final Consumer<TaskRepository.ActionCallback> submit) throws IOException {
        final CountDownLatch complete = new CountDownLatch(1);
        final AtomicBoolean success = new AtomicBoolean();
        final StringBuilder message = new StringBuilder();
        submit.accept(action -> {
            success.set(action.success);
            message.append(action.message);
            complete.countDown();
        });
        try {
            // EVENT_WAIT: the runtime action callback reports completion; expiry fails this step.
            EventDrivenWaits.noteFrameworkWait(EventDrivenWaits.Reason.WINDOW_TRANSITION_COMMIT);
            if (!complete.await(
                    STEP_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                throw new IOException(operation + " timed out");
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException(operation + " interrupted", error);
        }
        if (!success.get()) {
            throw new IOException(
                    operation + " failed: " + message);
        }
    }

    private static void toggleTaskbarTaskThroughDesktop(
            final int displayId,
            final int taskId) throws IOException {
        awaitDesktopAction("taskbar task toggle", callback ->
                MagicDeskRuntime.toggleTaskbarTask(displayId, taskId, callback));
    }

    private static String focusFullscreenPairThroughAltTab(
            final Context context,
            final int displayId,
            final DisplayCaptureSource captureSource,
            final DesktopSelfTestGeometry geometry,
            final int targetTaskId,
            final String targetToken,
            final int otherTaskId,
            final String digit) throws IOException {
        DesktopSelfTestFixtureState.clearText(context);
        final int panelGeneration =
                DesktopSelfTestHostObserver.altTabPanelGeneration();
        if (!DesktopRuntimeBridge.advanceAltTab(displayId, false)) {
            throw new IOException("desktop Alt+Tab is unavailable");
        }
        waitForAltTabPanel(displayId, panelGeneration);
        final String panel;
        try {
            // A created panel can still be behind the fullscreen application.
            // Check the rendered surface before releasing the Alt+Tab selection.
            panel = verifyRenderedAltTabPanel(displayId, captureSource);
            inspectFullscreenModes(
                    displayId, targetTaskId, otherTaskId, "while Alt+Tab is open");
        } catch (IOException error) {
            DesktopRuntimeBridge.cancelAltTab(displayId);
            throw error;
        }
        if (!DesktopRuntimeBridge.finishAltTab(displayId)) {
            DesktopRuntimeBridge.cancelAltTab(displayId);
            throw new IOException("desktop Alt+Tab completion is unavailable");
        }
        final String focus;
        try {
            waitForFrontTask(displayId, targetTaskId);
            typeAndVerifyText(
                    context, displayId, targetTaskId, targetToken, digit);
            focus = "task=" + targetTaskId + ", token=" + targetToken;
        } catch (IOException error) {
            DesktopRuntimeBridge.cancelAltTab(displayId);
            throw error;
        }
        return panel + ", " + focus + ", " + inspectFullscreenPair(
                displayId, targetTaskId, otherTaskId);
    }

    private static String verifyRenderedAltTabPanel(
            final int displayId,
            final DisplayCaptureSource captureSource) throws IOException {
        final DesktopUiSnapshot ui =
                DesktopRuntimeBridge.getAutomationUiSnapshot(displayId);
        if (ui == null || !ui.available || !ui.popupVisible
                || ui.popupBounds.isEmpty()) {
            throw new IOException("Alt+Tab panel bounds are unavailable");
        }
        return "panel-rendered-before-commit: " + awaitRenderedPanel(displayId, captureSource, true);
    }

    private static void waitForAltTabPanel(
            final int displayId,
            final int previousGeneration) throws IOException {
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        do {
            if (DesktopSelfTestHostObserver.altTabPanelGeneration()
                    > previousGeneration) {
                return;
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        DesktopRuntimeBridge.cancelAltTab(displayId);
        throw new IOException("Alt+Tab panel did not become visible");
    }

    private static void inspectFullscreenModes(
            final int displayId,
            final int targetTaskId,
            final int otherTaskId,
            final String stage) throws IOException {
        TaskStackParser.Entry target = null;
        TaskStackParser.Entry other = null;
        for (final TaskStackParser.Entry task : DesktopSelfTestTasks.readStack()) {
            if (task.displayId != displayId) {
                continue;
            }
            if (task.taskId == targetTaskId) {
                target = task;
            } else if (task.taskId == otherTaskId) {
                other = task;
            }
        }
        if (target == null || other == null
                || !"fullscreen".equals(target.windowingMode)
                || !"fullscreen".equals(other.windowingMode)) {
            throw new IOException("fullscreen modes changed " + stage
                    + ": target="
                    + (target == null ? "missing" : target.windowingMode)
                    + ", other="
                    + (other == null ? "missing" : other.windowingMode));
        }
    }

    private static String inspectFullscreenPair(
            final int displayId,
            final int targetTaskId,
            final int otherTaskId) throws IOException {
        TaskStackParser.Entry target = null;
        TaskStackParser.Entry other = null;
        for (final TaskStackParser.Entry task : DesktopSelfTestTasks.readStack()) {
            if (task.displayId != displayId) {
                continue;
            }
            if (task.taskId == targetTaskId) {
                target = task;
            } else if (task.taskId == otherTaskId) {
                other = task;
            }
        }
        if (target == null || other == null) {
            throw new IOException("fullscreen task pair is incomplete");
        }
        if (!"fullscreen".equals(target.windowingMode)
                || !"fullscreen".equals(other.windowingMode)) {
            throw new IOException("fullscreen modes changed: target="
                    + target.windowingMode + ", other="
                    + other.windowingMode);
        }
        if (!target.visible) {
            throw new IOException("fullscreen target is not visible");
        }
        final DesktopSelfTestTaskHierarchy.Snapshot targetHierarchy =
                DesktopSelfTestTaskHierarchy.inspect(displayId, targetTaskId);
        final DesktopSelfTestTaskHierarchy.Snapshot otherHierarchy =
                DesktopSelfTestTaskHierarchy.inspect(displayId, otherTaskId);
        if (targetHierarchy.featureId == otherHierarchy.featureId) {
            throw new IOException("fullscreen tasks share plane feature="
                    + targetHierarchy.featureId);
        }
        return "target=" + targetTaskId + "/fullscreen/visible"
                + "/feature=" + targetHierarchy.featureId
                + ", other=" + otherTaskId + "/fullscreen/"
                + (other.visible ? "plane-visible" : "occluded")
                + "/feature=" + otherHierarchy.featureId;
    }

    private static void runNativeCaptionPlacementFocusTests(
            final Context context,
            final DesktopSelfTestResult result,
            final int displayId,
            final int firstTaskId,
            final String firstToken,
            final int secondTaskId,
            final String secondToken,
            final DesktopSelfTestGeometry geometry) {
        final boolean framesWindows;
        try {
            framesWindows = windowFrame(displayId) != null;
        } catch (IOException error) {
            skipNativeCaptionPlacement(result, usefulMessage(error));
            DesktopSelfTestFrameSuite.skipSnap(result, usefulMessage(error));
            return;
        }
        if (!prepareNativeCaptionPlacementTests(
                result, framesWindows, PlatformDrivers.current().diagnostics())) {
            if (framesWindows) {
                runFramePlacementFocusTests(context, result, displayId, firstTaskId,
                        firstToken, secondTaskId, secondToken, geometry);
            }
            return;
        }
        final TaskStackParser.Entry left = captionSnap(
                result,
                "NATIVE-SNAP-001",
                "Place first window left through native caption",
                displayId,
                firstTaskId,
                true,
                geometry);
        final TaskStackParser.Entry right = captionSnap(
                result,
                "NATIVE-SNAP-002",
                "Place second window right through native caption",
                displayId,
                secondTaskId,
                false,
                geometry);
        if (left == null || right == null) {
            skipNativeCaptionPlacementResults(
                    result, "native caption placement was unavailable");
            return;
        }
        final Rect leftBounds = DesktopSelfTestGeometry.toRect(left.bounds);
        final Rect rightBounds = DesktopSelfTestGeometry.toRect(right.bounds);
        check(result,
                "NATIVE-SNAP-003",
                "Verify native side-by-side placement",
                () -> inspectSideBySidePlacement(
                        displayId, leftBounds, rightBounds, geometry));
        check(result,
                "FOCUS-006",
                "Switch mouse focus after native caption placement",
                () -> focusFieldThroughMouse(
                        context,
                        displayId,
                        firstTaskId,
                        firstToken,
                        leftBounds, rightBounds, geometry, "6"));
        check(result,
                "FOCUS-007",
                "Restore focus after native caption placement",
                () -> focusFieldThroughDesktop(
                        context,
                        displayId,
                        secondTaskId,
                        secondToken,
                        "7"));
    }

    /**
     * Places the two windows side by side by dragging their frames' title bars to the edges of
     * the work area, as a user does, then moves text focus between them.
     */
    private static void runFramePlacementFocusTests(
            final Context context,
            final DesktopSelfTestResult result,
            final int displayId,
            final int firstTaskId,
            final String firstToken,
            final int secondTaskId,
            final String secondToken,
            final DesktopSelfTestGeometry geometry) {
        final Rect left = DesktopSelfTestFrameSuite.snap(result, "FRAME-SNAP-001",
                "Snap first window left by dragging its title bar",
                displayId, firstTaskId, true, geometry);
        final Rect right = DesktopSelfTestFrameSuite.snap(result, "FRAME-SNAP-002",
                "Snap second window right by dragging its title bar",
                displayId, secondTaskId, false, geometry);
        if (left == null || right == null) {
            final String reason = "title bar placement was unavailable";
            result.add(DesktopSelfTestResult.State.NOT_TESTED, "FRAME-SNAP-003",
                    FRAME_SIDE_BY_SIDE_LABEL, reason);
            result.add(DesktopSelfTestResult.State.NOT_TESTED, "FOCUS-006",
                    FRAME_FOCUS_MOUSE_LABEL, reason);
            result.add(DesktopSelfTestResult.State.NOT_TESTED, "FOCUS-007",
                    FRAME_FOCUS_DESKTOP_LABEL, reason);
            return;
        }
        check(result, "FRAME-SNAP-003", FRAME_SIDE_BY_SIDE_LABEL,
                () -> inspectSideBySidePlacement(displayId, left, right, geometry));
        check(result, "FOCUS-006", FRAME_FOCUS_MOUSE_LABEL,
                () -> focusFieldThroughMouse(
                        context, displayId, firstTaskId, firstToken, left, right, geometry, "6"));
        check(result, "FOCUS-007", FRAME_FOCUS_DESKTOP_LABEL,
                () -> focusFieldThroughDesktop(
                        context, displayId, secondTaskId, secondToken, "7"));
    }

    /**
     * Records the placement checks that do not run, and returns whether the native caption
     * placement checks run. Windows that Desktop frames have no native caption: their title bars
     * place them instead, in FRAME-SNAP-001 through 003. Windows under Android's caption have no
     * such title bar, and only a platform with a verified scenario places them through the caption.
     */
    static boolean prepareNativeCaptionPlacementTests(
            final DesktopSelfTestResult result,
            final boolean framesWindows,
            final PlatformDiagnostics diagnostics) {
        if (framesWindows) {
            skipNativeCaptionSnap(result, "Desktop frames its windows, which have no native"
                    + " caption; FRAME-SNAP-001 through 003 place them through their title bars");
            return false;
        }
        DesktopSelfTestFrameSuite.skipSnap(result,
                "Desktop does not frame windows; Android's caption has no title bar to drag");
        if (diagnostics.hasNativeCaptionSnapSelfTest()) {
            return true;
        }
        // Missing test coverage does not mean that the firmware lacks snap.
        skipNativeCaptionPlacement(result,
                "no verified native caption snap scenario for this platform");
        return false;
    }

    private static void skipNativeCaptionPlacement(
            final DesktopSelfTestResult result, final String reason) {
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "NATIVE-SNAP-001",
                "Place first window left through native caption", reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "NATIVE-SNAP-002",
                "Place second window right through native caption", reason);
        skipNativeCaptionPlacementResults(result, reason);
    }

    /** Records the native caption snap checks, but not the focus checks that follow them. */
    private static void skipNativeCaptionSnap(
            final DesktopSelfTestResult result, final String reason) {
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "NATIVE-SNAP-001",
                "Place first window left through native caption", reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "NATIVE-SNAP-002",
                "Place second window right through native caption", reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "NATIVE-SNAP-003",
                "Verify native side-by-side placement", reason);
    }

    private static void skipNativeCaptionPlacementResults(
            final DesktopSelfTestResult result, final String reason) {
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "NATIVE-SNAP-003",
                "Verify native side-by-side placement", reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "FOCUS-006",
                "Switch mouse focus after native caption placement", reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED,
                "FOCUS-007",
                "Restore focus after native caption placement", reason);
    }

    private static TaskStackParser.Entry captionSnap(
            final DesktopSelfTestResult result,
            final String code,
            final String label,
            final int displayId,
            final int taskId,
            final boolean left,
            final DesktopSelfTestGeometry geometry) {
        return check(result, code, label, () -> {
            TaskStackParser.Entry before = waitForTask(
                    displayId,
                    FIXTURE_CLASS,
                    task -> task.taskId == taskId
                            && "freeform".equals(task.windowingMode)
                            && task.visible);
            final Rect captionBounds = geometry.captionControlsWindow(!left);
            if (!DesktopSelfTestGeometry.matches(before.bounds, captionBounds)) {
                ShellAccess.resizeTaskBounds(displayId, taskId, captionBounds);
                before = waitForTask(
                        displayId,
                        FIXTURE_CLASS,
                        task -> task.taskId == taskId
                                && "freeform".equals(task.windowingMode)
                                && task.visible
                                && DesktopSelfTestGeometry.matches(
                                        task.bounds, captionBounds));
            }
            focusTaskThroughDesktop(displayId, taskId);
            waitForFrontTask(displayId, taskId);
            final InputCoordinateSpace inputSpace = waitForCaptionInputFrame(
                    displayId, taskId, captionBounds, geometry);
            final Rect beforeBounds = DesktopSelfTestGeometry.toRect(
                    before.bounds);
            openNativeMaximizeMenu(
                    displayId, before.bounds, geometry);
            final TaskInputWindowParser.Entry menu = waitForMaximizeMenu(
                    displayId, taskId);
            final Rect menuFrame = inputSpace == InputCoordinateSpace.DISPLAY
                    ? directFrame(menu.frame)
                    : geometry.inputFrame(menu.frame);
            // The detached SystemUI menu is laid out in phone-display density.
            final float menuDensity = defaultDisplayDensity();
            // A menu published in natural coordinates exposes its side
            // actions in natural screen-edge order. Once normalized into
            // display space, left and right are therefore reversed.
            final boolean menuLeft = (inputSpace == InputCoordinateSpace.NATURAL
                    || inputSpace == InputCoordinateSpace.NATURAL_OUTPUT)
                    ? !left : left;
            final int x = menuFrame.right
                    - Math.round(menuDensity * (menuLeft
                    ? SNAP_LEFT_CENTER_FROM_MENU_RIGHT_DP
                    : SNAP_RIGHT_CENTER_FROM_MENU_RIGHT_DP));
            final int y = menuFrame.top
                    + Math.round(menuDensity
                            * SNAP_BUTTON_CENTER_FROM_MENU_TOP_DP);
            requireProductionPointerClick(displayId, x, y);
            final TaskStackParser.Entry placed;
            try {
                placed = waitForTask(
                        displayId,
                        FIXTURE_CLASS,
                        task -> task.taskId == taskId
                                && "freeform".equals(task.windowingMode)
                                && task.visible
                                && !DesktopSelfTestGeometry.matches(
                                        task.bounds, beforeBounds)
                                && DesktopSelfTestViewportProbe.current(
                                        geometry, displayId).isSnapped(
                                        DesktopSelfTestGeometry.toRect(
                                        task.bounds), left));
                waitForCaptionInputFrame(
                        displayId,
                        taskId,
                        DesktopSelfTestGeometry.toRect(placed.bounds),
                        geometry);
            } catch (IOException error) {
                throw new IOException(error.getMessage()
                        + "; menu=" + menu.frame
                        + ", input=" + inputSpace.name().toLowerCase(Locale.ROOT)
                        + ", click=" + x + "," + y);
            }
            return placed;
        }, placed -> "task=" + taskId + ", bounds=" + DesktopSelfTestGeometry.format(placed.bounds));
    }

    private static void openNativeMaximizeMenu(
            final int displayId,
            final TaskStackParser.Bounds bounds,
            final DesktopSelfTestGeometry geometry) throws IOException {
        final int x = bounds.right
                - geometry.scaleFrom160Dpi(
                        MAXIMIZE_BUTTON_CENTER_FROM_RIGHT_PX);
        final int y = bounds.top + geometry.scaleFrom160Dpi(
                CAPTION_BUTTON_CENTER_Y_PX);
        requireSyntheticTouchLongPress(displayId, x, y);
    }

    private static float defaultDisplayDensity() throws IOException {
        return ShellAccess.readDisplayDensity(Display.DEFAULT_DISPLAY) / (float) DisplayMetrics.DENSITY_DEFAULT;
    }

    private static TaskInputWindowParser.Entry waitForMaximizeMenu(
            final int displayId,
            final int taskId) throws IOException {
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        TaskInputWindowParser.Entry lastMenu = null;
        do {
            final TaskInputWindowParser.Entry menu =
                    TaskInputWindowParser.findMaximizeMenu(
                            FrameworkInputSnapshotSource.readRemote(),
                            taskId);
            lastMenu = menu;
            if (menu != null
                    && menu.displayId == displayId
                    && menu.hasInputChannel()
                    && menu.hasTouchableRegion()) {
                return menu;
            }
            if (menu != null
                    && menu.displayId != displayId
                    && menu.hasInputChannel()
                    && menu.hasTouchableRegion()) {
                // Stale SystemUI/WMShell organizer state can leave the caption
                // on the target while attaching this detached menu to display 0.
                throw new IOException("native maximize menu for task "
                        + taskId + " opened on display " + menu.displayId
                        + " instead of " + displayId + "; frame="
                        + menu.frame);
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("native maximize menu did not become usable for task "
                + taskId + " on display " + displayId + "; last="
                + (lastMenu == null
                        ? "unavailable"
                        : "display=" + lastMenu.displayId
                        + ", frame=" + lastMenu.frame
                        + ", channel=" + lastMenu.hasInputChannel()
                        + ", touchable=" + lastMenu.hasTouchableRegion()));
    }

    private static String inspectSideBySidePlacement(
            final int displayId,
            final Rect left,
            final Rect right,
            final DesktopSelfTestGeometry geometry) throws IOException {
        if (!DesktopSelfTestViewportProbe.current(geometry, displayId)
                .isNativeSideBySide(left, right)) {
            throw new IOException("unexpected side-by-side placement: left="
                    + left + ", right=" + right);
        }
        return "left=" + left + ", right=" + right;
    }

    private static String focusFieldThroughMouse(
            final Context context,
            final int displayId,
            final int taskId,
            final String token,
            final Rect bounds,
            final Rect peer,
            final DesktopSelfTestGeometry geometry,
            final String digit) throws IOException {
        final Rect exposed = geometry.exposedEditor(bounds, peer);
        if (exposed == null) {
            throw new IOException("No exposed fixture editor: target=" + bounds + ", peer=" + peer);
        }
        DesktopSelfTestFixtureState.clearText(context);
        final int x = exposed.centerX();
        final int y = exposed.centerY();
        requireProductionPointerClick(displayId, x, y);
        typeAndVerifyText(context, displayId, taskId, token, digit);
        return "token=" + token + ", click=" + x + "," + y;
    }

    private static String focusFieldThroughDesktop(
            final Context context,
            final int displayId,
            final int taskId,
            final String token,
            final String digit) throws IOException {
        DesktopSelfTestFixtureState.clearText(context);
        focusTaskThroughDesktop(displayId, taskId);
        waitForFrontTask(displayId, taskId);
        typeAndVerifyText(context, displayId, taskId, token, digit);
        return "task=" + taskId + ", token=" + token;
    }

    private static String focusFieldThroughAltTab(
            final Context context,
            final int displayId,
            final int taskId,
            final String token,
            final String digit) throws IOException {
        DesktopSelfTestFixtureState.clearText(context);
        if (!DesktopRuntimeBridge.advanceAltTab(displayId, false)) {
            throw new IOException("desktop Alt+Tab is unavailable");
        }
        if (!DesktopRuntimeBridge.finishAltTab(displayId)) {
            DesktopRuntimeBridge.cancelAltTab(displayId);
            throw new IOException("desktop Alt+Tab completion is unavailable");
        }
        try {
            waitForFrontTask(displayId, taskId);
            typeAndVerifyText(context, displayId, taskId, token, digit);
            return "task=" + taskId + ", token=" + token;
        } catch (IOException error) {
            DesktopRuntimeBridge.cancelAltTab(displayId);
            throw error;
        }
    }

    private static String focusFieldThroughAltTabSelection(
            final Context context,
            final int displayId,
            final int taskId,
            final String token,
            final String digit) throws IOException {
        DesktopSelfTestFixtureState.clearText(context);
        final int panelGeneration =
                DesktopSelfTestHostObserver.altTabPanelGeneration();
        if (!DesktopRuntimeBridge.advanceAltTab(displayId, false)) {
            throw new IOException("desktop Alt+Tab is unavailable");
        }
        waitForAltTabPanel(displayId, panelGeneration);
        int steps = 1;
        while (DesktopSelfTestHostObserver.altTabSelectedTaskId() != taskId) {
            if (steps >= 64) {
                DesktopRuntimeBridge.cancelAltTab(displayId);
                throw new IOException("Alt+Tab did not expose task " + taskId);
            }
            final int selectionGeneration =
                    DesktopSelfTestHostObserver.altTabSelectionGeneration();
            if (!DesktopRuntimeBridge.advanceAltTab(displayId, false)) {
                DesktopRuntimeBridge.cancelAltTab(displayId);
                throw new IOException("desktop Alt+Tab is unavailable");
            }
            waitForAltTabSelection(displayId, selectionGeneration);
            steps++;
        }
        if (!DesktopRuntimeBridge.finishAltTab(displayId)) {
            DesktopRuntimeBridge.cancelAltTab(displayId);
            throw new IOException("desktop Alt+Tab completion is unavailable");
        }
        try {
            waitForFrontTask(displayId, taskId);
            typeAndVerifyText(context, displayId, taskId, token, digit);
            return "task=" + taskId + ", token=" + token
                    + ", steps=" + steps;
        } catch (IOException error) {
            DesktopRuntimeBridge.cancelAltTab(displayId);
            throw error;
        }
    }

    private static void waitForAltTabSelection(
            final int displayId,
            final int previousGeneration) throws IOException {
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        do {
            if (DesktopSelfTestHostObserver.altTabSelectionGeneration()
                    > previousGeneration) {
                return;
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        DesktopRuntimeBridge.cancelAltTab(displayId);
        throw new IOException("Alt+Tab selection did not advance");
    }

    static void typeAndVerifyText(
            final Context context,
            final int displayId,
            final int taskId,
            final String token,
            final String digit) throws IOException {
        waitForTaskInputFocus(displayId, taskId);
        sendTestKey(displayId, digit);
        DesktopSelfTestFixtureState.awaitText(
                context, token, displayId, digit);
    }

    static void waitForTaskInputFocus(
            final int displayId, final int taskId) throws IOException {
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        String lastDump = "";
        do {
            lastDump = FrameworkInputSnapshotSource.readRemote();
            if (TaskInputWindowParser.isTaskFocused(
                    lastDump, displayId, taskId)) {
                return;
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("input focus did not settle on task "
                + taskId + " on display " + displayId + "; "
                + TaskInputWindowParser.describeFocus(
                        lastDump, displayId));
    }

    private static InputCoordinateSpace waitForCaptionInputFrame(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final DesktopSelfTestGeometry geometry) throws IOException {
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        TaskInputWindowParser.Entry lastCaption = null;
        do {
            final TaskInputWindowParser.Entry caption =
                    TaskInputWindowParser.findCaption(
                            FrameworkInputSnapshotSource.readRemote(),
                            taskId);
            lastCaption = caption;
            final Rect directFrame = caption == null
                    ? null : directFrame(caption.frame);
            final Rect transformedFrame = caption == null
                    ? null : geometry.inputFrame(caption.frame);
            if (caption != null
                    && caption.displayId == displayId
                    && caption.hasInputChannel()
                    && caption.hasTouchableRegion()) {
                if (captionMatches(directFrame, bounds)) {
                    return InputCoordinateSpace.DISPLAY;
                }
                if (captionMatches(transformedFrame, bounds)) {
                    return transformedInputSpace(geometry);
                }
                if (caption.frame.left == 0
                            && caption.frame.top == 0
                            && caption.frame.right == bounds.width()) {
                    return InputCoordinateSpace.TASK_LOCAL;
                }
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("caption did not settle for task " + taskId
                + " at " + bounds + "; last="
                + (lastCaption == null
                                ? "unavailable"
                                : "display=" + lastCaption.displayId
                                + ", frame=" + lastCaption.frame
                                + ", normalized="
                                + geometry.inputFrame(lastCaption.frame)
                                + ", channel="
                                + lastCaption.hasInputChannel()
                                + ", touchable="
                                + lastCaption.hasTouchableRegion()));
    }

    private static boolean captionMatches(
            final Rect frame, final Rect bounds) {
        return frame != null
                && frame.left == bounds.left
                && frame.top == bounds.top
                && frame.right == bounds.right;
    }

    private static InputCoordinateSpace transformedInputSpace(
            final DesktopSelfTestGeometry geometry) {
        if (!geometry.hasInputOutputOffset()) {
            return InputCoordinateSpace.NATURAL;
        }
        return geometry.transformsInputOrientation()
                ? InputCoordinateSpace.NATURAL_OUTPUT
                : InputCoordinateSpace.OUTPUT;
    }

    private static Rect directFrame(
            final TaskInputWindowParser.Frame frame) {
        return new Rect(frame.left, frame.top, frame.right, frame.bottom);
    }

    static void focusTaskThroughDesktop(
            final int displayId,
            final int taskId) throws IOException {
        final TaskRepository.Snapshot snapshot =
                TaskRepository.loadNow(displayId);
        if (!snapshot.available) {
            throw new IOException("desktop task stack unavailable: "
                    + snapshot.error);
        }
        TaskRepository.TaskEntry targetTask = null;
        for (final TaskRepository.TaskEntry task : snapshot.tasks) {
            if (task != null && task.taskId == taskId) {
                targetTask = task;
                break;
            }
        }
        if (targetTask == null) {
            throw new IOException("desktop task " + taskId + " is unavailable");
        }
        commitTaskFocusThroughDesktop(displayId, targetTask.taskId);
    }

    private static void sendTestKey(
            final int displayId,
            final String digit) throws IOException {
        if (digit == null || digit.length() != 1
                || digit.charAt(0) < '0' || digit.charAt(0) > '9') {
            throw new IllegalArgumentException("invalid test digit");
        }
        DisplayOperations.sendKeys(displayId, android.view.KeyEvent.KEYCODE_0 + (digit.charAt(0) - '0'));
    }

    private static String inspectCaptionInputWindow(
            final String dump,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final DesktopSelfTestGeometry geometry) throws IOException {
        final TaskInputWindowParser.Entry entry = requireInputWindow(
                TaskInputWindowParser.findCaption(dump, taskId),
                displayId,
                "caption");
        final Rect directFrame = directFrame(entry.frame);
        final Rect transformedFrame = geometry.inputFrame(entry.frame);
        final boolean directCoordinates = captionMatches(
                directFrame, bounds)
                && directFrame.bottom > directFrame.top
                && directFrame.bottom < bounds.bottom;
        final boolean transformedCoordinates = captionMatches(
                transformedFrame, bounds)
                && transformedFrame.bottom > transformedFrame.top
                && transformedFrame.bottom < bounds.bottom;
        final boolean taskCoordinates = entry.frame.left == 0
                && entry.frame.top == 0
                && entry.frame.right == bounds.width()
                && entry.frame.bottom > 0
                && entry.frame.bottom < bounds.height();
        if (!directCoordinates && !transformedCoordinates
                && !taskCoordinates) {
            throw new IOException("caption input frame is misaligned: "
                    + entry.frame + ", normalized=" + transformedFrame);
        }
        return inputWindowDetail(entry,
                directCoordinates ? "display"
                        : transformedCoordinates
                                ? geometry.transformedInputCoordinatesLabel()
                                : "task-local")
                + (transformedCoordinates
                        ? ", normalized=" + transformedFrame : "");
    }

    private static String inspectResizeInputWindow(
            final String dump,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final DesktopSelfTestGeometry geometry) throws IOException {
        final TaskInputWindowParser.Entry entry = requireInputWindow(
                TaskInputWindowParser.findResize(dump, taskId),
                displayId,
                "resize");
        if (!entry.hasConfig("SPY")) {
            throw new IOException("resize input window is not a spy window");
        }
        final Rect directFrame = directFrame(entry.frame);
        final Rect transformedFrame = geometry.inputFrame(entry.frame);
        final boolean directCoordinates = directFrame.equals(bounds);
        final boolean transformedCoordinates = transformedFrame.equals(bounds);
        final boolean taskCoordinates = entry.frame.left == 0
                && entry.frame.top == 0
                && entry.frame.right == bounds.width()
                && entry.frame.bottom == bounds.height();
        if (!directCoordinates && !transformedCoordinates
                && !taskCoordinates) {
            throw new IOException("resize input frame is misaligned: "
                    + entry.frame + ", normalized=" + transformedFrame);
        }
        return inputWindowDetail(entry,
                directCoordinates ? "display"
                        : transformedCoordinates
                                ? geometry.transformedInputCoordinatesLabel()
                                : "task-local")
                + (transformedCoordinates
                        ? ", normalized=" + transformedFrame : "");
    }

    /**
     * Verifies that frame task {@code frameTaskId} has exactly one input window titled as
     * {@code title} accepts at each of {@code expected}, in display coordinates, which receives
     * pointer input without taking focus from the application.
     */
    private static String inspectFrameInputWindows(
            final String dump,
            final int displayId,
            final int frameTaskId,
            final ShellBounds window,
            final List<ShellBounds> expected,
            final Predicate<String> title,
            final String label,
            final DesktopSelfTestGeometry geometry) throws IOException {
        final List<TaskInputWindowParser.Entry> windows = new ArrayList<>();
        for (final TaskInputWindowParser.Entry entry
                : TaskInputWindowParser.findTaskWindows(dump, frameTaskId)) {
            if (title.test(entry.title)) {
                windows.add(entry);
            }
        }
        if (windows.size() != expected.size()) {
            throw new IOException("frame task " + frameTaskId + " has " + windows.size()
                    + " " + label + " input windows, expected " + expected.size());
        }
        final List<ShellBounds> unmatched = new ArrayList<>(expected);
        final StringBuilder detail = new StringBuilder();
        for (final TaskInputWindowParser.Entry entry : windows) {
            requireInputWindow(entry, displayId, label, false);
            if (!entry.hasConfig("NOT_FOCUSABLE")) {
                throw new IOException(label + " input window can take focus: "
                        + entry.inputConfig);
            }
            String coordinates = null;
            for (final ShellBounds bounds : unmatched) {
                coordinates = frameInputCoordinates(entry.frame, bounds, window, geometry);
                if (coordinates != null) {
                    unmatched.remove(bounds);
                    break;
                }
            }
            if (coordinates == null) {
                throw new IOException(label + " input frame is misaligned: " + entry.frame
                        + ", normalized=" + geometry.inputFrame(entry.frame)
                        + ", expected " + describeBounds(expected));
            }
            if (detail.length() > 0) {
                detail.append("; ");
            }
            detail.append(inputWindowDetail(entry, coordinates));
        }
        return "frame-task=" + frameTaskId + ", " + detail;
    }

    /**
     * How an input window's {@code frame} places it at display {@code expected}: in display,
     * transformed or window-local coordinates. Null when it is elsewhere.
     */
    private static String frameInputCoordinates(
            final TaskInputWindowParser.Frame frame,
            final ShellBounds expected,
            final ShellBounds window,
            final DesktopSelfTestGeometry geometry) {
        if (frame.left == expected.left() && frame.top == expected.top()
                && frame.right == expected.right() && frame.bottom == expected.bottom()) {
            return "display";
        }
        final Rect transformed = geometry.inputFrame(frame);
        if (transformed.left == expected.left() && transformed.top == expected.top()
                && transformed.right == expected.right()
                && transformed.bottom == expected.bottom()) {
            return geometry.transformedInputCoordinatesLabel();
        }
        return frame.left == expected.left() - window.left()
                && frame.top == expected.top() - window.top()
                && frame.right == expected.right() - window.left()
                && frame.bottom == expected.bottom() - window.top()
                ? "task-local" : null;
    }

    /**
     * Waits until the fixture window of {@code taskId} lays out across {@code content}, in display
     * coordinates, and accepts pointer input there, and returns where the dispatcher places it.
     * An application that keeps an earlier size shows clipped or leaves part of its window empty.
     */
    static String awaitApplicationInputFrame(
            final int displayId,
            final int taskId,
            final Rect content,
            final DesktopSelfTestGeometry geometry) throws IOException {
        final ShellBounds expected = shellBounds(content);
        final long deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MILLIS;
        String last = "absent";
        do {
            final String dump = FrameworkInputSnapshotSource.readRemote();
            for (final TaskInputWindowParser.Entry entry
                    : TaskInputWindowParser.findTaskWindows(dump, taskId)) {
                if (!DesktopSelfTestTasks.hasClass(entry.title, FIXTURE_CLASS)) {
                    continue;
                }
                final String coordinates = frameInputCoordinates(
                        entry.frame, expected, expected, geometry);
                last = inputWindowDetail(entry, coordinates == null ? "elsewhere" : coordinates);
                if (coordinates != null && entry.displayId == displayId
                        && !entry.hasConfig("NOT_VISIBLE")) {
                    requireInputWindow(entry, displayId, "application", false);
                    return inputWindowDetail(entry, coordinates);
                }
            }
            BoundedStateAwaiter.pause(BoundedStateAwaiter.Reason.INPUT_FOCUS, POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("the application window of task " + taskId
                + " did not lay out across " + format(expected) + "; last=" + last);
    }

    private static String describeBounds(final List<ShellBounds> bounds) {
        final StringBuilder text = new StringBuilder();
        for (final ShellBounds entry : bounds) {
            if (text.length() > 0) {
                text.append(',');
            }
            text.append(format(entry));
        }
        return text.toString();
    }

    private static TaskInputWindowParser.Entry requireInputWindow(
            final TaskInputWindowParser.Entry entry,
            final int displayId,
            final String label) throws IOException {
        return requireInputWindow(entry, displayId, label, true);
    }

    /**
     * Requires a visible input window on {@code displayId} that accepts pointer input; a trusted
     * overlay when {@code trusted}, as Android's caption windows are.
     */
    private static TaskInputWindowParser.Entry requireInputWindow(
            final TaskInputWindowParser.Entry entry,
            final int displayId,
            final String label,
            final boolean trusted) throws IOException {
        if (entry == null) {
            throw new IOException(label + " input window is absent");
        }
        if (entry.displayId != displayId) {
            throw new IOException(label + " input window is on display "
                    + entry.displayId + ", expected " + displayId);
        }
        if (entry.hasConfig("NOT_VISIBLE")) {
            throw new IOException(label + " input window is not visible");
        }
        if (trusted && !entry.hasConfig("TRUSTED_OVERLAY")) {
            throw new IOException(label + " input window is not trusted");
        }
        if (!entry.hasInputChannel()) {
            throw new IOException(label + " input channel is unavailable");
        }
        if (!entry.hasTouchableRegion()) {
            throw new IOException(label + " touchable region is empty");
        }
        return entry;
    }

    private static String inputWindowDetail(
            final TaskInputWindowParser.Entry entry,
            final String coordinates) {
        return "display=" + entry.displayId
                + ", frame=" + entry.frame
                + ", coordinates=" + coordinates
                + ", config=" + entry.inputConfig;
    }

    private static void requirePointerHover(
            final int displayId,
            final int x,
            final int y) throws IOException {
        if (!ShellAccess.injectPointerHoverAt(displayId, x, y)) {
            throw new IOException("production pointer route rejected hover");
        }
    }

    static void requireProductionPointerClick(
            final int displayId,
            final int x,
            final int y) throws IOException {
        requirePointerHover(displayId, x, y);
        if (!ShellAccess.injectPointerClickAt(
                displayId, x, y, MotionEvent.BUTTON_PRIMARY)) {
            throw new IOException("production pointer route rejected click");
        }
    }

    private static void requireSyntheticTouchLongPress(
            final int displayId,
            final int x,
            final int y) throws IOException {
        final long duration = ViewConfiguration.getLongPressTimeout() + 200L;
        // WMShell exposes this menu through touch long-press semantics. The
        // injector uses Android's virtual device id, not the phone panel id.
        ShellAccess.run(testPointerGestureCommand(
                "long-press " + displayId + " " + x + " " + y
                        + " " + duration));
    }

    /**
     * Drags the mouse with its primary button pressed from ({@code startX}, {@code startY}) to
     * ({@code endX}, {@code endY}) on {@code displayId} in display coordinates, as a user drags a
     * window's title bar or border; no production action drags.
     */
    static void requireMouseDrag(
            final int displayId,
            final int startX,
            final int startY,
            final int endX,
            final int endY,
            final long durationMillis) throws IOException {
        final String output = ShellAccess.run(testPointerGestureCommand(
                "drag " + displayId + " " + startX + " " + startY
                        + " " + endX + " " + endY + " " + durationMillis));
        if (output == null || !output.contains("pointer-dragged")) {
            throw new IOException("mouse drag was not injected: " + output);
        }
    }

    private static String testPointerGestureCommand(final String arguments) {
        return AppProcessCommand.run(
                "io.github.mekhontsev.magicdesk.DesktopPointerCommand",
                arguments);
    }

    private static final class MixedFreeformFixture {
        final int taskId;
        final String token;
        final Rect bounds;

        MixedFreeformFixture(
                final int taskId,
                final String token,
                final Rect bounds) {
            this.taskId = taskId;
            this.token = token;
            this.bounds = new Rect(bounds);
        }
    }

    private static final class MaximizedTaskPair {
        final Rect firstBounds;
        final Rect secondBounds;
        final MaximizedPresentation presentation;

        MaximizedTaskPair(
                final Rect firstBounds,
                final Rect secondBounds,
                final MaximizedPresentation presentation) {
            this.firstBounds = new Rect(firstBounds);
            this.secondBounds = new Rect(secondBounds);
            this.presentation = presentation;
        }

        boolean sameBounds(final MaximizedTaskPair other) {
            return other != null
                    && firstBounds.equals(other.firstBounds)
                    && secondBounds.equals(other.secondBounds);
        }

        String describe() {
            return "first=" + firstBounds + ", second=" + secondBounds
                    + ", presentation=" + presentation;
        }
    }

}
