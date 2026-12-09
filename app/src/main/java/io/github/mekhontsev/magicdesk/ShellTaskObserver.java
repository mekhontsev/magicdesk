package io.github.mekhontsev.magicdesk;

import android.app.PendingIntent;
import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.app.TaskStackListener;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.UserHandle;
import android.util.Log;
import android.view.Display;

import java.io.Closeable;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

@SuppressLint({"BlockedPrivateApi", "PrivateApi"})
final class ShellTaskObserver extends TaskStackListener implements Closeable {
    private static final String TAG = "MagicDeskTasks";
    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private final Object mService;
    private final ITaskObserverCallback mCallback;
    private final Runnable mCallbackFailure;
    // Updated only at the serialized session-configuration boundary, never
    // from live UI preferences. Helpers read this same immutable selection.
    private volatile DesktopCompatibilityPolicy mCompatibility = DesktopCompatibilityPolicy.NONE;
    private final AtomicBoolean mCallbackFailed = new AtomicBoolean();
    private final ShellFreeformTaskCleanup mFreeformCleanup;
    private final ShellDesktopFocusController mFocusController;
    private final FrameworkInputWindowObservationSource
            mInputWindowObservations;
    private final ShellSystemDialogTracker mSystemDialogTracker;
    private final ShellSystemDialogTracker mSystemShadeTracker;
    private final ShellDesktopWorkspaceCoordinator mWorkspaceCoordinator;
    private final ShellExternalTaskMigrationGuard mMigrationGuard;
    private final ShellProcessFailureTracker mProcessFailureTracker;
    private final ShellTaskActivityModeGuard mTaskActivityModeGuard;
    private final ShellPhoneOverviewRouter mPhoneOverviewRouter;
    private final ShellPhoneDesktopWallpaperPolicy mPhoneWallpaperPolicy;
    private final ShellSecondaryHomeStartPolicy mSecondaryHomeStartPolicy =
            new ShellSecondaryHomeStartPolicy();
    private final ShellActivityStartController mActivityStartController;
    private final FrameworkTaskObservationSource mTaskObservations;
    private final ShellDesktopTaskOwnership mDesktopOwnership =
            new ShellDesktopTaskOwnership();
    private final ShellTaskLauncher mTaskLauncher;
    private final ShellWorkspaceFreeformPolicy mFreeformPolicy;
    private final ShellFullscreenTaskArea mFullscreenTaskArea;
    private final ShellWindowFrames mWindowFrames;
    private final ShellDesktopRecentsRetention mRecentsRetention;
    private final ShellDesktopHostLauncher mDesktopHostLauncher;
    private final ShellDesktopChromeHost mDesktopChromeHost;
    private final ShellPhoneChromeHome mPhoneChromeHome;
    private final ShellDesktopSurfaceOrder mSurfaceOrder =
            new ShellDesktopSurfaceOrder();
    private final ShellSelfTestTaskStackGuard mSelfTestTaskStackGuard;

    private volatile boolean mClosed;
    private boolean mRegistered;
    private boolean mRestoringPhoneTouchpad;
    private int mPhoneTouchpadTaskId = -1;
    private volatile int mConfiguredDisplayId = Display.INVALID_DISPLAY;
    /**
     * Whether the session settled the framed windows that a privileged service which ended left
     * on its display: it took them on, or returned them to freeform.
     */
    private boolean mOrphanFramesSettled;
    private int mReportedOwnershipDisplayId = Display.INVALID_DISPLAY;
    private int[] mReportedDesktopTaskIds = new int[0];
    private final Object mPostRemovalFocusLock = new Object();
    private int mPendingRemovedDesktopTaskId = -1;
    private int mPendingRemovalDisplayId = Display.INVALID_DISPLAY;

    ShellTaskObserver(
            final Context context,
            final ITaskObserverCallback callback,
            final IActivityLaunchCallback activityLauncher,
            final ShellWorkspaceMembership membership,
            final Runnable callbackFailure)
            throws ReflectiveOperationException {
        if (callback == null) {
            throw new IllegalArgumentException("missing task observer callback");
        }
        mService = HiddenTaskApi.getService();
        mCallback = callback;
        mCallbackFailure = callbackFailure;
        mWindowFrames = new ShellWindowFrames(mService,
                error -> callCallback(() -> mCallback.onObserverError(error)));
        mRecentsRetention = new ShellDesktopRecentsRetention(mService);
        final PlatformWindowingDriver.FreeformMultiplicity policy =
                PlatformDrivers.current().windowing().freeformMultiplicity();
        mFreeformPolicy = new ShellWorkspaceFreeformPolicy(policy, (token, exempt) -> {
            final FrameworkWindowingApi api = FrameworkRuntime.current().windowing();
            final Object transaction = api.newTransaction();
            policy.setExempt(transaction, token, exempt);
            ShellWindowTransitionExecutor.applyAtomic(mService, api.transactionClass(), transaction);
        }, error -> callCallback(() -> mCallback.onObserverError(error)));
        mTaskActivityModeGuard = new ShellTaskActivityModeGuard(
                mService,
                new ShellTaskActivityModeGuard.Listener() {
                    @Override
                    public void onTaskCorrected(
                            final int taskId,
                            final String activityName,
                            final String restoredMode) {
                        callCallback(() ->
                                mCallback.onTaskActivityModeCorrected(
                                        taskId,
                                        activityName,
                                        restoredMode));
                    }

                    @Override
                    public void onError(final String error) {
                        callCallback(() -> mCallback.onObserverError(error));
                    }
                },
                this::refreshFullscreenCaption);
        mTaskLauncher = new ShellTaskLauncher(
                mService,
                context,
                context.getPackageManager(),
                mDesktopOwnership,
                mTaskActivityModeGuard,
                activityLauncher);
        mDesktopHostLauncher = new ShellDesktopHostLauncher(
                mService, mDesktopOwnership);
        // A task that Android takes out of fullscreen becomes a window as Desktop shows windows.
        mFullscreenTaskArea = new ShellFullscreenTaskArea(
                mDesktopOwnership, mSurfaceOrder,
                (displayId, taskId, window) -> showFramedWindow(
                        displayId, taskId, window, null, DesktopTaskDensity.UNCHANGED));
        mDesktopChromeHost = new ShellDesktopChromeHost(mService, context);
        mPhoneChromeHome = new ShellPhoneChromeHome(mService, activityLauncher, mDesktopChromeHost::featureId);
        mSelfTestTaskStackGuard = new ShellSelfTestTaskStackGuard(mService);
        mSystemDialogTracker = new ShellSystemDialogTracker(
                ShellSystemDialogPolicy.create(context.getPackageManager()),
                (displayId, visible) -> callCallback(() ->
                        mCallback.onSystemDialogVisibilityChanged(
                                displayId, visible)));
        mSystemShadeTracker = ShellSystemDialogTracker.systemShade(
                (displayId, visible) -> callCallback(() ->
                        mCallback.onSystemShadeVisibilityChanged(
                                displayId, visible)));
        mInputWindowObservations =
                new FrameworkInputWindowObservationSource(snapshot -> {
                    mSystemDialogTracker.onInputWindowsChanged(snapshot);
                    mSystemShadeTracker.onInputWindowsChanged(snapshot);
                });
        mFocusController = new ShellDesktopFocusController(
                mService,
                () -> mCompatibility.enabled(DesktopCompatibilityPolicy.Option.FOCUS_REPAIR),
                mInputWindowObservations,
                taskId -> callCallback(() ->
                        mCallback.onInputFocusRefreshRequired(taskId)));
        mMigrationGuard = new ShellExternalTaskMigrationGuard(
                mService,
                membership,
                mDesktopOwnership::isRememberedDesktopTask,
                this::refreshFullscreenCaption,
                new ShellExternalTaskMigrationGuard.Listener() {
                    @Override
                    public void onError(final String error) {
                        callCallback(() ->
                                mCallback.onObserverError(error));
                    }

                    @Override
                    public void onPhoneTaskNormalized(final int taskId) {
                        callCallback(() ->
                                mCallback.onPhoneTaskNormalized(taskId));
                    }
                });
        mProcessFailureTracker = new ShellProcessFailureTracker(failure ->
                callCallback(() -> mCallback.onDesktopProcessFailure(failure)));
        mPhoneOverviewRouter = new ShellPhoneOverviewRouter(
                context,
                mService,
                activityLauncher,
                error -> callCallback(() -> mCallback.onObserverError(error)));
        mPhoneWallpaperPolicy = new ShellPhoneDesktopWallpaperPolicy(
                mService,
                error -> callCallback(() -> mCallback.onObserverError(error)));
        mActivityStartController = new ShellActivityStartController(
                mService,
                error -> callCallback(() -> mCallback.onObserverError(error)),
                mProcessFailureTracker,
                null,
                mSecondaryHomeStartPolicy,
                mPhoneOverviewRouter,
                mPhoneWallpaperPolicy,
                mMigrationGuard,
                mTaskActivityModeGuard,
                mFullscreenTaskArea.launchGuard());
        mFreeformCleanup = new ShellFreeformTaskCleanup(
                mService,
                error -> callCallback(() -> mCallback.onObserverError(error)),
                taskId -> mDesktopOwnership.isRememberedDesktopTask(taskId));
        mTaskObservations = new FrameworkTaskObservationSource(
                context,
                mService,
                this::refreshFullscreenCaption,
                new FrameworkTaskObservationSource.Listener() {
                    @Override
                    public void onTasksSampled(
                            final long sampleSequence,
                            final int displayId,
                            final java.util.List<?> tasks,
                            final java.util.List<
                                    FrameworkTaskSnapshot>
                                    taskSnapshots) {
                        if (!observesDisplay(displayId)) return;
                        mPhoneChromeHome.observe(taskSnapshots);
                        mProcessFailureTracker.observeTasks(
                                displayId, taskSnapshots);
                        mDesktopOwnership.observeTasks(displayId, tasks,
                                mWindowFrames.framedTaskIds()::contains, sampleSequence);
                        reportDesktopTaskOwnership();
                        final java.util.List<FrameworkTaskSnapshot> managed = taskSnapshots.stream()
                                .filter(task -> mDesktopOwnership.isRememberedDesktopTask(task.taskId))
                                .toList();
                        mFreeformPolicy.observe(displayId, managed, mDesktopOwnership);
                        mTaskActivityModeGuard.observeTasks(displayId, managed);
                        mFocusController.onTasksSampled(taskSnapshots);
                        reconcileFocusAfterTaskRemoval(
                                displayId, taskSnapshots);
                        mFreeformCleanup.observeTasks(displayId,
                                managed.stream().map(task -> task.task).toList());
                        mWindowFrames.observe(displayId, taskSnapshots);
                    }

                    @Override
                    public void onTaskStackChanged() {
                        // TaskStackListener can miss focus/Z-order callbacks
                        // for organizer children. The framework observation
                        // source reports only actual sampled changes.
                        callCallback(mCallback::onTasksChanged);
                    }

                    @Override
                    public void onImmersiveRequest(
                            final int taskId,
                            final boolean requesting,
                            final boolean initialSample,
                            final boolean foreground) {
                        if (mClosed || !mDesktopOwnership.isRememberedDesktopTask(
                                taskId)) {
                            return;
                        }
                        callCallback(() -> mCallback.onImmersiveRequest(
                                taskId,
                                requesting,
                                initialSample,
                                foreground));
                    }

                    @Override
                    public void onWindowingModeChanged(
                            final int displayId,
                            final int taskId,
                            final int previousMode,
                            final int currentMode,
                            final int previousCaptionSourceId,
                            final boolean focused,
                            final java.util.List<FrameworkTaskSnapshot> previousTasks) {
                        if (!observesDisplay(displayId)) return;
                        boolean released = false;
                        boolean systemEntry = false;
                        try {
                            // Read before adoption: only MagicDesk's own fullscreen
                            // transitions already own a plane for the task.
                            systemEntry = currentMode == FrameworkTaskSnapshot.WINDOWING_MODE_FULLSCREEN
                                    && !mFullscreenTaskArea.ownsFullscreenTask(taskId);
                            released = mFullscreenTaskArea.onWindowingModeChanged(
                                    mService,
                                    displayId,
                                    taskId,
                                    currentMode,
                                    focused,
                                    previousTasks);
                        } catch (RuntimeException error) {
                            // Ownership failure must not discard the observed
                            // mode or the caption source needed by UI policy.
                            Log.w(TAG, "fullscreen ownership update failed task=" + taskId, error);
                            callCallback(() -> mCallback.onObserverError(
                                    "fullscreen ownership update failed task=" + taskId
                                            + " display=" + displayId + ": "
                                            + TaskDisplayAreaLaunchCommand.causeChain(error)));
                        }
                        final boolean backgroundAppFullscreenReleased = released;
                        final boolean systemFullscreenEntry = systemEntry;
                        mSelfTestTaskStackGuard.sample("windowing-mode");
                        if (!mDesktopOwnership.isRememberedDesktopTask(
                                taskId)) {
                            return;
                        }
                        callCallback(() -> mCallback.onWindowingModeChanged(
                                taskId,
                                previousMode,
                                currentMode,
                                previousCaptionSourceId,
                                backgroundAppFullscreenReleased,
                                systemFullscreenEntry));
                    }

                    @Override
                    public void onFreeformBoundsChanged(final FrameworkTaskSnapshot previous,
                            final FrameworkTaskSnapshot task) {
                        if (!observesDisplay(task.displayId) || !mDesktopOwnership.isRememberedDesktopTask(task.taskId)) {
                            return;
                        }
                        callCallback(() -> mCallback.onFreeformBoundsChanged(previous, task));
                    }

                    @Override
                    public void onError(final String error) {
                        callCallback(() -> mCallback.onObserverError(error));
                    }
                });
        mWorkspaceCoordinator = new ShellDesktopWorkspaceCoordinator(
                mService,
                mFullscreenTaskArea,
                mFocusController,
                mTaskObservations::requestSample);
    }

