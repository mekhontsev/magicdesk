package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.view.Display;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Launches or moves a live task into its requested desktop hierarchy. */
@SuppressLint({"BlockedPrivateApi", "PrivateApi"})
public final class TaskDisplayAreaLaunchCommand {
    interface TaskIdSource {
        void onBeforeLaunch(TaskLaunchBaseline baseline);

        void awaitTaskHint(long timeoutMillis);
        int singleTaskHint();
        boolean acceptsTask(FrameworkTaskSnapshot task);
        void onTaskReady(FrameworkTaskSnapshot task);
    }

    static final class TaskLaunchBaseline {
        final Set<Integer> targetDisplayTaskIds;
        final Set<Integer> allTaskIds;

        TaskLaunchBaseline(
                final Set<Integer> targetDisplayTaskIds,
                final Set<Integer> allTaskIds) {
            if (targetDisplayTaskIds == null || allTaskIds == null
                    || !allTaskIds.containsAll(targetDisplayTaskIds)) {
                throw new IllegalArgumentException(
                        "invalid pre-launch task baseline");
            }
            this.targetDisplayTaskIds = immutableIds(targetDisplayTaskIds);
            this.allTaskIds = immutableIds(allTaskIds);
        }

        private static Set<Integer> immutableIds(final Set<Integer> taskIds) {
            return Collections.unmodifiableSet(new HashSet<>(taskIds));
        }
    }

    interface ActivityStarter {
        void start(ActivityOptions options) throws ReflectiveOperationException;
    }

    private static final String PACKAGE_NAME =
            BuildConfig.APPLICATION_ID;
    private static final String ACTIVITY_CLASS =
            "io.github.mekhontsev.magicdesk.DesktopSelfTestActivity";
    private static final String BROWSER_ACTIVITY_CLASS =
            "io.github.mekhontsev.magicdesk.DesktopSelfTestBrowserActivity";
    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private static final int WINDOWING_MODE_FREEFORM = 5;
    private static final long TASK_TIMEOUT_MILLIS = 5_000L;
    private static final int FAILURE_MESSAGE_LIMIT = 500;

    private TaskDisplayAreaLaunchCommand() {
    }

    static Intent createSelfTestIntent(
            final int displayId,
            final String token,
            final boolean browser,
            final DesktopSelfTestFixtureAppearance appearance) {
        if (displayId < 0 || token == null || appearance == null) {
            throw new IllegalArgumentException("invalid self-test launch");
        }
        final Intent intent = new Intent()
                .setComponent(new ComponentName(
                        PACKAGE_NAME,
                        browser ? BROWSER_ACTIVITY_CLASS : ACTIVITY_CLASS))
                .setData(Uri.parse("magicdesk-self-test:" + token))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT
                        | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        | Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra(DesktopSelfTestActivity.EXTRA_DISPLAY_ID, displayId)
                .putExtra(DesktopSelfTestActivity.EXTRA_TOKEN, token)
                .putExtra(
                        DesktopSelfTestActivity.EXTRA_ALLOW_DISPLAY_MOVE,
                        true);
        appearance.putInto(intent);
        return intent;
    }

    static String createMoveCommand(
            final int taskId,
            final int sourceDisplayId,
            final int targetDisplayId,
            final Rect bounds,
            final int densityDpi) {
        return createMoveCommand(
                taskId,
                sourceDisplayId,
                targetDisplayId,
                bounds,
                null,
                densityDpi);
    }

    static String createObservedMoveCommand(
            final int taskId,
            final int sourceDisplayId,
            final int targetDisplayId,
            final Rect bounds,
            final DesktopTransitionSurfaceProbe.Reference reference,
            final int densityDpi) {
        if (reference == null) {
            throw new IllegalArgumentException("surface reference is required");
        }
        return createMoveCommand(
                taskId,
                sourceDisplayId,
                targetDisplayId,
                bounds,
                reference,
                densityDpi);
    }

    private static String createMoveCommand(
            final int taskId,
            final int sourceDisplayId,
            final int targetDisplayId,
            final Rect bounds,
            final DesktopTransitionSurfaceProbe.Reference reference,
            final int densityDpi) {
        if (taskId < 0 || sourceDisplayId < 0 || targetDisplayId < 0
                || !hasExplicitBounds(bounds)) {
            throw new IllegalArgumentException("invalid task move");
        }
        return AppProcessCommand.run(
                TaskDisplayAreaLaunchCommand.class.getName(),
                (reference == null ? "move " : "move-observed ") + taskId
                        + " " + sourceDisplayId
                        + " " + targetDisplayId
                        + " " + TaskWindowArguments.bounds(bounds)
                        + " " + densityDpi
                        + (reference == null
                                ? "" : " " + reference.commandArguments()));
    }

