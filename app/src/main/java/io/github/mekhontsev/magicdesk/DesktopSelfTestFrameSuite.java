package io.github.mekhontsev.magicdesk;

import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.check;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.require;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.usefulMessage;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.POLL_MILLIS;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.STEP_TIMEOUT_MILLIS;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.waitForFrontTask;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.waitForTask;

import android.graphics.Point;
import android.graphics.Rect;

import java.io.IOException;

/**
 * Exercises the frames that MagicDesk draws around Desktop windows as a user works them, through
 * the production pointer: dragging a title bar moves a window or snaps it to half of the work
 * area, dragging a border resizes it, and the title bar's buttons maximize, restore and minimize
 * it. A window maximized after a resize fills the work area: its application lays out and draws
 * across all of its content area, not within the size it had. An application that moves itself to
 * the back, as a Linux client's host does when its client minimizes, minimizes its whole window.
 *
 * <p>Windows under Android's caption have no such frame; their checks are then NOT_TESTED.
 */
final class DesktopSelfTestFrameSuite {
    /** How far the move drags a title bar, and how much the resize shrinks a window, in dp. */
    private static final int MOVE_X_DP = 60;
    private static final int MOVE_Y_DP = 40;
    private static final int SHRINK_X_DP = 120;
    private static final int SHRINK_Y_DP = 80;
    /** How long a drag takes; the frame shows the window's outline under the pointer meanwhile. */
    private static final long DRAG_MILLIS = 240L;
    /** How far inside a maximized application's corners its pixels are sampled. */
    private static final int SAMPLE_INSET_PX = 24;
    private static final String[] CONTROLS = {"minimize", "maximize", "close"};

    private static final String SNAP_LEFT = "FRAME-SNAP-001";
    private static final String SNAP_RIGHT = "FRAME-SNAP-002";
    private static final String SIDE_BY_SIDE = "FRAME-SNAP-003";
    private static final String MOVE = "FRAME-MOVE-001";
    private static final String RESIZE = "FRAME-RESIZE-001";
    private static final String MAXIMIZE = "FRAME-MAXIMIZE-001";
    private static final String RESTORE = "FRAME-RESTORE-001";
    private static final String MINIMIZE = "FRAME-MINIMIZE-001";
    private static final String UNMINIMIZE = "FRAME-MINIMIZE-002";
    private static final String BACK = "FRAME-BACK-001";
    private static final String UNBACK = "FRAME-BACK-002";
    private static final String MOVE_LABEL = "Move a window by dragging its title bar";
    private static final String RESIZE_LABEL = "Resize a window by dragging its border";
    private static final String MAXIMIZE_LABEL =
            "Maximize a resized window across the work area through its title bar";
    private static final String RESTORE_LABEL = "Restore a maximized window to its resized bounds";
    private static final String MINIMIZE_LABEL = "Minimize a window through its title bar";
    private static final String UNMINIMIZE_LABEL = "Show a minimized window again through Desktop";
    private static final String BACK_LABEL =
            "Minimize a whole window whose application moves itself to the back";
    private static final String UNBACK_LABEL =
            "Show a window that its application moved to the back again through Desktop";

    private DesktopSelfTestFrameSuite() {
    }

    /** Records the title bar placement checks while they do not run, for {@code reason}. */
    static void skipSnap(final DesktopSelfTestResult result, final String reason) {
        result.add(DesktopSelfTestResult.State.NOT_TESTED, SNAP_LEFT,
                "Snap first window left by dragging its title bar", reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED, SNAP_RIGHT,
                "Snap second window right by dragging its title bar", reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED, SIDE_BY_SIDE,
                "Verify side-by-side placement through title bars", reason);
    }