    void refreshTaskCaption(
            final int displayId,
            final int taskId,
            final int sourceId) throws ReflectiveOperationException {
        if (mClosed || displayId != mConfiguredDisplayId
                || !mDesktopOwnership.isRememberedDesktopTask(taskId)) {
            return;
        }
        // The mode is already fullscreen. Only force the application client
        // to discard the caption source retained by Nubia. A removed task
        // already satisfies that end state, so the late callback is a no-op.
        if (!TaskCaptionInsetsRefresher.refreshTask(
                mService, displayId, taskId, sourceId)) {
            Log.d(TAG, "skipped caption refresh for removed task=" + taskId);
            return;
        }
        Log.d(TAG, "refreshed native fullscreen caption task=" + taskId);
    }

    void start() throws ReflectiveOperationException {
        // Session ownership includes failed starts; close() unwinds all acquired listeners.
        HiddenTaskApi.registerTaskStackListener(mService, this);
        mRegistered = true;
        mInputWindowObservations.start();
        mTaskObservations.start();
    }

    /**
     * Configures the Desktop display; {@code windowFraming} says whether Desktop frames its
     * windows, and with which title bar and border.
     */
    void configure(
            final int displayId,
            final Rect displayBounds,
            final Rect workAreaBounds,
            final int desktopHostTaskId,
            final boolean homeRole,
            final DesktopCompatibilityPolicy compatibility,
            final WindowFraming windowFraming) {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        if (displayId < 0) {
            mWindowFrames.configure(null, null);
            // IActivityController can cancel starts system-wide. Keep task
            // observation alive between sessions, but never retain launch
            // interception after the desktop configuration is cleared.
            mPhoneOverviewRouter.stop();
            mPhoneChromeHome.configure(false);
            mSecondaryHomeStartPolicy.configure(Display.INVALID_DISPLAY);
            mPhoneWallpaperPolicy.configure(Display.INVALID_DISPLAY);
            mConfiguredDisplayId = Display.INVALID_DISPLAY;
            mFreeformPolicy.configure(Display.INVALID_DISPLAY);
            clearPendingPostRemovalFocus();
            mFocusController.configure(-1);
            mSystemDialogTracker.configure(
                    Display.INVALID_DISPLAY,
                    mInputWindowObservations.latestSnapshot());
            mSystemShadeTracker.configure(
                    Display.INVALID_DISPLAY,
                    mInputWindowObservations.latestSnapshot());
            mMigrationGuard.configure(-1, false);
            mFreeformCleanup.configure(-1);
            mTaskActivityModeGuard.configure(Display.INVALID_DISPLAY, false);
            mProcessFailureTracker.configure(Display.INVALID_DISPLAY);
            mTaskObservations.clearConfiguration();
            mDesktopChromeHost.close();
            mFullscreenTaskArea.configure(Display.INVALID_DISPLAY);
            mActivityStartController.close();
            mDesktopOwnership.configure(Display.INVALID_DISPLAY);
            reportDesktopTaskOwnership();
            return;
        }
        mCompatibility = java.util.Objects.requireNonNull(compatibility);
        mProcessFailureTracker.configure(displayId);
        mSecondaryHomeStartPolicy.configure(displayId);
        try {
            mActivityStartController.start();
        } catch (ReflectiveOperationException | RuntimeException error) {
            mPhoneOverviewRouter.stop();
            mSecondaryHomeStartPolicy.configure(Display.INVALID_DISPLAY);
            mActivityStartController.close();
            mProcessFailureTracker.configure(Display.INVALID_DISPLAY);
            throw new IllegalStateException(
                    "cannot enable desktop activity-start observation: "
                            + usefulMessage(error),
                    error);
        }
        mPhoneOverviewRouter.start(homeRole && mCompatibility.enabled(
                DesktopCompatibilityPolicy.Option.RECENTS_TO_HOME));
        mDesktopOwnership.configure(displayId);
        final boolean newDisplay = mConfiguredDisplayId != displayId;
        if (newDisplay) {
            mOrphanFramesSettled = false;
            try {
                // Startup inventories hidden windows too, before the bounded active sampler.
                mDesktopOwnership.observeTasks(displayId,
                        HiddenTaskApi.getTasks(mService, displayId),
                        mWindowFrames.framedTaskIds()::contains, 0);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("cannot adopt desktop freeform tasks", error);
            }
        }
        if (desktopHostTaskId >= 0) {
            mDesktopOwnership.markDesktopHost(desktopHostTaskId);
        }
        mFullscreenTaskArea.configure(displayId);
        mSurfaceOrder.configure(mService, displayId, mDesktopOwnership, homeRole);
        mDesktopChromeHost.configure(displayId);
        mPhoneChromeHome.configure(homeRole && displayId == Display.DEFAULT_DISPLAY);
        mConfiguredDisplayId = displayId;
        mFreeformPolicy.configure(displayId);
        mPhoneWallpaperPolicy.configure(displayId);
        clearPendingPostRemovalFocus();
        mFocusController.configure(displayId);
        mSystemDialogTracker.configure(
                displayId, mInputWindowObservations.latestSnapshot());
        mSystemShadeTracker.configure(
                displayId, mInputWindowObservations.latestSnapshot());
        mMigrationGuard.configure(displayId, false);
        // External tasks must remain outside phone-side Recents cleanup.
        mFreeformCleanup.configure(
                mCompatibility.enabled(DesktopCompatibilityPolicy.Option.STALE_RECENTS_CLEANUP)
                        && displayId == Display.DEFAULT_DISPLAY
                                ? displayId : -1);
        mTaskActivityModeGuard.configure(displayId, mCompatibility.enabled(
                DesktopCompatibilityPolicy.Option.ACTIVITY_HANDOFF_REPAIR));
        mTaskObservations.configure(
                displayId,
                displayBounds,
                workAreaBounds);
        mWindowFrames.configure(workAreaBounds, windowFraming.style());
        if (settlesOrphanFrames(mOrphanFramesSettled, windowFraming)) {
            mOrphanFramesSettled = true;
            adoptWindowFrames(displayId);
        }
        reportDesktopTaskOwnership();
    }

