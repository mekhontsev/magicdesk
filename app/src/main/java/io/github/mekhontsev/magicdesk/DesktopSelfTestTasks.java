package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Rect;
import android.os.SystemClock;

import java.io.IOException;
import java.util.List;

/** Shared task-stack queries used by self-test suites and cleanup. */
final class DesktopSelfTestTasks {
    static final long STEP_TIMEOUT_MILLIS = 10_000L;
    static final long POLL_MILLIS = 100L;

    private DesktopSelfTestTasks() {
    }

    /**
     * Whether {@code task} is a captionless maximized window: its own MULTI_WINDOW root, or a
     * window that MagicDesk frames with neither title bar nor border.
     */
    static boolean isCaptionlessWindow(final TaskStackParser.Entry task) {
        if (task.isFramedWindow()) {
            return WindowFrameGeometry.NONE.equals(task.frameGeometry());
        }
        return TaskRepository.MULTI_WINDOW_MODE.equals(task.windowingMode)
                && task.rootTaskId == task.taskId;
    }

    /**
     * How Desktop presents the windows of a display. While Desktop frames windows, every window
     * is framed: a floating window with the session's title bar and border. Otherwise a floating
     * window is freeform. While the title strip hosts window controls, a window filling the work
     * area is captionless instead: framed with neither title bar nor border, or its own
     * MULTI_WINDOW root.
     */
    static final class WindowPresentation {
        private final Rect mCaptionlessBounds;
        private final Rect mMaximizedBounds;
        private final WindowFrameGeometry mFrame;

        private WindowPresentation(final Rect captionlessBounds, final Rect maximizedBounds,
                final WindowFrameGeometry frame) {
            mCaptionlessBounds = captionlessBounds;
            mMaximizedBounds = maximizedBounds;
            mFrame = frame;
        }

        static WindowPresentation of(final int displayId) throws IOException {
            final WindowFrameGeometry frame = windowFrame(displayId);
            final boolean captionless = DesktopSelfTestWindowSuite.captionlessWindows(displayId);
            if (!captionless && frame == null) {
                return new WindowPresentation(null, null, null);
            }
            final Rect workArea = DesktopRuntimeBridge.getDesktopWorkAreaBounds(displayId);
            if (workArea == null || workArea.isEmpty()) {
                throw new IOException("desktop work area is unavailable");
            }
            return new WindowPresentation(captionless ? new Rect(workArea) : null,
                    new Rect(workArea), frame);
        }

        /**
         * The title bar and border with which Desktop frames the windows of {@code displayId},
         * or null while it frames none. The setup audit decides it after Desktop starts; a
         * framing still undecided after the step timeout fails the stage.
         */
        static WindowFrameGeometry windowFrame(final int displayId) throws IOException {
            final WindowFraming framing = BoundedStateAwaiter.awaitUnchecked(
                    BoundedStateAwaiter.Reason.RUNTIME_READY,
                    STEP_TIMEOUT_MILLIS,
                    POLL_MILLIS,
                    () -> MagicDeskRuntime.windowFraming(displayId),
                    current -> current != null && current.decided());
            if (framing == null || !framing.decided()) {
                throw new IOException("Desktop did not decide whether it frames windows on display "
                        + displayId + ": " + framing);
            }
            return framing.style();
        }

        /** Whether Desktop frames the windows of this display. */
        boolean framesWindows() {
            return mFrame != null;
        }

        /** The title bar and border of the session's floating windows, or null without frames. */
        WindowFrameGeometry frame() {
            return mFrame;
        }

        /** Whether {@code task} is a window presented as its bounds call for. */
        boolean presents(final TaskStackParser.Entry task) {
            if (task.bounds == null || task.bounds.isEmpty()) {
                return false;
            }
            return DesktopSelfTestGeometry.matches(task.bounds, mMaximizedBounds)
                    ? maximized(task) : floating(task);
        }

        /**
         * Whether {@code task} is a window filling the work area as this display presents one:
         * captionless while the title strip hosts window controls; otherwise framed by its title
         * bar alone, without the border it would not need, or freeform while Desktop frames no
         * window.
         */
        boolean maximized(final TaskStackParser.Entry task) {
            if (mCaptionlessBounds != null) {
                return captionless(task);
            }
            return mFrame != null
                    ? new WindowFrameGeometry(mFrame.title(), 0).equals(task.frameGeometry())
                    : floating(task);
        }

