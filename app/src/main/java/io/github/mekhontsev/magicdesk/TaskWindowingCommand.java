package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.graphics.Rect;

@SuppressLint({"BlockedPrivateApi", "PrivateApi"})
public final class TaskWindowingCommand {
    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private static final int WINDOWING_MODE_FREEFORM = 5;

    private TaskWindowingCommand() {
    }

    static void validateGeometry(int displayId, int[] taskIds, Rect[] bounds) {
        if (displayId < 0 || taskIds == null || bounds == null
                || taskIds.length == 0 || taskIds.length != bounds.length) {
            throw new IllegalArgumentException("invalid geometry plan");
        }
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (int i = 0; i < taskIds.length; i++) {
            if (taskIds[i] < 0 || !seen.add(taskIds[i]) || bounds[i] == null
                    || bounds[i].right <= bounds[i].left || bounds[i].bottom <= bounds[i].top) {
                throw new IllegalArgumentException("invalid geometry placement");
            }
        }
    }

    /** Places freeform windows at {@code bounds}; see {@link #resizeBounds(Object, int, int[], Rect[], FramedWindows)}. */
    static void resizeBounds(Object service, int displayId, int[] taskIds, Rect[] bounds)
            throws ReflectiveOperationException {
        resizeBounds(service, displayId, taskIds, bounds, null);
    }

    /**
     * Places windows at window {@code bounds} in one transition: each window that {@code framed}
     * frames through its frame, which moves its root, frame and application together, and each
     * other window as freeform task geometry. The other windows are validated before the
     * transaction is built, so a stale target moves no window. A single freeform window without
     * firmware geometry keeps Android's own resize.
     */
    static void resizeBounds(Object service, int displayId, int[] taskIds, Rect[] bounds,
            FramedWindows framed) throws ReflectiveOperationException {
        validateGeometry(displayId, taskIds, bounds);
        boolean[] frames = new boolean[taskIds.length];
        boolean anyFramed = false;
        for (int i = 0; i < taskIds.length; i++) {
            frames[i] = framed != null && framed.frames(taskIds[i]);
            anyFramed |= frames[i];
        }
        boolean nativeResize = !anyFramed && taskIds.length == 1 && !FrameworkWindowGeometry.adapted();
        if (nativeResize) {
            Object task = HiddenTaskApi.requireTask(service, displayId, taskIds[0]);
            requireFreeform(task);
            HiddenTaskApi.resizeTaskBounds(service, task, bounds[0]);
            return;
        }
        FrameworkWindowCommitBarrier.awaitSystemTransitions();
        final var tasks = new HiddenTaskApi.DisplayTasks(service, displayId);
        Object[] tokens = new Object[taskIds.length];
        FrameworkWindowGeometry.Plan[] geometry = new FrameworkWindowGeometry.Plan[taskIds.length];
        for (int i = 0; i < taskIds.length; i++) {
            if (frames[i]) continue;
            Object task = tasks.require(taskIds[i]);
            requireFreeform(task);
            tokens[i] = HiddenTaskApi.getTaskToken(task);
            geometry[i] = FrameworkWindowGeometry.plan(task, bounds[i]);
        }
        FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
        Object transaction = windowing.newTransaction();
        for (int i = 0; i < taskIds.length; i++) {
            if (!frames[i]) {
                geometry[i].apply(windowing, transaction, tokens[i]);
            } else if (!framed.addPlacement(taskIds[i], bounds[i], windowing, transaction)) {
                throw new IllegalStateException("framed window lost its frame");
            }
        }
        submitGeometry(displayId, windowing, transaction);
    }

    private static void requireFreeform(Object task) throws ReflectiveOperationException {
        if (HiddenTaskApi.getTaskWindowingMode(task) != WINDOWING_MODE_FREEFORM) {
            throw new IllegalStateException("geometry target is no longer freeform");
        }
    }

    private static void submitGeometry(int displayId, FrameworkWindowingApi windowing, Object transaction)
            throws ReflectiveOperationException {
        // Organized task surfaces belong to WMShell even for bounds-only changes.
        // A draw-sync callback can leave their position and input regions stale.
        ShellWindowTransitionExecutor.startForShellAdoption(displayId,
                ShellWindowTransitionExecutor.SystemTransition.CHANGE,
                windowing.transactionClass(), transaction, "place-desktop-windows");
        FrameworkWindowCommitBarrier.awaitSystemTransitions();
    }

