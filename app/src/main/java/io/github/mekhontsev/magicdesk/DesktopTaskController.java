package io.github.mekhontsev.magicdesk;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.UserHandle;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.IBinder;
import android.util.Log;
import android.view.Display;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

final class DesktopTaskController implements DesktopTaskRuntime {
    interface SnapshotListener {
        void onSnapshot(
                int displayId,
                List<TaskRepository.TaskEntry> tasks,
                Rect workArea,
                boolean ownershipReady,
                Set<Integer> ownedTaskIds,
                Map<Integer, Rect> floatingBounds);
    }

    private static final String TAG = "MagicDeskTasks";
    private static final String MAGICDESK_PACKAGE = BuildConfig.APPLICATION_ID;
    private static final long EVENT_DEBOUNCE_MILLIS = 120;
    private static final long WATCHER_RESTART_MILLIS = 1000;
    /** A window filling the work area, which Desktop presents without Android's caption. */
    private static final DesktopLaunchPresentation MAXIMIZED_WINDOW =
            new DesktopLaunchPresentation(DesktopLaunchMode.WINDOWED,
                    new RelativeWindowBounds(0, 0,
                            RelativeWindowBounds.SCALE, RelativeWindowBounds.SCALE),
                    DesktopTaskInstancePolicy.REUSE_EXISTING, -1);
    /** A floating window where Desktop places new windows. */
    private static final DesktopLaunchPresentation FLOATING_WINDOW =
            DesktopLaunchPresentation.forMode(DesktopLaunchMode.WINDOWED);
    private final Context mApplicationContext;
    private final int mObserverDisplayId;
    private final Handler mHandler;
    private final Runnable mTaskStackChanged;
    private final SnapshotListener mSnapshotListener;
    private final DesktopTaskWatcher mTaskWatcher;
    private final DesktopWorkspaceQueue mWorkspaceQueue;
    private final PhoneTouchpadReconciler mPhoneTouchpadReconciler;
    private final DesktopDisplayTaskState mDisplayTaskState;
    private final DesktopTaskRuntimeRegistry mTaskRuntimeStates;
    private final NativeWindowBoundsController mNativeWindowBounds;
    private final DesktopWindowLayoutController mWindowLayout;
    private boolean mLayoutRefreshQueued;
    private final DesktopWindowTransitionController mWindowTransitions;
    private final AppWindowStateTracker mAppWindowStates;
    private final AppPresentationRuntimeController mAppPresentations;
    private final DesktopAutomationTaskEventTracker mAutomationEvents =
            new DesktopAutomationTaskEventTracker();
    private final Runnable mRefreshRunnable = this::runScheduledRefresh;

    private Context mWindowContext;
    private int mDisplayId = -1;
    private volatile long mGeneration;
    private volatile int mTaskWatcherGeneration;
    private volatile int mPendingWorkspaceFocusId = -1;
    private int mExpectedLaunchFocusId = -1;
    // Only framework focus events and acknowledged focus requests write this
    // identity. An asynchronous task snapshot may predate either observation.
    private volatile int mObservedFocusedTaskId = -1;
    private long mRefreshDueUptimeMillis = -1;
    private volatile boolean mRunning;
    private volatile boolean mTaskWatcherRunning;
    private volatile boolean mTaskWatcherReady;
    private boolean mDesktopOwnershipReady;
    /** The framing of windows last configured on the observer; see {@link #windowFraming()}. */
    private volatile WindowFraming mConfiguredWindowFraming;
    private final Runnable mWindowFramingChanged = this::postWindowFramingChanged;
    // Null means unconfirmed ownership, not a confirmed empty workspace.
    private volatile List<TaskRepository.TaskEntry> mLatestTasks;
    private long mObservationGeneration;
    private volatile TaskRepository.Snapshot mObservedTaskSnapshot;
    private Set<Integer> mDesktopOwnedTaskIds = Collections.emptySet();
    private final CaptionlessLaunchAdoption mCaptionlessLaunches =
            new CaptionlessLaunchAdoption();
    /** Windows whose framing is in progress, and those that keep Android's caption after a failure. */
    private final Set<Integer> mFramingTaskIds = new HashSet<>();
    private final Set<Integer> mFrameFailures = new HashSet<>();
    private final Set<Integer> mTaskbarConcealedTaskIds =
            new LinkedHashSet<>();
    private List<Integer> mShowDesktopRestoreOrder = Collections.emptyList();
    private Set<Integer> mShowDesktopNewlyConcealedTaskIds =
            Collections.emptySet();

    private final AppProfile mAppProfile;

    DesktopTaskController(
            final int observerDisplayId,
            final Context context,
            final Handler handler,
            final Runnable taskStackChanged,
            final SnapshotListener snapshotListener) {
        mObserverDisplayId = observerDisplayId;
        mApplicationContext = context.getApplicationContext();
        mAppProfile = AppProfile.current(context);
        mHandler = handler;
        mWorkspaceQueue = new DesktopWorkspaceQueue(handler::post);
        mTaskStackChanged = taskStackChanged;
        mSnapshotListener = snapshotListener;
        mPhoneTouchpadReconciler = new PhoneTouchpadReconciler();
        mAppWindowStates = new AppWindowStateTracker(handler);
        mDisplayTaskState = new DesktopDisplayTaskState(() -> mHandler.post(() -> scheduleRefresh(0)));
        mTaskRuntimeStates = new DesktopTaskRuntimeRegistry();
        mWindowLayout = new DesktopWindowLayoutController(mTaskRuntimeStates, handler::post,
                TaskRepository::applyWindowGeometry, new FloatingWindowLayoutPolicy());
        mNativeWindowBounds = new NativeWindowBoundsController(
                mApplicationContext,
                mTaskRuntimeStates,
                new NativeWindowBoundsController.RuntimeState() {
                    @Override
                    public int displayId() {
                        return mDisplayId;
                    }

                    @Override
                    public Context windowContext() {
                        return mWindowContext;
                    }

                    @Override
                    public DesktopViewport viewport() {
                        return DesktopRuntimeBridge.getDesktopViewport(
                                mDisplayId);
                    }

                    @Override
                    public Rect workAreaBounds() {
                        // A display context can retain Nubia's physical phone
                        // density after the virtual display is overridden.
                        // Reuse the taskbar geometry measured by the shell.
                        return DesktopRuntimeBridge.getDesktopWorkAreaBounds(
                                mDisplayId);
                    }

                    @Override
                    public void scheduleRefresh() {
                        DesktopTaskController.this.scheduleRefresh(0);
                    }

                    @Override
                    public void placeWindow(int taskId, Rect bounds, boolean preserveRestore,
                            Runnable started, TaskRepository.ActionCallback callback) {
                        requestWindowPlacement(taskId, bounds, preserveRestore, started, callback);
                    }
                });
        mWindowTransitions = new DesktopWindowTransitionController(
                mAppProfile,
                mHandler,
                mNativeWindowBounds,
                mDisplayTaskState,
                mTaskRuntimeStates,
                new DesktopWindowTransitionController.RuntimeState() {
                    @Override
                    public int displayId() {
                        return mDisplayId;
                    }

                    @Override
                    public boolean isRunning() {
                        return mRunning;
                    }

                    @Override
                    public void focusTask(final int taskId) {
                        if (!mRunning || taskId < 0) {
                            return;
                        }
                        if (mTaskWatcherReady) {
                            focusDesktopTask(mDisplayId, taskId, null);
                        }
                    }

                    @Override
                    public void demoteTask(final int taskId) {
                        requestTaskDemotion(
                                taskId,
                                result -> {
                                    if (!result.success) {
                                        Log.w(TAG,
                                                "task demotion failed task="
                                                        + taskId
                                                        + " message="
                                                        + result.message);
                                    }
                                });
                    }

                    @Override
                    public void scheduleRefresh() {
                        DesktopTaskController.this.scheduleRefresh(0);
                    }

                    @Override
                    public Boolean hostsWindowControls() {
                        return DesktopRuntimeBridge.hostsWindowControls(mDisplayId);
                    }
                },
                this::submitWindowTransition);
        mTaskWatcher = new DesktopTaskWatcher(
                mHandler,
                new DesktopTaskWatcher.Listener() {
                    @Override
                    public long currentDesktopRun() {
                        return mRunning ? mGeneration : 0;
                    }

                    @Override
                    public boolean isActive(final int generation) {
                        return mTaskWatcherRunning
                                && generation == mTaskWatcherGeneration;
                    }

                    @Override
                    public void onReady(final int generation) {
                        mTaskWatcherReady = true;
                        mAppPresentations.resetAttempts();
                        if (mRunning) {
                            configureTaskWatcher();
                            scheduleRefresh(EVENT_DEBOUNCE_MILLIS);
                        }
                        notifyTaskStackChanged();
                    }

                    @Override
                    public void onChanged(final int generation) {
                        notifyTaskStackChanged();
                        if (mRunning) {
                            scheduleRefresh(EVENT_DEBOUNCE_MILLIS);
                        }
                    }

                    @Override
                    public void onImmersiveRequest(
                            final int generation,
                            final int taskId,
                            final boolean requesting,
                            final boolean initialSample,
                            final boolean foreground) {
                        if (mRunning && BuiltInWindowRegistry.immersiveRequest(taskId) == null) {
                            if (!requesting
                                    && !initialSample
                                    && foreground
                                    && !mWorkspaceQueue.isRunning()) {
                                confirmTrackedFocus(taskId);
                            }
                            mWindowTransitions.handleImmersiveRequest(
                                    taskId,
                                    requesting,
                                    initialSample,
                                    foreground);
                        }
                    }

                    @Override
                    public void onTaskRequestedOrientationChanged(
                            final int generation,
                            final int taskId,
                            final int requestedOrientation) {
                        if (mRunning) {
                            mWindowTransitions.observeRequestedOrientation(
                                    taskId, requestedOrientation);
                        }
                    }

                    @Override
                    public void onTaskGone(
                        final int generation,
                        final int taskId) {
                        if (mRunning) {
                            clearTrackedFocus(taskId);
                            mWindowTransitions.forgetTaskState(taskId);
                            mAppPresentations.forgetTask(taskId);
                        }
                    }

                    @Override
                    public void onWindowingModeChanged(
                            final int generation,
                            final int taskId,
                            final int previousMode,
                            final int currentMode,
                            final int previousCaptionSourceId,
                            final boolean backgroundAppFullscreenReleased,
                            final boolean systemFullscreenEntry) {
                        if (!mRunning) {
                            return;
                        }
                        Log.d(TAG, "windowing mode task=" + taskId
                                + " " + previousMode + " -> " + currentMode
                                + (systemFullscreenEntry ? " system" : ""));
                        mWindowTransitions.observeWindowingModeChange(
                                taskId,
                                previousMode,
                                currentMode,
                                backgroundAppFullscreenReleased,
                                systemFullscreenEntry);
                        // Managed fullscreen performs an immediate refresh.
                        // Repeat it once when the existing task monitor sees
                        // the mode change: a late client relayout can restore
                        // the old Nubia caption source after the first update.
                        // Native caption-button transitions use this same
                        // one-shot path as their primary refresh.
                        if (TaskCaptionInsetsRefresher
                                .shouldRefreshAfterWindowingModeChange(
                                        previousMode,
                                        currentMode,
                                        previousCaptionSourceId)) {
                            mTaskWatcher.refreshTaskCaption(
                                    mDisplayId,
                                    taskId,
                                    previousCaptionSourceId);
                        }
                        scheduleRefresh(0);
                    }

                    @Override
                    public void onFreeformBoundsChanged(
                            final int generation,
                            final FrameworkTaskSnapshot previous,
                            final FrameworkTaskSnapshot task) {
                        final int displayId = task.displayId;
                        final Rect bounds = task.bounds;
                        final AppReference stateKey = mAppProfile.windowReference(task);
                        if (!mRunning || displayId != mDisplayId) {
                            return;
                        }
                        mWindowTransitions.observeFreeformGeometry(previous, task);
                        if (stateKey != null
                                && !isLayoutOwned(task.taskId)
                                && !mNativeWindowBounds
                                        .isNativeCaptionSnapOutsideWorkArea(
                                                bounds)) {
                            mAppWindowStates.observe(
                                    stateKey,
                                    displayId,
                                    bounds,
                                    mNativeWindowBounds
                                            .getTaskbarMaximizedBounds(),
                                    mNativeWindowBounds
                                            .getFullscreenBounds());
                        }
                        scheduleRefresh(0);
                    }

                    @Override
                    public void onInputFocusRefreshRequired(
                            final int generation,
                            final int focusedTaskId) {
                        if (mRunning) {
                            final long run = mGeneration;
                            DesktopRuntimeBridge.refreshDesktopInputFocus(
                                    mDisplayId,
                                    focusedTaskId,
                                    () -> {
                                        if (isCurrentRun(run) && generation == mTaskWatcherGeneration)
                                            mTaskWatcher.notifyInputFocusRefreshComplete(focusedTaskId);
                                    });
                        }
                    }

                    @Override
                    public void onTaskFocusChanged(
                            final int generation,
                            final int taskId,
                            final int displayId,
                            final boolean focused) {
                        if (!mRunning || !focused
                                || displayId != mDisplayId) {
                            return;
                        }
                        final int pending = pendingTaskFocus(displayId);
                        if (pending >= 0 && pending != taskId) {
                            // Intermediate focus cannot undo the concealment
                            // that the in-flight workspace command requested.
                            return;
                        }
                        mExpectedLaunchFocusId = -1;
                        mObservedFocusedTaskId = taskId;
                        recordFocusEvent(
                                "focus_observed",
                                displayId,
                                taskId,
                                true,
                                "framework task focus");
                        // Focus and managed ownership are independent facts;
                        // adoption can publish ownership after the focus event.
                        if (mDesktopOwnershipReady
                                && !mDesktopOwnedTaskIds.contains(
                                        Integer.valueOf(taskId))) {
                            scheduleRefresh(0);
                            return;
                        }
                        // System Back and native task activation bypass the
                        // requested-focus path. Keep host focusability in sync
                        // with the framework callback before input repair runs.
                        DesktopRuntimeBridge.prepareTaskFocus(
                                displayId, taskId);
                        restoreTaskbarTask(taskId);
                        scheduleRefresh(0);
                    }

                    @Override
                    public void onDesktopTaskOwnershipChanged(
                            final int generation,
                            final int displayId,
                            final int[] taskIds) {
                        if (!mRunning || displayId != mDisplayId) {
                            return;
                        }
                        final Set<Integer> owned = new HashSet<>();
                        if (taskIds != null) {
                            for (final int taskId : taskIds) {
                                if (taskId >= 0) {
                                    owned.add(Integer.valueOf(taskId));
                                }
                            }
                        }
                        mDesktopOwnedTaskIds = Collections.unmodifiableSet(
                                owned);
                        mDesktopOwnershipReady = true;
                        scheduleRefresh(0);
                    }

                    @Override
                    public void onSystemDialogVisibilityChanged(
                            final int generation,
                            final int displayId,
                            final boolean visible) {
                        if (mRunning && displayId == mDisplayId) {
                            DesktopRuntimeBridge.setSystemDialogVisible(
                                    displayId, visible);
                        }
                    }

                    @Override
                    public void onSystemShadeVisibilityChanged(
                            final int generation,
                            final int displayId,
                            final boolean visible) {
                        if (mRunning && displayId == mDisplayId) {
                            DesktopTaskbarHost.setSystemShadeShown(
                                    displayId, visible);
                        }
                    }

                    @Override
                    public void onDisconnected(final int generation) {
                        mTaskWatcherReady = false;
                        clearDesktopOwnership();
                        // An unobserved shade is unknown; the chrome activity's
                        // own visibility still hides status-band chrome.
                        DesktopTaskbarHost.setSystemShadeShown(mDisplayId, false);
                        mAppPresentations.resetAttempts();
                        if (mRunning) {
                            DesktopRuntimeBridge.setSystemDialogVisible(
                                    mDisplayId, false);
                            scheduleRefresh(0);
                        }
                        mHandler.postDelayed(() -> {
                            if (mTaskWatcherRunning
                                    && generation == mTaskWatcherGeneration
                                    && ShellAccess.isReady()) {
                                startTaskWatcher(generation);
                            }
                        }, WATCHER_RESTART_MILLIS);
                    }
                });
        mAppPresentations = new AppPresentationRuntimeController(
                mAppProfile,
                (taskIds, densityDpi, callback) ->
                        mTaskWatcher.setDesktopTaskDensity(
                                mDisplayId,
                                taskIds,
                                densityDpi,
                                callback),
                () -> scheduleRefresh(0));
    }

