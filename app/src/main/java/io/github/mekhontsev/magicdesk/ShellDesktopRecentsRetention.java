package io.github.mekhontsev.magicdesk;

import android.view.Display;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Keeps the Desktop's windows on the home display out of recents trimming. After a task starts,
 * Android trims recents when an activity next reports idle: it removes, with its activities, a
 * task of the home display that sits behind HOME once the task is excluded from recents or falls
 * outside the range that recents shows, as one inactive for the configured hours does. Every
 * window sits behind HOME while the desktop is shown, as a minimized one does, and a window that
 * Desktop launches or takes on waits there until it shows. A window is exempt while Desktop owns
 * it; one that leaves the Desktop returns to Android's policy. Android before 15 QPR1 cannot
 * exempt a task.
 */
final class ShellDesktopRecentsRetention {
    /** The framework operations that the retention uses. */
    interface Framework {
        /** Whether Android can exempt a task from recents trimming. */
        boolean supported();

        /** The tokens of those of {@code taskIds} that are tasks now, by task. */
        Map<Integer, Object> taskTokens(Set<Integer> taskIds) throws ReflectiveOperationException;

        /** Sets whether the task of each token is trimmable from recents, in one transaction. */
        void setTrimmable(Map<Object, Boolean> trimmable) throws ReflectiveOperationException;
    }

    private final Framework mFramework;
    /** Serializes the changes, so that the target applied last is the latest one. */
    private final Object mApplyLock = new Object();
    /** The windows to exempt; guarded by {@code this}. */
    private int[] mTarget = new int[0];
    /** Guarded by {@code this}. */
    private boolean mClosed;
    /** The windows exempt now; guarded by {@link #mApplyLock}. */
    private final Set<Integer> mRetained = new LinkedHashSet<>();
    /** The target that the last apply settled; guarded by {@link #mApplyLock}. */
    private int[] mApplied = new int[0];

    ShellDesktopRecentsRetention(final Object service) {
        this(new AndroidFramework(service));
    }

    ShellDesktopRecentsRetention(final Framework framework) {
        mFramework = framework;
    }

    /**
     * Targets the Desktop's windows: its tasks {@code taskIds} of {@code displayId}, but its host
     * {@code hostTaskId}. {@link #apply} applies the latest target; a closed retention keeps none.
     */
    synchronized void target(final int displayId, final int[] taskIds, final int hostTaskId) {
        if (!mClosed) {
            mTarget = retainedTaskIds(displayId, taskIds, hostTaskId);
        }
    }

    /** The windows that Android could trim: a Desktop's on the home display, the one it trims. */
    static int[] retainedTaskIds(final int displayId, final int[] taskIds, final int hostTaskId) {
        if (displayId != Display.DEFAULT_DISPLAY || taskIds == null) {
            return new int[0];
        }
        return Arrays.stream(taskIds).filter(taskId -> taskId >= 0 && taskId != hostTaskId)
                .toArray();
    }

    /**
     * Settles a new target: exempts the targeted windows that are not exempt yet, in one
     * transaction with returning the windows that left the target to Android's policy. An
     * unchanged target costs nothing, so the owner may apply at every observation. A window that
     * is no task now needs nothing: one that left is gone, and a targeted one is tried again with
     * the next target, as is a transaction that Android refuses.
     */
    void apply() throws ReflectiveOperationException {
        synchronized (mApplyLock) {
            final int[] target;
            synchronized (this) {
                target = mTarget;
            }
            if (Arrays.equals(target, mApplied)) {
                return;
            }
            final Set<Integer> targeted = new LinkedHashSet<>();
            for (final int taskId : target) {
                targeted.add(Integer.valueOf(taskId));
            }
            final Set<Integer> retain = new LinkedHashSet<>(targeted);
            retain.removeAll(mRetained);
            final Set<Integer> release = new LinkedHashSet<>(mRetained);
            release.removeAll(targeted);
            // Settled whatever the outcome: a refusal waits for the next target, not a retry at
            // every observation.
            mApplied = target;
            if ((retain.isEmpty() && release.isEmpty()) || !mFramework.supported()) {
                return;
            }
            final Set<Integer> changed = new LinkedHashSet<>(retain);
            changed.addAll(release);
            final Map<Integer, Object> tokens = mFramework.taskTokens(changed);
            final Map<Object, Boolean> trimmable = new LinkedHashMap<>();
            for (final Integer taskId : changed) {
                final Object token = tokens.get(taskId);
                if (token != null) {
                    trimmable.put(token, Boolean.valueOf(release.contains(taskId)));
                }
            }
            if (!trimmable.isEmpty()) {
                mFramework.setTrimmable(trimmable);
            }
            mRetained.removeAll(release);
            for (final Integer taskId : retain) {
                if (tokens.get(taskId) != null) {
                    mRetained.add(taskId);
                }
            }
        }
    }

    /** Returns every exempt window to Android's policy; later targets keep none. */
    void close() throws ReflectiveOperationException {
        synchronized (this) {
            mClosed = true;
            mTarget = new int[0];
        }
        apply();
    }

    private static final class AndroidFramework implements Framework {
        private final Object mService;

        AndroidFramework(final Object service) {
            mService = service;
        }

        @Override public boolean supported() {
            return FrameworkRuntime.current().windowing().supportsRecentsTrimExemption();
        }

        @Override public Map<Integer, Object> taskTokens(final Set<Integer> taskIds)
                throws ReflectiveOperationException {
            final Map<Integer, Object> tokens = new HashMap<>();
            // Every display: a window that left the Desktop may have left its display as well.
            for (final Object task : HiddenTaskApi.getTasks(
                    mService, Display.INVALID_DISPLAY, Integer.MAX_VALUE)) {
                final Integer taskId = Integer.valueOf(HiddenTaskApi.getTaskId(task));
                if (taskIds.contains(taskId)) {
                    tokens.put(taskId, HiddenTaskApi.getTaskToken(task));
                }
            }
            return tokens;
        }

        @Override public void setTrimmable(final Map<Object, Boolean> trimmable)
                throws ReflectiveOperationException {
            final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
            final Object transaction = windowing.newTransaction();
            for (final Map.Entry<Object, Boolean> task : trimmable.entrySet()) {
                windowing.setTaskTrimmableFromRecents(
                        transaction, task.getKey(), task.getValue().booleanValue());
            }
            ShellWindowTransitionExecutor.applyAtomic(
                    mService, windowing.transactionClass(), transaction);
        }
    }
}
