package io.github.mekhontsev.magicdesk;

import android.graphics.Rect;


/** Stable process-local facade for desktop session state and live UI access. */
public final class DesktopRuntimeBridge {
    private static final DesktopSessionRegistry SESSION =
            new DesktopSessionRegistry();
    private static final DesktopUiGateway UI = new DesktopUiGateway(SESSION);

    private DesktopRuntimeBridge() {
    }

    static void registerUiWindow(final android.view.Window window,
            final DesktopAutomationUiRegistry registry) {
        UI.registerUiWindow(window, registry);
    }

    static void unregisterUiWindow(final android.view.Window window) {
        UI.unregisterUiWindow(window);
    }

    static boolean canDelegateDesktopHome(final DesktopShellActivity activity) {
        return UI.desktopHomeRecipient(activity) != null;
    }

    static void delegateDesktopHome(final DesktopShellActivity activity) {
        final DesktopShellActivity host = UI.desktopHomeRecipient(activity);
        if (host != null) {
            host.handleLaunchAction(activity.getIntent());
        }
    }

    static boolean registerDesktop(
            final DesktopShellActivity activity,
            final DesktopDisplayTarget target,
            final DesktopSessionPolicy policy) {
        return UI.registerDesktop(activity, target, policy);
    }

    static void unregister(final DesktopShellActivity activity) {
        UI.unregister(activity);
    }

    static java.util.concurrent.CompletableFuture<Void> closeDesktopWorkspace(final int displayId) {
        return UI.closeDesktopWorkspace(displayId);
    }

    static java.util.List<DesktopSessionSnapshot> getWorkspaces() {
        return UI.sessionSnapshots();
    }

    static java.util.List<DesktopDisplayTarget> workspaceTargets() {
        return getWorkspaces().stream().map(DesktopSessionSnapshot::target)
                .filter(java.util.Objects::nonNull).toList();
    }

    static boolean hasWorkspaces() {
        return UI.hasWorkspaces();
    }

    static java.util.Set<Integer> workspaceDisplayIds() {
        return UI.workspaceDisplayIds();
    }

    static ToolLaunchTarget resolveToolTarget(final String placement, final int displayId) {
        return ToolLaunchTarget.resolve(placement, displayId,
                DesktopRuntimeBridge::hasWorkspace, DesktopRuntimeBridge::workspaceDisplayIds);
    }

    static DesktopSessionSnapshot getSessionSnapshot(final int displayId) {
        return UI.sessionSnapshot(displayId);
    }

    static boolean hasWorkspace(final int displayId) {
        return UI.workspace(displayId) != null;
    }

    /** Only an unambiguous command boundary may infer a destination. */
    static int requireSingleDesktopDisplay() {
        final java.util.List<DesktopSessionSnapshot> workspaces = getWorkspaces();
        if (workspaces.size() != 1) {
            throw new IllegalStateException(workspaces.isEmpty()
                    ? "no Desktop is running" : "several Desktops are running; specify displayId");
        }
        return workspaces.get(0).target().workspaceDisplayId;
    }

    static DesktopWorkspaceRuntime getWorkspaceRuntime(final int displayId) {
        return UI.workspace(displayId);
    }

    static void noteDesktopTarget(final DesktopDisplayTarget target) {
        UI.noteDesktopTarget(target);
    }

    static void noteDesktopTarget(
            final DesktopDisplayTarget target,
            final DesktopSessionPolicy policy) {
        UI.noteDesktopTarget(target, policy);
    }

    static void clearDesktopTarget(final DesktopDisplayTarget target) {
        UI.clearDesktopTarget(target);
    }

    static DesktopDisplayTarget getDesktopTarget(final int displayId) {
        return getSessionSnapshot(displayId).target();
    }

    static boolean isLocalDesktopActiveOrStarting() {
        return hasWorkspace(android.view.Display.DEFAULT_DISPLAY);
    }

    static DesktopViewport getDesktopViewport(final int displayId) {
        return UI.getDesktopViewport(displayId);
    }

    static Rect getDesktopWorkAreaBounds(final int displayId) {
        return UI.getDesktopWorkAreaBounds(displayId);
    }

    /** Whether the display's title strip hosts maximized window controls; null while unknown. */
    static Boolean hostsWindowControls(final int displayId) {
        return UI.hostsWindowControls(displayId);
    }