    void start(final int displayId) {
        if (displayId < 0) {
            stop();
            return;
        }
        if (mRunning && mDisplayId == displayId) {
            configureTaskWatcher();
            scheduleRefresh(0);
            return;
        }
        // Do not clear a valid observer configuration on initial startup;
        // only tear down an earlier controller display.
        if (mRunning || mDisplayId >= Display.DEFAULT_DISPLAY) {
            stop();
        }
        mDisplayId = displayId;
        clearDesktopOwnership();
        if (!createWindowContext(displayId)) {
            return;
        }
        mGeneration++;
        mRunning = true;
        mAppPresentations.start();
        DesktopSetupStatus.addListener(mWindowFramingChanged);
        AppearanceStore.listen(mWindowFramingChanged);
        if (mTaskWatcherReady) {
            configureTaskWatcher();
        }
        scheduleRefresh(0);
        Log.i(TAG, "started on display=" + displayId);
    }

    /** Setup audits report on their own threads; the controller acts on its handler. */
    private void postWindowFramingChanged() {
        mHandler.post(this::onWindowFramingChanged);
    }

    /**
     * Configures the observer again once the framing of windows changes. The setup audit decides
     * whether Desktop frames windows; it starts over when the privileged service restarts, so the
     * observer is configured with an undecided framing until it returns. The theme decides the
     * title bar and border.
     */
    private void onWindowFramingChanged() {
        if (mRunning && mTaskWatcherReady
                && !windowFraming().equals(mConfiguredWindowFraming)) {
            configureTaskWatcher();
        }
    }

    void stop() {
        DesktopSetupStatus.removeListener(mWindowFramingChanged);
        AppearanceStore.unlisten(mWindowFramingChanged);
        mRunning = false;
        clearDesktopOwnership();
        mGeneration++;
        mWindowTransitions.cancelPendingTransitions("desktop task runtime stopped");
        try {
            mWorkspaceQueue.cancelAll("desktop task runtime stopped");
        } catch (RuntimeException error) {
            Log.w(TAG, "workspace cancellation callback failed", error);
        }
        mLayoutRefreshQueued = false;
        mWindowLayout.clearObservation();
        mHandler.removeCallbacks(mRefreshRunnable);
        mRefreshDueUptimeMillis = -1;
        mTaskWatcher.clearConfiguration(mDisplayId);
        mWindowContext = null;
        mDisplayId = -1;
        mPendingWorkspaceFocusId = -1;
        mExpectedLaunchFocusId = -1;
        mObservedFocusedTaskId = -1;
        synchronized (mTaskbarConcealedTaskIds) {
            mTaskbarConcealedTaskIds.clear();
            mShowDesktopRestoreOrder = Collections.emptyList();
            mShowDesktopNewlyConcealedTaskIds = Collections.emptySet();
        }
        mNativeWindowBounds.reset();
        mAppWindowStates.stop();
        mPhoneTouchpadReconciler.reset();
        mDisplayTaskState.clear();
        mTaskRuntimeStates.clear();
        mAutomationEvents.reset();
        mAppPresentations.stop();
    }

    CompletableFuture<Void> destroy() {
        mTaskWatcherRunning = false;
        mTaskWatcherReady = false;
        mTaskWatcherGeneration++;
        final var stopped = CompletableFuture.completedFuture(null).thenRun(this::stop);
        return CompletableFuture.allOf(stopped, mTaskWatcher.destroy());
    }

    void setTaskWatcherEnabled(final boolean enabled) {
        if (enabled == mTaskWatcherRunning) {
            return;
        }
        mTaskWatcherRunning = enabled;
        DesktopTaskbarHost.setSystemShadeShown(mDisplayId, false);
        mTaskWatcherReady = false;
        clearDesktopOwnership();
        mTaskWatcherGeneration++;
        if (enabled) {
            startTaskWatcher(mTaskWatcherGeneration);
        } else {
            mTaskWatcher.stop().whenComplete((unused, error) -> {
                if (error != null) Log.w(TAG, "Could not stop desktop task observation", error);
            });
        }
    }

    @Override
    public boolean isTaskObserverReady() {
        return mTaskWatcherRunning && mTaskWatcherReady;
    }

    @Override
    public TaskRepository.Snapshot observedTaskSnapshot(final int displayId) {
        final TaskRepository.Snapshot snapshot = mObservedTaskSnapshot;
        return mRunning && mTaskWatcherReady && displayId == mDisplayId
                && snapshot != null && snapshot.available ? snapshot : null;
    }

    @Override
    public Set<Integer> windowingTasks(final int displayId) {
        return mRunning && displayId == mDisplayId
                ? mWindowTransitions.windowingTasks() : Set.of();
    }

    @Override
    public WindowFraming windowFraming(final int displayId) {
        return mRunning && displayId == mDisplayId ? mConfiguredWindowFraming : null;
    }

    @Override
    public int pendingTaskFocus(final int displayId) {
        return mRunning && mTaskWatcherReady && displayId == mDisplayId
                && mWorkspaceQueue.isRunning() ? mPendingWorkspaceFocusId : -1;
    }

    private void publishTaskObservation(final TaskRepository.Snapshot snapshot) {
        final boolean wasAvailable = mObservedTaskSnapshot != null;
        final TaskRepository.Snapshot next = mRunning && mTaskWatcherReady
                && snapshot != null && snapshot.available ? snapshot : null;
        mObservedTaskSnapshot = next;
        if (next == null) publishWorkspaceTasks(null, snapshot != null && !snapshot.available ? snapshot : null);
        if (wasAvailable != (next != null)) {
            DesktopAutomationEventJournal.record(
                    "task", "observation_availability", true,
                    "display=" + mDisplayId + ", available=" + (next != null));
        }
    }

    @Override
    public void configureDesktopHomeDelegate(final int displayId, final int taskId,
            final IBinder activityToken, final TaskRepository.ActionCallback callback) {
        final long generation = mGeneration;
        mHandler.post(() -> {
            if (!isWorkspaceRequestCurrent(displayId, generation)) {
                callback.onComplete(new TaskRepository.ActionResult(
                        false, "desktop task runtime is not ready"));
                return;
            }
            mTaskWatcher.configureDesktopHomeDelegate(
                    displayId, taskId, activityToken, callback);
        });
    }

