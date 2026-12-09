package io.github.mekhontsev.magicdesk;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.graphics.Rect;
import android.os.UserHandle;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Launches a task with its requested mode known before the task appears. */
final class ShellTaskLauncher {
    interface Listener {
        void onTaskLaunchStarting(
                LaunchActivityIdentity identity, int windowingMode);
        void onTaskIdentified(
                int taskId,
                ComponentName component,
                int displayId,
                Rect bounds,
                int windowingMode);
        void onTaskLaunchFinished(
                LaunchActivityIdentity identity, int windowingMode);
    }

    private interface TaskStarter {
        int start(TaskDisplayAreaLaunchCommand.TaskIdSource taskIdSource)
                throws ReflectiveOperationException;
    }

    /**
     * How a Desktop window launched hidden is shown: the bounds its task starts at, the
     * windowing mode it is launched for, and the transition that shows it, which returns the
     * mode it shows in.
     */
    interface WindowReveal {
        Rect launchBounds();

        int windowingMode();

        int reveal(int displayId, int taskId) throws ReflectiveOperationException;
    }

    /**
     * Shows a window at {@code bounds} as Android presents it: freeform with its caption, or
     * captionless when it is maximized.
     */
    static WindowReveal androidWindow(final Object service, final Rect bounds,
            final int densityDpi, final boolean captionless) {
        final Rect window = new Rect(bounds);
        final int mode = captionless
                ? FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW : WINDOWING_MODE_FREEFORM;
        return new WindowReveal() {
            @Override public Rect launchBounds() {
                return new Rect(window);
            }

            @Override public int windowingMode() {
                return mode;
            }

            @Override public int reveal(final int displayId, final int taskId)
                    throws ReflectiveOperationException {
                ShellPreparedTaskTransition.revealWindow(
                        service, displayId, taskId, window, densityDpi, mode);
                return mode;
            }
        };
    }

    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private static final int WINDOWING_MODE_FREEFORM = 5;

    private final Object mService;
    private final Context mContext;
    private final PackageManager mPackageManager;
    private final ShellDesktopTaskOwnership mOwnership;
    private final Listener mListener;
    private final IActivityLaunchCallback mActivityLauncher;

    private volatile PendingLaunch mPendingLaunch;

    ShellTaskLauncher(
            final Object service,
            final Context context,
            final PackageManager packageManager,
            final ShellDesktopTaskOwnership ownership,
            final Listener listener,
            final IActivityLaunchCallback activityLauncher) {
        mService = service;
        mContext = context;
        mPackageManager = packageManager;
        mOwnership = ownership;
        mListener = listener;
        mActivityLauncher = activityLauncher;
    }

    /**
     * Launches a window hidden behind Desktop at its reveal's launch bounds, then shows it as
     * {@code reveal} does, so it never appears as anything else first.
     */
    synchronized int launchWindowed(
            final int displayId,
            final Intent sourceIntent,
            final WindowReveal reveal) throws ReflectiveOperationException {
        final Rect bounds = windowLaunchBounds(displayId, reveal);
        final Intent intent = requireExplicitIntent(sourceIntent);
        return launchPreparedTask(
                intent.getComponent(),
                displayId,
                bounds,
                reveal.windowingMode(),
                reveal,
                taskIdSource -> TaskDisplayAreaLaunchCommand.launchTask(
                        mService,
                        displayId,
                        intent,
                        intent.getComponent().getPackageName(),
                        bounds,
                        null,
                        true,
                        taskIdSource));
    }

    synchronized void launchTaskAction(
            final int displayId,
            final int taskId,
            final Intent sourceIntent) throws ReflectiveOperationException {
        final Intent intent = TaskDisplayAreaLaunchCommand.createExactAppIntent(sourceIntent);
        final LaunchActivityIdentity identity = LaunchActivityIdentity.resolve(
                FrameworkUserApi.userId(android.os.Process.myUserHandle()),
                mPackageManager, intent.getComponent());
        try (ShellActivityLaunchScope scope = ShellActivityLaunchScope.begin(identity, displayId)) {
            TaskDisplayAreaLaunchCommand.launchTaskAction(mService, displayId, taskId, identity, intent);
            scope.requireAdmitted();
        }
    }

