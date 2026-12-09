package io.github.mekhontsev.magicdesk;

import android.Manifest;
import android.app.ActivityOptions;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import java.util.concurrent.CompletableFuture;

public final class MagicDeskRuntimeService extends Service
        implements MagicDeskRuntimeBackend {
    private static final String TAG = "MagicDeskWatcher";
    private static final String CHANNEL_ID = "magicdesk";
    private static final int NOTIFICATION_ID = 1;
    private static final int BLACK_SCREEN_REQUEST_CODE = 4;
    private static final int OPEN_CONTROL_PANEL_REQUEST_CODE = 2;
    private static final int OPEN_TERMINAL_REQUEST_CODE = 3;
    private static final int OPEN_TOUCHPAD_REQUEST_CODE = 5;
    private final PlatformDriver mPlatform = PlatformDrivers.current();

    private Handler mHandler;
    private RuntimeDesktopSessionCoordinator mDesktopSession;
    private RuntimeDisplayInputCoordinator mDisplayInput;
    private RuntimeDesktopTaskCoordinator mDesktopTaskRuntime;
    private RuntimeDisplayCoordinator mDisplayCoordinator;
    private ExternalDisplayDesktopAutoStart mDisplayAutoStart;
    private boolean mToolsRequested;
    private DesktopSessionWakeLock mSessionWakeLock;
    private DesktopAdaptiveBrightnessController mAdaptiveBrightness;
    private DesktopSessionWakeLock mScreenWakeLock;
    private boolean mKeepScreenOn;
    private MagicDeskMcpRuntime mMcpRuntime;
    private BroadcastReceiver mConfigurationReceiver;
    private volatile boolean mDestroyed;
    private volatile boolean mInitialized;
    private boolean mPlatformRequested;
    private String mOperationStatus;
    private boolean mKeepDesktopAwake;
    private boolean mDisableAdaptiveBrightness;

    private final ShellAccess.StateListener mShellStateListener =
            snapshot -> {
                postIfAlive(this::handleShellStateChanged);
            };

    @Override
    public boolean isAvailable() {
        return !mDestroyed;
    }

    @Override
    public boolean isDesktopRuntimeInitialized() {
        return !mDestroyed && mInitialized;
    }

    @Override
    public void refreshNotification() {
        if (mDestroyed) {
            return;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            updateNotification();
        } else {
            postIfAlive(this::updateNotification);
        }
    }

    @Override
    public void setOperationStatus(final String status) {
        postIfAlive(() -> {
            mOperationStatus = status;
            updateNotification();
        });
    }

    @Override
    public void refreshDesktopTasks() {
        postIfAlive(() -> {
            // A host registered, closed or vanished; the phone's may have.
            PhoneDesktopMode.refreshTile(this);
            if (mDesktopSession == null) return;
            mDesktopSession.refreshOwnership();
            updateDesktopTasks();
        });
    }

    @Override
    public void desktopTransitionFinished() {
        postIfAlive(() -> {
            PhoneDesktopMode.refreshTile(this);
            // Removing an independent display also finishes a transition, but
            // must neither require nor initialize the optional Desktop runtime.
            if (mDesktopSession == null) return;
            mDesktopSession.refreshOwnership();
            mDesktopSession.reconcileHomeLease();
            updateDesktopTasks();
        });
    }

    @Override
    public void refreshPlatformState() {
        postIfAlive(() -> {
            updateNotification();
            DesktopRuntimeBridge.refreshDesktopControls();
        });
    }

    @Override
    public void refreshSettings(final Runnable completion) {
        if (completion == null) postIfAlive(() -> refreshRuntimeSettings(null));
        else postRequest(() -> refreshRuntimeSettings(completion), completion);
    }

    @Override
    public boolean isSessionWakeLockHeld() {
        return !mDestroyed
                && mSessionWakeLock != null
                && mSessionWakeLock.isHeld();
    }

    @Override
    public void reconcileFailedDesktopLaunch(final int displayId) {
        if (mDesktopSession == null || displayId < 0) {
            return;
        }
        postIfAlive(() -> {
            mPreparing.removeIf(request -> request.ready().isDone());
            if (mPreparing.stream().anyMatch(request -> request.displayId() == displayId)) return;
            final var session = mDesktopSession;
            if (session == null) return;
            afterObserverRelease(mDesktopTaskRuntime.releaseFailedPreparation(displayId), () -> {
                if (session == mDesktopSession && !DesktopRuntimeBridge.hasWorkspace(displayId))
                    session.reconcileFailedDesktopLaunch(displayId);
            });
        });
    }

    @Override
    public void scheduleLocalDesktopCleanup() {
        if (mDestroyed || mHandler == null || mDesktopSession == null) {
            return;
        }
        mDesktopSession.scheduleLocalDesktopCleanup();
    }

    @Override
    public boolean isPointerTransportReady(int displayId) {
        return !mDestroyed
                && mDisplayInput != null
                && mDisplayInput.isPointerTransportReady(displayId);
    }

    @Override
    public boolean isFullKeyboardShortcutMode() {
        return !mDestroyed
                && mDisplayInput != null
                && mDisplayInput.isFullShortcutMode();
    }

    @Override
    public DesktopPointerState getPointerState(
            final int displayId) {
        if (mDestroyed || mDisplayInput == null) {
            return null;
        }
        final PlatformSelection.Provider provider = mPlatform.selection()
                .provider(PlatformComponent.POINTER);
        return mDisplayInput.pointerState(
                displayId, provider == null ? null : provider.id);
    }

    @Override
    public DesktopInputDiagnostics.Snapshot
            captureInputDiagnostics() {
        if (mDestroyed || mDisplayInput == null) {
            return DesktopInputDiagnostics.Snapshot.unavailable();
        }
        final PlatformSelection.Provider provider = mPlatform.selection()
                .provider(PlatformComponent.POINTER);
        return mDisplayInput.captureDiagnostics(
                provider == null ? null : provider.id);
    }

    @Override public int inputDisplayId() {
        return mDisplayInput == null ? -1 : mDisplayInput.requestedDisplay();
    }

    @Override public int readyInputDisplayId() {
        return mDisplayInput == null ? -1 : mDisplayInput.readyDisplay();
    }
    @Override public boolean inputTransitioning() { return mDisplayInput != null && mDisplayInput.transitioning(); }
    @Override public String inputError() { return mDisplayInput == null ? "" : mDisplayInput.error(); }
    @Override public String inputKeyboardPlacementError() {
        return mDisplayInput == null ? "" : mDisplayInput.keyboardPlacementError();
    }

    @Override public void showInputKeyboard(int displayId, TaskRepository.ActionCallback completion) {
        postRequest(() -> {
            if (mDisplayInput == null)
                completion.onComplete(new TaskRepository.ActionResult(false, "display input is not active"));
            else mDisplayInput.showKeyboard(displayId, completion);
        }, () -> completion.onComplete(new TaskRepository.ActionResult(false, "input runtime is closed")));
    }

    private final DisplayInputRequests mInputRequests = new DisplayInputRequests();

    @Override public long inputSelectionVersion() { return mInputRequests.version(); }

    @Override public void releaseSelectedInput(int displayId, TaskRepository.ActionCallback callback) {
        final DisplayInputRequests.Request request = mInputRequests.beginRelease(displayId);
        postRequest(() -> {
            if (request == null || !request.isCurrent() || inputDisplayId() != displayId) {
                callback.onComplete(new TaskRepository.ActionResult(true, "input is no longer selected"));
                return;
            }
            try { mDisplayInput.selectDisplay(-1, callback); }
            catch (RuntimeException error) {
                callback.onComplete(new TaskRepository.ActionResult(false, error.getMessage()));
            }
        }, () -> callback.onComplete(new TaskRepository.ActionResult(
                mDestroyed || mHandler == null, "input runtime is unavailable")));
    }

    @Override public DisplayInputRequests.Request selectInputDisplay(final int displayId, final long expectedVersion,
            final TaskRepository.ActionCallback callback) {
        final DisplayInputRequests.Request request = mInputRequests.begin(displayId, expectedVersion);
        if (request == null) {
            callback.onComplete(new TaskRepository.ActionResult(false, "input selection was superseded"));
            return null;
        }
        postRequest(() -> {
            try {
                if (!request.isCurrent()) { throw new IllegalStateException("input selection was cancelled or superseded"); }
                if (!ShellAccess.isReady()) { throw new IllegalStateException("privileged service is unavailable"); }
                if (DesktopOperations.isSessionTransitionInProgress()) {
                    throw new IllegalStateException("desktop transition is in progress");
                }
                if (displayId >= 0 && !mDisplayCoordinator.hasDisplay(displayId)) {
                    throw new IllegalArgumentException("input display is unavailable");
                }
                ensureInputRuntime();
                mDisplayInput.selectDisplay(displayId, callback);
            } catch (RuntimeException error) {
                callback.onComplete(new TaskRepository.ActionResult(false, error.getMessage()));
            }
        }, () -> callback.onComplete(new TaskRepository.ActionResult(false, "input runtime is closed")));
        return request;
    }

    @Override
    public void releaseDisplayInput(
            final int displayId, final java.util.function.Consumer<Boolean> completion) {
        final Runnable release = () -> {
            boolean prepared = true;
            try {
                if (!mDestroyed && mDesktopSession != null && DesktopRuntimeBridge.hasWorkspace(displayId)) {
                    mDesktopSession.prepareDisplayRemoval(displayId);
                }
            } catch (RuntimeException error) {
                prepared = false;
                CompatibilityDiagnostics.record("INPUT-CLOSE-001",
                        "Could not prepare display removal", error.getMessage(), error);
            }
            final boolean ready = prepared && !mDestroyed;
            if (!mDestroyed && mDisplayInput != null) {
                mDisplayInput.releaseForSessionClose(displayId, released -> completion.accept(ready && released));
            } else {
                completion.accept(ready);
            }
        };
        if (mDestroyed || mHandler == null) {
            completion.accept(false);
        } else if (Looper.myLooper() == Looper.getMainLooper()) {
            release.run();
        } else {
            postRequest(release, () -> completion.accept(false));
        }
    }

    @Override
    public boolean movePointer(
            final int displayId,
            final float deltaX,
            final float deltaY) {
        return !mDestroyed
                && mDisplayInput != null
                && mDisplayInput.movePointer(displayId, deltaX, deltaY);
    }

    @Override
    public boolean setPointerButtonPressed(
            final int displayId,
            final int button,
            final boolean pressed) {
        return !mDestroyed
                && mDisplayInput != null
                && mDisplayInput.setPointerButtonPressed(
                        displayId, button, pressed);
    }

    @Override
    public boolean clickPointer(
            final int displayId,
            final int button) {
        return !mDestroyed
                && mDisplayInput != null
                && mDisplayInput.clickPointer(displayId, button);
    }

    @Override
    public boolean scrollPointer(
            final int displayId,
            final float amount) {
        return !mDestroyed
                && mDisplayInput != null
                && mDisplayInput.scrollPointer(displayId, amount);
    }


    @Override
    public boolean showStart(final int displayId) {
        final DesktopWorkspaceRuntime workspace = DesktopRuntimeBridge.getWorkspaceRuntime(displayId);
        return workspace != null && postIfAlive(() -> showStartOnDesktop(workspace));
    }

    @Override
    public boolean toggleDesktopWorkspace(final int displayId) {
        return !mDestroyed && DesktopRuntimeBridge.toggleDesktopWorkspace(displayId);
    }

    @Override
    public boolean toggleDesktopWorkspace(
            final int displayId,
            final TaskRepository.ActionCallback callback) {
        return !mDestroyed
                && DesktopRuntimeBridge.toggleDesktopWorkspace(displayId, callback);
    }

    @Override
    public boolean restoreLastVisibleWindows(final int displayId) {
        return !mDestroyed && DesktopRuntimeBridge.restoreLastVisibleWindows(displayId);
    }

    @Override
    public boolean advanceAltTab(final int displayId, final boolean reverse) {
        return !mDestroyed && DesktopRuntimeBridge.advanceAltTab(displayId, reverse);
    }

    @Override
    public boolean finishAltTab(final int displayId) {
        return !mDestroyed && DesktopRuntimeBridge.finishAltTab(displayId);
    }

    @Override
    public boolean cancelAltTab(final int displayId) {
        return !mDestroyed && DesktopRuntimeBridge.cancelAltTab(displayId);
    }

    @Override
    public boolean toggleShortcutHelp(final int displayId) {
        return !mDestroyed && DesktopRuntimeBridge.toggleShortcutHelp(displayId);
    }

    @Override
    public boolean toggleStart(final int displayId) {
        return !mDestroyed && DesktopRuntimeBridge.toggleStart(displayId);
    }

    @Override
    public boolean toggleNotificationCenter(final int displayId) {
        return !mDestroyed
                && DesktopRuntimeBridge.toggleNotificationCenter(displayId);
    }

    @Override
    public boolean toggleSystemPanel(final int displayId) {
        return !mDestroyed && DesktopRuntimeBridge.toggleSystemPanel(displayId);
    }

    @Override
    public boolean openSettings(final int displayId) {
        return !mDestroyed && DesktopRuntimeBridge.openSettings(displayId);
    }

    @Override
    public DesktopTaskRuntime desktopTasks(final int displayId) {
        return mDestroyed || mDesktopTaskRuntime == null
                ? null : mDesktopTaskRuntime.operations(displayId);
    }

    @Override
    public void prepareForStop(final Runnable completion) {
        afterObserverRelease(releaseTaskRuntime(null), () -> {
            try {
                closeRuntime();
            } finally {
                if (completion != null) { completion.run(); }
            }
        });
    }

    @Override
    public void releaseDesktopRuntime() {
        afterObserverRelease(releaseTaskRuntime(null), () -> {
            // Observer teardown completes on its worker. Service/UI ownership
            // stays on main, and a newer authorization supersedes this release.
            if (mDestroyed || DeviceSetupManager.isRuntimeAuthorized() && ShellAccess.isReady()) { return; }
            ResourceCleanup.run(this::destroyDesktopRuntime, () -> refreshRuntimeSettings(null));
        });
    }

    private void afterObserverRelease(CompletableFuture<Void> released, Runnable cleanup) {
        released.handleAsync((unused, error) -> {
            if (error != null) Log.w(TAG, "Could not release desktop observers", error);
            cleanup.run();
            return null;
        }, getMainExecutor()).exceptionally(error -> {
            Log.w(TAG, "Could not finish desktop cleanup", error);
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> releaseDesktopWorkspace(final DesktopWorkspaceRuntime workspace) {
        return workspace == null ? CompletableFuture.completedFuture(null) : releaseTaskRuntime(workspace);
    }

    private CompletableFuture<Void> releaseTaskRuntime(final DesktopWorkspaceRuntime workspace) {
        if (mDestroyed || mHandler == null) return CompletableFuture.completedFuture(null);
        return CompletableFuture.completedFuture(null).thenComposeAsync(unused -> {
            if (mDestroyed || mDesktopTaskRuntime == null) return CompletableFuture.completedFuture(null);
            return workspace == null ? mDesktopTaskRuntime.releaseSession()
                    : mDesktopTaskRuntime.releaseWorkspace(workspace);
        }, action -> {
            if (Looper.myLooper() == Looper.getMainLooper()) action.run();
            else getMainExecutor().execute(action);
        });
    }

    @Override
    public DesktopTaskParkingRuntime desktopTaskParking() {
        return mDestroyed || mDesktopTaskRuntime == null
                ? null : mDesktopTaskRuntime.parking();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        mDestroyed = false;
        mHandler = new Handler(Looper.getMainLooper());
        try {
            createNotificationChannel();
            startForeground(NOTIFICATION_ID, buildNotification());
            mMcpRuntime = new MagicDeskMcpRuntime(this);
            mDisplayAutoStart = new ExternalDisplayDesktopAutoStart(this, mHandler);
            mDisplayCoordinator = new RuntimeDisplayCoordinator(
                    this, mHandler, this::handleDisplayStateChanged);
            mDisplayCoordinator.start();
            ShellAccess.addStateListener(mShellStateListener);
            MagicDeskRuntime.attach(this);
            // A runtime that died with the phone Desktop left the tile showing it.
            PhoneDesktopMode.refreshTile(this);
        } catch (RuntimeException | Error failure) {
            mDestroyed = true;
            final var displays = mDisplayCoordinator;
            final var autoStart = mDisplayAutoStart;
            mDisplayCoordinator = null;
            mDisplayAutoStart = null;
            mMcpRuntime = null; // No start command has reconciled the server.
            ResourceCleanup.rollback(failure,
                    () -> ShellAccess.removeStateListener(mShellStateListener),
                    () -> { if (displays != null) displays.stop(); },
                    () -> { if (autoStart != null) autoStart.destroy(); },
                    () -> mHandler.removeCallbacksAndMessages(null));
            throw failure;
        }
    }

    private void initialize() {
        if (mInitialized) {
            return;
        }
        RuntimeCapabilities.requireDesktop();
        final boolean hadInput = mDisplayInput != null;
        try {
            ensureInputRuntime();
            startDesktopResources();
            mInitialized = true;
        } catch (RuntimeException | Error failure) {
            ResourceCleanup.rollback(failure, this::releaseDesktopResources,
                    () -> { if (!hadInput) releaseInputRuntime(); });
            throw failure;
        }
    }

    private void startDesktopResources() {
        final MagicDeskSettings.Values settings = MagicDeskSettings.load();
        mKeepDesktopAwake = settings.keepDesktopAwake;
        mKeepScreenOn = settings.keepScreenOn;
        mSessionWakeLock = new DesktopSessionWakeLock(this);
        mScreenWakeLock = DesktopSessionWakeLock.screen(this);
        mDisableAdaptiveBrightness =
                settings.disableAdaptiveBrightness;
        mAdaptiveBrightness =
                new DesktopAdaptiveBrightnessController(this);
        final var session = mDesktopSession = new RuntimeDesktopSessionCoordinator(
                this,
                mHandler,
                displayId -> mDisplayCoordinator.hasDisplay(displayId),
                new RuntimeDesktopSessionCoordinator.Listener() {
                    @Override
                    public void onOwnershipRefreshed(
                            final boolean changed) {
                        handleDesktopOwnershipRefreshed(changed);
                    }
                });
        mDesktopTaskRuntime = new RuntimeDesktopTaskCoordinator(
                this,
                mHandler,
                () -> {
                    if (mDesktopSession != session) return;
                    reportDesktopPrepared();
                    session.onTaskStackChanged();
                },
                mDisplayInput::onDesktopPrepared);
        mDesktopSession.start();
        registerConfigurationReceiver();
        DesktopOperations.updateProjectionState();
        updateDesktopTasks();
        startPlatformRuntime();
        mMcpRuntime.reconcile();
    }

    private void ensureInputRuntime() {
        if (mDisplayInput == null) {
            final var input = new RuntimeDisplayInputCoordinator(this, mHandler, mInputRequests, () -> {
                updateNotification();
                ControlActivity.refreshInputState();
                MagicDeskTouchpadActivity.refreshInputControls();
            });
            try {
                input.refreshSettings(MagicDeskSettings.load(), null);
                input.start();
                mDisplayInput = input;
            } catch (RuntimeException | Error failure) {
                ResourceCleanup.rollback(failure, input::destroy);
                throw failure;
            }
        }
    }

    private void releaseInputRuntime() {
        final var input = mDisplayInput;
        mDisplayInput = null;
        if (input != null) input.destroy();
    }

    @Override
    public int onStartCommand(final Intent intent, final int flags, final int startId) {
        startForeground(NOTIFICATION_ID, buildNotification());
        final long id = MagicDeskRuntime.preparationId(intent);
        final var preparation = id == 0 ? null : MagicDeskRuntime.claimPreparation(id);
        if (id != 0 && preparation == null) return START_NOT_STICKY;
        if (MagicDeskRuntime.isToolsStart(intent)) {
            mToolsRequested = true;
            mMcpRuntime.reconcile();
            updateNotification();
            return START_NOT_STICKY;
        }
        // A direct service Intent must not crash independent services on an OS
        // that cannot host Desktop. Public Desktop entry points reject earlier.
        if (MagicDeskRuntime.isAutomationStart(intent)
                || !RuntimeCapabilities.allowsDesktop(android.os.Build.VERSION.SDK_INT)) {
            if (preparation != null) preparation.ready().completeExceptionally(
                    new IllegalStateException("Desktop is unavailable"));
            if (!MagicDeskMcpPreferences.isEnabled(this) && !mInitialized && !mToolsRequested) {
                stopSelf();
                return START_NOT_STICKY;
            }
            mMcpRuntime.reconcile();
            updateNotification();
            return START_NOT_STICKY;
        }
        if (!ShellAccess.isReady()
                && DesktopHomeRoleLease.snapshot() != null) {
            if (preparation != null) preparation.ready().completeExceptionally(
                    new IllegalStateException("privileged service is unavailable"));
            return START_NOT_STICKY;
        }
        try {
            initialize();
            if (preparation != null) mDesktopTaskRuntime.prepare(preparation.displayId());
            mDisplayInput.reconcileRuntime();
            updateDesktopTasks();
            mDesktopSession.schedulePhoneTaskRecovery();
            if (preparation != null) mPreparing.add(preparation);
            reportDesktopPrepared();
        } catch (RuntimeException failure) {
            if (preparation != null) {
                mPreparing.remove(preparation);
                preparation.ready().completeExceptionally(failure);
            }
            reportDesktopStartFailure(failure);
        }
        return START_NOT_STICKY;
    }

    private static void reportDesktopStartFailure(RuntimeException failure) {
        CompatibilityDiagnostics.record("DESKTOP-RUNTIME-001", "Could not start desktop runtime",
                failure.getMessage(), failure);
        Log.w(TAG, "Could not start desktop runtime", failure);
    }

    private final java.util.Set<MagicDeskRuntime.DesktopPreparation> mPreparing = new java.util.LinkedHashSet<>();

    private void reportDesktopPrepared() {
        if (mDesktopTaskRuntime == null) { return; }
        mPreparing.removeIf(request -> {
            if (request.ready().isDone()) return true;
            final DesktopTaskRuntime tasks = mDesktopTaskRuntime.operations(request.displayId());
            if (tasks == null || !tasks.isTaskObserverReady()) return false;
            request.ready().complete(null);
            return true;
        });
    }

    private void showStartOnDesktop(final DesktopWorkspaceRuntime workspace) {
        final int displayId = workspace.displayId;
        if (workspace.isClosed() || DesktopRuntimeBridge.getWorkspaceRuntime(displayId) != workspace) {
            return;
        }
        if (DesktopRuntimeBridge.showStart(displayId)) {
            return;
        }
        final DesktopDisplayTarget target =
                workspace.snapshot().target;
        if (target == null) {
            return;
        }
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(target.workspaceDisplayId);
        DesktopShellActivity.setLaunchWindowingMode(options, 1);
        startActivity(
                DesktopShellActivity.createShowStartIntent(this, target),
                options.toBundle());
    }

    @Override
    public void onDestroy() {
        try { closeRuntime(); }
        finally { super.onDestroy(); }
    }

    private void closeRuntime() {
        if (mDestroyed) { return; }
        mDestroyed = true;
        final var displays = mDisplayCoordinator;
        final var autoStart = mDisplayAutoStart;
        final var mcp = mMcpRuntime;
        mDisplayCoordinator = null;
        mDisplayAutoStart = null;
        mMcpRuntime = null;
        ResourceCleanup.run(() -> MagicDeskRuntime.detach(this),
                () -> ShellAccess.removeStateListener(mShellStateListener),
                PhoneDisplayGuard::requestRestore,
                () -> { if (displays != null) displays.stop(); },
                () -> { if (autoStart != null) autoStart.destroy(); },
                this::destroyDesktopRuntime, this::releaseInputRuntime, ConsoleTerminalRegistry::closeAll,
                () -> stopService(new Intent(this, RunCommandService.class)),
                GuestEnvironmentOperations::closeCurrent, GraphicalSessions::closeAll,
                () -> { if (mcp != null) mcp.close(); }, AutomationCommandRuntime::closeCurrent,
                () -> { if (mHandler != null) mHandler.removeCallbacksAndMessages(null); });
    }

    private void destroyDesktopRuntime() {
        if (!mInitialized) { return; }
        mInitialized = false;
        ResourceCleanup.run(this::releaseDesktopResources, () -> {
            if (!mDestroyed && mDisplayInput != null) mDisplayInput.reconcileRuntime();
        });
    }

    private void releaseDesktopResources() {
        for (var request : mPreparing) request.ready().completeExceptionally(
                new IllegalStateException("desktop runtime was released"));
        mPreparing.clear();
        final var receiver = mConfigurationReceiver;
        final var session = mDesktopSession;
        final var tasks = mDesktopTaskRuntime;
        final var awake = mSessionWakeLock;
        final var screen = mScreenWakeLock;
        final var brightness = mAdaptiveBrightness;
        mConfigurationReceiver = null;
        mDesktopSession = null;
        mDesktopTaskRuntime = null;
        mSessionWakeLock = null;
        mScreenWakeLock = null;
        mAdaptiveBrightness = null;
        ResourceCleanup.run(
                () -> { if (receiver != null) unregisterReceiver(receiver); },
                () -> { if (session != null) session.destroy(); },
                () -> {
                    if (tasks != null) tasks.destroy().whenComplete((unused, error) -> {
                        if (error != null) Log.w(TAG, "Could not destroy desktop observers", error);
                    });
                },
                () -> { if (awake != null) awake.release(); },
                () -> { if (screen != null) screen.release(); },
                () -> { if (brightness != null) brightness.close(); },
                this::stopPlatformRuntime);
    }

    private void startPlatformRuntime() {
        mPlatformRequested = true;
        mPlatform.startRuntime(this);
    }

    private void stopPlatformRuntime() {
        if (!mPlatformRequested) return;
        mPlatformRequested = false;
        mPlatform.stopRuntime();
    }

    @Override
    public IBinder onBind(final Intent intent) {
        return null;
    }

    private void handleDisplayStateChanged(
            final int displayId, final RuntimeDisplayCoordinator.Change change) {
        final boolean displayRemoved = change == RuntimeDisplayCoordinator.Change.REMOVED;
        final var autoStart = mDisplayAutoStart;
        if (autoStart != null && change == RuntimeDisplayCoordinator.Change.ADDED) {
            autoStart.onDisplayAdded(displayId);
        } else if (autoStart != null && displayRemoved) {
            autoStart.onDisplayRemoved(displayId);
        }
        if (mDesktopSession != null) {
            mDesktopSession.handleDisplayStateChanged(
                    displayId, displayRemoved);
        }
        if (mDisplayInput != null) {
            if (displayRemoved) { mDisplayInput.releaseForSessionClose(displayId, ignored -> { }); }
            mDisplayInput.reconcileSoftwareKeyboardPolicy();
        }
    }

    private void registerConfigurationReceiver() {
        final var receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(final Context context, final Intent intent) {
                if (Intent.ACTION_CONFIGURATION_CHANGED.equals(intent.getAction())) {
                    if (mDisplayInput != null) {
                        mDisplayInput.scheduleDeviceRefresh();
                    }
                }
            }
        };
        final IntentFilter filter =
                new IntentFilter(Intent.ACTION_CONFIGURATION_CHANGED);
        registerReceiver(receiver, filter);
        mConfigurationReceiver = receiver;
    }

    private void handleShellStateChanged() {
        if (mDestroyed) {
            return;
        }
        if (!mInitialized) {
            if (ShellAccess.isReady()
                    && RuntimeCapabilities.allowsDesktop(android.os.Build.VERSION.SDK_INT)
                    && DesktopHomeRoleLease.snapshot() != null) {
                try { initialize(); }
                catch (RuntimeException failure) { reportDesktopStartFailure(failure); }
            } else if (mDisplayInput != null) {
                mDisplayInput.reconcileRuntime();
            }
            return;
        }
        // The synchronous ownership refresh also reconciles the shared input target.
        mDesktopSession.refreshOwnership();
        updateDesktopTasks();
        if (ShellAccess.isReady()) {
            DesktopOperations.updateProjectionState();
            startPlatformRuntime();
            mDesktopSession.onShellReady();
        } else {
            DesktopOperations.updateProjectionState();
            stopPlatformRuntime();
        }
        updateNotification();
        DesktopRuntimeBridge.refreshDesktopControls();
    }

    private void handleDesktopOwnershipRefreshed(
            final boolean changed) {
        DesktopSystemTheme.refresh();
        DesktopDisplayDensity.refresh();
        mDisplayInput.reconcileRuntime();
        updateAdaptiveBrightness();
        updateSessionWakeLock();
        if (!changed) {
            return;
        }
        Log.i(TAG, "ownsExternalDesktop=" + ownsExternalDesktop()
                + " workspaces=" + DesktopRuntimeBridge.workspaceDisplayIds());
        updateNotification();
        if (ShellAccess.isReady()) {
            DesktopOperations.updateProjectionState();
        }
    }

    private void updateSessionWakeLock() {
        final boolean hasWorkspaces = DesktopRuntimeBridge.hasWorkspaces();
        if (mScreenWakeLock != null) mScreenWakeLock.reconcile(mKeepScreenOn, hasWorkspaces);
        if (mSessionWakeLock == null) {
            return;
        }
        mSessionWakeLock.reconcile(
                mKeepDesktopAwake,
                hasWorkspaces);
    }

    private void refreshRuntimeSettings(final Runnable completion) {
        DesktopSystemTheme.refresh();
        final MagicDeskSettings.Values settings = MagicDeskSettings.load();
        mKeepDesktopAwake = settings.keepDesktopAwake;
        mKeepScreenOn = settings.keepScreenOn;
        mDisableAdaptiveBrightness =
                settings.disableAdaptiveBrightness;
        updateSessionWakeLock();
        updateAdaptiveBrightness();
        if (mMcpRuntime != null) {
            mMcpRuntime.reconcile();
        }
        if (!mInitialized && !mToolsRequested && !MagicDeskMcpPreferences.isEnabled(this)
                && ConsoleTerminalRegistry.registeredCount() == 0 && GraphicalSessions.count() == 0) {
            stopSelf();
        }
        if (mDisplayInput != null) {
            mDisplayInput.refreshSettings(settings, completion);
        } else if (completion != null) {
            completion.run();
        }
    }

    private void updateAdaptiveBrightness() {
        if (mAdaptiveBrightness == null) {
            return;
        }
        mAdaptiveBrightness.reconcile(
                mDisableAdaptiveBrightness,
                DesktopRuntimeBridge.workspaceTargets());
    }

    private boolean ownsExternalDesktop() {
        return mDesktopSession != null
                && mDesktopSession.ownsExternalDesktop();
    }

    private void updateDesktopTasks() {
        if (mDesktopTaskRuntime == null) {
            return;
        }
        mDesktopTaskRuntime.reconcile(
                DesktopRuntimeBridge.getWorkspaces(),
                ShellAccess.isReady());
    }

    @Override
    public void onConfigurationChanged(final Configuration configuration) {
        super.onConfigurationChanged(configuration);
        createNotificationChannel();
        updateNotification();
    }

    private void updateNotification() {
        if (mDestroyed) {
            return;
        }
        final NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED) {
            manager.notify(NOTIFICATION_ID, buildNotification());
        }
    }

    private Notification buildNotification() {
        final PendingIntent openControlPanelPendingIntent =
                phoneActivityPendingIntent(
                        OPEN_CONTROL_PANEL_REQUEST_CODE,
                        ControlActivity.createLaunchIntent(this, ControlActivity.LaunchAction.PANEL));
        final String text = mOperationStatus != null
                ? mOperationStatus
                : (!mInitialized
                        ? getString(mToolsRequested ? R.string.notification_tools_ready
                                : R.string.notification_automation_ready)
                        : mDisplayInput != null
                        && mDisplayInput.hasHardwareKeyboard()
                        ? getString(R.string.notification_hw_connected)
                        : getString(R.string.notification_hw_disconnected));

        final var content = RuntimeNotificationContent.create(this);
        content.setTextViewText(R.id.notification_status, text);
        content.setOnClickPendingIntent(R.id.notification_panel, openControlPanelPendingIntent);
        content.setOnClickPendingIntent(R.id.notification_console, phoneActivityPendingIntent(
                OPEN_TERMINAL_REQUEST_CODE,
                ControlActivity.createLaunchIntent(this, ControlActivity.LaunchAction.CONSOLE)));
        content.setOnClickPendingIntent(R.id.notification_black_screen, phoneActivityPendingIntent(
                BLACK_SCREEN_REQUEST_CODE,
                ControlActivity.createLaunchIntent(this, ControlActivity.LaunchAction.BLACK_SCREEN)));
        content.setViewVisibility(R.id.notification_touchpad,
                PhoneTouchpadController.canOpen() ? android.view.View.VISIBLE : android.view.View.GONE);
        content.setOnClickPendingIntent(R.id.notification_touchpad, phoneActivityPendingIntent(
                OPEN_TOUCHPAD_REQUEST_CODE,
                ControlActivity.createLaunchIntent(this, ControlActivity.LaunchAction.TOUCHPAD)));

        final Notification.Builder builder =
                new Notification.Builder(this, CHANNEL_ID);
        builder
                .setSmallIcon(R.drawable.ic_magicdesk)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setContentIntent(openControlPanelPendingIntent)
                .setStyle(new Notification.DecoratedCustomViewStyle())
                .setCustomContentView(content)
                .setCustomBigContentView(content);
        return builder.build();
    }

    private PendingIntent phoneActivityPendingIntent(
            final int requestCode, final Intent intent) {
        // SystemUI must launch the Activity itself. A service intermediary
        // loses the notification's foreground-launch authorization.
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY);
        return PendingIntent.getActivity(
                this, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE,
                options.toBundle());
    }

    private void createNotificationChannel() {
        final NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null) {
            return;
        }
        final NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.notification_channel_description));
        manager.createNotificationChannel(channel);
    }

    // Required replies outlive cancellation of the service's private Handler messages.
    private void postRequest(Runnable action, Runnable closed) {
        if (!mDestroyed && mHandler != null) {
            try {
                getMainExecutor().execute(() -> { if (mDestroyed) closed.run(); else action.run(); });
                return;
            } catch (java.util.concurrent.RejectedExecutionException unavailable) {
                // No main-thread dispatch was accepted.
            }
        }
        closed.run();
    }

    private boolean postIfAlive(final Runnable action) {
        final Handler handler = mHandler;
        if (mDestroyed || handler == null) {
            return false;
        }
        return handler.post(() -> {
            if (!mDestroyed) {
                action.run();
            }
        });
    }
}
