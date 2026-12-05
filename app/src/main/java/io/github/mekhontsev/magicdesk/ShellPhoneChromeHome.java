package io.github.mekhontsev.magicdesk;

import android.os.RemoteException;
import android.util.Log;
import android.view.Display;

/** Routes an OEM Home key only after Android identifies the destination task. */
final class ShellPhoneChromeHome {
    private final Object service;
    private final IActivityLaunchCallback launcher;
    private final java.util.function.IntSupplier chromeArea;
    private volatile boolean enabled;
    private volatile int contained = -1;
    private volatile int lastVisible = -1;

    ShellPhoneChromeHome(Object service, IActivityLaunchCallback launcher,
            java.util.function.IntSupplier chromeArea) {
        this.service = service;
        this.launcher = launcher;
        this.chromeArea = chromeArea;
    }

    synchronized void configure(boolean active) {
        enabled = active;
        if (!active) {
            lastVisible = -1;
            restore();
        }
    }

    static boolean matches(int feature, int area, int display, int type, int user,
            String component, String top) {
        return feature > TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId()
                && area == feature && display == Display.DEFAULT_DISPLAY && user >= 0
                && type == FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME && !component.isEmpty()
                && component.equals(top) && !component.startsWith(BuildConfig.APPLICATION_ID + "/");
    }

    void onFront(android.app.ActivityManager.RunningTaskInfo info) {
        if (!enabled || info == null) return;
        try {
            if (HiddenTaskApi.getTaskActivityType(info) != FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME) return;
            final int area = chromeArea.getAsInt();
            if (area < 0 || HiddenTaskApi.getTaskDisplayAreaFeatureId(info) != area) return;
            final FrameworkTaskSnapshot task = FrameworkTaskSnapshotSource.findTask(
                    service, Display.DEFAULT_DISPLAY, info.taskId);
            if (task != null) route(area, task);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w("MagicDeskChromeHost", "cannot inspect phone HOME", error);
        }
    }

    void observe(java.util.List<FrameworkTaskSnapshot> tasks) {
        if (!enabled) return;
        int visible = -1;
        for (FrameworkTaskSnapshot task : tasks) {
            if (!task.isHome()) continue;
            final int area = chromeArea.getAsInt();
            if (task.taskId == contained && task.displayAreaFeatureId >= 0
                    && area != task.displayAreaFeatureId) departed(task.taskId);
            if (!task.visible || !matches(area, task.displayAreaFeatureId, task.displayId,
                    task.activityType, task.userId, task.componentName, task.topActivityName)) continue;
            visible = task.taskId;
            if (visible != lastVisible && visible != contained) route(area, task);
            break;
        }
        lastVisible = visible;
    }

    private void route(int area, FrameworkTaskSnapshot task) {
        if (!matches(area, task.displayAreaFeatureId, task.displayId, task.activityType,
                task.userId, task.componentName, task.topActivityName)) return;
        try {
            // No shell lock across the call into the owner of the active role lease.
            if (!launcher.presentPhoneHomeForLauncher(task.userId, task.componentName)) return;
            synchronized (this) {
                if (!enabled || chromeArea.getAsInt() != area || contained == task.taskId) return;
                final FrameworkTaskSnapshot current = FrameworkTaskSnapshotSource.findTask(
                        service, Display.DEFAULT_DISPLAY, task.taskId);
                if (current == null || current.userId != task.userId || !current.isHome()
                        || current.displayAreaFeatureId != area
                        || !task.componentName.equals(current.componentName)
                        || !task.topActivityName.equals(current.topActivityName)) return;
                restore();
                // Keep the HOME slot occupied without cancelling a start or disabling sibling tasks.
                setContained(current.task, true);
                contained = task.taskId;
            }
        } catch (ReflectiveOperationException | RemoteException | RuntimeException error) {
            Log.w("MagicDeskChromeHost", "cannot route phone chrome HOME", error);
        }
    }

    synchronized void departed(int taskId) {
        if (taskId == contained) restore();
    }

    synchronized void removed(int taskId) {
        if (taskId == contained) contained = -1;
    }

    private void restore() {
        if (contained < 0) return;
        try {
            Object task = HiddenTaskApi.findTask(service, Display.INVALID_DISPLAY, contained);
            if (task != null) setContained(task, false);
            contained = -1;
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("cannot restore phone chrome HOME", error);
        }
    }

    private void setContained(Object task, boolean value) throws ReflectiveOperationException {
        final FrameworkWindowingApi api = FrameworkRuntime.current().windowing();
        final Object token = HiddenTaskApi.getTaskToken(task);
        final Object transaction = api.newTransaction();
        api.setFocusable(transaction, token, !value);
        api.setHidden(transaction, token, value);
        ShellWindowTransitionExecutor.applyAtomic(service, api.transactionClass(), transaction);
    }
}
