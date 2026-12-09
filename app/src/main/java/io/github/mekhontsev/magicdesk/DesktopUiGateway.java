package io.github.mekhontsev.magicdesk;

import android.content.Intent;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.View;
import android.widget.Toast;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Process-local gateway to the live desktop host Activity. */
final class DesktopUiGateway {
    private static final String TAG = "MagicDesk";

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final Object mHostLock = new Object();
    private final DesktopSessionRegistry mSession;
    // Guarded by mHostLock. A new residency on the same display may close before the old one finishes.
    private final java.util.Map<Integer, CompletableFuture<Void>> mClosing = new java.util.HashMap<>();

    private final java.util.Map<android.view.Window, DesktopAutomationUiRegistry> mUiWindows =
            new java.util.WeakHashMap<>();

    void registerUiWindow(final android.view.Window window, final DesktopAutomationUiRegistry registry) {
        mUiWindows.put(window, registry);
    }

    void unregisterUiWindow(final android.view.Window window) {
        mUiWindows.remove(window);
    }

    DesktopUiGateway(final DesktopSessionRegistry session) {
        mSession = session;
    }

    // UI-thread only. A phone HOME registry is not a desktop session host.
    private DesktopAutomationUiRegistry automationUi(final int displayId) {
        DesktopAutomationUiRegistry visible = null;
        boolean ambiguous = false;
        for (final java.util.Map.Entry<android.view.Window, DesktopAutomationUiRegistry> entry
                : mUiWindows.entrySet()) {
            final android.view.View decor = entry.getKey().peekDecorView();
            if (decor == null || !decor.isAttachedToWindow() || !decor.isShown()
                    || decor.getWindowVisibility() != android.view.View.VISIBLE
                    || decor.getDisplay() == null || decor.getDisplay().getDisplayId() != displayId) { continue; }
            if (decor.hasWindowFocus()) { return entry.getValue(); }
            ambiguous |= visible != null;
            visible = entry.getValue();
        }
        // Global keyboard focus can be on another display. A sole visible Start
        // still owns its local controls; multiple unfocused windows are ambiguous.
        if (!ambiguous && visible != null) { return visible; }
        final DesktopShellActivity desktop = usableDesktop(displayId, false);
        return desktop != null && desktop.getCurrentDisplayId() == displayId
                ? desktop.automationUi() : null;
    }

    boolean registerDesktop(
            final DesktopShellActivity activity,
            final DesktopDisplayTarget target,
            final DesktopSessionPolicy policy) {
        final DesktopShellActivity previous;
        final int displayId = activity.getCurrentDisplayId();
        synchronized (mHostLock) {
            previous = reconcileSessionHostLocked(displayId);
            if (previous == activity) {
                return true;
            }
            if (!mSession.registerHost(
                    displayId,
                    activity.getTaskId(),
                    target,
                    policy)) {
                recordSession(
                        "host_registration_rejected",
                        displayId,
                        activity.getTaskId());
                return false;
            }
            mSession.workspace(displayId).attachHost(activity);
            AppWindowStateStore.beginSession(mSession.workspace(displayId), mSession.snapshot(displayId).policy());
        }
        MagicDeskRuntime.refreshDesktopTasks();
        recordSession("host_registered", displayId, activity.getTaskId());
        return true;
    }

    DesktopShellActivity desktopHomeRecipient(final DesktopShellActivity activity) {
        final Intent intent = activity.getIntent();
        // Android may create HOME in each organizer area on either display.
        // Secondary HOME must delegate too; finishing it causes a relaunch loop.
        if (intent == null || !Intent.ACTION_MAIN.equals(intent.getAction())
                || !(intent.hasCategory(Intent.CATEGORY_HOME)
                        || intent.hasCategory(Intent.CATEGORY_SECONDARY_HOME))) {
            return null;
        }
        final DesktopShellActivity host;
        synchronized (mHostLock) {
            host = reconcileSessionHostLocked(activity.getCurrentDisplayId());
            if (host == null || host.getTaskId() == activity.getTaskId()
                    || host.getCurrentDisplayId() != activity.getCurrentDisplayId()) {
                return null;
            }
        }
        return host;
    }