    @Override
    public void configureDesktopActivityInput(
            final int displayId,
            final IBinder activityToken) {
        if (activityToken == null) {
            return;
        }
        final long generation = mGeneration;
        mHandler.post(() -> {
            if (isCurrentRun(generation) && mDisplayId == displayId) {
                mTaskWatcher.configureDesktopActivityInput(
                        displayId, activityToken);
            }
        });
    }

    @Override
    public void prepareDesktopChromeHost(
            final int displayId,
            final boolean requireTrustedOverlay,
            final TaskRepository.ActionCallback callback) {
        final long generation = mGeneration;
        mHandler.post(() -> {
            if (!isWorkspaceRequestCurrent(displayId, generation)) {
                if (callback != null) {
                    callback.onComplete(new TaskRepository.ActionResult(
                            false, "desktop task runtime is not ready"));
                }
                return;
            }
            mTaskWatcher.prepareDesktopChromeHost(displayId, requireTrustedOverlay, callback);
        });
    }

    @Override
    public void setDesktopChromeFocusable(final int displayId, final int taskId,
            final boolean focusable, final TaskRepository.ActionCallback callback) {
        mTaskWatcher.setDesktopChromeFocusable(displayId, taskId, focusable, callback);
    }

    @Override
    public List<TaskRepository.TaskEntry> getVisibleFreeformTasks(
            final int displayId) {
        return isActiveOnDisplay(displayId)
                ? mDisplayTaskState.visibleTasks() : null;
    }

    @Override
    public boolean closeTask(
            final TaskRepository.TaskEntry task,
            final TaskRepository.ActionCallback callback) {
        final long generation = mGeneration;
        if (task == null || task.taskId < 0
                || !isActiveOnDisplay(task.displayId)
                || (!task.isDesktopWindow() && !task.isFullscreen())) {
            return false;
        }
        mHandler.post(() -> {
            if (!isCurrentRun(generation) || mDisplayId != task.displayId) {
                completeActionCallback(callback, false, "desktop session changed");
                return;
            }
            if (task.isDesktopWindow() || !mTaskWatcherReady) {
                if (task.isDesktopWindow()) prepareCloseFocus(task.taskId);
                closeTaskThroughAndroid(generation, task, callback);
                return;
            }
            final boolean submitted = closeDesktopTaskInternal(
                    task.taskId,
                    result -> {
                        if (!mRunning || generation != mGeneration
                                || mDisplayId != task.displayId) {
                            completeActionCallback(
                                    callback,
                                    false,
                                    "desktop session changed");
                            return;
                        }
                        if (result.success) {
                            scheduleRefresh(0);
                            completeActionCallback(callback, true, "");
                            return;
                        }
                        closeTaskThroughAndroid(generation, task, callback);
                    });
            if (submitted) {
                return;
            }
            closeTaskThroughAndroid(generation, task, callback);
        });
        return true;
    }

    private void closeTaskThroughAndroid(
            final long generation,
            final TaskRepository.TaskEntry task,
            final TaskRepository.ActionCallback callback) {
        runTaskCommand(generation, () -> TaskRepository.closeTaskNow(task), result -> {
            if (result.success) postRunAction(generation, () -> scheduleRefresh(0));
            completeActionCallback(
                    callback, result.success, result.message);
        });
    }

    @Override
    public boolean makeTaskFullscreen(
            final TaskRepository.TaskEntry task,
            final TaskRepository.ActionCallback callback) {
        if (task == null || task.taskId < 0 || !task.isDesktopWindow()
                || !isActiveOnDisplay(task.displayId)) {
            return false;
        }
        final long generation = mGeneration;
        mHandler.post(() -> {
            if (!mRunning || generation != mGeneration
                    || mDisplayId != task.displayId
                    || !mTaskWatcherReady) {
                completeActionCallback(
                        callback,
                        false,
                        "desktop transition gateway unavailable");
                return;
            }
            mWindowTransitions.makeTaskFullscreen(task, callback);
        });
        return true;
    }

    private boolean closeDesktopTaskInternal(
            final int taskId,
            final TaskRepository.ActionCallback callback) {
        if (!mRunning || !mTaskWatcherReady || taskId < 0) {
            return false;
        }
        final int focusTaskId = prepareCloseFocus(taskId);
        if (focusTaskId < 0) {
            return false;
        }
        return mTaskWatcher.closeDesktopTask(
                mDisplayId, taskId, focusTaskId, callback);
    }

    private int prepareCloseFocus(final int taskId) {
        final DesktopSessionSnapshot session =
                DesktopRuntimeBridge.getSessionSnapshot(mObserverDisplayId);
        final int hostTaskId = session.activeWorkspaceDisplayId() == mDisplayId
                ? session.hostTaskId() : -1;
        final int focusTaskId = selectCloseSurvivorTaskId(
                mDisplayTaskState.visibleTasks(), taskId, hostTaskId);
        if (focusTaskId >= 0) {
            // The real HOME host is Android's last-task fallback. Make its
            // window focusable before ATMS selects it; task ordering remains
            // entirely owned by the platform for ordinary freeform closes.
            DesktopRuntimeBridge.prepareTaskFocus(mDisplayId, focusTaskId);
        }
        return focusTaskId;
    }

    private boolean submitWindowTransition(
            final DesktopWindowTransitionRequest request,
            final TaskRepository.ActionCallback callback) {
        if (request == null || request.displayId != mDisplayId
                || !mRunning || !mTaskWatcherReady) {
            return false;
        }
        final long generation = mGeneration;
        final int displayId = mDisplayId;
        final TaskRepository.ActionCallback scopedCallback = result -> {
            if (!mRunning || generation != mGeneration
                    || displayId != mDisplayId) {
                completeActionCallback(callback, false,
                        "desktop task runtime stopped");
                return;
            }
            completeActionCallback(
                    callback, result.success, result.message);
        };
        switch (request.operation) {
            case ENTER_FULLSCREEN:
                return mTaskWatcher.beginFullscreenTask(
                        request.displayId,
                        request.taskId,
                        request.densityDpi,
                        scopedCallback);
            case ENTER_APP_FULLSCREEN:
                return mTaskWatcher.beginAppFullscreenTask(
                        request.displayId,
                        request.taskId,
                        request.bounds(),
                        request.densityDpi,
                        scopedCallback);
            case RESTORE_FREEFORM:
                return mTaskWatcher.restoreFullscreenTask(
                        request.displayId,
                        request.taskId,
                        request.bounds(),
                        request.densityDpi,
                        scopedCallback);
            case MAXIMIZE_CAPTIONLESS:
                return mTaskWatcher.maximizeCaptionlessTask(
                        request.displayId,
                        request.taskId,
                        request.bounds(),
                        request.densityDpi,
                        scopedCallback);
            default:
                return false;
        }
    }

    static int selectCloseSurvivorTaskId(
            final List<TaskRepository.TaskEntry> visibleTasks,
            final int closingTaskId,
            final int hostTaskId) {
        if (visibleTasks != null) {
            for (final TaskRepository.TaskEntry task : visibleTasks) {
                if (task != null && task.taskId != closingTaskId) {
                    return task.taskId;
                }
            }
        }
        return hostTaskId;
    }

    static List<TaskRepository.TaskEntry> selectVisibleFreeformTasks(
            final TaskRepository.Snapshot snapshot) {
        if (snapshot == null || !snapshot.available) {
            return Collections.emptyList();
        }
        final List<TaskRepository.TaskEntry> visibleTasks =
                new ArrayList<>();
        for (final TaskRepository.TaskEntry task : snapshot.tasks) {
            if (isDesktopHostTask(task)) {
                break;
            }
            if (task.visible && task.isDesktopWindow()
                    && DesktopManagedTaskPolicy
                            .isControllableApplicationTask(task)) {
                visibleTasks.add(task);
            }
        }
        return visibleTasks;
    }

    @Override
    public List<TaskRepository.TaskEntry> getLastVisibleFreeformTasks(
            final int displayId) {
        return !isActiveOnDisplay(displayId)
                ? Collections.emptyList()
                : mDisplayTaskState.lastVisibleTasks();
    }

    @Override
    public Boolean hasVisibleAppTaskSnapshot(final int displayId) {
        return isActiveOnDisplay(displayId)
                ? mDisplayTaskState.hasVisibleAppTask() : null;
    }

    @Override
    public DesktopDisplayTaskState.Capture beginFullscreenTransition(final int displayId,
            final List<TaskRepository.TaskEntry> visibleTasks, final int excludedTaskId) {
        return isActiveOnDisplay(displayId)
                ? mDisplayTaskState.beginFullscreenTransition(visibleTasks, excludedTaskId) : null;
    }

    @Override
    public void forgetVisibleFreeformTasks(final int displayId) {
        if (isActiveOnDisplay(displayId)) {
            mDisplayTaskState.forgetVisibleTasks();
        }
    }

    private interface WorkspaceOperation {
        void run(TaskRepository.Snapshot workspace,
                DesktopWorkspaceQueue.Completion completion);
    }

    private void enqueueWorkspaceOperation(
            final int displayId,
            final TaskRepository.ActionCallback callback,
            final WorkspaceOperation operation) {
        final long generation = mGeneration;
        mHandler.post(() -> mWorkspaceQueue.enqueue(completion -> {
            if (!isWorkspaceRequestCurrent(displayId, generation)) {
                completeActionCallback(completion, false,
                        "desktop task runtime unavailable");
                return;
            }
            // Read only when this intent reaches the front. A snapshot captured
            // at click time can precede another command's hierarchy/input commit.
            TaskRepository.load(displayId, snapshot -> mHandler.post(() -> {
                if (!completion.isCurrent()) {
                    return;
                }
                if (!isWorkspaceRequestCurrent(displayId, generation)) {
                    completeActionCallback(completion, false,
                            "desktop task runtime unavailable");
                    return;
                }
                final TaskRepository.Snapshot workspace =
                        desktopWorkspaceSnapshot(snapshot);
                if (!workspace.available) {
                    completeActionCallback(completion, false, workspace.error);
                    return;
                }
                try {
                    operation.run(workspace, completion);
                } catch (RuntimeException error) {
                    completeActionCallback(completion, false,
                            error.getMessage() == null
                                    ? error.getClass().getSimpleName() : error.getMessage());
                }
            }));
        }, callback));
    }

    private boolean isWorkspaceRequestCurrent(final int displayId, final long generation) {
        return isCurrentRun(generation) && mTaskWatcherReady && mDisplayId == displayId;
    }

    private boolean isCurrentRun(long generation) {
        return mRunning && generation == mGeneration;
    }

    private boolean postRunAction(long generation, Runnable action) {
        return isCurrentRun(generation) && mHandler.post(() -> {
            if (isCurrentRun(generation)) action.run();
        });
    }

    private void runTaskCommand(long generation, java.util.function.Supplier<TaskRepository.ActionResult> command,
            TaskRepository.ActionCallback callback) {
        TaskCommandQueue.execute(() -> {
            final var result = isCurrentRun(generation) ? command.get()
                    : new TaskRepository.ActionResult(false, "desktop session changed");
            if (callback != null) callback.onComplete(result);
        });
    }

