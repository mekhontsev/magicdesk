package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Rect;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Preserves the selected task mode and window bounds across activity handoffs. */
final class ShellTaskActivityModeGuard implements
        ShellTaskLauncher.Listener,
        ShellActivityStartController.Listener {
    interface Listener {
        void onTaskCorrected(
                int taskId, String activityName, String restoredMode);
        void onError(String message);
    }

    private static final String TAG = "MagicDeskWindowLaunch";
    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private static final int WINDOWING_MODE_FREEFORM = 5;
    private static final int NEW_TASK_FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_NEW_DOCUMENT
            | Intent.FLAG_ACTIVITY_MULTIPLE_TASK;
    private static final int MAX_PENDING_STARTS = 8;
    private static final long PENDING_START_LIFETIME_MILLIS = 8_000L;

    private final Object mService;
    private final Listener mListener;
    private final java.util.function.BooleanSupplier mRefreshFullscreenCaption;
    private final Map<Integer, TaskRecord> mTasks = new HashMap<>();
    private final ArrayDeque<PendingStart> mPendingStarts = new ArrayDeque<>();

    private LaunchActivityIdentity mInitialLaunchIdentity;
    private int mInitialLaunchWindowingMode;
    private int mDisplayId = Display.INVALID_DISPLAY;
    private boolean mEnabled;

    ShellTaskActivityModeGuard(
            final Object service,
            final Listener listener,
            final java.util.function.BooleanSupplier refreshFullscreenCaption) {
        mService = service;
        mListener = listener;
        mRefreshFullscreenCaption = refreshFullscreenCaption;
    }

    synchronized void configure(final int displayId, final boolean enabled) {
        if (mDisplayId == displayId && mEnabled == enabled) {
            return;
        }
        mDisplayId = displayId;
        mEnabled = enabled;
        mInitialLaunchIdentity = null;
        mInitialLaunchWindowingMode = 0;
        mTasks.clear();
        mPendingStarts.clear();
    }

    @Override
    public synchronized void onTaskLaunchStarting(
            final LaunchActivityIdentity identity,
            final int windowingMode) {
        if (!mEnabled) {
            return;
        }
        mInitialLaunchIdentity = identity;
        mInitialLaunchWindowingMode = windowingMode;
    }

    @Override
    public synchronized void onTaskIdentified(
            final int taskId,
            final ComponentName component,
            final int displayId,
            final Rect bounds,
            final int windowingMode) {
        if (!mEnabled || displayId != mDisplayId
                || component == null
                || !isSupportedMode(windowingMode)
                || (windowingMode == WINDOWING_MODE_FREEFORM
                        && (bounds == null || bounds.isEmpty()))) {
            return;
        }
        mInitialLaunchIdentity = null;
        mInitialLaunchWindowingMode = 0;
        final TaskRecord record = new TaskRecord(
                taskId,
                component,
                displayId,
                bounds == null ? new Rect() : bounds,
                windowingMode);
        if (windowingMode == WINDOWING_MODE_FULLSCREEN) {
            // A vendor organizer may report the newly created task as
            // freeform before the requested launch mode is committed.
            record.activityState.arm(null, component.getPackageName());
        }
        mTasks.put(
                Integer.valueOf(taskId),
                record);
    }

    synchronized boolean onExplicitFullscreenTaskIdentified(
            final int taskId,
            final ComponentName component,
            final int displayId) {
        if (taskId < 0 || displayId != mDisplayId || component == null) {
            return false;
        }
        if (!mEnabled) {
            return true;
        }
        final TaskRecord previous = mTasks.get(Integer.valueOf(taskId));
        if (previous != null
                && previous.preferredWindowingMode
                        == WINDOWING_MODE_FULLSCREEN) {
            return true;
        }
        mTasks.put(
                Integer.valueOf(taskId),
                new TaskRecord(
                        taskId,
                        component,
                        displayId,
                        previous == null ? new Rect() : previous.bounds,
                        WINDOWING_MODE_FULLSCREEN));
        return true;
    }

    @Override
    public synchronized void onTaskLaunchFinished(
            final LaunchActivityIdentity identity,
            final int windowingMode) {
        if (identity != null
                && identity == mInitialLaunchIdentity
                && windowingMode == mInitialLaunchWindowingMode) {
            mInitialLaunchIdentity = null;
            mInitialLaunchWindowingMode = 0;
        }
    }

    synchronized void onTaskRemoved(final int taskId) {
        mTasks.remove(Integer.valueOf(taskId));
    }

    synchronized void onTaskDisplayChanged(
            final int taskId,
            final int displayId) {
        if (displayId != mDisplayId) {
            onTaskRemoved(taskId);
        }
    }

    @Override
    public synchronized boolean onActivityStarting(
            final Intent intent,
            final String packageName) {
        if (!mEnabled || mTasks.isEmpty() || intent == null || mDisplayId == Display.INVALID_DISPLAY) {
            return true;
        }
        final ComponentName component = intent.getComponent();
        if (ShellActivityLaunchScope.isActive(intent, packageName)
                || (mInitialLaunchIdentity != null
                        && mInitialLaunchIdentity.matchesStart(intent, packageName))) {
            return true;
        }
        if ((intent.getFlags() & NEW_TASK_FLAGS) != 0) {
            return true;
        }
        final String requestedPackage = component != null
                ? component.getPackageName()
                : PackageNameValidator.isSafe(intent.getPackage())
                        ? intent.getPackage() : packageName;
        if (!PackageNameValidator.isSafe(requestedPackage)) {
            return true;
        }
        final long now = SystemClock.uptimeMillis();
        prunePendingStarts(now);
        while (mPendingStarts.size() >= MAX_PENDING_STARTS) {
            mPendingStarts.removeFirst();
        }
        mPendingStarts.addLast(new PendingStart(
                component == null ? null : component.flattenToShortString(),
                requestedPackage,
                now,
                mTasks.values()));
        return true;
    }

    void observeTasks(
            final int displayId,
            final List<FrameworkTaskSnapshot> tasks) {
        List<Correction> corrections = null;
        synchronized (this) {
            if (!mEnabled || displayId != mDisplayId || tasks == null) {
                return;
            }
            final List<ObservedTask> observedTasks = new ArrayList<>();
            for (final FrameworkTaskSnapshot observation
                    : tasks) {
                if (!observation.visible
                        || DesktopInfrastructureTasks.isComponent(
                                observation.rootComponent)) {
                    continue;
                }
                if (observation.windowingMode
                        == FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW) {
                    // A captionless maximized window keeps its mode across
                    // handoffs. Its freeform bounds and pending handoffs do not
                    // describe the window Desktop later restores.
                    mTasks.remove(Integer.valueOf(observation.taskId));
                    continue;
                }
                TaskRecord record = mTasks.get(
                        Integer.valueOf(observation.taskId));
                if (record == null
                        && observation.windowingMode
                                == WINDOWING_MODE_FREEFORM
                        && observation.rootComponent != null
                        && !observation.bounds.isEmpty()) {
                    final boolean pendingFullscreen =
                            isInitialFullscreenTask(
                                    observation.rootComponent);
                    record = new TaskRecord(
                            observation.taskId,
                            observation.rootComponent,
                            displayId,
                            observation.bounds,
                            pendingFullscreen
                                    ? WINDOWING_MODE_FULLSCREEN
                                    : WINDOWING_MODE_FREEFORM);
                    if (pendingFullscreen) {
                        record.activityState.arm(
                                null,
                                observation.rootComponent.getPackageName());
                    }
                    mTasks.put(Integer.valueOf(observation.taskId), record);
                }
                if (record == null) {
                    continue;
                }
                if (observation.windowingMode == WINDOWING_MODE_FREEFORM
                        && !observation.bounds.isEmpty()) {
                    record.bounds.set(observation.bounds);
                }
                observedTasks.add(new ObservedTask(record, observation));
            }
            correlatePendingStarts(observedTasks);
            for (final ObservedTask observed : observedTasks) {
                final TaskRecord record = observed.record;
                final FrameworkTaskSnapshot observation =
                        observed.observation;
                if (record.preferredWindowingMode
                                == WINDOWING_MODE_FULLSCREEN
                        && observation.windowingMode
                                == WINDOWING_MODE_FREEFORM
                        && !record.activityState.isArmed()) {
                    // A mode change without an activity start is a deliberate
                    // restore, so later handoffs follow the new windowed mode.
                    mTasks.remove(Integer.valueOf(record.taskId));
                    continue;
                }
                final String topComponent = observation.topComponent == null
                        ? null
                        : observation.topComponent.flattenToShortString();
                final String topPackage = observation.topComponent == null
                        ? null
                        : observation.topComponent.getPackageName();
                final TaskActivityModeState.Decision decision =
                        record.activityState.observe(
                                topComponent,
                                topPackage,
                                observation.windowingMode,
                                observation.requestingImmersive(),
                                record.handoffBounds != null
                                        && !observation.bounds.isEmpty()
                                        && !record.handoffBounds.equals(
                                                observation.bounds));
                if (decision
                        == TaskActivityModeState.Decision.RESTORE_FREEFORM
                        || decision
                        == TaskActivityModeState.Decision.RESTORE_BOUNDS
                        || decision
                        == TaskActivityModeState.Decision.RESTORE_FULLSCREEN) {
                    if (corrections == null) corrections = new ArrayList<>();
                    corrections.add(new Correction(
                            record,
                            activityLabel(observation.topComponent,
                                    topPackage),
                            decision));
                }
                if (!record.activityState.isArmed()) {
                    record.handoffBounds = null;
                }
                record.observeTop(topComponent, topPackage,
                        observation.windowingMode);
            }
        }
        if (corrections != null) {
            for (final Correction correction : corrections) restorePreferredMode(correction);
        }
    }

    private void restorePreferredMode(final Correction correction) {
        synchronized (this) {
            if (!owns(correction.record)) return;
        }
        try {
            if (correction.decision
                    == TaskActivityModeState.Decision.RESTORE_FULLSCREEN) {
                TaskFullscreenTransitionCommand.applyFullscreen(
                        correction.record.displayId,
                        correction.record.taskId,
                        mRefreshFullscreenCaption.getAsBoolean());
            } else if (correction.decision
                    == TaskActivityModeState.Decision.RESTORE_BOUNDS) {
                // Observations use display coordinates; the shared command owns
                // firmware conversion and retains the native unscaled path.
                TaskWindowingCommand.resizeBounds(
                        mService,
                        correction.record.displayId,
                        new int[] {correction.record.taskId},
                        new Rect[] {correction.bounds});
            } else {
                ShellPreparedTaskTransition.applyFreeform(
                        mService,
                        correction.record.displayId,
                        correction.record.taskId,
                        correction.bounds);
            }
            synchronized (this) {
                if (!owns(correction.record)) return;
                correction.record.activityState.finishHandoff();
                correction.record.handoffBounds = null;
            }
            Log.i(TAG, "restored activity handoff mode="
                    + modeLabel(correction.record.preferredWindowingMode)
                    + " task="
                    + correction.record.taskId
                    + " correction=" + correction.decision
                    + " activity=" + correction.activityName);
            if (mListener != null) {
                mListener.onTaskCorrected(
                        correction.record.taskId,
                        correction.activityName,
                        modeLabel(correction.record.preferredWindowingMode));
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            synchronized (this) {
                if (!owns(correction.record)) return;
                if (correction.decision
                        == TaskActivityModeState.Decision.RESTORE_BOUNDS) {
                    // An unsupported resize must not become an idle retry loop.
                    correction.record.activityState.finishHandoff();
                    correction.record.handoffBounds = null;
                } else {
                    correction.record.activityState.correctionFailed();
                }
            }
            report("could not restore activity handoff mode="
                    + modeLabel(correction.record.preferredWindowingMode)
                    + " task="
                    + correction.record.taskId + ": "
                    + usefulMessage(error));
        }
    }

    // Under the guard lock: removal, replacement or reconfiguration revokes the record.
    private boolean owns(TaskRecord record) {
        return mTasks.get(record.taskId) == record;
    }

    private boolean isInitialFullscreenTask(
            final ComponentName component) {
        return mInitialLaunchWindowingMode == WINDOWING_MODE_FULLSCREEN
                && mInitialLaunchIdentity != null
                && mInitialLaunchIdentity.matchesPackage(component);
    }

    private static boolean isSupportedMode(final int windowingMode) {
        return windowingMode == WINDOWING_MODE_FULLSCREEN
                || windowingMode == WINDOWING_MODE_FREEFORM;
    }

    private void correlatePendingStarts(final List<ObservedTask> observations) {
        if (mPendingStarts.isEmpty()) return;
        final long now = SystemClock.uptimeMillis();
        prunePendingStarts(now);
        final Iterator<PendingStart> pending = mPendingStarts.iterator();
        while (pending.hasNext()) {
            final PendingStart candidate = pending.next();
            ObservedTask match = null;
            boolean ambiguous = false;
            for (final ObservedTask observation : observations) {
                if (!candidate.matches(observation)
                        || !observation.changedFor(candidate)) {
                    continue;
                }
                if (match != null) {
                    ambiguous = true;
                    break;
                }
                match = observation;
            }
            if (ambiguous || match == null) {
                continue;
            }
            match.record.activityState.arm(
                    candidate.component, candidate.packageName);
            match.record.handoffBounds = candidate.preStartBounds.get(match.record);
            Log.d(TAG, "armed observed activity handoff task="
                    + match.record.taskId + " activity=" + candidate.label());
            pending.remove();
        }
    }

    private void prunePendingStarts(final long now) {
        // IActivityController reports starts before a task identity exists.
        // Keep that evidence only across the normal activity-start window;
        // an unmatched global start must never affect a later task transition.
        while (!mPendingStarts.isEmpty()
                && now - mPendingStarts.peekFirst().createdUptimeMillis
                        > PENDING_START_LIFETIME_MILLIS) {
            mPendingStarts.removeFirst();
        }
    }

    private void report(final String message) {
        Log.w(TAG, message);
        if (mListener != null) {
            mListener.onError(message);
        }
    }

    private static String activityLabel(
            final ComponentName component,
            final String packageName) {
        return component == null
                ? String.valueOf(packageName)
                : component.flattenToShortString();
    }

    private static String usefulMessage(final Throwable error) {
        final Throwable cause = FailureDiagnostics.deepest(error);
        final String message = cause.getMessage();
        return message == null || message.trim().isEmpty()
                ? cause.getClass().getSimpleName() : message;
    }

    private static final class TaskRecord {
        final int taskId;
        final int displayId;
        final Rect bounds;
        final TaskActivityModeState activityState;
        final String rootComponent;
        final int preferredWindowingMode;
        Rect handoffBounds;
        String topComponent;
        String topPackage;
        int windowingMode;
        boolean topObserved;

        TaskRecord(
                final int observedTaskId,
                final ComponentName component,
                final int targetDisplayId,
                final Rect initialBounds,
                final int targetWindowingMode) {
            taskId = observedTaskId;
            displayId = targetDisplayId;
            bounds = new Rect(initialBounds);
            rootComponent = component.flattenToShortString();
            preferredWindowingMode = targetWindowingMode;
            windowingMode = targetWindowingMode;
            activityState = new TaskActivityModeState(
                    component.getPackageName(), targetWindowingMode);
        }

        void observeTop(
                final String component,
                final String packageName,
                final int observedWindowingMode) {
            topComponent = component;
            topPackage = packageName;
            windowingMode = observedWindowingMode;
            topObserved = true;
        }
    }

    private static final class ObservedTask {
        final TaskRecord record;
        final FrameworkTaskSnapshot observation;

        ObservedTask(
                final TaskRecord taskRecord,
                final FrameworkTaskSnapshot
                        taskObservation) {
            record = taskRecord;
            observation = taskObservation;
        }

        boolean changedFor(final PendingStart candidate) {
            // A repeated start can deliver onNewIntent to the same top
            // Activity and still reset its window. It needs launch evidence,
            // not a fabricated top-Activity change or a geometry watchdog.
            final Rect beforeStart = candidate.preStartBounds.get(record);
            if (beforeStart != null && !observation.bounds.isEmpty()
                    && !beforeStart.equals(observation.bounds)) {
                return true;
            }
            final String component = observation.topComponent == null
                    ? null : observation.topComponent.flattenToShortString();
            final String packageName = observation.topComponent == null
                    ? null : observation.topComponent.getPackageName();
            if (!record.topObserved) {
                return candidate.component != null
                        ? !candidate.component.equals(record.rootComponent)
                        : !candidate.packageName.equals(
                                record.activityState.rootPackage());
            }
            return !java.util.Objects.equals(component, record.topComponent)
                    || !java.util.Objects.equals(packageName, record.topPackage)
                    || (record.windowingMode == WINDOWING_MODE_FREEFORM
                            && observation.windowingMode
                                    != WINDOWING_MODE_FREEFORM);
        }
    }

    private static final class PendingStart {
        final String component;
        final String packageName;
        final long createdUptimeMillis;
        // A null value denotes an existing task with no freeform geometry to restore.
        final Map<TaskRecord, Rect> preStartBounds = new HashMap<>();

        PendingStart(
                final String expectedComponent,
                final String expectedPackage,
                final long createdAt,
                final java.util.Collection<TaskRecord> tasks) {
            component = expectedComponent;
            packageName = expectedPackage;
            createdUptimeMillis = createdAt;
            // Freeze pre-start geometry, not the first post-start snapshot:
            // the framework may have already reset bounds before top changes.
            for (final TaskRecord task : tasks) {
                final boolean windowed = task.preferredWindowingMode == WINDOWING_MODE_FREEFORM
                        && task.windowingMode == WINDOWING_MODE_FREEFORM && !task.bounds.isEmpty();
                preStartBounds.put(task, windowed ? new Rect(task.handoffBounds == null
                        ? task.bounds : task.handoffBounds) : null);
            }
        }

        boolean matches(final ObservedTask observed) {
            if (!preStartBounds.containsKey(observed.record)) return false;
            final ComponentName top = observed.observation.topComponent;
            if (component != null) {
                return top != null && component.equals(top.flattenToShortString());
            }
            return top != null && packageName.equals(top.getPackageName());
        }

        String label() {
            return component == null ? packageName : component;
        }
    }

    private static final class Correction {
        final TaskRecord record;
        final String activityName;
        final TaskActivityModeState.Decision decision;
        final Rect bounds;

        Correction(
                final TaskRecord taskRecord,
                final String correctedActivityName,
                final TaskActivityModeState.Decision correctedDecision) {
            record = taskRecord;
            activityName = correctedActivityName;
            decision = correctedDecision;
            bounds = new Rect(taskRecord.handoffBounds == null
                    ? taskRecord.bounds : taskRecord.handoffBounds);
        }
    }

    private static String modeLabel(final int windowingMode) {
        return windowingMode == WINDOWING_MODE_FULLSCREEN
                ? "fullscreen" : "freeform";
    }
}
