package io.github.mekhontsev.magicdesk;

import android.view.Display;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Correlates process failures with tasks on the active desktop display. */
final class ShellProcessFailureTracker implements
        ShellActivityStartController.ProcessFailureListener {
    static final int MAX_PENDING_ANRS = 64;

    interface Listener {
        void onDesktopProcessFailure(DesktopProcessFailureEvent failure);
    }

    private final Listener mListener;
    private List<FrameworkTaskSnapshot> mTasks = List.of();
    private final Map<ProcessIdentity, DesktopProcessFailureEvent> mPendingAnrs =
            new LinkedHashMap<>();

    private int mDisplayId = Display.INVALID_DISPLAY;

    ShellProcessFailureTracker(final Listener listener) {
        mListener = listener;
    }

    synchronized void configure(final int displayId) {
        if (mDisplayId == displayId) {
            return;
        }
        mDisplayId = displayId;
        mTasks = List.of();
        mPendingAnrs.clear();
    }

    synchronized void observeTasks(
            final int displayId,
            final List<FrameworkTaskSnapshot> tasks) {
        if (displayId != mDisplayId) {
            return;
        }
        // The framework publishes an immutable ordered sample. Resolve a task only on failure.
        mTasks = tasks == null ? List.of() : tasks;
    }

    @Override
    public void onProcessCrashed(
            final String processName,
            final int pid,
            final String shortMessage,
            final String longMessage,
            final String stackTrace) {
        final DesktopProcessFailureEvent failure;
        synchronized (this) {
            final ProcessIdentity identity =
                    new ProcessIdentity(processName, pid);
            mPendingAnrs.remove(identity);
            failure = createFailure(
                    DesktopProcessFailure.CRASH,
                    processName,
                    pid,
                    shortMessage,
                    longMessage,
                    stackTrace);
        }
        report(failure);
    }

    @Override
    public synchronized void onProcessEarlyNotResponding(
            final String processName,
            final int pid,
            final String annotation) {
        final ProcessIdentity identity = new ProcessIdentity(processName, pid);
        mPendingAnrs.remove(identity);
        final DesktopProcessFailureEvent failure = createFailure(
                DesktopProcessFailure.ANR, processName, pid, annotation, "", "");
        if (failure == null) return;
        mPendingAnrs.put(identity, failure);
        // Android may abandon an early ANR without delivering the final callback.
        if (mPendingAnrs.size() > MAX_PENDING_ANRS) {
            mPendingAnrs.remove(mPendingAnrs.keySet().iterator().next());
        }
    }

    @Override
    public void onProcessNotResponding(
            final String processName,
            final int pid) {
        final DesktopProcessFailureEvent failure;
        synchronized (this) {
            final ProcessIdentity identity =
                    new ProcessIdentity(processName, pid);
            final DesktopProcessFailureEvent pending = mPendingAnrs.remove(identity);
            failure = pending != null ? pending : createFailure(
                    DesktopProcessFailure.ANR, processName, pid, "", "", "");
        }
        report(failure);
    }

    private DesktopProcessFailureEvent createFailure(
            final int type,
            final String processName,
            final int pid,
            final String reason,
            final String message,
            final String stackTrace) {
        final FrameworkTaskSnapshot task = findTask(processName);
        if (task == null) {
            return null;
        }
        return new DesktopProcessFailureEvent(
                type,
                processName,
                pid,
                task.taskId, task.userId, mDisplayId, task.windowingMode,
                task.topActivityName, reason, message, stackTrace);
    }

    private FrameworkTaskSnapshot findTask(final String processName) {
        if (mDisplayId == Display.INVALID_DISPLAY || processName == null || processName.isEmpty()) return null;
        final String packageName = DesktopProcessFailure.packageFromProcessName(processName);
        if (packageName.isEmpty()) return null;
        FrameworkTaskSnapshot topMatch = null, rootMatch = null;
        for (final FrameworkTaskSnapshot task : mTasks) {
            if (task.activityType != FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD) continue;
            if (processName.equals(task.topProcessName)) return task;
            if (topMatch == null && packageName.equals(task.topPackage)) topMatch = task;
            if (rootMatch == null && packageName.equals(task.packageName)) rootMatch = task;
        }
        return topMatch != null ? topMatch : rootMatch;
    }

    private void report(final DesktopProcessFailureEvent failure) {
        if (failure == null || mListener == null) {
            return;
        }
        final String operation = failure.type == DesktopProcessFailure.ANR
                ? "anr" : "crash";
        try {
            DesktopAutomationEventJournal.record(
                    "process",
                    operation,
                    false,
                    failure.processName,
                    failure.summary());
        } catch (org.json.JSONException ignored) {
            DesktopAutomationEventJournal.record(
                    "process", operation, false, failure.processName);
        }
        mListener.onDesktopProcessFailure(failure);
    }

    private record ProcessIdentity(String processName, int pid) {}
}
