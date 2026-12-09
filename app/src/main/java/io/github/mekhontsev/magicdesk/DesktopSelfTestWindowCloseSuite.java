package io.github.mekhontsev.magicdesk;

import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.check;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.require;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestSteps.usefulMessage;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.POLL_MILLIS;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.STEP_TIMEOUT_MILLIS;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.findTaskById;
import static io.github.mekhontsev.magicdesk.DesktopSelfTestTasks.waitForTask;

import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.SystemClock;

import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Shows the desktop over a fullscreen window that Desktop selected over another window, and
 * closes windows that Desktop has just activated while the fullscreen window waits behind the
 * desktop, as a user does: through Desktop's close action, which the close button of a framed
 * window's title bar takes, and by the window's application finishing itself. Showing the
 * desktop withdraws focus from the fullscreen window's plane. The desktop then takes input focus.
 * Android plays a close transition once focus can pass on from the closing application,
 * otherwise only after its readiness timeout, with the window still in sight. The window leaves
 * promptly, its frame and root with it where Desktop frames windows, the window below takes
 * input focus, and the fullscreen window stays behind the desktop.
 */
final class DesktopSelfTestWindowCloseSuite {
    private static final String FIXTURE_CLASS = DesktopSelfTestComponents.FIXTURE_CLASS;
    private static final String PREPARE = "WINDOW-CLOSE-PREPARE";
    private static final String PREPARE_LABEL = "Select a fullscreen window over a window";
    private static final String DESKTOP = "WINDOW-CLOSE-001";
    private static final String DESKTOP_LABEL =
            "Show the desktop over a fullscreen window that Desktop selected";
    private static final String CONTROL = "WINDOW-CLOSE-002";
    private static final String CONTROL_LABEL =
            "Close a window that Desktop activated, through Desktop";
    private static final String FINISH = "WINDOW-CLOSE-003";
    private static final String FINISH_LABEL =
            "Close a window that Desktop activated as its application finishes";
    /** The stages that prepare and activate windows; the guard holds one transition per stage. */
    private static final String STAGE_FULLSCREEN = "WINDOW-CLOSE-START-FULLSCREEN";
    private static final String STAGE_WINDOW = "WINDOW-CLOSE-START-WINDOW";
    private static final String STAGE_SELECT = "WINDOW-CLOSE-SELECT-FULLSCREEN";
    private static final String STAGE_CONTROL = "WINDOW-CLOSE-START-002";
    private static final String STAGE_FINISH = "WINDOW-CLOSE-START-003";
    /**
     * How long a closing window may stay in Android's task list. Android plays a close transition
     * that never becomes ready after 5 s; a prompt close takes a fraction of that.
     */
    private static final long CLOSE_MILLIS = 3_000L;

    private DesktopSelfTestWindowCloseSuite() {
    }

    static void run(
            final Context context,
            final DesktopSelfTestResult result,
            final int displayId,
            final DesktopSelfTestGeometry geometry) throws DesktopSelfTestSteps.AbortSelfTest {
        final DesktopSessionSnapshot session = DesktopRuntimeBridge.getSessionSnapshot(displayId);
        if (session.activeWorkspaceDisplayId() != displayId || session.hostTaskId() < 0) {
            skip(result, "the desktop of display " + displayId + " is unavailable");
            return;
        }
        final DesktopSelfTestTasks.WindowPresentation presentation;
        try {
            presentation = DesktopSelfTestTasks.WindowPresentation.of(displayId);
        } catch (IOException error) {
            skip(result, "could not read how Desktop presents windows: " + usefulMessage(error));
            return;
        }
        final int hostTaskId = session.hostTaskId();
        DesktopSelfTestSteps.scenario(result, "WINDOW-CLOSE", "Window close", () -> {
            final Prepared prepared = require(result, PREPARE, PREPARE_LABEL, () -> prepare(
                    context, displayId, hostTaskId, geometry.rightWindow(), presentation));
            check(result, DESKTOP, DESKTOP_LABEL, () -> showDesktop(displayId, prepared));
            check(result, CONTROL, CONTROL_LABEL, () -> {
                final Window window = activate(context, displayId, geometry.leftWindow(),
                        presentation, prepared.peerTaskId(), STAGE_CONTROL);
                DesktopSelfTestHostObserver.stage(CONTROL);
                // The close is timed from the request: Desktop's close action can return after
                // the window has gone.
                final long started;
                final String through;
                if (window.framed()) {
                    final Rect close = DesktopSelfTestWindowSuite.awaitWindowControl(displayId,
                            window.taskId(),
                            DesktopSelfTestWindowSuite.frameControl(window.taskId(), "close"));
                    started = SystemClock.uptimeMillis();
                    DesktopSelfTestInputSuite.requireProductionPointerClick(
                            displayId, close.centerX(), close.centerY());
                    through = "its title bar";
                } else {
                    started = SystemClock.uptimeMillis();
                    DesktopSelfTestWindowSuite.requestCloseThroughDesktop(
                            displayId, window.taskId());
                    through = "Desktop's close action";
                }
                return closed(displayId, window, prepared, started) + ", through " + through;
            });
            check(result, FINISH, FINISH_LABEL, () -> {
                final Window window = activate(context, displayId, geometry.leftWindow(),
                        presentation, prepared.peerTaskId(), STAGE_FINISH);
                DesktopSelfTestHostObserver.stage(FINISH);
                final long started = SystemClock.uptimeMillis();
                DesktopSelfTestActivity.requestFinish(context, window.token());
                return closed(displayId, window, prepared, started);
            });
        }, () -> {
            DesktopSelfTestCleanup.removeFixtureTasks();
            return "fixtures closed";
        });
    }

