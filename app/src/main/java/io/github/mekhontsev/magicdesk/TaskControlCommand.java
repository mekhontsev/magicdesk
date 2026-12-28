package io.github.mekhontsev.magicdesk;

final class TaskControlCommand {
    private TaskControlCommand() {}

    static boolean closeApplication(Object service, int displayId, int taskId, int userId, String packageName)
            throws ReflectiveOperationException {
        if (displayId < 0 || taskId < 0 || userId < 0 || !PackageNameValidator.isSafe(packageName)) return false;
        Object live = HiddenTaskApi.findTask(service, displayId, taskId);
        if (live == null || HiddenTaskApi.getTaskDisplayId(live) != displayId
                || HiddenTaskApi.getTaskUserId(live) != userId
                || HiddenTaskApi.getTaskActivityType(live) != FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD) {
            return false;
        }
        var component = HiddenTaskApi.getTaskComponent(live);
        return component != null && packageName.equals(component.getPackageName()) && removeTask(service, taskId);
    }

    static boolean removeTask(final Object service, final int taskId)
            throws ReflectiveOperationException {
        return HiddenTaskApi.removeTask(service, taskId);
    }
}
