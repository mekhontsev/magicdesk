package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Rect;
import android.util.Log;
import android.view.Display;

import java.util.LinkedHashSet;
import java.util.Set;

/** Owns the isolated display area that supplies desktop application-window chrome. */
final class ShellDesktopChromeHost implements AutoCloseable {
    private static final String TAG = "MagicDeskChromeHost";
    private static final int WINDOWING_MODE_MULTI_WINDOW = 6;
    private static final long TASK_REMOVAL_TIMEOUT_MILLIS = 1_000L;
    private static final long TASK_REMOVAL_POLL_MILLIS = 25L;

    private final Object mService;
    private final Context mContext;

    private TaskDisplayAreaHandle mArea;
    private int mDisplayId = Display.INVALID_DISPLAY;
    private int mTaskId = -1;
    private boolean mFocusable;
    private boolean mTrustedOverlay;

    ShellDesktopChromeHost(final Object service, final Context context) {
        mService = service;
        mContext = context;
    }

    synchronized void configure(final int displayId) {
        if (displayId == Display.INVALID_DISPLAY) {
            close();
            return;
        }
        if (mArea != null && mDisplayId == displayId
                && findOwnedTask() != null) {
            return;
        }
        close();
        if (mArea != null || mTaskId >= 0) {
            throw new IllegalStateException(
                    "cannot replace an unremoved desktop chrome host");
        }
        mDisplayId = displayId;
        try {
            mArea = TaskDisplayAreaHandle.createWithSurface(
                    displayId,
                    // ActivityStarter assumes the next sibling of a root Task
                    // is also a Task. Keep chrome outside that sibling list.
                    TaskDisplayAreaHandle.Parent.ROOT,
                    "MagicDesk desktop chrome");
            mTaskId = TaskDisplayAreaLaunchCommand.launchFullscreenTaskBehind(
                    mService,
                    displayId,
                    DesktopChromeActivity.createIntent(displayId),
                    BuildConfig.APPLICATION_ID,
                    mArea.token());
            final Object task = HiddenTaskApi.requireTask(
                    mService, displayId, mTaskId);
            if (!DesktopChromeActivity.isChromeComponent(
                    HiddenTaskApi.getTaskComponent(task))
                    || HiddenTaskApi.getTaskDisplayAreaFeatureId(task)
                            != mArea.featureId()) {
                throw new IllegalStateException(
                        "desktop chrome host resolved outside its display area");
            }
            configureTask(task);
            if (displayId == Display.DEFAULT_DISPLAY) {
                occupyHomeRoot(displayId);
            }
            Log.i(TAG, "created display=" + displayId
                    + " feature=" + mArea.featureId()
                    + " task=" + mTaskId);
        } catch (ReflectiveOperationException | RuntimeException error) {
            close();
            throw new IllegalStateException(
                    "cannot prepare desktop chrome host", error);
        }
    }

    synchronized int prepare(final int displayId, final boolean requireTrustedOverlay) {
        if (displayId != mDisplayId) {
            throw new IllegalStateException(
                    "stale chrome display " + displayId
                            + "; configured=" + mDisplayId);
        }
        Object task = findOwnedTask();
        if (task == null) {
            mTaskId = -1;
            configure(displayId);
            task = findOwnedTask();
        }
        if (task == null) {
            throw new IllegalStateException(
                    "desktop chrome host task is unavailable");
        }
        if (requireTrustedOverlay && !mTrustedOverlay) {
            try {
                ShellWindowTransitionExecutor.prepareSurfaceTransactions();
                FrameworkRuntime.current().surfaceInput().trustOwnedOverlay(
                        mContext, mArea.surfaceLeash());
                // The grant belongs to this owned host's lifetime, not to a Linux client.
                mTrustedOverlay = true;
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Shell surface input is unavailable", error);
            }
        }
        return mTaskId;
    }

    synchronized boolean ownsRoot(final FrameworkTaskSnapshot task)
            throws ReflectiveOperationException {
        if (mArea == null || task.displayId != mDisplayId
                || task.displayAreaFeatureId != mArea.featureId()) {
            return false;
        }
        final FrameworkTaskSnapshot chrome = FrameworkTaskSnapshotSource.findTask(
                mService, mDisplayId, mTaskId);
        if (chrome == null || chrome.rootTaskId < 0
                || chrome.displayAreaFeatureId != mArea.featureId()
                || !DesktopChromeActivity.isChromeComponent(chrome.rootComponent)) {
            throw new IllegalStateException("desktop chrome root is unavailable");
        }
        return task.rootTaskId == chrome.rootTaskId;
    }