    private static void skip(final DesktopSelfTestResult result, final String reason) {
        result.add(DesktopSelfTestResult.State.FAIL, PREPARE, PREPARE_LABEL, reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED, DESKTOP, DESKTOP_LABEL, reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED, CONTROL, CONTROL_LABEL, reason);
        result.add(DesktopSelfTestResult.State.NOT_TESTED, FINISH, FINISH_LABEL, reason);
    }

    /**
     * Starts a fullscreen window and a window above it at {@code peerBounds}, and has Desktop
     * select the fullscreen window over that window, as the taskbar does. The fullscreen window
     * then moves to the top of its own plane, which Android records as that plane's preferred
     * focus.
     */
    private static Prepared prepare(
            final Context context,
            final int displayId,
            final int hostTaskId,
            final Rect peerBounds,
            final DesktopSelfTestTasks.WindowPresentation presentation) throws IOException {
        DesktopSelfTestHostObserver.stage(STAGE_FULLSCREEN);
        final int fullscreenTaskId = launchFullscreen(displayId);
        DesktopSelfTestHostObserver.stage(STAGE_WINDOW);
        final Window peer = launch(context, displayId, peerBounds, presentation,
                DesktopSelfTestFixtureAppearance.SECONDARY);
        DesktopSelfTestHostObserver.stage(STAGE_SELECT);
        DesktopSelfTestInputSuite.focusTaskThroughDesktop(displayId, fullscreenTaskId);
        DesktopSelfTestTasks.waitForFrontTask(displayId, fullscreenTaskId);
        DesktopSelfTestInputSuite.waitForTaskInputFocus(displayId, fullscreenTaskId);
        return new Prepared(hostTaskId, fullscreenTaskId, peer.taskId());
    }

    /**
     * Shows the desktop over the prepared windows: the desktop takes input focus, and the
     * fullscreen window stays a fullscreen window behind it.
     */
    private static String showDesktop(
            final int displayId,
            final Prepared prepared) throws IOException {
        DesktopSelfTestInputSuite.showDesktopThroughRuntime(displayId, prepared.hostTaskId());
        final boolean desktopFocused = BoundedStateAwaiter.awaitIo(
                BoundedStateAwaiter.Reason.INPUT_FOCUS, STEP_TIMEOUT_MILLIS, POLL_MILLIS,
                () -> DesktopRuntimeBridge.isDesktopWindowFocused(displayId),
                focused -> focused);
        if (!desktopFocused) {
            throw new IOException("the desktop did not take input focus over fullscreen window "
                    + prepared.fullscreenTaskId() + ": "
                    + TaskInputWindowParser.describeFocus(
                            FrameworkInputSnapshotSource.readRemote(), displayId));
        }
        requireBehindDesktop(displayId, prepared, "when the desktop showed");
        return "desktop focused, fullscreen=" + prepared.fullscreenTaskId() + " behind it";
    }

    /**
     * Starts a window at {@code bounds} in its own guard {@code stage}, gives focus to
     * {@code peerTaskId}'s window and has Desktop activate the new window again, as the taskbar
     * does, which raises it to the top.
     */
    private static Window activate(
            final Context context,
            final int displayId,
            final Rect bounds,
            final DesktopSelfTestTasks.WindowPresentation presentation,
            final int peerTaskId,
            final String stage) throws IOException {
        DesktopSelfTestHostObserver.stage(stage);
        final Window window = launch(context, displayId, bounds, presentation,
                DesktopSelfTestFixtureAppearance.PRIMARY);
        DesktopSelfTestInputSuite.restoreTaskFocus(displayId, peerTaskId);
        DesktopSelfTestInputSuite.restoreTaskFocus(displayId, window.taskId());
        return window;
    }