    /**
     * Whether a configuration settles the framed windows left on the display: once Desktop has
     * decided whether it frames windows. Until its setup audit tells, as after a privileged
     * service restart, the windows wait rather than return to freeform.
     */
    static boolean settlesOrphanFrames(final boolean settled, final WindowFraming windowFraming) {
        return !settled && windowFraming.decided();
    }

    /**
     * Takes on the framed windows that a privileged service which ended left on the display as
     * Desktop windows once the session frames windows; while it does not, they return to
     * freeform.
     */
    private void adoptWindowFrames(final int displayId) {
        try {
            for (final int taskId : mWindowFrames.adopt(displayId)) {
                mDesktopOwnership.markDesktop(taskId);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not take on window frames display=" + displayId, error);
            final String message = "could not take on window frames: " + usefulMessage(error);
            callCallback(() -> mCallback.onObserverError(message));
        }
    }


    boolean clearConfiguration(final int expectedDisplayId) {
        if (expectedDisplayId < 0
                || mConfiguredDisplayId != expectedDisplayId) {
            Log.i(TAG, "ignored stale task observer clear expectedDisplay="
                    + expectedDisplayId
                    + " configuredDisplay=" + mConfiguredDisplayId);
            return false;
        }
        // Framed windows return to freeform first; they are no captionless windows.
        mWindowFrames.releaseDisplay(expectedDisplayId);
        restoreCaptionlessWindows(expectedDisplayId);
        resetDesktopTaskDensities();
        configure(
                Display.INVALID_DISPLAY,
                new Rect(),
                new Rect(),
                -1, false, mCompatibility, WindowFraming.UNFRAMED);
        return true;
    }

    /**
     * Returns Desktop's captionless windows to freeform in place once Desktop stops drawing their
     * controls, so no window is left without a caption. Its title strip is gone when the session
     * ends or its process dies; a release returns windows to Android itself.
     */
    private void restoreCaptionlessWindows(final int displayId) {
        if (displayId < 0) {
            return;
        }
        for (final int taskId : mDesktopOwnership.desktopTaskIds()) {
            try {
                final Object task = HiddenTaskApi.findTask(mService, displayId, taskId);
                if (task == null || mDesktopOwnership.isDesktopHostTask(taskId)
                        || HiddenTaskApi.getTaskWindowingMode(task)
                                != FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW) {
                    continue;
                }
                final Rect bounds = HiddenTaskApi.readBounds(task);
                if (bounds == null || bounds.isEmpty()) {
                    continue;
                }
                ShellPreparedTaskTransition.applyWindow(mService, displayId, taskId, bounds,
                        DesktopTaskDensity.UNCHANGED, FrameworkTaskSnapshot.WINDOWING_MODE_FREEFORM);
                Log.i(TAG, "restored captionless window task=" + taskId + " display=" + displayId);
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(TAG, "could not restore captionless window task=" + taskId, error);
            }
        }
    }

    void setExternalTaskMigrationProtection(final boolean enabled) {
        mMigrationGuard.configure(mConfiguredDisplayId, enabled
                && mCompatibility.enabled(DesktopCompatibilityPolicy.Option.PHONE_TASK_ISOLATION));
    }

    private boolean refreshFullscreenCaption() {
        return mCompatibility.enabled(DesktopCompatibilityPolicy.Option.CAPTION_REFRESH);
    }

    private boolean observesDisplay(int displayId) {
        return !mClosed && displayId >= 0 && mConfiguredDisplayId == displayId;
    }

    void executeWorkspaceCommand(
            final long sequence,
            final DesktopWorkspaceCommand command) {
        final ShellDesktopWorkspaceCoordinator.Result result =
                executeWorkspaceCommand(command);
        signalDesktopWorkspaceCommandResult(
                sequence, result.success, result.taskCount, result.error);
    }

    void notifyInputFocusRefreshComplete(final int taskId) {
        mFocusController.onInputFocusRefreshCompleted(taskId);
    }

    private ShellDesktopWorkspaceCoordinator.Result executeWorkspaceCommand(
            final DesktopWorkspaceCommand command) {
        if (mClosed) {
            return ShellDesktopWorkspaceCoordinator.Result.failure(
                    0, "task observer is closed");
        }
        if (command == null) {
            return ShellDesktopWorkspaceCoordinator.Result.failure(
                    0, "missing desktop workspace command");
        }
        if (command.displayId != mConfiguredDisplayId) {
            return ShellDesktopWorkspaceCoordinator.Result.failure(
                    0, "stale workspace display " + command.displayId
                            + "; configured=" + mConfiguredDisplayId);
        }
        return mWorkspaceCoordinator.execute(command);
    }

    boolean configureDesktopHomeDelegate(final int displayId, final int taskId,
            final IBinder activityToken) {
        if (displayId != mConfiguredDisplayId || mClosed) {
            throw new IllegalStateException("HOME delegate belongs to an inactive display");
        }
        if (activityToken == null) {
            throw new IllegalArgumentException("missing activity token");
        }
        try {
            final FrameworkTaskSnapshot task = FrameworkTaskSnapshotSource.findTask(
                    mService, displayId, taskId);
            final boolean launcher = task != null && task.isHome()
                    && DesktopInfrastructureTasks.isRegularLauncher(task.componentName);
            if (launcher && task.displayAreaFeatureId <= TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId()) {
                return false; // Default (or unknown) area: never disable the user's Start window.
            }
            final FrameworkTaskSnapshot host = FrameworkTaskSnapshotSource.findTask(
                    mService, displayId, mDesktopOwnership.desktopHostTaskId());
            if (task == null || host == null || !task.isHome()
                    || !(launcher || DesktopHostComponents.isHostComponentName(task.componentName))
                    || task.rootTaskId < 0 || host.rootTaskId < 0
                    || task.rootTaskId == host.rootTaskId) {
                throw new IllegalArgumentException("not an auxiliary desktop HOME task");
            }
            final boolean chromeOwnsRoot = mDesktopChromeHost.ownsRoot(task);
            final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
            final Object transaction = windowing.newTransaction();
            // A delegate owns only its leaf. Root policy must not disable
            // sibling chrome focus or make an opaque delegate cover it.
            final Object leaf = HiddenTaskApi.getTaskToken(task.task);
            windowing.setFocusable(transaction, leaf, false);
            windowing.setForceTranslucent(transaction, leaf, true);
            windowing.reorder(transaction, leaf, false);
            if (!chromeOwnsRoot && task.rootTaskId != task.taskId) {
                // Independent HOME roots retain their navigation-only policy
                // and remain alive until their task display area is removed.
                final Object root = HiddenTaskApi.requireRootTaskToken(
                        mService, displayId, task.rootTaskId);
                windowing.setFocusable(transaction, root, false);
                windowing.setForceTranslucent(transaction, root, true);
                windowing.reorder(transaction, root, false);
            }
            FrameworkActivityInputApi.setRecordInputSinkEnabled(activityToken, false);
            ShellWindowTransitionExecutor.applyAtomic(
                    mService, windowing.transactionClass(), transaction);
            return true;
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("cannot configure desktop HOME delegate", error);
        }
    }

    void configureDesktopActivityInput(
            final int displayId,
            final IBinder activityToken) {
        if (displayId != mConfiguredDisplayId) {
            throw new IllegalStateException(
                    "stale desktop activity display " + displayId
                            + "; configured=" + mConfiguredDisplayId);
        }
        if (activityToken == null) {
            throw new IllegalArgumentException("missing activity token");
        }
        FrameworkActivityInputApi.setRecordInputSinkEnabled(
                activityToken, false);
    }

    TaskWindowSnapshot inspectTaskWindow(
            final int displayId,
            final int taskId) {
        try {
            final Object task = HiddenTaskApi.findTask(
                    mService, Display.INVALID_DISPLAY, taskId);
            if (task == null
                    || HiddenTaskApi.getTaskDisplayId(task) != displayId) {
                return null;
            }
            boolean visibilityKnown = true;
            boolean visible = false;
            try {
                visible = HiddenTaskApi.isTaskVisible(task);
            } catch (ReflectiveOperationException error) {
                visibilityKnown = false;
            }
            boolean focusKnown = true;
            boolean focused = false;
            try {
                focused = HiddenTaskApi.isTaskFocused(task);
            } catch (ReflectiveOperationException error) {
                focusKnown = false;
            }
            return new TaskWindowSnapshot(
                    taskId,
                    displayId,
                    HiddenTaskApi.getTaskWindowingMode(task),
                    visible,
                    visibilityKnown,
                    focused,
                    focusKnown);
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot inspect task window: " + usefulMessage(error),
                    error);
        }
    }

