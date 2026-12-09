package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Keeps fullscreen tasks on stable, independently reordered planes. */
final class ShellFullscreenTaskPlanes implements AutoCloseable {
    private static final String TAG = "MagicDeskFullscreenPlanes";
    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private static final int WINDOWING_MODE_FREEFORM = 5;

    private final Map<Integer, TaskDisplayAreaHandle> mPlanes =
            new LinkedHashMap<>();
    private final Map<Integer, Float> mRestoreScales = new LinkedHashMap<>();
    private final Map<TaskDisplayAreaHandle, Integer> mPlaneAnchorTaskIds =
            new LinkedHashMap<>();
    private final Map<TaskDisplayAreaHandle, FrameworkRootTaskApi.Root> mPlaneSeparators =
            new LinkedHashMap<>();
    private final ShellFullscreenLaunchGuard mLaunchGuard = new ShellFullscreenLaunchGuard();
    private final List<TaskDisplayAreaHandle> mAvailablePlanes =
            new ArrayList<>();
    private final Set<TaskDisplayAreaHandle> mUnconfirmedPlanes =
            new LinkedHashSet<>();
    private final List<Integer> mPlaneOrder = new ArrayList<>();
    private final Map<Integer, Integer> mCommittedPlaneLayers = new LinkedHashMap<>();
    private Object mService;
    private int mDisplayId = -1;
    private int mNextPlaneSlotId;
    private boolean mConcealedForShowDesktop;
    private final ShellDesktopSurfaceOrder mSurfaceOrder;

    ShellFullscreenTaskPlanes(final ShellDesktopSurfaceOrder surfaceOrder) {
        mSurfaceOrder = surfaceOrder;
    }

    ShellActivityStartController.Listener launchGuard() {
        return mLaunchGuard;
    }

    synchronized void configure(final int displayId) {
        if (displayId < 0) {
            close();
            mDisplayId = -1;
            mNextPlaneSlotId = 0;
            return;
        }
        if (mDisplayId != displayId) {
            close();
        }
        mDisplayId = displayId;
    }

    synchronized ShellFullscreenTaskArea.FocusResult focusStack(
            final Object service,
            final int displayId,
            final int[] requestedTaskIds,
            final ShellDesktopTaskOwnership ownership,
            final HiddenTaskApi.DisplayTasks tasks)
            throws ReflectiveOperationException {
        if (displayId != mDisplayId || requestedTaskIds == null
                || requestedTaskIds.length == 0) {
            return ShellFullscreenTaskArea.FocusResult.NOT_HANDLED;
        }
        mService = service;
        final List<Integer> fullscreenTaskIds = desktopFullscreenTasks(tasks.all(), ownership);
        if (fullscreenTaskIds.isEmpty() && mPlanes.isEmpty()) {
            return ShellFullscreenTaskArea.FocusResult.NOT_HANDLED;
        }
        final int targetTaskId =
                requestedTaskIds[requestedTaskIds.length - 1];
        if (ownership.isDesktopHostTask(targetTaskId)) {
            focusDesktopHost(
                    service, displayId, targetTaskId, requestedTaskIds, tasks);
            return ShellFullscreenTaskArea.FocusResult.DESKTOP_FOREGROUND;
        }
        final MixedStackOrder mixedOrder = mixedStackOrder(
                service,
                displayId,
                targetTaskId,
                requestedTaskIds,
                fullscreenTaskIds,
                ownership);
        applyStableOrder(
                service,
                displayId,
                fullscreenTaskIds,
                requestedTaskIds,
                -1,
                false,
                DesktopTaskDensity.UNCHANGED,
                mixedOrder);
        return mPlanes.containsKey(Integer.valueOf(targetTaskId))
                ? ShellFullscreenTaskArea.FocusResult.FULLSCREEN_FOREGROUND
                : ShellFullscreenTaskArea.FocusResult.WORKSPACE_FOREGROUND;
    }