        /**
         * Whether {@code task} is a floating window as this display presents one: framed with
         * the session's title bar and border, or freeform while Desktop frames no window.
         */
        boolean floating(final TaskStackParser.Entry task) {
            return mFrame != null
                    ? mFrame.equals(task.frameGeometry())
                    : "freeform".equals(task.windowingMode) && !task.isFramedWindow();
        }

        /** Whether {@code task} is a captionless maximized window as this display presents one. */
        boolean captionless(final TaskStackParser.Entry task) {
            return task.isFramedWindow() == (mFrame != null) && isCaptionlessWindow(task);
        }

        /**
         * The bounds of the application of a window at {@code window}: inside the frame that this
         * display gives a window there, or the window's own bounds without one.
         */
        Rect applicationBounds(final Rect window) {
            if (mFrame == null) {
                return new Rect(window);
            }
            final WindowFrameGeometry geometry = window.equals(mCaptionlessBounds)
                    ? WindowFrameGeometry.NONE
                    : window.equals(mMaximizedBounds)
                    ? new WindowFrameGeometry(mFrame.title(), 0) : mFrame;
            return ShellWindowFrames.content(window, geometry);
        }

        /**
         * The windowing mode of the application task of a window at {@code bounds}: a framed
         * window's application is in its MULTI_WINDOW window root.
         */
        int windowingMode(final Rect bounds) {
            return mFrame != null
                    || mCaptionlessBounds != null && mCaptionlessBounds.equals(bounds)
                    ? FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW
                    : FrameworkTaskSnapshot.WINDOWING_MODE_FREEFORM;
        }
    }

    static List<TaskStackParser.Entry> readStack() throws IOException {
        return TaskStackParser.parse(readStackText());
    }

    /**
     * Android's task list as text, for checks that need what the parsed entries fold away,
     * such as the root task that holds a framed window.
     */
    static String readStackText() throws IOException {
        return ShellAccess.run("/system/bin/cmd activity stack list");
    }