    static boolean normalizeTaskScale(Object service, FrameworkTaskSnapshot expected, float retainedScale)
            throws ReflectiveOperationException {
        if (!FrameworkWindowGeometry.adapted()
                || !PlatformDrivers.current().windowing().hasNativeScaleCommit()
                || !NativeWindowScaleCorrection.eligible(expected)
                || !TaskWindowGeometry.validScale(retainedScale)) {
            throw new IllegalArgumentException("native scale correction unavailable");
        }
        FrameworkWindowCommitBarrier.awaitSystemTransitions();
        FrameworkTaskSnapshot current = FrameworkTaskSnapshotSource.findTask(
                service, expected.displayId, expected.taskId);
        if (!NativeWindowScaleCorrection.matches(expected, current)) return false;
        Object token = HiddenTaskApi.getTaskToken(current.task);
        FrameworkWindowGeometry.Plan geometry = FrameworkWindowGeometry.plan(
                current.task, expected.bounds, retainedScale);
        FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
        android.os.IBinder identity = windowing.tokenIdentity(token);
        if (identity == null) throw new IllegalStateException("task identity unavailable");
        Object transaction = windowing.newTransaction();
        geometry.apply(windowing, transaction, token);
        PlatformWindowingDriver.TaskScalePeer peer = PlatformDrivers.current().windowing()
                .taskScalePeer(expected.taskId);
        return TaskScaleSynchronization.apply(peer, expected.windowScale, retainedScale,
                new TaskScaleSynchronization.Geometry() {
                    private FrameworkTaskSnapshot owned() throws ReflectiveOperationException {
                        FrameworkTaskSnapshot task = FrameworkTaskSnapshotSource.findTask(
                                service, expected.displayId, expected.taskId);
                        return NativeWindowScaleCorrection.eligible(task)
                                && NativeWindowScaleCorrection.sameIdentity(expected, task)
                                && identity.equals(windowing.tokenIdentity(HiddenTaskApi.getTaskToken(task.task)))
                                ? task : null;
                    }

                    @Override public boolean isCurrent() throws ReflectiveOperationException {
                        return NativeWindowScaleCorrection.matches(expected, owned());
                    }

                    @Override public void commit() throws ReflectiveOperationException {
                        submitGeometry(expected.displayId, windowing, transaction);
                        FrameworkTaskSnapshot task = owned();
                        if (task == null || task.windowScale != retainedScale
                                || !task.logicalBounds.equals(geometry.logicalBounds)) {
                            throw new IllegalStateException("native resize geometry did not converge");
                        }
                    }

                    @Override public float committedScale() throws ReflectiveOperationException {
                        FrameworkTaskSnapshot task = owned();
                        return task == null ? Float.NaN : task.windowScale;
                    }
                });
    }

    public static void main(final String[] args) {
        try {
            if (args.length == 7 && "freeform".equals(args[0])) {
                setFreeform(TaskWindowArguments.id(args[1], "display id"),
                        TaskWindowArguments.id(args[2], "task id"), TaskWindowArguments.bounds(args, 3));
                return;
            }
            if (args.length == 4 && "minimize".equals(args[0])) {
                minimize(TaskWindowArguments.id(args[1], "display id"),
                        TaskWindowArguments.id(args[2], "task id"),
                        TaskWindowArguments.id(args[3], "focus task id"));
                return;
            }
            if (args.length >= 3 && "focus".equals(args[0])) {
                focus(TaskWindowArguments.id(args[1], "display id"), args);
                return;
            }
            System.err.println("usage: TaskWindowingCommand "
                    + "<freeform display task left top right bottom"
                    + "|minimize display task focus-task"
                    + "|focus display task...>");
            System.exit(64);
        } catch (ReflectiveOperationException | RuntimeException e) {
            final Throwable cause = FailureDiagnostics.deepest(e);
            System.err.println("task windowing command failed: " + cause);
            System.exit(1);
        }
    }

    private static void setFreeform(final int displayId, final int taskId,
            final Rect bounds)
            throws ReflectiveOperationException {
        ShellPreparedTaskTransition.applyFreeform(
                HiddenTaskApi.getService(),
                displayId,
                taskId,
                bounds);
        System.out.println("task-freeform=" + taskId);
    }