    int launchDesktopHost(
            final int displayId,
            final String intentUri) {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        try {
            final int taskId = mDesktopHostLauncher.launch(
                    displayId, intentUri);
            reportDesktopTaskOwnership();
            return taskId;
        } catch (ReflectiveOperationException | RuntimeException error) {
            // Keep the host's bounded pre-cleanup evidence across Binder.
            throw new IllegalStateException(
                    "cannot launch desktop host: " + ShellAccess.usefulMessage(error),
                    error);
        }
    }

    void setDesktopChromeFocusable(final int displayId, final int taskId,
            final boolean focusable) {
        if (mClosed || displayId != mConfiguredDisplayId) {
            throw new IllegalStateException("desktop chrome session is unavailable");
        }
        mDesktopChromeHost.setFocusable(displayId, taskId, focusable);
    }

    int prepareDesktopChromeHost(final int displayId, final boolean requireTrustedOverlay) {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        if (displayId != mConfiguredDisplayId) {
            throw new IllegalStateException(
                    "stale panel display " + displayId
                            + "; configured=" + mConfiguredDisplayId);
        }
        try {
            return mDesktopChromeHost.prepare(displayId, requireTrustedOverlay);
        } catch (RuntimeException error) {
            throw new IllegalStateException(
                    "cannot prepare desktop chrome host: "
                            + usefulMessage(error),
                    error);
        }
    }

    boolean concealFullscreenTaskPlanes(final int displayId) {
        return displayId == mConfiguredDisplayId
                && mFullscreenTaskArea.concealForShowDesktop(displayId);
    }

    boolean restoreFullscreenTask(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi) {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        if (isFramedWindow(taskId)) {
            // A framed window keeps its frame; restoring gives it back its title bar.
            return placeFramedWindow(displayId, taskId, bounds, null);
        }
        try (ShellDesktopFocusController.FocusTransfer ignored =
                mFocusController.beginFocusTransfer()) {
            return showFramedWindow(displayId, taskId, bounds, null, densityDpi)
                    || mFullscreenTaskArea.restoreTask(
                            mService, displayId, taskId, bounds, densityDpi,
                            FrameworkTaskSnapshot.WINDOWING_MODE_FREEFORM, null);
        }
    }

    /** Whether a task is a window in its frame, not one that left it for a fullscreen plane. */
    private boolean isFramedWindow(final int taskId) {
        return mWindowFrames.isFramed(taskId) && !mFullscreenTaskArea.ownsFullscreenTask(taskId);
    }

    /**
     * Shows a Desktop window at window {@code bounds} in MagicDesk's frame while Desktop frames
     * windows, with {@code geometry} or, when null, its title bar and border. A window is framed
     * where it is in one transition. A task in a fullscreen plane leaves it in one transition too,
     * into the content root of a window whose frame started hidden, so Android's caption never
     * shows and the window never shows without its frame. False when Desktop does not frame
     * windows, or when the frame failed and the task is left to Android's presentation.
     */
    private boolean showFramedWindow(final int displayId, final int taskId, final Rect bounds,
            final WindowFrameGeometry geometry, final int densityDpi) {
        if (mWindowFrames.style() == null || displayId != mConfiguredDisplayId
                || bounds == null || bounds.isEmpty()) {
            return false;
        }
        try {
            if (mFullscreenTaskArea.ownsFullscreenTask(taskId)) {
                final ShellWindowFrames.Prepared prepared =
                        mWindowFrames.prepare(displayId, taskId, new Rect(bounds), geometry);
                if (!mFullscreenTaskArea.restoreTask(mService, displayId, taskId,
                        prepared.content(), densityDpi,
                        FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW,
                        prepared.parentToken())) {
                    // The plane keeps a task that did not leave it; Android presents one that
                    // left it without completing its window.
                    mWindowFrames.discard(prepared);
                    return false;
                }
                mWindowFrames.attach(prepared);
                return true;
            }
            mWindowFrames.frame(displayId, taskId, new Rect(bounds), geometry, densityDpi,
                    ShellWindowTransitionExecutor.SystemTransition.CHANGE);
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            reportFrameFailure(taskId, error);
            return false;
        }
    }

    /**
     * Lets go of the frame of a window that entered a fullscreen plane: the window's root, which
     * only its frame is left in, goes at once rather than at the next task sample.
     */
    private void releaseFullscreenFrame(final int taskId) {
        try {
            mWindowFrames.release(taskId);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not release window frame task=" + taskId, error);
            final String message = "could not release window frame " + taskId + ": "
                    + usefulMessage(error);
            callCallback(() -> mCallback.onObserverError(message));
        }
    }

    private void reportFrameFailure(final int taskId, final Throwable error) {
        Log.w(TAG, "could not frame window task=" + taskId, error);
        final String message = "could not frame window " + taskId + ": " + usefulMessage(error);
        callCallback(() -> mCallback.onObserverError(message));
    }

    /**
     * How a window launched hidden at window {@code bounds} is shown; see {@link #shownWindow}.
     * The window waits behind the desktop until then, where Android trims a task excluded from
     * recents once another task starts, as the window's frame does: the window, which its launch
     * claimed as it identified the task, is exempt first.
     */
    private ShellTaskLauncher.WindowReveal windowReveal(final Rect bounds, final int densityDpi,
            final boolean captionless) {
        final ShellTaskLauncher.WindowReveal shown = shownWindow(bounds, densityDpi, captionless);
        return new ShellTaskLauncher.WindowReveal() {
            @Override public Rect launchBounds() {
                return shown.launchBounds();
            }

            @Override public int windowingMode() {
                return shown.windowingMode();
            }

            @Override public int reveal(final int displayId, final int taskId)
                    throws ReflectiveOperationException {
                retainDesktopWindows();
                return shown.reveal(displayId, taskId);
            }
        };
    }

    /**
     * How a window launched hidden at window {@code bounds} is shown: in MagicDesk's frame while
     * Desktop frames windows, without a title bar or border when it is maximized captionless;
     * otherwise as Android presents it, which a window whose frame failed falls back to.
     */
    private ShellTaskLauncher.WindowReveal shownWindow(final Rect bounds, final int densityDpi,
            final boolean captionless) {
        final ShellTaskLauncher.WindowReveal android =
                ShellTaskLauncher.androidWindow(mService, bounds, densityDpi, captionless);
        if (mWindowFrames.style() == null || bounds == null || bounds.isEmpty()) {
            return android;
        }
        final Rect window = new Rect(bounds);
        final WindowFrameGeometry geometry = captionless ? WindowFrameGeometry.NONE : null;
        // The application starts at its content bounds, so showing its frame does not resize it.
        final Rect content = ShellWindowFrames.content(
                window, mWindowFrames.geometryAt(window, geometry));
        return new ShellTaskLauncher.WindowReveal() {
            @Override public Rect launchBounds() {
                return new Rect(content);
            }

            @Override public int windowingMode() {
                return FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW;
            }

            @Override public int reveal(final int displayId, final int taskId)
                    throws ReflectiveOperationException {
                try {
                    mWindowFrames.frame(displayId, taskId, window, geometry, densityDpi,
                            ShellWindowTransitionExecutor.SystemTransition.OPEN);
                    return FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW;
                } catch (ReflectiveOperationException | RuntimeException error) {
                    reportFrameFailure(taskId, error);
                    return android.reveal(displayId, taskId);
                }
            }
        };
    }

    /**
     * Places a framed window: at its frame's own title bar and border when {@code frame} is null.
     * The window keeps its windowing mode, root and place in the stack.
     */
    private boolean placeFramedWindow(final int displayId, final int taskId, final Rect bounds,
            final WindowFrameGeometry frame) {
        try (ShellDesktopFocusController.FocusTransfer ignored =
                mFocusController.beginFocusTransfer()) {
            return mWindowFrames.place(displayId, taskId, new Rect(bounds), frame);
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot place framed window: " + usefulMessage(error), error);
        }
    }

    /**
     * Places Desktop windows at window {@code bounds}. A request that holds framed windows is one
     * transition, in which each framed window moves with its root and frame and takes its frame's
     * own title bar and border; any other request is ordinary task geometry.
     */
    void resizeDesktopWindows(final int displayId, final int[] taskIds, final Rect[] bounds)
            throws ReflectiveOperationException {
        boolean framed = false;
        for (final int taskId : taskIds) {
            framed |= displayId == mConfiguredDisplayId && isFramedWindow(taskId);
        }
        if (!framed) {
            TaskWindowingCommand.resizeBounds(mService, displayId, taskIds, bounds);
            return;
        }
        final java.util.List<ShellWindowFrames.Placement> placements = new java.util.ArrayList<>();
        try (ShellDesktopFocusController.FocusTransfer ignored =
                mFocusController.beginFocusTransfer()) {
            TaskWindowingCommand.resizeBounds(mService, displayId, taskIds, bounds,
                    framedWindows(displayId, false, placements));
            mWindowFrames.placed(placements);
        }
    }

    /**
     * The framed windows of this Desktop, which their frames place in a caller's transaction,
     * collecting each placement for {@link ShellWindowFrames#placed} once it commits. With
     * {@code keepUnmoved}, a window that stays where it is keeps its frame.
     */
    private TaskWindowingCommand.FramedWindows framedWindows(final int displayId,
            final boolean keepUnmoved, final java.util.List<ShellWindowFrames.Placement> placements) {
        return new TaskWindowingCommand.FramedWindows() {
            @Override public boolean frames(final int taskId) {
                return isFramedWindow(taskId);
            }

            @Override public boolean addPlacement(final int taskId, final Rect window,
                    final FrameworkWindowingApi windowing, final Object transaction)
                    throws ReflectiveOperationException {
                final ShellWindowFrames.Placement placement = isFramedWindow(taskId)
                        ? mWindowFrames.addPlacement(
                                displayId, taskId, window, keepUnmoved, windowing, transaction)
                        : null;
                if (placement == null) return false;
                placements.add(placement);
                return true;
            }
        };
    }

