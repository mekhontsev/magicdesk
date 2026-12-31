package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Rect;
import android.os.SystemClock;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;

/** Shared task-stack queries used by self-test suites and cleanup. */
final class DesktopSelfTestTasks {
    static final long STEP_TIMEOUT_MILLIS = 10_000L;
    static final long POLL_MILLIS = 100L;

    private DesktopSelfTestTasks() {
    }

    static List<TaskStackParser.Entry> readStack() throws IOException {
        var stack = TaskStackParser.parse(ShellAccess.run("/system/bin/cmd activity stack list"));
        if (FrameworkWindowGeometry.enabled()
                && ShellAccess.windowScalePolicy() != PlatformWindowingDriver.ScalePolicy.NONE
                && stack.stream().anyMatch(DesktopSelfTestTasks::needsFootprint)) {
            // Keep the independent root order, mode and visibility. The text stack
            // reports logical bounds, not the pixels occupied by a scaled client.
            var tasks = new HashMap<Integer, FrameworkTaskSnapshot>();
            for (var task : ShellAccess.readTaskInventory(android.view.Display.INVALID_DISPLAY)) {
                if (task.windowingMode == FrameworkTaskSnapshot.WINDOWING_MODE_FREEFORM) {
                    tasks.put(task.taskId, task);
                }
            }
            stack.replaceAll(entry -> needsFootprint(entry)
                    ? withFootprint(entry, tasks.get(entry.taskId)) : entry);
        }
        return stack;
    }

    private static boolean needsFootprint(TaskStackParser.Entry entry) {
        return "freeform".equals(entry.windowingMode) && DesktopSelfTestComponents.isFixtureTask(entry);
    }

    static TaskStackParser.Entry withFootprint(TaskStackParser.Entry entry, FrameworkTaskSnapshot task) {
        // Never combine an earlier stack entry with geometry from a later placement.
        var bounds = TaskStackParser.Bounds.EMPTY;
        if (task != null && task.taskId == entry.taskId && task.displayId == entry.displayId
                && entry.packageName.equals(task.packageName)
                && DesktopSelfTestGeometry.matches(entry.bounds, task.logicalBounds)) {
            Rect r = task.bounds;
            bounds = new TaskStackParser.Bounds(r.left, r.top, r.right, r.bottom);
        }
        return new TaskStackParser.Entry(entry.rootTaskId, entry.taskId, entry.displayId,
                entry.packageName, entry.componentName, entry.topActivityName,
                entry.windowingMode, entry.activityType, bounds, entry.visible);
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
                + "/bounds=" + DesktopSelfTestGeometry.format(task.bounds);
    }

    static TaskStackParser.Entry waitForFrontTask(
            final int displayId,
            final int taskId) throws IOException {
        final long deadline = SystemClock.uptimeMillis() + STEP_TIMEOUT_MILLIS;
        List<TaskStackParser.Entry> stack;
        TaskStackParser.Entry front;
        do {
            stack = readStack();
            front = findFrontTask(stack, displayId);
            if (front != null && front.taskId == taskId) {
                return front;
            }
            BoundedStateAwaiter.pause(
                    BoundedStateAwaiter.Reason.TASK_HIERARCHY,
                    POLL_MILLIS);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new IOException("task " + taskId
                + " did not become the front application on display " + displayId
                + "; target=" + describe(findTaskById(stack, taskId))
                + ", front-app=" + describe(front));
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