    /**
     * Waits for the window whose close was requested at {@code started}: well before the
     * readiness timeout, its application leaves Android's task list and its windows leave the
     * screen, its frame and root go, the prepared window, which was below it, takes input focus,
     * and the fullscreen window stays behind the desktop. Android removes a closing task before
     * its close transition is ready, but the window stays on screen until the transition plays.
     */
    private static String closed(
            final int displayId,
            final Window window,
            final Prepared prepared,
            final long started) throws IOException {
        final Remains remains = BoundedStateAwaiter.awaitIo(
                BoundedStateAwaiter.Reason.TASK_REMOVAL, CLOSE_MILLIS, POLL_MILLIS,
                () -> remains(window.taskId()), Remains::gone);
        final long closedMillis = SystemClock.uptimeMillis() - started;
        if (!remains.gone()) {
            throw new IOException("window " + window.taskId() + " stayed " + remains + " "
                    + closedMillis + " ms after it closed");
        }
        if (window.framed()) {
            final String stack = BoundedStateAwaiter.awaitIo(
                    BoundedStateAwaiter.Reason.TASK_REMOVAL, STEP_TIMEOUT_MILLIS, POLL_MILLIS,
                    DesktopSelfTestTasks::readStackText,
                    listed -> !lists(listed, window.rootTaskId())
                            && !lists(listed, window.frameTaskId()));
            if (lists(stack, window.rootTaskId()) || lists(stack, window.frameTaskId())) {
                throw new IOException("window " + window.taskId() + " closed in " + closedMillis
                        + " ms, but its root " + window.rootTaskId() + " or frame "
                        + window.frameTaskId() + " remained");
            }
        }
        DesktopSelfTestInputSuite.waitForTaskInputFocus(displayId, prepared.peerTaskId());
        requireBehindDesktop(displayId, prepared, "when window " + window.taskId() + " closed");
        return "task=" + window.taskId() + " closed in " + closedMillis + " ms"
                + (window.framed() ? " with frame " + window.frameTaskId()
                        + " and root " + window.rootTaskId() : "")
                + ", focus=" + prepared.peerTaskId()
                + ", fullscreen=" + prepared.fullscreenTaskId() + " behind the desktop";
    }

    /** What remains of task {@code taskId}: its entry in Android's task list and on screen. */
    private static Remains remains(final int taskId) throws IOException {
        final TaskStackParser.Entry task = findTaskById(DesktopSelfTestTasks.readStack(), taskId);
        final String dump = FrameworkInputSnapshotSource.readRemote();
        if (!TaskInputWindowParser.hasDispatcherState(dump)) {
            // An incomplete snapshot is no evidence that the windows are gone.
            return new Remains(task, -1);
        }
        int windows = 0;
        for (final TaskInputWindowParser.Entry entry : TaskInputWindowParser.findTaskWindows(dump, taskId)) {
            if (!entry.hasConfig("NOT_VISIBLE")) {
                windows++;
            }
        }
        return new Remains(task, windows);
    }

    /** Fails unless the fullscreen window is still a fullscreen task behind the desktop. */
    private static void requireBehindDesktop(
            final int displayId,
            final Prepared prepared,
            final String when) throws IOException {
        final int taskId = prepared.fullscreenTaskId();
        final String stack = DesktopSelfTestTasks.readStackText();
        final TaskStackParser.Entry task = findTaskById(TaskStackParser.parse(stack), taskId);
        if (task == null) {
            throw new IOException("fullscreen window " + taskId + " closed " + when);
        }
        if (!"fullscreen".equals(task.windowingMode)) {
            throw new IOException("fullscreen window " + taskId + " became "
                    + task.windowingMode + " " + when);
        }
        final int order = order(stack, displayId, prepared.hostTaskId(), taskId);
        if (order != 1) {
            throw new IOException(order < 0
                    ? "desktop host " + prepared.hostTaskId() + " is not listed " + when
                    : "fullscreen window " + taskId + " came in front of the desktop " + when);
        }
    }

