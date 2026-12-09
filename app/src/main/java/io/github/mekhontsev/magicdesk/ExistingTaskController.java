package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class ExistingTaskController {
    private static final String TAG = "MagicDeskTaskReuse";
    private static final String MODE_FREEFORM = "freeform";
    private static final long TASK_STATE_TIMEOUT_MILLIS = 6000;
    private static final long TASK_STATE_POLL_MILLIS = 100;

    private ExistingTaskController() {
    }

    static ReuseResult reuseFullscreen(int userId, AppLaunchTarget target, int displayId,
            int preferredTaskId, int densityDpi) throws IOException {
        return reuseIfExists(userId, target, displayId, false, null, preferredTaskId, densityDpi);
    }

    static ReuseResult reuseWindowed(int userId, AppLaunchTarget target, int displayId, Rect bounds,
            int preferredTaskId, int densityDpi) throws IOException {
        return reuseIfExists(userId, target, displayId, true, bounds, preferredTaskId, densityDpi);
    }

    private static ReuseResult reuseIfExists(int userId, AppLaunchTarget target, int targetDisplayId,
            boolean targetFreeform, Rect targetBounds, int preferredTaskId, int densityDpi) throws IOException {
        TaskRepository.TaskEntry task = preferredTaskId > 0
                ? findMatchingTask(userId, target, preferredTaskId)
                : findBestTask(userId, target, targetDisplayId, targetFreeform);
        if (task == null) {
            Log.i(TAG, "no existing task package=" + target.packageName);
            return ReuseResult.notFound();
        }
        if (preferredTaskId > 0
                && (task.displayId != targetDisplayId
                        || !matchesWindowingMode(task, targetFreeform))) {
            throw new IOException(
                    "preferred task " + preferredTaskId
                            + " is not in the requested desktop topology");
        }
        final int originalDisplayId = task.displayId;

        final boolean nativeDesktop = targetFreeform && !DesktopDisplayDrivers.hasActiveWorkspace(targetDisplayId)
                && NativeDesktopController.shouldUse();
        try (WindowedTaskLaunchLease launchLease = WindowedTaskLaunchLease.acquire(targetDisplayId)) {
            if (targetFreeform) launchLease.noteFreeformTask(task.taskId);
            Log.i(TAG, "found package=" + target.packageName
                    + " rootTask=" + task.rootTaskId
                    + " task=" + task.taskId
                    + " display=" + task.displayId
                    + " mode=" + task.windowingMode
                    + " targetDisplay=" + targetDisplayId
                    + " targetFreeform=" + targetFreeform
                    + " nativeDesktop=" + nativeDesktop);
            if (nativeDesktop) {
                NativeDesktopController.requireAvailable();
            }
            boolean taskIsFreeform =
                    MODE_FREEFORM.equals(task.windowingMode);
            boolean taskIsFullscreen = task.isFullscreen();
            boolean movedAsFreeform = false;
            boolean movedDisplay = false;
            if (task.displayId != targetDisplayId) {
                final var source = TaskRepository.findLiveTask(task.displayId, task.taskId);
                if (source == null || source.userId != userId || !target.matchesTask(
                        source.packageName, source.componentName, source.topActivityName)) {
                    throw new IOException("source task moved or changed before transfer");
                }
                ApplicationTaskPlacement.release(source);
                if (targetFreeform) {
                    DesktopTaskTransfer.moveFreeform(task.taskId, task.displayId, targetDisplayId,
                            resolveTargetBounds(targetDisplayId, targetBounds), densityDpi);
                } else {
                    DesktopTaskTransfer.moveFullscreen(task.taskId, task.displayId, targetDisplayId, densityDpi);
                }
                movedAsFreeform = targetFreeform;
                task = waitForTaskDisplay(task.taskId, targetDisplayId);
                movedDisplay = true;
                taskIsFreeform =
                        MODE_FREEFORM.equals(task.windowingMode);
                taskIsFullscreen = task.isFullscreen();
            }

            if (nativeDesktop) {
                if (!taskIsFreeform && !movedAsFreeform) {
                    NativeDesktopController.moveTaskToDesktop(task.taskId);
                    waitForTaskState(task.taskId, targetDisplayId, MODE_FREEFORM);
                }
                if (targetBounds != null
                        && !movedAsFreeform
                        && (!taskIsFreeform || movedDisplay)) {
                    setBounds(targetDisplayId, task.taskId, targetBounds);
                }
                setCaptionInsetExcluded(task.taskId, targetDisplayId, false);
            } else if (targetFreeform
                    && taskIsFullscreen
                    && !movedAsFreeform) {
                Log.i(TAG, "convert fullscreen to freeform task=" + task.taskId);
                setFreeform(
                        task.taskId,
                        targetDisplayId,
                        targetBounds,
                        densityDpi);
                // Remembered maximized bounds return it as a captionless window.
                waitForDesktopWindow(task.taskId, targetDisplayId);
            }

            if (targetFreeform) {
                final var reused = TaskRepository.findLiveTask(targetDisplayId, task.taskId);
                if (reused == null || reused.userId != userId || !target.matchesTask(
                        reused.packageName, reused.componentName, reused.topActivityName)) {
                    throw new IOException("reused task disappeared or changed");
                }
                if (!ApplicationTaskPlacement.isManaged(reused)
                        && !MagicDeskRuntime.attachWindowedTask(targetDisplayId, task.taskId,
                                reused.hasBounds() ? reused.bounds : resolveTargetBounds(targetDisplayId, targetBounds),
                                densityDpi)) {
                    throw new IOException("could not claim reused window");
                }
            }
            return ReuseResult.reused(
                    task.taskId, task.packageName, originalDisplayId);
        }
    }


    private static TaskRepository.TaskEntry waitForTaskDisplay(final int taskId, final int displayId)
            throws IOException {
        final TaskRepository.TaskEntry task = BoundedStateAwaiter.awaitIo(
                BoundedStateAwaiter.Reason.TASK_DISPLAY,
                TASK_STATE_TIMEOUT_MILLIS,
                TASK_STATE_POLL_MILLIS,
                () -> findTask(displayId, taskId),
                current -> current != null
                        && current.displayId == displayId);
        if (task != null && task.displayId == displayId) {
            return task;
        }
        throw new IOException("task " + taskId
                + " did not move to display " + displayId);
    }

    private static void waitForTaskState(final int taskId, final int displayId,
            final String windowingMode) throws IOException {
        final TaskRepository.TaskEntry task = BoundedStateAwaiter.awaitIo(
                BoundedStateAwaiter.Reason.TASK_WINDOWING_MODE,
                TASK_STATE_TIMEOUT_MILLIS,
                TASK_STATE_POLL_MILLIS,
                () -> findTask(displayId, taskId),
                current -> current != null
                        && current.displayId == displayId
                        && windowingMode.equals(current.windowingMode));
        if (task != null
                && task.displayId == displayId
                && windowingMode.equals(task.windowingMode)) {
            return;
        }
        throw new IOException("task " + taskId
                + " did not enter " + windowingMode
                + " mode on display " + displayId);
    }

    private static void waitForDesktopWindow(final int taskId, final int displayId)
            throws IOException {
        final TaskRepository.TaskEntry task = BoundedStateAwaiter.awaitIo(
                BoundedStateAwaiter.Reason.TASK_WINDOWING_MODE,
                TASK_STATE_TIMEOUT_MILLIS,
                TASK_STATE_POLL_MILLIS,
                () -> findTask(displayId, taskId),
                current -> current != null
                        && current.displayId == displayId
                        && matchesWindowingMode(current, true));
        if (task != null && task.displayId == displayId
                && matchesWindowingMode(task, true)) {
            return;
        }
        throw new IOException("task " + taskId
                + " did not become a desktop window on display " + displayId);
    }

    private static void setFreeform(
            final int taskId,
            final int displayId,
            final Rect targetBounds,
            final int densityDpi)
            throws IOException {
        final Rect bounds = resolveTargetBounds(displayId, targetBounds);
        if (!MagicDeskRuntime.attachWindowedTask(
                displayId, taskId, bounds, densityDpi)) {
            throw new IOException(
                    "could not attach task " + taskId
                            + " as a desktop window on display " + displayId);
        }
    }

    private static Rect resolveTargetBounds(
            final int displayId,
            final Rect targetBounds) throws IOException {
        return targetBounds == null || targetBounds.isEmpty()
                ? FloatingWindowController.getDefaultWindowBounds(displayId)
                : new Rect(targetBounds);
    }

    private static void setBounds(
            final int displayId,
            final int taskId,
            final Rect bounds) throws IOException {
        ShellAccess.resizeTaskBounds(displayId, taskId, bounds);
    }

    private static void setCaptionInsetExcluded(final int taskId, final int displayId,
            final boolean excluded) throws IOException {
        runCommand(TaskRepository.createCaptionInsetsCommand(
                displayId, taskId, excluded));
    }

    private static TaskRepository.TaskEntry findBestTask(
            final int userId, final AppLaunchTarget target,
            final int targetDisplayId,
            final boolean targetFreeform) throws IOException {
        final List<TaskRepository.TaskEntry> tasks = findTasks(userId, target);
        if (tasks.isEmpty()) {
            return null;
        }

        for (final TaskRepository.TaskEntry task : tasks) {
            if (task.displayId == targetDisplayId && matchesWindowingMode(task, targetFreeform)) {
                return task;
            }
        }
        for (final TaskRepository.TaskEntry task : tasks) {
            if (task.displayId == targetDisplayId) {
                return task;
            }
        }
        for (final TaskRepository.TaskEntry task : tasks) {
            if (matchesWindowingMode(task, targetFreeform)) {
                return task;
            }
        }
        return tasks.get(0);
    }

    private static TaskRepository.TaskEntry findMatchingTask(
            final int userId, final AppLaunchTarget target,
            final int taskId) throws IOException {
        final TaskRepository.TaskEntry task = findTask(-1, taskId);
        return matches(task, userId, target) ? task : null;
    }

    private static boolean matches(TaskRepository.TaskEntry task, int userId, AppLaunchTarget target) {
        return task != null && userId >= 0 && task.userId == userId && target.matchesTask(task);
    }

    /**
     * Applications as Desktop presents them: a window that MagicDesk frames is its application
     * task, and its frame task is no application of its own.
     */
    private static List<TaskRepository.TaskEntry> findTasks(final int userId, final AppLaunchTarget target)
            throws IOException {
        ensureOffMainThread();
        final List<TaskRepository.TaskEntry> result = new ArrayList<>();
        for (final TaskRepository.TaskEntry task
                : TaskRepository.parseTasks(ShellAccess.readTaskInventory(-1), -1)) {
            if (matches(task, userId, target)) result.add(task);
        }
        return result;
    }

    private static TaskRepository.TaskEntry findTask(final int displayId, final int taskId) throws IOException {
        ensureOffMainThread();
        return TaskRepository.findLiveTask(displayId, taskId);
    }

    /**
     * Whether a task has the requested presentation: a Desktop window, which floats, is framed
     * by MagicDesk or is maximized without a caption, or a fullscreen application.
     */
    private static boolean matchesWindowingMode(final TaskRepository.TaskEntry task,
            final boolean targetFreeform) {
        return targetFreeform ? task.isDesktopWindow() : task.isFullscreen();
    }

    private static String runCommand(final String command) throws IOException {
        ensureOffMainThread();
        return ShellAccess.run(command);
    }

    private static void ensureOffMainThread() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException(
                    "task reuse commands must not run on the main thread");
        }
    }

    static final class ReuseResult {
        final boolean found;
        final int taskId;
        final String packageName;
        final int originalDisplayId;

        private ReuseResult(
                final boolean found,
                final int taskId,
                final String packageName,
                final int originalDisplayId) {
            this.found = found;
            this.taskId = taskId;
            this.packageName = packageName;
            this.originalDisplayId = originalDisplayId;
        }

        static ReuseResult reused(
                final int taskId,
                final String packageName,
                final int originalDisplayId) {
            return new ReuseResult(
                    true, taskId, packageName, originalDisplayId);
        }

        static ReuseResult notFound() {
            return new ReuseResult(false, -1, null, -1);
        }
    }
}
