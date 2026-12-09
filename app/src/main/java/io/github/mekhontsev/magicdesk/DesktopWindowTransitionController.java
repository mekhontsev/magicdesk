package io.github.mekhontsev.magicdesk;

import android.content.pm.ActivityInfo;
import android.graphics.Rect;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class DesktopWindowTransitionController {
    interface RuntimeState {
        int displayId();
        boolean isRunning();
        void focusTask(int taskId);
        void demoteTask(int taskId);
        void scheduleRefresh();
        /**
         * Whether Desktop's title strip hosts a maximized window's controls on this display, or
         * null while the Desktop shell cannot say, such as while its Activity is recreated.
         */
        Boolean hostsWindowControls();
    }

    enum RestoreShortcutAction {
        RESTORE_FULLSCREEN,
        RESTORE_WINDOW_BOUNDS,
        DEMOTE
    }

    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private static final int WINDOWING_MODE_FREEFORM = 5;
    private static final long STARTUP_IMMERSIVE_SETTLE_MILLIS = 1_000L;
    /** Bounds the wait for a caption entry's mode event, which follows WM's animation barrier. */
    private static final long CAPTION_WINDOWING_BOUND_MILLIS = 5_000L;

    private static final String TAG = "MagicDeskTasks";
    private final AppProfile mAppProfile;
    private final Handler mHandler;
    private final NativeWindowBoundsController mNativeWindowBounds;
    private final DesktopDisplayTaskState mDisplayTaskState;
    private final DesktopTaskRuntimeRegistry mTaskStates;
    private final RuntimeState mRuntimeState;
    private final DesktopWindowTransitionGateway mGateway;
    private final Map<DesktopTaskRuntimeState, TaskRepository.ActionCallback>
            mFullscreenCompletions = new LinkedHashMap<>();
    private final Map<Integer, Long> mHostedImmersiveVersions = new LinkedHashMap<>();
    private final Map<Integer, Runnable> mCaptionWindowingExpiries = new HashMap<>();
    private Map<Integer, String> mObservedWindowingModes = Map.of();
    /** Immutable; read by the shell chrome on the same thread. */
    private Set<Integer> mCaptionWindowing = Set.of();
    /** Immutable; read by the shell chrome on the same thread. */
    private Set<Integer> mCaptionlessWindows = Set.of();

    DesktopWindowTransitionController(
            final AppProfile profile,
            final Handler handler,
            final NativeWindowBoundsController nativeWindowBounds,
            final DesktopDisplayTaskState displayTaskState,
            final DesktopTaskRuntimeRegistry taskStates,
            final RuntimeState runtimeState,
            final DesktopWindowTransitionGateway gateway) {
        mAppProfile = profile;
        mHandler = handler;
        mNativeWindowBounds = nativeWindowBounds;
        mDisplayTaskState = displayTaskState;
        mTaskStates = taskStates;
        mRuntimeState = runtimeState;
        mGateway = gateway;
    }

    void observeWindowingModeChange(
            final int taskId,
            final int previousMode,
            final int currentMode,
            final boolean backgroundAppFullscreenReleased,
            final boolean systemFullscreenEntry) {
        final DesktopTaskRuntimeState state = mTaskStates.find(taskId);
        if (backgroundAppFullscreenReleased) {
            finishObservedAppFullscreenRestore(state);
            return;
        }
        if (isCaptionMaximize(previousMode, currentMode, systemFullscreenEntry,
                captionMaximizesToFullscreen())) {
            maximizeCaptionFullscreen(taskId);
            return;
        }
        // Desktop does not window this entry, so the chrome follows a fullscreen application.
        endCaptionWindowing(taskId);
        if (!shouldForgetManagedFullscreenState(
                previousMode,
                currentMode,
                state != null && state.isFullscreenTransition(),
                state != null && state.isAppRequestedFullscreen())) {
            return;
        }
        // A native restore bypasses MagicDesk's restore callback. Forget its
        // old fullscreen ownership before classifying the next transition.
        if (state != null) {
            state.clearFullscreenRestoreBounds();
            state.setAppRequestedFullscreen(false);
        }
    }

    private void finishObservedAppFullscreenRestore(
            final DesktopTaskRuntimeState state) {
        if (state == null) {
            return;
        }
        state.clearFullscreenRestoreBounds();
        state.setAppRequestedFullscreen(false);
        // A restore command still owns its acknowledgement, including a queued snap.
        if (state.isFullscreenEntryTransition()) finishObservedTransition(state, false,
                "fullscreen entry was overtaken by restore");
    }

    /**
     * Legacy WMShell captions have a single maximize button, which makes a freeform window
     * fullscreen and removes the caption that could restore it. A system entry is one
     * MagicDesk did not make: no fullscreen plane owned the task before it.
     */
    static boolean isCaptionMaximize(final int previousMode, final int currentMode,
            final boolean systemFullscreenEntry, final boolean captionMaximizesToFullscreen) {
        return systemFullscreenEntry && captionMaximizesToFullscreen
                && previousMode == WINDOWING_MODE_FREEFORM
                && currentMode == WINDOWING_MODE_FULLSCREEN;
    }

    static boolean captionMaximizesToFullscreen() {
        return captionMaximizesToFullscreen(DesktopSetupStatus.current().audit());
    }

    /** {@link #captionMaximizesToFullscreen()} by a setup audit, or false without one. */
    static boolean captionMaximizesToFullscreen(final DeviceSetupManager.Audit audit) {
        return audit != null && audit.desktopShell.mode() == FrameworkDesktopShellApi.Mode.BASIC;
    }

    /**
     * Whether a maximized window drops Android's caption, Desktop's title strip hosting its
     * controls instead, or null while the strip cannot say. Only the legacy WMShell caption is
     * known to leave a MULTI_WINDOW task undecorated, on a display whose default is fullscreen,
     * and firmware window scaling belongs to freeform residency.
     */
    Boolean captionlessWindows() {
        return captionlessWindows(mRuntimeState.hostsWindowControls());
    }

    /** {@link #captionlessWindows()} for a strip that does or does not host window controls. */
    static Boolean captionlessWindows(final Boolean hostsWindowControls) {
        if (!captionMaximizesToFullscreen() || FrameworkWindowGeometry.adapted()) {
            return Boolean.FALSE;
        }
        return hostsWindowControls;
    }

    private void maximizeCaptionFullscreen(final int taskId) {
        final int displayId = mRuntimeState.displayId();
        TaskRepository.load(displayId, snapshot -> mHandler.post(() -> {
            // Session start and close move tasks between modes themselves.
            if (!mRuntimeState.isRunning()
                    || mRuntimeState.displayId() != displayId
                    || DesktopOperations.isSessionTransitionInProgress()) {
                endCaptionWindowing(taskId);
                return;
            }
            final TaskRepository.Snapshot workspace =
                    MagicDeskRuntime.selectDesktopTaskSnapshot(displayId, snapshot);
            final TaskRepository.TaskEntry task = workspace.available
                    ? findTask(workspace.tasks, taskId) : null;
            if (task != null) {
                windowCaptionFullscreen(task);
            } else {
                endCaptionWindowing(taskId);
            }
        }));
    }

    /**
     * Follows a legacy caption's maximize from its fullscreen entry to Desktop's windowing. The
     * window turns fullscreen before the shell observer adopts it at the transition barrier, and
     * Desktop returns it to a window only after that mode event. Meanwhile the shell chrome treats
     * it as the window it remains rather than concealing the taskbar for a fullscreen application.
     * Runs on each snapshot before the chrome follows that snapshot.
     */
    void observeCaptionFullscreenEntries(final List<TaskRepository.TaskEntry> tasks) {
        final Map<Integer, String> modes = new HashMap<>();
        final Set<Integer> windowing = new HashSet<>();
        final Set<Integer> captionless = new HashSet<>();
        final boolean captionMaximizes = captionMaximizesToFullscreen();
        final boolean sessionTransition = DesktopOperations.isSessionTransitionInProgress();
        for (final TaskRepository.TaskEntry task : tasks) {
            if (task == null || task.displayId != mRuntimeState.displayId()) {
                continue;
            }
            modes.put(task.taskId, task.windowingMode);
            if (task.isCaptionlessWindow()) {
                captionless.add(task.taskId);
            }
            // An entry lasts while its window is fullscreen: windowing itself records
            // fullscreen restore bounds and runs MagicDesk transitions for the task.
            if (task.isFullscreen() && (mCaptionWindowing.contains(task.taskId)
                    || (captionMaximizes && awaitsCaptionWindowing(
                            mObservedWindowingModes.get(task.taskId), task,
                            mTaskStates.find(task.taskId), sessionTransition)))) {
                windowing.add(task.taskId);
            }
        }
        mObservedWindowingModes = modes;
        mCaptionlessWindows = Set.copyOf(captionless);
        publishCaptionWindowing(windowing);
    }

    /**
     * Whether Desktop will window a task that became fullscreen since the previous snapshot, as
     * {@link #windowCaptionFullscreen} does once its system entry is confirmed.
     */
    static boolean awaitsCaptionWindowing(final String previousMode,
            final TaskRepository.TaskEntry task, final DesktopTaskRuntimeState state,
            final boolean sessionTransition) {
        return "freeform".equals(previousMode) && task.isFullscreen() && !sessionTransition
                && DesktopManagedTaskPolicy.isControllableApplicationTask(task)
                // The shell observer reports no mode events for these tasks.
                && !task.hasCrossPackageTopActivity()
                && (state == null || (!state.isFullscreenTransition()
                        && !state.isAppRequestedFullscreen()
                        && state.fullscreenRestoreBounds() == null
                        && !state.layoutOwnership().isOwned()));
    }

    /** Fullscreen windows Desktop is returning to the work area or their restore bounds. */
    Set<Integer> captionWindowingTasks() {
        return mCaptionWindowing;
    }

    /**
     * Tasks the chrome shows as windows although Android does not report them freeform: Desktop's
     * captionless windows, and the fullscreen windows of {@link #captionWindowingTasks}.
     */
    Set<Integer> windowingTasks() {
        if (mCaptionlessWindows.isEmpty()) {
            return mCaptionWindowing;
        }
        if (mCaptionWindowing.isEmpty()) {
            return mCaptionlessWindows;
        }
        final Set<Integer> windows = new HashSet<>(mCaptionWindowing);
        windows.addAll(mCaptionlessWindows);
        return Set.copyOf(windows);
    }

    private void publishCaptionWindowing(final Set<Integer> windowing) {
        if (windowing.equals(mCaptionWindowing)) {
            return;
        }
        for (final Integer taskId : mCaptionWindowing) {
            if (!windowing.contains(taskId)) {
                final Runnable expiry = mCaptionWindowingExpiries.remove(taskId);
                if (expiry != null) {
                    mHandler.removeCallbacks(expiry);
                }
            }
        }
        for (final Integer taskId : windowing) {
            if (mCaptionWindowing.contains(taskId)) {
                continue;
            }
            final Runnable expiry = () -> {
                if (mCaptionWindowingExpiries.remove(taskId) != null) {
                    endCaptionWindowing(taskId);
                }
            };
            mCaptionWindowingExpiries.put(taskId, expiry);
            // EVENT_WAIT: the shell observer's mode event, published after WM's bounded
            // animation barrier, and the windowing it starts; expiry treats the window as the
            // fullscreen application it is.
            mHandler.postDelayed(expiry, CAPTION_WINDOWING_BOUND_MILLIS);
        }
        mCaptionWindowing = Set.copyOf(windowing);
    }

    /**
     * Desktop windows the entry from here on. The snapshot that follows its mode event is read
     * after this transition begins, so it cannot be the one to recognize the entry.
     */
    private void beginCaptionWindowing(final int taskId) {
        if (mCaptionWindowing.contains(taskId)) {
            return;
        }
        final Set<Integer> windowing = new HashSet<>(mCaptionWindowing);
        windowing.add(taskId);
        publishCaptionWindowing(windowing);
    }

    /** Ends a caption entry Desktop will not window; the chrome then follows the snapshot. */
    private void endCaptionWindowing(final int taskId) {
        if (!mCaptionWindowing.contains(taskId)) {
            return;
        }
        final Set<Integer> windowing = new HashSet<>(mCaptionWindowing);
        windowing.remove(taskId);
        publishCaptionWindowing(windowing);
        mRuntimeState.scheduleRefresh();
    }

    /**
     * On the Desktop a caption's maximize fills the work area, keeping the caption and the
     * taskbar. The caption cannot tell a window filling the work area from any other, so
     * maximizing it again restores the window, as Desktop maximize does elsewhere.
     */
    void windowCaptionFullscreen(final TaskRepository.TaskEntry task) {
        final DesktopTaskRuntimeState state = mTaskStates.state(task.taskId);
        if (!task.isFullscreen()
                || !DesktopManagedTaskPolicy.isControllableApplicationTask(task)
                || state.isFullscreenTransition()
                || state.isAppRequestedFullscreen()
                || state.fullscreenRestoreBounds() != null
                || state.layoutOwnership().isOwned()) {
            endCaptionWindowing(task.taskId);
            return;
        }
        beginCaptionWindowing(task.taskId);
        final Rect workArea = mNativeWindowBounds.getTaskbarMaximizedBounds();
        final Rect before = state.observedFreeformBounds();
        state.setManualImmersiveOverride(true);
        if (before != null && WindowMaximization.observe(before, workArea)
                == io.github.mekhontsev.magicdesk.hosted.HostedMaximization.BOTH) {
            final Rect restore = state.windowRestoreBounds();
            state.clearWindowRestoreBounds();
            if (restore != null) {
                state.setFullscreenRestoreBounds(restore);
            }
            restoreFullscreenTask(task, true);
        } else {
            mNativeWindowBounds.rememberRestoreBounds(task.taskId, before);
            // A failed exit leaves the window fullscreen; Win+Down still returns it here.
            state.setFullscreenRestoreBounds(state.windowRestoreBounds());
            snapFullscreenTask(task, workArea);
        }
        if (!state.isFullscreenTransition()) {
            // No transition started, so the window stays a fullscreen application.
            endCaptionWindowing(task.taskId);
        }
    }

    static boolean shouldForgetManagedFullscreenState(
            final int previousMode,
            final int currentMode,
            final boolean transitionPending,
            final boolean appRequested) {
        return previousMode == WINDOWING_MODE_FULLSCREEN
                && currentMode == WINDOWING_MODE_FREEFORM
                && !transitionPending
                && !appRequested;
    }

    static RestoreShortcutAction classifyRestoreShortcut(
            final boolean fullscreen,
            final boolean hasWindowRestoreBounds) {
        if (fullscreen) {
            return RestoreShortcutAction.RESTORE_FULLSCREEN;
        }
        return hasWindowRestoreBounds
                ? RestoreShortcutAction.RESTORE_WINDOW_BOUNDS
                : RestoreShortcutAction.DEMOTE;
    }

    void applyAction(
            final TaskRepository.TaskEntry task,
            final DesktopWindowAction action) {
        if (!DesktopManagedTaskPolicy.acceptsWindowAction(task, action)) return;
        switch (action) {
            case FULLSCREEN:
                makeFullscreen(task, false);
                break;
            case RESTORE:
                applyRestoreShortcut(task);
                break;
            case SNAP_LEFT:
                snap(task, true, 0);
                break;
            case SNAP_RIGHT:
                snap(task, false, 0);
                break;
            case SNAP_TOP_LEFT:
                snap(task, true, -1);
                break;
            case SNAP_TOP_RIGHT:
                snap(task, false, -1);
                break;
            case SNAP_BOTTOM_LEFT:
                snap(task, true, 1);
                break;
            case SNAP_BOTTOM_RIGHT:
                snap(task, false, 1);
                break;
            case CLOSE:
                close(task);
                break;
            case MAXIMIZE:
                arrange(task, mNativeWindowBounds.getTaskbarMaximizedBounds());
                break;
            case UNMAXIMIZE:
                if (task.isDesktopWindow()) {
                    mNativeWindowBounds.rememberRestoreBounds(task);
                    applyRestoreShortcut(task);
                }
                break;
            case EXPAND:
                final DesktopWindowAction step = expandStep(task.isDesktopWindow(),
                        WindowMaximization.observe(task.bounds,
                                mNativeWindowBounds.getTaskbarMaximizedBounds()));
                if (step != null) applyAction(task, step);
                break;
        }
    }

    /**
     * The next step up from a window's current state, or null at the top: a window fills the work
     * area first; only a window already filling it becomes fullscreen. Restore walks back down.
     */
    static DesktopWindowAction expandStep(final boolean window,
            final io.github.mekhontsev.magicdesk.hosted.HostedMaximization maximization) {
        if (!window) return null;
        return maximization == io.github.mekhontsev.magicdesk.hosted.HostedMaximization.BOTH
                ? DesktopWindowAction.FULLSCREEN : DesktopWindowAction.MAXIMIZE;
    }

    void makeTaskFullscreen(
            final TaskRepository.TaskEntry task,
            final TaskRepository.ActionCallback completion) {
        makeFullscreen(task, false, completion);
    }

    void handleImmersiveRequest(
            final int taskId,
            final boolean requestingImmersive,
            final boolean initialSample,
            final boolean foreground) {
        if (!initialSample && foreground) {
            DesktopWindowTransitionProvenance.noteApplicationRequest(
                    taskId, requestingImmersive);
        }
        final DesktopTaskRuntimeState state = mTaskStates.state(taskId);
        if (shouldIgnoreBackgroundImmersiveExit(
                requestingImmersive, initialSample, foreground)) {
            // Losing input focus temporarily exposes system bars. Do not retain
            // that sample as an application-requested fullscreen exit. TaskInfo
            // focus is unreliable for organizer children, so the shell observer
            // reports the actual focused input window.
            state.clearImmersiveRequested();
            DesktopWindowTransitionProvenance.noteImmersiveObservation(taskId,
                    requestingImmersive, initialSample, foreground, "ignored-background-exit", state);
            return;
        }
        final Boolean previous =
                state.updateImmersiveObservation(
                        requestingImmersive, foreground);
        final boolean windowedTransitionRequest = requestingImmersive
                && state.isWindowedTransition();
        if (windowedTransitionRequest) {
            // Relayout can hide system bars without a new user fullscreen action.
            // Retain that sample, but do not let it undo the geometry command.
            state.setManualImmersiveOverride(true);
        }
        if (initialSample) {
            // The shell launch returns once the task exists, before a cold
            // client publishes its initial insets state. The same bounded
            // startup protection covers a replacement client after a resize.
            state.observeStartupWindowedInitialSample(
                    requestingImmersive,
                    SystemClock.uptimeMillis(),
                    STARTUP_IMMERSIVE_SETTLE_MILLIS);
            DesktopWindowTransitionProvenance.noteImmersiveObservation(taskId,
                    requestingImmersive, initialSample, foreground, "initial-sample", state);
            if (shouldReconcileInitialImmersiveSample(
                    previous,
                    requestingImmersive,
                    state.isAppRequestedFullscreen())) {
                mRuntimeState.scheduleRefresh();
            }
            return;
        }
        final boolean newImmersiveRequest = isNewImmersiveRequest(
                previous, requestingImmersive, initialSample);
        final boolean startupWindowedRequest = newImmersiveRequest
                && state.consumeStartupWindowed(
                        SystemClock.uptimeMillis());
        if (!windowedTransitionRequest && shouldClearManualImmersiveOverride(
                newImmersiveRequest, startupWindowedRequest)) {
            state.setManualImmersiveOverride(false);
        } else if (startupWindowedRequest) {
            Log.i(TAG, "kept startup task windowed task=" + taskId);
        }
        DesktopWindowTransitionProvenance.noteImmersiveObservation(taskId,
                requestingImmersive, initialSample, foreground,
                windowedTransitionRequest ? "kept-windowed-transition"
                        : startupWindowedRequest ? "kept-startup-windowed" : "reconcile", state);
        mRuntimeState.scheduleRefresh();
    }

    void observeRequestedOrientation(
            final int taskId,
            final int requestedOrientation) {
        mTaskStates.state(taskId)
                .setRequestedOrientation(requestedOrientation);
        mRuntimeState.scheduleRefresh();
    }

    static boolean shouldIgnoreBackgroundImmersiveExit(
            final boolean requestingImmersive,
            final boolean initialSample,
            final boolean foreground) {
        return !requestingImmersive && !initialSample && !foreground;
    }

    void noteManualFreeformTransition(final int taskId) {
        if (taskId >= 0) {
            mTaskStates.state(taskId)
                    .setManualImmersiveOverride(true);
        }
    }

    void beginExplicitWindowedLaunch(final int taskId) {
        if (taskId < 0) {
            return;
        }
        final DesktopTaskRuntimeState state = mTaskStates.state(taskId);
        state.setManualImmersiveOverride(true);
        state.setStartupWindowed(true);
        Log.i(TAG, "protecting startup windowed task=" + taskId);
    }

    static boolean isNewImmersiveRequest(
            final Boolean previous,
            final boolean requestingImmersive,
            final boolean initialSample) {
        return !initialSample
                && requestingImmersive
                && Boolean.FALSE.equals(previous);
    }

    static boolean shouldReconcileInitialImmersiveSample(
            final Boolean previous,
            final boolean requestingImmersive,
            final boolean appRequestedFullscreen) {
        // A display reconfiguration resets the shell monitor's client sample,
        // but not this task's runtime state. Reconcile an already-observed
        // request once the task is visible again without treating a new
        // process's first immersive state as a fresh request.
        return appRequestedFullscreen
                || (requestingImmersive && Boolean.TRUE.equals(previous));
    }

    static boolean shouldClearManualImmersiveOverride(
            final boolean newImmersiveRequest,
            final boolean startupWindowedRequest) {
        return !startupWindowedRequest
                && newImmersiveRequest;
    }

    void forgetTaskState(final int taskId) {
        mHostedImmersiveVersions.remove(taskId);
        endCaptionWindowing(taskId);
        final DesktopTaskRuntimeState state = mTaskStates.find(taskId);
        mTaskStates.forget(taskId);
        if (state != null) finishObservedTransition(state, false, "desktop task was removed");
    }

    void cancelPendingTransitions(final String reason) {
        mHostedImmersiveVersions.clear();
        publishCaptionWindowing(Set.of());
        mCaptionlessWindows = Set.of();
        mObservedWindowingModes = Map.of();
        final Map<DesktopTaskRuntimeState, TaskRepository.ActionCallback> pending =
                new LinkedHashMap<>(mFullscreenCompletions);
        mFullscreenCompletions.clear();
        for (final var entry : pending.entrySet()) {
            try {
                var transition = entry.getKey().fullscreenTransition();
                if (transition != null) transition.finish(false);
                complete(entry.getValue(), false, reason);
            } catch (RuntimeException error) {
                Log.w(TAG, "transition cancellation callback failed", error);
            }
        }
    }

    private void completeFullscreen(
            final DesktopTaskRuntimeState state,
            final TaskRepository.ActionCallback completion,
            final boolean success,
            final String message) {
        if (completion != null && mFullscreenCompletions.remove(state, completion)) {
            complete(completion, success, message);
        }
    }

    private void finishObservedTransition(DesktopTaskRuntimeState state, boolean success, String message) {
        var transition = state.fullscreenTransition();
        if (transition != null) transition.finish(success);
        completeFullscreen(state, mFullscreenCompletions.get(state), success, message);
    }

    void reconcile(
            final List<TaskRepository.TaskEntry> allTasks,
            final List<TaskRepository.TaskEntry> visibleFreeformTasks,
            final boolean focusHandoffPending) {
        reconcileHostedImmersiveRequests(allTasks);
        reconcileImmersiveRequests(
                allTasks, visibleFreeformTasks, focusHandoffPending);
        reconcilePresentation(allTasks);
    }

    /**
     * Keeps each window's presentation matching Desktop's title strip. A window filling the work
     * area drops Android's caption while the strip hosts its controls, and regains it, still
     * maximized, once the strip stops hosting them. A captionless window follows the work area,
     * its restore bounds moving with it. A window that remembered maximized bounds therefore
     * opens captionless.
     */
    private void reconcilePresentation(final List<TaskRepository.TaskEntry> tasks) {
        final Boolean available = captionlessWindows();
        final Rect workArea = mNativeWindowBounds.shellWorkArea();
        if (available == null || workArea == null || !mRuntimeState.isRunning()
                || DesktopOperations.isSessionTransitionInProgress()) {
            return;
        }
        final int displayId = mRuntimeState.displayId();
        for (final TaskRepository.TaskEntry task : tasks) {
            if (task == null || task.displayId != displayId
                    || !task.isBoundedDesktopWindow()
                    || !DesktopManagedTaskPolicy.isControllableApplicationTask(task)) {
                continue;
            }
            final boolean captionless = task.isCaptionlessWindow();
            final Boolean target = presentationTarget(
                    captionless, task.bounds, workArea, available.booleanValue());
            if (target == null) {
                continue;
            }
            final DesktopTaskRuntimeState state = mTaskStates.state(task.taskId);
            if (isGeometryOwned(state)
                    || state.presentationFailed(task.bounds, target.booleanValue())) {
                continue;
            }
            if (captionless) {
                final Rect restore = state.windowRestoreBounds();
                final Rect moved = restore == null ? null
                        : NativeWindowBoundsController.moveIntoWorkArea(
                                restore, task.bounds, workArea);
                if (moved != null) {
                    state.setWindowRestoreBounds(moved);
                }
            }
            // A failure is remembered for these bounds, so reconciliation does not retry it.
            presentWindow(task, workArea, target.booleanValue(), true,
                    "window-presentation-reconciliation", null);
        }
    }

    /**
     * The presentation a window takes on reconciliation, true for captionless, or null when it
     * keeps its own. Only a window filling the work area becomes captionless, and a captionless
     * window always fills it.
     */
    static Boolean presentationTarget(
            final boolean captionless,
            final Rect bounds,
            final Rect workArea,
            final boolean available) {
        if (captionless) {
            if (!available) {
                return Boolean.FALSE;
            }
            return bounds.equals(workArea) ? null : Boolean.TRUE;
        }
        return available && bounds.equals(workArea) ? Boolean.TRUE : null;
    }

    /** Whether a transition, placement or layout owns the window's geometry now. */
    private static boolean isGeometryOwned(final DesktopTaskRuntimeState state) {
        return state.layoutOwnership().isOwned()
                || state.isFullscreenTransition()
                || state.fullscreenRestoreBounds() != null
                || state.isAppRequestedFullscreen()
                || state.hasQueuedPlacement()
                || state.isWindowedTransition()
                || state.pendingSnapBounds() != null;
    }

    private void reconcileHostedImmersiveRequests(List<TaskRepository.TaskEntry> tasks) {
        Set<Integer> live = new HashSet<>();
        for (TaskRepository.TaskEntry task : tasks) {
            BuiltInWindowRegistry.ImmersiveRequest request = BuiltInWindowRegistry.immersiveRequest(task.taskId);
            if (request == null) continue;
            live.add(task.taskId);
            DesktopTaskRuntimeState state = mTaskStates.state(task.taskId);
            Long previous = mHostedImmersiveVersions.put(task.taskId, request.version());
            if (previous == null || previous != request.version()) {
                state.setManualImmersiveOverride(false);
                DesktopWindowTransitionProvenance.noteApplicationRequest(task.taskId, request.requested());
            }
            // Local application intent is authoritative even on API 35 firmware
            // without TaskInfo requested-insets publication. No extra task poll.
            state.updateImmersiveObservation(request.requested(), request.foreground());
            if (previous == null || previous != request.version()) {
                DesktopWindowTransitionProvenance.noteImmersiveObservation(task.taskId,
                        request.requested(), previous == null, request.foreground(), "hosted-request", state);
            }
        }
        for (Integer taskId : mHostedImmersiveVersions.keySet()) {
            if (live.contains(taskId)) continue;
            DesktopTaskRuntimeState state = mTaskStates.find(taskId);
            // An explicit local provider's disappearance withdraws its intent;
            // it is not a synthesized negative framework observation.
            if (state != null) state.updateImmersiveObservation(false, true);
        }
        mHostedImmersiveVersions.keySet().retainAll(live);
    }

    private void close(final TaskRepository.TaskEntry task) {
        if (!task.isFullscreen() && !task.isDesktopWindow()) {
            Log.w(TAG, "native close ignored unsupported task="
                    + task.taskId + " mode=" + task.windowingMode);
            return;
        }
        // Hosted clients may defer closure for a save dialog. The shared close
        // gateway consults them before starting Android removal or focus handoff.
        MagicDeskRuntime.closeTask(task, result -> mHandler.post(() -> {
            if (!result.success) {
                Log.w(TAG, "native close failed task=" + task.taskId
                        + " message=" + result.message);
            }
        }));
    }

    private void snap(
            final TaskRepository.TaskEntry task,
            final boolean left,
            final int row) {
        arrange(task, mNativeWindowBounds.getSnappedBounds(left, row));
    }

    private void arrange(final TaskRepository.TaskEntry task, final Rect targetBounds) {
        final DesktopTaskRuntimeState state = mTaskStates.state(task.taskId);
        if (state.pendingSnapBounds() != null) {
            // The fullscreen exit owns its transaction; apply the latest snap
            // rectangle after that same task has returned to freeform.
            state.setPendingSnapBounds(targetBounds);
            return;
        }
        if (!task.isDesktopWindow()) {
            snapFullscreenTask(task, targetBounds);
            return;
        }
        noteManualFreeformTransition(task.taskId);
        mNativeWindowBounds.rememberRestoreBounds(task);
        placeWindow(task, task.isCaptionlessWindow(), targetBounds, true,
                "native-window-arrangement", null);
    }

    void setMaximized(TaskRepository.TaskEntry task, io.github.mekhontsev.magicdesk.hosted.HostedMaximization maximized, TaskRepository.ActionCallback callback) {
        Rect work = mNativeWindowBounds.getTaskbarMaximizedBounds();
        if (maximized == WindowMaximization.observe(task.bounds, work)) { complete(callback, true, "unchanged"); return; }
        if (mTaskStates.state(task.taskId).pendingSnapBounds() != null) {
            complete(callback, false, "window transition in progress");
            return;
        }
        noteManualFreeformTransition(task.taskId);
        mNativeWindowBounds.rememberRestoreBounds(task);
        Rect restore = mTaskStates.state(task.taskId).windowRestoreBounds();
        Rect target = WindowMaximization.target(maximized, restore, work);
        placeWindow(task, task.isCaptionlessWindow(), target,
                maximized != io.github.mekhontsev.magicdesk.hosted.HostedMaximization.NONE,
                "window-maximization", callback);
    }

    void setWindowBounds(
            final TaskRepository.TaskEntry task,
            final Rect targetBounds,
            final TaskRepository.ActionCallback callback) {
        if (mTaskStates.state(task.taskId).pendingSnapBounds() != null) {
            complete(callback, false, "window transition in progress");
            return;
        }
        noteManualFreeformTransition(task.taskId);
        placeWindow(task, task.isCaptionlessWindow(), targetBounds, false,
                "window-bounds", callback);
    }

    /**
     * Places a desktop window. A window filling the work area drops Android's caption while the
     * title strip hosts its controls; anywhere else it is a freeform window. Freeform bounds
     * change on the layout path, which keeps a window's presentation; changing presentation is a
     * transition. {@code captionless} is the window's presentation now, which a snapshot read
     * before an earlier transition completed may not show yet.
     */
    private void placeWindow(
            final TaskRepository.TaskEntry task,
            final boolean captionless,
            final Rect target,
            final boolean preservesRestoreBounds,
            final String origin,
            final TaskRepository.ActionCallback callback) {
        final boolean targetCaptionless = presentsCaptionless(captionless, target);
        if (!captionless && !targetCaptionless) {
            mNativeWindowBounds.requestBounds(task, target, preservesRestoreBounds, callback);
            return;
        }
        if (captionless && targetCaptionless && target.equals(task.bounds)) {
            complete(callback, true, "unchanged");
            return;
        }
        presentWindow(task, target, targetCaptionless, preservesRestoreBounds, origin, callback);
    }

    /**
     * Whether a window placed at {@code target} is captionless. While the strip cannot say, a
     * window keeps its presentation rather than flickering a caption in and out.
     */
    boolean presentsCaptionless(final boolean captionless, final Rect target) {
        if (!target.equals(mNativeWindowBounds.getTaskbarMaximizedBounds())) {
            return false;
        }
        final Boolean available = captionlessWindows();
        return available == null ? captionless : available.booleanValue();
    }

    /**
     * Changes how a window is presented, freeform or captionless, together with its bounds. It
     * keeps its place in the stack, so a background or minimized window stays where it is. The
     * transition owns the window until it completes; the latest arrangement requested meanwhile
     * follows it.
     */
    private void presentWindow(
            final TaskRepository.TaskEntry task,
            final Rect target,
            final boolean captionless,
            final boolean preservesRestoreBounds,
            final String origin,
            final TaskRepository.ActionCallback callback) {
        final int taskId = task.taskId;
        final DesktopTaskRuntimeState state = mTaskStates.state(taskId);
        final Rect arrangement = state.arrangedWindowBounds();
        final DesktopTaskRuntimeState.BoundsTransition transition =
                state.beginBoundsTransition(target, preservesRestoreBounds);
        if (preservesRestoreBounds) {
            state.setArrangedWindowBounds(target);
        }
        state.setPendingSnapBounds(target);
        state.clearPresentationFailure();
        final Rect workAreaBounds = mNativeWindowBounds.getTaskbarMaximizedBounds();
        submitRequired(task, () -> windowRequest(taskId, target, captionless, densityFor(task), origin),
                result -> mHandler.post(() -> {
            state.finishBoundsCommand(transition);
            if (!mTaskStates.isCurrent(taskId, state)) {
                complete(callback, false, "desktop task was removed");
                return;
            }
            final Rect latest = state.pendingSnapBounds();
            state.setPendingSnapBounds(null);
            if (!result.success) {
                state.clearBoundsTransition(transition);
                state.setArrangedWindowBounds(arrangement);
                state.notePresentationFailure(task.bounds, captionless);
                Log.w(TAG, "window presentation failed task=" + taskId
                        + " captionless=" + captionless + " message=" + result.message);
                CompatibilityDiagnostics.record("WINDOW-CAPTIONLESS-001",
                        "Window presentation change failed",
                        "task=" + taskId + " captionless=" + captionless + ": "
                                + result.message);
                complete(callback, false, result.message);
                mRuntimeState.scheduleRefresh();
                return;
            }
            if (captionless) {
                // No freeform bounds event confirms a captionless window.
                state.clearBoundsTransition(transition);
                rememberWindowed(task, target, workAreaBounds);
            }
            complete(callback, true, result.message);
            if (latest != null && !latest.equals(target)) {
                placeWindow(task, captionless, latest, true, origin, null);
            }
            mRuntimeState.scheduleRefresh();
        }));
    }

    void observeFreeformGeometry(FrameworkTaskSnapshot previous, FrameworkTaskSnapshot task) {
        if (mRuntimeState.isRunning() && task.displayId == mRuntimeState.displayId()) {
            // Published in order with mode changes; a caption maximize replaces these bounds.
            mTaskStates.state(task.taskId).observeFreeformBounds(task.bounds);
        }
        if (!FrameworkWindowGeometry.adapted()
                || !PlatformDrivers.current().windowing().hasNativeScaleCommit()
                || !mRuntimeState.isRunning() || task.displayId != mRuntimeState.displayId()
                || !NativeWindowScaleCorrection.candidate(previous, task)) return;
        DesktopTaskRuntimeState state = mTaskStates.state(task.taskId);
        if (state.layoutOwnership().isOwned() || state.isFullscreenTransition()
                || state.isWindowedTransition() || state.boundsTransition() != null) return;
        // This event owns one request, not a retained size constraint. A later native
        // change or explicit placement invalidates its captured geometry in the executor.
        DesktopTaskRuntimeState.BoundsTransition command = state.beginBoundsTransition(task.bounds, false);
        state.setManualImmersiveOverride(true);
        TaskRepository.normalizeTaskScale(task, previous.windowScale,
                () -> mTaskStates.isCurrent(task.taskId, state) && state.isBoundsCommand(command)
                        && !state.isFullscreenTransition(),
                result -> mHandler.post(() -> {
                    state.finishBoundsCommand(command);
                    state.clearBoundsTransition(command);
                    if (!mTaskStates.isCurrent(task.taskId, state)) return;
                    if (!result.success) {
                        CompatibilityDiagnostics.record("WINDOW-SCALE-001", "Native window resize failed",
                                "task=" + task.taskId + ": " + result.message);
                    }
                    Log.i(TAG, "native scale correction task=" + task.taskId
                            + " success=" + result.success + " result=" + result.message);
                    mRuntimeState.scheduleRefresh();
                }));
    }

    private void snapFullscreenTask(
            final TaskRepository.TaskEntry task,
            final Rect targetBounds) {
        final int taskId = task.taskId;
        final DesktopTaskRuntimeState state = mTaskStates.state(taskId);
        final var transition = state.beginFullscreenRestoreTransition();
        if (transition == null) {
            return;
        }
        final RestoreGeometry geometry = prepareRestore(state, transition);
        if (geometry == null) return;
        state.setManualImmersiveOverride(true);
        state.setPendingSnapBounds(targetBounds);
        final boolean captionless = presentsCaptionless(false, targetBounds);
        final TaskRepository.ActionCallback callback =
                result -> mHandler.post(() -> {
                    if (!mTaskStates.isCurrent(taskId, state) || !transition.finish(result.success)) {
                        return;
                    }
                    final Rect latestBounds = state.pendingSnapBounds();
                    state.setPendingSnapBounds(null);
                    if (!result.success) {
                        Log.w(TAG,
                                "fullscreen snap failed task="
                                        + task.taskId
                                        + " message=" + result.message);
                        // The window stays fullscreen, and the chrome follows it.
                        endCaptionWindowing(taskId);
                        return;
                    }
                    if (state.windowRestoreBounds() == null) {
                        state.setWindowRestoreBounds(geometry.target());
                    }
                    state.setArrangedWindowBounds(targetBounds);
                    state.clearFullscreenRestoreBounds();
                    state.setAppRequestedFullscreen(false);
                    rememberWindowed(task, targetBounds, geometry.workArea());
                    if (latestBounds != null && !latestBounds.equals(targetBounds)) {
                        placeWindow(task, captionless, latestBounds, true,
                                "native-window-snap-shortcut", null);
                    }
                    mRuntimeState.focusTask(taskId);
                    mRuntimeState.scheduleRefresh();
                });
        submitRequired(task, () -> windowRequest(
                taskId, targetBounds, captionless, densityFor(task),
                "native-window-snap-shortcut"), callback);
    }

    private void applyRestoreShortcut(
            final TaskRepository.TaskEntry task) {
        final DesktopTaskRuntimeState state =
                mTaskStates.find(task.taskId);
        final Rect savedBounds = state == null
                ? null : state.windowRestoreBounds();
        switch (classifyRestoreShortcut(
                task.isFullscreen(), savedBounds != null)) {
            case RESTORE_FULLSCREEN:
                mTaskStates.state(task.taskId)
                        .setManualImmersiveOverride(true);
                restoreFullscreenTask(task, true);
                break;
            case RESTORE_WINDOW_BOUNDS:
                setWindowBounds(task, savedBounds, null);
                break;
            case DEMOTE:
                mRuntimeState.demoteTask(task.taskId);
                break;
            default:
                throw new IllegalStateException("unknown restore action");
        }
    }

    private void makeFullscreen(
            final TaskRepository.TaskEntry task,
            final boolean appRequested) {
        makeFullscreen(task, appRequested, null);
    }

    private void makeFullscreen(
            final TaskRepository.TaskEntry task,
            final boolean appRequested,
            final TaskRepository.ActionCallback completion) {
        final int taskId = task.taskId;
        final DesktopTaskRuntimeState state = mTaskStates.state(taskId);
        final var transition = state.beginFullscreenTransition();
        if (transition == null) {
            complete(
                    completion,
                    false,
                    "task transition already active");
            return;
        }
        final int displayId = mRuntimeState.displayId();
        state.setFullscreenRestoreBounds(task.bounds);
        final Long hostedVersion = mHostedImmersiveVersions.get(taskId);
        if (appRequested) {
            state.setAppRequestedFullscreen(true);
        }
        transition.workspace = mDisplayTaskState.beginFullscreenTransition(task.taskId);
        final TaskRepository.ActionCallback pendingCompletion = result ->
                complete(completion, result.success, result.message);
        mFullscreenCompletions.put(state, pendingCompletion);
        final TaskRepository.ActionCallback callback =
                result -> mHandler.post(() -> {
                    if (mFullscreenCompletions.get(state) != pendingCompletion) {
                        return;
                    }
                    if (!mTaskStates.isCurrent(taskId, state)
                            || !mRuntimeState.isRunning()
                            || mRuntimeState.displayId() != displayId) {
                        transition.finish(false);
                        completeFullscreen(state, pendingCompletion,
                                false, "desktop task transition was cancelled");
                        return;
                    }
                    if (!result.success) {
                        transition.finish(false);
                        state.clearFullscreenRestoreBounds();
                        if (appRequested) {
                            state.setAppRequestedFullscreen(false);
                            if (hostedVersion != null) {
                                state.setManualImmersiveOverride(true);
                                BuiltInWindowRegistry.rejectImmersive(taskId, hostedVersion);
                            }
                        }
                        Log.w(TAG,
                                "fullscreen shortcut failed task="
                                        + task.taskId
                                        + " message=" + result.message);
                        completeFullscreen(state, pendingCompletion,
                                false, result.message);
                        return;
                    }
                    if (appRequested) {
                        // Submission is asynchronous. A task snapshot confirms
                        // when WindowManager has applied the transition.
                        mRuntimeState.scheduleRefresh();
                        completeFullscreen(state, pendingCompletion,
                                true, result.message);
                        return;
                    }
                    transition.finish(true);
                    if (BuiltInDesktopAppCatalog.remembersWindowState(task)) {
                        AppWindowStateStore.rememberMode(
                                mAppProfile.windowReference(task),
                                AppWindowState.Mode.FULLSCREEN);
                    }
                    completeFullscreen(state, pendingCompletion,
                            true, result.message);
                });
        submitRequired(task, () -> {
            final int density = densityFor(task);
            if (!appRequested) rememberWindowed(task, task.bounds, mNativeWindowBounds.getTaskbarMaximizedBounds());
            mNativeWindowBounds.clearForFullscreen(task.taskId);
            return appRequested
                ? DesktopWindowTransitionRequest.enterAppFullscreen(
                        displayId,
                        taskId,
                        task.bounds,
                        density,
                        "application-immersive-reconciliation")
                : DesktopWindowTransitionRequest.enterFullscreen(
                        displayId,
                        taskId,
                        density,
                        "native-window-fullscreen-shortcut");
        }, callback);
    }

    private void restoreFullscreenTask(
            final TaskRepository.TaskEntry task,
            final boolean userRequested) {
        final int taskId = task.taskId;
        final DesktopTaskRuntimeState state = mTaskStates.state(taskId);
        final var transition = state.beginFullscreenRestoreTransition();
        if (transition == null) {
            return;
        }
        final RestoreGeometry geometry = prepareRestore(state, transition);
        if (geometry == null) return;
        final TaskRepository.ActionCallback callback =
                result -> mHandler.post(() -> finishFullscreenRestore(
                        task,
                        state,
                        transition,
                        geometry.target(),
                        geometry.workArea(),
                        userRequested,
                        result.success,
                        result.message));
        submitRequired(task, () -> windowRequest(
                taskId, geometry.target(), presentsCaptionless(false, geometry.target()),
                densityFor(task),
                userRequested
                        ? "native-window-restore-shortcut"
                        : "application-immersive-reconciliation"), callback);
    }

    /** A window at {@code bounds}: captionless, which fills the work area, or freeform. */
    private DesktopWindowTransitionRequest windowRequest(
            final int taskId,
            final Rect bounds,
            final boolean captionless,
            final int densityDpi,
            final String origin) {
        final int displayId = mRuntimeState.displayId();
        return captionless
                ? DesktopWindowTransitionRequest.maximizeCaptionless(
                        displayId, taskId, bounds, densityDpi, origin)
                : DesktopWindowTransitionRequest.restoreFreeform(
                        displayId, taskId, bounds, densityDpi, origin);
    }

    private int densityFor(final TaskRepository.TaskEntry task) {
        return DesktopTaskPresentationPolicy.resolveDensityDpi(
                mAppProfile.application(task), mRuntimeState.displayId());
    }

    private record RestoreGeometry(Rect target, Rect workArea) {}

    private RestoreGeometry prepareRestore(DesktopTaskRuntimeState state,
            DesktopTaskRuntimeState.FullscreenTransition transition) {
        try {
            final Rect saved = state.fullscreenRestoreBounds();
            return new RestoreGeometry(saved != null ? saved
                    : FloatingWindowController.getDefaultWindowBounds(mRuntimeState.displayId()),
                    mNativeWindowBounds.getTaskbarMaximizedBounds());
        } catch (IOException | RuntimeException e) {
            transition.finish(false);
            Log.w(TAG, "cannot resolve fullscreen restore geometry", e);
            return null;
        }
    }

    private boolean submit(
            final DesktopWindowTransitionRequest request,
            final TaskRepository.ActionCallback callback) {
        DesktopWindowTransitionProvenance.noteMagicDeskCommand(request);
        boolean accepted = false;
        try {
            accepted = mGateway.submit(request, callback);
            return accepted;
        } finally {
            if (!accepted) DesktopWindowTransitionProvenance.rejectCommand(request.taskId);
            DesktopWindowTransitionDiagnostics.recordSubmission(request, accepted);
        }
    }

    private void submitRequired(
            final TaskRepository.TaskEntry task,
            final java.util.function.Supplier<DesktopWindowTransitionRequest> prepare,
            final TaskRepository.ActionCallback callback) {
        String failure = "desktop transition gateway unavailable";
        try {
            final DesktopWindowTransitionRequest request = prepare.get();
            DesktopWindowTransitionProvenance.noteDecision(task, request);
            if (submit(request, callback)) return;
        } catch (RuntimeException e) {
            failure = "desktop transition failed: " + e;
            Log.w(TAG, "could not submit window transition for task=" + task.taskId, e);
        }
        callback.onComplete(new TaskRepository.ActionResult(false, failure));
    }

    private static void complete(
            final TaskRepository.ActionCallback callback,
            final boolean success,
            final String message) {
        if (callback != null) {
            callback.onComplete(new TaskRepository.ActionResult(
                    success, message == null ? "" : message));
        }
    }

    private void finishFullscreenRestore(
            final TaskRepository.TaskEntry task,
            final DesktopTaskRuntimeState state,
            final DesktopTaskRuntimeState.FullscreenTransition transition,
            final Rect targetBounds,
            final Rect workAreaBounds,
            final boolean userRequested,
            final boolean success,
            final String message) {
        if (!mTaskStates.isCurrent(task.taskId, state) || !transition.finish(success)) {
            return;
        }
        if (!success) {
            Log.w(TAG, "fullscreen restore failed task=" + task.taskId
                    + " message=" + message);
            // The window stays fullscreen, and the chrome follows it.
            endCaptionWindowing(task.taskId);
            return;
        }
        state.clearFullscreenRestoreBounds();
        state.setAppRequestedFullscreen(false);
        if (userRequested) {
            rememberWindowed(task, targetBounds, workAreaBounds);
        }
        mRuntimeState.focusTask(task.taskId);
        mRuntimeState.scheduleRefresh();
    }

    void reconcileImmersiveRequests(
            final List<TaskRepository.TaskEntry> allTasks,
            final List<TaskRepository.TaskEntry> visibleFreeformTasks,
            final boolean focusHandoffPending) {
        for (final DesktopTaskRuntimeState state : mTaskStates.snapshot()) {
            if (!state.isAppRequestedFullscreen() && !state.isFullscreenTransition()) continue;
            final TaskRepository.TaskEntry task = findTask(allTasks, state.taskId());
            if (task == null) {
                if (state.isAppRequestedFullscreen()) forgetTaskState(state.taskId());
                continue;
            }
            if (!task.isDesktopWindow() && !task.isFullscreen()) {
                // The snapshot cannot confirm our placement. Leave Android's mode untouched.
                state.setAppRequestedFullscreen(false);
                state.clearFullscreenRestoreBounds();
                state.setPendingSnapBounds(null);
                state.setManualImmersiveOverride(true);
                finishObservedTransition(state, false, "task left desktop windowing modes");
                continue;
            }
            if (!state.isAppRequestedFullscreen()) continue;
            if (task.isFullscreen() && state.isFullscreenEntryTransition()) {
                finishObservedTransition(state, true, "fullscreen observed");
            }
            if (state.immersiveRequested() == null || state.isImmersiveRequested()) continue;
            if (hasFixedRequestedOrientation(
                    state.requestedOrientation())) {
                // Insets and orientation callbacks are independent. Keep the
                // foreground exit pending until the activity releases its fixed
                // orientation; a renewed immersive=true sample cancels it.
                continue;
            }
            if (focusHandoffPending) {
                // Background immersive exits are filtered when the state
                // monitor reports the actual focused input window. Do not use
                // TaskInfo.active here: organizer children can remain falsely
                // inactive even after input focus has returned to them.
                state.clearImmersiveRequested();
                continue;
            }
            if (state.isFullscreenTransition()) {
                if (state.isFullscreenRestoreTransition()) {
                    continue;
                }
                if (!task.isDesktopWindow()) {
                    continue;
                }
                // The application can enter and leave fullscreen between two
                // observer samples. Its freeform state proves that the entry
                // transition was overtaken; complete that state before
                // starting the canonical restore below.
                finishObservedTransition(state, false, "fullscreen entry was overtaken by restore");
            }
            // An activity orientation change can make firmware restore the
            // task mode before WMShell restores its caption and desktop
            // surface. Do not skip the canonical transaction merely because
            // the observed task is already nominally freeform.
            restoreFullscreenTask(task, false);
        }

        if (visibleFreeformTasks.isEmpty()) {
            return;
        }
        final TaskRepository.TaskEntry topTask =
                visibleFreeformTasks.get(0);
        final DesktopTaskRuntimeState topState =
                mTaskStates.find(topTask.taskId);
        if (shouldEnterAppFullscreen(topState)) {
            makeFullscreen(topTask, true);
        }
    }

    static boolean shouldEnterAppFullscreen(
            final DesktopTaskRuntimeState state) {
        return state != null
                && state.isImmersiveRequested()
                && state.isImmersiveRequestForeground()
                && !state.isAppRequestedFullscreen()
                && !state.hasManualImmersiveOverride()
                && !state.isWindowedTransition()
                && !state.isFullscreenTransition();
    }

    static boolean hasFixedRequestedOrientation(
            final int requestedOrientation) {
        return isLandscapeRequest(requestedOrientation)
                || isPortraitRequest(requestedOrientation);
    }

    private static boolean isLandscapeRequest(final int orientation) {
        return orientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                || orientation
                        == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                || orientation
                        == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
                || orientation
                        == ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE;
    }

    private static boolean isPortraitRequest(final int orientation) {
        return orientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                || orientation
                        == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                || orientation
                        == ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
                || orientation
                        == ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT;
    }

    private void rememberWindowed(
            final TaskRepository.TaskEntry task,
            final Rect bounds,
            final Rect workAreaBounds) {
        // Async transition callbacks can outlive their display session. Use the
        // geometry captured when the transition began, not a later context.
        if (!BuiltInDesktopAppCatalog.remembersWindowState(task)) {
            return;
        }
        final RelativeWindowBounds relative = RelativeWindowBounds.from(
                mTaskStates.state(task.taskId).persistentWindowBounds(bounds), workAreaBounds);
        if (relative != null) {
            AppWindowStateStore.rememberWindowed(
                    mAppProfile.windowReference(task), relative);
        }
    }

    private static TaskRepository.TaskEntry findTask(
            final List<TaskRepository.TaskEntry> tasks,
            final int taskId) {
        for (final TaskRepository.TaskEntry task : tasks) {
            if (task.taskId == taskId) {
                return task;
            }
        }
        return null;
    }
}