    /** The window catalog of the display's Desktop, or null without one; UI thread only. */
    static ShellTaskCatalog shellTasks(final int displayId) {
        return UI.shellTasks(displayId);
    }

    /** The application of a window in the display's Desktop catalog, or null; UI thread only. */
    static AppItem shellTaskApplication(final int displayId, final int taskId) {
        return UI.shellTaskApplication(displayId, taskId);
    }

    /** Shows the menu of a window in the display's Desktop catalog at display coordinates; UI thread only. */
    static boolean showWindowMenu(final int displayId, final int taskId, final float x, final float y) {
        return UI.showWindowMenu(displayId, taskId, x, y);
    }

    static Rect getDesktopTaskbarBounds(final int displayId) {
        return UI.getDesktopTaskbarBounds(displayId);
    }

    static boolean revealPhoneTaskbar() {
        return UI.revealPhoneTaskbar();
    }

    static boolean showStart(final int displayId) {
        return UI.showStart(displayId);
    }

    static boolean launchDesktopShortcut(
            final DesktopApplicationShortcut shortcut,
            final int displayId) {
        return launchDesktopShortcut(
                shortcut,
                DesktopLaunchArguments.empty(),
                "",
                displayId);
    }

    static boolean launchDesktopShortcut(
            final DesktopApplicationShortcut shortcut,
            final DesktopLaunchArguments arguments,
            final String desktopFilePath,
            final int displayId) {
        return UI.launchDesktopShortcut(
                shortcut, arguments, desktopFilePath, displayId);
    }

    static boolean launchDesktopWebShortcut(
            final DesktopWebShortcut shortcut,
            final int displayId) {
        return UI.launchDesktopWebShortcut(shortcut, displayId);
    }

    static DesktopActivityLaunchResult launchAutomationRequestObserved(
            final DesktopLaunchRequest request,
            final int displayId,
            final long timeoutMillis) {
        return UI.launchAutomationRequestObserved(
                request, displayId, timeoutMillis);
    }

    static void launchAutomationRequest(final DesktopLaunchRequest request, final int displayId,
            final DesktopActivityLaunchResult.Completion completion) {
        UI.launchAutomationRequest(request, displayId, completion);
    }

    static boolean openFilesAt(final String path, final int displayId) {
        return UI.openFilesAt(path, displayId);
    }

    static void launchApplication(
            final AppIdentity application,
            final AppLaunchTarget target,
            final DesktopLaunchPresentation presentation,
            final int displayId, final DesktopActivityLaunchResult.Completion completion) {
        UI.launchApplication(application, target, presentation, displayId, completion);
    }

    static DesktopActivityLaunchResult launchApplicationObserved(
            final AppIdentity application,
            final AppLaunchTarget target,
            final DesktopLaunchPresentation presentation,
            final int displayId,
            final long timeoutMillis) {
        return UI.launchApplicationObserved(
                application, target,
                presentation,
                displayId,
                timeoutMillis);
    }

    static DesktopActivityLaunchResult invokeAppActionObserved(
            final AppIdentity application,
            final AppLaunchTarget target,
            final String actionId,
            final DesktopLaunchPresentation presentation,
            final int displayId,
            final long timeoutMillis) {
        return UI.invokeAppActionObserved(
                application, target,
                actionId,
                presentation,
                displayId,
                timeoutMillis);
    }


    static void showTransientStatus(
            final String message,
            final boolean longDuration) {
        UI.showTransientStatus(message, longDuration);
    }

    public static void refreshDesktopControls() {
        UI.refreshDesktopControls();
    }

    static void refreshTaskPresentations() {
        UI.refreshTaskPresentations();
    }

    static boolean refreshDesktopInputFocus(
            final int displayId,
            final int focusedTaskId) {
        return UI.refreshDesktopInputFocus(displayId, focusedTaskId);
    }

    static boolean refreshDesktopInputFocus(
            final int displayId,
            final int focusedTaskId,
            final Runnable completion) {
        return UI.refreshDesktopInputFocus(
                displayId, focusedTaskId, completion);
    }

    static void setSystemDialogVisible(
            final int displayId,
            final boolean visible) {
        UI.setSystemDialogVisible(displayId, visible);
    }

    static boolean restoreLastVisibleWindows(final int displayId) {
        return UI.restoreLastVisibleWindows(displayId);
    }

    static boolean toggleDesktopWorkspace(final int displayId) {
        return UI.toggleDesktopWorkspace(displayId);
    }