    /**
     * Snaps {@code taskId}'s window to the left or right half of the work area by dragging its
     * title bar to that edge of the work area, and returns the window's bounds there; null when
     * the check fails.
     */
    static Rect snap(
            final DesktopSelfTestResult result,
            final String code,
            final String label,
            final int displayId,
            final int taskId,
            final boolean left,
            final DesktopSelfTestGeometry geometry) {
        final Rect[] placed = {null};
        check(result, code, label, () -> {
            final DesktopSelfTestTasks.WindowPresentation presentation =
                    DesktopSelfTestTasks.WindowPresentation.of(displayId);
            final WindowFrameGeometry frame = requireFrame(presentation, displayId);
            final Rect window = DesktopSelfTestGeometry.toRect(waitForTask(displayId, taskId,
                    task -> task.visible && presentation.floating(task)).bounds);
            final Point grip = titleGrip(displayId, taskId, window, frame);
            final DesktopSelfTestGeometry current =
                    DesktopSelfTestViewportProbe.current(geometry, displayId);
            if (current == null) throw new IOException("desktop work area unavailable");
            final Rect workArea = current.workArea;
            final int edge = left ? workArea.left : workArea.right - 1;
            DesktopSelfTestInputSuite.requireMouseDrag(
                    displayId, grip.x, grip.y, edge, grip.y, DRAG_MILLIS);
            final TaskStackParser.Entry snapped = waitForTask(displayId, taskId,
                    task -> task.visible && presentation.floating(task)
                            && isCurrentSnap(displayId, geometry, task.bounds, left));
            placed[0] = DesktopSelfTestGeometry.toRect(snapped.bounds);
            return "task=" + taskId + ", title bar " + grip.x + "," + grip.y
                    + " dragged to " + edge + "," + grip.y
                    + ", bounds=" + DesktopSelfTestGeometry.format(snapped.bounds);
        });
        return placed[0];
    }

    private static boolean isCurrentSnap(final int displayId, final DesktopSelfTestGeometry geometry,
            final TaskStackParser.Bounds bounds, final boolean left) {
        final DesktopSelfTestGeometry current =
                DesktopSelfTestViewportProbe.current(geometry, displayId);
        return current != null && current.isSnapped(DesktopSelfTestGeometry.toRect(bounds), left);
    }

    /**
     * Moves and resizes {@code taskId}'s window through its frame from {@code start}, maximizes
     * and restores it through its title bar, and minimizes it, which hands input focus to
     * {@code peerTaskId}'s window, before Desktop shows it again. Its application, the fixture of
     * {@code token}, then moves itself to the back, which minimizes the window as well. Leaves it
     * at {@code start}. Its application has {@code appearance}.
     */
    static void run(
            final android.content.Context context,
            final DesktopSelfTestResult result,
            final int displayId,
            final DisplayCaptureSource captureSource,
            final int taskId,
            final String token,
            final int peerTaskId,
            final Rect start,
            final DesktopSelfTestFixtureAppearance appearance,
            final DesktopSelfTestGeometry geometry) throws DesktopSelfTestSteps.AbortSelfTest {
        final WindowFrameGeometry style;
        try {
            style = DesktopSelfTestTasks.WindowPresentation.windowFrame(displayId);
        } catch (IOException undecided) {
            result.add(DesktopSelfTestResult.State.FAIL, MOVE, MOVE_LABEL,
                    usefulMessage(undecided));
            skipAfterMove(result, "Desktop did not decide whether it frames windows");
            return;
        }
        if (style == null) {
            result.add(DesktopSelfTestResult.State.NOT_TESTED, MOVE, MOVE_LABEL,
                    notFramed(displayId));
            skipAfterMove(result, notFramed(displayId));
            return;
        }
        DesktopSelfTestSteps.scenario(result, "FRAME", "Window frame", () -> {
            final Placed moved = require(result, MOVE, MOVE_LABEL,
                    () -> move(displayId, taskId, start, geometry));
            final Rect resized;
            if (style.border() == 0) {
                result.add(DesktopSelfTestResult.State.NOT_TESTED, RESIZE, RESIZE_LABEL,
                        "the session's window frame " + style + " has no border to resize from");
                resized = moved.bounds();
            } else {
                resized = require(result, RESIZE, RESIZE_LABEL,
                        () -> resize(displayId, taskId, moved.bounds(), geometry)).bounds();
            }
            require(result, MAXIMIZE, MAXIMIZE_LABEL, () -> maximize(
                    displayId, captureSource, taskId, resized, appearance, geometry));
            require(result, RESTORE, RESTORE_LABEL,
                    () -> restore(displayId, taskId, resized, geometry));
            require(result, MINIMIZE, MINIMIZE_LABEL,
                    () -> minimize(displayId, taskId, peerTaskId, resized));
            require(result, UNMINIMIZE, UNMINIMIZE_LABEL,
                    () -> unminimize(displayId, taskId, resized));
            require(result, BACK, BACK_LABEL,
                    () -> moveToBack(context, displayId, taskId, token, peerTaskId, resized));
            require(result, UNBACK, UNBACK_LABEL,
                    () -> unminimize(displayId, taskId, resized));
        }, () -> {
            DesktopSelfTestInputSuite.focusTaskThroughDesktop(displayId, taskId);
            waitForFrontTask(displayId, taskId);
            DesktopSelfTestInputSuite.setWindowedBounds(displayId, taskId, start);
            return "task=" + taskId + " at " + DesktopSelfTestGeometry.format(start);
        });
    }