    void unregister(final DesktopShellActivity activity) {
        final boolean changingConfigurations =
                activity.isChangingConfigurations();
        final int displayId = activity.getCurrentDisplayId();
        final DesktopWorkspaceRuntime workspace;
        final CompletableFuture<Void> closed;
        synchronized (mHostLock) {
            workspace = mSession.workspace(displayId);
            if (workspace == null || workspace.host() != activity) return;
            mSession.unregisterHost(displayId, changingConfigurations);
            if (changingConfigurations) return;
            closed = beginCloseLocked(displayId);
        }
        releaseClosedWorkspace(workspace, null, closed);
        recordSession("host_unregistered", displayId, activity.getTaskId());
    }

    CompletableFuture<Void> closeDesktopWorkspace(final int displayId) {
        return closeDesktopWorkspace(displayId, null);
    }

    private CompletableFuture<Void> closeDesktopWorkspace(
            final int displayId, final DesktopDisplayTarget expected) {
        final DesktopShellActivity activity;
        final DesktopWorkspaceRuntime workspace;
        final CompletableFuture<Void> closed;
        synchronized (mHostLock) {
            workspace = mSession.workspace(displayId);
            if (workspace == null) {
                final var pending = mClosing.get(displayId);
                return pending != null ? pending : CompletableFuture.completedFuture(null);
            }
            if (expected != null && !expected.sameBinding(workspace.snapshot().target)) {
                return CompletableFuture.completedFuture(null);
            }
            activity = usableDesktopLocked(displayId, false);
            mSession.close(displayId);
            closed = beginCloseLocked(displayId);
        }
        releaseClosedWorkspace(workspace, activity, closed);
        if (expected != null) recordSession("target_cleared", displayId, -1);
        return closed;
    }

    private CompletableFuture<Void> beginCloseLocked(int displayId) {
        final var closed = new CompletableFuture<Void>();
        mClosing.put(displayId, closed);
        return closed;
    }

    private void releaseClosedWorkspace(final DesktopWorkspaceRuntime workspace,
            final DesktopShellActivity activity, final CompletableFuture<Void> closed) {
        final int displayId = workspace.displayId;
        final var dispatch = CompletableFuture.completedFuture(null).thenRun(() -> ResourceCleanup.run(
                () -> DesktopSelfTestRunState.noteDesktopSessionClosed(workspace.policy, displayId),
                () -> { if (workspace.policy.persistWorkspace) MagicDeskRuntime.preserveDesktopTasks(displayId); }
        ));
        final var observers = MagicDeskRuntime.releaseDesktopWorkspace(workspace);
        final var released = observers.handle((unused, failure) -> null);
        // Each part retains the retired owner, even if the display is reused before dispatch.
        final var saved = released.thenRunAsync(() -> flushWindowSessionState(workspace), TaskCommandQueue::execute);
        final var hostClosed = released.thenRunAsync(() -> ResourceCleanup.run(
                () -> { if (activity != null) activity.releaseDesktopUiWindows(); },
                () -> { if (activity != null && !activity.isFinishing()) activity.finishAndRemoveTask(); },
                MagicDeskRuntime::refreshDesktopTasks,
                () -> { if (displayId == Display.DEFAULT_DISPLAY) MagicDeskRuntime.scheduleLocalDesktopCleanup(); }
        ), this::dispatchCloseUi);
        CompletableFuture.allOf(dispatch, observers, saved, hostClosed).whenComplete((ignored, error) -> {
            if (error == null) closed.complete(null);
            else {
                closed.completeExceptionally(error);
                Log.w(TAG, "Could not finish workspace close: display=" + displayId, error);
            }
            synchronized (mHostLock) { mClosing.remove(displayId, closed); }
        });
    }