    private static void minimize(final int displayId, final int taskId,
            final int focusTaskId)
            throws ReflectiveOperationException {
        if (taskId == focusTaskId) {
            throw new IllegalArgumentException("minimized and focused task match");
        }
        final Object service = HiddenTaskApi.getService();
        // A window moves back as a whole, with the frame of a framed window.
        final Object taskToken = HiddenTaskApi.requireWindowRootToken(
                service, displayId, taskId);
        final Object focusTaskToken = HiddenTaskApi.requireTaskToken(
                service, displayId, focusTaskId);
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        windowing.reorder(transaction, taskToken, false);
        windowing.reorder(transaction, focusTaskToken, true, true);
        ShellWindowTransitionExecutor.startForShellAdoption(
                displayId, ShellWindowTransitionExecutor.SystemTransition.TO_FRONT,
                transactionClass, transaction, "select-minimize-successor");
        FrameworkWindowCommitBarrier.awaitSystemTransitions();
        System.out.println("task-minimized=" + taskId
                + " focused=" + focusTaskId);
    }

    private static void focus(
            final int displayId,
            final String[] args) throws ReflectiveOperationException {
        final int[] taskIds = new int[args.length - 2];
        for (int index = 0; index < taskIds.length; index++) {
            taskIds[index] = TaskWindowArguments.id(args[index + 2], "task id");
        }
        focusTasks(HiddenTaskApi.getService(), displayId, taskIds);
        System.out.println("task-stack-focused=" + taskIds.length);
    }

    static void focusTasks(
            final Object service,
            final int displayId,
            final int[] taskIds) throws ReflectiveOperationException {
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        focusTasks(service, displayId, taskIds, transactionClass, transaction);
    }

    static void focusTasks(
            final Object service,
            final int displayId,
            final int[] taskIds,
            final Class<?> transactionClass,
            final Object transaction) throws ReflectiveOperationException {
        final Object target = addFocusOperations(service, displayId, taskIds, transaction, true);
        ShellWindowTransitionExecutor.applySelection(
                service, displayId, transactionClass, transaction,
                HiddenTaskApi.getTaskWindowingMode(target));
    }

    static void focusTasksWithinCurrentParent(
            final Object service,
            final int displayId,
            final int[] taskIds) throws ReflectiveOperationException {
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        focusTasksWithinCurrentParent(
                service, displayId, taskIds, transactionClass, transaction);
    }

    static void focusTasksWithinCurrentParent(
            final Object service,
            final int displayId,
            final int[] taskIds,
            final Class<?> transactionClass,
            final Object transaction) throws ReflectiveOperationException {
        addFocusOperations(service, displayId, taskIds, transaction, false);
        // Child-only repair retains parent and surface ordering.
        ShellWindowTransitionExecutor.applyAtomic(service, transactionClass, transaction);
    }

    private static Object addFocusOperations(
            final Object service, final int displayId, final int[] taskIds,
            final Object transaction, final boolean includeParents) throws ReflectiveOperationException {
        if (taskIds == null || taskIds.length == 0) {
            throw new IllegalArgumentException("missing tasks to focus");
        }
        final var tasks = new HiddenTaskApi.DisplayTasks(service, displayId);
        final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
        Object target = null;
        for (final int taskId : taskIds) {
            target = tasks.require(taskId);
            windowing.reorder(transaction, HiddenTaskApi.getTaskToken(target), true, includeParents);
        }
        return target;
    }

    static void focusFullscreenTask(
            final Object service,
            final int displayId,
            final int taskId) throws ReflectiveOperationException {
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        final Object task = HiddenTaskApi.requireTask(
                service, displayId, taskId);
        final Object taskToken = HiddenTaskApi.getTaskToken(task);
        final int currentMode = HiddenTaskApi.getTaskWindowingMode(task);
        if (currentMode != WINDOWING_MODE_FULLSCREEN) {
            windowing.setWindowingMode(
                    transaction, taskToken, WINDOWING_MODE_FULLSCREEN);
            windowing.setBounds(transaction, taskToken, new Rect());
        }
        windowing.reorder(transaction, taskToken, true, true);
        ShellWindowTransitionExecutor.startForShellAdoption(
                displayId,
                ShellWindowTransitionExecutor.SystemTransition.TO_FRONT,
                transactionClass,
                transaction,
                "focus-fullscreen-task");
    }