    private static String notFramed(final int displayId) {
        return "Desktop does not frame the windows of display " + displayId
                + "; Android's caption has their controls";
    }

    private static void skipAfterMove(final DesktopSelfTestResult result, final String reason) {
        result.add(DesktopSelfTestResult.State.NOT_TESTED, RESIZE, RESIZE_LABEL, reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED, MAXIMIZE, MAXIMIZE_LABEL, reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED, RESTORE, RESTORE_LABEL, reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED, MINIMIZE, MINIMIZE_LABEL, reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED, UNMINIMIZE, UNMINIMIZE_LABEL, reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED, BACK, BACK_LABEL, reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED, UNBACK, UNBACK_LABEL, reason);
    }

    /** Places the window at {@code start} and drags its title bar down and to the right. */
    private static Placed move(
            final int displayId,
            final int taskId,
            final Rect start,
            final DesktopSelfTestGeometry geometry) throws IOException {
        DesktopSelfTestInputSuite.focusTaskThroughDesktop(displayId, taskId);
        waitForFrontTask(displayId, taskId);
        DesktopSelfTestInputSuite.setWindowedBounds(displayId, taskId, start);
        final DesktopSelfTestTasks.WindowPresentation presentation =
                DesktopSelfTestTasks.WindowPresentation.of(displayId);
        final WindowFrameGeometry frame = requireFrame(presentation, displayId);
        final Point grip = titleGrip(displayId, taskId, start, frame);
        final int dx = geometry.scaleFrom160Dpi(MOVE_X_DP);
        final int dy = geometry.scaleFrom160Dpi(MOVE_Y_DP);
        final Rect moved = new Rect(start);
        moved.offset(dx, dy);
        DesktopSelfTestInputSuite.requireMouseDrag(
                displayId, grip.x, grip.y, grip.x + dx, grip.y + dy, DRAG_MILLIS);
        awaitWindow(displayId, taskId, presentation, moved);
        return new Placed(moved, "task=" + taskId + ", title bar " + grip.x + "," + grip.y
                + " dragged by " + dx + "," + dy + ", bounds="
                + DesktopSelfTestGeometry.format(moved));
    }