    private void dispatchCloseUi(final Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) action.run();
        else if (!mMainHandler.post(action)) throw new RejectedExecutionException("Desktop UI unavailable");
    }

    private static void flushWindowSessionState(final DesktopWorkspaceRuntime workspace) {
        if (!AppWindowStateStore.endSession(workspace)) {
            throw new IllegalStateException("Could not flush desktop window session state");
        }
    }

    DesktopSessionSnapshot sessionSnapshot(final int displayId) {
        synchronized (mHostLock) {
            reconcileSessionHostLocked(displayId);
            return mSession.snapshot(displayId);
        }
    }

    List<DesktopSessionSnapshot> sessionSnapshots() {
        synchronized (mHostLock) {
            for (final DesktopSessionSnapshot snapshot : mSession.snapshots()) {
                if (snapshot.target() != null) {
                    reconcileSessionHostLocked(snapshot.target().workspaceDisplayId);
                }
            }
            return mSession.snapshots();
        }
    }

    boolean hasWorkspaces() {
        synchronized (mHostLock) {
            return mSession.hasWorkspaces();
        }
    }

    java.util.Set<Integer> workspaceDisplayIds() {
        synchronized (mHostLock) {
            return mSession.displayIds();
        }
    }

    DesktopWorkspaceRuntime workspace(final int displayId) {
        synchronized (mHostLock) {
            return mSession.workspace(displayId);
        }
    }

    void noteDesktopTarget(final DesktopDisplayTarget target) {
        noteDesktopTarget(target, DesktopSessionPolicy.USER);
    }

    void noteDesktopTarget(
            final DesktopDisplayTarget target,
            final DesktopSessionPolicy policy) {
        if (target == null) {
            return;
        }
        synchronized (mHostLock) {
            mSession.noteTarget(target, policy);
        }
        recordSession("target_selected", target.workspaceDisplayId, -1);
    }

    void clearDesktopTarget(final DesktopDisplayTarget target) {
        if (target != null) closeDesktopWorkspace(target.workspaceDisplayId, target);
    }

    DesktopViewport getDesktopViewport(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null || activity.getCurrentDisplayId() != displayId) {
            return null;
        }
        return activity.getDesktopViewport();
    }

    Rect getDesktopWorkAreaBounds(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null || activity.getCurrentDisplayId() != displayId) {
            return null;
        }
        return activity.getDesktopWorkAreaBounds();
    }

    Boolean hostsWindowControls(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null || activity.getCurrentDisplayId() != displayId) {
            return null;
        }
        return activity.hostsWindowControls();
    }

    /**
     * The window catalog of the display's Desktop, or null without one. UI thread only: a closed
     * catalog belongs to a Desktop that is gone, and its successor publishes a new one.
     */
    ShellTaskCatalog shellTasks(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null || activity.getCurrentDisplayId() != displayId) {
            return null;
        }
        try {
            return activity.shellTasks();
        } catch (IllegalStateException unavailable) {
            return null;
        }
    }

    /** The application of a window in the display's Desktop catalog, or null. UI thread only. */
    AppItem shellTaskApplication(final int displayId, final int taskId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        return activity == null || activity.getCurrentDisplayId() != displayId
                ? null : activity.shellTaskApplication(taskId);
    }

    boolean showWindowMenu(final int displayId, final int taskId, final float x, final float y) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        return activity != null && activity.getCurrentDisplayId() == displayId
                && activity.showWindowMenu(taskId, x, y);
    }

    Rect getDesktopTaskbarBounds(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null || activity.getCurrentDisplayId() != displayId) {
            return null;
        }
        final DesktopTaskbarHost taskbarHost = activity.taskbarHost();
        return taskbarHost == null
                ? activity.getTaskbarBounds() : taskbarHost.appliedBounds();
    }

    boolean revealPhoneTaskbar() {
        final DesktopShellActivity activity = usableDesktop(Display.DEFAULT_DISPLAY, false);
        if (activity == null) {
            return false;
        }
        postToHost(activity, activity::revealTaskbar);
        return true;
    }

    boolean showStart(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, true);
        if (activity == null) {
            return false;
        }
        postToHost(activity, activity::showStartFromRuntime);
        return true;
    }

    boolean launchDesktopShortcut(
            final DesktopApplicationShortcut shortcut,
            final DesktopLaunchArguments arguments,
            final String desktopFilePath,
            final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        return activity != null
                && activity.getCurrentDisplayId() == displayId
                && activity.launchDesktopShortcut(
                        shortcut, arguments, desktopFilePath);
    }

    boolean launchDesktopWebShortcut(
            final DesktopWebShortcut shortcut,
            final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        return activity != null
                && activity.getCurrentDisplayId() == displayId
                && activity.launchDesktopWebShortcut(shortcut);
    }

    DesktopActivityLaunchResult launchAutomationRequestObserved(
            final DesktopLaunchRequest request,
            final int displayId,
            final long timeoutMillis) {
        return observeLaunch(timeoutMillis, done -> launchAutomationRequest(request, displayId, done));
    }

    void launchAutomationRequest(final DesktopLaunchRequest request, final int displayId,
            final DesktopActivityLaunchResult.Completion completion) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        dispatchLaunch(activity, displayId, completion, () -> activity.launchAutomationRequest(request, completion));
    }

    private static DesktopActivityLaunchResult observeLaunch(long timeoutMillis,
            java.util.function.Consumer<DesktopActivityLaunchResult.Completion> submit) {
        if (timeoutMillis <= 0) throw new IllegalArgumentException("launch completion timeout must be positive");
        if (Looper.myLooper() == Looper.getMainLooper())
            return DesktopActivityLaunchResult.failed("observed launch cannot block the UI thread");
        var receipt = new DesktopActivityLaunchResult.Awaiter();
        submit.accept(receipt);
        return receipt.await(timeoutMillis);
    }

    private void dispatchLaunch(DesktopShellActivity host, int displayId,
            DesktopActivityLaunchResult.Completion completion, Runnable launch) {
        Runnable dispatch = () -> {
            if (!completion.beginDispatch()) return;
            if (!isCurrentHost(host) || host.getCurrentDisplayId() != displayId) {
                completion.onComplete(DesktopActivityLaunchResult.failed("desktop host became unavailable"));
                return;
            }
            try { launch.run(); }
            catch (RuntimeException error) { completion.onComplete(DesktopActivityLaunchResult.failed(error)); }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) dispatch.run();
        else if (!mMainHandler.post(dispatch)) completion.onComplete(DesktopActivityLaunchResult.failed("desktop UI unavailable"));
    }

    boolean openFilesAt(final String path, final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null || path == null
                || activity.getCurrentDisplayId() != displayId) {
            return false;
        }
        postToHost(activity, () -> activity.openFilesAt(path));
        return true;
    }

    void launchApplication(
            final AppIdentity application,
            final AppLaunchTarget target,
            final DesktopLaunchPresentation presentation,
            final int displayId, final DesktopActivityLaunchResult.Completion completion) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null
                || application == null
                || application.profileSerialNumber != activity.appProfile().serialNumber
                || target == null
                || !application.packageName.equals(target.packageName)
                || presentation == null
                || activity.getCurrentDisplayId() != displayId) {
            completion.onComplete(DesktopActivityLaunchResult.failed("desktop launch target is unavailable"));
            return;
        }
        dispatchLaunch(activity, displayId, completion, () -> {
            final AppItem app = activity.findOrLoadApp(activity.getLauncherApps(), application, target);
            if (app == null) {
                completion.onComplete(DesktopActivityLaunchResult.failed("application launcher is unavailable"));
            } else {
                activity.launchForPresentation(app, presentation, null, completion);
            }
        });
    }

    DesktopActivityLaunchResult launchApplicationObserved(
            final AppIdentity application,
            final AppLaunchTarget target,
            final DesktopLaunchPresentation presentation,
            final int displayId,
            final long timeoutMillis) {
        return observeLaunch(timeoutMillis, done -> launchApplication(application, target, presentation, displayId, done));
    }

    DesktopActivityLaunchResult invokeAppActionObserved(
            final AppIdentity application,
            final AppLaunchTarget target,
            final String actionId,
            final DesktopLaunchPresentation presentation,
            final int displayId,
            final long timeoutMillis) {
        try {
            AndroidIntegrationGateway.requireShortcutPresentation(presentation);
        } catch (IllegalArgumentException error) {
            return DesktopActivityLaunchResult.failed(error.getMessage());
        }
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null || application == null
                || application.profileSerialNumber != activity.appProfile().serialNumber
                || target == null
                || !application.packageName.equals(target.packageName)
                || actionId == null || actionId.isEmpty()
                || activity.getCurrentDisplayId() != displayId) {
            return DesktopActivityLaunchResult.failed(
                    "desktop host is unavailable");
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return DesktopActivityLaunchResult.failed(
                    "observed launch cannot block the UI thread");
        }
        final List<AppShortcutAction> shortcuts;
        try {
            shortcuts = new AppShortcutRepository(activity).loadAll(application, target);
        } catch (RuntimeException error) {
            Log.w(TAG, "Cannot load published application shortcuts", error);
            return DesktopActivityLaunchResult.failed(ShellAccess.usefulMessage(error));
        }
        return observeLaunch(timeoutMillis, completion -> dispatchLaunch(activity, displayId, completion, () -> {
            final AppItem app = activity.findOrLoadApp(
                    activity.getLauncherApps(), application, target);
            if (app == null) {
                completion.onComplete(DesktopActivityLaunchResult.failed(
                        "application launcher is unavailable"));
                return;
            }
            for (final AppShortcutAction action : shortcuts) {
                if (actionId.equals(action.id)) {
                    activity.launchShortcut(
                            app,
                            action,
                            presentation.mode,
                            completion);
                    return;
                }
            }
            completion.onComplete(DesktopActivityLaunchResult.failed(
                    "published application shortcut is unavailable"));
        }));
    }


    void showTransientStatus(
            final String message,
            final boolean longDuration) {
        final DesktopShellActivity activity = usableDesktop(MagicDeskRuntime.inputDisplayId(), false);
        if (activity == null) {
            return;
        }
        postToHost(activity, () -> {
            Toast.makeText(
                    activity,
                    message,
                    longDuration ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT)
                    .show();
        });
    }

    void refreshDesktopControls() {
        for (final DesktopSessionSnapshot workspace : sessionSnapshots()) {
            final DesktopShellActivity activity = usableDesktop(workspace.activeWorkspaceDisplayId(), false);
            if (activity != null) { postToHost(activity, activity::updateDesktopControls); }
        }
    }

    void refreshTaskPresentations() {
        for (final DesktopSessionSnapshot workspace : sessionSnapshots()) {
            final DesktopShellActivity activity = usableDesktop(workspace.activeWorkspaceDisplayId(), false);
            if (activity != null) postToHost(activity, () -> activity.renderTaskbarPins(activity.getLauncherApps()));
        }
    }

    boolean refreshDesktopInputFocus(
            final int displayId,
            final int focusedTaskId) {
        return refreshDesktopInputFocus(displayId, focusedTaskId, null);
    }

    boolean refreshDesktopInputFocus(
            final int displayId,
            final int focusedTaskId,
            final Runnable completion) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null
                || activity.getCurrentDisplayId() != displayId) {
            if (completion != null) {
                completion.run();
            }
            return false;
        }
        activity.runOnUiThread(() -> {
            if (!isCurrentHost(activity)) {
                if (completion != null) { completion.run(); }
                return;
            }
            activity.setDesktopWindowFocusable(
                    MagicDeskRuntime.taskInputFocusTarget(displayId, focusedTaskId)
                            == activity.getTaskId());
            activity.refreshDesktopInputFocus(completion);
        });
        return true;
    }

    boolean restoreLastVisibleWindows(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null) {
            return false;
        }
        postToHost(activity, activity::restoreLastVisibleWindows);
        return true;
    }

    boolean toggleDesktopWorkspace(final int displayId) {
        return toggleDesktopWorkspace(displayId, null);
    }

    boolean toggleDesktopWorkspace(
            final int displayId,
            final TaskRepository.ActionCallback callback) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null) {
            return false;
        }
        activity.runOnUiThread(() -> {
            if (!isCurrentHost(activity)) {
                completeTaskAction(
                        callback, false, "desktop UI is unavailable");
                return;
            }
            activity.hideAllPanels();
            activity.setTaskbarVisible(true);
            toggleShowDesktopWorkspaceOnDisplay(displayId, callback);
        });
        return true;
    }

    boolean recreateShellOnDisplay(final int displayId) {
        final DesktopShellActivity activity;
        synchronized (mHostLock) {
            final DesktopWorkspaceRuntime workspace = mSession.workspace(displayId);
            activity = workspace == null ? null : workspace.host();
        }
        if (!isCurrentHost(activity)
                || activity.getCurrentDisplayId() != displayId) {
            return false;
        }
        mMainHandler.post(() -> {
            if (isCurrentHost(activity) && !activity.isActivityUnavailable()) {
                activity.recreate();
            }
        });
        return true;
    }

    void setSystemDialogVisible(
            final int displayId,
            final boolean visible) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (!isCurrentHost(activity)
                || activity.getCurrentDisplayId() != displayId) {
            return;
        }
        mMainHandler.post(() -> {
            if (isCurrentHost(activity)
                    && activity.getCurrentDisplayId() == displayId) {
                activity.setSystemDialogVisible(visible);
            }
        });
    }

    boolean advanceAltTab(final int displayId, final boolean reverse) {
        final DesktopShellActivity activity = usableDesktop(displayId, true);
        if (activity == null) {
            return false;
        }
        postToHost(activity, () -> activity.advanceAltTab(reverse));
        return true;
    }

    boolean finishAltTab(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null) {
            return false;
        }
        postToHost(activity, activity::finishAltTab);
        return true;
    }

    boolean cancelAltTab(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null) {
            return false;
        }
        postToHost(activity, activity::cancelAltTabFromRuntime);
        return true;
    }

    boolean toggleShortcutHelp(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, true);
        if (activity == null) {
            return false;
        }
        postToHost(activity, activity::toggleShortcutHelp);
        return true;
    }

    boolean toggleStart(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, true);
        if (activity == null) {
            return false;
        }
        postToHost(activity, activity::toggleStartFromShortcut);
        return true;
    }

    boolean toggleNotificationCenter(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, true);
        if (activity == null) {
            return false;
        }
        postToHost(activity, activity.notifications()::toggle);
        return true;
    }

    boolean toggleSystemPanel(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, true);
        if (activity == null) {
            return false;
        }
        postToHost(activity, activity::toggleSystemPanel);
        return true;
    }

    boolean openSettings(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, true);
        if (activity == null) {
            return false;
        }
        postToHost(activity, activity::openSettings);
        return true;
    }

    boolean openApplicationSettings(final int displayId, final AppIdentity application) {
        final DesktopShellActivity activity = usableDesktop(displayId, true);
        if (activity == null) {
            return false;
        }
        postToHost(activity, () ->
                activity.openApplicationSettings(application));
        return true;
    }

    boolean openBuiltin(final int displayId, final String builtin) {
        final DesktopShellActivity activity = usableDesktop(displayId, true);
        if (activity == null || builtin == null) {
            return false;
        }
        final Runnable action;
        switch (builtin) {
            case "files":
                action = activity::openFiles;
                break;
            case "console":
                action = activity::openConsole;
                break;
            case "task_manager":
                action = activity::openTaskManager;
                break;
            case "settings":
                action = activity::openSettings;
                break;
            case "app_profiles":
                action = () -> activity.openApplicationSettings(null);
                break;
            case "diagnostics":
                action = activity::openDiagnostics;
                break;
            case "activity_explorer":
                action = activity::openActivityExplorer;
                break;
            default:
                return false;
        }
        postToHost(activity, action);
        return true;
    }

    boolean openConsole(
            final int displayId,
            final String directory,
            final String command,
            final String terminalId,
            final DesktopExecBackend backend) {
        final DesktopShellActivity activity = usableDesktop(displayId, true);
        if (activity == null) {
            return false;
        }
        postToHost(activity, () -> activity.openConsole(
                directory, command, terminalId, backend));
        return true;
    }

    void refreshSettings() {
        for (final DesktopSessionSnapshot workspace : sessionSnapshots()) {
            final DesktopShellActivity activity = usableDesktop(workspace.activeWorkspaceDisplayId(), false);
            if (activity != null) { postToHost(activity, activity::refreshSettings); }
        }
    }

    boolean isDesktopReadyOnDisplay(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        return activity != null
                && activity.getCurrentDisplayId() == displayId
                && activity.isDesktopHostReady();
    }

    boolean isDesktopWallpaperRendered(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        return activity != null
                && activity.getCurrentDisplayId() == displayId
                && activity.isDesktopWallpaperRendered();
    }

    boolean isUsingFallbackDesktopWallpaper(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        return activity != null
                && activity.getCurrentDisplayId() == displayId
                && activity.isUsingFallbackDesktopWallpaper();
    }

    int getDesktopHostIdentity(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        return activity != null
                        && activity.getCurrentDisplayId() == displayId
                ? System.identityHashCode(activity) : 0;
    }

    boolean isDesktopWindowFocused(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        return activity != null
                && activity.getCurrentDisplayId() == displayId
                && activity.hasWindowFocus();
    }

    boolean isTaskbarVisibleOnDisplay(final int displayId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        return activity != null
                && activity.getCurrentDisplayId() == displayId
                && activity.isTaskbarVisible();
    }

    DesktopUiSnapshot getAutomationUiSnapshot(final int displayId) {
        return readHostUi(displayId, DesktopShellActivity::getAutomationUiSnapshot, DesktopUiSnapshot.UNAVAILABLE);
    }

    Boolean automationUiVisible(int displayId, DesktopUiSnapshot.Element element) {
        return readHostUi(displayId, activity -> activity.automationUiVisible(element), null);
    }

    java.util.List<PanelPixelReference.Point> getPanelRenderReference(int displayId, boolean popup) {
        return readHostUi(displayId, activity -> activity.getPanelRenderReference(popup), java.util.List.of());
    }

    private <T> T readHostUi(int displayId, java.util.function.Function<DesktopShellActivity, T> read, T unavailable) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null) return unavailable;
        return callUi(() -> isCurrentHost(activity) && !activity.isActivityUnavailable()
                && activity.getCurrentDisplayId() == displayId ? read.apply(activity) : unavailable, unavailable);
    }

    /**
     * Publishes {@code view}, a control in a window of the display other than Desktop's own,
     * to the automation view of the display's Desktop. Main thread only.
     */
    void registerAutomationUiElement(final int displayId, final View view, final String id,
            final String role, final CharSequence label, final String packageName,
            final int taskId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity != null) {
            activity.registerAutomationUiElement(view, id, role, label, packageName, taskId);
        }
    }

    DesktopAutomationUiRegistry.Snapshot getAutomationUiElements(
            final int displayId, final String query, final boolean includeHidden) {
        return readAutomationUi(displayId,
                registry -> registry.snapshot(displayId, query, includeHidden),
                DesktopAutomationUiRegistry.Snapshot.UNAVAILABLE);
    }

    DesktopAutomationUiRegistry.ActionResult invokeAutomationUiAction(
            final int displayId, final String elementId, final String action) {
        return readAutomationUi(displayId,
                registry -> registry.invoke(elementId, action),
                DesktopAutomationUiRegistry.ActionResult.unconfirmed());
    }

    private interface AutomationUiCall<T> {
        T run(DesktopAutomationUiRegistry registry) throws org.json.JSONException;
    }

    private <T> T readAutomationUi(
            final int displayId, final AutomationUiCall<T> call, final T unavailable) {
        return callUi(() -> callAutomationUi(displayId, call, unavailable), unavailable);
    }

    private <T> T callAutomationUi(
            final int displayId, final AutomationUiCall<T> call, final T unavailable) {
        final DesktopAutomationUiRegistry registry = automationUi(displayId);
        if (registry == null) {
            return unavailable;
        }
        try {
            return call.run(registry);
        } catch (org.json.JSONException error) {
            Log.w(TAG, "could not access automation UI", error);
            return unavailable;
        }
    }

    private boolean toggleShowDesktopWorkspaceOnDisplay(
            final int displayId,
            final TaskRepository.ActionCallback callback) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null
                || activity.getCurrentDisplayId() != displayId) {
            completeTaskAction(callback, false, "desktop UI is unavailable");
            return false;
        }
        final int taskId = activity.getTaskId();
        MagicDeskRuntime.toggleShowDesktopWorkspace(
                displayId,
                taskId,
                result -> {
                    if (!result.success) {
                        Log.w(TAG, "Could not toggle desktop workspace task="
                                + taskId + " display=" + displayId
                                + " result=" + result.message);
                    }
                    completeTaskAction(
                            callback, result.success, result.message);
                });
        return true;
    }

    private static void completeTaskAction(
            final TaskRepository.ActionCallback callback,
            final boolean success,
            final String message) {
        if (callback != null) {
            callback.onComplete(new TaskRepository.ActionResult(
                    success, message));
        }
    }

    void prepareTaskFocus(final int displayId, final int taskId) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity != null
                && activity.getCurrentDisplayId() == displayId) {
            activity.setDesktopWindowFocusable(
                    MagicDeskRuntime.taskInputFocusTarget(displayId, taskId)
                            == activity.getTaskId());
        }
    }

    void syncTaskbarWithSnapshot(
            final int displayId,
            final TaskRepository.Snapshot display, final TaskRepository.Snapshot workspace) {
        final DesktopShellActivity activity = usableDesktop(displayId, false);
        if (activity == null || activity.getCurrentDisplayId() != displayId) {
            return;
        }
        postToHost(activity,
                () -> activity.syncTaskbarWithSnapshot(display, workspace));
    }

    private DesktopShellActivity usableDesktop(final int displayId, final boolean requirePanels) {
        synchronized (mHostLock) {
            return usableDesktopLocked(displayId, requirePanels);
        }
    }

    private DesktopShellActivity usableDesktopLocked(
            final int displayId, final boolean requirePanels) {
        final DesktopShellActivity activity = reconcileSessionHostLocked(displayId);
        if (!isUsable(activity) || activity.getCurrentDisplayId() != displayId
                || !activity.isDesktopShell()
                || (requirePanels && activity.panels() == null)) {
            return null;
        }
        return activity;
    }

    private DesktopShellActivity reconcileSessionHostLocked(final int displayId) {
        final DesktopWorkspaceRuntime workspace = mSession.workspace(displayId);
        final DesktopShellActivity activity = workspace == null ? null : workspace.host();
        if (!isUsable(activity) || !activity.isDesktopShell()) {
            final DesktopSessionSnapshot snapshot = mSession.snapshot(displayId);
            if (snapshot.hasHost()) {
                mSession.unregisterHost(
                        snapshot.activeWorkspaceDisplayId(), true);
            }
            return null;
        }
        final DesktopSessionSnapshot snapshot = mSession.snapshot(displayId);
        if (snapshot.activeWorkspaceDisplayId() != activity.getCurrentDisplayId()
                || snapshot.hostTaskId() != activity.getTaskId()) {
            recordSession(
                    "host_identity_mismatch",
                    activity.getCurrentDisplayId(),
                    activity.getTaskId());
            return null;
        }
        return activity;
    }

    private boolean isCurrentHost(final DesktopShellActivity activity) {
        if (!isUsable(activity)) { return false; }
        synchronized (mHostLock) {
            final DesktopWorkspaceRuntime workspace = mSession.workspace(activity.getCurrentDisplayId());
            return workspace != null && workspace.host() == activity;
        }
    }

    private void postToHost(final DesktopShellActivity activity, final Runnable action) {
        activity.runOnUiThread(() -> {
            if (isCurrentHost(activity)) { action.run(); }
        });
    }

    private static boolean isUsable(final DesktopShellActivity activity) {
        return activity != null
                && !activity.isFinishing()
                && !activity.isDestroyed();
    }

    private <T> T callUi(java.util.function.Supplier<T> action, T unavailable) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try { return action.get(); }
            catch (RuntimeException error) { Log.w(TAG, "Desktop UI call failed", error); return unavailable; }
        }
        var request = new FutureTask<T>(action::get);
        if (!mMainHandler.post(request)) return unavailable;
        try {
            // EVENT_WAIT: UI result. Expiry cancels only work which has not started.
            return request.get(2, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return unavailable;
        } catch (TimeoutException error) {
            return unavailable;
        } catch (ExecutionException error) {
            if (error.getCause() instanceof Error fatal) throw fatal;
            Log.w(TAG, "Desktop UI call failed", error.getCause());
            return unavailable;
        } finally { request.cancel(false); }
    }

    private static void recordSession(
            final String operation,
            final int displayId,
            final int taskId) {
        try {
            final org.json.JSONObject data = new org.json.JSONObject()
                    .put("displayId", displayId);
            if (taskId >= 0) {
                data.put("taskId", taskId);
            }
            DesktopAutomationEventJournal.record(
                    "session",
                    operation,
                    true,
                    "display=" + displayId,
                    data);
        } catch (org.json.JSONException ignored) {
            DesktopAutomationEventJournal.record(
                    "session", operation, true, "display=" + displayId);
        }
    }
}