    synchronized int launchFullscreen(
            final int displayId,
            final Intent intent) throws ReflectiveOperationException {
        return launchFullscreen(displayId, intent, null);
    }

    synchronized int launchShortcutWindowed(
            final int displayId,
            final String packageName,
            final String shortcutId,
            final UserHandle user,
            final WindowReveal reveal) throws ReflectiveOperationException {
        windowLaunchBounds(displayId, reveal);
        final ShortcutInfo shortcut = ShellShortcutGateway.require(
                mContext, packageName, shortcutId, user);
        final ComponentName component = ShellShortcutGateway.targetComponent(
                shortcut);
        final PendingIntent pendingIntent =
                ShellShortcutGateway.launchIntent(mContext, shortcut);
        return launchPendingActivityWindowed(
                LaunchActivityIdentity.packageScoped(
                        FrameworkUserApi.userId(user),
                        shortcut.getPackage(), component),
                displayId,
                shortcut.getPackage(),
                pendingIntent,
                reveal,
                false);
    }

    synchronized int launchPendingActivityWindowed(
            final int displayId,
            final String expectedPackage,
            final ComponentName expectedComponent,
            final PendingIntent pendingIntent,
            final WindowReveal reveal) throws ReflectiveOperationException {
        return launchPendingActivityWindowed(
                pendingActivityIdentity(
                        pendingIntent, expectedPackage, expectedComponent),
                displayId,
                expectedPackage,
                pendingIntent,
                reveal,
                true);
    }

    private int launchPendingActivityWindowed(
            final LaunchActivityIdentity identity,
            final int displayId,
            final String expectedPackage,
            final PendingIntent pendingIntent,
            final WindowReveal reveal,
            final boolean creatorAuthorized)
            throws ReflectiveOperationException {
        final Rect bounds = windowLaunchBounds(displayId, reveal);
        if (expectedPackage == null
                || expectedPackage.isEmpty() || pendingIntent == null) {
            throw new IllegalArgumentException(
                    "windowed pending Activity requires target and bounds");
        }
        return launchPreparedTask(
                identity,
                displayId,
                bounds,
                reveal.windowingMode(),
                reveal,
                taskIdSource -> creatorAuthorized
                        ? TaskDisplayAreaLaunchCommand
                                .launchCreatorAuthorizedPendingIntentTask(
                                        mService,
                                        displayId,
                                        expectedPackage,
                                        pendingIntent,
                                        bounds,
                                        null,
                                        true,
                                        taskIdSource)
                        : TaskDisplayAreaLaunchCommand.launchPendingIntentTask(
                                        mService,
                                        displayId,
                                        expectedPackage,
                                        pendingIntent,
                                        bounds,
                                        null,
                                        true,
                                        taskIdSource,
                                        mActivityLauncher));
    }

    /** The bounds a window launch starts its hidden task at. */
    private static Rect windowLaunchBounds(final int displayId, final WindowReveal reveal) {
        final Rect bounds = reveal == null ? null : reveal.launchBounds();
        if (displayId < 0 || bounds == null || bounds.isEmpty()) {
            throw new IllegalArgumentException(
                    "windowed launch requires a display and bounds");
        }
        return bounds;
    }

