package io.github.mekhontsev.magicdesk;

import android.os.RemoteException;
import android.util.Log;
import android.view.Display;

import io.github.mekhontsev.magicdesk.FrameworkTaskSnapshotSource.HomeRoot;

/** Routes an OEM Home key only after Android identifies the destination task. */
final class ShellPhoneChromeHome {
    private final Object service;
    private final IActivityLaunchCallback launcher;
    private final java.util.function.IntSupplier chromeArea;
    private volatile boolean enabled;
    private volatile HomeRoot contained;
    private volatile HomeRoot recognized;
    private volatile int generation;
    private volatile int lastVisible = -1;

    ShellPhoneChromeHome(Object service, IActivityLaunchCallback launcher,
            java.util.function.IntSupplier chromeArea) {
        this.service = service;
        this.launcher = launcher;
        this.chromeArea = chromeArea;
    }

    synchronized void configure(boolean active) {
        if (enabled != active) generation++;
        enabled = active;
        if (!active) {
            recognized = null;
            lastVisible = -1;
            restore();
        }
    }

    private boolean candidate(int feature, int area, int display, int type, int user,
            String component, String top) {
        final int standard = TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId();
        if (feature <= standard || display != Display.DEFAULT_DISPLAY || user < 0
                || (type != FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME
                    && type != FrameworkTaskSnapshot.ACTIVITY_TYPE_UNDEFINED)
                || component.isEmpty() || !component.equals(top)
                || component.startsWith(BuildConfig.APPLICATION_ID + "/")) return false;
        final HomeRoot known = recognized;
        return area == feature || (area == standard && known != null && user == known.user()
                && component.equals(known.component()));
    }

    void onFront(android.app.ActivityManager.RunningTaskInfo info) {
        if (!enabled || info == null) return;
        try {
            final int type = HiddenTaskApi.getTaskActivityType(info);
            if (type != FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME
                    && type != FrameworkTaskSnapshot.ACTIVITY_TYPE_UNDEFINED) return;
            final int area = chromeArea.getAsInt();
            final var base = HiddenTaskApi.getTaskComponent(info);
            final var top = HiddenTaskApi.getTaskTopComponent(info);
            if (base == null || !base.equals(top)) return;
            final String component = base.flattenToShortString();
            final int user = HiddenTaskApi.getTaskUserId(info);
            final int placement = HiddenTaskApi.getTaskDisplayAreaFeatureId(info);
            if (candidate(area, placement, HiddenTaskApi.getTaskDisplayId(info), type, user, component, component))
                route(area, placement, info.taskId, user, component);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w("MagicDeskChromeHost", "cannot inspect phone HOME", error);
        }
    }

    void observe(java.util.List<FrameworkTaskSnapshot> tasks) {
        if (!enabled) return;
        final int area = chromeArea.getAsInt();
        int visible = -1;
        for (FrameworkTaskSnapshot task : tasks) {
            final HomeRoot held = contained;
            if (held != null && task.displayAreaFeatureId >= 0
                    && (task.taskId == held.rootId() || task.taskId == held.leafId())
                    && (area != task.displayAreaFeatureId || held.rootId() != task.rootTaskId))
                departed(task.taskId);
            if (held != null && task.rootTaskId == held.rootId() && task.taskId != held.rootId()
                    && task.taskId != held.leafId()) departed(held.rootId());
            if (visible != -1 || !task.visible || (task.displayAreaFeatureId != area && !task.focused)
                    || !candidate(area, task.displayAreaFeatureId, task.displayId,
                    task.activityType, task.userId, task.componentName, task.topActivityName)) continue;
            visible = task.rootTaskId;
            if (visible != lastVisible)
                route(area, task.displayAreaFeatureId, task.taskId, task.userId, task.componentName);
        }
        lastVisible = visible;
    }

    private void route(int area, int placement, int id, int user, String component) {
        final int epoch = generation;
        try {
            final HomeRoot target = FrameworkTaskSnapshotSource.findHomeRoot(service, Display.DEFAULT_DISPLAY, id);
            if (target == null || target.area() != placement || target.user() != user
                    || !target.component().equals(component) || !enabled || generation != epoch) return;
            // No shell lock across the call into the owner of the active role lease.
            if (!launcher.presentPhoneHomeForLauncher(user, component) || placement != area) return;
            synchronized (this) {
                if (!enabled || generation != epoch || chromeArea.getAsInt() != area
                        || !target.equals(FrameworkTaskSnapshotSource.findHomeRoot(
                                service, Display.DEFAULT_DISPLAY, id))) return;
                if (contained != null && !contained.equals(target)) restore();
                setContained(target.token(), true);
                contained = recognized = target;
            }
        } catch (ReflectiveOperationException | RemoteException | RuntimeException error) {
            Log.w("MagicDeskChromeHost", "cannot route phone chrome HOME", error);
        }
    }

    synchronized void departed(int taskId) {
        if (contained != null && (taskId == contained.leafId() || taskId == contained.rootId())) restore();
    }

    synchronized void removed(int taskId) {
        if (contained == null) return;
        if (taskId == contained.rootId()) contained = null;
        else if (taskId == contained.leafId()) restore();
    }

    private void restore() {
        if (contained == null) return;
        try {
            setContained(contained.token(), false);
            contained = null;
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("cannot restore phone chrome HOME", error);
        }
    }

    private void setContained(Object token, boolean value) throws ReflectiveOperationException {
        final FrameworkWindowingApi api = FrameworkRuntime.current().windowing();
        final Object transaction = api.newTransaction();
        api.setFocusable(transaction, token, !value);
        api.setHidden(transaction, token, value);
        if (value) api.reorder(transaction, token, false);
        ShellWindowTransitionExecutor.applyAtomic(service, api.transactionClass(), transaction);
    }
}