    @Override
    public void focusDesktopTask(
            final int displayId,
            final int taskId,
            final TaskRepository.ActionCallback callback) {
        if (displayId < 0 || taskId < 0) {
            completeActionCallback(callback, false, "invalid task");
            return;
        }
        if (!mRunning || !mTaskWatcherReady || mDisplayId != displayId) {
            if (isActiveDesktopDisplay(displayId)) {
                completeActionCallback(
                        callback, false, "desktop task observer unavailable");
            } else {
                TaskRepository.runFocusAction(displayId,
                        Collections.singletonList(Integer.valueOf(taskId)), callback);
            }
            return;
        }
        enqueueWorkspaceOperation(displayId, callback, (workspace, completion) -> {
            final TaskRepository.TaskEntry task = findTask(workspace.tasks, taskId);
            if (task == null || !isFocusableTask(task)) {
                completeActionCallback(completion, false, "task unavailable");
                return;
            }
            activateThroughGateway(workspace, taskId, completion);
        });
    }

    @Override
    public void showDesktop(
            final int displayId,
            final int desktopHostTaskId,
            final TaskRepository.ActionCallback callback) {
        enqueueWorkspaceOperation(displayId, callback, (workspace, completion) ->
                showDesktopNow(workspace, desktopHostTaskId, completion));
    }

    private void showDesktopNow(
            final TaskRepository.Snapshot workspace,
            final int desktopHostTaskId,
            final TaskRepository.ActionCallback callback) {
        final Set<Integer> concealedTaskIds;
        synchronized (mTaskbarConcealedTaskIds) {
            mShowDesktopRestoreOrder = Collections.emptyList();
            mShowDesktopNewlyConcealedTaskIds = Collections.emptySet();
            concealedTaskIds = new LinkedHashSet<>(mTaskbarConcealedTaskIds);
        }
        final TaskbarTaskOrder.DesktopPresentation presentation =
                TaskbarTaskOrder.presentDesktop(
                        workspace,
                        mDisplayTaskState.lastVisibleTasks(),
                        concealedTaskIds,
                        desktopHostTaskId);
        if (presentation == null
                || presentation.physicalOrder.isEmpty()
                || presentation.physicalOrder.get(
                        presentation.physicalOrder.size() - 1)
                        .intValue() != desktopHostTaskId) {
            completeActionCallback(callback, false, "desktop host unavailable");
            return;
        }
        synchronized (mTaskbarConcealedTaskIds) {
            mTaskbarConcealedTaskIds.addAll(presentation.newlyConcealedTaskIds);
        }
        sendWorkspaceCommand(
                DesktopWorkspaceCommand.PRESENT_DESKTOP,
                mDisplayId,
                presentation.physicalOrder,
                result -> {
                    synchronized (mTaskbarConcealedTaskIds) {
                        if (result.success) {
                            mShowDesktopRestoreOrder = new ArrayList<>(
                                    presentation.restoreOrder);
                            mShowDesktopNewlyConcealedTaskIds = new LinkedHashSet<>(
                                    presentation.newlyConcealedTaskIds);
                        } else {
                            mTaskbarConcealedTaskIds.removeAll(
                                    presentation.newlyConcealedTaskIds);
                        }
                    }
                    scheduleRefresh(0);
                    completeActionCallback(callback, result.success,
                            result.success ? "desktop shown" : result.message);
                });
    }

    @Override
    public void presentDesktopWorkspace(
            final int displayId,
            final int desktopHostTaskId,
            final TaskRepository.ActionCallback callback) {
        enqueueWorkspaceOperation(displayId, callback, (workspace, completion) -> {
            final TaskbarTaskOrder.WorkspacePresentation presentation =
                    TaskbarTaskOrder.presentWorkspace(
                            workspace,
                            mDisplayTaskState.lastVisibleTasks(),
                            desktopHostTaskId);
            if (presentation == null || presentation.physicalOrder.isEmpty()) {
                completeActionCallback(completion, false, "desktop host unavailable");
                return;
            }
            sendWorkspaceCommand(
                    DesktopWorkspaceCommand.PRESENT_WORKSPACE,
                    displayId,
                    presentation.physicalOrder,
                    result -> {
                        if (result.success) {
                            synchronized (mTaskbarConcealedTaskIds) {
                                mTaskbarConcealedTaskIds.removeAll(
                                        presentation.freeformTaskIds);
                                mTaskbarConcealedTaskIds.addAll(
                                        presentation.fullscreenTaskIds);
                                mShowDesktopRestoreOrder = Collections.emptyList();
                                mShowDesktopNewlyConcealedTaskIds = Collections.emptySet();
                            }
                            scheduleRefresh(0);
                        }
                        completeActionCallback(completion, result.success, result.message);
                    });
        });
    }

    @Override
    public void restoreShowDesktopWorkspace(
            final int displayId,
            final int desktopHostTaskId,
            final TaskRepository.ActionCallback callback) {
        enqueueWorkspaceOperation(displayId, callback, (workspace, completion) ->
                restoreShowDesktopWorkspaceNow(workspace, completion));
    }

    private void restoreShowDesktopWorkspaceNow(
            final TaskRepository.Snapshot workspace,
            final TaskRepository.ActionCallback callback) {
        final List<Integer> savedOrder;
        final Set<Integer> savedConcealedTaskIds;
        synchronized (mTaskbarConcealedTaskIds) {
            savedOrder = new ArrayList<>(mShowDesktopRestoreOrder);
            savedConcealedTaskIds = new LinkedHashSet<>(
                    mShowDesktopNewlyConcealedTaskIds);
        }
        final List<Integer> liveOrder = liveTaskOrder(
                workspace.tasks, mDisplayId, savedOrder);
        if (liveOrder.isEmpty()) {
            completeActionCallback(callback, true, "no saved workspace");
            return;
        }
        synchronized (mTaskbarConcealedTaskIds) {
            mTaskbarConcealedTaskIds.removeAll(savedConcealedTaskIds);
        }
        final int targetTaskId = liveOrder.get(liveOrder.size() - 1).intValue();
        focusThroughGateway(
                DesktopWorkspaceCommand.RESTORE_WORKSPACE,
                liveOrder,
                targetTaskId,
                result -> {
                    synchronized (mTaskbarConcealedTaskIds) {
                        if (result.success) {
                            mShowDesktopRestoreOrder = Collections.emptyList();
                            mShowDesktopNewlyConcealedTaskIds = Collections.emptySet();
                        } else {
                            mTaskbarConcealedTaskIds.addAll(savedConcealedTaskIds);
                        }
                    }
                    scheduleRefresh(0);
                    completeActionCallback(callback, result.success, result.message);
                });
    }

    @Override
    public void toggleShowDesktopWorkspace(
            final int displayId,
            final int desktopHostTaskId,
            final TaskRepository.ActionCallback callback) {
        enqueueWorkspaceOperation(displayId, callback, (workspace, completion) -> {
            final boolean restore;
            synchronized (mTaskbarConcealedTaskIds) {
                restore = !mShowDesktopRestoreOrder.isEmpty();
            }
            if (restore) {
                restoreShowDesktopWorkspaceNow(workspace, completion);
            } else {
                showDesktopNow(workspace, desktopHostTaskId, completion);
            }
        });
    }

    @Override
    public void restoreDesktopWorkspace(
            final int displayId,
            final List<Integer> backToFrontTaskIds,
            final TaskRepository.ActionCallback callback) {
        if (displayId < 0 || backToFrontTaskIds == null
                || backToFrontTaskIds.isEmpty()) {
            completeActionCallback(callback, false, "invalid session workspace");
            return;
        }
        final List<Integer> requestedOrder = new ArrayList<>(backToFrontTaskIds);
        enqueueWorkspaceOperation(displayId, callback, (workspace, completion) -> {
            final List<Integer> liveOrder = liveTaskOrder(
                    workspace.tasks, displayId, requestedOrder);
            if (liveOrder.isEmpty()) {
                completeActionCallback(completion, false, "session tasks unavailable");
                return;
            }
            focusThroughGateway(
                    DesktopWorkspaceCommand.RESTORE_SESSION,
                    liveOrder,
                    liveOrder.get(liveOrder.size() - 1).intValue(),
                    completion);
        });
    }

    @Override
    public void toggleTaskbarTask(
            final int displayId,
            final int taskId,
            final TaskRepository.ActionCallback callback) {
        enqueueWorkspaceOperation(displayId, callback, (workspace, completion) -> {
            final TaskRepository.TaskEntry task = findTask(workspace.tasks, taskId);
            if (task == null || !isFocusableTask(task)) {
                completeActionCallback(completion, false, "task unavailable");
                return;
            }
            final Set<Integer> concealedTaskIds;
            synchronized (mTaskbarConcealedTaskIds) {
                concealedTaskIds = new LinkedHashSet<>(mTaskbarConcealedTaskIds);
            }
            if (EffectiveTaskStack.shouldActivateTaskbarTarget(
                    workspace, task, concealedTaskIds, mObservedFocusedTaskId)) {
                activateThroughGateway(workspace, taskId, completion);
            } else {
                demoteTask(workspace, taskId, completion);
            }
        });
    }

    private void requestTaskDemotion(
            final int taskId,
            final TaskRepository.ActionCallback callback) {
        enqueueWorkspaceOperation(mDisplayId, callback, (workspace, completion) -> {
            final TaskRepository.TaskEntry task = findTask(workspace.tasks, taskId);
            if (task == null || !isFocusableTask(task)) {
                completeActionCallback(completion, false, "task unavailable");
                return;
            }
            final Set<Integer> concealedTaskIds;
            synchronized (mTaskbarConcealedTaskIds) {
                concealedTaskIds = new LinkedHashSet<>(mTaskbarConcealedTaskIds);
            }
            if (EffectiveTaskStack.shouldActivateTaskbarTarget(
                    workspace, task, concealedTaskIds, mObservedFocusedTaskId)) {
                completeActionCallback(completion, false, "task is not foreground");
                return;
            }
            demoteTask(workspace, taskId, completion);
        });
    }

    @Override public void concealTask(int displayId, int taskId, TaskRepository.ActionCallback callback) {
        enqueueWorkspaceOperation(displayId, callback, (workspace, completion) -> {
            final var task = findTask(workspace.tasks, taskId);
            if (task == null || !isFocusableTask(task)) {
                completeActionCallback(completion, false, "task unavailable");
            } else if (isTaskConcealed(displayId, taskId)) {
                completeActionCallback(completion, true, "unchanged");
            } else demoteTask(workspace, taskId, completion);
        });
    }

    @Override public boolean isTaskConcealed(int displayId, int taskId) {
        synchronized (mTaskbarConcealedTaskIds) {
            return isActiveOnDisplay(displayId) && mTaskbarConcealedTaskIds.contains(taskId);
        }
    }

