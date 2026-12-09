package io.github.mekhontsev.magicdesk;


/** Process-local operations supplied while the Android runtime service lives. */
interface MagicDeskRuntimeBackend {
    boolean isAvailable();

    boolean isDesktopRuntimeInitialized();

    void prepareForStop(Runnable completion);

    void releaseDesktopRuntime();

    java.util.concurrent.CompletableFuture<Void> releaseDesktopWorkspace(DesktopWorkspaceRuntime workspace);

    void refreshNotification();

    void setOperationStatus(String status);

    void refreshDesktopTasks();

    void desktopTransitionFinished();

    void refreshPlatformState();

    void refreshSettings(Runnable completion);

    boolean isSessionWakeLockHeld();

    void reconcileFailedDesktopLaunch(int displayId);

    void scheduleLocalDesktopCleanup();

    boolean isPointerTransportReady(int displayId);

    boolean isFullKeyboardShortcutMode();

    DesktopPointerState getPointerState(int displayId);

    DesktopInputDiagnostics.Snapshot captureInputDiagnostics();

    int inputDisplayId();

    int readyInputDisplayId();
    boolean inputTransitioning();
    String inputError();
    String inputKeyboardPlacementError();
    void showInputKeyboard(int displayId, TaskRepository.ActionCallback completion);

    long inputSelectionVersion();
    void releaseSelectedInput(int displayId, TaskRepository.ActionCallback callback);
    DisplayInputRequests.Request selectInputDisplay(int displayId, long expectedVersion,
            TaskRepository.ActionCallback callback);

    void releaseDisplayInput(int displayId, java.util.function.Consumer<Boolean> completion);

    boolean movePointer(int displayId, float deltaX, float deltaY);

    boolean setPointerButtonPressed(
            int displayId, int button, boolean pressed);

    boolean clickPointer(int displayId, int button);

    boolean scrollPointer(int displayId, float amount);


    boolean showStart(final int displayId);

    boolean toggleDesktopWorkspace(final int displayId);

    boolean toggleDesktopWorkspace(int displayId, TaskRepository.ActionCallback callback);

    boolean restoreLastVisibleWindows(final int displayId);

    boolean advanceAltTab(int displayId, boolean reverse);

    boolean finishAltTab(final int displayId);

    boolean cancelAltTab(final int displayId);

    boolean toggleShortcutHelp(final int displayId);

    boolean toggleStart(final int displayId);

    boolean toggleNotificationCenter(final int displayId);

    boolean toggleSystemPanel(final int displayId);

    boolean openSettings(final int displayId);

    DesktopTaskRuntime desktopTasks(int displayId);

    DesktopTaskParkingRuntime desktopTaskParking();
}