    static boolean toggleDesktopWorkspace(
            final int displayId,
            final TaskRepository.ActionCallback callback) {
        return UI.toggleDesktopWorkspace(displayId, callback);
    }

    static boolean recreateShellOnDisplay(final int displayId) {
        return UI.recreateShellOnDisplay(displayId);
    }

    static boolean advanceAltTab(final int displayId, final boolean reverse) {
        return UI.advanceAltTab(displayId, reverse);
    }

    static boolean finishAltTab(final int displayId) {
        return UI.finishAltTab(displayId);
    }

    static boolean cancelAltTab(final int displayId) {
        return UI.cancelAltTab(displayId);
    }

    static boolean toggleShortcutHelp(final int displayId) {
        return UI.toggleShortcutHelp(displayId);
    }

    static boolean toggleStart(final int displayId) {
        return UI.toggleStart(displayId);
    }

    static boolean toggleNotificationCenter(final int displayId) {
        return UI.toggleNotificationCenter(displayId);
    }

    static boolean toggleSystemPanel(final int displayId) {
        return UI.toggleSystemPanel(displayId);
    }

    static boolean openSettings(final int displayId) {
        return UI.openSettings(displayId);
    }

    static boolean openApplicationSettings(final int displayId, final AppIdentity application) {
        return UI.openApplicationSettings(displayId, application);
    }

    static boolean openBuiltin(final int displayId, final String builtin) {
        return UI.openBuiltin(displayId, builtin);
    }

    static boolean openConsole(
            final int displayId,
            final String directory,
            final String command,
            final String terminalId,
            final DesktopExecBackend backend) {
        return UI.openConsole(displayId, directory, command, terminalId, backend);
    }

    static void refreshSettings() {
        UI.refreshSettings();
        BuiltInWindowRegistry.refreshDesktopPresentations(-1);
    }

    static boolean isDesktopReadyOnDisplay(final int displayId) {
        return UI.isDesktopReadyOnDisplay(displayId);
    }

    static boolean isDesktopWallpaperRendered(final int displayId) {
        return UI.isDesktopWallpaperRendered(displayId);
    }

    static boolean isUsingFallbackDesktopWallpaper(final int displayId) {
        return UI.isUsingFallbackDesktopWallpaper(displayId);
    }

    static int getDesktopHostIdentity(final int displayId) {
        return UI.getDesktopHostIdentity(displayId);
    }

    static boolean isDesktopWindowFocused(final int displayId) {
        return UI.isDesktopWindowFocused(displayId);
    }

    static boolean isTaskbarVisibleOnDisplay(final int displayId) {
        return UI.isTaskbarVisibleOnDisplay(displayId);
    }

    static DesktopUiSnapshot getAutomationUiSnapshot(final int displayId) {
        return UI.getAutomationUiSnapshot(displayId);
    }

    static Boolean automationUiVisible(int displayId, DesktopUiSnapshot.Element element) {
        return UI.automationUiVisible(displayId, element);
    }

    static java.util.List<PanelPixelReference.Point> getPanelRenderReference(int displayId, boolean popup) {
        return UI.getPanelRenderReference(displayId, popup);
    }

    /** Publishes a control of another window on the display to its Desktop's automation view. */
    static void registerAutomationUiElement(final int displayId, final android.view.View view,
            final String id, final String role, final CharSequence label,
            final String packageName, final int taskId) {
        UI.registerAutomationUiElement(displayId, view, id, role, label, packageName, taskId);
    }

    static DesktopAutomationUiRegistry.Snapshot getAutomationUiElements(
            final int displayId,
            final String query,
            final boolean includeHidden) {
        return UI.getAutomationUiElements(displayId, query, includeHidden);
    }

    static DesktopAutomationUiRegistry.ActionResult invokeAutomationUiAction(
            final int displayId,
            final String elementId,
            final String action) {
        return UI.invokeAutomationUiAction(
                displayId, elementId, action);
    }

    static void prepareTaskFocus(
            final int displayId, final int taskId) {
        UI.prepareTaskFocus(displayId, taskId);
    }

    static void syncTaskbarWithSnapshot(
            final int displayId,
            final TaskRepository.Snapshot display, final TaskRepository.Snapshot workspace) {
        UI.syncTaskbarWithSnapshot(displayId, display, workspace);
        BuiltInWindowRegistry.refreshDesktopPresentations(displayId);
    }
}