    synchronized void setFocusable(final int displayId, final int taskId,
            final boolean focusable) {
        if (displayId != mDisplayId || taskId != mTaskId || mArea == null) {
            throw new IllegalStateException("stale desktop chrome focus request");
        }
        if (mFocusable == focusable) {
            return;
        }
        final Object task = findOwnedTask();
        if (task == null) {
            throw new IllegalStateException("desktop chrome task is unavailable");
        }
        try {
            final FrameworkWindowingApi windowing =
                    FrameworkRuntime.current().windowing();
            final Object transaction = windowing.newTransaction();
            windowing.setFocusable(
                    transaction, HiddenTaskApi.getTaskToken(task), focusable);
            if (!focusable) {
                // A focusability change alone neither clears this area's
                // preferred focused root nor resumes the display's focused
                // task, so the chrome Activity stays the focused application
                // with no focusable window and key dispatch times out.
                // Re-asserting the chrome task's existing top position inside
                // its own area, after it became non-focusable, clears that
                // preference and lets Android resume the exposed application.
                // Application tasks and the area's priority are unchanged.
                windowing.reorder(
                        transaction, HiddenTaskApi.getTaskToken(task), true);
            }
            ShellWindowTransitionExecutor.applyAtomic(
                    mService, windowing.transactionClass(), transaction);
            mFocusable = focusable;
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("cannot update desktop chrome focus", error);
        }
    }