    public static void main(final String[] args) {
        final boolean app = args.length == 7 && "app".equals(args[0]);
        final boolean move = args.length == 9 && "move".equals(args[0]);
        final boolean observedMove = args.length == 13
                && "move-observed".equals(args[0]);
        final boolean taskMove = move || observedMove;
        if (!app && !taskMove) {
            System.err.println("usage: TaskDisplayAreaLaunchCommand "
                    + "app <display-id> <intent-uri> "
                    + "<left> <top> <right> <bottom> | "
                    + "move|move-observed <task-id> <source-display-id> "
                    + "<target-display-id> <left> <top> <right> <bottom>"
                    + " <density-dpi>"
                    + " [<capture-display-id> <x> <y> <baseline-color>]");
            System.exit(64);
            return;
        }

        try {
            final int taskIdArgument = taskMove
                    ? TaskWindowArguments.id(args[1], "task id") : -1;
            final int sourceDisplayId = taskMove
                    ? TaskWindowArguments.id(args[2], "source display id")
                    : -1;
            final int displayId = TaskWindowArguments.id(
                    args[taskMove ? 3 : 1], "display id");
            final Rect bounds = TaskWindowArguments.bounds(
                    args, taskMove ? 4 : 3);
            final int densityDpi = taskMove
                    ? Integer.parseInt(args[8])
                    : DesktopTaskDensity.UNCHANGED;
            if (!DesktopTaskDensity.isValid(densityDpi)) {
                throw new IllegalArgumentException("invalid task density");
            }
            final DesktopTransitionSurfaceProbe.Reference surfaceReference =
                    observedMove
                            ? DesktopTransitionSurfaceProbe.Reference
                                    .parse(args, 9)
                            : null;
            final Object service = HiddenTaskApi.getService();
            final int taskId;
            DesktopTransitionSurfaceProbe.Result transitionObservation = null;
            if (app) {
                final Intent intent = createAppIntent(args[2]);
                taskId = launchTask(
                        service,
                        displayId,
                        intent,
                        intent.getComponent().getPackageName(),
                        bounds,
                        null,
                        true);
                // Keep the desktop surface visible until the cold task has
                // drawn its first freeform frame.
                ShellPreparedTaskTransition.revealFreeform(
                        service, displayId, taskId, bounds);
                waitForTaskWindowingMode(
                        service,
                        displayId,
                        taskId,
                        WINDOWING_MODE_FREEFORM);
            } else {
                transitionObservation = moveExistingTask(
                        service,
                        taskIdArgument,
                        sourceDisplayId,
                        displayId,
                        bounds,
                        surfaceReference,
                        densityDpi);
                taskId = taskIdArgument;
            }
            System.out.print(taskMove
                    ? moveReport(taskId, transitionObservation)
                    : "task-display-area-launch=" + taskId + "\n");
        } catch (ReflectiveOperationException | RuntimeException error) {
            System.err.println("freeform task transition failed: "
                    + usefulMessage(error));
            System.err.println("transition-context: "
                    + transitionContext(args));
            System.err.println("transition-causes: "
                    + causeChain(error));
            System.exit(1);
        }
    }

    /**
     * The report of a running task's transfer to a window of another display, which its callers
     * read: the surface observation when one was requested, then the moved task.
     */
    static String moveReport(
            final int taskId,
            final DesktopTransitionSurfaceProbe.Result observation) {
        final StringBuilder report = new StringBuilder();
        if (observation != null) {
            report.append("transition-surface-changed=")
                    .append(observation.surfaceChanged).append('\n');
            report.append("transition-pixels=")
                    .append(String.join(",", observation.samples)).append('\n');
            if (!observation.error.isEmpty()) {
                report.append("transition-probe-error=")
                        .append(observation.error.replace('\n', ' ')).append('\n');
            }
        }
        return report.append("task-freeform-move=").append(taskId).append('\n').toString();
    }

    static int launchTask(
            final Object service,
            final int displayId,
            final Intent intent,
            final String expectedPackage,
            final Rect bounds,
            final Object areaToken,
            final boolean launchBehind)
            throws ReflectiveOperationException {
        return launchTask(
                service,
                displayId,
                intent,
                expectedPackage,
                bounds,
                areaToken,
                launchBehind,
                null);
    }

    static int launchTask(
            final Object service,
            final int displayId,
            final Intent intent,
            final String expectedPackage,
            final Rect bounds,
            final Object areaToken,
            final boolean launchBehind,
            final TaskIdSource taskIdSource)
            throws ReflectiveOperationException {
        return launchTask(
                service,
                displayId,
                expectedPackage,
                bounds,
                areaToken,
                launchBehind,
                taskIdSource,
                options -> launchActivity(service, intent, options));
    }

    static int launchPendingIntentTask(
            final Object service,
            final int displayId,
            final String expectedPackage,
            final PendingIntent pendingIntent,
            final Rect bounds,
            final Object areaToken,
            final boolean launchBehind,
            final TaskIdSource taskIdSource,
            final IActivityLaunchCallback activityLauncher)
            throws ReflectiveOperationException {
        if (pendingIntent == null || activityLauncher == null) {
            throw new IllegalArgumentException(
                    "pending intent and activity launcher are required");
        }
        return launchTask(
                service,
                displayId,
                expectedPackage,
                bounds,
                areaToken,
                launchBehind,
                taskIdSource,
                options -> sendPendingIntent(
                        activityLauncher, pendingIntent, options));
    }

    static int launchCreatorAuthorizedPendingIntentTask(
            final Object service,
            final int displayId,
            final String expectedPackage,
            final PendingIntent pendingIntent,
            final Rect bounds,
            final Object areaToken,
            final boolean launchBehind,
            final TaskIdSource taskIdSource)
            throws ReflectiveOperationException {
        if (pendingIntent == null) {
            throw new IllegalArgumentException("pending intent is required");
        }
        return launchTask(
                service,
                displayId,
                expectedPackage,
                bounds,
                areaToken,
                launchBehind,
                taskIdSource,
                options -> sendCreatorAuthorizedPendingIntent(
                        pendingIntent, options));
    }

    private static int launchTask(
            final Object service,
            final int displayId,
            final String expectedPackage,
            final Rect bounds,
            final Object areaToken,
            final boolean launchBehind,
            final TaskIdSource taskIdSource,
            final ActivityStarter starter)
            throws ReflectiveOperationException {
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(displayId);
        options.setLaunchBounds(bounds);
        if (areaToken != null) {
            FrameworkActivityLaunchApi.setTaskDisplayArea(options, areaToken);
        }
        FrameworkActivityLaunchApi.setWindowingMode(options, WINDOWING_MODE_FREEFORM);
        FrameworkActivityLaunchApi.setActivityType(options, FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD);
        if (launchBehind) {
            FrameworkActivityLaunchApi.avoidMoveToFront(options);
        }
        final TaskLaunchBaseline baseline = taskBaselineBeforeLaunch(
                service, displayId);
        prepareTaskIdSource(taskIdSource, baseline);
        // The task token does not exist yet. Staged callers keep the provisional
        // root behind the desktop and publish its final geometry after the
        // token is known; other callers can rely on these launch options alone.
        starter.start(options);
        final int taskId = waitForTask(
                service,
                displayId,
                expectedPackage,
                baseline.targetDisplayTaskIds,
                taskIdSource);
        if (!launchBehind) FrameworkWindowGeometry.finishPlacement(service, displayId, taskId, bounds);
        return taskId;
    }