    synchronized int launchShortcutFullscreen(
            final int displayId,
            final String packageName,
            final String shortcutId,
            final UserHandle user,
            final Object taskAreaToken) throws ReflectiveOperationException {
        if (displayId < 0) {
            throw new IllegalArgumentException(
                    "fullscreen shortcut launch requires a display");
        }
        final ShortcutInfo shortcut = ShellShortcutGateway.require(
                mContext, packageName, shortcutId, user);
        final ComponentName component = ShellShortcutGateway.targetComponent(
                shortcut);
        final PendingIntent pendingIntent =
                ShellShortcutGateway.launchIntent(mContext, shortcut);
        return launchPendingActivityFullscreen(
                LaunchActivityIdentity.packageScoped(
                        FrameworkUserApi.userId(user),
                        shortcut.getPackage(), component),
                displayId,
                shortcut.getPackage(),
                pendingIntent,
                taskAreaToken,
                false);
    }

    synchronized int launchPendingActivityFullscreen(
            final int displayId,
            final String expectedPackage,
            final ComponentName expectedComponent,
            final PendingIntent pendingIntent,
            final Object taskAreaToken) throws ReflectiveOperationException {
        return launchPendingActivityFullscreen(
                pendingActivityIdentity(
                        pendingIntent, expectedPackage, expectedComponent),
                displayId,
                expectedPackage,
                pendingIntent,
                taskAreaToken,
                true);
    }

    private int launchPendingActivityFullscreen(
            final LaunchActivityIdentity identity,
            final int displayId,
            final String expectedPackage,
            final PendingIntent pendingIntent,
            final Object taskAreaToken,
            final boolean creatorAuthorized)
            throws ReflectiveOperationException {
        if (displayId < 0 || expectedPackage == null
                || expectedPackage.isEmpty() || pendingIntent == null) {
            throw new IllegalArgumentException(
                    "fullscreen pending Activity requires a target");
        }
        return launchPreparedTask(
                identity,
                displayId,
                new Rect(),
                WINDOWING_MODE_FULLSCREEN,
                null,
                taskIdSource -> creatorAuthorized
                        ? TaskDisplayAreaLaunchCommand
                                .launchFullscreenCreatorAuthorizedPendingIntentTask(
                                        mService,
                                        displayId,
                                        expectedPackage,
                                        pendingIntent,
                                        taskAreaToken,
                                        taskIdSource)
                        : TaskDisplayAreaLaunchCommand
                                .launchFullscreenPendingIntentTask(
                                        mService,
                                        displayId,
                                        expectedPackage,
                                        pendingIntent,
                                        taskAreaToken,
                                        taskIdSource,
                                        mActivityLauncher));
    }

    synchronized void launchShortcutInTask(
            final int displayId,
            final int taskId,
            final String packageName,
            final String shortcutId,
            final UserHandle user) throws ReflectiveOperationException {
        final ShortcutInfo shortcut = ShellShortcutGateway.require(
                mContext, packageName, shortcutId, user);
        launchPendingActivityInTask(
                displayId,
                taskId,
                LaunchActivityIdentity.packageScoped(
                        FrameworkUserApi.userId(user),
                        packageName,
                        ShellShortcutGateway.targetComponent(shortcut)),
                ShellShortcutGateway.launchIntent(mContext, shortcut),
                false);
    }

    synchronized void launchPendingActivityInTask(
            final int displayId,
            final int taskId,
            final String expectedPackage,
            final ComponentName expectedComponent,
            final PendingIntent pendingIntent)
            throws ReflectiveOperationException {
        final LaunchActivityIdentity identity = pendingActivityIdentity(
                pendingIntent, expectedPackage, expectedComponent);
        launchPendingActivityInTask(
                displayId,
                taskId,
                identity,
                pendingIntent,
                true);
    }

    private void launchPendingActivityInTask(
            final int displayId,
            final int taskId,
            final LaunchActivityIdentity identity,
            final PendingIntent pendingIntent,
            final boolean creatorAuthorized)
            throws ReflectiveOperationException {
        try (ShellActivityLaunchScope scope = ShellActivityLaunchScope.begin(identity, displayId)) {
            if (creatorAuthorized) {
                TaskDisplayAreaLaunchCommand
                        .launchCreatorAuthorizedPendingIntentTaskAction(
                                mService, displayId, taskId, identity, pendingIntent);
            } else {
                TaskDisplayAreaLaunchCommand.launchPendingIntentTaskAction(
                        mService,
                        displayId,
                        taskId,
                        identity,
                        pendingIntent,
                        mActivityLauncher);
            }
            scope.requireAdmitted();
        }
    }