    /**
     * Shrinks the window at {@code window} by dragging the corner of its right and bottom
     * borders up and to the left; its application then lays out at its new size.
     */
    private static Placed resize(
            final int displayId,
            final int taskId,
            final Rect window,
            final DesktopSelfTestGeometry geometry) throws IOException {
        final DesktopSelfTestTasks.WindowPresentation presentation =
                DesktopSelfTestTasks.WindowPresentation.of(displayId);
        final WindowFrameGeometry frame = requireFrame(presentation, displayId);
        // The frame resolves its borders from where its window is, which it knows once it
        // shows its buttons there.
        titleGrip(displayId, taskId, window, frame);
        final int x = window.right - 1 - frame.border() / 2;
        final int y = window.bottom - 1 - frame.border() / 2;
        final int dx = -geometry.scaleFrom160Dpi(SHRINK_X_DP);
        final int dy = -geometry.scaleFrom160Dpi(SHRINK_Y_DP);
        final Rect resized = new Rect(window.left, window.top, window.right + dx, window.bottom + dy);
        DesktopSelfTestInputSuite.requireMouseDrag(displayId, x, y, x + dx, y + dy, DRAG_MILLIS);
        awaitWindow(displayId, taskId, presentation, resized);
        final String input = DesktopSelfTestInputSuite.awaitApplicationInputFrame(
                displayId, taskId, content(frame, resized), geometry);
        return new Placed(resized, "task=" + taskId + ", corner " + x + "," + y
                + " dragged by " + dx + "," + dy + ", bounds="
                + DesktopSelfTestGeometry.format(resized) + ", application " + input);
    }

    /**
     * Maximizes the window, resized to {@code resized}, through its title bar's maximize button.
     * It fills the work area and keeps its title bar without its border, or has neither while
     * the title strip hosts its buttons. Its application lays out and draws across all of its
     * content area, including the corners beyond the size it had.
     */
    private static String maximize(
            final int displayId,
            final DisplayCaptureSource captureSource,
            final int taskId,
            final Rect resized,
            final DesktopSelfTestFixtureAppearance appearance,
            final DesktopSelfTestGeometry geometry) throws IOException {
        final WindowFrameGeometry frame = requireFrame(
                DesktopSelfTestTasks.WindowPresentation.of(displayId), displayId);
        final Rect work = DesktopRuntimeBridge.getDesktopWorkAreaBounds(displayId);
        if (work == null || work.isEmpty()) {
            throw new IOException("desktop work area is unavailable");
        }
        final boolean captionless = DesktopSelfTestWindowSuite.captionlessWindows(displayId);
        final Rect content = captionless ? new Rect(work)
                : new Rect(work.left, work.top + frame.title(), work.right, work.bottom);
        DesktopSelfTestWindowSuite.pressWindowControl(displayId, taskId,
                DesktopSelfTestWindowSuite.frameControl(taskId, "maximize"));
        waitForTask(displayId, taskId, task -> task.visible
                && DesktopSelfTestGeometry.matches(task.bounds, work)
                && DesktopSelfTestGeometry.matches(task.contentBounds, content));
        final String input = DesktopSelfTestInputSuite.awaitApplicationInputFrame(
                displayId, taskId, content, geometry);
        final int near = DesktopSelfTestInputSuite.awaitFixtureColor(captureSource,
                content.left + SAMPLE_INSET_PX, content.top + SAMPLE_INSET_PX, appearance);
        final int far = DesktopSelfTestInputSuite.awaitFixtureColor(captureSource,
                content.right - 1 - SAMPLE_INSET_PX, content.bottom - 1 - SAMPLE_INSET_PX,
                appearance);
        return "task=" + taskId + ", from=" + DesktopSelfTestGeometry.format(resized)
                + ", window=" + DesktopSelfTestGeometry.format(work)
                + ", content=" + DesktopSelfTestGeometry.format(content)
                + (captionless ? " under the title strip's buttons" : " under its title bar")
                + ", application " + input
                + ", corners=" + DesktopTransitionSurfaceProbe.formatColor(near)
                + "/" + DesktopTransitionSurfaceProbe.formatColor(far);
    }