    private void demoteTask(
            final TaskRepository.Snapshot snapshot,
            final int taskId,
            final TaskRepository.ActionCallback callback) {
        final boolean alreadyConcealed;
        final Set<Integer> concealedTaskIds;
        synchronized (mTaskbarConcealedTaskIds) {
            alreadyConcealed = !mTaskbarConcealedTaskIds.add(
                    Integer.valueOf(taskId));
            concealedTaskIds = new LinkedHashSet<>(
                    mTaskbarConcealedTaskIds);
        }
        final List<Integer> focusOrder =
                TaskbarTaskOrder.concealTask(
                        snapshot,
                        taskId,
                        mDisplayTaskState.lastVisibleTasks(),
                        concealedTaskIds,
                        currentDesktopHostTaskId());
        if (focusOrder.size() < 2) {
            if (!alreadyConcealed) {
                restoreTaskbarTask(taskId);
            }
            completeActionCallback(
                    callback, false, "task stack unavailable");
            return;
        }
        final int targetTaskId = focusOrder.get(
                focusOrder.size() - 1).intValue();
        focusThroughGateway(
                DesktopWorkspaceCommand.DEMOTE,
                focusOrder,
                targetTaskId,
                result -> {
                    if (!result.success && !alreadyConcealed) {
                        restoreTaskbarTask(taskId);
                    }
                    notifyTaskStackChanged();
                    completeActionCallback(
                            callback, result.success, result.message);
                });
    }

    /** Common focus route for taskbar, Alt+Tab, overview, and automation. */
    private void activateThroughGateway(
            final TaskRepository.Snapshot workspace,
            final int focusedTaskId,
            final DesktopWorkspaceQueue.Completion callback) {
        applyWindowLayout(workspace, WindowLayoutPolicy.Request.reveal(focusedTaskId),
                callback, result -> {
                    if (!callback.isCurrent()) return;
                    if (!result.success) { callback.onComplete(result); return; }
                    focusThroughGateway(DesktopWorkspaceCommand.ACTIVATE,
                            Collections.singletonList(focusedTaskId), focusedTaskId, callback);
                });
    }

    private boolean isLayoutOwned(int taskId) {
        DesktopTaskRuntimeState state = mTaskRuntimeStates.find(taskId);
        return state != null && state.layoutOwnership().isOwned();
    }

    @Override
    public void setWindowLayoutPolicy(WindowLayoutPolicy policy, TaskRepository.ActionCallback callback) {
        if (policy == null) {
            completeActionCallback(callback, false, "layout policy is required");
            return;
        }
        enqueueWorkspaceOperation(mDisplayId, callback, (workspace, completion) ->
                applyWindowLayout(workspace, WindowLayoutPolicy.Request.release(), completion, result -> {
                    if (!completion.isCurrent()) return;
                    if (result.success) {
                        mWindowLayout.replacePolicy(policy);
                        scheduleRefresh(0);
                    }
                    completion.onComplete(result);
                }));
    }

    private WindowLayoutPolicy.Workspace layoutWorkspace(TaskRepository.Snapshot snapshot) {
        Set<Integer> concealed;
        synchronized (mTaskbarConcealedTaskIds) {
            concealed = new LinkedHashSet<>(mTaskbarConcealedTaskIds);
        }
        return mWindowLayout.workspace(mDisplayId, mNativeWindowBounds.getTaskbarMaximizedBounds(),
                snapshot.tasks, concealed, mObservedFocusedTaskId);
    }

    private void requestWindowPlacement(int taskId, Rect bounds, boolean preserveRestore,
            Runnable started, TaskRepository.ActionCallback callback) {
        WindowLayoutPolicy.Request request = WindowLayoutPolicy.Request.place(
                new WindowLayoutPolicy.Placement(taskId, DesktopWindowLayoutController.bounds(bounds),
                        preserveRestore ? WindowLayoutPolicy.Retention.ARRANGEMENT
                                : WindowLayoutPolicy.Retention.FLOATING));
        enqueueWorkspaceOperation(mDisplayId, result -> {
            if (!result.success) Log.w(TAG, "window placement failed task=" + taskId
                    + " message=" + result.message);
            completeActionCallback(callback, result.success, result.message);
        }, (workspace, completion) -> {
            started.run();
            applyWindowLayout(workspace, request, completion, completion);
        });
    }

    private void applyWindowLayout(TaskRepository.Snapshot snapshot, WindowLayoutPolicy.Request request,
            DesktopWorkspaceQueue.Completion operation, TaskRepository.ActionCallback callback) {
        WindowLayoutPolicy.Workspace workspace = layoutWorkspace(snapshot);
        WindowLayoutPolicy.Plan plan = mWindowLayout.plan(workspace, request);
        mWindowLayout.execute(workspace, plan, snapshot.tasks, operation::isCurrent, result -> {
            if (result.success && !plan.placements().isEmpty()) scheduleRefresh(0);
            callback.onComplete(result);
        });
    }

    private void reconcileWindowLayout(TaskRepository.Snapshot snapshot) {
        if (mLayoutRefreshQueued || !mRunning || !mTaskWatcherReady
                || !mWindowLayout.observesWorkspace()) return;
        WindowLayoutPolicy.Request request = WindowLayoutPolicy.Request.observe();
        WindowLayoutPolicy.Workspace observed = layoutWorkspace(snapshot);
        if (!mWindowLayout.acceptObservation(observed)) return;
        try {
            if (mWindowLayout.plan(observed, request).isEmpty()) return;
        } catch (RuntimeException error) {
            Log.w(TAG, "window layout rejected observation", error);
            return;
        }
        mLayoutRefreshQueued = true;
        enqueueWorkspaceOperation(mDisplayId, result -> {
            mLayoutRefreshQueued = false;
            if (!result.success) Log.w(TAG, "window layout failed: " + result.message);
        }, (workspace, completion) -> applyWindowLayout(workspace, request, completion, completion));
    }

    private int currentDesktopHostTaskId() {
        final DesktopSessionSnapshot session =
                DesktopRuntimeBridge.getSessionSnapshot(mObserverDisplayId);
        return session.activeWorkspaceDisplayId() == mDisplayId
                ? session.hostTaskId() : -1;
    }

    private void focusThroughGateway(
            final int operation,
            final List<Integer> requestedTaskIds,
            final int focusedTaskId,
            final TaskRepository.ActionCallback callback) {
        if (!isDesktopOwnedTask(focusedTaskId)) {
            completeActionCallback(
                    callback, false, "task is outside the desktop workspace");
            return;
        }
        final boolean restoredConcealedTask =
                restoreTaskbarTask(focusedTaskId);
        sendWorkspaceCommand(
                operation,
                mDisplayId,
                requestedTaskIds,
                result -> {
                    if (!result.success && restoredConcealedTask) {
                        concealTaskbarTask(focusedTaskId);
                    }
                    completeActionCallback(callback, result.success, result.message);
                });
    }

    static List<Integer> liveTaskOrder(
            final List<TaskRepository.TaskEntry> tasks,
            final int displayId,
            final List<Integer> savedOrder) {
        if (tasks == null || savedOrder == null || savedOrder.isEmpty()) {
            return Collections.emptyList();
        }
        final Set<Integer> liveTaskIds = new HashSet<>();
        for (final TaskRepository.TaskEntry task : tasks) {
            if (task != null && task.displayId == displayId
                    && isFocusableTask(task)) {
                liveTaskIds.add(Integer.valueOf(task.taskId));
            }
        }
        final List<Integer> liveOrder = new ArrayList<>();
        for (final Integer taskId : savedOrder) {
            if (liveTaskIds.contains(taskId)) {
                liveOrder.add(taskId);
            }
        }
        return liveOrder;
    }

    private TaskRepository.ActionCallback beginFocusTracking(
            final int taskId,
            final TaskRepository.ActionCallback callback) {
        final int displayId = mDisplayId;
        mExpectedLaunchFocusId = -1;
        mPendingWorkspaceFocusId = taskId;
        // Requested focus is not observed focus. Keep it pending until the
        // shell confirms both the task order and its actual input window.
        recordFocusEvent(
                "focus_requested", displayId, taskId, true, "requested");
        return result -> {
            if (result.success) {
                confirmTrackedFocus(taskId);
            } else {
                clearTrackedFocus(taskId);
                recordFocusEvent(
                        "focus_request_failed",
                        displayId,
                        taskId,
                        false,
                        result.message);
            }
            completeActionCallback(callback, result.success, result.message);
        };
    }

    private static void recordFocusEvent(
            final String operation,
            final int displayId,
            final int taskId,
            final boolean success,
            final String detail) {
        try {
            DesktopAutomationEventJournal.record(
                    "task",
                    operation,
                    success,
                    detail,
                    new org.json.JSONObject()
                            .put("displayId", displayId)
                            .put("taskId", taskId));
        } catch (org.json.JSONException ignored) {
            DesktopAutomationEventJournal.record(
                    "task", operation, success, detail);
        }
    }

    private void clearTrackedFocus(final int taskId) {
        if (mPendingWorkspaceFocusId == taskId) {
            mPendingWorkspaceFocusId = -1;
        }
        if (mObservedFocusedTaskId == taskId) {
            mObservedFocusedTaskId = -1;
        }
    }

    private void confirmTrackedFocus(final int taskId) {
        if (mPendingWorkspaceFocusId != taskId) {
            return;
        }
        mObservedFocusedTaskId = taskId;
        mPendingWorkspaceFocusId = -1;
    }

    private void sendWorkspaceCommand(
            final int operation,
            final int displayId,
            final List<Integer> taskIds,
            final TaskRepository.ActionCallback callback) {
        final long generation = mGeneration;
        final int focusedTaskId = taskIds.get(taskIds.size() - 1).intValue();
        final TaskRepository.ActionCallback tracked =
                beginFocusTracking(focusedTaskId, callback);
        mHandler.post(() -> {
            if (generation != mGeneration) {
                return;
            }
            if (!isWorkspaceRequestCurrent(displayId, generation)) {
                completeActionCallback(tracked, false,
                        "desktop task runtime unavailable");
                return;
            }
            // Set the host's intended focusability on every platform. This is
            // normal ownership, not the optional stale-focus relayout pulse.
            DesktopRuntimeBridge.prepareTaskFocus(displayId, focusedTaskId);
            final int[] physicalOrder = new int[taskIds.size()];
            for (int index = 0; index < taskIds.size(); index++) {
                physicalOrder[index] = taskIds.get(index).intValue();
            }
            final DesktopWorkspaceCommand command =
                    DesktopWorkspaceCommand.create(
                            operation,
                            displayId,
                            focusedTaskId,
                            physicalOrder);
            mTaskWatcher.sendWorkspaceCommand(command, result -> {
                // A late Binder acknowledgement must not restore concealment
                // or focus state belonging to a closed desktop session.
                if (generation != mGeneration) {
                    return;
                }
                recordWorkspaceCommandEvent(command, result);
                completeActionCallback(
                        tracked, result.success, result.message);
            });
        });
    }

    private static boolean isActiveDesktopDisplay(final int displayId) {
        return DesktopRuntimeBridge.hasWorkspace(displayId);
    }

    private static void recordWorkspaceCommandEvent(
            final DesktopWorkspaceCommand command,
            final TaskRepository.ActionResult result) {
        try {
            final org.json.JSONArray order = new org.json.JSONArray();
            for (final int taskId : command.backToFrontTaskIds) {
                order.put(taskId);
            }
            DesktopAutomationEventJournal.record(
                    "workspace",
                    "command_completed",
                    result.success,
                    command.operationName(),
                    new org.json.JSONObject()
                            .put("operation", command.operationName())
                            .put("displayId", command.displayId)
                            .put("targetTaskId", command.targetTaskId)
                            .put("backToFrontTaskIds", order)
                            .put("taskCount",
                                    command.backToFrontTaskIds.length)
                            .put("focusConverged", result.success));
        } catch (org.json.JSONException ignored) {
            DesktopAutomationEventJournal.record(
                    "workspace",
                    "command_completed",
                    result.success,
                    command.operationName());
        }
    }