    static int launchFullscreenTask(
            final Object service,
            final int displayId,
            final Intent intent,
            final String expectedPackage) throws ReflectiveOperationException {
        return launchFullscreenTask(
                service,
                displayId,
                intent,
                expectedPackage,
                null,
                FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD);
    }

    static int launchFullscreenTask(
            final Object service,
            final int displayId,
            final Intent intent,
            final String expectedPackage,
            final Object areaToken) throws ReflectiveOperationException {
        return launchFullscreenTask(
                service,
                displayId,
                intent,
                expectedPackage,
                areaToken,
                null);
    }

    static int launchFullscreenTask(
            final Object service,
            final int displayId,
            final Intent intent,
            final String expectedPackage,
            final Object areaToken,
            final TaskIdSource taskIdSource)
            throws ReflectiveOperationException {
        if (intent == null || intent.getComponent() == null) {
            throw new IllegalArgumentException(
                    "fullscreen launch requires an explicit target");
        }
        return launchFullscreenTask(
                service,
                displayId,
                expectedPackage,
                areaToken,
                FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD,
                taskIdSource,
                options -> launchActivity(service, intent, options));
    }

    static int launchFullscreenTask(
            final Object service,
            final int displayId,
            final Intent intent,
            final String expectedPackage,
            final Object areaToken,
            final int activityType) throws ReflectiveOperationException {
        return launchFullscreenTask(service, displayId, intent, expectedPackage,
                areaToken, activityType, null);
    }

    static int launchFullscreenTask(
            final Object service,
            final int displayId,
            final Intent intent,
            final String expectedPackage,
            final Object areaToken,
            final int activityType,
            final java.util.function.IntConsumer startResultObserver)
            throws ReflectiveOperationException {
        if (intent == null || intent.getComponent() == null) {
            throw new IllegalArgumentException("fullscreen launch requires an explicit target");
        }
        return launchFullscreenTask(service, displayId, expectedPackage, areaToken, activityType,
                null, options -> launchActivity(service, intent, options, startResultObserver));
    }

    static int launchFullscreenTaskBehind(Object service, int displayId, Intent intent, Object areaToken)
            throws ReflectiveOperationException {
        if (intent == null || intent.getComponent() == null) {
            throw new IllegalArgumentException("structural launch requires an explicit target");
        }
        final ActivityOptions options = fullscreenOptions(displayId, areaToken,
                FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD);
        FrameworkActivityLaunchApi.avoidMoveToFront(options);
        final android.os.IBinder cookie = FrameworkActivityLaunchApi.markLaunch(options);
        launchActivity(service, intent, options);
        final Object task = BoundedStateAwaiter.awaitFramework(
                BoundedStateAwaiter.Reason.TASK_APPEARANCE, TASK_TIMEOUT_MILLIS, 50L,
                () -> HiddenTaskApi.findByLaunchCookie(HiddenTaskApi.getTasks(service, displayId), cookie),
                found -> found != null);
        if (task == null) throw new IllegalStateException("structural task did not appear");
        return HiddenTaskApi.getTaskId(task);
    }

    static int launchFullscreenPendingIntentTask(
            final Object service,
            final int displayId,
            final String expectedPackage,
            final PendingIntent pendingIntent,
            final Object areaToken,
            final TaskIdSource taskIdSource,
            final IActivityLaunchCallback activityLauncher)
            throws ReflectiveOperationException {
        if (pendingIntent == null || activityLauncher == null) {
            throw new IllegalArgumentException(
                    "pending intent and activity launcher are required");
        }
        return launchFullscreenTask(
                service,
                displayId,
                expectedPackage,
                areaToken,
                FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD,
                taskIdSource,
                options -> sendPendingIntent(
                        activityLauncher, pendingIntent, options));
    }

    static int launchFullscreenCreatorAuthorizedPendingIntentTask(
            final Object service,
            final int displayId,
            final String expectedPackage,
            final PendingIntent pendingIntent,
            final Object areaToken,
            final TaskIdSource taskIdSource)
            throws ReflectiveOperationException {
        if (pendingIntent == null) {
            throw new IllegalArgumentException("pending intent is required");
        }
        return launchFullscreenTask(
                service,
                displayId,
                expectedPackage,
                areaToken,
                FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD,
                taskIdSource,
                options -> sendCreatorAuthorizedPendingIntent(
                        pendingIntent, options));
    }

    private static int launchFullscreenTask(
            final Object service,
            final int displayId,
            final String expectedPackage,
            final Object areaToken,
            final int activityType,
            final TaskIdSource taskIdSource,
            final ActivityStarter starter)
            throws ReflectiveOperationException {
        final ActivityOptions options = fullscreenOptions(displayId, areaToken, activityType);
        final TaskLaunchBaseline baseline = taskBaselineBeforeLaunch(service, displayId);
        prepareTaskIdSource(taskIdSource, baseline);
        starter.start(options);
        return waitForTask(service, displayId, expectedPackage, baseline.targetDisplayTaskIds, taskIdSource);
    }

    private static ActivityOptions fullscreenOptions(int displayId, Object areaToken, int activityType)
            throws ReflectiveOperationException {
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(displayId);
        if (areaToken != null) {
            FrameworkActivityLaunchApi.setTaskDisplayArea(options, areaToken);
        }
        FrameworkActivityLaunchApi.setWindowingMode(options, WINDOWING_MODE_FULLSCREEN);
        if (activityType != FrameworkTaskSnapshot.ACTIVITY_TYPE_UNDEFINED) {
            FrameworkActivityLaunchApi.setActivityType(options, activityType);
        }
        return options;
    }