    /**
     * Orders two tasks on {@code displayId} as Android lists them, from the top across task
     * areas: 1 when {@code upperTaskId} is above {@code lowerTaskId}, 0 when below, -1 when
     * either is not listed. Android keeps a fullscreen task in its plane visible while the
     * desktop host covers it from another task area, so visibility does not order them.
     */
    static int order(
            final String stack,
            final int displayId,
            final int upperTaskId,
            final int lowerTaskId) {
        if (stack == null) {
            return -1;
        }
        int upper = -1;
        int lower = -1;
        final List<TaskStackParser.Entry> tasks = TaskStackParser.parse(stack);
        for (int index = 0; index < tasks.size(); index++) {
            final TaskStackParser.Entry task = tasks.get(index);
            if (task.displayId != displayId) {
                continue;
            }
            if (task.taskId == upperTaskId && upper < 0) {
                upper = index;
            }
            if (task.taskId == lowerTaskId && lower < 0) {
                lower = index;
            }
        }
        return upper < 0 || lower < 0 ? -1 : upper < lower ? 1 : 0;
    }

    /** Whether Android's task list {@code stack} lists {@code taskId}, as a root or a task. */
    static boolean lists(final String stack, final int taskId) {
        return stack != null && taskId >= 0 && Pattern.compile(
                "(?m)(?:RootTask id=|^\\s*taskId=)" + taskId + "\\b").matcher(stack).find();
    }

    /**
     * Starts a fullscreen fixture window through Desktop and returns its task. Its first frame
     * marker names freeform windows only; Desktop's selection then waits for its input focus.
     */
    private static int launchFullscreen(final int displayId) throws IOException {
        final String token = "close-fullscreen-" + Long.toHexString(System.nanoTime());
        final Intent intent = TaskDisplayAreaLaunchCommand.createSelfTestIntent(
                displayId, token, false, DesktopSelfTestFixtureAppearance.TRANSITION);
        final int taskId = MagicDeskRuntime.launchFullscreenTask(
                displayId, intent, DesktopTaskDensity.INHERIT);
        waitForTask(displayId, taskId,
                task -> task.visible && "fullscreen".equals(task.windowingMode));
        return taskId;
    }

    /** Starts a fixture window at {@code bounds} on the desktop. */
    private static Window launch(
            final Context context,
            final int displayId,
            final Rect bounds,
            final DesktopSelfTestTasks.WindowPresentation presentation,
            final DesktopSelfTestFixtureAppearance appearance) throws IOException {
        DesktopSelfTestFixtureState.clearLaunchMarkers(context);
        final String token = "close-" + Long.toHexString(System.nanoTime());
        final DesktopTaskLaunchProbe.Observation observation =
                DesktopSelfTestTasks.launchWindowedAndObserve(displayId, bounds, FIXTURE_CLASS,
                        TaskDisplayAreaLaunchCommand.createSelfTestIntent(
                                displayId, token, false, appearance));
        DesktopSelfTestFixtureState.awaitFirstFrame(context, token, displayId);
        final TaskStackParser.Entry shown = waitForTask(displayId, observation.taskId,
                task -> task.visible && presentation.floating(task)
                        && DesktopSelfTestGeometry.matches(task.bounds, bounds));
        return new Window(shown.taskId, token, shown.rootTaskId,
                shown.isFramedWindow() ? shown.frameTaskId : -1);
    }

    /** The desktop host, the fullscreen window Desktop selected and the window below it. */
    private record Prepared(int hostTaskId, int fullscreenTaskId, int peerTaskId) {
        @Override public String toString() {
            return "fullscreen=" + fullscreenTaskId + " selected over window=" + peerTaskId;
        }
    }

    /** A closing window's task in Android's task list, if listed, and its visible input windows. */
    private record Remains(TaskStackParser.Entry task, int windows) {
        boolean gone() {
            return task == null && windows == 0;
        }

        @Override public String toString() {
            final String listed = task == null ? ""
                    : task.visible ? "listed in sight" : "listed";
            final String shown = windows == 0 ? "" : windows < 0 ? "with unknown input windows"
                    : "on screen with " + windows + " window" + (windows == 1 ? "" : "s");
            return listed.isEmpty() || shown.isEmpty() ? listed + shown : listed + " and " + shown;
        }
    }

    /** A window: its application task, the fixture's token, and its root and frame if framed. */
    private record Window(int taskId, String token, int rootTaskId, int frameTaskId) {
        boolean framed() {
            return frameTaskId >= 0;
        }

        @Override public String toString() {
            return "task=" + taskId + (framed()
                    ? ", root=" + rootTaskId + ", frame=" + frameTaskId : "");
        }
    }
}
