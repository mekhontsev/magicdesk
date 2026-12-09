package io.github.mekhontsev.magicdesk;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.IBinder;
import android.os.UserHandle;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Stable process-local entry point for the optional runtime service. */
public final class MagicDeskRuntime {
    private static final String ACTION_START_AUTOMATION =
            BuildConfig.APPLICATION_ID + ".action.START_AUTOMATION";
    private static final String ACTION_START_TOOLS =
            BuildConfig.APPLICATION_ID + ".action.START_TOOLS";
    private static WeakReference<MagicDeskRuntimeBackend> sBackend =
            new WeakReference<>(null);
    static record DesktopPreparation(long id, int displayId, CompletableFuture<Void> ready) {}
    private static final java.util.Map<Long, DesktopPreparation> DESKTOP_PREPARATIONS =
            new java.util.HashMap<>();
    private static long sNextPreparation;
    private static final String EXTRA_PREPARATION = "desktopPreparation";

    private MagicDeskRuntime() {
    }

    public static void start(final Context context) {
        RuntimeCapabilities.requireDesktop();
        context.startForegroundService(
                new Intent(context, MagicDeskRuntimeService.class));
    }

    static void prepareDesktop(final Context context, final int displayId) throws IOException {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            throw new IllegalStateException("desktop preparation must run off the UI thread");
        }
        RuntimeCapabilities.requireDesktop();
        final DesktopPreparation request;
        synchronized (MagicDeskRuntime.class) {
            request = new DesktopPreparation(++sNextPreparation, displayId, new CompletableFuture<>());
            DESKTOP_PREPARATIONS.put(request.id(), request);
        }
        try {
            context.startForegroundService(new Intent(context, MagicDeskRuntimeService.class)
                    .putExtra(EXTRA_PREPARATION, request.id()));
            // EVENT_WAIT: this service request reports observer readiness or fails before HOME acquisition.
            request.ready().get(ExternalDisplayController.START_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("desktop runtime preparation interrupted", error);
        } catch (ExecutionException error) {
            throw new IOException("desktop runtime preparation failed: " + error.getCause(), error.getCause());
        } catch (TimeoutException error) {
            throw new IOException("desktop task observer preparation timed out", error);
        } finally {
            synchronized (MagicDeskRuntime.class) {
                DESKTOP_PREPARATIONS.remove(request.id());
                request.ready().cancel(false);
            }
        }
    }

    static long preparationId(final Intent intent) {
        return intent == null ? 0 : intent.getLongExtra(EXTRA_PREPARATION, 0);
    }

    static synchronized DesktopPreparation claimPreparation(long id) {
        return DESKTOP_PREPARATIONS.remove(id);
    }

    static void startTools(final Context context) {
        startTools(context, true);
    }

    static void startTools(final Context context, final boolean requestShellAccess) {
        if (requestShellAccess) { ShellAccess.resume(); }
        context.startForegroundService(new Intent(context, MagicDeskRuntimeService.class)
                .setAction(ACTION_START_TOOLS));
    }

    static boolean isToolsStart(final Intent intent) {
        return intent != null && ACTION_START_TOOLS.equals(intent.getAction());
    }

    static void startAutomation(final Context context) {
        if (context == null
                || !MagicDeskMcpPreferences.isEnabled(context)) {
            return;
        }
        context.startForegroundService(automationIntent());
    }

    static Intent automationIntent() {
        return new Intent().setClassName(BuildConfig.APPLICATION_ID,
                MagicDeskRuntimeService.class.getName()).setAction(ACTION_START_AUTOMATION);
    }

    static boolean isAutomationStart(final Intent intent) {
        return intent != null
                && ACTION_START_AUTOMATION.equals(intent.getAction());
    }

    static void retainIndependentServices(final Context context) {
        if (context == null) {
            return;
        }
        final MagicDeskRuntimeBackend backend = backend();
        if (backend == null) {
            startAutomation(context);
            return;
        }
        backend.releaseDesktopRuntime();
    }