    @Override
    public boolean handleActiveTaskShortcut(final DesktopWindowAction shortcut) {
        final long generation = mGeneration;
        final int activeTaskId = mObservedFocusedTaskId;
        return postRunAction(generation, () -> handleNativeTaskShortcut(shortcut, activeTaskId));
    }

    @Override
    public boolean arrangeTask(final int taskId, final DesktopWindowAction shortcut) {
        if (!mRunning || taskId < 0) {
            return false;
        }
        final int displayId = mDisplayId;
        final long generation = mGeneration;
        TaskRepository.load(displayId, snapshot -> mHandler.post(() -> {
            if (!mRunning || generation != mGeneration
                    || mDisplayId != displayId || !snapshot.available) {
                return;
            }
            final TaskRepository.Snapshot workspace =
                    desktopWorkspaceSnapshot(snapshot);
            if (!workspace.available) {
                return;
            }
            TaskRepository.TaskEntry task = null;
            for (final TaskRepository.TaskEntry candidate : workspace.tasks) {
                if (candidate != null && candidate.taskId == taskId) {
                    task = candidate;
                    break;
                }
            }
            if (task == null) {
                return;
            }
            mWindowTransitions.applyAction(task, shortcut);
        }));
        return true;
    }

    @Override public void setMaximized(int displayId, int taskId, io.github.mekhontsev.magicdesk.hosted.HostedMaximization maximized, TaskRepository.ActionCallback callback) {
        withFreeformTask(displayId, taskId, task -> mWindowTransitions.setMaximized(task, maximized, callback), callback);
    }

    @Override
    public void setWindowBounds(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final TaskRepository.ActionCallback callback) {
        if (displayId < 0 || taskId < 0
                || !TaskRepository.hasExplicitBounds(bounds)) {
            completeActionCallback(callback, false, "invalid task bounds");
            return;
        }
        final Rect target = new Rect(bounds);
        withFreeformTask(displayId, taskId, task -> mWindowTransitions.setWindowBounds(task, target, callback), callback);
    }

    private void withFreeformTask(int displayId, int taskId,
            java.util.function.Consumer<TaskRepository.TaskEntry> operation, TaskRepository.ActionCallback callback) {
        final long generation = mGeneration;
        TaskRepository.load(displayId, snapshot -> mHandler.post(() -> {
            if (!mRunning || generation != mGeneration
                    || mDisplayId != displayId || !mTaskWatcherReady) {
                completeActionCallback(
                        callback, false, "desktop task runtime unavailable");
                return;
            }
            if (!snapshot.available) {
                completeActionCallback(callback, false, snapshot.error);
                return;
            }
            final TaskRepository.Snapshot workspace =
                    desktopWorkspaceSnapshot(snapshot);
            if (!workspace.available) {
                completeActionCallback(callback, false, workspace.error);
                return;
            }
            final TaskRepository.TaskEntry task = findTask(
                    workspace.tasks, taskId);
            if (task == null || !task.isDesktopWindow()
                    || !DesktopManagedTaskPolicy
                            .isControllableApplicationTask(task)) {
                completeActionCallback(callback, false, "task unavailable");
                return;
            }
            operation.accept(task);
        }));
    }

    @Override
    public void noteManualFreeformTransition(final int taskId) {
        if (mRunning) {
            mWindowTransitions.noteManualFreeformTransition(taskId);
        }
    }

    @Override
    public void beginExplicitWindowedLaunch(final int taskId) {
        if (mRunning) {
            mWindowTransitions.beginExplicitWindowedLaunch(taskId);
        }
    }

    @Override
    public boolean protectExplicitFullscreenTask(
            final int displayId,
            final int taskId) {
        return mRunning
                && mDisplayId == displayId
                && mTaskWatcher.protectExplicitFullscreenTask(
                        displayId, taskId);
    }

    @Override
    public java.io.Closeable preservePhoneTouchpad() {
        return mRunning ? mTaskWatcher.preservePhoneTouchpad() : null;
    }

    @Override
    public void syncPhoneTouchpadRequest(int displayId) {
        if (displayId == mDisplayId && mRunning) mTaskWatcher.syncPhoneTouchpadRequest();
    }

    @Override
    public boolean disableExternalTaskMigrationProtection() {
        return !mRunning || mTaskWatcher.disableExternalTaskMigrationProtection();
    }

    @Override
    public boolean dismissTransientActivity() {
        final long generation = mGeneration;
        return postRunAction(generation, () -> dismissTransientActivityInternal(generation));
    }

    @Override
    public boolean sendSystemBack() {
        final long generation = mGeneration;
        if (!isCurrentRun(generation)) return false;
        sendBack(generation, mDisplayId, -1, this::logBackFailure);
        return true;
    }

    @Override
    public void backToTask(int displayId, int taskId, TaskRepository.ActionCallback callback) {
        final long generation = mGeneration;
        if (!isWorkspaceRequestCurrent(displayId, generation) || taskId < 0) {
            completeActionCallback(callback, false, "desktop task runtime unavailable");
            return;
        }
        focusDesktopTask(displayId, taskId, result -> {
            if (!result.success) completeActionCallback(callback, false, result.message);
            else sendBack(generation, displayId, taskId, callback);
        });
    }

    @Override
    public boolean startSelfTestTaskStackGuard(
            final int displayId,
            final int hostTaskId,
            final String stage) {
        return mRunning
                && mTaskWatcherReady
                && mDisplayId == displayId
                && mTaskWatcher.startSelfTestTaskStackGuard(
                        displayId, hostTaskId, stage);
    }

    @Override
    public void setSelfTestTaskStackGuardStage(final String stage) {
        if (mRunning && mTaskWatcherReady) {
            mTaskWatcher.setSelfTestTaskStackGuardStage(stage);
        }
    }

    @Override
    public SelfTestTaskStackReport stopSelfTestTaskStackGuard() {
        return mTaskWatcherReady
                ? mTaskWatcher.stopSelfTestTaskStackGuard()
                : SelfTestTaskStackReport.unavailable(
                        "task observer unavailable");
    }

    @Override
    public TaskWindowSnapshot inspectTaskWindow(
            final int displayId,
            final int taskId) {
        return mRunning && mTaskWatcherReady && mDisplayId == displayId
                ? mTaskWatcher.inspectTaskWindow(displayId, taskId)
                : null;
    }

    private void sendBack(long generation, int displayId, int focusedTaskId, TaskRepository.ActionCallback callback) {
        runTaskCommand(generation, () -> focusedTaskId >= 0 && focusedTaskId != mObservedFocusedTaskId
                ? new TaskRepository.ActionResult(false, "task no longer focused")
                : TaskRepository.sendBackNow(displayId), callback);
    }

    private void logBackFailure(TaskRepository.ActionResult result) {
        if (!result.success) Log.w(TAG, "desktop Back failed: " + result.message);
    }

    private void dismissTransientActivityInternal(long generation) {
        final int displayId = mDisplayId;
        TaskRepository.load(displayId, snapshot -> mHandler.post(() -> {
            if (!mRunning || generation != mGeneration || mDisplayId != displayId) {
                return;
            }
            final TaskRepository.Snapshot workspace =
                    desktopWorkspaceSnapshot(snapshot);
            if (!workspace.available) {
                return;
            }
            for (final TaskRepository.TaskEntry task : workspace.tasks) {
                if (task != null && task.active && task.visible
                        && task.hasCrossPackageTopActivity()) {
                    sendBack(generation, displayId, task.taskId, this::logBackFailure);
                    return;
                }
            }
        }));
    }

    private void handleNativeTaskShortcut(
            final DesktopWindowAction shortcut,
            final int activeTaskId) {
        final int displayId = mDisplayId;
        final long generation = mGeneration;
        final List<TaskRepository.TaskEntry> latestTasks = mLatestTasks;
        final TaskRepository.TaskEntry latestActiveTask =
                findKnownShortcutTask(
                        latestTasks,
                        activeTaskId,
                        shortcut);
        if (latestActiveTask != null) {
            applyNativeTaskShortcut(shortcut, latestActiveTask);
            return;
        }
        TaskRepository.load(displayId, snapshot -> mHandler.post(() -> {
            if (!mRunning || generation != mGeneration || mDisplayId != displayId) {
                return;
            }
            final TaskRepository.Snapshot workspace =
                    desktopWorkspaceSnapshot(snapshot);
            final TaskRepository.TaskEntry task = selectShortcutTask(
                    workspace.available
                            ? workspace.tasks : Collections.emptyList(),
                    activeTaskId,
                    shortcut);
            if (task == null) {
                Log.w(TAG, "no active task for shortcut=" + shortcut.diagnosticId()
                        + " display=" + displayId);
                return;
            }
            applyNativeTaskShortcut(shortcut, task);
        }));
    }

    private void applyNativeTaskShortcut(
            final DesktopWindowAction shortcut,
            final TaskRepository.TaskEntry task) {
        recordFocusEvent("shortcut_target", mDisplayId, task.taskId,
                true, "shortcut=" + shortcut.diagnosticId());
        mWindowTransitions.applyAction(task, shortcut);
    }

    static TaskRepository.TaskEntry selectShortcutTask(
            final List<TaskRepository.TaskEntry> tasks,
            final int activeTaskId,
            final DesktopWindowAction action) {
        if (activeTaskId >= 0) {
            // A missing/hidden target is not permission to act on another app.
            return findKnownShortcutTask(
                    tasks, activeTaskId, action);
        }
        return selectTopVisibleTask(tasks, action);
    }

    static TaskRepository.TaskEntry findKnownShortcutTask(
            final List<TaskRepository.TaskEntry> tasks,
            final int activeTaskId,
            final DesktopWindowAction action) {
        if (tasks == null || activeTaskId < 0) {
            return null;
        }
        for (final TaskRepository.TaskEntry task : tasks) {
            if (task != null
                    && task.taskId == activeTaskId
                    && task.visible
                    && DesktopManagedTaskPolicy.acceptsWindowAction(task, action)) {
                return task;
            }
        }
        return null;
    }

    static TaskRepository.TaskEntry selectTopVisibleTask(
            final List<TaskRepository.TaskEntry> tasks,
            final DesktopWindowAction action) {
        if (tasks == null) {
            return null;
        }
        TaskRepository.TaskEntry visibleFallback = null;
        for (final TaskRepository.TaskEntry task : tasks) {
            if (task != null
                    && task.visible
                    && DesktopManagedTaskPolicy.acceptsWindowAction(task, action)) {
                if (task.active) {
                    return task;
                }
                if (visibleFallback == null) {
                    // Some firmware leaves the top task visible and focused
                    // while reporting active=false. The snapshot is top-first.
                    visibleFallback = task;
                }
            }
        }
        return visibleFallback;
    }

    private static boolean isFocusableTask(final TaskRepository.TaskEntry task) {
        return task != null && task.taskId >= 0
                && DesktopManagedTaskPolicy
                        .isControllableApplicationTask(task);
    }

    private static void completeActionCallback(final TaskRepository.ActionCallback callback,
            final boolean success, final String message) {
        if (callback != null) {
            callback.onComplete(new TaskRepository.ActionResult(success, message));
        }
    }