    static void launchPendingIntentTaskAction(
            final Object service,
            final int displayId,
            final int taskId,
            final LaunchActivityIdentity identity,
            final PendingIntent pendingIntent,
            final IActivityLaunchCallback activityLauncher)
            throws ReflectiveOperationException {
        if (pendingIntent == null || activityLauncher == null) {
            throw new IllegalArgumentException(
                    "invalid pending intent task target");
        }
        final ActivityOptions options = taskActionOptions(service, displayId, taskId, identity);
        sendPendingIntent(activityLauncher, pendingIntent, options);
    }

    static void launchCreatorAuthorizedPendingIntentTaskAction(
            final Object service,
            final int displayId,
            final int taskId,
            final LaunchActivityIdentity identity,
            final PendingIntent pendingIntent)
            throws ReflectiveOperationException {
        if (pendingIntent == null) {
            throw new IllegalArgumentException(
                    "invalid pending intent task target");
        }
        final ActivityOptions options = taskActionOptions(service, displayId, taskId, identity);
        sendCreatorAuthorizedPendingIntent(pendingIntent, options);
    }

    private static void sendPendingIntent(
            final IActivityLaunchCallback activityLauncher,
            final PendingIntent pendingIntent,
            final ActivityOptions options) throws ReflectiveOperationException {
        AndroidPendingIntentOptions.allowSenderStart(options, true);
        try {
            activityLauncher.sendPendingIntent(
                    pendingIntent, options.toBundle());
        } catch (android.os.RemoteException error) {
            throw new ReflectiveOperationException(
                    "visible activity launcher is unavailable", error);
        }
    }

    private static void sendCreatorAuthorizedPendingIntent(
            final PendingIntent pendingIntent,
            final ActivityOptions options) throws ReflectiveOperationException {
        AndroidPendingIntentOptions.allowSenderStart(options, false);
        try {
            // PendingIntent's creator authorizes the target and URI grants;
            // this shell caller contributes only privileged task options.
            pendingIntent.send(
                    null,
                    0,
                    null,
                    null,
                    null,
                    null,
                    options.toBundle());
        } catch (PendingIntent.CanceledException | RuntimeException error) {
            throw new ReflectiveOperationException(
                    "creator-authorized Activity launch failed", error);
        }
    }

    static void launchTaskAction(
            final Object service,
            final int displayId,
            final int taskId,
            final LaunchActivityIdentity identity,
            final Intent intent) throws ReflectiveOperationException {
        // Shortcut entry activities often redirect and finish immediately.
        // Starting them inside the prepared app task keeps that redirect from
        // becoming a short-lived desktop root task.
        launchActivity(service, intent, taskActionOptions(service, displayId, taskId, identity));
    }

    private static ActivityOptions taskActionOptions(
            final Object service,
            final int displayId,
            final int taskId,
            final LaunchActivityIdentity identity) throws ReflectiveOperationException {
        if (service == null || identity == null || displayId < 0 || taskId < 0) {
            throw new IllegalArgumentException("invalid task action target");
        }
        final Object task = HiddenTaskApi.findTask(service, displayId, taskId);
        if (task == null) throw new IllegalArgumentException("task is unavailable: " + taskId);
        if (!identity.ownsTask(HiddenTaskApi.getTaskUserId(task), HiddenTaskApi.getTaskPackage(task))) {
            throw new IllegalArgumentException("task belongs to a different app or Android profile");
        }
        // A task ID alone still lets Android apply the display's launch defaults.
        // Deliver the action without replacing the prepared task's presentation.
        final ActivityOptions options = existingTaskOptions(displayId,
                HiddenTaskApi.getTaskWindowingMode(task), HiddenTaskApi.readBounds(task), null);
        FrameworkActivityLaunchApi.setTask(options, taskId);
        return options;
    }

    private static void launchActivity(
            final Object service,
            final Intent intent,
            final ActivityOptions options) throws ReflectiveOperationException {
        launchActivity(service, intent, options, null);
    }

    private static void launchActivity(
            final Object service,
            final Intent intent,
            final ActivityOptions options,
            final java.util.function.IntConsumer startResultObserver)
            throws ReflectiveOperationException {
        final int startResult = FrameworkActivityLaunchApi.startActivity(service, intent, options);
        if (startResultObserver != null) {
            startResultObserver.accept(startResult);
        }
        if (startResult < 0) {
            throw new IllegalStateException(
                    "startActivity returned " + startResult);
        }
    }

    private static int waitForTask(
            final Object service,
            final int displayId,
            final String expectedPackage,
            final Set<Integer> excludedTaskIds,
            final TaskIdSource taskIdSource)
            throws ReflectiveOperationException {
        if (taskIdSource != null) taskIdSource.awaitTaskHint(50L);
        final FrameworkTaskSnapshot task = BoundedStateAwaiter.awaitFramework(
                BoundedStateAwaiter.Reason.TASK_APPEARANCE, TASK_TIMEOUT_MILLIS, 50L,
                () -> {
                    final int hint = taskIdSource == null ? -1 : taskIdSource.singleTaskHint();
                    if (isFreshTaskId(hint, excludedTaskIds)) {
                        final FrameworkTaskSnapshot exact =
                                FrameworkTaskSnapshotSource.findTask(service, displayId, hint);
                        return exact != null && taskIdSource.acceptsTask(exact) ? exact : null;
                    }
                    return findMatchingTask(FrameworkTaskSnapshotSource.readWindowState(
                            service, displayId), expectedPackage, excludedTaskIds, taskIdSource);
                },
                current -> current != null);
        if (task != null) {
            if (taskIdSource != null) taskIdSource.onTaskReady(task);
            return task.taskId;
        }
        throw new IllegalStateException("task did not appear");
    }

