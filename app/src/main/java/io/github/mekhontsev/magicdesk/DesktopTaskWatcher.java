package io.github.mekhontsev.magicdesk;

import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.UserHandle;
import android.os.Handler;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;
import android.view.Display;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

final class DesktopTaskWatcher {
    interface Listener {
        long currentDesktopRun(); // Zero when the workspace controller is stopped.
        boolean isActive(int generation);
        void onReady(int generation);
        void onChanged(int generation);
        void onImmersiveRequest(int generation, int taskId,
                boolean requesting, boolean initialSample,
                boolean foreground);
        void onTaskRequestedOrientationChanged(
                int generation, int taskId, int requestedOrientation);
        void onTaskGone(int generation, int taskId);
        void onWindowingModeChanged(
                int generation,
                int taskId,
                int previousMode,
                int currentMode,
                int previousCaptionSourceId,
                boolean backgroundAppFullscreenReleased,
                boolean systemFullscreenEntry);
        void onFreeformBoundsChanged(
                int generation,
                FrameworkTaskSnapshot previous, FrameworkTaskSnapshot task);
        void onInputFocusRefreshRequired(
                int generation, int focusedTaskId);
        void onTaskFocusChanged(
                int generation, int taskId, int displayId, boolean focused);
        void onDesktopTaskOwnershipChanged(
                int generation, int displayId, int[] taskIds);
        void onSystemDialogVisibilityChanged(
                int generation, int displayId, boolean visible);
        void onSystemShadeVisibilityChanged(
                int generation, int displayId, boolean visible);
        void onDisconnected(int generation);
    }

    private static final String TAG = "MagicDeskTasks";

    private final Handler mHandler;
    private final Listener mListener;
    private final ExecutorService mExecutor =
            Executors.newSingleThreadExecutor();
    private final LatestOperationSerializer mConfigurationOperations =
            new LatestOperationSerializer();
    private final Map<Long, TaskRepository.ActionCallback> mWorkspaceCallbacks =
            new HashMap<>();

    private long mNextWorkspaceSequence;
    private long mLifecycleGeneration;
    private ShellTaskObserverHandle mHandle;
    private TaskObserverCallback mCallback;
    private boolean mDestroyed;
    private CompletableFuture<Void> mDrain = CompletableFuture.completedFuture(null);

    DesktopTaskWatcher(final Handler handler, final Listener listener) {
        mHandler = handler;
        mListener = listener;
    }

    void start(final int displayId, final int generation) {
        synchronized (this) {
            if (mDestroyed) {
                throw new IllegalStateException("task watcher is destroyed");
            }
            final long lifecycleGeneration = ++mLifecycleGeneration;
            mExecutor.execute(() -> open(displayId, generation, lifecycleGeneration));
            mDrain = null;
        }
    }

    CompletableFuture<Void> stop() {
        return detachObserver(false);
    }

    CompletableFuture<Void> destroy() {
        return detachObserver(true);
    }

    private CompletableFuture<Void> detachObserver(final boolean terminal) {
        final List<TaskRepository.ActionCallback> callbacks;
        final CompletableFuture<Void> notified;
        final CompletableFuture<Void> drained;
        synchronized (this) {
            if (terminal) mDestroyed = true;
            if (mDrain != null) {
                if (terminal) mExecutor.shutdown();
                return mDrain;
            }
            mLifecycleGeneration++;
            mConfigurationOperations.invalidate();
            callbacks = drainPendingWorkspaceCallbacksLocked();
            final ShellTaskObserverHandle handle = detachHandleLocked();
            // Queue the release behind any in-flight open before a cancellation callback can reenter.
            final var closed = CompletableFuture.runAsync(() -> {
                if (handle != null) handle.close();
            }, mExecutor);
            notified = new CompletableFuture<>();
            drained = mDrain = CompletableFuture.allOf(closed, notified);
            if (terminal) mExecutor.shutdown();
        }
        try {
            completeActionCallbacks(callbacks, false, "task observer stopped");
            notified.complete(null);
        } catch (RuntimeException | Error failure) {
            notified.completeExceptionally(failure);
        }
        return drained;
    }

    boolean configure(
            final int displayId,
            final Rect displayBounds,
            final Rect workAreaBounds,
            final int desktopHostTaskId,
            final boolean protectExternalTasks,
            final WindowFraming windowFraming) {
        final ShellTaskObserverHandle handle;
        final LatestOperationSerializer.Ticket ticket;
        synchronized (this) {
            handle = mHandle;
            if (handle == null) {
                return false;
            }
            ticket = mConfigurationOperations.supersede();
        }
        final Rect requestedDisplayBounds = new Rect(displayBounds);
        final Rect requestedWorkAreaBounds = new Rect(workAreaBounds);
        final DesktopCompatibilityPolicy compatibility = DesktopCompatibilitySettings.current();
        final boolean homeRole = DesktopHomeRoleLease.usesHomeRole(displayId);
        try {
            // A transition can hold the shell topology lock while awaiting a
            // frame from this process. Configuration must never block its UI.
            mExecutor.execute(() -> {
                try {
                    mConfigurationOperations.executeIfCurrent(ticket, () -> {
                        handle.configure(displayId, requestedDisplayBounds,
                                requestedWorkAreaBounds, desktopHostTaskId, homeRole, compatibility,
                                windowFraming);
                        handle.setExternalTaskMigrationProtection(protectExternalTasks);
                    });
                } catch (IOException | RuntimeException error) {
                    Log.w(TAG, "failed to configure task observer", error);
                    recordFailure(
                            "TASK-OBSERVER-CONFIGURE-001",
                            "Could not configure desktop task monitoring",
                            "display=" + displayId,
                            error);
                }
            });
            return true;
        } catch (RejectedExecutionException error) {
            Log.w(TAG, "task observer configuration executor stopped", error);
            return false;
        }
    }