    static boolean normalizeFullscreenTask(
            final Object service,
            final int displayId,
            final Object task,
            final boolean refreshCaption) throws ReflectiveOperationException {
        if (task == null) {
            throw new IllegalArgumentException("task is required");
        }
        final int taskId = HiddenTaskApi.getTaskId(task);
        final int originalMode = HiddenTaskApi.getTaskWindowingMode(task);
        if (originalMode == WINDOWING_MODE_FULLSCREEN) {
            return false;
        }
        final FrameworkWindowGeometry.Plan originalGeometry = FrameworkWindowGeometry.capture(task);
        final int captionSourceId = refreshCaption
                ? TaskCaptionInsetsRefresher.captureCaptionSourceId(taskId)
                : TaskLocalInsetsSourceParser.NO_SOURCE_ID;
        boolean hidden = false;
        try {
            // Hide without consuming the mode boundary. The reveal is then a
            // real freeform-to-fullscreen WMShell transition, which replaces
            // the old surface and caption instead of updating only task state.
            hidden = true;
            ShellPreparedTaskTransition.hideCurrentTask(
                    service, displayId, taskId);
            ShellPreparedTaskTransition.showPreparedFullscreen(
                    service, displayId, taskId);
            TaskFullscreenTransitionCommand.awaitFullscreen(
                    service, displayId, taskId);
            hidden = false;
            TaskFullscreenTransitionCommand.refreshCaptionIfRequested(
                    service,
                    displayId,
                    taskId,
                    refreshCaption,
                    captionSourceId);
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            if (hidden) {
                try {
                    ShellPreparedTaskTransition.restorePreparedTask(
                            service,
                            displayId,
                            taskId,
                            originalMode,
                            originalGeometry);
                } catch (ReflectiveOperationException
                        | RuntimeException restoreError) {
                    error.addSuppressed(restoreError);
                }
            }
            throw error;
        }
    }

    /** The windows that MagicDesk frames, which their frames place in a caller's transaction. */
    interface FramedWindows {
        /** Whether MagicDesk frames {@code taskId}'s window, which its frame then places. */
        boolean frames(int taskId);

        /**
         * Adds the move of {@code taskId}'s window to window {@code bounds} to {@code transaction}
         * when MagicDesk frames it; its frame keeps its windowing mode and root. False otherwise.
         */
        boolean addPlacement(int taskId, Rect bounds, FrameworkWindowingApi windowing,
                Object transaction) throws ReflectiveOperationException;
    }

    /**
     * Restores Desktop windows, listed back to front, at window {@code bounds} in one transition:
     * a window that MagicDesk frames through {@code framed}, any other as a freeform window. Each
     * moves to the top in turn, a framed window with its root, so the last is the top window.
     */
    static void restoreLayout(
            final Object service,
            final int displayId,
            final int[] taskIds,
            final Rect[] bounds,
            final FramedWindows framed) throws ReflectiveOperationException {
        validateGeometry(displayId, taskIds, bounds);
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = windowing.newTransaction();
        final boolean[] freeform = new boolean[taskIds.length];
        final var tasks = new HiddenTaskApi.DisplayTasks(service, displayId);
        for (int index = 0; index < taskIds.length; index++) {
            final Object task = tasks.require(taskIds[index]);
            final Object taskToken = HiddenTaskApi.getTaskToken(task);
            if (framed == null || !framed.addPlacement(
                    taskIds[index], bounds[index], windowing, transaction)) {
                freeform[index] = true;
                windowing.setWindowingMode(
                        transaction, taskToken, WINDOWING_MODE_FREEFORM);
                FrameworkWindowGeometry.plan(task, bounds[index])
                        .apply(windowing, transaction, taskToken);
                windowing.setForceTranslucent(transaction, taskToken, false);
                TaskCaptionInsetsCommand.addCaptionInsetOperation(
                        transaction,
                        taskToken,
                        false);
            }
            windowing.reorder(transaction, taskToken, true, true);
        }
        // Finalize all restored windows in one transition. Independent task
        // moves can otherwise settle out of order and overwrite each other's
        // freeform state on physical projection displays.
        ShellWindowTransitionExecutor.startForShellAdoption(
                displayId,
                ShellWindowTransitionExecutor.SystemTransition.CHANGE,
                transactionClass,
                transaction,
                "restore-desktop-tasks");
        // EVENT_WAIT: WM transition and input commit; a timeout throws and fails the restore.
        FrameworkWindowCommitBarrier.awaitSystemTransitions();
        for (int index = 0; index < taskIds.length; index++) {
            if (!freeform[index]) {
                continue;
            }
            FrameworkWindowGeometry.finishPlacement(service, displayId, taskIds[index], bounds[index]);
            TaskDisplayAreaLaunchCommand.waitForTaskFreeformBounds(
                    service, displayId, taskIds[index], bounds[index]);
        }
    }

}