    static FrameworkTaskSnapshot waitForTaskWindowingMode(
            final Object service,
            final int displayId,
            final int taskId,
            final int windowingMode) throws ReflectiveOperationException {
        final FrameworkTaskSnapshot settled =
                BoundedStateAwaiter.awaitFramework(
                        BoundedStateAwaiter.Reason.TASK_WINDOWING_MODE,
                        TASK_TIMEOUT_MILLIS,
                        50L,
                        () -> FrameworkTaskSnapshotSource.findTask(
                                service, displayId, taskId),
                        task -> task != null
                                && task.windowingMode == windowingMode);
        if (settled != null && settled.windowingMode == windowingMode) {
            return settled;
        }
        String observedState = "task unavailable";
        final FrameworkTaskSnapshot movedTask =
                FrameworkTaskSnapshotSource.findTask(
                        service, Display.INVALID_DISPLAY, taskId);
        if (movedTask != null) {
            observedState = "display=" + movedTask.displayId
                    + ", mode=" + movedTask.windowingMode;
        }
        throw new IllegalStateException(
                "task did not enter requested windowing mode; observed "
                        + observedState + ", requested display=" + displayId
                        + ", mode=" + windowingMode);
    }

    static void waitForTaskFreeformBounds(
            final Object service,
            final int displayId,
            final int taskId,
            final Rect expectedBounds) throws ReflectiveOperationException {
        waitForTaskWindowBounds(service, displayId, taskId,
                WINDOWING_MODE_FREEFORM, expectedBounds);
    }

    static void waitForTaskWindowBounds(
            final Object service,
            final int displayId,
            final int taskId,
            final int windowingMode,
            final Rect expectedBounds) throws ReflectiveOperationException {
        final FrameworkTaskSnapshot task =
                BoundedStateAwaiter.awaitFramework(
                        BoundedStateAwaiter.Reason.TASK_BOUNDS,
                        TASK_TIMEOUT_MILLIS,
                        50L,
                        () -> FrameworkTaskSnapshotSource.findTask(
                                service, displayId, taskId),
                        current -> current != null
                                && current.windowingMode == windowingMode
                                && satisfiesRequestedBounds(
                                        current.bounds, expectedBounds));
        if (task != null
                && task.windowingMode == windowingMode
                && satisfiesRequestedBounds(task.bounds, expectedBounds)) {
            return;
        }
        final String observedState = task == null
                ? "task unavailable"
                : "mode=" + task.windowingMode
                        + ", bounds=" + task.bounds;
        throw new IllegalStateException(
                "task did not reach the requested window bounds; observed "
                        + observedState + ", requested mode=" + windowingMode
                        + ", bounds=" + expectedBounds);
    }

    static boolean satisfiesRequestedBounds(
            final Rect observedBounds,
            final Rect requestedBounds) {
        return observedBounds != null
                && requestedBounds != null
                && satisfiesRequestedBounds(
                        observedBounds.left,
                        observedBounds.top,
                        observedBounds.right,
                        observedBounds.bottom,
                        requestedBounds.left,
                        requestedBounds.top,
                        requestedBounds.right,
                        requestedBounds.bottom);
    }

    static boolean satisfiesRequestedBounds(
            final int observedLeft,
            final int observedTop,
            final int observedRight,
            final int observedBottom,
            final int requestedLeft,
            final int requestedTop,
            final int requestedRight,
            final int requestedBottom) {
        return observedRight > observedLeft
                && observedBottom > observedTop
                && requestedRight > requestedLeft
                && requestedBottom > requestedTop
                // WindowManager may enlarge an app window to satisfy its
                // declared minimum dimensions while preserving the requested
                // area. Treat that constrained result as a successful move.
                && observedLeft <= requestedLeft
                && observedTop <= requestedTop
                && observedRight >= requestedRight
                && observedBottom >= requestedBottom;
    }

    private static TaskLaunchBaseline taskBaselineBeforeLaunch(
            final Object service,
            final int displayId) throws ReflectiveOperationException {
        final Set<Integer> targetDisplayTaskIds = new HashSet<>();
        final Set<Integer> allTaskIds = new HashSet<>();
        for (final Object task : HiddenTaskApi.getAllTasks(service)) {
            final Integer taskId = Integer.valueOf(
                    HiddenTaskApi.getTaskId(task));
            allTaskIds.add(taskId);
            if (HiddenTaskApi.getTaskDisplayId(task) == displayId) {
                targetDisplayTaskIds.add(taskId);
            }
        }
        return new TaskLaunchBaseline(targetDisplayTaskIds, allTaskIds);
    }

    private static void prepareTaskIdSource(
            final TaskIdSource taskIdSource,
            final TaskLaunchBaseline baseline) {
        if (taskIdSource != null) {
            taskIdSource.onBeforeLaunch(baseline);
        }
    }

    static boolean isFreshTaskId(
            final int taskId,
            final Set<Integer> existingTaskIds) {
        return taskId >= 0
                && existingTaskIds != null
                && !existingTaskIds.contains(Integer.valueOf(taskId));
    }