    /**
     * Restores the maximized window through the restore button of its title bar, or of the
     * title strip while that hosts its buttons. It returns to {@code resized} in its frame, and
     * its application lays out at that size again.
     */
    private static String restore(
            final int displayId,
            final int taskId,
            final Rect resized,
            final DesktopSelfTestGeometry geometry) throws IOException {
        final DesktopSelfTestTasks.WindowPresentation presentation =
                DesktopSelfTestTasks.WindowPresentation.of(displayId);
        final WindowFrameGeometry frame = requireFrame(presentation, displayId);
        final String control = DesktopSelfTestWindowSuite.captionlessWindows(displayId)
                ? DesktopSelfTestWindowSuite.TITLE_BAND_RESTORE
                : DesktopSelfTestWindowSuite.frameControl(taskId, "restore");
        DesktopSelfTestWindowSuite.pressWindowControl(displayId, taskId, control);
        awaitWindow(displayId, taskId, presentation, resized);
        final String input = DesktopSelfTestInputSuite.awaitApplicationInputFrame(
                displayId, taskId, content(frame, resized), geometry);
        return "task=" + taskId + ", control=" + control
                + ", bounds=" + DesktopSelfTestGeometry.format(resized)
                + ", application " + input;
    }

    /**
     * Minimizes the window at {@code resized} through its title bar: it keeps its bounds out of
     * sight, and the window beside it, {@code peerTaskId}'s, takes input focus.
     */
    private static String minimize(
            final int displayId,
            final int taskId,
            final int peerTaskId,
            final Rect resized) throws IOException {
        DesktopSelfTestWindowSuite.pressWindowControl(displayId, taskId,
                DesktopSelfTestWindowSuite.frameControl(taskId, "minimize"));
        waitForTask(displayId, taskId, task -> !task.visible
                && DesktopSelfTestGeometry.matches(task.bounds, resized));
        DesktopSelfTestInputSuite.waitForTaskInputFocus(displayId, peerTaskId);
        return "task=" + taskId + " hidden at " + DesktopSelfTestGeometry.format(resized)
                + ", focus=" + peerTaskId;
    }

    /**
     * Has the application of the window at {@code resized}, the fixture of {@code token}, move its
     * task to the back. Android takes the application out of its window and leaves the frame in
     * place; Desktop minimizes the whole window instead: application and frame leave sight
     * together at its bounds, the application in its frame, and {@code peerTaskId}'s window takes
     * input focus.
     */
    private static String moveToBack(
            final android.content.Context context,
            final int displayId,
            final int taskId,
            final String token,
            final int peerTaskId,
            final Rect resized) throws IOException {
        DesktopSelfTestActivity.requestMoveToBack(context, token);
        final TaskStackParser.Entry window = waitForTask(displayId, taskId, task -> !task.visible
                && task.isFramedWindow()
                && DesktopSelfTestGeometry.matches(task.bounds, resized));
        final DesktopSelfTestTaskHierarchy.Snapshot frame = BoundedStateAwaiter.awaitIo(
                BoundedStateAwaiter.Reason.TASK_HIERARCHY, STEP_TIMEOUT_MILLIS, POLL_MILLIS,
                () -> DesktopSelfTestTaskHierarchy.inspect(displayId, window.frameTaskId),
                observed -> !observed.visible);
        if (frame.visible) {
            throw new IOException("the frame " + window.frameTaskId
                    + " stayed in sight without its application");
        }
        DesktopSelfTestInputSuite.waitForTaskInputFocus(displayId, peerTaskId);
        return "task=" + taskId + " hidden in frame " + window.frameTaskId + " at "
                + DesktopSelfTestGeometry.format(resized) + ", focus=" + peerTaskId;
    }

