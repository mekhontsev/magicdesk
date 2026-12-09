package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;
import android.util.Log;
import android.view.Display;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class TaskRepository {
    private static final String TAG = "MagicDeskTasks";
    private static final String AM = "/system/bin/am";
    private static final String TASK_CONTROL_COMMAND =
            "io.github.mekhontsev.magicdesk.TaskControlCommand";
    private static final String TASK_FULLSCREEN_TRANSITION_COMMAND =
            "io.github.mekhontsev.magicdesk.TaskFullscreenTransitionCommand";
    private static final String TASK_CLIENT_PRESERVING_FULLSCREEN_TRANSITION_COMMAND =
            "io.github.mekhontsev.magicdesk.TaskClientPreservingFullscreenTransitionCommand";
    private static final String TASK_CAPTION_INSETS_COMMAND =
            "io.github.mekhontsev.magicdesk.TaskCaptionInsetsCommand";
    private static final String TASK_WINDOWING_COMMAND =
            "io.github.mekhontsev.magicdesk.TaskWindowingCommand";
    private TaskRepository() {
    }

    interface SnapshotCallback {
        void onLoaded(Snapshot snapshot);
    }

    interface ActionCallback {
        void onComplete(ActionResult result);
    }

    static void load(final int displayId, final SnapshotCallback callback) {
        TaskCommandQueue.execute(() -> {
            if (callback != null) {
                callback.onLoaded(loadNow(displayId));
            }
        });
    }

    static Snapshot loadNow(final int displayId) {
        return TaskCommandQueue.call(() -> {
            try {
                final FrameworkTaskSnapshot[] snapshots =
                        ShellAccess.readTaskInventory(displayId == Display.DEFAULT_DISPLAY ? displayId : -1);
                return new Snapshot(
                        parseTasks(snapshots, displayId),
                        displayId == 0
                                ? Collections.emptyList()
                                : parseTasks(snapshots, 0),
                        true,
                        "");
            } catch (IOException error) {
                return new Snapshot(
                        Collections.emptyList(),
                        Collections.emptyList(),
                        false,
                        usefulMessage(error));
            }
        });
    }

    static Snapshot loadAllNow() {
        return TaskCommandQueue.call(() -> {
            try {
                return new Snapshot(
                        parseTasks(
                                ShellAccess.readTaskInventory(-1), -1),
                        true,
                        "");
            } catch (IOException error) {
                return new Snapshot(
                        Collections.emptyList(),
                        false,
                        usefulMessage(error));
            }
        });
    }

    static void bringToFront(final TaskEntry task, final ActionCallback callback) {
        if (!isUsableTask(task)) {
            complete(callback, false, "invalid task");
            return;
        }
        bringTaskToFront(task.displayId, task.taskId, callback);
    }

    static void bringTaskToFront(
            final int displayId,
            final int taskId,
            final ActionCallback callback) {
        if (displayId < 0 || taskId < 0) {
            complete(callback, false, "invalid task");
            return;
        }
        runFocusAction(displayId,
                Collections.singletonList(Integer.valueOf(taskId)), callback);
    }

    static void runFocusAction(
            final int displayId,
            final List<Integer> taskIds,
            final ActionCallback callback) {
        if (displayId < 0 || taskIds == null || taskIds.isEmpty()) {
            complete(callback, false, "invalid task focus request");
            return;
        }
        runAction(TaskFocusCommands.createShellCommand(
                displayId, taskIds), callback);
    }

    static void restoreFreeformStack(final int displayId,
            final List<TaskEntry> savedTopFirstTasks, final ActionCallback callback) {
        if (displayId < 0 || savedTopFirstTasks == null || savedTopFirstTasks.isEmpty()) {
            complete(callback, true, "no saved windows");
            return;
        }
        final List<TaskEntry> savedTasks = new ArrayList<>(savedTopFirstTasks);
        TaskCommandQueue.execute(new Runnable() {
            @Override
            public void run() {
                final FrameworkTaskSnapshot[] snapshots;
                try {
                    snapshots = ShellAccess.readTaskInventory(displayId);
                } catch (IOException error) {
                    complete(callback, false, usefulMessage(error));
                    return;
                }

                final List<TaskEntry> currentTasks =
                        parseTasks(snapshots, displayId);
                final List<RestoredTask> restoredTopFirst = new ArrayList<>();
                for (final TaskEntry savedTask : savedTasks) {
                    final TaskEntry currentTask = findMatchingTask(currentTasks, savedTask);
                    if (currentTask == null || !currentTask.isDesktopWindow()
                            || !savedTask.hasBounds()) {
                        continue;
                    }
                    restoredTopFirst.add(new RestoredTask(
                            currentTask.taskId, savedTask.bounds));
                }

                if (restoredTopFirst.isEmpty()) {
                    complete(callback, true, "no live windows");
                    return;
                }

                final int count = restoredTopFirst.size();
                final int[] taskIds = new int[count];
                final Rect[] bounds = new Rect[count];
                for (int index = 0; index < count; index++) {
                    // Back to front: the saved top window is restored last.
                    final RestoredTask restoredTask = restoredTopFirst.get(count - 1 - index);
                    taskIds[index] = restoredTask.taskId;
                    bounds[index] = restoredTask.bounds;
                }
                try {
                    // The Desktop restores its windows: a framed window keeps MagicDesk's frame.
                    ShellAccess.restoreDesktopWindows(displayId, taskIds, bounds);
                } catch (IOException | RuntimeException error) {
                    complete(callback, false, usefulMessage(error));
                    return;
                }
                complete(callback, true, "restored " + count + " windows");
            }
        });
    }

    static ActionResult closeTaskNow(final TaskEntry task) {
        return TaskCommandQueue.call(() -> {
            if (!isUsableTask(task)
                    || !DesktopManagedTaskPolicy.isControllableApplicationTask(task)) {
                return new ActionResult(false, "invalid task");
            }
            final CommandResult result = runCommand(createTaskControlCommand("remove", task.taskId));
            return new ActionResult(result.success, result.output.trim());
        });
    }

    static void setFullscreen(final TaskEntry task,
            final ActionCallback callback) {
        if (!isUsableTask(task)) {
            complete(callback, false, "invalid task");
            return;
        }
        runAction(createFullscreenTransitionCommand(
                        task.displayId, task.taskId),
                callback);
    }

    static void setFreeform(final TaskEntry task, final Rect bounds,
            final ActionCallback callback) {
        if (!isUsableTask(task) || !hasExplicitBounds(bounds)) {
            complete(callback, false, "invalid task bounds");
            return;
        }
        runAction(createFreeformTransitionCommand(task.displayId, task.taskId, bounds),
                callback);
    }

    static void resizeTaskBounds(final TaskEntry task, final Rect bounds,
            final ActionCallback callback) {
        if (!isUsableTask(task) || !hasExplicitBounds(bounds)) {
            complete(callback, false, "invalid task bounds");
            return;
        }
        final Rect target = new Rect(bounds);
        TaskCommandQueue.execute(() -> {
            try {
                ShellAccess.resizeTaskBounds(task.displayId, task.taskId, target);
                complete(callback, true, "");
            } catch (IOException error) { complete(callback, false, usefulMessage(error)); }
        });
    }

    static void applyWindowGeometry(int displayId, List<TaskEntry> tasks, List<Rect> bounds,
            ActionCallback callback) {
        if (tasks.isEmpty() || tasks.size() != bounds.size()) {
            complete(callback, false, "invalid geometry plan");
            return;
        }
        for (int i = 0; i < tasks.size(); i++) {
            if (tasks.get(i).displayId != displayId || !tasks.get(i).isBoundedFreeform()
                    || !hasExplicitBounds(bounds.get(i))) {
                complete(callback, false, "invalid geometry target");
                return;
            }
        }
        if (tasks.size() == 1) {
            resizeTaskBounds(tasks.get(0), bounds.get(0), callback);
            return;
        }
        int[] ids = tasks.stream().mapToInt(task -> task.taskId).toArray();
        Rect[] targets = bounds.stream().map(Rect::new).toArray(Rect[]::new);
        TaskCommandQueue.execute(() -> {
            try {
                ShellAccess.resizeTaskBounds(displayId, ids, targets);
                complete(callback, true, "");
            } catch (IOException error) { complete(callback, false, usefulMessage(error)); }
        });
    }

    static void normalizeTaskScale(FrameworkTaskSnapshot expected, float retainedScale,
            java.util.function.BooleanSupplier isCurrent, ActionCallback callback) {
        TaskCommandQueue.execute(() -> {
            if (!isCurrent.getAsBoolean()) {
                complete(callback, true, "superseded");
                return;
            }
            try {
                boolean applied = ShellAccess.normalizeTaskScale(expected, retainedScale);
                complete(callback, true, applied ? "applied" : "superseded");
            } catch (IOException error) { complete(callback, false, usefulMessage(error)); }
        });
    }

    static ActionResult sendBackNow(final int displayId) {
        try {
            DisplayOperations.sendKeys(displayId, android.view.KeyEvent.KEYCODE_BACK);
            return new ActionResult(true, "");
        } catch (IOException | RuntimeException error) {
            return new ActionResult(false, usefulMessage(error));
        }
    }

    static void moveTaskToDisplay(
            final TaskEntry task,
            final int targetDisplayId,
            final String targetUniqueId,
            final RelativeWindowBounds preferredBounds,
            final ActionCallback callback) {
        if (!isTransferable(task) || targetDisplayId < 0) {
            complete(callback, false, "invalid task or target display");
            return;
        }
        final ToolLaunchTarget target = DesktopRuntimeBridge.resolveToolTarget("auto", targetDisplayId);
        ApplicationTaskPlacement.place(task, target, targetUniqueId,
                preferredBounds == null ? DesktopLaunchPresentation.automatic()
                        : new DesktopLaunchPresentation(DesktopLaunchMode.WINDOWED, preferredBounds,
                                DesktopTaskInstancePolicy.REUSE_EXISTING, -1), callback);
    }

    static boolean isTransferable(final TaskEntry task) {
        return isUsableTask(task) && task.activityType == FrameworkTaskSnapshot.ACTIVITY_TYPE_STANDARD
                && DesktopManagedTaskPolicy.isControllableApplicationTask(task)
                && AppProfile.current(MagicDeskApplication.applicationContext()).owns(task.userId);
    }

    static void forceStop(final AppIdentity application, final ActionCallback callback) {
        if (application == null
                || BuildConfig.APPLICATION_ID.equals(application.packageName)) {
            complete(callback, false, "invalid package");
            return;
        }
        TaskCommandQueue.execute(() -> {
            final AppProfile profile;
            try {
                profile = AppProfile.requireCurrent(MagicDeskApplication.applicationContext(), application);
            } catch (RuntimeException error) {
                complete(callback, false, usefulMessage(error));
                return;
            }
            final String packageName = application.packageName;
            final boolean closeErrorDialog = hasPackageErrorDialog(packageName);
            final CommandResult stop = runCommand(
                    AM + " force-stop --user " + profile.userId + " " + packageName);
            if (!stop.success) {
                complete(callback, false, stop.output.trim());
                return;
            }
            if (closeErrorDialog) {
                final CommandResult closeDialogs = runCommand(
                        AM + " broadcast --user " + profile.userId
                                + " -a android.intent.action.CLOSE_SYSTEM_DIALOGS"
                                + " --es reason magicdesk-force-stop");
                if (!closeDialogs.success) {
                    complete(
                            callback,
                            false,
                            "app force-stopped but its error dialog could not"
                                    + " be closed: "
                                    + closeDialogs.output.trim());
                    return;
                }
            }
            complete(callback, true, stop.output.trim());
        });
    }

    private static boolean hasPackageErrorDialog(final String packageName) {
        try {
            return TaskInputWindowParser.readWindowSnapshot(
                    FrameworkInputSnapshotSource.readRemote())
                    .hasFocusedErrorDialogForApplication(packageName, uid ->
                            android.os.Process.myUserHandle().equals(
                                    android.os.UserHandle.getUserHandleForUid(uid)));
        } catch (IOException error) {
            Log.d(TAG, "input state unavailable: " + usefulMessage(error));
            return false;
        }
    }

    private static void runAction(final String command, final ActionCallback callback) {
        TaskCommandQueue.execute(new Runnable() {
            @Override
            public void run() {
                final CommandResult result = runCommand(command);
                if (callback != null) {
                    callback.onComplete(new ActionResult(
                            result.success, result.output.trim()));
                }
            }
        });
    }

    static String createTaskControlCommand(final String action, final int taskId) {
        return createTaskControlCommand(action + " " + taskId);
    }

    private static String createTaskControlCommand(final String arguments) {
        return AppProcessCommand.run(TASK_CONTROL_COMMAND, arguments);
    }

    static String createFullscreenTransitionCommand(final int displayId,
            final int taskId) {
        return AppProcessCommand.run(
                TASK_FULLSCREEN_TRANSITION_COMMAND,
                displayId + " " + taskId
                        + " " + captionRefreshArgument());
    }

    private static int captionRefreshArgument() {
        return DesktopCompatibilitySettings.current().enabled(
                DesktopCompatibilityPolicy.Option.CAPTION_REFRESH) ? 1 : 0;
    }

    static String createClientPreservingFullscreenTransitionCommand(
            final int displayId, final int taskId) {
        return AppProcessCommand.run(
                TASK_CLIENT_PRESERVING_FULLSCREEN_TRANSITION_COMMAND,
                displayId + " " + taskId);
    }

    static String createFreeformTransitionCommand(final int displayId,
            final int taskId, final Rect bounds) {
        final String arguments = "freeform " + displayId + " " + taskId
                + " " + TaskWindowArguments.bounds(bounds);
        return AppProcessCommand.run(TASK_WINDOWING_COMMAND, arguments);
    }

    static String createCaptionInsetsCommand(final int displayId, final int taskId,
            final boolean excluded) {
        return AppProcessCommand.run(
                TASK_CAPTION_INSETS_COMMAND,
                displayId + " " + taskId + " "
                        + (excluded ? "exclude" : "include"));
    }

    private static void complete(final ActionCallback callback, final boolean success,
            final String message) {
        if (callback != null) {
            callback.onComplete(new ActionResult(success, message));
        }
    }

    private static boolean isUsableTask(final TaskEntry task) {
        return task != null && task.taskId >= 0 && task.rootTaskId >= 0;
    }

    static boolean hasExplicitBounds(final Rect bounds) {
        return bounds != null
                && bounds.right > bounds.left
                && bounds.bottom > bounds.top;
    }

    private static boolean isRestorableTask(final TaskEntry task) {
        return isUsableTask(task)
                && DesktopManagedTaskPolicy
                        .isManagedApplicationTask(task);
    }

    private static TaskEntry findMatchingTask(final List<TaskEntry> currentTasks,
            final TaskEntry savedTask) {
        if (savedTask == null || currentTasks == null) {
            return null;
        }
        for (final TaskEntry currentTask : currentTasks) {
            if (currentTask.taskId == savedTask.taskId
                    && savedTask.userId >= 0
                    && currentTask.userId == savedTask.userId
                    && currentTask.packageName.equals(savedTask.packageName)
                    && isRestorableTask(currentTask)) {
                return currentTask;
            }
        }
        return null;
    }

    static List<TaskEntry> parseTasks(
            final FrameworkTaskSnapshot[] snapshots,
            final int targetDisplayId) {
        final List<TaskEntry> tasks = new ArrayList<>();
        if (snapshots == null) {
            return tasks;
        }
        readTasks(snapshots, targetDisplayId, tasks);
        return foldWindowFrames(tasks, framedApplications(snapshots));
    }

    /** The application that each window frame among {@code snapshots} names, by frame task. */
    private static Map<Integer, Integer> framedApplications(
            final FrameworkTaskSnapshot[] snapshots) {
        final Map<Integer, Integer> result = new HashMap<>();
        for (final FrameworkTaskSnapshot snapshot : snapshots) {
            if (snapshot != null && snapshot.framedTaskId >= 0) {
                result.put(snapshot.taskId, snapshot.framedTaskId);
            }
        }
        return result;
    }

    /**
     * Presents each window that MagicDesk frames as one task: its application task, with the
     * window bounds of the frame task in the same window root. A frame task is no task of its
     * own.
     *
     * <p>An application that Android moved out of its window root, as it does to put one that
     * moves itself to the back behind HOME, remains the window of the frame that names it
     * ({@code framedApplications}, application by frame task) while it is still a window of its
     * own: a MULTI_WINDOW root task. The frame's owner returns it or ends the frame; until then
     * Desktop does not take it for a maximized window without a title bar. An application in
     * another root, such as a fullscreen plane, is not that window.
     */
    static List<TaskEntry> foldWindowFrames(final List<TaskEntry> tasks,
            final Map<Integer, Integer> framedApplications) {
        final Map<Integer, TaskEntry> frames = new HashMap<>();
        final Set<Integer> heldRoots = new HashSet<>();
        for (final TaskEntry task : tasks) {
            if (task.rootTaskId == task.taskId) continue;
            if (WindowFrameActivity.isFrameComponentName(task.componentName)) {
                frames.put(task.rootTaskId, task);
            } else {
                heldRoots.add(task.rootTaskId);
            }
        }
        final Map<Integer, TaskEntry> departed = new HashMap<>();
        for (final TaskEntry frame : frames.values()) {
            final Integer application = framedApplications.get(frame.taskId);
            if (application != null && !heldRoots.contains(frame.rootTaskId)) {
                departed.put(application, frame);
            }
        }
        final List<TaskEntry> result = new ArrayList<>(tasks.size());
        for (final TaskEntry task : tasks) {
            if (WindowFrameActivity.isFrameComponentName(task.componentName)) continue;
            TaskEntry frame = task.rootTaskId != task.taskId
                    ? frames.get(task.rootTaskId) : null;
            if (frame == null && task.rootTaskId == task.taskId
                    && MULTI_WINDOW_MODE.equals(task.windowingMode)) {
                frame = departed.get(task.taskId);
            }
            result.add(frame == null ? task : task.framedBy(frame));
        }
        return result;
    }

    private static void readTasks(
            final FrameworkTaskSnapshot[] snapshots,
            final int targetDisplayId,
            final List<TaskEntry> tasks) {
        for (final FrameworkTaskSnapshot snapshot : snapshots) {
            if (snapshot == null || (targetDisplayId >= 0 && snapshot.displayId != targetDisplayId)) continue;
            final TaskEntry task = entry(snapshot);
            if (task != null) tasks.add(task);
        }
    }

    /**
     * Live task {@code taskId} as Desktop presents it; see {@link #foldWindowFrames}. A
     * MULTI_WINDOW task, which a window frame may hold or name, is read with its display's
     * tasks, so a window that MagicDesk frames keeps its window bounds, and a frame task is no
     * task of its own.
     */
    static TaskEntry findLiveTask(int displayId, int taskId) throws IOException {
        final TaskEntry task = entry(ShellAccess.findLiveTask(displayId, taskId));
        if (task == null || !MULTI_WINDOW_MODE.equals(task.windowingMode)) return task;
        for (final TaskEntry window : parseTasks(
                ShellAccess.readTaskInventory(task.displayId), task.displayId)) {
            if (window.taskId == taskId) return window;
        }
        return null;
    }

    private static TaskEntry entry(FrameworkTaskSnapshot snapshot) {
        if (snapshot == null || !PackageNameValidator.isSafe(snapshot.packageName)) return null;
        return new TaskEntry(
                snapshot.rootTaskId,
                snapshot.taskId,
                snapshot.displayId,
                snapshot.packageName,
                snapshot.componentName,
                snapshot.topActivityName,
                snapshot.windowingModeName(),
                snapshot.bounds,
                snapshot.activityType,
                snapshot.densityDpi,
                snapshot.isHome(),
                snapshot.visible,
                snapshot.visible && snapshot.focused,
                snapshot.userId,
                snapshot.displayAreaFeatureId);
    }

    private static String usefulMessage(final Throwable error) {
        final String message = error == null ? null : error.getMessage();
        return message == null || message.isBlank()
                ? error == null ? "unknown error"
                        : error.getClass().getSimpleName()
                : message;
    }

    private static CommandResult runCommand(final String command) {
        try {
            return new CommandResult(
                    true, ShellAccess.run(command));
        } catch (IOException e) {
            Log.d(TAG, "privileged command unavailable: " + command + ": "
                    + e.getMessage());
            return new CommandResult(
                    false, e.getMessage() == null ? "I/O error" : e.getMessage());
        }
    }

    static final class Snapshot {
        final List<TaskEntry> tasks;
        final List<TaskEntry> phoneTasks;
        final boolean available;
        final String error;

        Snapshot(final List<TaskEntry> tasks, final boolean available,
                final String error) {
            this(tasks, Collections.<TaskEntry>emptyList(), available, error);
        }

        Snapshot(final List<TaskEntry> tasks, final List<TaskEntry> phoneTasks,
                final boolean available, final String error) {
            this.tasks = Collections.unmodifiableList(new ArrayList<>(tasks));
            this.phoneTasks = Collections.unmodifiableList(new ArrayList<>(phoneTasks));
            this.available = available;
            this.error = available ? "" : error;
        }
    }

    private static final class RestoredTask {
        final int taskId;
        final Rect bounds;

        RestoredTask(final int taskId, final Rect bounds) {
            this.taskId = taskId;
            this.bounds = new Rect(bounds);
        }
    }

    /** Native name of Android's MULTI_WINDOW windowing mode in task publications. */
    static final String MULTI_WINDOW_MODE = "multi-window";

    public static final class TaskEntry {
        public static final int ACTIVITY_TYPE_UNKNOWN = -1;

        public final int rootTaskId;
        public final int taskId;
        public final int userId;
        public final int displayId;
        public final int displayAreaFeatureId;
        public final String packageName;
        public final String componentName;
        public final String topActivityName;
        public final String windowingMode;
        public final Rect bounds;
        public final int activityType;
        public final int densityDpi;
        public final boolean home;
        public final boolean visible;
        public final boolean active;
        /**
         * The application's own bounds. They equal {@link #bounds} except in a window that
         * MagicDesk frames, whose bounds are its outer edges and whose content sits inside them.
         */
        public final Rect contentBounds;
        /** The frame task of a window that MagicDesk frames, or -1; see {@link WindowFrameActivity}. */
        public final int frameTaskId;

        public TaskEntry(final int rootTaskId, final int taskId, final int displayId,
                final String packageName, final String componentName,
                final String topActivityName, final String windowingMode,
                final Rect bounds, final boolean home, final boolean visible,
                final boolean active) {
            this(
                    rootTaskId,
                    taskId,
                    displayId,
                    packageName,
                    componentName,
                    topActivityName,
                    windowingMode,
                    bounds,
                    ACTIVITY_TYPE_UNKNOWN,
                    -1,
                    home,
                    visible,
                    active);
        }

        public TaskEntry(final int rootTaskId, final int taskId, final int displayId,
                final String packageName, final String componentName,
                final String topActivityName, final String windowingMode,
                final Rect bounds, final int activityType,
                final boolean home, final boolean visible,
                final boolean active) {
            this(
                    rootTaskId,
                    taskId,
                    displayId,
                    packageName,
                    componentName,
                    topActivityName,
                    windowingMode,
                    bounds,
                    activityType,
                    -1,
                    home,
                    visible,
                    active);
        }

        public TaskEntry(final int rootTaskId, final int taskId, final int displayId,
                final String packageName, final String componentName,
                final String topActivityName, final String windowingMode,
                final Rect bounds, final int activityType,
                final int densityDpi,
                final boolean home, final boolean visible,
                final boolean active) {
            this(rootTaskId, taskId, displayId, packageName, componentName,
                    topActivityName, windowingMode, bounds, activityType,
                    densityDpi, home, visible, active, AppProfile.UNKNOWN_USER_ID);
        }

        public TaskEntry(final int rootTaskId, final int taskId, final int displayId,
                final String packageName, final String componentName,
                final String topActivityName, final String windowingMode,
                final Rect bounds, final int activityType, final int densityDpi,
                final boolean home, final boolean visible, final boolean active,
                final int userId) {
            this(rootTaskId, taskId, displayId, packageName, componentName,
                    topActivityName, windowingMode, bounds, activityType,
                    densityDpi, home, visible, active, userId, -1);
        }

        public TaskEntry(final int rootTaskId, final int taskId, final int displayId,
                final String packageName, final String componentName,
                final String topActivityName, final String windowingMode,
                final Rect bounds, final int activityType, final int densityDpi,
                final boolean home, final boolean visible, final boolean active,
                final int userId, final int displayAreaFeatureId) {
            this(rootTaskId, taskId, displayId, packageName, componentName,
                    topActivityName, windowingMode, bounds, activityType,
                    densityDpi, home, visible, active, userId, displayAreaFeatureId, bounds, -1);
        }

        private TaskEntry(final int rootTaskId, final int taskId, final int displayId,
                final String packageName, final String componentName,
                final String topActivityName, final String windowingMode,
                final Rect bounds, final int activityType, final int densityDpi,
                final boolean home, final boolean visible, final boolean active,
                final int userId, final int displayAreaFeatureId, final Rect contentBounds,
                final int frameTaskId) {
            this.rootTaskId = rootTaskId;
            this.taskId = taskId;
            this.userId = userId;
            this.displayId = displayId;
            this.displayAreaFeatureId = displayAreaFeatureId;
            this.packageName = packageName;
            this.componentName = componentName;
            this.topActivityName = topActivityName;
            this.windowingMode = windowingMode;
            this.bounds = bounds == null ? new Rect() : new Rect(bounds);
            this.activityType = activityType;
            this.densityDpi = densityDpi;
            this.home = home;
            this.visible = visible;
            this.active = active;
            this.contentBounds = contentBounds == null ? new Rect() : new Rect(contentBounds);
            this.frameTaskId = frameTaskId;
        }

        /** An independent copy of this entry. */
        TaskEntry copy() {
            return new TaskEntry(rootTaskId, taskId, displayId, packageName, componentName,
                    topActivityName, windowingMode, bounds, activityType, densityDpi, home,
                    visible, active, userId, displayAreaFeatureId, contentBounds, frameTaskId);
        }

        /**
         * This application task as the window that {@code frame} frames, with its window bounds,
         * in the frame's window root.
         */
        TaskEntry framedBy(final TaskEntry frame) {
            return new TaskEntry(frame.rootTaskId, taskId, displayId, packageName, componentName,
                    topActivityName, windowingMode, frame.bounds, activityType, densityDpi, home,
                    visible, active, userId, displayAreaFeatureId, bounds, frame.taskId);
        }

        /**
         * A floating window: Android's freeform window, or a window that MagicDesk frames with
         * its title bar. A frame replaces Android's caption and is otherwise the same window; a
         * framed window without a title bar is a captionless one.
         */
        boolean isFreeform() {
            return "freeform".equals(windowingMode)
                    || isFramedWindow() && !isCaptionlessWindow();
        }

        boolean isFullscreen() {
            return "fullscreen".equals(windowingMode);
        }

        /**
         * A maximized Desktop window without a title bar, whose controls Desktop's title strip
         * carries: its own MULTI_WINDOW root task, or a framed window without a title bar.
         * Split-screen stages are MULTI_WINDOW children of an organizer root.
         */
        boolean isCaptionlessWindow() {
            if (isFramedWindow()) {
                final WindowFrameGeometry frame = frameGeometry();
                return frame != null && frame.title() == 0;
            }
            return MULTI_WINDOW_MODE.equals(windowingMode)
                    && rootTaskId == taskId && !home;
        }

        /**
         * A window that MagicDesk frames: the application task of a window root, whose frame
         * task draws its title bar and border; see {@link ShellWindowFrames}.
         */
        boolean isFramedWindow() {
            return frameTaskId >= 0;
        }

        /** The frame of a framed window, or null. */
        WindowFrameGeometry frameGeometry() {
            if (!isFramedWindow() || !hasBounds()) return null;
            return WindowFrameGeometry.between(
                    new ShellBounds(bounds.left, bounds.top, bounds.right, bounds.bottom),
                    new ShellBounds(contentBounds.left, contentBounds.top,
                            contentBounds.right, contentBounds.bottom));
        }

        /**
         * A floating, framed or captionless maximized window, as opposed to a fullscreen
         * application. Window semantics use this; only geometry commands, which keep a window's
         * presentation, require {@link #isBoundedFreeform}.
         */
        boolean isDesktopWindow() {
            return isFreeform() || isCaptionlessWindow() || isFramedWindow();
        }

        boolean hasBounds() {
            return bounds.right > bounds.left
                    && bounds.bottom > bounds.top;
        }

        boolean isBoundedFreeform() {
            return isFreeform() && hasBounds();
        }

        boolean isBoundedDesktopWindow() {
            return isDesktopWindow() && hasBounds();
        }

        boolean hasCrossPackageTopActivity() {
            if (topActivityName == null) {
                return false;
            }
            final int separator = topActivityName.indexOf('/');
            return separator > 0
                    && !packageName.equals(topActivityName.substring(0, separator));
        }
    }

    static final class ActionResult {
        final boolean success;
        final String message;

        ActionResult(final boolean success, final String message) {
            this.success = success;
            this.message = message;
        }
    }

    private static final class CommandResult {
        final boolean success;
        final String output;

        CommandResult(final boolean success, final String output) {
            this.success = success;
            this.output = output;
        }
    }
}
