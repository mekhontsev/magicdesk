package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Transient visible-task state owned by one desktop display session. */
final class DesktopDisplayTaskState {
    private List<TaskRepository.TaskEntry> mVisibleTasks;
    private List<TaskRepository.TaskEntry> mLastVisibleTasks =
            Collections.emptyList();
    private Boolean mHasVisibleAppTask;
    private final Set<Capture> mPending = new HashSet<>();
    private final Runnable mOnReleased;
    private Capture mLatest;

    DesktopDisplayTaskState(Runnable onReleased) {
        mOnReleased = onReleased;
    }

    final class Capture {
        private boolean failed;

        private Capture() {}

        void finish(boolean success) {
            synchronized (DesktopDisplayTaskState.this) {
                if (!mPending.remove(this)) return;
                failed = !success;
                if (!mPending.isEmpty()) return;
                // The newest request selected the stack; older completions do not replace it.
                if (mLatest.failed && mVisibleTasks != null) mLastVisibleTasks = immutableTaskCopy(mVisibleTasks);
                mLatest = null;
            }
            mOnReleased.run();
        }
    }

    synchronized List<TaskRepository.TaskEntry> visibleTasks() {
        return mVisibleTasks == null ? null : new ArrayList<>(mVisibleTasks);
    }

    synchronized List<TaskRepository.TaskEntry> lastVisibleTasks() {
        return copyTasks(mLastVisibleTasks);
    }

    synchronized Boolean hasVisibleAppTask() {
        return mHasVisibleAppTask;
    }

    synchronized Capture beginFullscreenTransition(
            final int excludedTaskId) {
        return beginFullscreenTransition(mVisibleTasks, excludedTaskId);
    }

    synchronized Capture beginFullscreenTransition(
            final List<TaskRepository.TaskEntry> visibleTasks,
            final int excludedTaskId) {
        final List<TaskRepository.TaskEntry> workspace = new ArrayList<>();
        if (visibleTasks != null) {
            for (final TaskRepository.TaskEntry task : visibleTasks) {
                if (task != null && task.taskId != excludedTaskId) {
                    workspace.add(task);
                }
            }
        }
        mLastVisibleTasks = immutableTaskCopy(workspace);
        mLatest = new Capture();
        mPending.add(mLatest);
        return mLatest;
    }

    synchronized void forgetVisibleTasks() {
        mVisibleTasks = Collections.emptyList();
    }

    synchronized void publish(
            final List<TaskRepository.TaskEntry> tasks,
            final boolean hasVisibleAppTask) {
        mVisibleTasks = Collections.unmodifiableList(new ArrayList<>(tasks));
        mHasVisibleAppTask = Boolean.valueOf(hasVisibleAppTask);
        if (mLatest == null && !tasks.isEmpty()) {
            mLastVisibleTasks = immutableTaskCopy(tasks);
        }
    }

    synchronized void clear() {
        mVisibleTasks = null;
        mLastVisibleTasks = Collections.emptyList();
        mHasVisibleAppTask = null;
        mPending.clear();
        mLatest = null;
    }

    private static List<TaskRepository.TaskEntry> immutableTaskCopy(
            final List<TaskRepository.TaskEntry> tasks) {
        return Collections.unmodifiableList(copyTasks(tasks));
    }

    private static List<TaskRepository.TaskEntry> copyTasks(
            final List<TaskRepository.TaskEntry> tasks) {
        final List<TaskRepository.TaskEntry> copies =
                new ArrayList<>(tasks.size());
        for (final TaskRepository.TaskEntry task : tasks) {
            if (task == null) {
                continue;
            }
            copies.add(new TaskRepository.TaskEntry(
                    task.rootTaskId,
                    task.taskId,
                    task.displayId,
                    task.packageName,
                    task.componentName,
                    task.topActivityName,
                    task.windowingMode,
                    task.bounds,
                    task.activityType,
                    task.densityDpi,
                    task.home,
                    task.visible,
                    task.active,
                    task.userId,
                    task.displayAreaFeatureId));
        }
        return copies;
    }
}