    synchronized int launchFullscreen(
            final int displayId,
            final Intent sourceIntent,
            final Object taskAreaToken) throws ReflectiveOperationException {
        if (displayId < 0) {
            throw new IllegalArgumentException(
                    "fullscreen launch requires a display");
        }
        final Intent intent = requireExplicitIntent(sourceIntent);
        return launchPreparedTask(
                intent.getComponent(),
                displayId,
                new Rect(),
                WINDOWING_MODE_FULLSCREEN,
                null,
                taskIdSource -> TaskDisplayAreaLaunchCommand
                        .launchFullscreenTask(
                            mService,
                            displayId,
                            intent,
                            intent.getComponent().getPackageName(),
                            taskAreaToken,
                            taskIdSource));
    }

    void onTaskCreated(
            final int taskId,
            final ComponentName componentName) {
        final PendingLaunch pending = mPendingLaunch;
        if (pending != null) {
            pending.onTaskObserved(taskId, componentName, true);
        }
    }

    void onTaskMovedToFront(
            final int taskId,
            final ComponentName componentName) {
        final PendingLaunch pending = mPendingLaunch;
        if (pending != null) {
            pending.onTaskObserved(taskId, componentName, false);
        }
    }

    private int launchPreparedTask(
            final ComponentName component,
            final int displayId,
            final Rect bounds,
            final int windowingMode,
            final WindowReveal reveal,
            final TaskStarter starter) throws ReflectiveOperationException {
        return launchPreparedTask(
                LaunchActivityIdentity.resolve(
                        FrameworkUserApi.userId(android.os.Process.myUserHandle()),
                        mPackageManager, component),
                displayId,
                bounds,
                windowingMode,
                reveal,
                starter);
    }

    /**
     * Launches a task in {@code windowingMode}; a window launched hidden is shown by its
     * {@code reveal}, and its launch contract is the mode it shows in.
     */
    private int launchPreparedTask(
            final LaunchActivityIdentity identity,
            final int displayId,
            final Rect bounds,
            final int windowingMode,
            final WindowReveal reveal,
            final TaskStarter starter) throws ReflectiveOperationException {
        final PendingLaunch pending = beginLaunch(
                identity, displayId, bounds, windowingMode);
        try {
            if (mListener != null) mListener.onTaskLaunchStarting(identity, windowingMode);
            final int taskId;
            try (ShellActivityLaunchScope scope = ShellActivityLaunchScope.begin(identity, displayId)) {
                pending.mScope = scope;
                taskId = starter.start(pending);
                scope.requireAdmitted();
            }
            // A new task has no stable token until the start callback.
            final int shownMode = reveal == null
                    ? windowingMode : reveal.reveal(displayId, taskId);
            // WindowManager may adjust bounds for minimum-size constraints,
            // but the requested mode is part of the launch contract.
            final FrameworkTaskSnapshot snapshot =
                    TaskDisplayAreaLaunchCommand.waitForTaskWindowingMode(
                            mService, displayId, taskId, shownMode);
            // A relay may already have replaced the top Activity. Launch
            // identity accepts its root transport while this check still owns
            // the complete task contract and any safe rollback.
            final String violation = launchContractViolation(
                    snapshot,
                    pending.mActivityIdentity,
                    displayId,
                    shownMode);
            if (!violation.isEmpty()) {
                throw new IllegalStateException(violation);
            }
            return taskId;
        } catch (ReflectiveOperationException | RuntimeException error) {
            rollbackFailedLaunch(pending, error);
            throw error;
        } finally {
            finishLaunch(pending);
        }
    }

