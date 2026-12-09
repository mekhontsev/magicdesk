package io.github.mekhontsev.magicdesk;

/** Distinguishes user-facing desktop windows from MagicDesk infrastructure. */
final class DesktopManagedTaskPolicy {
    private static final String MAGICDESK_PACKAGE = BuildConfig.APPLICATION_ID;

    private DesktopManagedTaskPolicy() {
    }

    static boolean isManagedApplicationTask(
            final TaskRepository.TaskEntry task) {
        if (task == null || task.home
                || !PackageNameValidator.isSafe(task.packageName)) {
            return false;
        }
        return !MAGICDESK_PACKAGE.equals(task.packageName)
                || BuiltInDesktopAppCatalog.isManagedTask(task);
    }

    static boolean isControllableApplicationTask(
            final TaskRepository.TaskEntry task) {
        return isManagedApplicationTask(task)
                || (DesktopSelfTestController.isRunning()
                        && DesktopSelfTestComponents.isFixtureTask(task));
    }

    static boolean acceptsWindowAction(TaskRepository.TaskEntry task, DesktopWindowAction action) {
        return task != null && task.taskId >= 0
                && (action.supportsFullscreenTask()
                        ? task.isDesktopWindow() || task.isFullscreen()
                        : task.isBoundedDesktopWindow())
                && isControllableApplicationTask(task);
    }
}
