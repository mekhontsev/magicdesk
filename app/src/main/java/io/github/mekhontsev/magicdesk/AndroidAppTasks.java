package io.github.mekhontsev.magicdesk;

import android.app.ActivityManager;

/** AppTask handles can outlive their tasks between two ActivityManager calls. */
final class AndroidAppTasks {
    private AndroidAppTasks() {}

    static ActivityManager.RecentTaskInfo info(ActivityManager.AppTask task) {
        try {
            return task.getTaskInfo();
        } catch (IllegalArgumentException removed) {
            return null;
        }
    }

    static ActivityManager.AppTask find(ActivityManager manager, int taskId) {
        if (manager == null || taskId < 0) return null;
        for (var task : manager.getAppTasks()) {
            var info = info(task);
            if (info != null && info.taskId == taskId) return task;
        }
        return null;
    }

    static void remove(ActivityManager.AppTask task) {
        try {
            task.finishAndRemoveTask();
        } catch (IllegalArgumentException alreadyRemoved) {
            // The requested end state already holds.
        }
    }

    static boolean setExcluded(ActivityManager.AppTask task, boolean excluded) {
        try {
            task.setExcludeFromRecents(excluded);
            return true;
        } catch (IllegalArgumentException removed) {
            return false;
        }
    }

    static boolean raise(ActivityManager.AppTask task) {
        if (task == null) return false;
        try {
            task.moveToFront();
            return true;
        } catch (IllegalArgumentException removed) {
            return false;
        }
    }
}