    private PendingLaunch beginLaunch(
            final LaunchActivityIdentity identity,
            final int displayId,
            final Rect bounds,
            final int windowingMode) {
        if (mPendingLaunch != null) {
            throw new IllegalStateException("another task launch is in progress");
        }
        final PendingLaunch pending = new PendingLaunch(
                identity,
                displayId,
                bounds,
                windowingMode);
        mPendingLaunch = pending;
        return pending;
    }

    private void finishLaunch(final PendingLaunch pending) {
        mPendingLaunch = null;
        if (mListener != null) {
            mListener.onTaskLaunchFinished(
                    pending.mActivityIdentity,
                    pending.mWindowingMode);
        }
    }

    private static Intent requireExplicitIntent(final Intent source) {
        return TaskDisplayAreaLaunchCommand.createAppIntent(source);
    }

    private LaunchActivityIdentity pendingActivityIdentity(
            final PendingIntent pendingIntent,
            final String expectedPackage,
            final ComponentName expectedComponent) {
        if (pendingIntent == null || expectedPackage == null || expectedPackage.isEmpty()
                || (expectedComponent != null
                        && !expectedPackage.equals(
                                expectedComponent.getPackageName()))) {
            throw new IllegalArgumentException(
                    "invalid pending Activity identity");
        }
        final int userId = FrameworkUserApi.userId(
                pendingIntent.getCreatorUserHandle());
        return expectedComponent == null
                ? LaunchActivityIdentity.packageScoped(userId, expectedPackage, null)
                : LaunchActivityIdentity.resolve(
                        userId, mPackageManager, expectedComponent);
    }

    static String launchTopologyViolation(
            final FrameworkTaskSnapshot task,
            final int displayId,
            final int windowingMode) {
        if (task == null) {
            return "launched task is unavailable";
        }
        if (task.displayId != displayId) {
            return "launched task entered display=" + task.displayId
                    + " instead of display=" + displayId;
        }
        if (task.activityType != FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD) {
            return "launched task activityType=" + task.activityType
                    + " instead of STANDARD";
        }
        if (task.windowingMode != windowingMode) {
            return "launched task windowingMode=" + task.windowingMode
                    + " instead of mode=" + windowingMode;
        }
        return "";
    }

    static String launchContractViolation(
            final FrameworkTaskSnapshot task,
            final LaunchActivityIdentity identity,
            final int displayId,
            final int windowingMode) {
        final String topology = launchTopologyViolation(
                task, displayId, windowingMode);
        if (!topology.isEmpty()) {
            return topology;
        }
        if (identity == null || !identity.matchesTask(task)) {
            return "launched task identity does not match the request";
        }
        return "";
    }

    static boolean shouldRollbackTask(
            final int taskId,
            final Set<Integer> existingTaskIds,
            final Set<Integer> createdTaskIds) {
        return TaskDisplayAreaLaunchCommand.isFreshTaskId(
                        taskId, existingTaskIds)
                && createdTaskIds != null
                && createdTaskIds.contains(Integer.valueOf(taskId));
    }