    private boolean createWindowContext(final int displayId) {
        final DisplayManager displayManager = mApplicationContext.getSystemService(
                DisplayManager.class);
        final Display display = displayManager == null ? null : displayManager.getDisplay(displayId);
        if (display == null) {
            Log.w(TAG, "display not found: " + displayId);
            return false;
        }
        mWindowContext = mApplicationContext.createDisplayContext(display);
        return true;
    }

    private void refresh() {
        if (!mRunning) {
            return;
        }
        requestSnapshot();
    }

    private void requestSnapshot() {
        final long generation = mObservationGeneration;
        TaskRepository.load(mDisplayId, snapshot -> mHandler.post(() -> {
            if (!mRunning || generation != mObservationGeneration) {
                return;
            }
            applySnapshot(snapshot);
        }));
    }

    private void startTaskWatcher(final int generation) {
        mTaskWatcher.start(mObserverDisplayId, generation);
    }

    private void notifyTaskStackChanged() {
        if (mTaskStackChanged != null) {
            mTaskStackChanged.run();
        }
    }

    private void configureTaskWatcher() {
        if (mWindowContext == null) {
            return;
        }
        final Rect displayBounds = mNativeWindowBounds.getFullscreenBounds();
        final Rect workAreaBounds =
                mNativeWindowBounds.getTaskbarMaximizedBounds();
        final DesktopSessionSnapshot session =
                DesktopRuntimeBridge.getSessionSnapshot(mObserverDisplayId);
        final int desktopHostTaskId = session.activeWorkspaceDisplayId() == mDisplayId
                ? session.hostTaskId() : -1;
        final WindowFraming windowFraming = windowFraming();
        if (mTaskWatcher.configure(
                mDisplayId,
                displayBounds,
                workAreaBounds,
                desktopHostTaskId,
                shouldProtectExternalSession(),
                windowFraming)) {
            mConfiguredWindowFraming = windowFraming;
        }
    }

    private boolean shouldProtectExternalSession() {
        final DesktopDisplayTarget target =
                DesktopRuntimeBridge.getDesktopTarget(mDisplayId);
        return target != null
                && (target.output.kind == DesktopDisplayOutput.Kind.WIRED
                        || target.output.kind == DesktopDisplayOutput.Kind.WIRELESS);
    }

    @Override
    public int launchWindowedTask(
            final int displayId,
            final Intent intent,
            final Rect bounds,
            final int densityDpi) throws IOException {
        requireTaskObserver(displayId);
        return mTaskWatcher.launchWindowedTask(
                displayId, intent, bounds, densityDpi, presentsCaptionless(bounds));
    }

    @Override
    public int launchFullscreenTask(
            final int displayId,
            final Intent intent,
            final int densityDpi) throws IOException {
        requireTaskObserver(displayId);
        return mTaskWatcher.launchFullscreenTask(
                displayId, intent, densityDpi);
    }

    @Override
    public boolean attachWindowedTask(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi) throws IOException {
        requireTaskObserver(displayId);
        return mTaskWatcher.attachWindowedTask(displayId, taskId, bounds, densityDpi,
                presentsCaptionless(bounds));
    }

    @Override
    public String transferWindowedTask(
            final int displayId,
            final int taskId,
            final int sourceDisplayId,
            final Rect bounds,
            final DesktopTransitionSurfaceProbe.Reference surfaceReference,
            final int densityDpi) throws IOException {
        requireTaskObserver(displayId);
        return mTaskWatcher.transferWindowedTask(displayId, taskId, sourceDisplayId, bounds,
                surfaceReference, densityDpi, presentsCaptionless(bounds));
    }

    /** Whether a window placed at {@code bounds} fills the work area and drops Android's caption. */
    private boolean presentsCaptionless(final Rect bounds) {
        return bounds != null && mWindowTransitions.presentsCaptionless(false, bounds);
    }

    /** The mode a window launch requests: a maximized window opens without Android's caption. */
    private int windowLaunchMode(final int windowingMode, final Rect bounds) {
        return windowingMode == FrameworkTaskSnapshot.WINDOWING_MODE_FREEFORM
                && presentsCaptionless(bounds)
                ? FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW : windowingMode;
    }

    @Override
    public boolean attachFullscreenTask(
            final int displayId,
            final int taskId,
            final int densityDpi) throws IOException {
        requireTaskObserver(displayId);
        return mTaskWatcher.attachFullscreenTask(
                displayId, taskId, densityDpi);
    }

    @Override
    public int launchAppShortcut(
            final int displayId,
            final String packageName,
            final String shortcutId,
            final UserHandle user,
            final int windowingMode,
            final Rect bounds,
            final int densityDpi,
            final int existingTaskId) throws IOException {
        requireTaskObserver(displayId);
        return mTaskWatcher.launchAppShortcut(
                displayId,
                packageName,
                shortcutId,
                user,
                windowLaunchMode(windowingMode, bounds),
                bounds,
                densityDpi,
                existingTaskId);
    }

    @Override
    public int launchPendingActivity(
            final int displayId,
            final AppLaunchTarget target,
            final PendingIntent pendingIntent,
            final int windowingMode,
            final Rect bounds,
            final int densityDpi,
            final int existingTaskId) throws IOException {
        requireTaskObserver(displayId);
        return mTaskWatcher.launchPendingActivity(
                displayId,
                target,
                pendingIntent,
                windowLaunchMode(windowingMode, bounds),
                bounds,
                densityDpi,
                existingTaskId);
    }

    @Override
    public boolean applyAppPresentation(
            final AppIdentity application,
            final int densityDpi,
            final TaskRepository.ActionCallback callback) {
        if (!mRunning || !mTaskWatcherReady
                || application == null) {
            return false;
        }
        return mAppPresentations.applyStoredApplication(
                application,
                densityDpi,
                mLatestTasks,
                callback);
    }

    @Override
    public void noteTaskLaunchFocus(
            final int displayId, final int taskId) {
        if (displayId < 0 || taskId < 0) {
            return;
        }
        final long generation = mGeneration;
        postRunAction(generation, () -> {
            if (mDisplayId != displayId) {
                return;
            }
            if (!mWorkspaceQueue.isRunning()
                    && mObservedFocusedTaskId != taskId) {
                mExpectedLaunchFocusId = taskId;
            }
            recordFocusEvent(
                    "launch_focus_expected",
                    displayId,
                    taskId,
                    true,
                    "window launch completed");
            scheduleRefresh(0);
        });
    }

    @Override
    public void launchTaskAction(
            final int displayId,
            final int taskId,
            final Intent intent) throws IOException {
        requireTaskObserver(displayId);
        mTaskWatcher.launchTaskAction(displayId, taskId, intent);
    }

    private void requireTaskObserver(final int displayId)
            throws IOException {
        if (!mRunning || !mTaskWatcherReady || displayId != mDisplayId) {
            throw new IOException(
                    "task observer is unavailable for display " + displayId);
        }
    }

    private void applySnapshot(final TaskRepository.Snapshot snapshot) {
        publishTaskObservation(snapshot);
        if (!snapshot.available) {
            Log.w(TAG, "task snapshot unavailable: " + snapshot.error);
            return;
        }
        if (mSnapshotListener != null) {
            mSnapshotListener.onSnapshot(
                    mDisplayId,
                    snapshot.tasks,
                    DesktopRuntimeBridge.getDesktopWorkAreaBounds(mDisplayId),
                    mDesktopOwnershipReady,
                    mDesktopOwnedTaskIds,
                    mWindowLayout.floatingBounds(snapshot.tasks));
        }
        mAutomationEvents.observe(snapshot);
        final TaskRepository.Snapshot workspace =
                desktopWorkspaceSnapshot(snapshot);
        if (!workspace.available) {
            publishWorkspaceTasks(null, workspace);
            mCaptionlessLaunches.reset();
            return;
        }
        mAppPresentations.observe(
                workspace.tasks,
                DesktopTaskPresentationPolicy.displayDensityDpi(
                        mWindowContext));
        reconcileTaskbarConcealment(workspace.tasks);
        mNativeWindowBounds.reconcile(workspace.tasks);
        reconcileWindowLayout(workspace);
        // The chrome below reads which fullscreen windows Desktop is windowing.
        mWindowTransitions.observeCaptionFullscreenEntries(workspace.tasks);
        adoptCaptionlessLaunches(snapshot.tasks);
        frameDesktopWindows(workspace.tasks);
        // Workspace operations remain ownership-scoped, but shell chrome must
        // follow the physical display foreground. A foreign fullscreen task
        // can be launched by SystemUI without joining the desktop workspace.
        publishWorkspaceTasks(snapshot, workspace);
        final List<TaskRepository.TaskEntry> visibleTasks = new ArrayList<>();
        boolean hasVisibleAppTask = false;
        boolean aboveDesktopHost = true;
        for (final TaskRepository.TaskEntry task : workspace.tasks) {
            if (isDesktopHostTask(task)) {
                aboveDesktopHost = false;
                continue;
            }
            if (aboveDesktopHost && isVisibleFreeformTask(task)) {
                visibleTasks.add(task);
            }
            if (aboveDesktopHost
                    && task != null && task.displayId == mDisplayId && task.visible
                    && DesktopManagedTaskPolicy
                            .isControllableApplicationTask(task)) {
                hasVisibleAppTask = true;
            }
        }
        final boolean expectingFocus = mPendingWorkspaceFocusId >= 0 || mExpectedLaunchFocusId >= 0;
        if (mDisplayId != Display.DEFAULT_DISPLAY) {
            mPhoneTouchpadReconciler.reconcile(
                    mDisplayId,
                    snapshot.phoneTasks);
        }
        if (mExpectedLaunchFocusId >= 0) {
            final TaskRepository.TaskEntry focusingTask =
                    findTask(workspace.tasks, mExpectedLaunchFocusId);
            if (focusingTask == null || focusingTask.active) {
                mExpectedLaunchFocusId = -1;
            }
        }
        mDisplayTaskState.publish(visibleTasks, hasVisibleAppTask);
        mWindowTransitions.reconcile(
                workspace.tasks,
                visibleTasks,
                expectingFocus);
    }

    private void publishWorkspaceTasks(final TaskRepository.Snapshot display, final TaskRepository.Snapshot workspace) {
        if (workspace == null || !workspace.available) {
            if (mLatestTasks == null) return;
            mLatestTasks = null;
            final TaskRepository.Snapshot unknown = workspace != null ? workspace
                    : new TaskRepository.Snapshot(Collections.emptyList(), false, "desktop task observation unavailable");
            DesktopRuntimeBridge.syncTaskbarWithSnapshot(mDisplayId, unknown, unknown);
        } else {
            mLatestTasks = workspace.tasks;
            DesktopRuntimeBridge.syncTaskbarWithSnapshot(mDisplayId, display, workspace);
        }
    }