    synchronized boolean concealForShowDesktop(final int displayId) {
        if (displayId != mDisplayId) {
            return false;
        }
        try {
            setPlaneSurfacesVisible(false);
            mConcealedForShowDesktop = true;
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not conceal fullscreen planes for desktop",
                    error);
            return false;
        }
    }

    private void setPlaneSurfacesVisible(final boolean visible)
            throws ReflectiveOperationException {
        if (!mPlanes.isEmpty()) {
            mSurfaceOrder.setVisible(mPlanes.values(), visible);
        }
    }

    synchronized boolean beginFullscreen(
            final Object service,
            final int displayId,
            final int taskId,
            final boolean refreshCaption,
            final int densityDpi,
            final ShellDesktopTaskOwnership ownership) {
        if (displayId != mDisplayId || taskId < 0) {
            return false;
        }
        try {
            mService = service;
            final var tasks = new HiddenTaskApi.DisplayTasks(service, displayId);
            final Object enteringTask = tasks.require(taskId);
            if (ownership.isDesktopHostTask(taskId)
                    || !ownership.isDesktopTask(enteringTask)) {
                return false;
            }
            final int captionSourceId = refreshCaption
                    ? TaskCaptionInsetsRefresher.captureCaptionSourceId(taskId)
                    : TaskLocalInsetsSourceParser.NO_SOURCE_ID;
            final List<Integer> fullscreenTaskIds = desktopFullscreenTasks(tasks.all(), ownership);
            fullscreenTaskIds.remove(Integer.valueOf(taskId));
            fullscreenTaskIds.add(Integer.valueOf(taskId));
            // TaskInfo reports scale 1 in fullscreen. Capture before submission;
            // an uncertain acknowledgement must retain both plane and scale.
            rememberFreeformScale(taskId, enteringTask);
            applyStableOrder(
                    service,
                    displayId,
                    fullscreenTaskIds,
                    new int[]{taskId},
                    taskId,
                    true,
                    densityDpi,
                    null);
            TaskFullscreenTransitionCommand.refreshCaptionIfRequested(
                    service,
                    displayId,
                    taskId,
                    refreshCaption,
                    captionSourceId);
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            if (!mPlanes.containsKey(taskId)) mRestoreScales.remove(taskId);
            throw new IllegalStateException(
                    "cannot enter fullscreen task=" + taskId + ": "
                            + error.getMessage(), error);
        }
    }

    synchronized void adoptFullscreenTask(
            final Object service,
            final int displayId,
            final int taskId,
            final ShellDesktopTaskOwnership ownership,
            final List<FrameworkTaskSnapshot> previousTasks) {
        if (displayId != mDisplayId || taskId < 0 || ownsTask(taskId)) {
            return;
        }
        TaskDisplayAreaHandle acquired = null;
        boolean submitted = false;
        try {
            final Object candidate = HiddenTaskApi.findTask(service, displayId, taskId);
            if (candidate == null || !ownership.isDesktopTask(candidate)
                    || HiddenTaskApi.getTaskWindowingMode(candidate)
                            != WINDOWING_MODE_FULLSCREEN) {
                return;
            }
            mService = service;
            acquired = acquirePlane(service, displayId);
            // Finish the native mode change and the anchor's launch before
            // reading placement. Never replay the focus captured by its event.
            FrameworkWindowCommitBarrier.awaitSystemTransitions();
            final List<FrameworkTaskSnapshot> tasks =
                    FrameworkTaskSnapshotSource.readWindowState(service, displayId);
            FrameworkTaskSnapshot entering = null;
            int hostRootTaskId = -1;
            for (final FrameworkTaskSnapshot task : tasks) {
                if (task.taskId == taskId) {
                    entering = task;
                }
                if (task.taskId == ownership.desktopHostTaskId()) {
                    // HOME can be a leaf below Android's separate HOME root.
                    // Workspace order contains roots, not Activity task IDs.
                    hostRootTaskId = task.rootTaskId;
                }
            }
            if (entering == null || entering.windowingMode != WINDOWING_MODE_FULLSCREEN
                    || !ownership.isDesktopTask(entering.task)) {
                return;
            }
            if (entering.rootTaskId != taskId) {
                throw new IllegalStateException("native fullscreen task is not a root: " + taskId);
            }
            final Map<Integer, Integer> areaTasks = new LinkedHashMap<>();
            for (final Map.Entry<Integer, TaskDisplayAreaHandle> entry : mPlanes.entrySet()) {
                areaTasks.put(entry.getValue().featureId(), entry.getKey());
            }
            final List<Integer> order = nativeFullscreenWorkspaceOrder(
                    previousTasks, tasks, entering, hostRootTaskId, areaTasks);
            final int taskPosition = order.indexOf(Integer.valueOf(taskId));
            final int hostPosition = order.indexOf(Integer.valueOf(hostRootTaskId));
            if (taskPosition < 0 || hostPosition < 0) {
                throw new IllegalStateException("native fullscreen workspace is incomplete: task="
                        + taskId + " home=" + ownership.desktopHostTaskId()
                        + " homeRoot=" + hostRootTaskId + " roots=" + order);
            }
            final boolean belowHome = taskPosition < hostPosition;
            final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
            final Object transaction = windowing.newTransaction();
            windowing.setWindowingMode(transaction, acquired.token(), WINDOWING_MODE_FULLSCREEN);
            windowing.setFocusable(transaction, acquired.token(), entering.focused);
            windowing.reparent(transaction,
                    HiddenTaskApi.getTaskToken(entering.task), acquired.token(), true);
            // Replace the root with its plane in one ordered transaction.
            // Native desktop exit may have raised HOME over freeform peers.
            for (final int orderedTaskId : order) {
                final TaskDisplayAreaHandle plane = orderedTaskId == taskId
                        ? acquired : mPlanes.get(Integer.valueOf(orderedTaskId));
                final Object token = plane == null
                        ? HiddenTaskApi.requireRootTaskToken(service, displayId, orderedTaskId)
                        : plane.token();
                windowing.reorder(transaction, token, true, false);
            }
            if (previousTasks != null) {
                for (final FrameworkTaskSnapshot previous : previousTasks) {
                    if (previous.taskId == taskId) {
                        rememberFreeformScale(taskId, previous.task);
                        break;
                    }
                }
            }
            mPlanes.put(Integer.valueOf(taskId), acquired);
            mUnconfirmedPlanes.add(acquired);
            submitted = true;
            ShellWindowTransitionExecutor.applyAtomic(
                    service, windowing.transactionClass(), transaction);
            waitForTaskInsidePlane(service, displayId, taskId, acquired.featureId());
            mUnconfirmedPlanes.remove(acquired);
            final Map<Integer, Integer> layers = adoptionSurfaceLayers(
                    mCommittedPlaneLayers, order, taskId, belowHome);
            applySurfaceLayers(layers, mPlanes);
            mPlaneOrder.clear();
            mPlaneOrder.addAll(layers.keySet());
            Log.i(TAG, "adopted native fullscreen task=" + taskId
                    + " display=" + displayId + " belowHome=" + belowHome);
        } catch (ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException("cannot adopt native fullscreen task=" + taskId, error);
        } finally {
            if (acquired != null && !submitted) {
                try {
                    parkPlane(service, acquired);
                } catch (ReflectiveOperationException | RuntimeException error) {
                    // The anchor registry retains it for cleanup. Failed
                    // emptiness verification must not publish a reusable slot.
                    Log.w(TAG, "could not park unused native fullscreen slot", error);
                }
            }
        }
    }

    static List<Integer> adoptionWorkspaceOrder(
            final List<FrameworkTaskSnapshot> topFirstTasks,
            final int sourceAreaId,
            final Map<Integer, Integer> planeTasksByArea) {
        if (sourceAreaId < 0) throw new IllegalStateException("Native fullscreen source area is unknown");
        final Set<Integer> roots = new LinkedHashSet<>();
        for (final FrameworkTaskSnapshot task : topFirstTasks) {
            final Integer planeTask = planeTasksByArea.get(Integer.valueOf(task.displayAreaFeatureId));
            if (planeTask != null) {
                roots.add(planeTask);
            } else if (task.displayAreaFeatureId == sourceAreaId) {
                roots.add(Integer.valueOf(task.rootTaskId));
            }
        }
        final List<Integer> order = new ArrayList<>(roots);
        Collections.reverse(order);
        return order;
    }

    static List<Integer> nativeFullscreenWorkspaceOrder(
            final List<FrameworkTaskSnapshot> previousTasks,
            final List<FrameworkTaskSnapshot> tasks,
            final FrameworkTaskSnapshot entering,
            final int homeRootTaskId,
            final Map<Integer, Integer> planeTasksByArea) {
        final List<Integer> current = adoptionWorkspaceOrder(
                tasks, entering.displayAreaFeatureId, planeTasksByArea);
        if (!entering.focused || previousTasks == null) return current;
        FrameworkTaskSnapshot previous = null;
        for (final FrameworkTaskSnapshot task : previousTasks) {
            if (task.taskId == entering.taskId) previous = task;
        }
        if (previous == null || previous.windowingMode != WINDOWING_MODE_FREEFORM
                || previous.displayAreaFeatureId != entering.displayAreaFeatureId) return current;
        final List<Integer> before = adoptionWorkspaceOrder(
                previousTasks, entering.displayAreaFeatureId, planeTasksByArea);
        final Integer home = Integer.valueOf(homeRootTaskId);
        final Integer target = Integer.valueOf(entering.taskId);
        if (!before.contains(home) || !before.contains(target)) return current;
        // Recognize only WMShell's exact HOME-then-target promotion within the
        // known foreground. The bounded observer may omit old background roots;
        // retain that deeper prefix verbatim, never an intervening unknown root.
        final List<Integer> nativeExit = new ArrayList<>(before);
        nativeExit.remove(home);
        nativeExit.remove(target);
        nativeExit.add(home);
        nativeExit.add(target);
        final int backgroundCount = current.size() - nativeExit.size();
        if (backgroundCount < 0
                || !current.subList(backgroundCount, current.size()).equals(nativeExit)) return current;
        final List<Integer> retained = new ArrayList<>(current.subList(0, backgroundCount));
        retained.addAll(before);
        retained.remove(target);
        retained.add(target);
        return retained;
    }

    static Map<Integer, Integer> adoptionSurfaceLayers(
            final Map<Integer, Integer> committed,
            final List<Integer> workspaceOrder,
            final int taskId,
            final boolean belowHome) {
        final List<Integer> below = new ArrayList<>();
        final List<Integer> above = new ArrayList<>();
        for (final Map.Entry<Integer, Integer> entry : committed.entrySet()) {
            (entry.getValue().intValue() < 0 ? below : above).add(entry.getKey());
        }
        final List<Integer> peers = belowHome ? below : above;
        int insertion = peers.size();
        for (int index = workspaceOrder.indexOf(Integer.valueOf(taskId)) + 1;
                index < workspaceOrder.size(); index++) {
            final int peer = peers.indexOf(workspaceOrder.get(index));
            if (peer >= 0) {
                insertion = peer;
                break;
            }
        }
        peers.add(insertion, Integer.valueOf(taskId));
        final Map<Integer, Integer> layers = new LinkedHashMap<>();
        for (int index = 0; index < below.size(); index++) {
            layers.put(below.get(index), Integer.valueOf(index - below.size()));
        }
        for (int index = 0; index < above.size(); index++) {
            layers.put(above.get(index), Integer.valueOf(index + 1));
        }
        return layers;
    }

    synchronized int launchFullscreen(
            final Object service,
            final int displayId,
            final ShellFullscreenTaskArea.FullscreenTaskStarter starter,
            final int densityDpi,
            final ShellDesktopTaskOwnership ownership)
            throws ReflectiveOperationException {
        if (displayId != mDisplayId || starter == null) {
            throw new IllegalArgumentException(
                    "fullscreen launch requires the active desktop display");
        }
        mService = service;
        discardStalePlaneRecords(service, displayId);
        final TaskDisplayAreaHandle plane = acquirePlane(service, displayId);
        int taskId = -1;
        try {
            applyPlaneDensity(service, plane, densityDpi);
            // Supplying the parent in ActivityOptions makes the first observable
            // task state the final state; no freeform root is exposed first.
            taskId = starter.start(plane.token());
            final Integer taskKey = Integer.valueOf(taskId);
            if (mPlanes.containsKey(taskKey)) {
                throw new IllegalStateException(
                        "fullscreen launch reused an already organized task="
                                + taskId);
            }
            mPlanes.put(taskKey, plane);

            waitForTaskInsidePlane(
                    service, displayId, taskId, plane.featureId());
            final var tasks = new HiddenTaskApi.DisplayTasks(service, displayId);
            final Object task = tasks.require(taskId);
            if (ownership.isDesktopHostTask(taskId)
                    || !ownership.isDesktopTask(task)
                    || HiddenTaskApi.getTaskWindowingMode(task)
                            != WINDOWING_MODE_FULLSCREEN) {
                throw new IllegalStateException(
                        "fullscreen launch produced an invalid desktop task="
                                + taskId);
            }

            final List<Integer> fullscreenTaskIds = desktopFullscreenTasks(tasks.all(), ownership);
            fullscreenTaskIds.remove(taskKey);
            fullscreenTaskIds.add(taskKey);
            applyStableOrder(
                    service,
                    displayId,
                    fullscreenTaskIds,
                    new int[]{taskId},
                    -1,
                    false,
                    DesktopTaskDensity.UNCHANGED,
                    null);
            return taskId;
        } catch (ReflectiveOperationException | RuntimeException error) {
            cleanupFailedLaunch(service, displayId, taskId, plane);
            throw error;
        }
    }

    synchronized void releaseToAndroid(final Object service, final int displayId,
            final int[] taskIds) throws ReflectiveOperationException {
        if (displayId != mDisplayId) {
            throw new IllegalArgumentException("fullscreen planes belong to another display");
        }
        final java.util.Set<Integer> selected = new java.util.LinkedHashSet<>();
        for (final int taskId : taskIds) { selected.add(taskId); }
        final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
        final Object transaction = windowing.newTransaction();
        final List<Integer> released = new ArrayList<>();
        final List<FrameworkTaskSnapshot> tasks =
                FrameworkTaskSnapshotSource.readWindowState(service, displayId);
        final Map<Integer, Integer> areaTasks = new LinkedHashMap<>();
        for (final Map.Entry<Integer, TaskDisplayAreaHandle> entry : mPlanes.entrySet()) {
            areaTasks.put(entry.getValue().featureId(), entry.getKey());
        }
        boolean reparented = false;
        for (final FrameworkTaskSnapshot task : tasks) {
            if (!selected.remove(task.taskId)) { continue; }
            final Object token = HiddenTaskApi.getTaskToken(task.task);
            windowing.setWindowingMode(transaction, token, WINDOWING_MODE_FULLSCREEN);
            windowing.setBounds(transaction, token, new Rect());
            DesktopTaskDensity.apply(windowing, transaction, token, DesktopTaskDensity.INHERIT);
            windowing.setForceTranslucent(transaction, token, false);
            windowing.setHidden(transaction, token, false);
            windowing.setFocusable(transaction, token, true);
            if (ownsTask(task.taskId)) {
                windowing.reparent(transaction, token, null, true);
                reparented = true;
            }
            TaskCaptionInsetsCommand.addCaptionInsetOperation(transaction, token, true);
            released.add(task.taskId);
        }
        if (!selected.isEmpty()) { throw new IllegalStateException("tasks left their display: " + selected); }
        if (released.isEmpty()) { return; }
        // Keep ordinary roots in place. Demoting them during the mode change
        // can leave WMShell's decoration at its previous freeform geometry.
        // Replace released planes at their existing workspace positions in the
        // same transaction, preserving independent roots and surviving planes.
        if (reparented) {
            for (final int taskId : adoptionWorkspaceOrder(tasks,
                    TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId(), areaTasks)) {
                final TaskDisplayAreaHandle plane = mPlanes.get(taskId);
                final Object token = plane != null && !released.contains(taskId)
                        ? plane.token() : HiddenTaskApi.requireRootTaskToken(service, displayId, taskId);
                windowing.reorder(transaction, token, true, false);
            }
        }
        ShellWindowTransitionExecutor.startForShellAdoption(displayId,
                ShellWindowTransitionExecutor.SystemTransition.CHANGE,
                windowing.transactionClass(), transaction, "release-desktop-tasks");
        FrameworkWindowCommitBarrier.awaitSystemTransitions();
        for (final int taskId : released) {
            TaskDisplayAreaLaunchCommand.waitForTaskWindowingMode(
                    service, displayId, taskId, WINDOWING_MODE_FULLSCREEN);
            final TaskDisplayAreaHandle plane = mPlanes.get(taskId);
            if (plane != null) {
                waitForTaskOutsidePlane(service, displayId, taskId, plane.featureId());
                releasePlane(service, taskId);
            }
        }
    }

    /**
     * Leaves the task's plane for a freeform or captionless MULTI_WINDOW window: in the default
     * task area, or in {@code targetParentToken}, which the same transition raises.
     */
    synchronized boolean restoreWindow(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi,
            final int windowingMode,
            final Object targetParentToken) {
        if (displayId != mDisplayId || bounds == null || bounds.isEmpty()) {
            return false;
        }
        if (!ownsTask(taskId)) {
            return false;
        }
        try {
            final TaskDisplayAreaHandle plane =
                    mPlanes.get(Integer.valueOf(taskId));
            final int planeFeatureId = plane.featureId();
            // Keep the organizer area non-empty until the application's
            // reparent transition commits. The same retained anchor also
            // makes the empty plane reusable without deleting its hierarchy.
            ShellPreparedTaskTransition.detachAndShowWindow(
                    service,
                    displayId,
                    taskId,
                    bounds,
                    plane.token(),
                    targetParentToken,
                    densityDpi,
                    mRestoreScales.get(taskId),
                    windowingMode);
            TaskDisplayAreaLaunchCommand.waitForTaskWindowBounds(
                    service, displayId, taskId, windowingMode, bounds);
            waitForTaskOutsidePlane(
                    service, displayId, taskId, planeFeatureId);
            releasePlane(service, taskId);
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not restore fullscreen plane task="
                    + taskId, error);
            return false;
        }
    }

    synchronized void prepareLaunch(final Object service, final int displayId)
            throws ReflectiveOperationException {
        if (mDisplayId != displayId || mPlaneSeparators.isEmpty()) return;
        final var roots = FrameworkTaskSnapshotSource.readRoots(service, displayId);
        boolean repaired = false;
        for (final var entry : mPlaneSeparators.entrySet()) {
            final TaskDisplayAreaHandle plane = entry.getKey();
            final FrameworkRootTaskApi.Root current = entry.getValue();
            if (!needsSeparator(roots, plane.featureId(), current.taskId)) continue;
            requirePlaneAnchor(service, displayId, plane);
            if (current.isOwnedEmptyRootOn(service, displayId)) {
                final FrameworkWindowingApi api = FrameworkRuntime.current().windowing();
                final Object tx = api.newTransaction();
                api.reparent(tx, current.token, null, false);
                ShellWindowTransitionExecutor.applyAtomic(service, api.transactionClass(), tx);
                repaired = true;
                continue;
            }
            // The display query alone cannot distinguish deletion from migration.
            if (current.isPresent(service)) {
                throw new IllegalStateException("fullscreen separator task=" + current.taskId
                        + " is outside its workspace on display=" + displayId);
            }
            final FrameworkRootTaskApi.Root replacement = createSeparator(service, displayId);
            entry.setValue(replacement);
            mLaunchGuard.add(service, displayId, new ShellFullscreenLaunchGuard.Boundary(
                    plane.featureId(), plane.token(), replacement.taskId, replacement.token));
            repaired = true;
        }
        if (repaired) mLaunchGuard.protect();
        // The synchronous Activity-start guard independently verifies final adjacency.
    }

    static boolean needsSeparator(List<FrameworkTaskSnapshotSource.RootEntry> roots, int areaId, int separatorId) {
        boolean areaPresent = false;
        for (var root : roots) {
            if (root.taskId() == separatorId && root.areaId()
                    == TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER.featureId()) return false;
            if (root.areaId() == areaId) areaPresent = true;
        }
        return areaPresent;
    }

    private static FrameworkRootTaskApi.Root createSeparator(Object service, int displayId)
            throws ReflectiveOperationException {
        final FrameworkRootTaskApi.Root separator = FrameworkRootTaskApi.create(
                service, displayId, WINDOWING_MODE_FULLSCREEN);
        try {
            final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
            final Object preparation = windowing.newTransaction();
            windowing.setFocusable(preparation, separator.token, false);
            windowing.setForceTranslucent(preparation, separator.token, true);
            // A null WCT parent is this root's display-default task area.
            windowing.reparent(preparation, separator.token, null, false);
            ShellWindowTransitionExecutor.applyAtomic(service, windowing.transactionClass(), preparation);
            return separator;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            removeSeparator(service, separator);
            throw failure;
        }
    }

    static String slotNamePrefix(final int displayId) {
        return "MagicDesk fullscreen slot " + displayId + ":";
    }

    private TaskDisplayAreaHandle acquirePlane(
            final Object service,
            final int displayId)
            throws ReflectiveOperationException {
        prepareLaunch(service, displayId);
        if (!mAvailablePlanes.isEmpty()) {
            final TaskDisplayAreaHandle plane = mAvailablePlanes.remove(0);
            requirePlaneAnchor(service, displayId, plane);
            requireEmptyPlane(service, displayId, plane);
            mLaunchGuard.protect();
            return plane;
        }
        final int slotId = mNextPlaneSlotId++;
        final FrameworkRootTaskApi.Root separator = createSeparator(service, displayId);
        TaskDisplayAreaHandle plane = null;
        int anchorTaskId = -1;
        try {
            final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
            final Object separatorToken = separator.token;
            // Activity starts can reorder existing roots. Finish this launch
            // before introducing a TDA whose priority is undefined while empty.
            anchorTaskId = TaskDisplayAreaLaunchCommand
                    .launchFullscreenTaskBehind(
                            service,
                            displayId,
                            TaskAreaBackstopActivity.createIntent(
                                    "fullscreen-slot:" + displayId + ':'
                                            + slotId),
                            null);
            final Object anchor = HiddenTaskApi.requireTask(
                    service, displayId, anchorTaskId);
            if (!isStandardBackstop(anchor)) {
                throw new IllegalStateException(
                        "fullscreen slot anchor is not a standard task");
            }
            final Object anchorToken = HiddenTaskApi.getTaskToken(anchor);
            plane = TaskDisplayAreaHandle.createWithSurface(displayId,
                    TaskDisplayAreaHandle.Parent.DEFAULT_TASK_CONTAINER,
                    slotNamePrefix(displayId) + slotId);
            mPlaneSeparators.put(plane, separator);
            mPlaneAnchorTaskIds.put(plane, anchorTaskId);
            final Object populate = windowing.newTransaction();
            windowing.reparent(populate, anchorToken, plane.token(), false);
            windowing.setFocusable(populate, anchorToken, false);
            windowing.setIgnoreOrientationRequest(populate, plane.token(), true);
            ShellWindowTransitionExecutor.applyAtomic(service, windowing.transactionClass(), populate);
            waitForTaskInsidePlane(
                    service,
                    displayId,
                    anchorTaskId,
                    plane.featureId());
            mLaunchGuard.add(service, displayId, new ShellFullscreenLaunchGuard.Boundary(
                    plane.featureId(), plane.token(), separator.taskId, separatorToken));
            mLaunchGuard.protect();
            return plane;
        } catch (ReflectiveOperationException | RuntimeException error) {
            boolean removed = plane == null;
            if (plane != null && anchorTaskId >= 0) {
                removed = plane.closeIfOnlyOwnedChildren(
                        service,
                        displayId,
                        Collections.singleton(Integer.valueOf(anchorTaskId)));
                removeRetiredAnchors(service, Collections.singletonMap(plane, anchorTaskId));
            } else if (plane != null) {
                removed = plane.closeIfEmpty(service, displayId);
            } else if (anchorTaskId >= 0) {
                TaskControlCommand.removeTask(service, anchorTaskId);
            }
            if (removed) {
                if (plane != null) {
                    mLaunchGuard.remove(plane.featureId());
                    mPlaneSeparators.remove(plane);
                    mPlaneAnchorTaskIds.remove(plane);
                }
                removeSeparator(service, separator);
            }
            throw error;
        }
    }

    private int requirePlaneAnchor(
            final Object service,
            final int displayId,
            final TaskDisplayAreaHandle plane)
            throws ReflectiveOperationException {
        return requirePlaneAnchor(new HiddenTaskApi.DisplayTasks(service, displayId), plane);
    }

    private int requirePlaneAnchor(HiddenTaskApi.DisplayTasks tasks, TaskDisplayAreaHandle plane)
            throws ReflectiveOperationException {
        final Integer anchorTaskId = mPlaneAnchorTaskIds.get(plane);
        final Object anchor = anchorTaskId == null ? null : tasks.find(anchorTaskId);
        if (!isStandardBackstop(anchor)
                || HiddenTaskApi.getTaskDisplayAreaFeatureId(anchor) != plane.featureId()) {
            throw new IllegalStateException(
                    "fullscreen slot lost its anchor feature="
                            + plane.featureId());
        }
        return anchorTaskId.intValue();
    }

    private static boolean isStandardBackstop(final Object task)
            throws ReflectiveOperationException {
        return task != null
                && TaskAreaBackstopActivity.isBackstopComponent(
                        HiddenTaskApi.getTaskComponent(task))
                && HiddenTaskApi.getTaskActivityType(task)
                        == FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD;
    }

    private static void waitForTaskInsidePlane(
            final Object service,
            final int displayId,
            final int taskId,
            final int planeFeatureId) throws ReflectiveOperationException {
        final FrameworkTaskSnapshot task =
                BoundedStateAwaiter.awaitFramework(
                        BoundedStateAwaiter.Reason.TASK_HIERARCHY,
                        5_000L,
                        50L,
                        () -> FrameworkTaskSnapshotSource.findTask(
                                service, displayId, taskId),
                        current -> current != null
                                && current.displayAreaFeatureId
                                        == planeFeatureId);
        if (task != null
                && task.displayAreaFeatureId == planeFeatureId) {
            return;
        }
        final int observedFeatureId = task == null
                ? Integer.MIN_VALUE : task.displayAreaFeatureId;
        throw new IllegalStateException(
                "task did not enter fullscreen plane feature="
                        + planeFeatureId + ", observed=" + observedFeatureId);
    }

    private static void waitForTaskOutsidePlane(
            final Object service,
            final int displayId,
            final int taskId,
            final int planeFeatureId) throws ReflectiveOperationException {
        final FrameworkTaskSnapshot task =
                BoundedStateAwaiter.awaitFramework(
                        BoundedStateAwaiter.Reason.TASK_HIERARCHY,
                        5_000L,
                        50L,
                        () -> FrameworkTaskSnapshotSource.findTask(
                                service, displayId, taskId),
                        current -> observedOutsidePlane(current, planeFeatureId));
        if (observedOutsidePlane(task, planeFeatureId)) return;
        throw new IllegalStateException(
                "task " + taskId + " did not leave fullscreen plane feature=" + planeFeatureId
                        + ", observed=" + (task == null ? "missing" : task.displayAreaFeatureId));
    }

    private static boolean observedOutsidePlane(FrameworkTaskSnapshot task, int planeFeatureId) {
        return task != null && task.displayAreaFeatureId >= 0 && task.displayAreaFeatureId != planeFeatureId;
    }

    synchronized boolean closeTask(
            final Object service,
            final int displayId,
            final int taskId,
            final int focusTaskId,
            final ShellDesktopTaskOwnership ownership) {
        if (displayId != mDisplayId || !ownsTask(taskId)
                || focusTaskId < 0 || focusTaskId == taskId) {
            return false;
        }
        try {
            int effectiveFocusTaskId = focusTaskId;
            if (ownership.isDesktopHostTask(focusTaskId)) {
                final int nextTaskId = findRemovalFocusTarget(
                        service, displayId, taskId, ownership);
                if (nextTaskId >= 0) {
                    effectiveFocusTaskId = nextTaskId;
                }
            }
            final Object focusTask = HiddenTaskApi.findTask(
                    service, displayId, effectiveFocusTaskId);
            if (!isDesktopFocusTarget(
                    focusTask, effectiveFocusTaskId, ownership)) {
                return false;
            }
            closeWithSuccessor(
                    service, displayId, taskId, effectiveFocusTaskId);
            return true;
        } catch (IOException | ReflectiveOperationException
                | RuntimeException error) {
            Log.w(TAG, "could not close fullscreen plane task="
                    + taskId, error);
            return false;
        }
    }

    synchronized boolean ownsTask(final int taskId) {
        return mPlanes.containsKey(Integer.valueOf(taskId));
    }

    synchronized void onTaskRemovalStarted(
            final Object service,
            final int taskId,
            final ShellDesktopTaskOwnership ownership) {
        final TaskDisplayAreaHandle plane = mPlanes.get(
                Integer.valueOf(taskId));
        if (plane == null || service == null || mDisplayId < 0) {
            return;
        }
        try {
            final Object task = HiddenTaskApi.findTask(
                    service, mDisplayId, taskId);
            final boolean focused = task != null && HiddenTaskApi.isTaskFocused(task);
            // Activity.finish() can select HOME before the removal callback arrives.
            // Only the foremost committed plane may recover that premature handoff.
            if (!focused && !shouldRecoverRemovalFromHome(
                    taskId, ownership.desktopHostTaskId(), mDisplayId,
                    mCommittedPlaneLayers, mPlanes.keySet(), mConcealedForShowDesktop,
                    FrameworkTaskSnapshotSource.readWindowState(service, mDisplayId))) {
                return;
            }
            final int focusTaskId = findRemovalFocusTarget(
                    service, mDisplayId, taskId, ownership);
            applyPlaneExitFocus(
                    service, mDisplayId, plane, focusTaskId);
            Log.i(TAG, "prepared fullscreen plane removal task=" + taskId
                    + " successor=" + focusTaskId
                    + " source=" + (focused ? "focused-task" : "committed-plane")
                    + " display=" + mDisplayId);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not prepare fullscreen plane removal task="
                    + taskId, error);
        }
    }

    static boolean shouldRecoverRemovalFromHome(
            final int closingTaskId,
            final int homeTaskId,
            final int displayId,
            final Map<Integer, Integer> committedLayers,
            final Set<Integer> planeTaskIds,
            final boolean concealed,
            final List<FrameworkTaskSnapshot> tasks) {
        final Integer closingLayer = committedLayers.get(closingTaskId);
        if (concealed || !planeTaskIds.contains(closingTaskId)
                || closingLayer == null || closingLayer <= 0) {
            return false;
        }
        for (final Map.Entry<Integer, Integer> entry : committedLayers.entrySet()) {
            if (planeTaskIds.contains(entry.getKey()) && entry.getValue() > closingLayer) {
                return false;
            }
        }
        for (final FrameworkTaskSnapshot task : tasks) {
            if (task.displayId == displayId && task.taskId != closingTaskId
                    && task.visible && !DesktopInfrastructureTasks.isTask(task)) {
                return task.taskId == homeTaskId;
            }
        }
        return false;
    }

    synchronized boolean recoverAnchorFocus(
            final Object service,
            final int anchorTaskId,
            final ShellDesktopTaskOwnership ownership) {
        final TaskDisplayAreaHandle plane = findAnchorPlane(anchorTaskId);
        if (plane == null) {
            return false;
        }
        try {
            // The callback can wait behind plane creation/selection. Never undo
            // a later application focus using the anchor's earlier focus event.
            final FrameworkTaskSnapshot anchor = FrameworkTaskSnapshotSource.findTask(
                    service, mDisplayId, anchorTaskId);
            if (anchor == null || !anchor.focused) {
                return true;
            }
            final int planeTaskId = findPlaneTaskId(plane);
            final int focusTaskId = findRemovalFocusTarget(
                    service, mDisplayId, planeTaskId, ownership);
            applyPlaneExitFocus(
                    service, mDisplayId, plane, focusTaskId);
            Log.w(TAG, "recovered structural anchor focus task="
                    + anchorTaskId + " successor=" + focusTaskId
                    + " display=" + mDisplayId);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not recover structural anchor focus task="
                    + anchorTaskId, error);
        }
        return true;
    }

    synchronized int planeFeatureId(final int taskId) {
        final TaskDisplayAreaHandle plane =
                mPlanes.get(Integer.valueOf(taskId));
        return plane == null ? Integer.MIN_VALUE : plane.featureId();
    }

    /**
     * The bounds of a task in a plane that Android took out of fullscreen, at which it leaves its
     * plane, or null when the task is fullscreen, in no plane of this display, or has no bounds.
     */
    synchronized Rect leftFullscreenBounds(
            final Object service,
            final int displayId,
            final int taskId,
            final int windowingMode) {
        if (displayId != mDisplayId
                || windowingMode == WINDOWING_MODE_FULLSCREEN
                || !ownsTask(taskId)) {
            return null;
        }
        try {
            final Object task = HiddenTaskApi.requireTask(
                    service, displayId, taskId);
            final Rect bounds = FrameworkWindowGeometry.capture(task).displayBounds();
            return bounds.isEmpty() ? null : bounds;
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not read bounds of plane task="
                    + taskId + " that left fullscreen", error);
            return null;
        }
    }

    synchronized void onTaskRemoved(final int taskId) {
        removeTask(mService, taskId);
    }

    synchronized void onTaskDisplayChanged(
            final int taskId,
            final int displayId) {
        if (displayId != mDisplayId) {
            removeTask(mService, taskId);
        }
    }

    private void applyStableOrder(
            final Object service,
            final int displayId,
            final List<Integer> fullscreenTaskIds,
            final int[] requestedTaskIds,
            final int enteringTaskId,
            final boolean forceEnteringFullscreen,
            final int densityDpi,
            final MixedStackOrder mixedOrder)
            throws ReflectiveOperationException {
        discardStalePlaneRecords(service, displayId);

        final Map<Integer, TaskDisplayAreaHandle> acquiredPlanes =
                new LinkedHashMap<>();
        boolean submissionAttempted = false;
        try {
            for (final Integer taskId : fullscreenTaskIds) {
                if (mPlanes.containsKey(taskId)) {
                    continue;
                }
                acquiredPlanes.put(
                        taskId,
                        acquirePlane(
                                service, displayId));
            }
            final Map<Integer, TaskDisplayAreaHandle> effectivePlanes =
                    new LinkedHashMap<>(mPlanes);
            effectivePlanes.putAll(acquiredPlanes);
            final var tasks = new HiddenTaskApi.DisplayTasks(service, displayId);
            final FrameworkWindowingApi windowing =
                    FrameworkRuntime.current().windowing();
            final Class<?> transactionClass = windowing.transactionClass();
            final Object transaction = windowing.newTransaction();
            final boolean launchEnteringTask = forceEnteringFullscreen
                    && acquiredPlanes.containsKey(
                            Integer.valueOf(enteringTaskId));
            for (final Map.Entry<Integer, TaskDisplayAreaHandle> entry
                    : acquiredPlanes.entrySet()) {
                final Object planeToken = entry.getValue().token();
                windowing.setFocusable(transaction, planeToken, true);
                windowing.setWindowingMode(
                        transaction, planeToken, WINDOWING_MODE_FULLSCREEN);
                if (forceEnteringFullscreen
                        && entry.getKey().intValue() == enteringTaskId) {
                    DesktopTaskDensity.apply(
                            windowing,
                            transaction,
                            planeToken,
                            densityDpi);
                }
                if (launchEnteringTask
                        && entry.getKey().intValue() == enteringTaskId) {
                    continue;
                }
                final Object taskToken = tasks.token(entry.getKey());
                windowing.reparent(
                        transaction, taskToken, planeToken, true);
            }
            final int focusTargetTaskId = requestedTaskIds[
                    requestedTaskIds.length - 1];
            addPlaneFocusabilityOperations(service, displayId, windowing, transaction,
                    effectivePlanes, focusTargetTaskId, mixedOrder);
            if (forceEnteringFullscreen && !launchEnteringTask) {
                final Object taskToken = tasks.token(enteringTaskId);
                windowing.setWindowingMode(
                        transaction, taskToken, WINDOWING_MODE_FULLSCREEN);
                windowing.setBounds(transaction, taskToken, new Rect());
                DesktopTaskDensity.apply(
                        windowing, transaction, taskToken, densityDpi);
                TaskCaptionInsetsCommand.addCaptionInsetOperation(
                        transaction,
                        taskToken,
                        true);
            }
            final List<Integer> knownOrder = new ArrayList<>();
            for (final Integer taskId : mPlaneOrder) {
                if (effectivePlanes.containsKey(taskId)) {
                    knownOrder.add(taskId);
                }
            }
            for (final Integer taskId : fullscreenTaskIds) {
                if (!knownOrder.contains(taskId)) {
                    knownOrder.add(taskId);
                }
            }
            final int[] stableOrder = completeStableOrder(
                    knownOrder,
                    requestedTaskIds,
                    effectivePlanes.keySet());
            final int[] committedOrder = mixedOrder == null ? stableOrder
                    : mixedSurfaceOrder(stableOrder, mixedOrder);
            if (mixedOrder == null) {
                addOrderOperations(
                        tasks,
                        stableOrder,
                        windowing,
                        transaction,
                        effectivePlanes,
                        !forceEnteringFullscreen
                                && crossesFullscreenPlaneBoundary(
                                        stableOrder,
                                        effectivePlanes.keySet()));
            } else {
                // A mixed workspace already defines the complete hierarchy.
                // Running the plane-only ordering first lets ATMS hand
                // top-resumed state to a covered fullscreen sibling before the
                // overlay target is selected later in the same WCT.
                addMixedOrderOperations(
                        tasks,
                        mixedOrder,
                        committedOrder,
                        windowing,
                        transaction,
                        effectivePlanes);
            }
            if (forceEnteringFullscreen && !launchEnteringTask) {
                final Object enteringTaskToken = tasks.token(enteringTaskId);
                // Select the application after its plane is raised. Doing this
                // earlier lets the plane's structural anchor retain focus.
                windowing.reorder(
                        transaction, enteringTaskToken, true, true);
            }
            // A failed acknowledgement may follow a committed reparent. Keep
            // reservation identity before submitting; never publish it as free.
            mPlanes.putAll(acquiredPlanes);
            mUnconfirmedPlanes.addAll(acquiredPlanes.values());
            submissionAttempted = true;
            if (!forceEnteringFullscreen && acquiredPlanes.isEmpty()) {
                final Object target = tasks.require(focusTargetTaskId);
                ShellWindowTransitionExecutor.applySelection(
                        service, displayId, transactionClass, transaction,
                        HiddenTaskApi.getTaskWindowingMode(target));
            } else {
                // Plane establishment is not an ordinary task selection and
                // must not wait for a new or stopped application to draw.
                ShellWindowTransitionExecutor.applyAtomic(
                        service, transactionClass, transaction);
            }
            if (mConcealedForShowDesktop) {
                setPlaneSurfacesVisible(true);
                mConcealedForShowDesktop = false;
            }
            // This is the final surface phase of the same workspace command.
            // applySelection settles native freeform transitions first: WM
            // places HOME below normal roots when assigning finish layers, so
            // a plane demoted below HOME needs our composition after that.
            applySurfaceOrder(committedOrder, effectivePlanes,
                    mixedOrder != null && mixedOrder.fullscreenTaskId < 0);
            if (launchEnteringTask) {
                final TaskDisplayAreaHandle enteringPlane = acquiredPlanes.get(
                        Integer.valueOf(enteringTaskId));
                // Nubia does not resize an organized task's surface for a
                // direct WCT. ActivityTaskManager owns this user-equivalent
                // focus transition, so WMShell receives the task leash and
                // commits fullscreen geometry without restarting the Activity.
                TaskDisplayAreaLaunchCommand.moveExistingTaskAsFullscreen(
                        service,
                        displayId,
                        enteringTaskId,
                        enteringPlane.token());
                TaskDisplayAreaLaunchCommand.waitForTaskWindowingMode(
                        service,
                        displayId,
                        enteringTaskId,
                        WINDOWING_MODE_FULLSCREEN);
                waitForTaskInsidePlane(
                        service,
                        displayId,
                        enteringTaskId,
                        enteringPlane.featureId());
            }
            mUnconfirmedPlanes.removeAll(acquiredPlanes.values());
            mPlaneOrder.clear();
            for (final int taskId : committedOrder) {
                if (effectivePlanes.containsKey(Integer.valueOf(taskId))) {
                    mPlaneOrder.add(Integer.valueOf(taskId));
                }
            }
            Log.i(TAG, "fullscreen planes display=" + displayId
                    + " tasks=" + mPlanes.keySet()
                    + " order=" + java.util.Arrays.toString(committedOrder)
                    + " target="
                    + requestedTaskIds[requestedTaskIds.length - 1]
                    + " background="
                    + (mixedOrder == null ? "plane" : mixedOrder.fullscreenTaskId));
        } catch (ReflectiveOperationException | RuntimeException error) {
            if (!submissionAttempted) {
                for (final TaskDisplayAreaHandle plane : acquiredPlanes.values()) {
                    if (!mAvailablePlanes.contains(plane)) {
                        mAvailablePlanes.add(plane);
                    }
                }
            }
            throw error;
        }
    }

    synchronized void addDensityOperation(
            final FrameworkWindowingApi windowing,
            final Object transaction,
            final int taskId,
            final int densityDpi) throws ReflectiveOperationException {
        final TaskDisplayAreaHandle plane =
                mPlanes.get(Integer.valueOf(taskId));
        if (plane != null) {
            DesktopTaskDensity.apply(
                    windowing,
                    transaction,
                    plane.token(),
                    densityDpi);
        }
    }

    private static void applyPlaneDensity(
            final Object service,
            final TaskDisplayAreaHandle plane,
            final int densityDpi) throws ReflectiveOperationException {
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        DesktopTaskDensity.apply(
                windowing, transaction, plane.token(), densityDpi);
        ShellWindowTransitionExecutor.applyAtomic(
                service, transactionClass, transaction);
    }

    static int[] completeStableOrder(
            final List<Integer> knownPlaneOrder,
            final int[] requestedTaskIds,
            final Set<Integer> planeTaskIds) {
        final LinkedHashSet<Integer> order = new LinkedHashSet<>();
        if (knownPlaneOrder != null) {
            order.addAll(knownPlaneOrder);
        }
        if (requestedTaskIds != null && requestedTaskIds.length > 0) {
            for (int index = 0;
                    index < requestedTaskIds.length - 1;
                    index++) {
                final int taskId = requestedTaskIds[index];
                final Integer taskKey = Integer.valueOf(taskId);
                if (planeTaskIds != null && planeTaskIds.contains(taskKey)) {
                    continue;
                }
                order.remove(taskKey);
                order.add(taskKey);
            }
            final Integer targetTaskId = Integer.valueOf(
                    requestedTaskIds[requestedTaskIds.length - 1]);
            order.remove(targetTaskId);
            order.add(targetTaskId);
        }
        final int[] output = new int[order.size()];
        int index = 0;
        for (final Integer taskId : order) {
            output[index++] = taskId.intValue();
        }
        return output;
    }

    static int[] planeBottomReorderOrder(
            final int[] taskIds,
            final Set<Integer> planeTaskIds) {
        if (taskIds == null || taskIds.length == 0
                || planeTaskIds == null || planeTaskIds.isEmpty()) {
            return new int[0];
        }
        int count = 0;
        for (final int taskId : taskIds) {
            if (planeTaskIds.contains(Integer.valueOf(taskId))) {
                count++;
            }
        }
        final int[] output = new int[count];
        int outputIndex = 0;
        // Every reorder-to-bottom inserts below the preceding operation. Walk
        // the desired top-to-bottom order so the committed hierarchy retains
        // the original bottom-to-top MRU order.
        for (int index = taskIds.length - 1; index >= 0; index--) {
            final int taskId = taskIds[index];
            if (planeTaskIds.contains(Integer.valueOf(taskId))) {
                output[outputIndex++] = taskId;
            }
        }
        return output;
    }

    static int[] coveredPlaneBottomReorderOrder(
            final int[] taskIds,
            final Set<Integer> planeTaskIds,
            final int targetTaskId) {
        if (planeTaskIds == null || planeTaskIds.isEmpty()) {
            return new int[0];
        }
        final Set<Integer> coveredPlaneTaskIds = new LinkedHashSet<>(
                planeTaskIds);
        coveredPlaneTaskIds.remove(Integer.valueOf(targetTaskId));
        return planeBottomReorderOrder(taskIds, coveredPlaneTaskIds);
    }

    static MixedStackOrder buildMixedStackOrder(
            final int targetTaskId,
            final int desktopHostTaskId,
            final int[] requestedTaskIds,
            final Set<Integer> planeTaskIds,
            final List<Integer> visibleFreeformTaskIds,
            final int currentFullscreenTaskId,
            final boolean targetIsFreeform) {
        if (targetTaskId < 0 || desktopHostTaskId < 0
                || targetTaskId == desktopHostTaskId
                || planeTaskIds == null || planeTaskIds.isEmpty()) {
            return null;
        }
        final LinkedHashSet<Integer> retainedFreeforms =
                new LinkedHashSet<>();
        int hostIndex = -1;
        if (requestedTaskIds != null) {
            for (int index = 0; index < requestedTaskIds.length; index++) {
                if (requestedTaskIds[index] == desktopHostTaskId) {
                    hostIndex = index;
                    break;
                }
            }
        }
        int fullscreenTaskId = hostIndex >= 0 ? -1 : currentFullscreenTaskId;
        if (requestedTaskIds != null) {
            for (int index = hostIndex + 1; index < requestedTaskIds.length;
                    index++) {
                if (planeTaskIds.contains(Integer.valueOf(requestedTaskIds[index]))) {
                    fullscreenTaskId = requestedTaskIds[index];
                }
            }
        }
        if (!targetIsFreeform
                && !planeTaskIds.contains(Integer.valueOf(fullscreenTaskId))) {
            return null;
        }
        if (hostIndex >= 0) {
            // A fullscreen target must lower every explicit freeform blocker,
            // including those before HOME. Dropping that prefix turns demotion
            // into a plane-only raise and leaves the old root/input surface up.
            for (int index = targetIsFreeform ? hostIndex + 1 : 0;
                    index < requestedTaskIds.length;
                    index++) {
                final int taskId = requestedTaskIds[index];
                if (taskId != desktopHostTaskId
                        && !planeTaskIds.contains(Integer.valueOf(taskId))) {
                    retainedFreeforms.add(Integer.valueOf(taskId));
                }
            }
            if (!targetIsFreeform && visibleFreeformTaskIds != null) {
                for (final Integer taskId : visibleFreeformTaskIds) {
                    if (taskId != null
                            && !contains(requestedTaskIds,
                                    taskId.intValue())) {
                        // A semantic activation order may omit a freeform
                        // blocker because it is being demoted. It still has a
                        // live root surface, so explicitly place it below the
                        // host before raising the fullscreen plane.
                        retainedFreeforms.add(taskId);
                    }
                }
            }
        } else {
            if (visibleFreeformTaskIds != null) {
                retainedFreeforms.addAll(visibleFreeformTaskIds);
            }
            // Only an explicit workspace restore may add covered peers.
            // ACTIVATE is validated as a single-task command at the boundary.
            if (requestedTaskIds != null) {
                for (final int taskId : requestedTaskIds) {
                    if (!planeTaskIds.contains(Integer.valueOf(taskId))) {
                        retainedFreeforms.remove(Integer.valueOf(taskId));
                        retainedFreeforms.add(Integer.valueOf(taskId));
                    }
                }
            }
        }
        if (targetIsFreeform) {
            retainedFreeforms.remove(Integer.valueOf(targetTaskId));
            retainedFreeforms.add(Integer.valueOf(targetTaskId));
        }
        if (retainedFreeforms.isEmpty()) {
            return null;
        }
        return new MixedStackOrder(
                targetTaskId,
                desktopHostTaskId,
                fullscreenTaskId,
                toIntArray(new ArrayList<>(retainedFreeforms)),
                !targetIsFreeform);
    }

    private static boolean contains(final int[] values, final int value) {
        if (values != null) {
            for (final int candidate : values) {
                if (candidate == value) {
                    return true;
                }
            }
        }
        return false;
    }

    static int[] mixedSurfaceOrder(
            final int[] stableOrder,
            final MixedStackOrder mixedOrder) {
        if (stableOrder == null || mixedOrder == null) {
            return stableOrder == null ? new int[0] : stableOrder.clone();
        }
        final LinkedHashSet<Integer> order = new LinkedHashSet<>();
        for (final int taskId : stableOrder) {
            order.add(Integer.valueOf(taskId));
        }
        order.remove(Integer.valueOf(mixedOrder.targetTaskId));
        for (final int taskId : mixedOrder.freeformTaskIds) {
            order.remove(Integer.valueOf(taskId));
        }
        if (!mixedOrder.fullscreenForeground && mixedOrder.fullscreenTaskId >= 0) {
            order.remove(Integer.valueOf(mixedOrder.fullscreenTaskId));
            order.add(Integer.valueOf(mixedOrder.fullscreenTaskId));
        }
        for (final int taskId : mixedOrder.freeformTaskIds) {
            order.add(Integer.valueOf(taskId));
        }
        if (mixedOrder.fullscreenForeground) {
            order.add(Integer.valueOf(mixedOrder.targetTaskId));
        }
        return toIntArray(new ArrayList<>(order));
    }

    static final class MixedStackOrder {
        final int targetTaskId;
        final int desktopHostTaskId;
        final int fullscreenTaskId;
        final int[] freeformTaskIds;
        final boolean fullscreenForeground;

        MixedStackOrder(
                final int targetTaskId,
                final int desktopHostTaskId,
                final int fullscreenTaskId,
                final int[] freeformTaskIds,
                final boolean fullscreenForeground) {
            this.targetTaskId = targetTaskId;
            this.desktopHostTaskId = desktopHostTaskId;
            this.fullscreenTaskId = fullscreenTaskId;
            this.freeformTaskIds = freeformTaskIds;
            this.fullscreenForeground = fullscreenForeground;
        }

        boolean selectsFreeformTask(final int taskId) {
            return !fullscreenForeground && targetTaskId == taskId;
        }
    }

    private MixedStackOrder mixedStackOrder(
            final Object service,
            final int displayId,
            final int targetTaskId,
            final int[] requestedTaskIds,
            final List<Integer> fullscreenTaskIds,
            final ShellDesktopTaskOwnership ownership)
            throws ReflectiveOperationException {
        final Set<Integer> planeTaskIds = new LinkedHashSet<>(
                fullscreenTaskIds);
        planeTaskIds.addAll(mPlanes.keySet());
        final List<FrameworkTaskSnapshot> workspace = new ArrayList<>();
        for (final FrameworkTaskSnapshot task
                : FrameworkTaskSnapshotSource.readWindowState(service, displayId)) {
            if (ownership.isDesktopHostTask(task.taskId)
                    || ownership.isDesktopTask(task.task)) {
                workspace.add(task);
            }
        }
        final ForegroundWorkspace foreground = foregroundWorkspace(
                workspace, ownership.desktopHostTaskId());
        final Object targetTask = HiddenTaskApi.requireTask(
                service, displayId, targetTaskId);
        // The target is a Desktop task, so a window mode makes it one of its windows.
        final boolean targetIsFreeform = ShellDesktopTaskOwnership.isWindowMode(
                HiddenTaskApi.getTaskWindowingMode(targetTask));
        return buildMixedStackOrder(
                targetTaskId,
                ownership.desktopHostTaskId(),
                requestedTaskIds,
                planeTaskIds,
                foreground.freeformTaskIds,
                composedFullscreenBackground(
                        foreground.fullscreenTaskId,
                        mPlaneOrder,
                        planesBelowWorkspace()),
                targetIsFreeform);
    }

    static int composedFullscreenBackground(
            final int hierarchyFullscreenTaskId,
            final List<Integer> committedPlaneOrder,
            final boolean planesBelowWorkspace) {
        if (hierarchyFullscreenTaskId >= 0) {
            return hierarchyFullscreenTaskId;
        }
        // Plane selection can place covered peers below HOME in WM's root
        // hierarchy while retaining them above HOME in our surface composition.
        // A freeform focus or plane release does not demote that background.
        return planesBelowWorkspace || committedPlaneOrder.isEmpty()
                ? -1 : committedPlaneOrder.get(committedPlaneOrder.size() - 1);
    }

    private static void addPlaneFocusabilityOperations(
            final Object service,
            final int displayId,
            final FrameworkWindowingApi windowing,
            final Object transaction,
            final Map<Integer, TaskDisplayAreaHandle> planes,
            final int targetTaskId,
            final MixedStackOrder mixedOrder) throws ReflectiveOperationException {
        // Eligibility is not selection: the visible fullscreen background must
        // remain resumable beneath freeform windows, including native caption
        // minimize/close paths which do not issue a MagicDesk workspace command.
        final int eligibleTaskId = mixedOrder == null
                ? targetTaskId : mixedOrder.fullscreenTaskId;
        final TaskDisplayAreaHandle eligiblePlane = planes.get(eligibleTaskId);
        if (eligiblePlane != null) {
            // Enable the destination before suppressing covered peers.
            windowing.setFocusable(transaction, eligiblePlane.token(), true);
        }
        final Map<Integer, TaskDisplayAreaHandle> covered = new LinkedHashMap<>(planes);
        covered.remove(Integer.valueOf(eligibleTaskId));
        final Map<Integer, Object> residents = residentTokens(
                new HiddenTaskApi.DisplayTasks(service, displayId), covered);
        for (final Map.Entry<Integer, TaskDisplayAreaHandle> entry : covered.entrySet()) {
            withdrawPlaneFocus(windowing, transaction, entry.getValue(),
                    residents.get(entry.getKey()));
        }
    }

    /**
     * Withdraws a plane from focus. Clearing the plane's focusability alone
     * keeps the preferred focused root that its task area recorded, and
     * Android consults nested task areas before the workspace that holds them:
     * a covered fullscreen task would remain the display's focused root
     * without being able to resume. A window that then closes above it leaves
     * nothing to resume, and Android makes its transition ready only at the
     * readiness timeout. Android applies container changes before hierarchy
     * operations in one transaction, so re-asserting the resident's existing
     * top position inside its own plane clears that preference without
     * changing application order or the plane's priority.
     */
    private static void withdrawPlaneFocus(
            final FrameworkWindowingApi windowing,
            final Object transaction,
            final TaskDisplayAreaHandle plane,
            final Object residentToken) throws ReflectiveOperationException {
        windowing.setFocusable(transaction, plane.token(), false);
        if (residentToken != null) {
            windowing.reorder(transaction, residentToken, true);
        }
    }

    /**
     * Tokens of the residents that are already inside their planes. A plane
     * that receives its task later has recorded no preference for it.
     */
    private static Map<Integer, Object> residentTokens(
            final HiddenTaskApi.DisplayTasks tasks,
            final Map<Integer, TaskDisplayAreaHandle> planes)
            throws ReflectiveOperationException {
        final Map<Integer, Object> tokens = new LinkedHashMap<>();
        if (planes.isEmpty()) {
            return tokens;
        }
        for (final Object task : tasks.all()) {
            final Integer taskId = Integer.valueOf(HiddenTaskApi.getTaskId(task));
            final TaskDisplayAreaHandle plane = planes.get(taskId);
            if (plane != null && HiddenTaskApi.getTaskDisplayAreaFeatureId(task)
                    == plane.featureId()) {
                tokens.put(taskId, HiddenTaskApi.getTaskToken(task));
            }
        }
        return tokens;
    }

    private static void addOrderOperations(
            final HiddenTaskApi.DisplayTasks tasks,
            final int[] taskIds,
            final FrameworkWindowingApi windowing,
            final Object transaction,
            final Map<Integer, TaskDisplayAreaHandle> planes,
            final boolean selectFullscreenChild)
            throws ReflectiveOperationException {
        if (taskIds == null || taskIds.length == 0) {
            throw new IllegalArgumentException("missing fullscreen plane order");
        }
        final int targetTaskId = taskIds[taskIds.length - 1];
        final boolean fullscreenForeground = planes.containsKey(
                Integer.valueOf(targetTaskId));
        if (fullscreenForeground) {
            // Leave HOME in place as the opaque boundary between the selected
            // plane and its covered peers. Raising HOME as an intermediate
            // operation can leave its input window focused even when ATMS
            // selects the final fullscreen task in the same transaction.
            for (final int taskId : coveredPlaneBottomReorderOrder(
                    taskIds, planes.keySet(), targetTaskId)) {
                windowing.reorder(
                        transaction,
                        planes.get(Integer.valueOf(taskId)).token(),
                        false);
            }
            windowing.reorder(
                    transaction,
                    planes.get(Integer.valueOf(targetTaskId)).token(),
                    true);
            if (selectFullscreenChild) {
                windowing.reorder(
                        transaction,
                        tasks.token(targetTaskId),
                        true,
                        false);
            }
            return;
        }
        for (final int taskId : planeBottomReorderOrder(
                taskIds, planes.keySet())) {
            final TaskDisplayAreaHandle plane = planes.get(
                    Integer.valueOf(taskId));
            windowing.reorder(transaction, plane.token(), false);
        }
        for (final int taskId : taskIds) {
            final TaskDisplayAreaHandle plane =
                    planes.get(Integer.valueOf(taskId));
            if (plane != null) {
                continue;
            }
            windowing.reorder(transaction, tasks.token(taskId), true, true);
        }
    }

    static boolean crossesFullscreenPlaneBoundary(
            final int[] taskIds,
            final Set<Integer> planeTaskIds) {
        if (taskIds == null || taskIds.length == 0
                || planeTaskIds == null || planeTaskIds.isEmpty()
                || !planeTaskIds.contains(Integer.valueOf(
                        taskIds[taskIds.length - 1]))) {
            return false;
        }
        for (final int taskId : taskIds) {
            if (!planeTaskIds.contains(Integer.valueOf(taskId))) {
                return true;
            }
        }
        return false;
    }

    private void addMixedOrderOperations(
            final HiddenTaskApi.DisplayTasks tasks,
            final MixedStackOrder order,
            final int[] committedOrder,
            final FrameworkWindowingApi windowing,
            final Object transaction,
            final Map<Integer, TaskDisplayAreaHandle> planes)
            throws ReflectiveOperationException {
        final TaskDisplayAreaHandle fullscreenPlane = planes.get(
                Integer.valueOf(order.fullscreenTaskId));
        if (fullscreenPlane == null && order.fullscreenTaskId >= 0) {
            throw new IllegalStateException(
                    "mixed stack lost fullscreen plane task="
                            + order.fullscreenTaskId);
        }
        final Object hostToken = tasks.token(order.desktopHostTaskId);
        windowing.reorder(transaction, hostToken, true, false);
        if (fullscreenPlane == null) {
            // Activating one window from HOME must not restore an old
            // fullscreen background that the user has already left behind.
            for (final int taskId : planeBottomReorderOrder(
                    committedOrder, planes.keySet())) {
                windowing.reorder(transaction,
                        planes.get(Integer.valueOf(taskId)).token(), false);
            }
        }
        if (order.fullscreenForeground) {
            // Native root tasks can cross the desktop host in Z-order without
            // changing parent or windowing mode. Keep every explicit blocker
            // below the opaque host, then raise the selected fullscreen plane.
            for (int index = order.freeformTaskIds.length - 1;
                    index >= 0;
                    index--) {
                // A window moves as a whole, with the frame of a framed window.
                final Object taskToken = tasks.windowRootToken(order.freeformTaskIds[index]);
                windowing.reorder(transaction, taskToken, false, false);
            }
            windowing.reorder(transaction, fullscreenPlane.token(), true);
            final Object fullscreenTaskToken = tasks.token(order.fullscreenTaskId);
            windowing.reorder(
                    transaction, fullscreenTaskToken, true, true);
            return;
        }
        if (fullscreenPlane != null) {
            windowing.reorder(transaction, fullscreenPlane.token(), true);
        }
        for (final int taskId : order.freeformTaskIds) {
            // Window roots follow the normal AOSP ordering path. The target
            // is last in this back-to-front list, so the same atomic reorder
            // selects it without relaunching or changing its geometry. A
            // framed window's root carries its frame; its application stays
            // above the frame inside it.
            windowing.reorder(
                    transaction,
                    tasks.windowRootToken(taskId),
                    true,
                    false);
        }
    }

    private void applySurfaceOrder(
            final int[] taskIds,
            final Map<Integer, TaskDisplayAreaHandle> planes)
            throws ReflectiveOperationException {
        applySurfaceOrder(taskIds, planes, false);
    }

    private void applySurfaceOrder(
            final int[] taskIds,
            final Map<Integer, TaskDisplayAreaHandle> planes,
            final boolean belowWorkspace)
            throws ReflectiveOperationException {
        applySurfaceLayers(
                surfaceLayers(taskIds, planes.keySet(), belowWorkspace), planes);
    }

    private boolean planesBelowWorkspace() {
        for (final Integer layer : mCommittedPlaneLayers.values()) {
            if (layer.intValue() > 0) {
                return false;
            }
        }
        return true;
    }

    private void applySurfaceOrderBelowWorkspace(
            final List<Integer> taskIds,
            final Map<Integer, TaskDisplayAreaHandle> planes)
            throws ReflectiveOperationException {
        applySurfaceOrder(toIntArray(taskIds), planes, true);
    }

    private static int[] toIntArray(final List<Integer> taskIds) {
        final int[] order = new int[taskIds.size()];
        for (int index = 0; index < taskIds.size(); index++) {
            order[index] = taskIds.get(index).intValue();
        }
        return order;
    }

    static Map<Integer, Integer> surfaceLayers(
            final int[] taskIds,
            final Set<Integer> planeTaskIds,
            final boolean belowWorkspace) {
        final Map<Integer, Integer> layers = new LinkedHashMap<>();
        if (taskIds == null || planeTaskIds == null || planeTaskIds.isEmpty()) {
            return layers;
        }
        if (belowWorkspace) {
            int layer = -planeTaskIds.size();
            for (final int taskId : taskIds) {
                final Integer taskKey = Integer.valueOf(taskId);
                if (planeTaskIds.contains(taskKey)) {
                    layers.put(taskKey, Integer.valueOf(layer++));
                }
            }
            return layers;
        }
        for (int index = 0; index < taskIds.length; index++) {
            final Integer taskKey = Integer.valueOf(taskIds[index]);
            if (planeTaskIds.contains(taskKey)) {
                // Layer zero remains available to the desktop HOME root.
                layers.put(taskKey, Integer.valueOf(index + 1));
            }
        }
        return layers;
    }

    private void applySurfaceLayers(
            final Map<Integer, Integer> layers,
            final Map<Integer, TaskDisplayAreaHandle> planes)
            throws ReflectiveOperationException {
        final Map<TaskDisplayAreaHandle, Integer> assignments = new LinkedHashMap<>();
        final Map<Integer, Integer> retained = new LinkedHashMap<>();
        for (final Map.Entry<Integer, Integer> entry : layers.entrySet()) {
            final TaskDisplayAreaHandle plane = planes.get(entry.getKey());
            if (plane != null) {
                assignments.put(plane, entry.getValue());
                retained.put(entry.getKey(), entry.getValue());
            }
        }
        int idleLayer = -mPlaneAnchorTaskIds.size();
        for (final TaskDisplayAreaHandle plane : mAvailablePlanes) {
            assignments.put(plane, Integer.valueOf(idleLayer++));
        }
        mSurfaceOrder.applyLayers(assignments);
        mCommittedPlaneLayers.clear();
        mCommittedPlaneLayers.putAll(retained);
    }

    private void closeWithSuccessor(
            final Object service,
            final int displayId,
            final int closingTaskId,
            final int focusTaskId)
            throws IOException, ReflectiveOperationException {
        final TaskDisplayAreaHandle closingPlane = mPlanes.get(
                Integer.valueOf(closingTaskId));
        final TaskDisplayAreaHandle focusPlane = mPlanes.get(
                Integer.valueOf(focusTaskId));
        if (closingPlane == null) {
            throw new IllegalStateException(
                    "closing fullscreen plane is unavailable");
        }

        // Move input focus while the closing task still has a valid window.
        // Removing it in the same WCT can leave InputDispatcher on its stale
        // application token even though WindowManager selects the successor.
        applyPlaneExitFocus(
                service, displayId, closingPlane, focusTaskId);
        waitForInputFocus(displayId, focusTaskId);

        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object closeTransaction = windowing.newTransaction();
        final var tasks = new HiddenTaskApi.DisplayTasks(service, displayId);
        final Object closingToken = tasks.token(closingTaskId);
        final Object focusToken = tasks.token(focusTaskId);
        windowing.removeTask(closeTransaction, closingToken);
        windowing.reorder(closeTransaction, focusToken, true, true);
        ShellWindowTransitionExecutor.applySynchronized(
                service, transactionClass, closeTransaction);
        retirePlaneRecord(closingTaskId);
        if (focusPlane != null) {
            mPlaneOrder.remove(Integer.valueOf(focusTaskId));
            mPlaneOrder.add(Integer.valueOf(focusTaskId));
            applySurfaceOrder(toIntArray(mPlaneOrder), mPlanes);
        } else {
            applySurfaceOrderBelowWorkspace(mPlaneOrder, mPlanes);
        }
    }

    private void applyPlaneExitFocus(
            final Object service,
            final int displayId,
            final TaskDisplayAreaHandle plane,
            final int focusTaskId) throws ReflectiveOperationException {
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        final var tasks = new HiddenTaskApi.DisplayTasks(service, displayId);
        addPlaneExitFocusOperations(
                tasks,
                plane,
                focusTaskId,
                windowing,
                transaction);
        if (focusTaskId >= 0) {
            final Object target = tasks.require(focusTaskId);
            ShellWindowTransitionExecutor.applySelection(
                    service, displayId, transactionClass, transaction,
                    HiddenTaskApi.getTaskWindowingMode(target));
        } else {
            ShellWindowTransitionExecutor.applyAtomic(
                    service, transactionClass, transaction);
        }
        if (mPlanes.containsKey(Integer.valueOf(focusTaskId))) {
            mPlaneOrder.remove(Integer.valueOf(focusTaskId));
            mPlaneOrder.add(Integer.valueOf(focusTaskId));
        }
    }

    private void addPlaneExitFocusOperations(
            final HiddenTaskApi.DisplayTasks tasks,
            final TaskDisplayAreaHandle plane,
            final int focusTaskId,
            final FrameworkWindowingApi windowing,
            final Object transaction) throws ReflectiveOperationException {
        requirePlaneAnchor(tasks, plane);
        final Integer residentTaskId = Integer.valueOf(findPlaneTaskId(plane));
        withdrawPlaneFocus(windowing, transaction, plane, residentTokens(tasks,
                Collections.singletonMap(residentTaskId, plane)).get(residentTaskId));
        windowing.reorder(transaction, plane.token(), false);
        if (focusTaskId < 0) {
            return;
        }
        final TaskDisplayAreaHandle focusPlane = mPlanes.get(
                Integer.valueOf(focusTaskId));
        if (focusPlane != null) {
            windowing.setFocusable(transaction, focusPlane.token(), true);
            windowing.reorder(transaction, focusPlane.token(), true);
        }
        windowing.reorder(
                transaction,
                tasks.token(focusTaskId),
                true,
                true);
    }

    private static void waitForInputFocus(
            final int displayId, final int taskId) throws IOException {
        final TaskInputWindowParser.WindowSnapshot lastInput = BoundedStateAwaiter.awaitIo(
                BoundedStateAwaiter.Reason.INPUT_FOCUS,
                2_000L,
                25L,
                ShellFullscreenTaskPlanes::readLocalInputState,
                input -> input.isTaskFocused(displayId, taskId));
        if (lastInput.isTaskFocused(displayId, taskId)) {
            return;
        }
        throw new IOException("surviving fullscreen task did not receive "
                + "input focus before close: task=" + taskId
                + ", display=" + displayId + "; "
                + lastInput.describeFocus(displayId));
    }

    private static TaskInputWindowParser.WindowSnapshot readLocalInputState() throws IOException {
        try {
            return TaskInputWindowParser.readWindowSnapshot(FrameworkInputSnapshotSource.readLocal());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException(
                    "fullscreen close focus wait interrupted", error);
        }
    }

    private void focusDesktopHost(
            final Object service,
            final int displayId,
            final int hostTaskId,
            final int[] requestedTaskIds,
            final HiddenTaskApi.DisplayTasks tasks) throws ReflectiveOperationException {
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        final Map<Integer, Object> residents = residentTokens(tasks, mPlanes);
        for (final int taskId : planeBottomReorderOrder(
                toIntArray(mPlaneOrder), mPlanes.keySet())) {
            final TaskDisplayAreaHandle plane = mPlanes.get(
                    Integer.valueOf(taskId));
            withdrawPlaneFocus(windowing, transaction, plane,
                    residents.get(Integer.valueOf(taskId)));
            windowing.reorder(transaction, plane.token(), false);
        }
        for (int index = requestedTaskIds.length - 1;
                index >= 0;
                index--) {
            final int taskId = requestedTaskIds[index];
            if (taskId == hostTaskId
                    || mPlanes.containsKey(Integer.valueOf(taskId))) {
                continue;
            }
            windowing.reorder(
                    transaction,
                    tasks.token(taskId),
                    false,
                    false);
        }
        final Object hostToken = tasks.token(hostTaskId);
        windowing.reorder(transaction, hostToken, true, true);
        ShellWindowTransitionExecutor.applyAtomic(
                service, transactionClass, transaction);
        applySurfaceOrderBelowWorkspace(mPlaneOrder, mPlanes);
        Log.i(TAG, "fullscreen planes display=" + displayId
                + " tasks=" + mPlanes.keySet()
                + " target=host order=" + requestedTaskIds.length);
    }

    private static List<Integer> desktopFullscreenTasks(
            final List<?> tasks,
            final ShellDesktopTaskOwnership ownership)
            throws ReflectiveOperationException {
        final List<Integer> taskIds = new ArrayList<>();
        for (final Object task : tasks) {
            final int taskId = HiddenTaskApi.getTaskId(task);
            if (!ownership.isDesktopHostTask(taskId)
                    && !TaskAreaBackstopActivity.isBackstopComponent(
                            HiddenTaskApi.getTaskComponent(task))
                    && ownership.isDesktopTask(task)
                    && HiddenTaskApi.getTaskWindowingMode(task)
                            == WINDOWING_MODE_FULLSCREEN) {
                // Running tasks are top-first; WCT ordering is bottom-first.
                taskIds.add(0, Integer.valueOf(taskId));
            }
        }
        return taskIds;
    }

    static ForegroundWorkspace foregroundWorkspace(
            final List<FrameworkTaskSnapshot> ownedTopFirstTasks,
            final int desktopHostTaskId) {
        final List<Integer> topFirst = new ArrayList<>();
        int fullscreenTaskId = -1;
        // isVisible is local to a task area. The hierarchy's first opaque
        // application or HOME bounds the workspace that is actually exposed.
        for (final FrameworkTaskSnapshot task : ownedTopFirstTasks) {
            if (!task.visible) {
                continue;
            }
            if (task.taskId == desktopHostTaskId) {
                break;
            }
            if (task.windowingMode == WINDOWING_MODE_FULLSCREEN) {
                fullscreenTaskId = task.taskId;
                break;
            }
            if (ShellDesktopTaskOwnership.isWindowMode(task.windowingMode)) {
                topFirst.add(Integer.valueOf(task.taskId));
            }
        }
        Collections.reverse(topFirst);
        return new ForegroundWorkspace(fullscreenTaskId, topFirst);
    }

    static final class ForegroundWorkspace {
        final int fullscreenTaskId;
        final List<Integer> freeformTaskIds;

        ForegroundWorkspace(final int fullscreenTaskId,
                final List<Integer> freeformTaskIds) {
            this.fullscreenTaskId = fullscreenTaskId;
            this.freeformTaskIds = freeformTaskIds;
        }
    }

    private static boolean isDesktopFocusTarget(
            final Object task,
            final int taskId,
            final ShellDesktopTaskOwnership ownership)
            throws ReflectiveOperationException {
        return task != null
                && !TaskAreaBackstopActivity.isBackstopComponent(
                        HiddenTaskApi.getTaskComponent(task))
                && (ownership.isDesktopHostTask(taskId)
                        || ownership.isDesktopTask(task));
    }

    private int findRemovalFocusTarget(
            final Object service,
            final int displayId,
            final int excludedTaskId,
            final ShellDesktopTaskOwnership ownership)
            throws ReflectiveOperationException {
        final int hostTaskId = ownership.desktopHostTaskId();
        final List<?> tasks = HiddenTaskApi.getTasks(service, displayId);
        for (final Object task : tasks) {
            final int taskId = HiddenTaskApi.getTaskId(task);
            if (taskId != excludedTaskId
                    && mPlanes.containsKey(Integer.valueOf(taskId))
                    && isDesktopFocusTarget(task, taskId, ownership)) {
                return taskId;
            }
        }
        for (final Object task : tasks) {
            final int taskId = HiddenTaskApi.getTaskId(task);
            if (taskId == excludedTaskId
                    || mPlanes.containsKey(Integer.valueOf(taskId))) {
                continue;
            }
            if (taskId == hostTaskId) {
                return isDesktopFocusTarget(task, taskId, ownership)
                        ? taskId : -1;
            }
            if (isDesktopFocusTarget(task, taskId, ownership)) {
                return taskId;
            }
        }
        return -1;
    }

    private TaskDisplayAreaHandle findAnchorPlane(final int anchorTaskId) {
        for (final Map.Entry<TaskDisplayAreaHandle, Integer> entry
                : mPlaneAnchorTaskIds.entrySet()) {
            if (entry.getValue().intValue() == anchorTaskId) {
                return entry.getKey();
            }
        }
        return null;
    }

    private int findPlaneTaskId(final TaskDisplayAreaHandle plane) {
        for (final Map.Entry<Integer, TaskDisplayAreaHandle> entry
                : mPlanes.entrySet()) {
            if (entry.getValue() == plane) {
                return entry.getKey().intValue();
            }
        }
        return -1;
    }

    private void discardStalePlaneRecords(
            final Object service,
            final int displayId) throws ReflectiveOperationException {
        if (mPlanes.isEmpty()) return;
        final Map<Integer, Integer> taskFeatureIds = new LinkedHashMap<>();
        for (final Object task : HiddenTaskApi.getTasks(service, displayId)) {
            final Integer taskId = Integer.valueOf(
                    HiddenTaskApi.getTaskId(task));
            taskFeatureIds.put(
                    taskId,
                    Integer.valueOf(HiddenTaskApi.getTaskDisplayAreaFeatureId(task)));
        }
        for (final Map.Entry<Integer, TaskDisplayAreaHandle> entry
                : new ArrayList<>(mPlanes.entrySet())) {
            final Integer featureId = taskFeatureIds.get(entry.getKey());
            if (featureId != null && featureId < 0) {
                throw new IllegalStateException("Unknown display area for fullscreen task " + entry.getKey());
            }
            if (mUnconfirmedPlanes.contains(entry.getValue())) {
                if (featureId == null
                        || featureId.intValue() != entry.getValue().featureId()) {
                    final TaskDisplayAreaHandle plane = entry.getValue();
                    final Integer anchor = mPlaneAnchorTaskIds.get(plane);
                    final Integer anchorFeature = taskFeatureIds.get(anchor);
                    if (anchorFeature == null
                            || anchorFeature.intValue() != plane.featureId()) {
                        throw new IllegalStateException(
                                "fullscreen slot observation is unavailable task="
                                        + entry.getKey());
                    }
                    final List<Integer> children = new ArrayList<>();
                    for (final Map.Entry<Integer, Integer> task
                            : taskFeatureIds.entrySet()) {
                        if (task.getValue() < 0) {
                            throw new IllegalStateException("Cannot verify fullscreen slot membership for task "
                                    + task.getKey());
                        }
                        if (task.getValue().intValue() == plane.featureId()
                                && !task.getKey().equals(anchor)) {
                            children.add(task.getKey());
                        }
                    }
                    if (children.size() > 1) {
                        throw new IllegalStateException(
                                "fullscreen slot has multiple application children="
                                        + children);
                    }
                    mUnconfirmedPlanes.remove(plane);
                    retirePlaneRecord(entry.getKey().intValue());
                    if (children.isEmpty()) {
                        parkPlane(service, plane);
                    } else {
                        retainObservedPlaneChildren(plane, children);
                    }
                    continue;
                }
                mUnconfirmedPlanes.remove(entry.getValue());
            }
            if (featureId == null
                    || featureId.intValue() != entry.getValue().featureId()) {
                removeTask(service, entry.getKey().intValue());
            }
        }
    }

    private void removeTask(final Object service, final int taskId) {
        releasePlane(service, taskId);
    }

    private void cleanupFailedLaunch(
            final Object service,
            final int displayId,
            final int taskId,
            final TaskDisplayAreaHandle plane) {
        mAvailablePlanes.remove(plane);
        try {
            final List<Integer> remainingChildren =
                    unexpectedPlaneChildren(service, displayId, plane);
            if (remainingChildren.isEmpty()) {
                if (mPlanes.get(Integer.valueOf(taskId)) == plane) {
                    retirePlaneRecord(taskId);
                }
                parkPlane(service, plane);
            } else {
                // Only the launch owner has creation provenance. A returned ID
                // or an observed child does not authorize deleting an app task.
                retainObservedPlaneChildren(plane, remainingChildren);
                Log.w(TAG, "reserved fullscreen slot retained after failed "
                        + "launch feature=" + plane.featureId()
                        + " tasks=" + remainingChildren);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not reclaim failed fullscreen launch slot "
                    + "feature=" + plane.featureId(), error);
        }
    }

    private void retainObservedPlaneChildren(
            final TaskDisplayAreaHandle plane,
            final List<Integer> children) {
        if (children.size() == 1) {
            mPlanes.put(children.get(0), plane);
        }
    }

    private List<Integer> unexpectedPlaneChildren(
            final Object service,
            final int displayId,
            final TaskDisplayAreaHandle plane)
            throws ReflectiveOperationException {
        final Integer anchorTaskId = mPlaneAnchorTaskIds.get(plane);
        final List<Integer> taskIds = new ArrayList<>();
        for (final Object task : HiddenTaskApi.getTasks(service, displayId)) {
            final int taskId = HiddenTaskApi.getTaskId(task);
            if (HiddenTaskApi.requireTaskDisplayAreaFeatureId(task)
                            == plane.featureId()
                    && (anchorTaskId == null
                            || taskId != anchorTaskId.intValue())) {
                taskIds.add(Integer.valueOf(taskId));
            }
        }
        return taskIds;
    }

    private void releasePlane(final Object service, final int taskId) {
        final TaskDisplayAreaHandle plane = retirePlaneRecord(taskId);
        if (plane == null) {
            return;
        }
        if (service == null || mDisplayId < 0) {
            return;
        }
        try {
            parkPlane(service, plane);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not park fullscreen slot feature="
                    + plane.featureId(), error);
        }
    }

    private void parkPlane(
            final Object service,
            final TaskDisplayAreaHandle plane)
            throws ReflectiveOperationException {
        if (mUnconfirmedPlanes.contains(plane)) {
            throw new IllegalStateException("fullscreen slot submission is unconfirmed");
        }
        requirePlaneAnchor(service, mDisplayId, plane);
        requireEmptyPlane(service, mDisplayId, plane);
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        windowing.setFocusable(transaction, plane.token(), false);
        windowing.reorder(transaction, plane.token(), false);
        // Commit hierarchy state before restoring explicit organizer layers.
        ShellWindowTransitionExecutor.applySynchronized(
                service, transactionClass, transaction);
        if (!mAvailablePlanes.contains(plane)) {
            mAvailablePlanes.add(plane);
        }
        // Include the newly idle plane in this same surface commit; otherwise
        // its native layer can still cover the retained fullscreen background.
        applySurfaceLayers(mCommittedPlaneLayers, mPlanes);
    }

    private void requireEmptyPlane(
            final Object service,
            final int displayId,
            final TaskDisplayAreaHandle plane) throws ReflectiveOperationException {
        final List<Integer> children = unexpectedPlaneChildren(service, displayId, plane);
        if (!children.isEmpty()) {
            mAvailablePlanes.remove(plane);
            retainObservedPlaneChildren(plane, children);
            throw new IllegalStateException(
                    "fullscreen slot is occupied feature=" + plane.featureId()
                            + " tasks=" + children);
        }
    }

    private TaskDisplayAreaHandle retirePlaneRecord(final int taskId) {
        mPlaneOrder.remove(Integer.valueOf(taskId));
        mRestoreScales.remove(taskId);
        final TaskDisplayAreaHandle plane =
                mPlanes.remove(Integer.valueOf(taskId));
        return plane;
    }

    private void rememberFreeformScale(final int taskId, final Object task)
            throws ReflectiveOperationException {
        if (!FrameworkWindowGeometry.adapted()
                || HiddenTaskApi.getTaskWindowingMode(task) != WINDOWING_MODE_FREEFORM) return;
        final float scale = FrameworkWindowGeometry.scale(task, WINDOWING_MODE_FREEFORM);
        if (TaskWindowGeometry.validScale(scale)) mRestoreScales.put(taskId, scale);
        else mRestoreScales.remove(taskId);
    }

    @Override
    public synchronized void close() {
        final Object service = mService;
        final int displayId = mDisplayId;
        for (final Map.Entry<Integer, TaskDisplayAreaHandle> entry
                : new ArrayList<>(mPlanes.entrySet())) {
            final Integer taskId = entry.getKey();
            final TaskDisplayAreaHandle plane = entry.getValue();
            if (service != null && displayId >= 0) {
                try {
                    plane.detachChildTask(service, displayId, taskId);
                } catch (ReflectiveOperationException | RuntimeException error) {
                    Log.w(TAG, "could not detach fullscreen plane task="
                            + taskId, error);
                }
            }
        }
        for (final TaskDisplayAreaHandle plane
                : new ArrayList<>(mPlaneSeparators.keySet())) {
            if (service != null && displayId >= 0) {
                final Integer anchorId = mPlaneAnchorTaskIds.get(plane);
                final boolean removed = plane.closeIfOnlyOwnedChildren(
                        service,
                        displayId,
                        anchorId == null ? Collections.emptySet() : Collections.singleton(anchorId));
                if (removed) {
                    mLaunchGuard.remove(plane.featureId());
                    final FrameworkRootTaskApi.Root separator = mPlaneSeparators.remove(plane);
                    if (separator != null) { removeSeparator(service, separator); }
                }
            }
        }
        removeRetiredAnchors(service, mPlaneAnchorTaskIds);
        mLaunchGuard.clear();
        mPlaneSeparators.clear();
        mPlanes.clear();
        mRestoreScales.clear();
        mPlaneAnchorTaskIds.clear();
        mAvailablePlanes.clear();
        mUnconfirmedPlanes.clear();
        mPlaneOrder.clear();
        mCommittedPlaneLayers.clear();
        mService = null;
        mNextPlaneSlotId = 0;
        mConcealedForShowDesktop = false;
    }

    private static void removeSeparator(final Object service, final FrameworkRootTaskApi.Root separator) {
        try {
            if (!separator.close(service)) {
                throw new IllegalStateException("separator removal rejected task=" + separator.taskId);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not remove fullscreen separator task=" + separator.taskId, error);
        }
    }

    private static void removeRetiredAnchors(Object service, Map<TaskDisplayAreaHandle, Integer> anchors) {
        if (service == null || anchors.isEmpty()) return;
        Map<Integer, TaskDisplayAreaHandle> remaining = new LinkedHashMap<>();
        anchors.forEach((plane, id) -> remaining.put(id, plane));
        try {
            // These Activities launch as the shell service caller, never as a guest task's profile.
            final int launchUser = FrameworkUserApi.processUserId();
            for (final Object task : HiddenTaskApi.getAllTasks(service)) {
                int id = HiddenTaskApi.getTaskId(task);
                TaskDisplayAreaHandle plane = remaining.remove(id);
                if (plane == null) continue;
                int feature = HiddenTaskApi.getTaskDisplayAreaFeatureId(task);
                if (plane.isClosed() || (feature >= 0 && feature != plane.featureId())) {
                    removeMatchingAnchor(service, task, id, launchUser);
                }
            }
            // A detached task may exist only in Recents, still reporting the old
            // area. Absence from running tasks alone does not authorize removal.
            remaining.values().removeIf(plane -> !plane.isClosed());
            if (remaining.isEmpty()) return;
            for (Object recent : HiddenTaskApi.getRecentTasksIncludingExcluded(service, launchUser)) {
                int id = HiddenTaskApi.getTaskId(recent);
                if (remaining.remove(id) != null) removeMatchingAnchor(service, recent, id, launchUser);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not inspect retired fullscreen anchors=" + anchors.values(), error);
        }
    }

    private static void removeMatchingAnchor(Object service, Object task, int id, int launchUser) {
        if (HiddenTaskApi.getTaskUserId(task) != launchUser
                || !TaskAreaBackstopActivity.isBackstopComponent(HiddenTaskApi.getTaskComponent(task))) return;
        try {
            if (!TaskControlCommand.removeTask(service, id)) Log.w(TAG, "could not remove fullscreen anchor task=" + id);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "could not remove fullscreen anchor task=" + id, error);
        }
    }
}