    public static void stop(final Context context) {
        stop(context, null);
    }

    static void stop(
            final Context context,
            final Runnable completion) {
        final AtomicBoolean finished = new AtomicBoolean();
        final Runnable finish = () -> {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            ResourceCleanup.run(() -> context.stopService(new Intent(context, MagicDeskRuntimeService.class)),
                    () -> { if (completion != null) completion.run(); });
        };
        final MagicDeskRuntimeBackend backend = backend();
        if (backend != null) {
            try {
                backend.prepareForStop(finish);
            } catch (RuntimeException | Error error) {
                ResourceCleanup.rollback(error, finish);
                throw error;
            }
        } else {
            finish.run();
        }
    }

    static CompletableFuture<Void> releaseDesktopWorkspace(final DesktopWorkspaceRuntime workspace) {
        final MagicDeskRuntimeBackend backend = backend();
        if (backend == null) return CompletableFuture.completedFuture(null);
        try {
            return backend.releaseDesktopWorkspace(workspace);
        } catch (RuntimeException | Error error) {
            return CompletableFuture.failedFuture(error);
        }
    }

    public static void refreshNotification() {
        final MagicDeskRuntimeBackend backend = backend();
        if (backend != null) {
            backend.refreshNotification();
        }
    }

    static void setOperationStatus(final String status) {
        final MagicDeskRuntimeBackend backend = backend();
        if (backend != null) {
            backend.setOperationStatus(status);
        }
    }

    static void refreshDesktopTasks() {
        final MagicDeskRuntimeBackend backend = backend();
        if (backend != null) {
            backend.refreshDesktopTasks();
        }
    }

    static void desktopTransitionFinished() {
        final MagicDeskRuntimeBackend backend = backend();
        if (backend != null) { backend.desktopTransitionFinished(); }
    }