    /**
     * Restores Desktop windows, listed back to front, at window {@code bounds} in one transition:
     * a framed window through its frame and any other as a freeform window. Desktop's own windows
     * keep MagicDesk's frame; Android's caption never replaces it.
     */
    void restoreDesktopWindows(final int displayId, final int[] taskIds, final Rect[] bounds) {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        if (displayId != mConfiguredDisplayId) {
            throw new IllegalArgumentException("display is not configured: " + displayId);
        }
        final java.util.List<ShellWindowFrames.Placement> placements = new java.util.ArrayList<>();
        try (ShellDesktopFocusController.FocusTransfer ignored =
                mFocusController.beginFocusTransfer()) {
            TaskWindowingCommand.restoreLayout(mService, displayId, taskIds, bounds,
                    framedWindows(displayId, true, placements));
            mWindowFrames.placed(placements);
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot restore desktop windows: " + usefulMessage(error), error);
        }
    }

    /**
     * Frames a Desktop window with MagicDesk's title bar and border at window {@code bounds},
     * or moves and resizes a framed window there; see {@link ShellWindowFrames}.
     */
    boolean frameDesktopWindow(
            final int displayId,
            final int taskId,
            final Rect bounds) {
        if (mClosed || displayId != mConfiguredDisplayId || taskId < 0
                || bounds == null || bounds.isEmpty()) {
            return false;
        }
        if (mDesktopOwnership.isDesktopHostTask(taskId)
                || !mDesktopOwnership.isRememberedDesktopTask(taskId)) {
            throw new IllegalArgumentException("task is not a window of this Desktop: " + taskId);
        }
        try (ShellDesktopFocusController.FocusTransfer ignored =
                mFocusController.beginFocusTransfer()) {
            mWindowFrames.frame(displayId, taskId, new Rect(bounds), null,
                    DesktopTaskDensity.UNCHANGED,
                    ShellWindowTransitionExecutor.SystemTransition.CHANGE);
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot frame desktop window: " + usefulMessage(error), error);
        }
    }

    /** Returns a framed Desktop window to a freeform window at its window bounds. */
    boolean unframeDesktopWindow(final int displayId, final int taskId) {
        if (mClosed || displayId != mConfiguredDisplayId || taskId < 0) {
            return false;
        }
        try (ShellDesktopFocusController.FocusTransfer ignored =
                mFocusController.beginFocusTransfer()) {
            return mWindowFrames.unframe(taskId);
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot unframe desktop window: " + usefulMessage(error), error);
        }
    }

    /**
     * Maximizes a desktop window without Android's caption: MULTI_WINDOW at the work area,
     * from a window or a fullscreen plane. {@link #restoreFullscreenTask} returns it to freeform.
     */
    boolean maximizeCaptionlessTask(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi) {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        if (isFramedWindow(taskId)) {
            // A framed window fills the work area without its title bar or border; the title
            // strip carries its controls.
            return placeFramedWindow(displayId, taskId, bounds, WindowFrameGeometry.NONE);
        }
        try (ShellDesktopFocusController.FocusTransfer ignored =
                mFocusController.beginFocusTransfer()) {
            return showFramedWindow(displayId, taskId, bounds, WindowFrameGeometry.NONE, densityDpi)
                    || mFullscreenTaskArea.restoreTask(
                            mService, displayId, taskId, bounds, densityDpi,
                            FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW, null);
        }
    }

    boolean beginAppFullscreenTask(
            final int displayId,
            final int taskId,
            final Rect restoreBounds,
            final int densityDpi) {
        if (mClosed || displayId != mConfiguredDisplayId) {
            return false;
        }
        try (ShellDesktopFocusController.FocusTransfer ignored =
                mFocusController.beginFocusTransfer()) {
            mDesktopOwnership.markDesktop(taskId);
            final boolean entered = mFullscreenTaskArea.beginAppFullscreen(
                    mService,
                    displayId,
                    taskId,
                    restoreBounds,
                    refreshFullscreenCaption(),
                    densityDpi);
            if (entered) releaseFullscreenFrame(taskId);
            reportDesktopTaskOwnership();
            return entered;
        }
    }

    boolean beginFullscreenTask(
            final int displayId,
            final int taskId,
            final int densityDpi) {
        if (mClosed || displayId != mConfiguredDisplayId) {
            return false;
        }
        try (ShellDesktopFocusController.FocusTransfer ignored =
                mFocusController.beginFocusTransfer()) {
            mDesktopOwnership.markDesktop(taskId);
            final boolean entered = mFullscreenTaskArea.beginFullscreen(
                    mService,
                    displayId,
                    taskId,
                    refreshFullscreenCaption(),
                    densityDpi);
            if (entered) releaseFullscreenFrame(taskId);
            reportDesktopTaskOwnership();
            return entered;
        }
    }

