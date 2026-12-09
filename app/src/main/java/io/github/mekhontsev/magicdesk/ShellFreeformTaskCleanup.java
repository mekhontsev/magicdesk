package io.github.mekhontsev.magicdesk;

import android.util.Log;

import java.io.Closeable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Removes orphaned phone Recents entries for freeform tasks observed during
 * a local desktop session, including Desktop's captionless maximized windows.
 */
final class ShellFreeformTaskCleanup implements Closeable {
    interface Listener {
        void onError(String error);
    }

    private static final String TAG = "MagicDeskTasks";
    private static final String MAGICDESK_PACKAGE =
            BuildConfig.APPLICATION_ID;
    private static final int WINDOWING_MODE_FREEFORM = 5;

    private final Object mService;
    private final Listener mListener;
    /** Desktop membership: another MULTI_WINDOW root, such as a bubble, is not a window. */
    private final java.util.function.IntPredicate mDesktopTask;
    private final Map<Integer, Record> mObserved = new HashMap<>();

    private int mDisplayId = -1;
    private boolean mClosed;
    private boolean mDisabled;

    ShellFreeformTaskCleanup(final Object service, final Listener listener,
            final java.util.function.IntPredicate desktopTask) {
        mService = service;
        mListener = listener;
        mDesktopTask = desktopTask;
    }

    synchronized void configure(final int displayId) {
        if (mClosed || displayId == mDisplayId) {
            return;
        }
        mDisplayId = displayId;
        mObserved.clear();
    }

    synchronized void observeTasks(final int displayId, final List<?> tasks) {
        if (mClosed || mDisabled || displayId != mDisplayId) {
            return;
        }
        try {
            final Map<Integer, Record> current = collectFreeformTasks(
                    displayId, tasks);
            final Map<Integer, Record> disappeared = new HashMap<>(mObserved);
            disappeared.keySet().removeAll(current.keySet());
            if (!disappeared.isEmpty()) {
                reconcileDisappeared(current, disappeared);
            }
            mObserved.clear();
            mObserved.putAll(current);
        } catch (ReflectiveOperationException | RuntimeException error) {
            final String message = usefulMessage(error);
            mDisabled = true;
            mObserved.clear();
            Log.w(TAG, "freeform task cleanup disabled: " + message, error);
            mListener.onError("freeform task cleanup disabled: " + message);
        }
    }

    synchronized void forget(final int taskId) {
        mObserved.remove(taskId);
    }

    @Override
    public synchronized void close() {
        mClosed = true;
        mDisplayId = -1;
        mObserved.clear();
    }

    private void reconcileDisappeared(
            final Map<Integer, Record> current,
            final Map<Integer, Record> disappeared)
            throws ReflectiveOperationException {
        final Map<Integer, Object> liveTasks = indexTasks(
                HiddenTaskApi.getAllTasks(mService));
        final Map<Integer, Map<Integer, Object>> recentsByUser = new HashMap<>();
        for (final Record record : disappeared.values()) {
            final Object liveTask = liveTasks.get(Integer.valueOf(record.taskId));
            Object recentTask = null;
            if (liveTask == null) {
                Map<Integer, Object> recents = recentsByUser.get(record.userId);
                if (recents == null) {
                    recents = indexTasks(HiddenTaskApi.getRecentTasks(mService, record.userId));
                    recentsByUser.put(record.userId, recents);
                }
                recentTask = recents.get(record.taskId);
            }
            final FreeformTaskCleanupPolicy.Action action = decide(
                    record, liveTask, recentTask);
            if (action == FreeformTaskCleanupPolicy.Action.KEEP) {
                current.put(Integer.valueOf(record.taskId), record);
            } else if (action == FreeformTaskCleanupPolicy.Action.REMOVE_RECENT) {
                final boolean removed = TaskControlCommand.removeTask(
                        mService, record.taskId);
                Log.i(TAG, "removed orphaned freeform task=" + record.taskId
                        + " package=" + record.packageName
                        + " display=" + record.displayId
                        + " result=" + removed);
            }
        }
    }

    private boolean isWindow(final Object task) throws ReflectiveOperationException {
        final int mode = HiddenTaskApi.getTaskWindowingMode(task);
        return mode == WINDOWING_MODE_FREEFORM
                || mode == FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW
                        && mDesktopTask.test(HiddenTaskApi.getTaskId(task));
    }

    private Map<Integer, Record> collectFreeformTasks(
            final int displayId, final List<?> tasks)
            throws ReflectiveOperationException {
        final Map<Integer, Record> result = new HashMap<>();
        if (tasks == null) {
            return result;
        }
        for (final Object task : tasks) {
            if (HiddenTaskApi.getTaskDisplayId(task) != displayId
                    || HiddenTaskApi.getTaskActivityType(task)
                            != FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD
                    || !isWindow(task)) {
                continue;
            }
            final String packageName = HiddenTaskApi.getTaskPackage(task);
            if (!PackageNameValidator.isSafe(packageName)
                    || MAGICDESK_PACKAGE.equals(packageName)) {
                continue;
            }
            final int taskId = HiddenTaskApi.getTaskId(task);
            final int userId = HiddenTaskApi.getTaskUserId(task);
            if (userId >= 0) result.put(taskId, new Record(taskId, packageName, displayId, userId));
        }
        return result;
    }

    private FreeformTaskCleanupPolicy.Action decide(
            final Record record,
            final Object liveTask,
            final Object recentTask) throws ReflectiveOperationException {
        final Object identity = liveTask == null ? recentTask : liveTask;
        final int observedUserId = identity == null ? -1 : HiddenTaskApi.getTaskUserId(identity);
        final String livePackage = liveTask == null
                ? null : HiddenTaskApi.getTaskPackage(liveTask);
        final int liveDisplayId = liveTask == null
                ? -1 : HiddenTaskApi.getTaskDisplayId(liveTask);
        final boolean liveFreeform = liveTask != null && isWindow(liveTask);
        final String recentPackage = recentTask == null
                ? null : HiddenTaskApi.getTaskPackage(recentTask);
        final int recentDisplayId = recentTask == null
                ? -1 : HiddenTaskApi.getTaskDisplayId(recentTask);
        return FreeformTaskCleanupPolicy.decide(
                record.packageName,
                record.displayId,
                record.userId, observedUserId,
                liveTask != null,
                livePackage,
                liveDisplayId,
                liveFreeform,
                recentTask != null,
                recentPackage,
                recentDisplayId);
    }

    private static Map<Integer, Object> indexTasks(final List<?> tasks)
            throws ReflectiveOperationException {
        final Map<Integer, Object> result = new HashMap<>();
        for (final Object task : tasks) {
            result.put(Integer.valueOf(
                    HiddenTaskApi.getTaskId(task)), task);
        }
        return result;
    }

    private static String usefulMessage(final Throwable error) {
        return FailureDiagnostics.rootMessage(error);
    }

    private record Record(int taskId, String packageName, int displayId, int userId) {}
}
