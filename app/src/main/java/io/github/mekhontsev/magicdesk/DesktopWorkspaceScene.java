package io.github.mekhontsev.magicdesk;

import java.util.List;
import java.util.Set;

/** Visible workspace content, independent of task ownership and input focus. */
enum DesktopWorkspaceScene {
    HOME,
    FREEFORM,
    FULLSCREEN,
    UNKNOWN;

    static DesktopWorkspaceScene resolve(final List<TaskRepository.TaskEntry> tasks) {
        return resolve(tasks, -1, Set.of());
    }

    /**
     * The scene of Desktop's own windows, as an ownership-scoped list holds them; its captionless
     * windows are windows too.
     */
    static DesktopWorkspaceScene resolve(
            final List<TaskRepository.TaskEntry> tasks, final int excludedTaskId) {
        final Set<Integer> captionless = new java.util.HashSet<>();
        if (tasks != null) {
            for (final TaskRepository.TaskEntry task : tasks) {
                if (task != null && task.isCaptionlessWindow()) captionless.add(task.taskId);
            }
        }
        return resolve(tasks, excludedTaskId, captionless);
    }

    /**
     * {@code windowing} names Desktop's tasks that Android does not report freeform but that are
     * windows: captionless windows, and fullscreen windows Desktop is returning to a window. A
     * physical display snapshot cannot tell them apart from other MULTI_WINDOW tasks, such as
     * bubbles, so ownership decides.
     */
    static DesktopWorkspaceScene resolve(final List<TaskRepository.TaskEntry> tasks,
            final Set<Integer> windowing) {
        return resolve(tasks, -1, windowing);
    }

    private static DesktopWorkspaceScene resolve(final List<TaskRepository.TaskEntry> tasks,
            final int excludedTaskId, final Set<Integer> windowing) {
        if (tasks == null) {
            return UNKNOWN;
        }
        // Tasks are top-first. PiP and infrastructure do not define the scene
        // beneath them; a fullscreen plane can cover nominally visible windows.
        for (final TaskRepository.TaskEntry task : tasks) {
            if (task == null || task.taskId == excludedTaskId || !task.visible
                    || DesktopInfrastructureTasks.isTask(task)) {
                continue;
            }
            if (DesktopTaskController.isDesktopHostTask(task)) {
                return HOME;
            }
            if (task.isFreeform() || windowing.contains(task.taskId)) {
                return FREEFORM;
            }
            if (task.isFullscreen()) {
                return FULLSCREEN;
            }
        }
        return UNKNOWN;
    }
}