    @Override
    public synchronized void close() {
        final TaskDisplayAreaHandle area = mArea;
        final Set<Integer> taskIds = findOwnedTaskIds();
        try {
            for (final Integer taskId : taskIds) {
                if (!HiddenTaskApi.removeTask(mService, taskId.intValue())) {
                    Log.w(TAG, "could not remove desktop chrome task="
                            + taskId);
                    return;
                }
            }
            final Set<Integer> remaining = taskIds.isEmpty()
                    ? taskIds
                    : BoundedStateAwaiter.awaitFramework(
                            BoundedStateAwaiter.Reason.TASK_REMOVAL,
                            TASK_REMOVAL_TIMEOUT_MILLIS,
                            TASK_REMOVAL_POLL_MILLIS,
                            () -> findExistingTaskIds(taskIds),
                            Set::isEmpty);
            if (!remaining.isEmpty()) {
                Log.w(TAG, "desktop chrome tasks remain=" + remaining);
                return;
            }
            mTaskId = -1;
            if (area == null || area.closeIfEmpty(mService, mDisplayId)) {
                clearState();
            } else {
                Log.w(TAG, "could not remove desktop chrome area feature="
                        + area.featureId());
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not remove desktop chrome host", error);
        }
    }

    private void configureTask(final Object task)
            throws ReflectiveOperationException {
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        final Object taskToken = HiddenTaskApi.getTaskToken(task);
        // A root-level area owns its priority independently of application
        // tasks. MULTI_WINDOW makes always-on-top effective on Android 15+;
        // DisplayArea ordering still keeps it below system windows and IME.
        windowing.setWindowingMode(
                transaction, mArea.token(), WINDOWING_MODE_MULTI_WINDOW);
        windowing.setAlwaysOnTop(transaction, mArea.token(), true);
        windowing.setIgnoreOrientationRequest(transaction, mArea.token(), true);
        windowing.setWindowingMode(
                transaction, taskToken, WINDOWING_MODE_MULTI_WINDOW);
        windowing.setBounds(transaction, taskToken, new Rect());
        windowing.setForceTranslucent(transaction, taskToken, true);
        TaskCaptionInsetsCommand.addCaptionInsetOperation(
                transaction, taskToken, true);
        // A focusable always-on-top task blocks application focus even when
        // its base window is non-focusable. Panels enable it only while needed.
        windowing.setFocusable(transaction, taskToken, false);
        windowing.setAlwaysOnTop(transaction, taskToken, true);
        windowing.reorder(transaction, taskToken, true);
        ShellWindowTransitionExecutor.applyAtomic(
                mService, transactionClass, transaction);
    }

    // Firmware that starts its launcher by component resolves HOME into the
    // focused area, which can be this one. A hidden MagicDesk HOME root keeps
    // the area's single HOME slot occupied: ShellPhoneForeignHomePolicy can
    // then cancel the foreign start without leaving an empty HOME root that
    // the system would retry.
    private void occupyHomeRoot(final int displayId)
            throws ReflectiveOperationException {
        final int taskId = TaskDisplayAreaLaunchCommand.launchFullscreenTaskBehind(
                mService,
                displayId,
                PhoneHomePlaceholderActivity.createIntent(),
                BuildConfig.APPLICATION_ID,
                mArea.token(),
                FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME);
        final Object task = HiddenTaskApi.requireTask(mService, displayId, taskId);
        if (HiddenTaskApi.getTaskDisplayAreaFeatureId(task) != mArea.featureId()
                || HiddenTaskApi.getTaskActivityType(task)
                        != FrameworkTaskSnapshot.ACTIVITY_TYPE_HOME) {
            throw new IllegalStateException("phone HOME placeholder resolved outside chrome"
                    + " feature=" + HiddenTaskApi.getTaskDisplayAreaFeatureId(task)
                    + " type=" + HiddenTaskApi.getTaskActivityType(task));
        }
        final FrameworkTaskSnapshot snapshot = FrameworkTaskSnapshotSource.findTask(
                mService, displayId, taskId);
        final int rootTaskId = snapshot == null || snapshot.rootTaskId < 0
                ? taskId : snapshot.rootTaskId;
        final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
        final Object transaction = windowing.newTransaction();
        final Object rootToken =
                HiddenTaskApi.requireRootTaskToken(mService, displayId, rootTaskId);
        // A focusable root, even hidden, makes this always-on-top area take
        // display focus from applications below it.
        windowing.setFocusable(transaction, rootToken, false);
        if (rootTaskId != taskId) {
            windowing.setFocusable(transaction, HiddenTaskApi.getTaskToken(task), false);
        }
        windowing.setHidden(transaction, rootToken, true);
        ShellWindowTransitionExecutor.applyAtomic(
                mService, windowing.transactionClass(), transaction);
        Log.i(TAG, "occupied chrome HOME root=" + rootTaskId + " task=" + taskId);
    }

    private Object findOwnedTask() {
        if (mArea == null || mDisplayId == Display.INVALID_DISPLAY
                || mTaskId < 0) {
            return null;
        }
        try {
            final Object task = HiddenTaskApi.findTask(
                    mService, mDisplayId, mTaskId);
            return task != null
                    && DesktopChromeActivity.isChromeComponent(
                            HiddenTaskApi.getTaskComponent(task))
                    && HiddenTaskApi.getTaskDisplayAreaFeatureId(task)
                            == mArea.featureId()
                            ? task : null;
        } catch (ReflectiveOperationException | RuntimeException error) {
            return null;
        }
    }

    private Set<Integer> findOwnedTaskIds() {
        final Set<Integer> taskIds = new LinkedHashSet<>();
        if (mDisplayId == Display.INVALID_DISPLAY) {
            return taskIds;
        }
        try {
            for (final Object task : HiddenTaskApi.getTasks(
                    mService, mDisplayId)) {
                final int taskId = HiddenTaskApi.getTaskId(task);
                final ComponentName component =
                        HiddenTaskApi.getTaskComponent(task);
                if (DesktopChromeActivity.isChromeComponent(component)
                        || PhoneHomePlaceholderActivity.COMPONENT.equals(component)) {
                    taskIds.add(Integer.valueOf(taskId));
                }
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not enumerate desktop chrome tasks", error);
        }
        return taskIds;
    }

    private Set<Integer> findExistingTaskIds(
            final Set<Integer> expectedTaskIds)
            throws ReflectiveOperationException {
        final Set<Integer> existingTaskIds = new LinkedHashSet<>();
        for (final Object task : HiddenTaskApi.getAllTasks(mService)) {
            final Integer taskId = Integer.valueOf(HiddenTaskApi.getTaskId(task));
            if (expectedTaskIds.contains(taskId)) {
                existingTaskIds.add(taskId);
            }
        }
        return existingTaskIds;
    }

    private void clearState() {
        mArea = null;
        mDisplayId = Display.INVALID_DISPLAY;
        mTaskId = -1;
        mFocusable = false;
        mTrustedOverlay = false;
    }
}