    private void rollbackFailedLaunch(
            final PendingLaunch pending,
            final Throwable launchError) {
        final int taskId = pending.mIdentifiedTaskId;
        if (taskId < 0) return;
        mOwnership.forget(taskId);
        if (!pending.canRemove(taskId)) {
            return;
        }
        try {
            if (!pending.matchesTarget(FrameworkTaskSnapshotSource.findTask(
                    mService, pending.mDisplayId, taskId))) return;
            if (!TaskControlCommand.removeTask(mService, taskId)) {
                launchError.addSuppressed(new IllegalStateException(
                        "could not remove rejected fresh task=" + taskId));
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            launchError.addSuppressed(error);
        }
    }

    private final class PendingLaunch
            implements TaskDisplayAreaLaunchCommand.TaskIdSource {
        private final LaunchActivityIdentity mActivityIdentity;
        private final int mDisplayId;
        private final Rect mBounds;
        private ShellActivityLaunchScope mScope;
        private final int mWindowingMode;
        // Binder callbacks carry a component, but no profile or confirmed display.
        private final Set<Integer> mTaskHints = new HashSet<>();
        private int mIdentifiedTaskId = -1;
        private boolean mPrepared;
        private Set<Integer> mTargetDisplayTaskIds = Collections.emptySet();
        private Set<Integer> mExistingTaskIds = Collections.emptySet();
        private final Set<Integer> mCreatedTaskIds = new HashSet<>();

        PendingLaunch(
                final LaunchActivityIdentity activityIdentity,
                final int displayId,
                final Rect bounds,
                final int windowingMode) {
            mActivityIdentity = activityIdentity;
            mDisplayId = displayId;
            mBounds = new Rect(bounds);
            mWindowingMode = windowingMode;
        }

        synchronized void onTaskObserved(
            final int taskId,
            final ComponentName componentName,
            final boolean created) {
            if (!mPrepared || !TaskDisplayAreaLaunchCommand.isFreshTaskId(
                    taskId, mTargetDisplayTaskIds)) return;
            if (created) {
                mCreatedTaskIds.add(Integer.valueOf(taskId));
            }
            if (mActivityIdentity.matches(componentName) && mTaskHints.add(taskId)) {
                notifyAll();
            }
        }

        boolean matchesTarget(final FrameworkTaskSnapshot task) {
            return task != null && task.displayId == mDisplayId
                    && task.activityType == FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD
                    && mActivityIdentity.matchesTask(task);
        }

        @Override
        public synchronized boolean acceptsTask(final FrameworkTaskSnapshot task) {
            return matchesTarget(task) && (mTaskHints.isEmpty() || mTaskHints.contains(task.taskId));
        }

        @Override
        public synchronized void onBeforeLaunch(
                final TaskDisplayAreaLaunchCommand.TaskLaunchBaseline baseline) {
            if (baseline == null) {
                throw new IllegalArgumentException(
                        "pre-launch task baseline is required");
            }
            if (mPrepared) throw new IllegalStateException("launch baseline already captured");
            mTargetDisplayTaskIds = baseline.targetDisplayTaskIds;
            mExistingTaskIds = baseline.allTaskIds;
            mPrepared = true;
        }

        @Override
        public synchronized void awaitTaskHint(final long timeoutMillis) {
            mScope.requireAdmitted();
            if (mTaskHints.isEmpty()) {
                try {
                    // EVENT_WAIT: a task callback wakes the launch; timeout uses typed state alone.
                    EventDrivenWaits.await(
                            this,
                            EventDrivenWaits.Reason.TASK_CREATION,
                            timeoutMillis);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        @Override
        public synchronized int singleTaskHint() {
            mScope.requireAdmitted();
            return mTaskHints.size() == 1 ? mTaskHints.iterator().next() : -1;
        }

        synchronized boolean canRemove(final int taskId) {
            return mPrepared && shouldRollbackTask(
                    taskId, mExistingTaskIds, mCreatedTaskIds);
        }

        @Override
        public void onTaskReady(final FrameworkTaskSnapshot task) {
            mScope.requireAdmitted();
            final int taskId = task.taskId;
            mIdentifiedTaskId = taskId;
            mOwnership.markDesktop(taskId);
            if (mListener != null) {
                final ComponentName observedComponent =
                        mActivityIdentity.matches(task.topComponent)
                                ? task.topComponent : task.rootComponent;
                mListener.onTaskIdentified(
                        taskId,
                        observedComponent == null
                                ? mActivityIdentity.requestedComponent()
                                : observedComponent,
                        mDisplayId,
                        mBounds,
                        mWindowingMode);
            }
        }
    }
}