    /** Claims a task as a Desktop window: freeform, or captionless when it is maximized. */
    boolean beginWindowedTask(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi,
            final boolean captionless) {
        if (mClosed || displayId != mConfiguredDisplayId
                || taskId < 0 || bounds == null || bounds.isEmpty()) {
            return false;
        }
        try (ShellDesktopFocusController.FocusTransfer ignored =
                mFocusController.beginFocusTransfer()) {
            HiddenTaskApi.requireTask(mService, displayId, taskId);
            // Claim before submitting the transition. On display 0 the same
            // observer otherwise treats a previously fullscreen phone task as
            // an accidental WMShell migration and immediately restores it.
            mDesktopOwnership.markDesktop(taskId);
            // A background task waits behind HOME until it shows, as its new frame starts.
            retainDesktopWindows();
            if (!showFramedWindow(displayId, taskId, bounds,
                    captionless ? WindowFrameGeometry.NONE : null, densityDpi)
                    && !mFullscreenTaskArea.restoreTask(mService, displayId, taskId,
                            new Rect(bounds), densityDpi, captionless
                                    ? FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW
                                    : FrameworkTaskSnapshot.WINDOWING_MODE_FREEFORM, null)) {
                throw new IllegalStateException("could not enter the windowed workspace");
            }
            reportDesktopTaskOwnership();
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot attach windowed task: "
                            + usefulMessage(error),
                    error);
        }
    }

    /**
     * Moves a running task of display {@code sourceDisplayId} into this Desktop as a window at
     * window {@code bounds} in MagicDesk's frame, maximized captionless with {@code captionless}:
     * the frame waits hidden on the display, and the transfer that moves the task shows it in
     * its frame; see {@link ShellWindowFrames#transfer}. The task becomes a Desktop window, as an
     * attached one does. Returns the transfer's report, {@code surfaceReference} naming the
     * desktop pixel its surface observation samples, or null.
     */
    String transferWindowedTask(
            final int displayId,
            final int taskId,
            final int sourceDisplayId,
            final Rect bounds,
            final int densityDpi,
            final boolean captionless,
            final String surfaceReference) {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        if (displayId != mConfiguredDisplayId) {
            throw new IllegalArgumentException("display is not configured: " + displayId);
        }
        if (mWindowFrames.style() == null) {
            throw new IllegalStateException("Desktop does not frame windows");
        }
        if (taskId < 0 || sourceDisplayId < 0 || sourceDisplayId == displayId
                || bounds == null || bounds.isEmpty()) {
            throw new IllegalArgumentException("invalid window transfer");
        }
        final DesktopTransitionSurfaceProbe.Reference reference = surfaceReference == null
                ? null : DesktopTransitionSurfaceProbe.Reference.parse(
                        surfaceReference.trim().split("\\s+"), 0);
        try (ShellDesktopFocusController.FocusTransfer ignored =
                mFocusController.beginFocusTransfer()) {
            // Claim before submitting the transition, as an attached window is. Preparing the
            // task on its source reports it there, which must not withdraw the claim.
            mDesktopOwnership.beginArrival(taskId);
            // A window can wait behind HOME as it arrives, as its new frame starts.
            retainDesktopWindows();
            boolean returned = false;
            try {
                final DesktopTransitionSurfaceProbe.Result observation = mWindowFrames.transfer(
                        displayId, taskId, sourceDisplayId, new Rect(bounds),
                        captionless ? WindowFrameGeometry.NONE : null, densityDpi, reference);
                return TaskDisplayAreaLaunchCommand.moveReport(taskId, observation);
            } catch (ReflectiveOperationException | RuntimeException error) {
                // A task that a failed transfer returned to its source is no window here.
                try {
                    returned = HiddenTaskApi.findTask(mService, displayId, taskId) == null;
                } catch (ReflectiveOperationException | RuntimeException lookup) {
                    error.addSuppressed(lookup);
                }
                throw error;
            } finally {
                mDesktopOwnership.finishArrival(taskId, !returned);
                reportDesktopTaskOwnership();
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot transfer windowed task: " + usefulMessage(error), error);
        }
    }

    boolean protectExplicitFullscreenTask(
            final int displayId,
            final int taskId) {
        if (mClosed || displayId != mConfiguredDisplayId || taskId < 0) {
            return false;
        }
        try {
            final Object task = HiddenTaskApi.requireTask(
                    mService, displayId, taskId);
            return mTaskActivityModeGuard.onExplicitFullscreenTaskIdentified(
                    taskId,
                    HiddenTaskApi.getTaskComponent(task),
                    displayId);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not protect explicit fullscreen task="
                    + taskId, error);
            return false;
        }
    }

    boolean closeDesktopTask(
            final int displayId,
            final int taskId,
            final int focusTaskId) {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        try (ShellDesktopFocusController.FocusTransfer ignored =
                mFocusController.beginFocusTransfer()) {
            final ShellFullscreenTaskArea.CloseResult result =
                    mFullscreenTaskArea.closeTask(
                            mService, displayId, taskId, focusTaskId);
            return result == ShellFullscreenTaskArea.CloseResult.SUCCEEDED;
        }
    }

    /** Launches a Desktop window: freeform, or captionless when it is maximized. */
    int launchWindowedTask(
            final int displayId,
            final Intent intent,
            final Rect bounds,
            final int densityDpi,
            final boolean captionless) {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        if (displayId != mConfiguredDisplayId) {
            throw new IllegalArgumentException(
                    "display is not configured: " + displayId);
        }
        try (ShellDesktopFocusController.FocusTransfer transfer =
                mFocusController.beginFocusTransfer()) {
            mFullscreenTaskArea.prepareLaunch(mService, displayId);
            final int taskId = mTaskLauncher.launchWindowed(
                    displayId, intent, windowReveal(bounds, densityDpi, captionless));
            return finishTaskLaunch(taskId);
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot launch windowed task: "
                            + usefulMessage(error),
                    error);
        }
    }

    int launchFullscreenTask(
            final int displayId,
            final Intent intent,
            final int densityDpi) {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        if (displayId != mConfiguredDisplayId) {
            throw new IllegalArgumentException(
                    "display is not configured: " + displayId);
        }
        try (ShellDesktopFocusController.FocusTransfer transfer =
                mFocusController.beginFocusTransfer()) {
            final int taskId = mFullscreenTaskArea.launchFullscreen(
                    mService,
                    displayId,
                    taskAreaToken -> mTaskLauncher.launchFullscreen(
                            displayId, intent, taskAreaToken),
                    densityDpi);
            return finishTaskLaunch(taskId);
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot launch fullscreen task: "
                            + usefulMessage(error),
                    error);
        }
    }

    int launchAppShortcut(
            final int displayId,
            final String packageName,
            final String shortcutId,
            final UserHandle user,
            final int windowingMode,
            final Rect bounds,
            final int densityDpi,
            final int existingTaskId) {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        if (displayId != mConfiguredDisplayId) {
            throw new IllegalArgumentException(
                    "display is not configured: " + displayId);
        }
        // A window opens freeform, or captionless when it is maximized.
        final boolean window = ShellDesktopTaskOwnership.isWindowMode(windowingMode);
        try (ShellDesktopFocusController.FocusTransfer transfer =
                mFocusController.beginFocusTransfer()) {
            final int taskId;
            if (existingTaskId >= 0 || window) {
                mFullscreenTaskArea.prepareLaunch(mService, displayId);
            }
            if (existingTaskId >= 0) {
                mTaskLauncher.launchShortcutInTask(
                        displayId,
                        existingTaskId,
                        packageName,
                        shortcutId,
                        user);
                taskId = existingTaskId;
            } else if (window) {
                if (bounds == null || bounds.isEmpty()) {
                    throw new IllegalArgumentException(
                            "windowed shortcut requires bounds");
                }
                taskId = mTaskLauncher.launchShortcutWindowed(
                        displayId,
                        packageName,
                        shortcutId,
                        user,
                        windowReveal(bounds, densityDpi, windowingMode
                                == FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW));
            } else if (windowingMode
                    == FrameworkTaskSnapshot.WINDOWING_MODE_FULLSCREEN) {
                taskId = mFullscreenTaskArea.launchFullscreen(
                        mService,
                        displayId,
                        taskAreaToken -> mTaskLauncher
                                .launchShortcutFullscreen(
                                        displayId,
                                        packageName,
                                        shortcutId,
                                        user,
                                        taskAreaToken),
                        densityDpi);
            } else {
                throw new IllegalArgumentException(
                        "unsupported shortcut windowing mode: " + windowingMode);
            }
            return finishTaskLaunch(taskId);
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot launch app shortcut: " + usefulMessage(error), error);
        }
    }

    int launchPendingActivity(
            final int displayId,
            final String expectedPackage,
            final ComponentName expectedComponent,
            final PendingIntent pendingIntent,
            final int windowingMode,
            final Rect bounds,
            final int densityDpi,
            final int existingTaskId) {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        if (displayId != mConfiguredDisplayId) {
            throw new IllegalArgumentException(
                    "display is not configured: " + displayId);
        }
        // A window opens freeform, or captionless when it is maximized.
        final boolean window = ShellDesktopTaskOwnership.isWindowMode(windowingMode);
        try (ShellDesktopFocusController.FocusTransfer transfer =
                mFocusController.beginFocusTransfer()) {
            final int taskId;
            if (existingTaskId >= 0 || window) {
                mFullscreenTaskArea.prepareLaunch(mService, displayId);
            }
            if (existingTaskId >= 0) {
                mTaskLauncher.launchPendingActivityInTask(
                        displayId,
                        existingTaskId,
                        expectedPackage,
                        expectedComponent,
                        pendingIntent);
                taskId = existingTaskId;
            } else if (window) {
                if (bounds == null || bounds.isEmpty()) {
                    throw new IllegalArgumentException(
                            "windowed pending Activity requires bounds");
                }
                taskId = mTaskLauncher.launchPendingActivityWindowed(
                        displayId,
                        expectedPackage,
                        expectedComponent,
                        pendingIntent,
                        windowReveal(bounds, densityDpi, windowingMode
                                == FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW));
            } else if (windowingMode
                    == FrameworkTaskSnapshot.WINDOWING_MODE_FULLSCREEN) {
                taskId = mFullscreenTaskArea.launchFullscreen(
                        mService,
                        displayId,
                        taskAreaToken -> mTaskLauncher
                                .launchPendingActivityFullscreen(
                                        displayId,
                                        expectedPackage,
                                        expectedComponent,
                                        pendingIntent,
                                        taskAreaToken),
                        densityDpi);
            } else {
                throw new IllegalArgumentException(
                        "unsupported pending Activity windowing mode: "
                                + windowingMode);
            }
            return finishTaskLaunch(taskId);
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot launch pending Activity: "
                            + usefulMessage(error),
                    error);
        }
    }

    void releaseDesktopTasks(final int[] taskIds) {
        if (mClosed || mConfiguredDisplayId < 0 || taskIds == null) {
            throw new IllegalStateException("desktop task ownership is unavailable");
        }
        for (final int taskId : taskIds) {
            if (mDesktopOwnership.isDesktopHostTask(taskId)
                    || !mDesktopOwnership.isRememberedDesktopTask(taskId)) {
                throw new IllegalArgumentException("task is not owned by this Desktop: " + taskId);
            }
        }
        // Suppress native re-adoption during this explicit ownership handoff.
        // Publish only after the topology owner completes or reconciles it.
        mDesktopOwnership.beginRelease(taskIds);
        for (final int taskId : taskIds) {
            mFreeformPolicy.release(taskId);
            mMigrationGuard.forget(taskId);
            mTaskActivityModeGuard.onTaskRemoved(taskId);
            mFreeformCleanup.forget(taskId);
        }
        try (ShellDesktopFocusController.FocusTransfer ignored =
                mFocusController.beginFocusTransfer()) {
            // Android receives framed windows as the freeform windows they were.
            for (final int taskId : taskIds) {
                mWindowFrames.unframe(taskId);
            }
            mFullscreenTaskArea.releaseToAndroid(mService, mConfiguredDisplayId, taskIds);
        } catch (ReflectiveOperationException | RuntimeException error) {
            final var tasks = new HiddenTaskApi.DisplayTasks(mService, mConfiguredDisplayId);
            for (final int taskId : taskIds) {
                try {
                    final Object live = tasks.find(taskId);
                    if (live != null && (mFullscreenTaskArea.ownsFullscreenTask(taskId)
                            || HiddenTaskApi.getTaskWindowingMode(live)
                                    != FrameworkTaskSnapshot.WINDOWING_MODE_FULLSCREEN)) {
                        mDesktopOwnership.markDesktop(taskId);
                    }
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    mDesktopOwnership.markDesktop(taskId);
                    error.addSuppressed(unavailable);
                }
            }
            Log.w(TAG, "could not release desktop tasks display=" + mConfiguredDisplayId
                    + " tasks=" + java.util.Arrays.toString(taskIds), error);
            throw new IllegalStateException("could not release desktop tasks: "
                    + usefulMessage(error), error);
        } finally {
            // Ignore reads begun before handoff completion, without blocking the sampler.
            mDesktopOwnership.finishRelease(taskIds, mTaskObservations.nextSampleSequence());
            reportDesktopTaskOwnership();
            signalChange("desktop task ownership released");
        }
    }

    private int finishTaskLaunch(final int taskId) {
        reportDesktopTaskOwnership();
        mTaskObservations.requestSample();
        // OPEN is submitted; drawing and input focus arrive asynchronously.
        // A slow first frame or a self-closing Activity is not a launch failure.
        return taskId;
    }

    boolean setDesktopTaskDensity(
            final int displayId,
            final int[] taskIds,
            final int densityDpi) {
        if (mClosed || displayId != mConfiguredDisplayId
                || taskIds == null || taskIds.length == 0
                || densityDpi == DesktopTaskDensity.UNCHANGED) {
            return false;
        }
        try {
            final FrameworkWindowingApi windowing =
                    FrameworkRuntime.current().windowing();
            final Class<?> transactionClass = windowing.transactionClass();
            final Object transaction = windowing.newTransaction();
            final var tasks = new HiddenTaskApi.DisplayTasks(mService, displayId);
            for (final int taskId : taskIds) {
                final Object task = tasks.require(taskId);
                if (mDesktopOwnership.isDesktopHostTask(taskId)
                        || !mDesktopOwnership.isDesktopTask(task)) {
                    throw new IllegalArgumentException(
                            "task is outside the desktop workspace: "
                                    + taskId);
                }
                DesktopTaskDensity.apply(
                        windowing,
                        transaction,
                        HiddenTaskApi.getTaskToken(task),
                        densityDpi);
                mFullscreenTaskArea.addDensityOperation(
                        windowing, transaction, taskId, densityDpi);
            }
            ShellWindowTransitionExecutor.applyAtomic(
                    mService, transactionClass, transaction);
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot apply desktop task density: "
                            + usefulMessage(error),
                    error);
        }
    }

    private void resetDesktopTaskDensities() {
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        if (!windowing.supportsDensityOverride()) {
            return;
        }
        try {
            final Class<?> transactionClass = windowing.transactionClass();
            final Object transaction = windowing.newTransaction();
            final var tasks = new HiddenTaskApi.DisplayTasks(mService, Display.INVALID_DISPLAY);
            int resetCount = 0;
            for (final int taskId : mDesktopOwnership.desktopTaskIds()) {
                if (mDesktopOwnership.isDesktopHostTask(taskId)) {
                    continue;
                }
                final Object task = tasks.find(taskId);
                if (task == null) {
                    continue;
                }
                DesktopTaskDensity.apply(
                        windowing,
                        transaction,
                        HiddenTaskApi.getTaskToken(task),
                        DesktopTaskDensity.INHERIT);
                mFullscreenTaskArea.addDensityOperation(
                        windowing,
                        transaction,
                        taskId,
                        DesktopTaskDensity.INHERIT);
                resetCount++;
            }
            if (resetCount > 0) {
                ShellWindowTransitionExecutor.applyAtomic(
                        mService, transactionClass, transaction);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not reset desktop task densities", error);
        }
    }

    void launchTaskAction(
            final int displayId,
            final int taskId,
            final Intent intent) {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        if (displayId != mConfiguredDisplayId) {
            throw new IllegalArgumentException(
                    "display is not configured: " + displayId);
        }
        try {
            mFullscreenTaskArea.prepareLaunch(mService, displayId);
            mTaskLauncher.launchTaskAction(displayId, taskId, intent);
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException(
                    "cannot launch task action: " + usefulMessage(error),
                    error);
        }
    }

    void startSelfTestTaskStackGuard(
            final int displayId,
            final int hostTaskId,
            final String stage) {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        mSelfTestTaskStackGuard.start(
                displayId,
                hostTaskId,
                stage);
    }

    void setSelfTestTaskStackGuardStage(final String stage) {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        mSelfTestTaskStackGuard.stage(stage);
    }

    SelfTestTaskStackReport stopSelfTestTaskStackGuard() {
        if (mClosed) {
            throw new IllegalStateException("task observer is closed");
        }
        return mSelfTestTaskStackGuard.stop();
    }

    synchronized void setPhoneTouchpadTask(int taskId) {
        mPhoneTouchpadTaskId = taskId;
    }

    @Override
    public void onTaskStackChanged() {
        if (mClosed) return;
        mMigrationGuard.onTaskStackChanged();
        signalChange("stack-changed");
    }

    @Override
    public void onTaskCreated(
            final int taskId,
            final ComponentName componentName) {
        if (mClosed) return;
        mTaskLauncher.onTaskCreated(taskId, componentName);
        signalChange("task-created");
    }

    @Override
    public void onTaskRemovalStarted(
            final ActivityManager.RunningTaskInfo taskInfo) {
        if (mClosed || taskInfo == null) {
            return;
        }
        mFocusController.onTaskRemoval(taskInfo.taskId, false);
        // onTaskRemoved is delivered after the native CLOSE finishes. Its
        // readiness can itself require a resumed successor on this display.
        // Arm the existing snapshot reconciliation before that boundary.
        rememberDesktopTaskRemoval(taskInfo.taskId);
        mFullscreenTaskArea.onTaskRemovalStarted(
                mService, taskInfo.taskId);
        mSelfTestTaskStackGuard.sample("task-removal-started");
        signalChange("task-removal-started");
    }

    @Override
    public void onTaskRemoved(final int taskId) {
        if (!mClosed) {
            mPhoneChromeHome.removed(taskId);
            mFocusController.onTaskRemoval(taskId, true);
            rememberDesktopTaskRemoval(taskId);
            synchronized (this) {
                if (mPhoneTouchpadTaskId == taskId) {
                    mPhoneTouchpadTaskId = -1;
                }
            }
            mMigrationGuard.forget(taskId);
            mTaskActivityModeGuard.onTaskRemoved(taskId);
            mFullscreenTaskArea.onTaskRemoved(taskId);
            mFreeformPolicy.removed(taskId);
            mDesktopOwnership.forget(taskId);
            reportDesktopTaskOwnership();
            callCallback(() -> mCallback.onTaskGone(taskId));
            signalChange("task-removed");
        }
    }

    private void rememberDesktopTaskRemoval(final int taskId) {
        final int displayId = mConfiguredDisplayId;
        if (displayId == Display.INVALID_DISPLAY
                || !mDesktopOwnership.isRememberedDesktopTask(taskId)) {
            return;
        }
        synchronized (mPostRemovalFocusLock) {
            mPendingRemovedDesktopTaskId = taskId;
            mPendingRemovalDisplayId = displayId;
        }
    }

    private void reconcileFocusAfterTaskRemoval(
            final int displayId,
            final java.util.List<FrameworkTaskSnapshot> tasks) {
        final int removedTaskId;
        synchronized (mPostRemovalFocusLock) {
            if (mPendingRemovalDisplayId != displayId
                    || mPendingRemovedDesktopTaskId < 0) {
                return;
            }
            removedTaskId = mPendingRemovedDesktopTaskId;
        }

        final FrameworkTaskSnapshot candidate =
                DesktopRemovalFocusPolicy.exposedTask(
                        tasks, displayId, removedTaskId);
        if (candidate == null) {
            return;
        }
        synchronized (mPostRemovalFocusLock) {
            if (mPendingRemovalDisplayId != displayId
                    || mPendingRemovedDesktopTaskId != removedTaskId) {
                return;
            }
            mPendingRemovedDesktopTaskId = -1;
            mPendingRemovalDisplayId = Display.INVALID_DISPLAY;
        }
        if (!isPostRemovalFocusCandidate(displayId, candidate)) {
            return;
        }

        final int focusedTaskId = candidate.taskId;
        // Removing the focused task can expose a survivor without producing a
        // framework focus callback. Reuse the normal focus path once the typed
        // root hierarchy confirms which desktop task is now in front.
        mFocusController.requestFocusReconciliation(focusedTaskId);
        callCallback(() -> mCallback.onTaskFocusChanged(
                focusedTaskId, displayId, true));
        Log.i(TAG, "reconciled desktop focus after task removal removed="
                + removedTaskId + " survivor=" + focusedTaskId
                + " display=" + displayId);
    }

    private boolean isPostRemovalFocusCandidate(
            final int displayId,
            final FrameworkTaskSnapshot task) {
        if (task == null
                || task.displayId != displayId
                || !task.visible
                || DesktopInfrastructureTasks.isComponent(
                        task.rootComponent)
                || DesktopInfrastructureTasks.isComponent(
                        task.topComponent)) {
            return false;
        }
        return mDesktopOwnership.isDesktopHostTask(task.taskId)
                || (task.activityType
                        == FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD
                        && task.task != null
                        && mDesktopOwnership.isDesktopTask(task.task));
    }

    private void clearPendingPostRemovalFocus() {
        synchronized (mPostRemovalFocusLock) {
            mPendingRemovedDesktopTaskId = -1;
            mPendingRemovalDisplayId = Display.INVALID_DISPLAY;
        }
    }

    @Override
    public void onTaskMovedToFront(
            final ActivityManager.RunningTaskInfo taskInfo) {
        if (mClosed) return;
        if (taskInfo != null) {
            mPhoneChromeHome.onFront(taskInfo);
            final int displayId = HiddenTaskApi.getTaskDisplayId(taskInfo);
            mTaskLauncher.onTaskMovedToFront(
                    taskInfo.taskId,
                    HiddenTaskApi.getTaskTopComponent(taskInfo));
            mFreeformPolicy.departed(taskInfo.taskId, displayId);
            mDesktopOwnership.onTaskDisplayChanged(taskInfo.taskId, displayId);
            reportDesktopTaskOwnership();
            mMigrationGuard.onTaskMovedToFront(taskInfo);
            if (displayId == Display.DEFAULT_DISPLAY) preservePhoneTouchpad(taskInfo.taskId);
        }
        signalChange("task-front");
    }

    @Override
    public void onActivityRestartAttempt(ActivityManager.RunningTaskInfo taskInfo,
            boolean homeTaskVisible, boolean clearedTask, boolean wasVisible) {
        if (!mClosed) mPhoneChromeHome.onFront(taskInfo);
    }

    @Override
    public void onTaskMovedToBack(
            final ActivityManager.RunningTaskInfo taskInfo) {
        signalChange("task-back");
    }

    @Override
    public void onTaskDisplayChanged(
            final int taskId,
            final int newDisplayId) {
        if (mClosed) return;
        if (newDisplayId != Display.DEFAULT_DISPLAY) mPhoneChromeHome.departed(taskId);
        resetDepartedTaskDensity(taskId, newDisplayId);
        mFreeformPolicy.departed(taskId, newDisplayId);
        mFullscreenTaskArea.onTaskDisplayChanged(taskId, newDisplayId);
        mTaskActivityModeGuard.onTaskDisplayChanged(taskId, newDisplayId);
        mMigrationGuard.onTaskDisplayChanged(taskId, newDisplayId);
        mDesktopOwnership.onTaskDisplayChanged(taskId, newDisplayId);
        reportDesktopTaskOwnership();
        signalChange("display-changed");
    }

    private void resetDepartedTaskDensity(
            final int taskId,
            final int newDisplayId) {
        if (mConfiguredDisplayId < 0
                || newDisplayId == mConfiguredDisplayId
                || !mDesktopOwnership.isRememberedDesktopTask(taskId)
                || mDesktopOwnership.isDesktopHostTask(taskId)) {
            return;
        }
        // Task density belongs to its desktop-display residency. Clear it at
        // the framework move callback before the task resumes elsewhere.
        try {
            final FrameworkWindowingApi windowing =
                    FrameworkRuntime.current().windowing();
            if (!windowing.supportsDensityOverride()) {
                return;
            }
            final Object task = HiddenTaskApi.findTask(
                    mService, Display.INVALID_DISPLAY, taskId);
            if (task == null) {
                return;
            }
            final Class<?> transactionClass = windowing.transactionClass();
            final Object transaction = windowing.newTransaction();
            DesktopTaskDensity.apply(
                    windowing,
                    transaction,
                    HiddenTaskApi.getTaskToken(task),
                    DesktopTaskDensity.INHERIT);
            ShellWindowTransitionExecutor.applyAtomic(
                    mService, transactionClass, transaction);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not reset density for departed task="
                    + taskId, error);
        }
    }

    @Override
    public void onTaskFocusChanged(
            final int taskId,
            final boolean focused) {
        if (mClosed || mConfiguredDisplayId < 0) return;
        if (focused && mFullscreenTaskArea.recoverAnchorFocus(
                mService, taskId)) {
            mSelfTestTaskStackGuard.sample("anchor-focus-recovered");
            signalChange("anchor-focus-recovered");
            return;
        }
        final FocusedTask focusedTask = focused
                ? resolveFocusedTask(taskId) : null;
        if (focused && (focusedTask == null
                || focusedTask.displayId != mConfiguredDisplayId)) {
            signalChange("other-display-focus-changed");
            return;
        }
        if (focusedTask != null && focusedTask.infrastructure) {
            // Infrastructure windows can legitimately own input while the
            // user operates desktop chrome. They are not application focus
            // targets and must not enter the application focus-repair path.
            if (focusedTask.displayId == mConfiguredDisplayId) {
                mFocusController.onInfrastructureFocused();
            }
            signalChange("infrastructure-focus-changed");
            return;
        }
        mFocusController.onTaskFocusChanged(taskId, focused);
        if (focusedTask != null) {
            callCallback(() -> mCallback.onTaskFocusChanged(
                    taskId, focusedTask.displayId, true));
        }
        signalChange("focus-changed");
    }

    private FocusedTask resolveFocusedTask(final int taskId) {
        try {
            final Object task = HiddenTaskApi.findTask(
                    mService, Display.INVALID_DISPLAY, taskId);
            if (task == null) {
                return null;
            }
            return new FocusedTask(
                    HiddenTaskApi.getTaskDisplayId(task),
                    DesktopInfrastructureTasks.isComponent(
                            HiddenTaskApi.getTaskComponent(task))
                            || DesktopInfrastructureTasks.isComponent(
                                    HiddenTaskApi.getTaskTopComponent(task)));
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not classify focused task=" + taskId, error);
            return null;
        }
    }

    private static final class FocusedTask {
        final int displayId;
        final boolean infrastructure;

        FocusedTask(final int displayId, final boolean infrastructure) {
            this.displayId = displayId;
            this.infrastructure = infrastructure;
        }
    }

    @Override
    public void onActivityRequestedOrientationChanged(
            final int taskId,
            final int requestedOrientation) {
        reportRequestedOrientation(
                taskId, requestedOrientation, "activity-orientation");
    }

    @Override
    public void onTaskRequestedOrientationChanged(
            final int taskId,
            final int requestedOrientation) {
        reportRequestedOrientation(
                taskId, requestedOrientation, "task-orientation");
    }

    private void reportRequestedOrientation(
            final int taskId,
            final int requestedOrientation,
            final String reason) {
        if (mClosed) return;
        if (mDesktopOwnership.isRememberedDesktopTask(taskId)) {
            callCallback(() -> mCallback.onTaskRequestedOrientationChanged(
                    taskId, requestedOrientation));
        }
        signalChange(reason);
    }

    @Override
    public void close() {
        if (mClosed) {
            return;
        }
        mClosed = true;
        closeSafely("window frames", mWindowFrames::close);
        closeSafely("captionless windows", () -> restoreCaptionlessWindows(mConfiguredDisplayId));
        closeSafely("recents retention", () -> {
            try {
                mRecentsRetention.close();
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException(error);
            }
        });
        mFreeformPolicy.configure(Display.INVALID_DISPLAY);
        mSecondaryHomeStartPolicy.configure(Display.INVALID_DISPLAY);
        final boolean registered = mRegistered;
        mRegistered = false;
        synchronized (this) {
            mPhoneTouchpadTaskId = -1;
        }
        closeSafely("focus controller", mFocusController::close);
        closeSafely("input-window observations",
                mInputWindowObservations::close);
        closeSafely("process failure tracker", () ->
                mProcessFailureTracker.configure(Display.INVALID_DISPLAY));
        mPhoneOverviewRouter.stop();
        closeSafely("phone Overview router", mPhoneOverviewRouter::close);
        closeSafely("migration guard", mMigrationGuard::close);
        closeSafely("freeform cleanup", mFreeformCleanup::close);
        closeSafely("framework task observations", mTaskObservations::close);
        closeSafely("phone chrome HOME", () -> mPhoneChromeHome.configure(false));
        closeSafely("desktop chrome host", mDesktopChromeHost::close);
        closeSafely("fullscreen task area", mFullscreenTaskArea::close);
        closeSafely("activity start controller", mActivityStartController::close);
        closeSafely("self-test task stack guard",
                mSelfTestTaskStackGuard::close);
        if (registered) {
            try {
                HiddenTaskApi.unregisterTaskStackListener(mService, this);
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(TAG, "failed to unregister task observer", error);
            }
        }
    }

    private static void closeSafely(
            final String component,
            final Runnable cleanup) {
        try {
            cleanup.run();
        } catch (RuntimeException error) {
            Log.w(TAG, "failed to close " + component, error);
        }
    }

    private void reportDesktopTaskOwnership() {
        synchronized (this) {
            final int displayId = mConfiguredDisplayId;
            final int[] taskIds = mDesktopOwnership.desktopTaskIds();
            if (displayId != mReportedOwnershipDisplayId
                    || !Arrays.equals(taskIds, mReportedDesktopTaskIds)) {
                mReportedOwnershipDisplayId = displayId;
                mReportedDesktopTaskIds = taskIds;
                callCallback(() -> mCallback.onDesktopTaskOwnershipChanged(
                        displayId, taskIds));
            }
        }
        retainDesktopWindows();
    }

    /**
     * Keeps the Desktop's windows on the home display out of recents trimming, as its ownership
     * names them now: a window that Desktop claimed may wait behind HOME before it is reported.
     * Costs nothing while the windows stay the same.
     */
    private void retainDesktopWindows() {
        try {
            synchronized (this) {
                mRecentsRetention.target(mConfiguredDisplayId, mDesktopOwnership.desktopTaskIds(),
                        mDesktopOwnership.desktopHostTaskId());
            }
            // A framework transaction, outside this observer's lock; the latest target wins.
            mRecentsRetention.apply();
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not keep desktop windows from recents trimming", error);
        }
    }

    private void preservePhoneTouchpad(int frontTaskId) {
        final int taskId;
        synchronized (this) {
            if (mClosed
                    || mPhoneTouchpadTaskId == frontTaskId
                    || mRestoringPhoneTouchpad
                    || mPhoneTouchpadTaskId < 0) {
                return;
            }
            mRestoringPhoneTouchpad = true;
            taskId = mPhoneTouchpadTaskId;
        }
        try {
            TaskWindowingCommand.focusFullscreenTask(
                    mService, Display.DEFAULT_DISPLAY, taskId);
            Log.i(TAG, "preserved phone touchpad inside task transition");
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not preserve phone touchpad", error);
        } finally {
            synchronized (this) {
                mRestoringPhoneTouchpad = false;
            }
        }
    }


    private void signalChange(final String reason) {
        if (!mClosed) {
            mSelfTestTaskStackGuard.sample(reason);
            mTaskObservations.requestSample();
            callCallback(mCallback::onTasksChanged);
        }
    }

    private void signalDesktopWorkspaceCommandResult(
            final long sequence,
            final boolean success,
            final int taskCount,
            final String error) {
        callCallback(() -> mCallback.onDesktopWorkspaceCommandResult(
                sequence, success, taskCount, error));
    }

    private void callCallback(final RemoteCallback callback) {
        if (mClosed || mCallbackFailed.get()) {
            return;
        }
        try {
            callback.call();
        } catch (RemoteException error) {
            if (mCallbackFailed.compareAndSet(false, true)) {
                Log.i(TAG, "task observer callback disconnected");
                if (mCallbackFailure != null) {
                    mCallbackFailure.run();
                }
            }
        }
    }

    private static String usefulMessage(final Throwable error) {
        return FailureDiagnostics.rootMessage(error);
    }

    @FunctionalInterface
    private interface RemoteCallback {
        void call() throws RemoteException;
    }
}