    static TaskStackParser.Entry waitForTask(
            final int displayId,
            final String className,
            final TaskPredicate predicate) throws IOException {
        final long deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MILLIS;
        TaskStackParser.Entry lastObserved = null;
        do {
            final var stack = readStack();
            final TaskStackParser.Entry task = findTask(
                    stack, displayId, className, predicate);
            if (task != null) {
                return task;
            }
            lastObserved = findTask(stack, displayId, className);
            BoundedStateAwaiter.pause(
                    BoundedStateAwaiter.Reason.TASK_APPEARANCE,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("task " + className
                + " did not reach the expected state on display " + displayId
                + "; last=" + describe(lastObserved));
    }

    static TaskStackParser.Entry waitForTask(
            final int displayId,
            final int taskId,
            final TaskPredicate predicate) throws IOException {
        final long deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MILLIS;
        TaskStackParser.Entry lastObserved = null;
        do {
            final var stack = readStack();
            lastObserved = findTaskById(stack, taskId);
            if (lastObserved != null
                    && lastObserved.displayId == displayId
                    && (predicate == null || predicate.test(lastObserved))) {
                return lastObserved;
            }
            BoundedStateAwaiter.pause(
                    BoundedStateAwaiter.Reason.TASK_APPEARANCE,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("task " + taskId
                + " did not reach the expected state on display " + displayId
                + "; last=" + describe(lastObserved));
    }

    static DesktopSelfTestTaskHierarchy.Snapshot waitForStableFullscreenTask(
            final int displayId,
            final int taskId,
            final int expectedFeatureId) throws IOException {
        final long deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MILLIS;
        DesktopSelfTestTaskHierarchy.Snapshot lastObserved = null;
        do {
            lastObserved = DesktopSelfTestTaskHierarchy.inspect(
                    displayId, taskId);
            if (lastObserved != null
                    && lastObserved.displayId == displayId
                    && lastObserved.windowingMode == 1
                    && lastObserved.featureId == expectedFeatureId) {
                return lastObserved;
            }
            BoundedStateAwaiter.pause(
                    BoundedStateAwaiter.Reason.TASK_HIERARCHY,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("task " + taskId
                + " did not remain fullscreen in feature "
                + expectedFeatureId + " on display " + displayId
                + "; last=" + lastObserved);
    }

    private static String describe(final TaskStackParser.Entry task) {
        if (task == null) {
            return "absent";
        }
        return "task=" + task.taskId
                + "/display=" + task.displayId
                + "/mode=" + task.windowingMode
                + "/" + (task.visible ? "visible" : "hidden")
                + "/bounds=" + DesktopSelfTestGeometry.format(task.bounds)
                + (task.isFramedWindow()
                        ? "/frame=" + task.frameTaskId + "/content="
                                + DesktopSelfTestGeometry.format(task.contentBounds)
                        : "");
    }

    static TaskStackParser.Entry waitForFrontTask(
            final int displayId,
            final int taskId) throws IOException {
        final long deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MILLIS;
        do {
            final TaskStackParser.Entry front = findFrontTask(
                    readStack(),
                    displayId);
            if (front != null && front.taskId == taskId) {
                return front;
            }
            BoundedStateAwaiter.pause(
                    BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("task " + taskId
                + " did not receive front focus on display " + displayId);
    }

    static TaskStackParser.Entry waitForDesktopHostFront(
            final int displayId,
            final int taskId) throws IOException {
        final long deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MILLIS;
        TaskStackParser.Entry lastHost = null;
        TaskStackParser.Entry lastApp = null;
        do {
            final var stack = readStack();
            lastHost = findTaskById(stack, taskId);
            lastApp = findFrontTask(stack, displayId);
            if (lastHost != null
                    && lastHost.displayId == displayId
                    && lastHost.visible
                    && (lastHost.isHome()
                            ? lastApp == null
                            : lastApp != null
                                    && lastApp.taskId == taskId)) {
                return lastHost;
            }
            BoundedStateAwaiter.pause(
                    BoundedStateAwaiter.Reason.INPUT_FOCUS,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("desktop host " + taskId
                + " did not become the front desktop task on display "
                + displayId + "; host=" + describe(lastHost)
                + ", front-app=" + describe(lastApp));
    }

    static String waitForReadyDesktopHost(
            final int displayId,
            final int taskId) throws IOException {
        // Every desktop host is a HOME task; phone uses primary HOME while
        // external drivers use a display-local secondary HOME.
        waitForDesktopHostFront(displayId, taskId);
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        do {
            if (DesktopRuntimeBridge.isDesktopReadyOnDisplay(displayId)
                    && DesktopRuntimeBridge.isTaskbarVisibleOnDisplay(
                            displayId)) {
                return "host=" + taskId + ", taskbar=visible";
            }
            BoundedStateAwaiter.pause(
                    BoundedStateAwaiter.Reason.TASK_VISIBILITY,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException(
                "desktop host returned without a visible taskbar");
    }

    static String waitForDesktopHostAboveTasks(
            final int displayId,
            final int hostTaskId,
            final int... lowerTaskIds) throws IOException {
        final long deadline = SystemClock.uptimeMillis()
                + STEP_TIMEOUT_MILLIS;
        String lastOrder = "unavailable";
        do {
            final List<TaskStackParser.Entry> tasks = readStack();
            final int hostIndex = indexOfTask(
                    tasks, displayId, hostTaskId);
            boolean ordered = hostIndex >= 0 && tasks.get(hostIndex).visible;
            final StringBuilder order = new StringBuilder()
                    .append("host=").append(hostTaskId)
                    .append('@').append(hostIndex);
            if (lowerTaskIds != null) {
                for (final int lowerTaskId : lowerTaskIds) {
                    final int lowerIndex = indexOfTask(
                            tasks, displayId, lowerTaskId);
                    order.append(", task=").append(lowerTaskId)
                            .append('@').append(lowerIndex);
                    ordered &= lowerIndex > hostIndex;
                }
            }
            lastOrder = order.toString();
            if (ordered
                    && DesktopRuntimeBridge.isDesktopReadyOnDisplay(displayId)
                    && DesktopRuntimeBridge.isTaskbarVisibleOnDisplay(
                            displayId)) {
                return lastOrder + ", taskbar=visible";
            }
            BoundedStateAwaiter.pause(
                    BoundedStateAwaiter.Reason.TASK_HIERARCHY,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("desktop host did not settle above concealed "
                + "tasks on display " + displayId + "; " + lastOrder);
    }

    private static int indexOfTask(
            final List<TaskStackParser.Entry> tasks,
            final int displayId,
            final int taskId) {
        for (int index = 0; index < tasks.size(); index++) {
            final TaskStackParser.Entry task = tasks.get(index);
            if (task.displayId == displayId && task.taskId == taskId) {
                return index;
            }
        }
        return -1;
    }

    static void sendSystemBack(final int displayId) throws IOException {
        DisplayOperations.sendKeys(displayId, android.view.KeyEvent.KEYCODE_BACK);
    }

    static DesktopTaskLaunchProbe.Observation launchWindowedAndObserve(
            final int displayId,
            final Rect bounds,
            final String fixtureClass,
            final Intent launchIntent) throws IOException {
        final ComponentName component = launchIntent == null
                ? null : launchIntent.getComponent();
        if (component == null) {
            throw new IOException("test window component is unavailable");
        }
        if (!hasClass(component.flattenToShortString(), fixtureClass)) {
            throw new IOException("unexpected test window component: "
                    + component.flattenToShortString());
        }
        try (DesktopTaskLaunchProbe probe =
                     DesktopTaskLaunchProbe.open(-1, component)) {
            final int launchedTaskId = MagicDeskRuntime.launchWindowedTask(
                    displayId,
                    launchIntent,
                    bounds,
                    DesktopTaskDensity.INHERIT);
            final DesktopTaskLaunchProbe.Observation observation =
                    probe.awaitObservation();
            if (observation.displayId != displayId
                    || (launchedTaskId >= 0
                            && observation.taskId != launchedTaskId)) {
                throw new IOException(
                        "test window launch identity mismatch: expected task="
                                + launchedTaskId + "/display=" + displayId
                                + ", observed=" + observation);
            }
            return observation;
        }
    }

    static void waitForTaskAbsent(final int taskId) throws IOException {
        final long deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MILLIS;
        do {
            if (findTaskById(
                    readStack(),
                    taskId) == null) {
                return;
            }
            BoundedStateAwaiter.pause(
                    BoundedStateAwaiter.Reason.TASK_VISIBILITY,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("task " + taskId + " remained after close");
    }

    static TaskStackParser.Entry findTaskById(
            final List<TaskStackParser.Entry> stack,
            final int taskId) {
        for (final TaskStackParser.Entry task : stack) {
            if (task.taskId == taskId) {
                return task;
            }
        }
        return null;
    }

    static TaskStackParser.Entry findFrontTask(
            final List<TaskStackParser.Entry> stack,
            final int displayId) {
        for (final TaskStackParser.Entry task : stack) {
            if (task.displayId == displayId
                    && task.visible
                    && !task.isHome()
                    && !isInfrastructureTask(task)) {
                return task;
            }
        }
        return null;
    }

    private static boolean isInfrastructureTask(
            final TaskStackParser.Entry task) {
        return DesktopInfrastructureTasks.isComponentName(task.componentName)
                || DesktopInfrastructureTasks.isComponentName(
                        task.topActivityName);
    }

    static TaskStackParser.Entry findTask(
            final List<TaskStackParser.Entry> stack,
            final int displayId,
            final String className) {
        return findTask(stack, displayId, className, null);
    }

    static TaskStackParser.Entry findTask(
            final List<TaskStackParser.Entry> stack,
            final int displayId,
            final String className,
            final TaskPredicate predicate) {
        for (final TaskStackParser.Entry task : stack) {
            if (task.displayId == displayId
                    && (hasClass(task.componentName, className)
                            || hasClass(task.topActivityName, className))
                    && (predicate == null || predicate.test(task))) {
                return task;
            }
        }
        return null;
    }

    static TaskStackParser.Entry findTaskOnAnyDisplay(
            final List<TaskStackParser.Entry> stack,
            final String className) {
        for (final TaskStackParser.Entry task : stack) {
            if (hasClass(task.componentName, className)
                    || hasClass(task.topActivityName, className)) {
                return task;
            }
        }
        return null;
    }

    static TaskStackParser.Entry findDesktopTaskOnAnyDisplay(
            final List<TaskStackParser.Entry> stack) {
        for (final TaskStackParser.Entry task : stack) {
            if (DesktopSelfTestComponents.isDesktopTask(task)) {
                return task;
            }
        }
        return null;
    }

    static boolean hasClass(
            final String component,
            final String className) {
        return ComponentNames.matches(component, DesktopSelfTestComponents.PACKAGE_NAME, className);
    }

    interface TaskPredicate {
        boolean test(TaskStackParser.Entry task);
    }
}