    /**
     * Opens the applications that a captionless or framed window starts as windows, as those that
     * a freeform window starts open as windows: maximized from a maximized window, otherwise
     * floating. See {@link CaptionlessLaunchAdoption}.
     */
    private void adoptCaptionlessLaunches(
            final List<TaskRepository.TaskEntry> tasks) {
        final boolean available =
                (Boolean.TRUE.equals(mWindowTransitions.captionlessWindows())
                        || windowFrameStyle() != null)
                        && !DesktopOperations.isSessionTransitionInProgress();
        final List<CaptionlessLaunchAdoption.Adoption> adopted =
                mCaptionlessLaunches.observe(mDisplayId, tasks,
                        mDesktopOwnedTaskIds, available,
                        task -> TaskRepository.isTransferable(task)
                                && !IndependentActivityLaunches.placed(task));
        if (adopted.isEmpty()) {
            return;
        }
        final ToolLaunchTarget target;
        try {
            target = ToolLaunchTarget.resolve("desktop", mDisplayId,
                    DesktopRuntimeBridge.workspaceDisplayIds());
        } catch (RuntimeException error) {
            Log.w(TAG, "Desktop is unavailable to adopt a captionless window's launch", error);
            return;
        }
        final Rect workArea = mNativeWindowBounds.getTaskbarMaximizedBounds();
        for (final CaptionlessLaunchAdoption.Adoption adoption : adopted) {
            final TaskRepository.TaskEntry task = adoption.task();
            final TaskRepository.TaskEntry source = adoption.source();
            final boolean maximized = source.isCaptionlessWindow()
                    || source.bounds.equals(workArea);
            Log.i(TAG, "adopting task=" + task.taskId + " " + task.packageName
                    + " started from window task=" + source.taskId
                    + (maximized ? " maximized" : " floating"));
            ApplicationTaskPlacement.place(task, target, null,
                    maximized ? MAXIMIZED_WINDOW : FLOATING_WINDOW, result -> {
                if (result != null && result.success) {
                    return;
                }
                final String message = "task=" + task.taskId + " " + task.packageName + ": "
                        + (result == null ? "missing result" : result.message);
                Log.w(TAG, "could not adopt a captionless window's launch " + message);
                CompatibilityDiagnostics.record("WINDOW-CAPTIONLESS-002",
                        "Application started from a window stayed fullscreen",
                        message);
            });
        }
    }

    /**
     * Gives Desktop's visible freeform windows MagicDesk's own frame while it draws window frames,
     * bottom first: framing raises a window, so this keeps their order. A minimized window keeps
     * its place until it shows again, and a window whose framing failed keeps Android's caption.
     * See {@link ShellWindowFrames}.
     */
    private void frameDesktopWindows(final List<TaskRepository.TaskEntry> tasks) {
        final Set<Integer> live = new HashSet<>();
        for (final TaskRepository.TaskEntry task : tasks) {
            live.add(task.taskId);
        }
        mFrameFailures.retainAll(live);
        if (windowFrameStyle() == null || DesktopOperations.isSessionTransitionInProgress()) {
            return;
        }
        for (int i = tasks.size() - 1; i >= 0; i--) {
            final TaskRepository.TaskEntry task = tasks.get(i);
            final int taskId = task.taskId;
            if (!isUnframedWindow(task, mDisplayId)
                    || !mDesktopOwnedTaskIds.contains(taskId)
                    || !DesktopManagedTaskPolicy.isControllableApplicationTask(task)
                    || MagicDeskRuntime.isTaskConcealed(mDisplayId, taskId)
                    || mFramingTaskIds.contains(taskId) || mFrameFailures.contains(taskId)) {
                continue;
            }
            final DesktopTaskRuntimeState state = mTaskRuntimeStates.find(taskId);
            if (state != null && (state.isFullscreenTransition() || state.isWindowedTransition()
                    || state.hasQueuedPlacement() || state.layoutOwnership().isOwned())) {
                continue;
            }
            mFramingTaskIds.add(taskId);
            final boolean submitted = mTaskWatcher.frameDesktopWindow(mDisplayId, taskId,
                    task.bounds, result -> {
                        mFramingTaskIds.remove(taskId);
                        if (result == null || !result.success) {
                            mFrameFailures.add(taskId);
                            CompatibilityDiagnostics.record("WINDOW-FRAME-001",
                                    "A window kept Android's caption",
                                    "task=" + taskId + " " + task.packageName + ": "
                                            + (result == null ? "missing result" : result.message));
                        }
                        scheduleRefresh(0);
                    });
            if (!submitted) {
                mFramingTaskIds.remove(taskId);
            }
        }
    }

    /**
     * Whether a task is a visible freeform window of display {@code displayId} that Android
     * presents, which MagicDesk frames where it is. Windows live in the default task area; a task
     * that Android takes out of fullscreen is no such window while it is still in its plane,
     * which lets it go into its frame.
     */
    static boolean isUnframedWindow(final TaskRepository.TaskEntry task, final int displayId) {
        return task.displayId == displayId && !task.isFramedWindow()
                && task.isBoundedFreeform() && task.visible
                && task.displayAreaFeatureId
                        <= TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId();
    }

    /**
     * The title bar and border of a framed window on this display, or null while Desktop does
     * not frame windows; see {@link #windowFraming()}.
     */
    private WindowFrameGeometry windowFrameStyle() {
        return windowFraming().style();
    }

    /**
     * Whether Desktop frames windows on this display. It frames none while the option is off,
     * firmware scales windows, or Android's caption is not the legacy one whose MULTI_WINDOW
     * windows have no caption; it cannot say which caption Android has while the setup audit
     * runs, which starts over when the privileged service restarts.
     */
    private WindowFraming windowFraming() {
        if (mWindowContext == null
                || !DesktopCompatibilitySettings.current().enabled(
                        DesktopCompatibilityPolicy.Option.WINDOW_FRAMES)
                || FrameworkWindowGeometry.adapted()) {
            return WindowFraming.UNFRAMED;
        }
        final DesktopSetupStatus.Snapshot setup = DesktopSetupStatus.current();
        if (setup.state() == DesktopSetupStatus.State.CHECKING) {
            return WindowFraming.UNDECIDED;
        }
        if (!DesktopWindowTransitionController.captionMaximizesToFullscreen(setup.audit())) {
            return WindowFraming.UNFRAMED;
        }
        // The theme of the display sizes the title bar and the border, the window's shadow, which
        // resizes it when pressed.
        final ShellWindowFrame frame = AppearanceStore.current(mWindowContext).windowFrame();
        final float density = mWindowContext.getResources().getDisplayMetrics().density;
        return WindowFraming.framed(new WindowFrameGeometry(
                Math.round(frame.titleHeightDp() * density), Math.round(frame.borderDp() * density)));
    }

    private TaskRepository.Snapshot desktopWorkspaceSnapshot(
            final TaskRepository.Snapshot snapshot) {
        return retainOwnedSnapshot(
                snapshot,
                mTaskWatcherReady && mDesktopOwnershipReady,
                mDesktopOwnedTaskIds);
    }

    static TaskRepository.Snapshot retainOwnedSnapshot(
            final TaskRepository.Snapshot snapshot,
            final boolean ownershipReady,
            final Set<Integer> ownedTaskIds) {
        if (snapshot == null || !snapshot.available) {
            return snapshot;
        }
        if (!ownershipReady) {
            return new TaskRepository.Snapshot(
                    Collections.emptyList(),
                    snapshot.phoneTasks,
                    false,
                    "desktop task ownership unavailable");
        }
        return new TaskRepository.Snapshot(
                retainOwnedTasks(snapshot.tasks, ownedTaskIds),
                snapshot.phoneTasks,
                true,
                "");
    }

    @Override
    public TaskRepository.Snapshot selectDesktopTaskSnapshot(
            final int displayId,
            final TaskRepository.Snapshot snapshot) {
        if (!mRunning || displayId != mDisplayId) {
            return new TaskRepository.Snapshot(
                    Collections.emptyList(),
                    false,
                    "desktop task runtime unavailable");
        }
        return desktopWorkspaceSnapshot(snapshot);
    }

    static List<TaskRepository.TaskEntry> retainOwnedTasks(
            final List<TaskRepository.TaskEntry> tasks,
            final Set<Integer> ownedTaskIds) {
        if (tasks == null || tasks.isEmpty()
                || ownedTaskIds == null || ownedTaskIds.isEmpty()) {
            return Collections.emptyList();
        }
        final List<TaskRepository.TaskEntry> ownedTasks = new ArrayList<>();
        for (final TaskRepository.TaskEntry task : tasks) {
            if (task != null && ownedTaskIds.contains(
                    Integer.valueOf(task.taskId))) {
                ownedTasks.add(task);
            }
        }
        return ownedTasks;
    }

    private boolean isDesktopOwnedTask(final int taskId) {
        return taskId >= 0
                && mDesktopOwnershipReady
                && mDesktopOwnedTaskIds.contains(Integer.valueOf(taskId));
    }

    private void reconcileTaskbarConcealment(
            final List<TaskRepository.TaskEntry> tasks) {
        final Set<Integer> liveTaskIds = new HashSet<>();
        if (tasks != null) {
            for (final TaskRepository.TaskEntry task : tasks) {
                if (task == null || task.displayId != mDisplayId) {
                    continue;
                }
                liveTaskIds.add(Integer.valueOf(task.taskId));
            }
        }
        synchronized (mTaskbarConcealedTaskIds) {
            mTaskbarConcealedTaskIds.retainAll(liveTaskIds);
        }
    }

    private boolean concealTaskbarTask(final int taskId) {
        synchronized (mTaskbarConcealedTaskIds) {
            return mTaskbarConcealedTaskIds.add(Integer.valueOf(taskId));
        }
    }

    private boolean restoreTaskbarTask(final int taskId) {
        synchronized (mTaskbarConcealedTaskIds) {
            return mTaskbarConcealedTaskIds.remove(Integer.valueOf(taskId));
        }
    }

    private boolean isActiveOnDisplay(final int displayId) {
        return mRunning && mDisplayId == displayId;
    }

    private void clearDesktopOwnership() {
        mObservationGeneration++;
        mDesktopOwnershipReady = false;
        mDesktopOwnedTaskIds = Collections.emptySet();
        mCaptionlessLaunches.reset();
        publishTaskObservation(null);
    }

    private static TaskRepository.TaskEntry findTask(
            final List<TaskRepository.TaskEntry> tasks, final int taskId) {
        if (tasks == null) {
            return null;
        }
        for (final TaskRepository.TaskEntry task : tasks) {
            if (task != null && task.taskId == taskId) {
                return task;
            }
        }
        return null;
    }

    private boolean isVisibleFreeformTask(final TaskRepository.TaskEntry task) {
        return task != null
                && task.displayId == mDisplayId
                && task.visible
                && task.isBoundedDesktopWindow()
                && DesktopManagedTaskPolicy.isControllableApplicationTask(
                        task);
    }

    static boolean isDesktopHostTask(final TaskRepository.TaskEntry task) {
        return task != null
                && !DesktopInfrastructureTasks.isTask(task)
                && MAGICDESK_PACKAGE.equals(task.packageName)
                && DesktopHostComponents.isHostComponentName(
                        task.componentName);
    }

    private void scheduleRefresh(final long delayMillis) {
        if (!mRunning) {
            return;
        }
        final long now = android.os.SystemClock.uptimeMillis();
        final long due = now + Math.max(0, delayMillis);
        if (mRefreshDueUptimeMillis >= 0 && mRefreshDueUptimeMillis <= due) {
            return;
        }
        mHandler.removeCallbacks(mRefreshRunnable);
        mRefreshDueUptimeMillis = due;
        mHandler.postDelayed(mRefreshRunnable, Math.max(0, due - now));
    }

    private void runScheduledRefresh() {
        mRefreshDueUptimeMillis = -1;
        refresh();
    }

}