    static Intent createAppIntent(final String intentUri) {
        try {
            return createAppIntent(Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME));
        } catch (java.net.URISyntaxException error) {
            throw new IllegalArgumentException("invalid app launch intent", error);
        }
    }

    static Intent createAppIntent(final Intent sourceIntent) {
        final Intent intent = createExactAppIntent(sourceIntent);
        return intent.addFlags(additionalLaunchFlags(intent.getFlags()));
    }

    static Intent createExactAppIntent(final Intent sourceIntent) {
        if (sourceIntent == null) {
            throw new IllegalArgumentException("missing app launch intent");
        }
        final Intent intent = new Intent(sourceIntent);
        final ComponentName component = intent.getComponent();
        final String packageName = component == null
                ? null : component.getPackageName();
        final String className = component == null
                ? null : component.getClassName();
        if (!PackageNameValidator.isSafe(packageName)
                || !AppLaunchTarget.isSafeClassName(className)
                || className.isEmpty()) {
            throw new IllegalArgumentException("invalid app launch target");
        }
        return intent;
    }

    static int additionalLaunchFlags(final int intentFlags) {
        final int separateDocumentFlags = Intent.FLAG_ACTIVITY_NEW_DOCUMENT
                | Intent.FLAG_ACTIVITY_MULTIPLE_TASK;
        if ((intentFlags & separateDocumentFlags) == separateDocumentFlags) {
            return Intent.FLAG_ACTIVITY_NEW_TASK;
        }
        return Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT;
    }

    private static DesktopTransitionSurfaceProbe.Result moveExistingTask(
            final Object service,
            final int taskId,
            final int sourceDisplayId,
            final int targetDisplayId,
            final Rect bounds,
            final DesktopTransitionSurfaceProbe.Reference reference,
            final int densityDpi)
            throws ReflectiveOperationException {
        return transferExistingTask(service, taskId, sourceDisplayId, reference, densityDpi,
                (originalWindowingMode, originalGeometry) -> {
            moveExistingTaskToDisplay(service, taskId, sourceDisplayId,
                    targetDisplayId, WINDOWING_MODE_FREEFORM, bounds, densityDpi,
                    originalWindowingMode == WINDOWING_MODE_FREEFORM
                            ? new FrameworkWindowGeometry.Plan(bounds, originalGeometry.scale)
                            : null);
            waitForTaskFreeformBounds(
                    service, targetDisplayId, taskId, bounds);
            waitForTaskVisibility(
                    service, targetDisplayId, taskId, true);
        });
    }

    /**
     * Moves a running task of {@code sourceDisplayId} into a Desktop window that MagicDesk frames
     * on {@code targetDisplayId}, through the same prepared transfer as a freeform window: the
     * task enters {@code parentToken}, the window's prepared content root, at {@code bounds} in
     * the CHANGE that shows it, and {@code windowToken}, the window's root, rises with it. The
     * window never shows without its frame, nor the application with Android's caption.
     */
    static DesktopTransitionSurfaceProbe.Result moveExistingTaskIntoWindow(
            final Object service,
            final int taskId,
            final int sourceDisplayId,
            final int targetDisplayId,
            final Rect bounds,
            final Object parentToken,
            final Object windowToken,
            final DesktopTransitionSurfaceProbe.Reference reference,
            final int densityDpi)
            throws ReflectiveOperationException {
        if (parentToken == null || windowToken == null || !hasExplicitBounds(bounds)) {
            throw new IllegalArgumentException("invalid window transfer");
        }
        return transferExistingTask(service, taskId, sourceDisplayId, reference, densityDpi,
                (originalWindowingMode, originalGeometry) -> {
            final Object taskToken = HiddenTaskApi.requireTaskToken(
                    service, sourceDisplayId, taskId);
            final ActivityOptions options = existingTaskOptions(targetDisplayId,
                    FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW, bounds, null);
            FrameworkActivityLaunchApi.setRootTask(options, parentToken);
            final FrameworkWindowingApi windowing = FrameworkRuntime.current().windowing();
            final Object transaction = createTaskMoveTransaction(windowing, taskToken, taskId,
                    options.toBundle(), FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW,
                    bounds, densityDpi);
            windowing.reorder(transaction, windowToken, true);
            // Android draws no caption in a window root; the application reserves none.
            TaskCaptionInsetsCommand.addCaptionInsetOperation(transaction, taskToken, true);
            ShellWindowTransitionExecutor.startForShellAdoption(
                    targetDisplayId,
                    ShellWindowTransitionExecutor.SystemTransition.CHANGE,
                    windowing.transactionClass(),
                    transaction,
                    "move-running-task-into-window");
            waitForTaskWindowBounds(service, targetDisplayId, taskId,
                    FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW, bounds);
            waitForTaskVisibility(service, targetDisplayId, taskId, true);
        });
    }

    /** The destination half of a running task's transfer, which shows it there. */
    private interface TransferLanding {
        /**
         * Submits the destination CHANGE and waits for the task's final state there, given its
         * windowing mode and geometry on the source display before the transfer prepared it.
         */
        void land(int originalWindowingMode, FrameworkWindowGeometry.Plan originalGeometry)
                throws ReflectiveOperationException;
    }

    /**
     * The prepared transfer of a running task to another display: hidden and fullscreen on its
     * source, then {@code landing}'s single CHANGE on the destination. A failed transfer returns
     * the task to its source as it was.
     */
    private static DesktopTransitionSurfaceProbe.Result transferExistingTask(
            final Object service,
            final int taskId,
            final int sourceDisplayId,
            final DesktopTransitionSurfaceProbe.Reference reference,
            final int densityDpi,
            final TransferLanding landing)
            throws ReflectiveOperationException {
        final Object originalTask = HiddenTaskApi.requireTask(
                service, sourceDisplayId, taskId);
        final int originalWindowingMode =
                HiddenTaskApi.getTaskWindowingMode(originalTask);
        final FrameworkWindowGeometry.Plan originalGeometry = FrameworkWindowGeometry.capture(originalTask);
        final DesktopTransitionSurfaceProbe.Observation observation =
                reference == null
                        ? null : DesktopTransitionSurfaceProbe.begin(reference);
        boolean taskHidden = false;
        try {
            if (observation != null) {
                observation.sample("before");
            }
            taskHidden = true;
            // A source-side freeform state can reconfigure the client before
            // it moves. Keep the task hidden and fullscreen until the target
            // CHANGE transaction applies display, mode, bounds and visibility.
            ShellPreparedTaskTransition.prepareFullscreen(
                    service, sourceDisplayId, taskId);
            waitForTaskWindowingMode(
                    service,
                    sourceDisplayId,
                    taskId,
                    WINDOWING_MODE_FULLSCREEN);
            waitForTaskVisibility(
                    service, sourceDisplayId, taskId, false);
            if (observation != null) {
                observation.sample("prepared");
            }
            landing.land(originalWindowingMode, originalGeometry);
            taskHidden = false;
            if (observation != null) {
                observation.sample("settled");
            }
            return observation == null ? null : observation.finish();
        } catch (ReflectiveOperationException | RuntimeException error) {
            if (taskHidden) {
                try {
                    restoreFailedTaskMove(
                            service,
                            taskId,
                            sourceDisplayId,
                            originalWindowingMode,
                            originalGeometry,
                            densityDpi);
                } catch (ReflectiveOperationException
                        | RuntimeException rollbackError) {
                    error.addSuppressed(rollbackError);
                }
            }
            throw error;
        }
    }

    static void moveExistingTaskAsFreeform(
            final Object service,
            final int taskId,
            final int sourceDisplayId,
            final int targetDisplayId,
            final Rect bounds,
            final int densityDpi) throws ReflectiveOperationException {
        moveExistingTaskToDisplay(service, taskId, sourceDisplayId,
                targetDisplayId, WINDOWING_MODE_FREEFORM, bounds, densityDpi, null);
    }

    private static void moveExistingTaskToDisplay(
            final Object service,
            final int taskId,
            final int sourceDisplayId,
            final int targetDisplayId,
            final int windowingMode,
            final Rect bounds,
            final int densityDpi,
            final FrameworkWindowGeometry.Plan capturedGeometry) throws ReflectiveOperationException {
        final Object task = HiddenTaskApi.requireTask(
                service, sourceDisplayId, taskId);
        final Object taskToken = HiddenTaskApi.getTaskToken(task);
        final FrameworkWindowGeometry.Plan geometry = windowingMode == WINDOWING_MODE_FREEFORM
                ? capturedGeometry != null ? capturedGeometry : FrameworkWindowGeometry.plan(task, bounds)
                : null;
        final Rect logicalBounds = geometry == null ? bounds : geometry.logicalBounds;
        final ActivityOptions options = existingTaskOptions(
                targetDisplayId, windowingMode, logicalBounds, null);
        final FrameworkWindowingApi windowing =
                FrameworkRuntime.current().windowing();
        final Class<?> transactionClass = windowing.transactionClass();
        final Object transaction = createTaskMoveTransaction(
                windowing, taskToken, taskId, options.toBundle(),
                windowingMode, logicalBounds, densityDpi);
        if (geometry != null) geometry.apply(windowing, transaction, taskToken);
        TaskCaptionInsetsCommand.addCaptionInsetOperation(
                transaction, taskToken, windowingMode == WINDOWING_MODE_FULLSCREEN);
        // WM owns both the destination hierarchy and the task leash. A raw
        // display move followed by reveal can retain the source crop/position
        // even though TaskInfo already reports destination fullscreen bounds.
        ShellWindowTransitionExecutor.startForShellAdoption(
                targetDisplayId,
                ShellWindowTransitionExecutor.SystemTransition.CHANGE,
                transactionClass,
                transaction,
                "move-running-task");
        if (windowingMode == WINDOWING_MODE_FREEFORM) {
            FrameworkWindowGeometry.finishPlacement(service, targetDisplayId, taskId, bounds);
        }
    }

    /**
     * The CHANGE that moves a running task: fullscreen, or freeform or into a window root
     * (MULTI_WINDOW) at explicit {@code bounds}.
     */
    static Object createTaskMoveTransaction(
            final FrameworkWindowingApi windowing,
            final Object taskToken,
            final int taskId,
            final Bundle options,
            final int windowingMode,
            final Rect bounds,
            final int densityDpi) throws ReflectiveOperationException {
        final boolean windowed = windowingMode == WINDOWING_MODE_FREEFORM
                || windowingMode == FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW;
        if (taskId < 0 || !DesktopTaskDensity.isValid(densityDpi)
                || (windowingMode != WINDOWING_MODE_FULLSCREEN && !windowed)
                || (windowed && !hasExplicitBounds(bounds))) {
            throw new IllegalArgumentException("invalid task move configuration");
        }
        final Object transaction = windowing.newTransaction();
        windowing.setWindowingMode(transaction, taskToken, windowingMode);
        windowing.setBounds(transaction, taskToken,
                windowingMode == WINDOWING_MODE_FULLSCREEN ? new Rect() : bounds);
        DesktopTaskDensity.apply(windowing, transaction, taskToken, densityDpi);
        windowing.setForceTranslucent(transaction, taskToken, false);
        windowing.setHidden(transaction, taskToken, false);
        windowing.startTask(transaction, taskId, options);
        return transaction;
    }

    static void restoreFailedTaskMove(
            final Object service,
            final int taskId,
            final int sourceDisplayId,
            final int originalWindowingMode,
            final FrameworkWindowGeometry.Plan originalGeometry,
            final int requestedMoveDensity) throws ReflectiveOperationException {
        // A failed acknowledgement does not cancel the submitted display move.
        // EVENT_WAIT: WM transition/input commit; failure leaves recovery unsubmitted.
        FrameworkWindowCommitBarrier.awaitSystemTransitions();
        final Object task = HiddenTaskApi.findTask(
                service, Display.INVALID_DISPLAY, taskId);
        if (task == null) {
            return;
        }
        final int currentDisplayId = HiddenTaskApi.getTaskDisplayId(task);
        if (currentDisplayId == sourceDisplayId) {
            ShellPreparedTaskTransition.restorePreparedTask(
                    service,
                    sourceDisplayId,
                    taskId,
                    originalWindowingMode,
                    originalGeometry);
            return;
        }
        // Only an explicit destination DPI needs undoing. A neutral move must not
        // clear an existing override; a released task otherwise inherits at source.
        final int recoveryDensity = requestedMoveDensity > 0
                ? DesktopTaskDensity.INHERIT : DesktopTaskDensity.UNCHANGED;
        if (originalWindowingMode == WINDOWING_MODE_FREEFORM
                || originalWindowingMode
                        == FrameworkTaskSnapshot.WINDOWING_MODE_MULTI_WINDOW) {
            // A captionless window returns as a window with the same bounds;
            // Desktop presents it without a caption again.
            moveExistingTaskToDisplay(
                    service,
                    taskId,
                    currentDisplayId,
                    sourceDisplayId,
                    WINDOWING_MODE_FREEFORM,
                    originalGeometry.displayBounds(),
                    recoveryDensity,
                    originalGeometry);
            waitForTaskFreeformBounds(
                    service, sourceDisplayId, taskId, originalGeometry.displayBounds());
        } else if (originalWindowingMode == WINDOWING_MODE_FULLSCREEN) {
            moveExistingTaskAsFullscreen(
                    service, taskId, currentDisplayId, sourceDisplayId,
                    recoveryDensity);
            waitForTaskWindowingMode(
                    service,
                    sourceDisplayId,
                    taskId,
                    WINDOWING_MODE_FULLSCREEN);
        } else {
            throw new IllegalStateException(
                    "cannot restore task windowing mode "
                            + originalWindowingMode);
        }
        waitForTaskVisibility(service, sourceDisplayId, taskId, true);
    }

    static void moveExistingTaskAsFullscreen(
            final Object service,
            final int taskId,
            final int sourceDisplayId,
            final int targetDisplayId,
            final int densityDpi) throws ReflectiveOperationException {
        moveExistingTaskToDisplay(service, taskId, sourceDisplayId,
                targetDisplayId, WINDOWING_MODE_FULLSCREEN, null, densityDpi, null);
    }

    /** Moves a live task into an organizer area through Android task focus. */
    static void moveExistingTaskAsFullscreen(
            final Object service,
            final int displayId,
            final int taskId,
            final Object areaToken) throws ReflectiveOperationException {
        if (service == null || displayId < 0 || taskId < 0
                || areaToken == null) {
            throw new IllegalArgumentException(
                    "invalid existing task fullscreen move");
        }
        final Object task = HiddenTaskApi.requireTask(
                service, displayId, taskId);
        final Rect fullscreenBounds = HiddenTaskApi.readMaxBounds(task);
        if (fullscreenBounds.isEmpty()) {
            throw new IllegalStateException(
                    "fullscreen task max bounds are unavailable");
        }
        final ActivityOptions options = existingTaskOptions(
                displayId,
                WINDOWING_MODE_FULLSCREEN,
                fullscreenBounds,
                areaToken);
        HiddenTaskApi.moveTaskToFront(service, taskId, options.toBundle());
    }

    private static ActivityOptions existingTaskOptions(
            final int displayId,
            final int windowingMode,
            final Rect bounds,
            final Object areaToken) throws ReflectiveOperationException {
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(displayId);
        if (bounds != null) {
            options.setLaunchBounds(new Rect(bounds));
        }
        if (areaToken != null) {
            FrameworkActivityLaunchApi.setTaskDisplayArea(options, areaToken);
        }
        FrameworkActivityLaunchApi.setWindowingMode(options, windowingMode);
        FrameworkWindowingCompat.current().allowFlexibleLaunchSize(options);
        return options;
    }

    static void waitForTaskVisibility(
            final Object service,
            final int displayId,
            final int taskId,
            final boolean visible) throws ReflectiveOperationException {
        final FrameworkTaskSnapshot task =
                BoundedStateAwaiter.awaitFramework(
                        BoundedStateAwaiter.Reason.TASK_VISIBILITY,
                        TASK_TIMEOUT_MILLIS,
                        50L,
                        () -> FrameworkTaskSnapshotSource.findTask(
                                service, displayId, taskId),
                        current -> current != null
                                && current.visible == visible);
        if (task != null && task.visible == visible) {
            return;
        }
        throw new IllegalStateException(
                "task did not become "
                        + (visible ? "visible" : "hidden"));
    }

    private static FrameworkTaskSnapshot findMatchingTask(
            final List<FrameworkTaskSnapshot> tasks,
            final String expectedPackage,
            final Set<Integer> excludedTaskIds,
            final TaskIdSource source) {
        if (tasks == null) {
            return null;
        }
        FrameworkTaskSnapshot match = null;
        for (final FrameworkTaskSnapshot task : tasks) {
            if (isFreshTaskId(task.taskId, excludedTaskIds)
                    && (source == null ? expectedPackage != null && expectedPackage.equals(task.packageName)
                            : source.acceptsTask(task))) {
                if (match != null) return null;
                match = task;
            }
        }
        return match;
    }

    private static boolean hasExplicitBounds(final Rect bounds) {
        return bounds != null
                && bounds.right > bounds.left
                && bounds.bottom > bounds.top;
    }

    private static String usefulMessage(final Throwable error) {
        return FailureDiagnostics.rootMessage(error);
    }

    static String transitionContext(final String[] args) {
        if (args.length == 7 && "app".equals(args[0])) {
            return "operation=app, targetDisplay=" + args[1]
                    + ", bounds=" + argumentBounds(args, 3);
        }
        if ((args.length == 9 && "move".equals(args[0]))
                || (args.length == 13
                        && "move-observed".equals(args[0]))) {
            return "operation=" + args[0]
                    + ", task=" + args[1]
                    + ", sourceDisplay=" + args[2]
                    + ", targetDisplay=" + args[3]
                    + ", bounds=" + argumentBounds(args, 4);
        }
        return "operation=unknown, argumentCount=" + args.length;
    }

    private static String argumentBounds(
            final String[] args,
            final int offset) {
        return "[" + args[offset]
                + "," + args[offset + 1]
                + "][" + args[offset + 2]
                + "," + args[offset + 3] + "]";
    }

    static String causeChain(final Throwable error) {
        return FailureDiagnostics.commandChain(error, FAILURE_MESSAGE_LIMIT);
    }
}