    /** Shows the minimized window again through Desktop's focus gateway, at {@code resized}. */
    private static String unminimize(
            final int displayId,
            final int taskId,
            final Rect resized) throws IOException {
        DesktopSelfTestInputSuite.restoreTaskFocus(displayId, taskId);
        awaitWindow(displayId, taskId, DesktopSelfTestTasks.WindowPresentation.of(displayId),
                resized);
        return "task=" + taskId + ", bounds=" + DesktopSelfTestGeometry.format(resized);
    }

    private static WindowFrameGeometry requireFrame(
            final DesktopSelfTestTasks.WindowPresentation presentation,
            final int displayId) throws IOException {
        final WindowFrameGeometry frame = presentation.frame();
        if (frame == null) {
            throw new IOException(notFramed(displayId));
        }
        return frame;
    }

    /** Waits until the window shows in its frame at {@code bounds}. */
    private static void awaitWindow(
            final int displayId,
            final int taskId,
            final DesktopSelfTestTasks.WindowPresentation presentation,
            final Rect bounds) throws IOException {
        waitForTask(displayId, taskId, task -> task.visible && presentation.floating(task)
                && DesktopSelfTestGeometry.matches(task.bounds, bounds));
    }

    /**
     * Where to grip the title bar of {@code taskId}'s window at {@code window} to move it: the
     * middle of the title bar's wider stretch beside its buttons, wherever the theme places them.
     * Waits until the frame shows its buttons in that title bar, as it does once it knows where
     * its window is.
     */
    private static Point titleGrip(
            final int displayId,
            final int taskId,
            final Rect window,
            final WindowFrameGeometry frame) throws IOException {
        final Rect bar = new Rect(window.left + frame.border(), window.top,
                window.right - frame.border(), window.top + frame.title());
        final Rect buttons = BoundedStateAwaiter.awaitIo(
                BoundedStateAwaiter.Reason.DISPLAY_STATE,
                STEP_TIMEOUT_MILLIS,
                POLL_MILLIS,
                () -> buttons(displayId, taskId),
                shown -> shown != null && bar.contains(shown));
        if (buttons == null || !bar.contains(buttons)) {
            throw new IOException("the frame of task " + taskId
                    + " did not show its buttons in its title bar "
                    + DesktopSelfTestGeometry.format(bar) + ": "
                    + DesktopSelfTestGeometry.format(buttons));
        }
        return new Point(gripX(bar.left, bar.right, buttons.left, buttons.right), bar.centerY());
    }

    /**
     * The middle of the wider stretch of a title bar from {@code barLeft} to {@code barRight}
     * beside its buttons, which span {@code buttonsLeft} to {@code buttonsRight}.
     */
    static int gripX(final int barLeft, final int barRight, final int buttonsLeft,
            final int buttonsRight) {
        return buttonsLeft - barLeft >= barRight - buttonsRight
                ? (barLeft + buttonsLeft) / 2 : (buttonsRight + barRight) / 2;
    }

    /** Where a frame shows all the buttons of its title bar, or null while one is not shown. */
    private static Rect buttons(final int displayId, final int taskId) throws IOException {
        final Rect all = new Rect();
        for (final String action : CONTROLS) {
            final Rect control = DesktopSelfTestWindowSuite.windowControl(displayId, taskId,
                    DesktopSelfTestWindowSuite.frameControl(taskId, action));
            if (control == null) {
                return null;
            }
            all.union(control);
        }
        return all;
    }

    /** The application's bounds in a window at {@code window} with {@code frame}. */
    private static Rect content(final WindowFrameGeometry frame, final Rect window)
            throws IOException {
        final ShellBounds content = frame.content(
                new ShellBounds(window.left, window.top, window.right, window.bottom));
        if (content == null) {
            throw new IOException("the frame " + frame + " leaves a window at "
                    + DesktopSelfTestGeometry.format(window) + " no content");
        }
        return new Rect(content.left(), content.top(), content.right(), content.bottom());
    }

    /** Where a step left the window, and what it observed, which the report shows. */
    private record Placed(Rect bounds, String detail) {
        @Override
        public String toString() {
            return detail;
        }
    }
}