    void configureDesktopHomeDelegate(final int displayId, final int taskId,
            final IBinder activityToken, final TaskRepository.ActionCallback callback) {
        submitChromePreparation("configure HOME delegate", callback, handle -> {
            boolean auxiliary = handle.configureDesktopHomeDelegate(displayId, taskId, activityToken);
            return new TaskRepository.ActionResult(auxiliary,
                    auxiliary ? "HOME delegate configured" : "Primary launcher surface");
        });
    }

    void configureDesktopActivityInput(
            final int displayId,
            final IBinder activityToken) {
        final CommandTarget target = commandTarget();
        if (target == null || activityToken == null) {
            return;
        }
        TaskCommandQueue.execute(() -> {
            if (!isCurrent(target)) return;
            try {
                target.handle.configureDesktopActivityInput(
                        displayId, activityToken);
            } catch (IOException error) {
                Log.w(TAG, "failed to configure desktop activity input", error);
            }
        });
    }

    void setDesktopChromeFocusable(final int displayId, final int taskId,
            final boolean focusable, final TaskRepository.ActionCallback callback) {
        // Enqueue before the panel's caller can submit an application launch.
        submitChromePreparation("update chrome focus", callback, handle -> {
            handle.setDesktopChromeFocusable(displayId, taskId, focusable);
            return new TaskRepository.ActionResult(true, "chrome focus updated");
        });
    }

    void prepareDesktopChromeHost(
            final int displayId,
            final boolean requireTrustedOverlay,
            final TaskRepository.ActionCallback callback) {
        submitChromePreparation("prepare chrome host", callback, handle -> {
            int taskId = handle.prepareDesktopChromeHost(displayId, requireTrustedOverlay);
            return new TaskRepository.ActionResult(true, "task=" + taskId);
        });
    }

    private interface ChromePreparation {
        TaskRepository.ActionResult apply(ShellTaskObserverHandle handle) throws IOException;
    }

    private void submitChromePreparation(String operation, TaskRepository.ActionCallback callback,
            ChromePreparation preparation) {
        final CommandTarget target = commandTarget();
        if (target == null) {
            postMutationResult(callback, false, "task observer is unavailable");
            return;
        }
        TaskCommandQueue.execute(() -> {
            if (!isCurrent(target)) {
                postMutationResult(callback, false, "task observer changed");
                return;
            }
            try {
                TaskRepository.ActionResult result = preparation.apply(target.handle);
                postCommandResult(target, callback, result);
            } catch (IOException | RuntimeException error) {
                Log.w(TAG, "failed to " + operation, error);
                postMutationResult(callback, false, ShellAccess.usefulMessage(error));
            }
        });
    }

    void clearConfiguration(final int expectedDisplayId) {
        if (expectedDisplayId < 0) {
            return;
        }
        final ShellTaskObserverHandle handle;
        final LatestOperationSerializer.Ticket ticket;
        synchronized (this) {
            handle = mHandle;
            if (handle == null) {
                return;
            }
            ticket = mConfigurationOperations.supersede();
        }
        try {
            handle.phoneTouchpad.reset();
        } catch (IOException error) {
            Log.w(TAG, "failed to release phone touchpad on stop", error);
        }
        try {
            mExecutor.execute(() -> {
                try {
                    mConfigurationOperations.executeIfCurrent(ticket, () ->
                            handle.clearConfiguration(expectedDisplayId));
                } catch (IOException error) {
                    Log.w(TAG,
                            "failed to clear task observer configuration",
                            error);
                }
            });
        } catch (RejectedExecutionException error) {
            Log.w(TAG, "task observer cleanup executor stopped", error);
        }
    }