    static void configureDesktopHomeDelegate(final int displayId, final int taskId,
            final IBinder activityToken, final TaskRepository.ActionCallback callback) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) {
            callback.onComplete(new TaskRepository.ActionResult(
                    false, "desktop runtime is unavailable"));
            return;
        }
        tasks.configureDesktopHomeDelegate(displayId, taskId, activityToken, callback);
    }

    static void configureDesktopActivityInput(
            final int displayId,
            final IBinder activityToken) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null || activityToken == null) {
            return;
        }
        tasks.configureDesktopActivityInput(displayId, activityToken);
    }

    static void prepareDesktopChromeHost(
            final int displayId,
            final boolean requireTrustedOverlay,
            final TaskRepository.ActionCallback callback) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) {
            if (callback != null) {
                callback.onComplete(new TaskRepository.ActionResult(
                        false, "desktop runtime is unavailable"));
            }
            return;
        }
        tasks.prepareDesktopChromeHost(displayId, requireTrustedOverlay, callback);
    }

    static void setDesktopChromeFocusable(final int displayId, final int taskId,
            final boolean focusable, final TaskRepository.ActionCallback callback) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) {
            callback.onComplete(new TaskRepository.ActionResult(
                    false, "desktop runtime is unavailable"));
            return;
        }
        tasks.setDesktopChromeFocusable(displayId, taskId, focusable, callback);
    }

    public static void refreshPlatformState() {
        final MagicDeskRuntimeBackend backend = backend();
        if (backend != null) {
            backend.refreshPlatformState();
        }
    }

    static void refreshSettings() {
        refreshSettings(null);
    }

    static void refreshSettings(final Runnable completion) {
        final MagicDeskRuntimeBackend backend = backend();
        if (backend != null) {
            backend.refreshSettings(completion);
        } else if (completion != null) {
            completion.run();
        }
    }

    static boolean isSessionWakeLockHeld() {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.isSessionWakeLockHeld();
    }

    static void reconcileFailedDesktopLaunch(final int displayId) {
        final MagicDeskRuntimeBackend backend = backend();
        if (backend != null) {
            backend.reconcileFailedDesktopLaunch(displayId);
        }
    }

    static void scheduleLocalDesktopCleanup() {
        final MagicDeskRuntimeBackend backend = backend();
        if (backend != null) {
            backend.scheduleLocalDesktopCleanup();
        }
    }

    static boolean isPointerTransportReady(int displayId) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.isPointerTransportReady(displayId);
    }

    static boolean isFullKeyboardShortcutMode() {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.isFullKeyboardShortcutMode();
    }

    static DesktopPointerState getPointerState(final int displayId) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend == null
                ? null : backend.getPointerState(displayId);
    }

    static DesktopInputDiagnostics.Snapshot
            captureInputDiagnostics() {
        final MagicDeskRuntimeBackend backend = backend();
        return backend == null
                ? DesktopInputDiagnostics.Snapshot.unavailable()
                : backend.captureInputDiagnostics();
    }

    static void releaseDisplayInput(
            final int displayId, final java.util.function.Consumer<Boolean> completion) {
        final MagicDeskRuntimeBackend backend = backend();
        if (backend != null) {
            backend.releaseDisplayInput(displayId, completion);
        } else {
            completion.accept(true);
        }
    }

    static int inputDisplayId() {
        final MagicDeskRuntimeBackend backend = backend();
        return backend == null ? -1 : backend.inputDisplayId();
    }

    static int readyInputDisplayId() {
        final MagicDeskRuntimeBackend backend = backend();
        return backend == null ? -1 : backend.readyInputDisplayId();
    }

    static void showInputKeyboard(int displayId, TaskRepository.ActionCallback completion) {
        final MagicDeskRuntimeBackend backend = backend();
        if (backend == null) completeTaskAction(completion, false, "input runtime is not active");
        else backend.showInputKeyboard(displayId, completion);
    }

    static boolean inputTransitioning() {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.inputTransitioning();
    }

    static String inputError() {
        final MagicDeskRuntimeBackend backend = backend();
        return backend == null ? "" : backend.inputError();
    }

    static String inputKeyboardPlacementError() {
        final MagicDeskRuntimeBackend backend = backend();
        return backend == null ? "" : backend.inputKeyboardPlacementError();
    }

    static long inputSelectionVersion() {
        final MagicDeskRuntimeBackend backend = backend();
        return backend == null ? -1 : backend.inputSelectionVersion();
    }

    static void releaseSelectedInput(int displayId, TaskRepository.ActionCallback callback) {
        final MagicDeskRuntimeBackend backend = backend();
        if (backend == null) completeTaskAction(callback, true, "input runtime is not active");
        else backend.releaseSelectedInput(displayId, callback);
    }

    static DisplayInputRequests.Request selectInputDisplay(final int displayId,
            final TaskRepository.ActionCallback callback) {
        return selectInputDisplay(displayId, -1, callback);
    }

    static DisplayInputRequests.Request selectInputDisplay(final int displayId, final long expectedVersion,
            final TaskRepository.ActionCallback callback) {
        final MagicDeskRuntimeBackend backend = backend();
        if (backend == null) {
            completeTaskAction(callback, false, "input runtime is unavailable");
            return null;
        }
        return backend.selectInputDisplay(displayId, expectedVersion, callback);
    }

    static boolean movePointer(
            final int displayId,
            final float deltaX,
            final float deltaY) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null
                && backend.movePointer(displayId, deltaX, deltaY);
    }

    static boolean setPointerButtonPressed(
            final int displayId,
            final int button,
            final boolean pressed) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.setPointerButtonPressed(
                displayId, button, pressed);
    }

    static boolean clickPointer(
            final int displayId, final int button) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null
                && backend.clickPointer(displayId, button);
    }

    static boolean scrollPointer(
            final int displayId, final float amount) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null
                && backend.scrollPointer(displayId, amount);
    }


    static boolean showStart(final int displayId) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.showStart(displayId);
    }

    static boolean toggleDesktopWorkspace(final int displayId) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.toggleDesktopWorkspace(displayId);
    }

    static boolean toggleDesktopWorkspace(
            final int displayId,
            final TaskRepository.ActionCallback callback) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.toggleDesktopWorkspace(displayId, callback);
    }

    static boolean restoreLastVisibleWindows(final int displayId) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.restoreLastVisibleWindows(displayId);
    }

    static boolean advanceAltTab(final int displayId, final boolean reverse) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.advanceAltTab(displayId, reverse);
    }

    static boolean finishAltTab(final int displayId) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.finishAltTab(displayId);
    }

    static boolean cancelAltTab(final int displayId) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.cancelAltTab(displayId);
    }

    static boolean toggleShortcutHelp(final int displayId) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.toggleShortcutHelp(displayId);
    }

    static boolean toggleStart(final int displayId) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.toggleStart(displayId);
    }

    static boolean toggleNotificationCenter(final int displayId) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.toggleNotificationCenter(displayId);
    }

    static boolean toggleSystemPanel(final int displayId) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.toggleSystemPanel(displayId);
    }

    static boolean openSettings(final int displayId) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend != null && backend.openSettings(displayId);
    }

    static void parkDesktopTasks(
            final DesktopDisplayTarget source,
            final boolean remember,
            final DesktopTaskParkingRuntime.ReleasePreparation preparation,
            final DesktopTaskParkingRuntime.ResultCallback callback) {
        final DesktopTaskParkingRuntime parking = desktopTaskParking();
        if (parking != null) {
            parking.park(source, remember, preparation, callback);
        } else if (callback != null) {
            callback.onComplete(false);
        }
    }

    static void preserveDesktopTasks(final int displayId) {
        final DesktopTaskParkingRuntime parking = desktopTaskParking();
        if (parking != null) {
            parking.preserve(displayId);
        }
    }

    static void onDesktopHostReadyForParkedTasks(final int displayId) {
        final DesktopTaskParkingRuntime parking = desktopTaskParking();
        if (parking != null) {
            parking.onDesktopHostReady(displayId);
        }
    }

    static void clearParkedDesktopTasks() {
        final DesktopTaskParkingRuntime parking = desktopTaskParking();
        if (parking != null) {
            parking.clear();
        }
    }

    static List<TaskRepository.TaskEntry> getVisibleFreeformTasks(
            final int displayId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks == null ? null : tasks.getVisibleFreeformTasks(displayId);
    }

    static boolean isTaskObserverReady(final int displayId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks != null && tasks.isTaskObserverReady();
    }

    static TaskRepository.Snapshot observedTaskSnapshot(final int displayId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks == null ? null : tasks.observedTaskSnapshot(displayId);
    }

    static java.util.Set<Integer> windowingTasks(final int displayId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks == null ? java.util.Set.of() : tasks.windowingTasks(displayId);
    }

    /** Whether Desktop frames the windows of {@code displayId}; null without a configured Desktop. */
    static WindowFraming windowFraming(final int displayId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks == null ? null : tasks.windowFraming(displayId);
    }

    static int taskInputFocusTarget(final int displayId, final int observedTaskId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        final int pending = tasks == null ? -1 : tasks.pendingTaskFocus(displayId);
        return pending >= 0 ? pending : observedTaskId;
    }

    static void setWindowLayoutPolicy(int displayId, WindowLayoutPolicy policy,
            TaskRepository.ActionCallback callback) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) {
            callback.onComplete(new TaskRepository.ActionResult(false, "desktop task runtime unavailable"));
        } else {
            tasks.setWindowLayoutPolicy(policy, callback);
        }
    }

    static TaskRepository.Snapshot selectDesktopTaskSnapshot(
            final int displayId,
            final TaskRepository.Snapshot snapshot) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) {
            return new TaskRepository.Snapshot(
                    Collections.emptyList(),
                    false,
                    "desktop task runtime unavailable");
        }
        return tasks.selectDesktopTaskSnapshot(displayId, snapshot);
    }

    static int launchWindowedTask(
            final int displayId,
            final Intent intent,
            final Rect bounds,
            final int densityDpi) throws IOException {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) {
            throw new IOException("desktop task runtime unavailable");
        }
        return tasks.launchWindowedTask(
                displayId, intent, bounds, densityDpi);
    }

    static int launchFullscreenTask(
            final int displayId,
            final Intent intent,
            final int densityDpi) throws IOException {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) {
            throw new IOException("desktop task runtime unavailable");
        }
        return tasks.launchFullscreenTask(displayId, intent, densityDpi);
    }

    static boolean attachWindowedTask(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final int densityDpi) throws IOException {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) {
            throw new IOException("desktop task runtime unavailable");
        }
        return tasks.attachWindowedTask(
                displayId, taskId, bounds, densityDpi);
    }

    /** See {@link DesktopTaskRuntime#transferWindowedTask}. */
    static String transferWindowedTask(
            final int displayId,
            final int taskId,
            final int sourceDisplayId,
            final Rect bounds,
            final DesktopTransitionSurfaceProbe.Reference surfaceReference,
            final int densityDpi) throws IOException {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) {
            throw new IOException("desktop task runtime unavailable");
        }
        return tasks.transferWindowedTask(
                displayId, taskId, sourceDisplayId, bounds, surfaceReference, densityDpi);
    }

    static boolean attachFullscreenTask(
            final int displayId,
            final int taskId,
            final int densityDpi) throws IOException {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) {
            throw new IOException("desktop task runtime unavailable");
        }
        return tasks.attachFullscreenTask(
                displayId, taskId, densityDpi);
    }

    static int launchAppShortcut(
            final int displayId,
            final String packageName,
            final String shortcutId,
            final UserHandle user,
            final int windowingMode,
            final Rect bounds,
            final int densityDpi,
            final int existingTaskId) throws IOException {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) {
            throw new IOException("desktop task runtime unavailable");
        }
        return tasks.launchAppShortcut(
                displayId,
                packageName,
                shortcutId,
                user,
                windowingMode,
                bounds,
                densityDpi,
                existingTaskId);
    }

    static int launchPendingActivity(
            final int displayId,
            final AppLaunchTarget target,
            final PendingIntent pendingIntent,
            final int windowingMode,
            final Rect bounds,
            final int densityDpi,
            final int existingTaskId) throws IOException {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) {
            throw new IOException("desktop task runtime unavailable");
        }
        return tasks.launchPendingActivity(
                displayId,
                target,
                pendingIntent,
                windowingMode,
                bounds,
                densityDpi,
                existingTaskId);
    }

    static boolean applyAppPresentation(final AppIdentity application,
            final TaskRepository.ActionCallback callback) {
        if (application == null) { return false; }
        final List<Integer> displays = DesktopRuntimeBridge.getWorkspaces().stream()
                .filter(DesktopSessionSnapshot::hasHost)
                .map(DesktopSessionSnapshot::activeWorkspaceDisplayId).toList();
        if (displays.isEmpty()) { return false; }
        applyAppPresentation(application, displays, 0, new java.util.ArrayList<>(), callback);
        return true;
    }

    private static void applyAppPresentation(final AppIdentity application,
            final List<Integer> displays, final int index, final List<String> failures,
            final TaskRepository.ActionCallback callback) {
        if (index == displays.size()) {
            completeTaskAction(callback, failures.isEmpty(), String.join("; ", failures));
            return;
        }
        final int displayId = displays.get(index);
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        final Runnable next = () -> applyAppPresentation(
                application, displays, index + 1, failures, callback);
        if (tasks == null) { next.run(); return; }
        final int density = DesktopTaskPresentationPolicy.resolveDensityDpi(application, displayId);
        if (!tasks.applyAppPresentation(application, density, result -> {
            if (!result.success) { failures.add("display " + displayId + ": " + result.message); }
            next.run();
        })) {
            next.run();
        }
    }

    static void noteTaskLaunchFocus(
            final int displayId, final int taskId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks != null) {
            tasks.noteTaskLaunchFocus(displayId, taskId);
        }
    }

    static void launchTaskAction(
            final int displayId,
            final int taskId,
            final Intent intent) throws IOException {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) {
            throw new IOException("desktop task runtime unavailable");
        }
        tasks.launchTaskAction(displayId, taskId, intent);
    }

    static void closeTask(
            final TaskRepository.TaskEntry task,
            final TaskRepository.ActionCallback callback) {
        closeTask(task, null, callback);
    }

    static void closeTask(final TaskRepository.TaskEntry task, final DesktopDisplayInfo independentDisplay,
            final TaskRepository.ActionCallback callback) {
        TaskCommandQueue.execute(() -> {
            try {
                if (task == null || DesktopOperations.isSessionTransitionInProgress()) {
                    throw new IOException("task unavailable or desktop transition in progress");
                }
                final TaskRepository.TaskEntry live = ApplicationTaskPlacement.requireLive(task);
                if (independentDisplay != null) ApplicationTaskPlacement.requireIndependent(live, independentDisplay);
                if (BuiltInWindowRegistry.requestClose(live, false, callback)) return;
                if (independentDisplay != null || !ApplicationTaskPlacement.isManaged(live)) {
                    final TaskRepository.ActionResult result = TaskRepository.closeTaskNow(live);
                    if (callback != null) callback.onComplete(result);
                    return;
                }
                final DesktopTaskRuntime tasks = desktopTasks(live.displayId);
                if (tasks == null || !tasks.closeTask(live, callback)) {
                    throw new IOException("desktop task owner is unavailable");
                }
            } catch (IOException | RuntimeException error) {
                if (callback != null) callback.onComplete(new TaskRepository.ActionResult(
                        false, ShellAccess.usefulMessage(error)));
            }
        });
    }

    static boolean makeTaskFullscreen(
            final TaskRepository.TaskEntry task,
            final TaskRepository.ActionCallback callback) {
        final DesktopTaskRuntime tasks = desktopTasks(task == null ? -1 : task.displayId);
        return tasks != null && tasks.makeTaskFullscreen(task, callback);
    }

    static void forceStopApplication(final AppIdentity application,
            final TaskRepository.ActionCallback callback) {
        // Force-stop is application-wide; each workspace observes the removals.
        TaskRepository.forceStop(application, callback);
    }

    static void forceStopTaskApplication(final TaskRepository.TaskEntry task,
            final TaskRepository.ActionCallback callback) {
        TaskCommandQueue.execute(() -> {
            try {
                final TaskRepository.TaskEntry live = ApplicationTaskPlacement.requireLive(task);
                if (BuiltInWindowRegistry.requestClose(live, true, callback)) return;
                forceStopApplication(AppProfile.current(MagicDeskApplication.applicationContext()).application(live), callback);
            } catch (IOException | RuntimeException error) {
                if (callback != null) callback.onComplete(new TaskRepository.ActionResult(false, ShellAccess.usefulMessage(error)));
            }
        });
    }

    static List<TaskRepository.TaskEntry> getLastVisibleFreeformTasks(
            final int displayId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks == null
                ? Collections.emptyList()
                : tasks.getLastVisibleFreeformTasks(displayId);
    }

    static Boolean hasVisibleAppTaskSnapshot(final int displayId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks == null ? null : tasks.hasVisibleAppTaskSnapshot(displayId);
    }

    static DesktopDisplayTaskState.Capture beginFullscreenTransition(
            final int displayId,
            final List<TaskRepository.TaskEntry> visibleTasks,
            final int excludedTaskId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks == null ? null : tasks.beginFullscreenTransition(
                displayId, visibleTasks, excludedTaskId);
    }

    static void forgetVisibleFreeformTasks(final int displayId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks != null) {
            tasks.forgetVisibleFreeformTasks(displayId);
        }
    }

    static void focusDesktopTask(
            final int displayId,
            final int taskId,
            final TaskRepository.ActionCallback callback) {
        if (displayId < 0 || taskId < 0) {
            completeTaskAction(callback, false, "invalid task");
            return;
        }
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks != null) {
            tasks.focusDesktopTask(displayId, taskId, callback);
        } else if (DesktopRuntimeBridge.getSessionSnapshot(displayId)
                .activeWorkspaceDisplayId() == displayId) {
            completeTaskAction(
                    callback, false, "desktop task runtime unavailable");
        } else {
            TaskRepository.runFocusAction(displayId,
                    Collections.singletonList(Integer.valueOf(taskId)), callback);
        }
    }

    static void showDesktop(
            final int displayId,
            final int desktopHostTaskId,
            final TaskRepository.ActionCallback callback) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks != null) {
            tasks.showDesktop(displayId, desktopHostTaskId, callback);
        } else {
            completeTaskAction(
                    callback, false, "desktop task runtime unavailable");
        }
    }

    static void presentDesktopWorkspace(
            final int displayId,
            final int desktopHostTaskId,
            final TaskRepository.ActionCallback callback) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks != null) {
            tasks.presentDesktopWorkspace(
                    displayId, desktopHostTaskId, callback);
        } else {
            completeTaskAction(
                    callback, false, "desktop task runtime unavailable");
        }
    }

    static void restoreShowDesktopWorkspace(
            final int displayId,
            final int desktopHostTaskId,
            final TaskRepository.ActionCallback callback) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks != null) {
            tasks.restoreShowDesktopWorkspace(
                    displayId, desktopHostTaskId, callback);
        } else {
            completeTaskAction(
                    callback, false, "desktop task runtime unavailable");
        }
    }

    static void toggleShowDesktopWorkspace(
            final int displayId,
            final int desktopHostTaskId,
            final TaskRepository.ActionCallback callback) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks != null) {
            tasks.toggleShowDesktopWorkspace(
                    displayId, desktopHostTaskId, callback);
        } else {
            completeTaskAction(
                    callback, false, "desktop task runtime unavailable");
        }
    }

    static void restoreDesktopWorkspace(
            final int displayId,
            final List<Integer> backToFrontTaskIds,
            final TaskRepository.ActionCallback callback) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks != null) {
            tasks.restoreDesktopWorkspace(
                    displayId, backToFrontTaskIds, callback);
        } else {
            completeTaskAction(
                    callback, false, "desktop task runtime unavailable");
        }
    }

    static void toggleTaskbarTask(
            final int displayId,
            final int taskId,
            final TaskRepository.ActionCallback callback) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) {
            completeTaskAction(callback, false, "desktop task runtime unavailable");
            return;
        }
        tasks.toggleTaskbarTask(displayId, taskId, callback);
    }

    static boolean handleActiveTaskShortcut(final DesktopWindowAction shortcut) {
        final DesktopTaskRuntime tasks = desktopTasks(inputDisplayId());
        return tasks != null && tasks.handleActiveTaskShortcut(shortcut);
    }

    static void concealTask(int displayId, int taskId, TaskRepository.ActionCallback callback) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) { completeTaskAction(callback, false, "desktop task runtime unavailable"); return; }
        tasks.concealTask(displayId, taskId, callback);
    }

    static boolean isTaskConcealed(int displayId, int taskId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks != null && tasks.isTaskConcealed(displayId, taskId);
    }

    static boolean arrangeTask(final int displayId, final int taskId, final DesktopWindowAction shortcut) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks != null && tasks.arrangeTask(taskId, shortcut);
    }

    static void setMaximized(int displayId, int taskId, io.github.mekhontsev.magicdesk.hosted.HostedMaximization maximized, TaskRepository.ActionCallback callback) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) { completeTaskAction(callback, false, "desktop task runtime unavailable"); return; }
        tasks.setMaximized(displayId, taskId, maximized, callback);
    }

    static void setWindowBounds(
            final int displayId,
            final int taskId,
            final Rect bounds,
            final TaskRepository.ActionCallback callback) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) {
            completeTaskAction(
                    callback, false, "desktop task runtime unavailable");
            return;
        }
        tasks.setWindowBounds(displayId, taskId, bounds, callback);
    }

    static void noteManualFreeformTransition(final int displayId, final int taskId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks != null) {
            tasks.noteManualFreeformTransition(taskId);
        }
    }

    static void beginExplicitWindowedLaunch(final int displayId, final int taskId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks != null) {
            tasks.beginExplicitWindowedLaunch(taskId);
        }
    }

    static boolean protectExplicitFullscreenTask(
            final int displayId,
            final int taskId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks != null
                && tasks.protectExplicitFullscreenTask(displayId, taskId);
    }

    static java.io.Closeable preservePhoneTouchpad(int displayId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks == null ? null : tasks.preservePhoneTouchpad();
    }

    static void touchpadRequestChanged(int displayId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks != null) tasks.syncPhoneTouchpadRequest(displayId);
    }

    static boolean disableExternalTaskMigrationProtection(final int displayId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks == null || tasks.disableExternalTaskMigrationProtection();
    }

    static boolean dismissTransientActivity() {
        final DesktopTaskRuntime tasks = desktopTasks(inputDisplayId());
        return tasks != null && tasks.dismissTransientActivity();
    }

    static boolean sendSystemBack() {
        final DesktopTaskRuntime tasks = desktopTasks(inputDisplayId());
        return tasks != null && tasks.sendSystemBack();
    }

    static void backToTask(int displayId, int taskId, TaskRepository.ActionCallback callback) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks == null) completeTaskAction(callback, false, "desktop task runtime unavailable");
        else tasks.backToTask(displayId, taskId, callback);
    }

    static boolean startSelfTestTaskStackGuard(
            final int displayId,
            final int hostTaskId,
            final String stage) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks != null && tasks.startSelfTestTaskStackGuard(
                displayId, hostTaskId, stage);
    }

    static void setSelfTestTaskStackGuardStage(final int displayId, final String stage) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        if (tasks != null) {
            tasks.setSelfTestTaskStackGuardStage(stage);
        }
    }

    static SelfTestTaskStackReport stopSelfTestTaskStackGuard(final int displayId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks == null
                ? SelfTestTaskStackReport.unavailable(
                        "desktop task runtime unavailable")
                : tasks.stopSelfTestTaskStackGuard();
    }

    static TaskWindowSnapshot inspectTaskWindow(
            final int displayId,
            final int taskId) {
        final DesktopTaskRuntime tasks = desktopTasks(displayId);
        return tasks == null
                ? null : tasks.inspectTaskWindow(displayId, taskId);
    }

    static synchronized void attach(
            final MagicDeskRuntimeBackend backend) {
        if (backend != null) {
            sBackend = new WeakReference<>(backend);
        }
    }

    static synchronized void detach(
            final MagicDeskRuntimeBackend backend) {
        if (sBackend.get() == backend) {
            sBackend.clear();
        }
    }

    private static synchronized MagicDeskRuntimeBackend backend() {
        final MagicDeskRuntimeBackend backend = sBackend.get();
        return backend != null && backend.isAvailable() ? backend : null;
    }

    private static DesktopTaskRuntime desktopTasks(final int displayId) {
        final MagicDeskRuntimeBackend backend = backend();
        return backend == null ? null : backend.desktopTasks(displayId);
    }

    private static DesktopTaskParkingRuntime desktopTaskParking() {
        final MagicDeskRuntimeBackend backend = backend();
        return backend == null ? null : backend.desktopTaskParking();
    }

    private static void completeTaskAction(
            final TaskRepository.ActionCallback callback,
            final boolean success,
            final String message) {
        if (callback != null) {
            callback.onComplete(
                    new TaskRepository.ActionResult(success, message));
        }
    }
}
