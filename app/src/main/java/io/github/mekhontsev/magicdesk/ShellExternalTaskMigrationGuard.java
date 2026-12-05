package io.github.mekhontsev.magicdesk;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Intent;
import android.util.Log;
import android.view.Display;

import java.io.Closeable;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Isolates an ordinary phone launcher from external freeform tasks when enabled. */
final class ShellExternalTaskMigrationGuard implements
        Closeable, ShellActivityStartController.Listener {
    interface Listener {
        void onError(String message);
        void onPhoneTaskNormalized(int taskId);
    }

    private static final String TAG = "MagicDeskTasks";
    private static final String MAGICDESK_PACKAGE =
            "io.github.mekhontsev.magicdesk";
    private static final int WINDOWING_MODE_FREEFORM = 5;
    private static final int NON_PHONE_LAUNCH_FLAGS =
            Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_NEW_DOCUMENT
                    | Intent.FLAG_ACTIVITY_MULTIPLE_TASK;

    private final Object mService;
    private final ShellWorkspaceMembership mMembership;
    private final java.util.function.IntPredicate mOwnsTask;
    private final Listener mListener;
    private final java.util.function.BooleanSupplier mRefreshFullscreenCaption;
    private final Map<Integer, TaskState> mDesktopTasks = new HashMap<>();
    // An ID may reappear while an earlier move is still queued or retiring.
    private final Map<Integer, Object> mMigratingTasks = new HashMap<>();
    private final ExecutorService mMigrationExecutor =
            Executors.newSingleThreadExecutor(runnable -> {
                final Thread thread = new Thread(
                        runnable, "MagicDesk-phone-migration");
                thread.setDaemon(true);
                return thread;
            });
    private int mDisplayId = Display.INVALID_DISPLAY;
    private boolean mEnabled;

    ShellExternalTaskMigrationGuard(
            final Object service,
            final ShellWorkspaceMembership membership,
            final java.util.function.IntPredicate ownsTask,
            final java.util.function.BooleanSupplier refreshFullscreenCaption,
            final Listener listener) {
        mService = service;
        mMembership = membership;
        mOwnsTask = ownsTask;
        mRefreshFullscreenCaption = refreshFullscreenCaption;
        mListener = listener;
    }

    synchronized void configure(
            final int displayId,
            final boolean enabled) {
        mDisplayId = enabled && displayId > Display.DEFAULT_DISPLAY
                ? displayId : Display.INVALID_DISPLAY;
        mEnabled = mDisplayId != Display.INVALID_DISPLAY;
        mDesktopTasks.clear();
        mMigratingTasks.clear();
        if (mEnabled) {
            captureDesktopTasks(mDisplayId);
            schedulePhoneTaskScan();
        }
    }

    private void schedulePhoneTaskScan() {
        try {
            mMigrationExecutor.execute(this::onTaskStackChanged);
        } catch (RuntimeException error) {
            report("could not schedule initial phone task scan: "
                    + usefulMessage(error));
        }
    }

    void onTaskStackChanged() {
        synchronized (this) {
            if (!mEnabled || !mMembership.ownsPhoneNormalization(mDisplayId)) {
                return;
            }
        }
        try {
            for (final Object task : HiddenTaskApi.getTasks(
                    mService, Display.DEFAULT_DISPLAY)) {
                final int taskId = HiddenTaskApi.getTaskId(task);
                if (!normalizeObservedPhoneTask(
                        taskId, Display.DEFAULT_DISPLAY, task)) {
                    forget(taskId);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            report("could not inspect phone tasks: "
                    + usefulMessage(error));
        }
    }

    void onTaskMovedToFront(
            final ActivityManager.RunningTaskInfo taskInfo) {
        if (taskInfo == null) {
            return;
        }
        final int displayId = HiddenTaskApi.getTaskDisplayId(taskInfo);
        if (isConfiguredFor(displayId)) {
            captureDesktopTask(taskInfo, displayId);
        } else if (normalizeObservedPhoneTask(
                taskInfo.taskId, displayId, taskInfo)) {
            // Keep transition ownership until fullscreen is committed.
        } else {
            forget(taskInfo.taskId);
        }
    }

    void onTaskDisplayChanged(
            final int taskId,
            final int newDisplayId) {
        synchronized (this) {
            if (!mEnabled) return;
            if (newDisplayId != mDisplayId && (newDisplayId != Display.DEFAULT_DISPLAY
                    || !mMembership.ownsPhoneNormalization(mDisplayId))) {
                forget(taskId);
                return;
            }
        }
        try {
            final Object task = HiddenTaskApi.findTask(
                    mService, newDisplayId, taskId);
            if (isConfiguredFor(newDisplayId)) {
                if (task != null) {
                    captureDesktopTask(task, newDisplayId);
                }
                return;
            }
            if (task != null && normalizeObservedPhoneTask(
                    taskId, newDisplayId, task)) {
                return;
            }
            forget(taskId);
        } catch (ReflectiveOperationException | RuntimeException error) {
            report("could not inspect task after display change: "
                    + usefulMessage(error));
        }
    }

    synchronized void forget(final int taskId) {
        mDesktopTasks.remove(Integer.valueOf(taskId));
        mMigratingTasks.remove(Integer.valueOf(taskId));
    }

    private void captureDesktopTasks(final int displayId) {
        try {
            final Map<Integer, TaskState> observed = new HashMap<>();
            for (final Object task : HiddenTaskApi.getTasks(
                    mService, displayId)) {
                final TaskState state = createTaskState(task);
                if (state != null && mOwnsTask.test(state.taskId)) {
                    observed.put(Integer.valueOf(state.taskId), state);
                }
            }
            if (mEnabled && mDisplayId == displayId) {
                mDesktopTasks.putAll(observed);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            report("could not capture external desktop tasks: "
                    + usefulMessage(error));
        }
    }

    private void captureDesktopTask(
            final Object task,
            final int displayId) {
        try {
            final TaskState state = createTaskState(task);
            if (state == null || !mOwnsTask.test(state.taskId)) {
                return;
            }
            synchronized (this) {
                if (mEnabled && mDisplayId == displayId) {
                    mDesktopTasks.put(Integer.valueOf(state.taskId), state);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            report("could not capture external desktop task: "
                    + usefulMessage(error));
        }
    }

    private static TaskState createTaskState(final Object task)
            throws ReflectiveOperationException {
        if (HiddenTaskApi.getTaskActivityType(task)
                != FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD
                || MAGICDESK_PACKAGE.equals(
                        HiddenTaskApi.getTaskPackage(task))) {
            return null;
        }
        final int taskId = HiddenTaskApi.getTaskId(task);
        final ComponentName component = findLaunchComponent(task);
        return component == null ? null : new TaskState(taskId, component);
    }

    private static ComponentName findLaunchComponent(final Object task) {
        try {
            final Object baseIntent =
                    HiddenTaskApi.getTaskBaseIntent(task);
            if (baseIntent instanceof Intent) {
                final ComponentName component =
                        ((Intent) baseIntent).getComponent();
                if (component != null) {
                    return component;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Older task-info variants still expose an activity component.
        }
        return HiddenTaskApi.getTaskComponent(task);
    }

    @Override
    public boolean onActivityStarting(
            final Intent intent,
            final String packageName) {
        final TaskState state;
        final Object claim;
        synchronized (this) {
            state = findPhoneLaunchTarget(intent, packageName);
            if (state == null || (claim = reserveMove(state.taskId)) == null) return true;
        }
        try {
            mMigrationExecutor.execute(() -> migrateToPhone(state, claim));
            Log.i(TAG, "intercepted launcher migration task=" + state.taskId
                    + " package=" + state.component.getPackageName());
            return false;
        } catch (RuntimeException error) {
            synchronized (this) {
                mMigratingTasks.remove(state.taskId, claim);
            }
            report("could not schedule phone migration for task "
                    + state.taskId + ": " + usefulMessage(error));
            return true;
        }
    }

    private TaskState findPhoneLaunchTarget(
            final Intent intent,
            final String packageName) {
        // Nubia invokes IActivityController with the original launcher intent;
        // NEW_TASK and RESET_TASK_IF_NEEDED are added only after this callback.
        if (!mEnabled || mMembership.hasPhoneDesktop() || intent == null
                || ShellActivityLaunchScope.isActive(intent, packageName)
                || !Intent.ACTION_MAIN.equals(intent.getAction())
                || intent.getCategories() == null
                || !intent.getCategories().contains(Intent.CATEGORY_LAUNCHER)
                || (intent.getFlags() & NON_PHONE_LAUNCH_FLAGS) != 0) {
            return null;
        }
        final ComponentName requestedComponent = intent.getComponent();
        final String requestedPackage = requestedComponent == null
                ? packageName : requestedComponent.getPackageName();
        TaskState exact = null;
        TaskState packageMatch = null;
        boolean ambiguousPackage = false;
        for (final TaskState candidate : mDesktopTasks.values()) {
            if (requestedComponent != null
                    && requestedComponent.equals(candidate.component)) {
                if (exact != null) return null;
                exact = candidate;
            }
            if (requestedPackage != null
                    && requestedPackage.equals(
                            candidate.component.getPackageName())) {
                if (packageMatch != null) ambiguousPackage = true;
                packageMatch = candidate;
            }
        }
        return exact != null ? exact : ambiguousPackage ? null : packageMatch;
    }

    // Called under the guard lock; removal and reconfiguration revoke the claim.
    private Object reserveMove(int taskId) {
        if (mMigratingTasks.containsKey(taskId)) return null;
        final Object claim = new Object();
        mMigratingTasks.put(taskId, claim);
        return claim;
    }

    private void migrateToPhone(final TaskState state, final Object claim) {
        boolean migrated = false;
        try {
            final int sourceDisplayId;
            synchronized (this) {
                if (!mEnabled || mMembership.hasPhoneDesktop() || mMigratingTasks.get(state.taskId) != claim)
                    return;
                sourceDisplayId = mDisplayId;
            }
            TaskFullscreenMoveCommand.moveTask(
                    mService,
                    state.taskId,
                    sourceDisplayId,
                    Display.DEFAULT_DISPLAY,
                    DesktopTaskDensity.INHERIT);
            migrated = true;
            Log.i(TAG, "migrated launcher task to phone task="
                    + state.taskId);
        } catch (ReflectiveOperationException | RuntimeException error) {
            report("could not migrate launcher task " + state.taskId
                    + " to the phone: " + usefulMessage(error));
        } finally {
            synchronized (this) {
                if (mMigratingTasks.remove(state.taskId, claim) && migrated)
                    mDesktopTasks.remove(state.taskId);
            }
        }
    }

    private boolean normalizeObservedPhoneTask(
            final int taskId,
            final int displayId,
            final Object task) {
        if (displayId != Display.DEFAULT_DISPLAY) return false;
        synchronized (this) {
            if (!mEnabled || !mMembership.ownsPhoneNormalization(mDisplayId)) return false;
        }
        final boolean freeform;
        try {
            freeform = HiddenTaskApi.getTaskWindowingMode(task) == WINDOWING_MODE_FREEFORM;
        } catch (ReflectiveOperationException | RuntimeException error) {
            report("could not inspect phone task " + taskId + ": "
                    + usefulMessage(error));
            return false;
        }
        final Object claim;
        synchronized (this) {
            if (!mMembership.ownsPhoneNormalization(mDisplayId) || !ExternalTaskMigrationPolicy.shouldNormalizeObservedTask(
                    displayId,
                    mEnabled,
                    freeform)) {
                return false;
            }
            // This task is no longer hosted by the external desktop. Remove
            // stale launch interception state before normalizing its phone
            // windowing mode; a later move back will capture it again.
            mDesktopTasks.remove(Integer.valueOf(taskId));
            claim = reserveMove(taskId);
            if (claim == null) return true;
        }
        // The TaskStackListener callback is the earliest reliable point at
        // which display 0 exposes this task. Normalize it before returning so
        // Quickstep cannot bind the transient freeform state.
        normalizePhoneTask(taskId, claim);
        return true;
    }

    private void normalizePhoneTask(final int taskId, final Object claim) {
        try {
            synchronized (this) {
                if (!mEnabled || !mMembership.ownsPhoneNormalization(mDisplayId)
                        || mMigratingTasks.get(taskId) != claim) return;
            }
            // Alt+Tab and other system task switches bypass activityStarting.
            // Normalization belongs to one external workspace and only while
            // display 0 has no Desktop of its own.
            // The observer callback can outlive the phone state it reported;
            // a restore may already have moved the task back to the desktop.
            final Object task = HiddenTaskApi.findTask(
                    mService, Display.DEFAULT_DISPLAY, taskId);
            if (task == null) {
                Log.i(TAG, "skipped stale phone normalization task="
                        + taskId);
                return;
            }
            final boolean normalized =
                    TaskWindowingCommand.normalizeFullscreenTask(
                            mService,
                            Display.DEFAULT_DISPLAY,
                            task,
                            mRefreshFullscreenCaption.getAsBoolean());
            Log.i(TAG, (normalized
                    ? "normalized phone task to fullscreen task="
                    : "phone task already fullscreen task=") + taskId);
            if (normalized && mListener != null) {
                mListener.onPhoneTaskNormalized(taskId);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            report("could not normalize phone task " + taskId
                    + ": " + usefulMessage(error));
        } finally {
            synchronized (this) {
                mMigratingTasks.remove(taskId, claim);
            }
        }
    }

    private synchronized boolean isConfiguredFor(final int displayId) {
        return mEnabled && mDisplayId == displayId;
    }

    private void report(final String message) {
        Log.w(TAG, message);
        if (mListener != null) {
            mListener.onError(message);
        }
    }

    @Override
    public void close() {
        configure(Display.INVALID_DISPLAY, false);
        mMigrationExecutor.shutdownNow();
    }

    private static String usefulMessage(final Throwable error) {
        return FailureDiagnostics.rootMessage(error);
    }

    private static final class TaskState {
        final int taskId;
        final ComponentName component;

        TaskState(
                final int taskId,
                final ComponentName component) {
            this.taskId = taskId;
            this.component = component;
        }
    }
}