    int launchWindowedTask(
            final int displayId,
            final Intent intent,
            final Rect bounds,
            final int densityDpi,
            final boolean captionless) throws IOException {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null || intent == null) {
            throw new IOException("desktop task observer is unavailable");
        }
        return handle.launchWindowedTask(
                displayId,
                intent,
                bounds,
                densityDpi,
                captionless);
    }

    int launchFullscreenTask(
            final int displayId,
            final Intent intent,
            final int densityDpi) throws IOException {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null || intent == null) {
            throw new IOException("desktop task observer is unavailable");
        }
        return handle.launchFullscreenTask(
                displayId, intent, densityDpi);
    }

    boolean attachWindowedTask(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi,
            final boolean captionless) throws IOException {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null) {
            throw new IOException("desktop task observer is unavailable");
        }
        return handle.beginWindowedTask(
                displayId, taskId, bounds, densityDpi, captionless);
    }

    String transferWindowedTask(
            final int displayId,
            final int taskId,
            final int sourceDisplayId,
            final Rect bounds,
            final DesktopTransitionSurfaceProbe.Reference surfaceReference,
            final int densityDpi,
            final boolean captionless) throws IOException {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null) {
            throw new IOException("desktop task observer is unavailable");
        }
        return handle.transferWindowedTask(displayId, taskId, sourceDisplayId, bounds,
                densityDpi, captionless, surfaceReference);
    }

    boolean attachFullscreenTask(
            final int displayId,
            final int taskId,
            final int densityDpi) throws IOException {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null) {
            throw new IOException("desktop task observer is unavailable");
        }
        return handle.beginFullscreenTask(
                displayId, taskId, densityDpi);
    }

    int launchAppShortcut(
            final int displayId,
            final String packageName,
            final String shortcutId,
            final UserHandle user,
            final int windowingMode,
            final Rect bounds,
            final int densityDpi,
            final int existingTaskId) throws IOException {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null) {
            throw new IOException("desktop task observer is unavailable");
        }
        return handle.launchAppShortcut(
                displayId,
                packageName,
                shortcutId,
                user,
                windowingMode,
                bounds,
                densityDpi,
                existingTaskId);
    }

    int launchPendingActivity(
            final int displayId,
            final AppLaunchTarget target,
            final PendingIntent pendingIntent,
            final int windowingMode,
            final Rect bounds,
            final int densityDpi,
            final int existingTaskId) throws IOException {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null || pendingIntent == null) {
            throw new IOException("desktop task observer is unavailable");
        }
        return handle.launchPendingActivity(
                displayId,
                target,
                pendingIntent,
                windowingMode,
                bounds,
                densityDpi,
                existingTaskId);
    }

    void launchTaskAction(
            final int displayId,
            final int taskId,
            final Intent intent) throws IOException {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null || intent == null) {
            throw new IOException("desktop task observer is unavailable");
        }
        handle.launchTaskAction(
                displayId,
                taskId,
                intent);
    }

    void sendWorkspaceCommand(
            final DesktopWorkspaceCommand command,
            final TaskRepository.ActionCallback callback) {
        final CommandTarget target;
        final long sequence;
        synchronized (this) {
            target = commandTarget();
            if (target == null) {
                sequence = -1L;
            } else {
                sequence = ++mNextWorkspaceSequence;
                if (callback != null) {
                    mWorkspaceCallbacks.put(Long.valueOf(sequence), callback);
                }
            }
        }
        if (target == null) {
            completeActionCallback(
                    callback, false, "task observer unavailable");
            return;
        }
        try {
            mExecutor.execute(() -> {
                if (!isCurrent(target)) {
                    // Detach may already have delivered this cancellation.
                    final TaskRepository.ActionCallback stale;
                    synchronized (this) { stale = mWorkspaceCallbacks.remove(sequence); }
                    postMutationResult(stale, false, "desktop task runtime changed");
                    return;
                }
                try {
                    target.handle.executeWorkspaceCommand(sequence, command);
                } catch (IOException error) {
                    failWorkspaceCommand(sequence, command, error);
                }
            });
        } catch (RejectedExecutionException error) {
            failWorkspaceCommand(sequence, command, error);
        }
    }

    void notifyInputFocusRefreshComplete(final int taskId) {
        final CommandTarget target = commandTarget();
        if (target == null || taskId < 0) {
            return;
        }
        // Workspace submission occupies the observer command executor until
        // shell-side convergence completes. Send the frame acknowledgement on
        // the independent task queue so the convergence barrier can wake.
        TaskCommandQueue.execute(() -> {
            if (!isCurrent(target)) return;
            try {
                target.handle.notifyInputFocusRefreshComplete(taskId);
            } catch (IOException error) {
                Log.w(TAG, "failed to acknowledge input focus relayout", error);
            }
        });
    }

    private void failWorkspaceCommand(
            final long sequence,
            final DesktopWorkspaceCommand command,
            final Exception error) {
        final TaskRepository.ActionCallback failedCallback;
        synchronized (this) {
            failedCallback = mWorkspaceCallbacks.remove(
                    Long.valueOf(sequence));
        }
        postMutationResult(
                failedCallback, false, "workspace command failed");
        Log.w(TAG, "failed to execute workspace command", error);
        recordFailure(
                "TASK-OBSERVER-FOCUS-001",
                "Could not execute the requested workspace command",
                command == null ? "missing command" : command.toString(),
                error);
    }

    boolean restoreFullscreenTask(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi,
            final TaskRepository.ActionCallback callback) {
        final Rect requestedBounds = bounds == null ? null : new Rect(bounds);
        return submitTaskMutation(
                "restore fullscreen task",
                taskId,
                handle -> handle.restoreFullscreenTask(
                        displayId,
                        taskId,
                        requestedBounds,
                        densityDpi),
                callback);
    }

    /**
     * Frames a Desktop window with its configured title bar and border at window bounds, or
     * moves and resizes a framed one there.
     */
    boolean frameDesktopWindow(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final TaskRepository.ActionCallback callback) {
        final Rect requestedBounds = bounds == null ? null : new Rect(bounds);
        return submitTaskMutation(
                "frame desktop window",
                taskId,
                handle -> handle.frameDesktopWindow(displayId, taskId, requestedBounds),
                callback);
    }

    /** Returns a framed Desktop window to a freeform window at its window bounds. */
    boolean unframeDesktopWindow(
            final int displayId,
            final int taskId,
            final TaskRepository.ActionCallback callback) {
        return submitTaskMutation(
                "unframe desktop window",
                taskId,
                handle -> handle.unframeDesktopWindow(displayId, taskId),
                callback);
    }

    boolean maximizeCaptionlessTask(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi,
            final TaskRepository.ActionCallback callback) {
        final Rect requestedBounds = bounds == null ? null : new Rect(bounds);
        return submitTaskMutation(
                "maximize captionless task",
                taskId,
                handle -> handle.maximizeCaptionlessTask(
                        displayId,
                        taskId,
                        requestedBounds,
                        densityDpi),
                callback);
    }

    boolean concealFullscreenTaskPlanes(
            final int displayId,
            final TaskRepository.ActionCallback callback) {
        return submitTaskMutation(
                "conceal fullscreen planes",
                -1,
                handle -> handle.concealFullscreenTaskPlanes(displayId),
                callback);
    }

    boolean beginAppFullscreenTask(
            final int displayId,
            final int taskId,
            final Rect restoreBounds,
            final int densityDpi,
            final TaskRepository.ActionCallback callback) {
        final Rect requestedRestoreBounds = restoreBounds == null
                ? null : new Rect(restoreBounds);
        return submitTaskMutation(
                "begin app fullscreen task",
                taskId,
                handle -> handle.beginAppFullscreenTask(
                        displayId,
                        taskId,
                        requestedRestoreBounds,
                        densityDpi),
                callback);
    }

    boolean beginFullscreenTask(
            final int displayId,
            final int taskId,
            final int densityDpi,
            final TaskRepository.ActionCallback callback) {
        return submitTaskMutation(
                "begin fullscreen task",
                taskId,
                handle -> handle.beginFullscreenTask(
                        displayId, taskId, densityDpi),
                callback);
    }

    boolean setDesktopTaskDensity(
            final int displayId,
            final int[] taskIds,
            final int densityDpi,
            final TaskRepository.ActionCallback callback) {
        return submitTaskMutation(
                "set desktop task density",
                -1,
                handle -> handle.setDesktopTaskDensity(
                        displayId, taskIds, densityDpi),
                callback);
    }

    boolean protectExplicitFullscreenTask(
            final int displayId,
            final int taskId) {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null) {
            return false;
        }
        try {
            return handle.protectExplicitFullscreenTask(displayId, taskId);
        } catch (IOException error) {
            Log.w(TAG, "failed to protect explicit fullscreen task="
                    + taskId, error);
            return false;
        }
    }

    boolean closeDesktopTask(
            final int displayId,
            final int taskId,
            final int focusTaskId,
            final TaskRepository.ActionCallback callback) {
        return submitTaskMutation(
                "close desktop task",
                taskId,
                handle -> handle.closeDesktopTask(
                        displayId, taskId, focusTaskId),
                callback);
    }

    private boolean submitTaskMutation(
            final String operation,
            final int taskId,
            final TaskMutation mutation,
            final TaskRepository.ActionCallback callback) {
        final CommandTarget target = commandTarget();
        if (target == null) return false;
        try {
            mExecutor.execute(() -> {
                if (!isCurrent(target)) {
                    postMutationResult(callback, false, "task observer changed");
                    return;
                }
                boolean success = false;
                String message = operation + " rejected";
                try {
                    success = mutation.apply(target.handle);
                    if (success) {
                        message = operation + " completed";
                    }
                } catch (IOException error) {
                    message = ShellAccess.usefulMessage(error);
                    Log.w(TAG, "failed to " + operation
                            + " task=" + taskId, error);
                }
                if (callback != null) postCommandResult(target, callback,
                        new TaskRepository.ActionResult(success, message));
            });
            return true;
        } catch (RejectedExecutionException error) {
            Log.w(TAG, "task observer mutation executor stopped", error);
            return false;
        }
    }

    private void postMutationResult(
            final TaskRepository.ActionCallback callback,
            final boolean success,
            final String message) {
        if (callback == null) return;
        mHandler.post(() -> completeActionCallback(
                callback, success, message));
    }

    private interface TaskMutation {
        boolean apply(ShellTaskObserverHandle handle) throws IOException;
    }

    boolean startSelfTestTaskStackGuard(
            final int displayId,
            final int hostTaskId,
            final String stage) {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null) {
            return false;
        }
        try {
            handle.startSelfTestTaskStackGuard(
                    displayId, hostTaskId, stage);
            return true;
        } catch (IOException error) {
            Log.w(TAG, "failed to start self-test task-stack guard", error);
            return false;
        }
    }

    void setSelfTestTaskStackGuardStage(final String stage) {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null) {
            return;
        }
        try {
            handle.setSelfTestTaskStackGuardStage(stage);
        } catch (IOException error) {
            Log.w(TAG, "failed to update self-test task-stack stage", error);
        }
    }

    SelfTestTaskStackReport stopSelfTestTaskStackGuard() {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null) {
            return SelfTestTaskStackReport.unavailable(
                    "task observer unavailable");
        }
        try {
            return handle.stopSelfTestTaskStackGuard();
        } catch (IOException error) {
            Log.w(TAG, "failed to stop self-test task-stack guard", error);
            return SelfTestTaskStackReport.unavailable(
                    ShellAccess.usefulMessage(error));
        }
    }

    TaskWindowSnapshot inspectTaskWindow(
            final int displayId,
            final int taskId) {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null) {
            return null;
        }
        try {
            return handle.inspectTaskWindow(displayId, taskId);
        } catch (IOException error) {
            Log.w(TAG, "failed to inspect task window=" + taskId, error);
            return null;
        }
    }

    java.io.Closeable preservePhoneTouchpad() {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null || handle.isClosed()) return null;
        try {
            return handle.phoneTouchpad.acquire();
        } catch (IOException error) {
            Log.w(TAG, "failed to preserve phone touchpad", error);
            return null;
        }
    }

    void syncPhoneTouchpadRequest() {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null) return;
        try {
            handle.phoneTouchpad.refresh();
        } catch (IOException error) {
            Log.w(TAG, "failed to update phone touchpad request", error);
        }
    }

    boolean disableExternalTaskMigrationProtection() {
        final ShellTaskObserverHandle handle;
        final LatestOperationSerializer.Ticket ticket;
        synchronized (this) {
            handle = mHandle;
            if (handle == null) {
                return true;
            }
            ticket = mConfigurationOperations.supersede();
        }
        try {
            // Called by the background session-close owner before parking.
            // Cancel queued configurations and finish any already running one
            // before releasing protection; none may re-enable it afterward.
            return mConfigurationOperations.executeIfCurrent(ticket, () ->
                    handle.setExternalTaskMigrationProtection(false));
        } catch (IOException error) {
            Log.w(TAG, "failed to disable external task migration protection", error);
            return false;
        }
    }

    boolean refreshTaskCaption(
            final int displayId,
            final int taskId,
            final int sourceId) {
        final ShellTaskObserverHandle handle = currentHandle();
        if (handle == null) {
            return false;
        }
        try {
            handle.refreshTaskCaption(displayId, taskId, sourceId);
            return true;
        } catch (IOException error) {
            Log.w(TAG, "failed to refresh native fullscreen caption", error);
            recordFailure(
                    "TASK-CAPTION-REFRESH-001",
                    "Could not clear a stale fullscreen caption inset",
                    "display=" + displayId + " task=" + taskId,
                    error);
            return false;
        }
    }

    private void open(
            final int displayId,
            final int generation,
            final long lifecycleGeneration) {
        final TaskObserverCallback callback =
                new TaskObserverCallback(this, generation);
        final ActivityLaunchCallback activityLauncher =
                new ActivityLaunchCallback(this, generation);
        ShellTaskObserverHandle handle = null;
        try {
            handle = ShellAccess.openTaskObserver(
                    displayId,
                    callback,
                    activityLauncher,
                    () -> observerDisconnected(generation, callback));
            if (handle.isClosed()) {
                throw new IOException("task observer disconnected during startup");
            }
            final boolean active = mListener.isActive(generation);
            final boolean installed;
            final boolean destroyed;
            synchronized (this) {
                destroyed = mDestroyed;
                installed = !destroyed
                        && lifecycleGeneration == mLifecycleGeneration
                        && active
                        && !handle.isClosed();
                if (installed) {
                    mHandle = handle;
                    mCallback = callback;
                }
            }
            if (!installed) {
                if (!destroyed && active) {
                    throw new IOException(
                            "task observer disconnected during startup");
                }
                handle.close();
                return;
            }
            postIfActive(generation, () -> mListener.onReady(generation));
        } catch (IOException error) {
            if (handle != null) {
                handle.close();
            }
            if (mListener.isActive(generation)) {
                Log.w(TAG, "task observer failed", error);
                recordFailure(
                        "TASK-OBSERVER-START-001",
                        "Desktop task monitoring could not start",
                        "shell=" + ShellAccess.statusLabel(),
                        error);
                postDisconnected(generation);
            }
        }
    }

    private void observerDisconnected(
            final int generation,
            final TaskObserverCallback callback) {
        synchronized (this) {
            if (mCallback != callback) {
                return;
            }
            mConfigurationOperations.invalidate();
            mHandle = null;
            mCallback = null;
        }
        postDisconnected(generation);
    }

    private void postDisconnected(final int generation) {
        mHandler.post(() -> {
            if (!mListener.isActive(generation)) {
                return;
            }
            try {
                failPendingWorkspaceCallbacks("task observer disconnected");
            } catch (RuntimeException error) {
                Log.w(TAG, "workspace cancellation callback failed", error);
            } finally {
                if (mListener.isActive(generation)) mListener.onDisconnected(generation);
            }
        });
    }

    private synchronized ShellTaskObserverHandle currentHandle() {
        return mHandle;
    }

    private record CommandTarget(ShellTaskObserverHandle handle, long observerGeneration, long desktopRun) {}

    private synchronized CommandTarget commandTarget() {
        long run = mListener.currentDesktopRun();
        return mDestroyed || run == 0 || mHandle == null ? null
                : new CommandTarget(mHandle, mLifecycleGeneration, run);
    }

    private synchronized boolean isCurrent(CommandTarget target) {
        return !mDestroyed && target.handle == mHandle && target.observerGeneration == mLifecycleGeneration
                && target.desktopRun == mListener.currentDesktopRun();
    }

    private void postCommandResult(CommandTarget target,
            TaskRepository.ActionCallback callback, TaskRepository.ActionResult result) {
        if (callback != null) mHandler.post(() -> {
            if (isCurrent(target)) callback.onComplete(result);
            else completeActionCallback(callback, false, "desktop task runtime changed");
        });
    }

    private ShellTaskObserverHandle detachHandleLocked() {
        final ShellTaskObserverHandle handle = mHandle;
        mHandle = null;
        mCallback = null;
        return handle;
    }

    private void onTasksChanged(final int generation) {
        postIfActive(generation, () -> mListener.onChanged(generation));
    }

    private void onImmersiveRequest(
            final int generation,
            final int taskId,
            final boolean requesting,
            final boolean initialSample,
            final boolean foreground) {
        postIfActive(generation, () -> mListener.onImmersiveRequest(
                generation,
                taskId,
                requesting,
                initialSample,
                foreground));
    }

    private void onTaskRequestedOrientationChanged(
            final int generation,
            final int taskId,
            final int requestedOrientation) {
        postIfActive(generation, () ->
                mListener.onTaskRequestedOrientationChanged(
                        generation, taskId, requestedOrientation));
    }

    private void onTaskGone(
            final int generation,
            final int taskId) {
        postIfActive(generation, () ->
                mListener.onTaskGone(generation, taskId));
    }

    private void onWindowingModeChanged(
            final int generation,
            final int taskId,
            final int previousMode,
            final int currentMode,
            final int previousCaptionSourceId,
            final boolean backgroundAppFullscreenReleased,
            final boolean systemFullscreenEntry) {
        postIfActive(generation, () ->
                mListener.onWindowingModeChanged(
                        generation,
                        taskId,
                        previousMode,
                        currentMode,
                        previousCaptionSourceId,
                        backgroundAppFullscreenReleased,
                        systemFullscreenEntry));
    }

    private void onFreeformBoundsChanged(
            final int generation, final FrameworkTaskSnapshot previous, final FrameworkTaskSnapshot task) {
        postIfActive(generation, () -> mListener.onFreeformBoundsChanged(generation, previous, task));
    }

    private void onWorkspaceCommandResult(
            final int generation,
            final long sequence,
            final boolean success,
            final int taskCount,
            final String error) {
        postIfActive(generation, () -> {
            final TaskRepository.ActionCallback callback;
            synchronized (DesktopTaskWatcher.this) {
                callback = mWorkspaceCallbacks.remove(Long.valueOf(sequence));
            }
            final String message;
            if (success) {
                message = "workspace command applied to "
                        + taskCount + " tasks";
            } else if (error == null || error.isEmpty()) {
                message = "workspace command failed";
            } else {
                message = error;
            }
            completeActionCallback(callback, success, message);
        });
    }

    private void onInputFocusRefreshRequired(
            final int generation,
            final int focusedTaskId) {
        postIfActive(generation, () ->
                mListener.onInputFocusRefreshRequired(
                        generation, focusedTaskId));
    }

    private void onTaskFocusChanged(
            final int generation,
            final int taskId,
            final int displayId,
            final boolean focused) {
        postIfActive(generation, () ->
                mListener.onTaskFocusChanged(
                        generation, taskId, displayId, focused));
    }

    private void onDesktopTaskOwnershipChanged(
            final int generation,
            final int displayId,
            final int[] taskIds) {
        final int[] snapshot = taskIds == null
                ? new int[0] : taskIds.clone();
        postIfActive(generation, () ->
                mListener.onDesktopTaskOwnershipChanged(
                        generation, displayId, snapshot));
    }

    private void onSystemDialogVisibilityChanged(
            final int generation,
            final int displayId,
            final boolean visible) {
        postIfActive(generation, () ->
                mListener.onSystemDialogVisibilityChanged(
                        generation, displayId, visible));
    }

    private void onSystemShadeVisibilityChanged(
            final int generation,
            final int displayId,
            final boolean visible) {
        postIfActive(generation, () ->
                mListener.onSystemShadeVisibilityChanged(
                        generation, displayId, visible));
    }

    private void onPhoneTaskNormalized(
            final int generation,
            final int taskId) {
        if (mListener.isActive(generation)) {
            PhoneTaskNormalizationDiagnostics.noteNormalization(taskId);
        }
    }

    private void onTaskActivityModeCorrected(
            final int generation,
            final int taskId,
            final String activityName,
            final String restoredMode) {
        if (mListener.isActive(generation)) {
            TaskActivityModeDiagnostics.noteCorrection(
                    taskId, activityName, restoredMode);
            DesktopWindowTransitionProvenance.noteActivityHandoff(
                    taskId, restoredMode, activityName);
        }
    }

    private void onDesktopProcessFailure(
            final int generation,
            final DesktopProcessFailureEvent failure) {
        if (failure == null) return;
        postIfActive(generation, () -> {
            DesktopProcessHealthRegistry.record(
                    failure.type, failure.processName, failure.pid,
                    failure.taskId, failure.displayId, failure.reason);
            final String code = DesktopProcessFailure.code(failure.type);
            final String message = DesktopProcessFailure.message(failure.type);
            if (code.isEmpty() || message.isEmpty()) {
                Log.w(TAG, "ignored unknown process failure type=" + failure.type);
                return;
            }
            // Package metadata and disk I/O stay outside the framework callback and UI thread.
            try {
                mExecutor.execute(() -> CompatibilityDiagnostics.recordProcessFailure(failure));
            } catch (RejectedExecutionException error) {
                Log.w(TAG, "process failure arrived after observer shutdown", error);
            }
            try {
                DesktopAutomationEventJournal.record(
                        "process",
                        failure.type == DesktopProcessFailure.ANR ? "anr" : "crash",
                        false,
                        failure.processName,
                        failure.summary());
            } catch (org.json.JSONException ignored) {
                DesktopAutomationEventJournal.record(
                        "process",
                        failure.type == DesktopProcessFailure.ANR ? "anr" : "crash",
                        false,
                        failure.processName);
            }
        });
    }

    private void onObserverError(
            final int generation,
            final String error) {
        if (mListener.isActive(generation)) {
            Log.w(TAG, "task observer: " + error);
            recordFailure(
                    "TASK-OBSERVER-RUNTIME-001",
                    "Desktop task monitoring reported an error",
                    "error=" + error,
                    null);
        }
    }

    private static void recordFailure(
            final String code,
            final String message,
            final String detail,
            final Throwable error) {
        CompatibilityDiagnostics.record(code, message, detail, error);
    }

    private void postIfActive(
            final int generation,
            final Runnable action) {
        mHandler.post(() -> {
            if (mListener.isActive(generation)) {
                action.run();
            }
        });
    }

    private void failPendingWorkspaceCallbacks(final String message) {
        final List<TaskRepository.ActionCallback> callbacks;
        synchronized (this) {
            callbacks = drainPendingWorkspaceCallbacksLocked();
        }
        completeActionCallbacks(callbacks, false, message);
    }

    private List<TaskRepository.ActionCallback>
            drainPendingWorkspaceCallbacksLocked() {
        if (mWorkspaceCallbacks.isEmpty()) {
            return Collections.emptyList();
        }
        final List<TaskRepository.ActionCallback> callbacks =
                new ArrayList<>(mWorkspaceCallbacks.values());
        mWorkspaceCallbacks.clear();
        return callbacks;
    }

    private static void completeActionCallbacks(
            final List<TaskRepository.ActionCallback> callbacks,
            final boolean success,
            final String message) {
        ResourceCleanup.all(callbacks, callback -> completeActionCallback(callback, success, message), null);
    }

    private static void completeActionCallback(
            final TaskRepository.ActionCallback callback,
            final boolean success,
            final String message) {
        if (callback != null) {
            callback.onComplete(
                    new TaskRepository.ActionResult(success, message));
        }
    }

    private static final class TaskObserverCallback
            extends ITaskObserverCallback.Stub {
        private final DesktopTaskWatcher mOwner;
        private final int mGeneration;

        TaskObserverCallback(
                final DesktopTaskWatcher owner,
                final int generation) {
            mOwner = owner;
            mGeneration = generation;
        }

        @Override
        public void onTasksChanged() throws RemoteException {
            mOwner.onTasksChanged(mGeneration);
        }

        @Override
        public void onImmersiveRequest(
                final int taskId,
                final boolean requesting,
                final boolean initialSample,
                final boolean foreground) throws RemoteException {
            mOwner.onImmersiveRequest(
                    mGeneration,
                    taskId,
                    requesting,
                    initialSample,
                    foreground);
        }

        @Override
        public void onTaskRequestedOrientationChanged(
                final int taskId,
                final int requestedOrientation) throws RemoteException {
            mOwner.onTaskRequestedOrientationChanged(
                    mGeneration, taskId, requestedOrientation);
        }

        @Override
        public void onTaskGone(final int taskId) throws RemoteException {
            mOwner.onTaskGone(mGeneration, taskId);
        }

        @Override
        public void onWindowingModeChanged(
                final int taskId,
                final int previousMode,
                final int currentMode,
                final int previousCaptionSourceId,
                final boolean backgroundAppFullscreenReleased,
                final boolean systemFullscreenEntry)
                throws RemoteException {
            mOwner.onWindowingModeChanged(
                    mGeneration,
                    taskId,
                    previousMode,
                    currentMode,
                    previousCaptionSourceId,
                    backgroundAppFullscreenReleased,
                    systemFullscreenEntry);
        }

        @Override
        public void onDesktopWorkspaceCommandResult(
                final long sequence,
                final boolean success,
                final int taskCount,
                final String error) throws RemoteException {
            mOwner.onWorkspaceCommandResult(
                    mGeneration, sequence, success, taskCount, error);
        }

        @Override
        public void onObserverError(final String error)
                throws RemoteException {
            mOwner.onObserverError(mGeneration, error);
        }

        @Override
        public void onFreeformBoundsChanged(final FrameworkTaskSnapshot previous, final FrameworkTaskSnapshot task) {
            mOwner.onFreeformBoundsChanged(mGeneration, previous, task);
        }

        @Override
        public void onInputFocusRefreshRequired(final int focusedTaskId)
                throws RemoteException {
            mOwner.onInputFocusRefreshRequired(
                    mGeneration, focusedTaskId);
        }

        @Override
        public void onTaskFocusChanged(
                final int taskId,
                final int displayId,
                final boolean focused) throws RemoteException {
            mOwner.onTaskFocusChanged(
                    mGeneration, taskId, displayId, focused);
        }

        @Override
        public void onPhoneTaskNormalized(final int taskId)
                throws RemoteException {
            mOwner.onPhoneTaskNormalized(mGeneration, taskId);
        }

        @Override
        public void onTaskActivityModeCorrected(
                final int taskId,
                final String activityName,
                final String restoredMode) throws RemoteException {
            mOwner.onTaskActivityModeCorrected(
                    mGeneration, taskId, activityName, restoredMode);
        }

        @Override
        public void onDesktopProcessFailure(
                final DesktopProcessFailureEvent failure) throws RemoteException {
            mOwner.onDesktopProcessFailure(mGeneration, failure);
        }

        @Override
        public void onDesktopTaskOwnershipChanged(
                final int displayId,
                final int[] taskIds) throws RemoteException {
            mOwner.onDesktopTaskOwnershipChanged(
                    mGeneration, displayId, taskIds);
        }

        @Override
        public void onSystemDialogVisibilityChanged(
                final int displayId,
                final boolean visible) throws RemoteException {
            mOwner.onSystemDialogVisibilityChanged(
                    mGeneration, displayId, visible);
        }

        @Override
        public void onSystemShadeVisibilityChanged(
                final int displayId,
                final boolean visible) throws RemoteException {
            mOwner.onSystemShadeVisibilityChanged(
                    mGeneration, displayId, visible);
        }

    }

    private static final class ActivityLaunchCallback
            extends IActivityLaunchCallback.Stub {
        private final DesktopTaskWatcher mOwner;
        private final int mGeneration;

        ActivityLaunchCallback(
                final DesktopTaskWatcher owner,
                final int generation) {
            mOwner = owner;
            mGeneration = generation;
        }

        @Override
        public void sendPendingIntent(
                final PendingIntent pendingIntent,
                final Bundle launchOptions) throws RemoteException {
            if (pendingIntent == null
                    || !mOwner.mListener.isActive(mGeneration)) {
                throw new RemoteException(
                        "desktop activity launcher is not active");
            }
            if (launchOptions == null) {
                throw new RemoteException("missing activity launch options");
            }
            try {
                pendingIntent.send(
                        MagicDeskApplication.applicationContext(),
                        0,
                        null,
                        null,
                        null,
                        null,
                        launchOptions);
            } catch (PendingIntent.CanceledException | RuntimeException error) {
                final RemoteException remote = new RemoteException(
                        "published shortcut launch failed: "
                                + ShellAccess.usefulMessage(error));
                remote.initCause(error);
                throw remote;
            }
        }

        @Override
        public void presentHomeFromRecents() throws RemoteException {
            final DesktopHomeRoleLease.State lease =
                    DesktopHomeRoleLease.snapshot();
            if (!mOwner.mListener.isActive(mGeneration)
                    || lease == null
                    || !lease.homeRole
                    || lease.phase != DesktopHomeRoleLease.Phase.ACTIVE) {
                throw new IllegalStateException(
                        "desktop HOME activity launcher is not active");
            }
            try {
                final DesktopDisplayTarget phoneTarget =
                        lease.targetForDisplay(Display.DEFAULT_DISPLAY);
                if (phoneTarget != null) {
                    // Navigation reveals existing chrome without launching HOME
                    // or changing application focus and workspace order.
                    if (!DesktopRuntimeBridge.revealPhoneTaskbar()) {
                        throw new IllegalStateException("phone desktop is not ready");
                    }
                    return;
                }
                final Context context =
                        MagicDeskApplication.applicationContext();
                final ActivityOptions options = ActivityOptions.makeBasic();
                options.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
                // Without a phone workspace, primary HOME hosts ordinary Start.
                context.startActivity(
                        new Intent(Intent.ACTION_MAIN)
                                .addCategory(Intent.CATEGORY_HOME)
                                .setPackage(context.getPackageName())
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                                .putExtra(PhoneHomeActivity.EXTRA_SHOW_RECENT, true),
                        options.toBundle());
            } catch (RuntimeException error) {
                throw new IllegalStateException(
                        "HOME presentation from Recents failed: "
                                + ShellAccess.usefulMessage(error), error);
            }
        }

        @Override
        public boolean isPhoneOverviewRoutingActive() {
            return mOwner.mListener.isActive(mGeneration)
                    && DesktopHomeRoleLease
                            .isPhoneOverviewRoutingActive();
        }

        @Override
        public boolean presentPhoneHomeForLauncher(int userId, String componentName) {
            if (!mOwner.mListener.isActive(mGeneration)) return false;
            final DesktopHomeRoleLease.State lease = DesktopHomeRoleLease.navigationLease();
            final DesktopDisplayTarget target = lease == null ? null
                    : lease.phoneHomeForLauncher(userId, componentName);
            return target != null && DesktopSessionController.presentExistingSession(target, lease.policy, null);
        }
    }
}
