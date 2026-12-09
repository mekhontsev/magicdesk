package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.ActivityOptions;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public abstract class DesktopShellActivity extends Activity
        implements MagicDeskSessionHost,
        DisplayProfileController.Host {
    private static final String TAG = "MagicDesk";
    static final String EXTRA_ACTION = "magicdesk_action";
    static final String EXTRA_EXPECTED_DISPLAY_ID =
            "magicdesk_expected_display_id";
    static final String EXTRA_DISPLAY_TARGET = "magicdesk_display_target";
    static final String EXTRA_SESSION_POLICY = "magicdesk_session_policy";
    private static final String ACTION_SHOW_START = "show_start";
    static final String ACTION_RESTORE_WINDOWS = "restore_windows";
    private static final String ACTION_RETURN_TO_ANDROID = "return_to_android";
    private static final String STATE_CONTROL_CENTER_PAGE = "control_center_page";
    private static final String STATE_EXPECTED_DISPLAY_ID =
            "expected_display_id";
    private static final String STATE_SESSION_POLICY = "session_policy";
    private static final Map<Integer, Integer> EXPECTED_DISPLAY_BY_TASK =
            new HashMap<>();
    private FrameLayout mDesktopRoot;
    private DesktopLayoutController mDesktopLayout;
    private DesktopWallpaperController mDesktopWallpaperController;
    private DesktopPanelWindowController mDesktopPanelWindowController;
    private DesktopHomeSurfaceHost mHomeSurfaceHost;
    private DesktopUiFactory mUi;
    private DesktopAutomationUiRegistry mAutomationUi;
    private CalendarPanelController mCalendarController;
    private ShortcutHelpController mShortcutHelpController;
    private NotificationCenterController mNotifications;
    private ControlCenterController mControlCenter;
    private DisplayProfileController mDisplayProfiles;
    private StartMenuController mStartMenuController;
    private TaskOverviewController mTaskOverviewController;
    private DesktopContextMenuController mContextMenuController;
    private TaskbarController mTaskbarController;
    private DesktopTaskbarHost mTaskbarHost;
    private DesktopTaskbarRevealController mTaskbarRevealController;
    private ShellPresentationScope mShellPresentation;
    private DesktopShellTasks mShellTasks;
    private DesktopTitleBand mTitleBand;
    private Runnable mShellObservation;
    private AltTabController mAltTabController;
    private DesktopWorkspaceController mDesktopWorkspaceController;
    private AppTaskController mAppTasks;
    private DesktopTaskSnapshotController mTaskSnapshots;
    private DisplayDensityController mDisplayDensityController;
    private DesktopControlsController mDesktopControls;
    private MagicDeskSessionController mSessionController;
    private LauncherAppRepository mLauncherApps;
    private ApplicationCatalog mApplicationCatalog;
    private final Runnable mApplicationsChanged = this::onApplicationsChanged;
    private DesktopInputController mInputController;
    private DesktopSystemActionsController mSystemActions;
    private DesktopLaunchCoordinator mLaunchCoordinator;
    private final OnBackInvokedCallback mDesktopBackCallback =
            this::handleDesktopBack;
    private boolean mDesktopWindowFocusable = true;
    private boolean mDesktopHostReady;
    private boolean mDesktopUiWindowsReleased;
    private boolean mHomeDelegate;
    private boolean mHomeDelegateReady;
    private boolean mDesktopBackCallbackRegistered;
    private int mInputFocusRefreshGeneration;
    private boolean mTaskbarVisible = true;
    private boolean mTaskbarAutoHide;
    private boolean mTaskbarImeHold;
    private boolean mTaskbarStartHold;
    private int mExpectedDisplayId = Display.INVALID_DISPLAY;
    private DesktopDisplayTarget mDisplayTarget;
    private DesktopSessionPolicy mSessionPolicy = DesktopSessionPolicy.USER;
    private List<AppItem> mLastApps = Collections.emptyList();
    private FullscreenStartController mHomeStart;
    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!acceptsHomeIntent(getIntent())) {
            finishAndRemoveTask();
            return;
        }
        if (FullscreenStartController.canHost(this)) {
            mHomeStart = new FullscreenStartController(this, FullscreenStartController.HostMode.SESSION_HOME);
            return;
        }
        if (!hasRequiredHomeLease()) {
            Log.i(TAG, "discarding inactive primary HOME launch");
            finishAndRemoveTask();
            return;
        }
        // A newly selected HOME must not inherit an IME left visible by the
        // previous phone task. Applications can still show it normally later.
        getWindow().setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        final int displayId = getCurrentDisplayId();
        final Integer retainedDisplayId =
                EXPECTED_DISPLAY_BY_TASK.get(Integer.valueOf(getTaskId()));
        mExpectedDisplayId = retainedDisplayId != null
                ? retainedDisplayId.intValue()
                : savedInstanceState == null
                        ? getIntent().getIntExtra(
                                EXTRA_EXPECTED_DISPLAY_ID, displayId)
                        : savedInstanceState.getInt(
                                STATE_EXPECTED_DISPLAY_ID, displayId);
        EXPECTED_DISPLAY_BY_TASK.put(
                Integer.valueOf(getTaskId()),
                Integer.valueOf(mExpectedDisplayId));
        final Bundle source = savedInstanceState == null
                ? getIntent().getExtras() : savedInstanceState;
        if (source != null) {
            mDisplayTarget = DesktopDisplayTarget.fromBundle(source.getBundle(EXTRA_DISPLAY_TARGET));
            mSessionPolicy = DesktopSessionPolicy.parse(source.getString(
                    savedInstanceState == null
                            ? EXTRA_SESSION_POLICY : STATE_SESSION_POLICY,
                    ""));
        }
        if (mDisplayTarget == null) {
            final DesktopSessionSnapshot session = DesktopRuntimeBridge.getSessionSnapshot(displayId);
            DesktopDisplayTarget runtimeTarget = session.target();
            if (runtimeTarget != null) {
                mSessionPolicy = session.policy();
            }
            if (runtimeTarget == null) {
                final DesktopHomeRoleLease.State homeLease =
                        DesktopHomeRoleLease.snapshot();
                if (homeLease != null
                        && homeLease.phase
                                == DesktopHomeRoleLease.Phase.ACTIVE
                        && homeLease.targetForDisplay(displayId) != null) {
                    runtimeTarget = homeLease.targetForDisplay(displayId);
                    mSessionPolicy = homeLease.policy;
                }
            }
            if (runtimeTarget != null) {
                mDisplayTarget = runtimeTarget;
            }
        }
        final DisplayManager displayManager =
                getSystemService(DisplayManager.class);
        final boolean expectedDisplayExists = displayManager != null
                && displayManager.getDisplay(mExpectedDisplayId) != null;
        if (isFinishing()
                || displayId != mExpectedDisplayId
                || !expectedDisplayExists) {
            Log.i(TAG, "discarding desktop moved from display="
                    + mExpectedDisplayId + " to display=" + displayId
                    + " finishing=" + isFinishing()
                    + " targetExists=" + expectedDisplayExists);
            finishAndRemoveTask();
            overridePendingTransition(0, 0);
            return;
        }
        if (!DeviceSetupManager.isRuntimeAuthorized()
                && !DesktopHomeRoleLease.isActiveForDisplay(
                        mExpectedDisplayId)) {
            final Intent setupIntent = DeviceSetupActivity.createLaunchIntent(this);
            final String action = getIntent().getStringExtra(EXTRA_ACTION);
            if (action != null) {
                setupIntent.putExtra(EXTRA_ACTION, action);
            }
            startActivity(setupIntent);
            finish();
            return;
        }
        final DesktopDisplayTarget registrationTarget =
                resolvedDesktopTarget();
        if (DesktopRuntimeBridge.canDelegateDesktopHome(this)) {
            // Android keeps one HOME per task display area. Finishing an
            // additional HOME immediately makes the system recreate it.
            // Only the registered host owns the desktop UI and session.
            mHomeDelegate = true;
            DesktopHomeSurfaceRouter.configureDelegateWindow(getWindow());
            registerDesktopBackCallback();
            MagicDeskRuntime.configureDesktopHomeDelegate(displayId, getTaskId(),
                    FrameworkActivityInputApi.requireActivityToken(this), result -> {
                        if (isFinishing() || isDestroyed() || !hasRequiredHomeLease()) {
                            return;
                        }
                        if (!result.success) {
                            Log.e(TAG, "cannot prepare HOME delegate: " + result.message);
                            return;
                        }
                        mHomeDelegateReady = true;
                        DesktopRuntimeBridge.delegateDesktopHome(this);
                    });
            Log.i(TAG, "retained delegated HOME task=" + getTaskId()
                    + " display=" + displayId);
            return;
        }
        if (!DesktopRuntimeBridge.registerDesktop(
                this, registrationTarget, mSessionPolicy)) {
            Log.w(TAG, "discarding unclaimed desktop host task="
                    + getTaskId() + " display=" + getCurrentDisplayId());
            finishAndRemoveTask();
            overridePendingTransition(0, 0);
            return;
        }
        final String appearanceKey = registrationTarget.isDefaultWorkspace() ? WorkspaceWallpaperSource.PHONE
                : registrationTarget.output.profileKey.isEmpty() ? null : "workspace:" + registrationTarget.output.profileKey;
        if (appearanceKey != null) AppearanceStore.bindScope(this, getCurrentDisplayId(), appearanceKey);
        mUi = new DesktopUiFactory(this);
        mAutomationUi = new DesktopAutomationUiRegistry();
        mTaskbarHost = new DesktopTaskbarHost(
                getCurrentDisplayId(),
                bounds -> {
                    if (mDesktopPanelWindowController != null) {
                        mDesktopPanelWindowController
                                .setInteractionOwnerBounds(bounds);
                    }
                });
        mDesktopLayout = new DesktopLayoutController(
                this,
                new DesktopLayoutController.RuntimeState() {
                    @Override
                    public int displayId() {
                        return getCurrentDisplayId();
                    }

                    @Override
                    public int panelThickness(ShellPanel panel) {
                        return getPanelThickness(panel);
                    }

                    @Override public int panelPreferredLength(ShellPanel panel) {
                        return mTaskbarController == null ? 0 : mTaskbarController.preferredLength(panel);
                    }

                    @Override public int panelMinimumLength(ShellPanel panel) {
                        return mTaskbarController == null ? 0 : mTaskbarController.minimumLength(panel);
                    }

                    @Override
                    public boolean taskbarAutoHide() {
                        return mTaskbarAutoHide;
                    }

                    @Override
                    public void onImeVisibilityChanged(
                            final boolean visible) {
                        DesktopShellActivity.this
                                .onDesktopImeVisibilityChanged(visible);
                    }

                    @Override
                    public void onViewportChanged() {
                        hideAllPanels();
                        if (mTaskbarRevealController != null) {
                            mTaskbarRevealController.updateViewport();
                        }
                        MagicDeskRuntime.refreshDesktopTasks();
                    }

                    @Override
                    public void onWorkAreaChanged() {
                        MagicDeskRuntime.refreshDesktopTasks();
                    }
                });
        mCalendarController = new CalendarPanelController(
                this,
                mUi,
                this::hideAllPanels,
                this::captureInteractionStackForPanel,
                this::openCalendarApplication,
                () -> setErrorStatus(
                        "PANEL-001",
                        getString(R.string.status_desktop_panel_unavailable)));
        mShortcutHelpController = new ShortcutHelpController(
                this,
                mUi,
                this::hideAllPanels,
                () -> setErrorStatus(
                        "PANEL-001",
                        getString(R.string.status_desktop_panel_unavailable)));
        mNotifications = new NotificationCenterController(this, mUi);
        mDisplayProfiles = new DisplayProfileController(this, this);
        mStartMenuController = new StartMenuController(this, mUi);
        mTaskOverviewController = new TaskOverviewController(this, mUi);
        mContextMenuController = new DesktopContextMenuController(this, mUi);
        final var volume = new DesktopMediaVolume(this);
        mTaskbarController = new TaskbarController(this, mUi);
        mTaskbarRevealController =
                new DesktopTaskbarRevealController(this);
        refreshSettings();
        mAltTabController = new AltTabController(this);
        mDesktopWorkspaceController =
                new DesktopWorkspaceController(this, mUi);
        mDesktopWorkspaceController.restoreInstanceState(savedInstanceState);
        mAppTasks = new AppTaskController(this);
        mTaskSnapshots = new DesktopTaskSnapshotController(this);
        mDisplayDensityController = new DisplayDensityController(this);
        mDesktopControls = new DesktopControlsController(this, mUi, volume);
        mControlCenter = new ControlCenterController(this, mUi);
        mSessionController = new MagicDeskSessionController(this);
        mLauncherApps = new LauncherAppRepository(this);
        mInputController = new DesktopInputController(this);
        mSystemActions = new DesktopSystemActionsController(this);
        mLaunchCoordinator = new DesktopLaunchCoordinator(
                new DesktopSessionLaunchContext(this));
        registerDesktopBackCallback();
        setDesktopWindowFocusable(true);
        setContentView(createDesktopContentView());
        observeDesktopHomeReady();
        DesktopSelfTestHostObserver.hostCreated(this);
        mTaskbarRevealController.start();
        mNotifications.start();
        mDesktopControls.start();
        mDisplayProfiles.start();
        MagicDeskRuntime.start(this);
        if (ShellAccess.isReady()) {
            DesktopOperations.refreshHardwareKeyboardLayout();
        }
        renderApps();
        updateDesktopControls();
        handleLaunchAction(getIntent());
        ensurePreferredDesktopDensity();
        // A theme or density change from the Control Center recreates the Desktop; keep it open.
        final String controlCenterPage = savedInstanceState == null ? null
                : savedInstanceState.getString(STATE_CONTROL_CENTER_PAGE);
        if (controlCenterPage != null) {
            final ControlCenterController.Page page = ControlCenterController.Page.valueOf(controlCenterPage);
            mDesktopRoot.post(() -> mControlCenter.open(page));
        }
    }

    @Override
    protected void onSaveInstanceState(final Bundle outState) {
        // Ordinary HOME has no Desktop binding to retain across role changes.
        if (mHomeStart == null) {
            outState.putInt(STATE_EXPECTED_DISPLAY_ID, mExpectedDisplayId);
            if (mDisplayTarget != null) {
                outState.putBundle(EXTRA_DISPLAY_TARGET, mDisplayTarget.toBundle());
            }
            outState.putString(STATE_SESSION_POLICY, mSessionPolicy.name());
            final ControlCenterController.Page page = mControlCenter == null ? null : mControlCenter.pageToRestore();
            if (page != null) outState.putString(STATE_CONTROL_CENTER_PAGE, page.name());
        }
        if (mDesktopWorkspaceController != null) {
            mDesktopWorkspaceController.saveInstanceState(outState);
        }
        super.onSaveInstanceState(outState);
    }

    void releaseDesktopUiWindows() {
        if (mDesktopUiWindowsReleased) return;
        mDesktopUiWindowsReleased = true;
        mDesktopHostReady = false;
        final var observation = mShellObservation;
        mShellObservation = null;
        try {
            ResourceCleanup.run(
                    () -> { if (observation != null && mDesktopPanelWindowController != null)
                        mDesktopPanelWindowController.shellScope().unlisten(observation); },
                    () -> { if (observation != null && mShellPresentation != null) mShellPresentation.unlisten(observation); },
                    () -> { if (observation != null && mShellTasks != null) mShellTasks.catalog.unlisten(observation); },
                    () -> GraphicalShells.releaseHost(this),
                    () -> { if (mTitleBand != null) mTitleBand.close(); },
                    () -> { if (mShellTasks != null) mShellTasks.close(); },
                    () -> { if (mTaskbarRevealController != null) mTaskbarRevealController.release(); },
                    () -> { if (mShellPresentation != null) mShellPresentation.close(); },
                    () -> { if (mHomeSurfaceHost != null) mHomeSurfaceHost.close(); },
                    () -> { if (mDesktopLayout != null) mDesktopLayout.release(); },
                    () -> { if (mTaskbarHost != null) mTaskbarHost.release(); },
                    () -> { if (mDesktopPanelWindowController != null) mDesktopPanelWindowController.release(); },
                    () -> { if (mDesktopWallpaperController != null) mDesktopWallpaperController.stop(); },
                    () -> { if (mTaskbarController != null) mTaskbarController.release(); });
        } finally {
            mTitleBand = null;
            mShellTasks = null;
            mTaskbarRevealController = null;
            mShellPresentation = null;
            mHomeSurfaceHost = null;
            mTaskbarHost = null;
            mDesktopPanelWindowController = null;
            mDesktopWallpaperController = null;
        }
    }

    @Override
    protected void onDestroy() {
        ResourceCleanup.run(
                () -> { if (mApplicationCatalog != null) mApplicationCatalog.unsubscribe(mApplicationsChanged); },
                this::destroyUiOwners, super::onDestroy);
    }

    private void destroyUiOwners() {
        if (mHomeStart != null) {
            mHomeStart.destroy();
            return;
        }
        mLastApps = Collections.emptyList();
        mDesktopHostReady = false;
        ResourceCleanup.run(this::unregisterDesktopBackCallback,
                () -> { if (mNotifications != null) mNotifications.stop(); },
                () -> { if (mTaskSnapshots != null) mTaskSnapshots.release(); },
                () -> { if (mDesktopWorkspaceController != null) mDesktopWorkspaceController.release(); },
                () -> { if (mDisplayProfiles != null) mDisplayProfiles.stop(); },
                () -> { if (mDisplayDensityController != null) mDisplayDensityController.close(); },
                () -> { if (mStartMenuController != null) mStartMenuController.release(); },
                this::releaseDesktopUiWindows, () -> AppearanceStore.unbindScope(this),
                () -> DesktopRuntimeBridge.unregister(this),
                () -> { if (mDesktopControls != null) mDesktopControls.stop(); },
                () -> { if (!isChangingConfigurations()) EXPECTED_DISPLAY_BY_TASK.remove(Integer.valueOf(getTaskId())); });
    }

    boolean handleDesktopMouseTouchEvent(final MotionEvent event,
            final boolean useRawCoordinates) {
        return mInputController != null
                && mInputController.handleTouchEvent(event, useRawCoordinates);
    }

    boolean handleDesktopMouseGenericEvent(final MotionEvent event,
            final boolean useRawCoordinates) {
        return mInputController != null
                && mInputController.handleGenericMotionEvent(
                        event, useRawCoordinates);
    }

    boolean handleDesktopFileKey(final KeyEvent event) {
        return mDesktopWorkspaceController != null
                && mDesktopWorkspaceController.handleKeyboardCommand(
                        FileKeyboardCommand.fromEvent(event));
    }

    @Override
    public boolean dispatchKeyEvent(final KeyEvent event) {
        if (HostedPointerInput.navigationKey(event)) return true;
        if (mInputController != null && mInputController.handleKeyEvent(event)) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    void handleSecondaryClick(final float x, final float y) {
        mContextMenuController.handleSecondaryClick(x, y);
    }

    boolean hasVisiblePanel() {
        return mDesktopPanelWindowController != null
                && mDesktopPanelWindowController.hasVisiblePanel();
    }

    DesktopPanelWindowController panels() {
        return mDesktopPanelWindowController;
    }

    DesktopTaskbarHost taskbarHost() {
        return mTaskbarHost;
    }

    private void onDesktopImeVisibilityChanged(final boolean visible) {
        mTaskbarImeHold = visible;
        updateTaskbarVisibilityHold();
    }

    private void onPanelVisibilityChanged(
            final View panel,
            final boolean visible) {
        // Any dismissal of the switcher (outside click, another panel) ends the Alt+Tab selection;
        // otherwise a later Tab or Alt release would switch to a task the user can no longer see.
        if (!visible && mTaskOverviewController != null && mTaskOverviewController.ownsPanel(panel)) {
            resetAltTabState();
            mTaskOverviewController.onHidden();
        }
        if (mStartMenuController == null
                || !mStartMenuController.ownsPanel(panel)) {
            return;
        }
        mTaskbarStartHold = visible;
        if (!visible) mStartMenuController.onHidden();
        updateTaskbarVisibilityHold();
    }

    private void updateTaskbarVisibilityHold() {
        if (mTaskbarRevealController != null) {
            mTaskbarRevealController.setVisibilityHolds(
                    mTaskbarImeHold, mTaskbarStartHold);
        }
    }

    boolean isDesktopShell() {
        return true;
    }

    @Override
    public boolean isActivityUnavailable() {
        return mDesktopUiWindowsReleased || isFinishing() || isDestroyed();
    }

    List<AppItem> getLauncherApps() {
        return mLastApps;
    }

    NotificationCenterController notifications() {
        return mNotifications;
    }

    TaskbarController taskbar() {
        return mTaskbarController;
    }

    /** Updates the taskbar indicator owned by platform-specific controls. */
    public void updatePlatformChargeSeparation(final boolean enabled) {
        mTaskbarController.updateChargeSeparation(enabled);
    }

    TaskRepository.Snapshot getTaskSnapshot() {
        return mTaskSnapshots.snapshot();
    }

    void clearInteractionVisibleTasks() {
        mAppTasks.clearInteractionStack();
    }

    TaskRepository.Snapshot setTaskSnapshot(
            final TaskRepository.Snapshot snapshot) {
        return mTaskSnapshots.setSnapshot(snapshot);
    }

    boolean isAltTabTaskSelected(final TaskRepository.TaskEntry task) {
        return mAltTabController.isSelected(task);
    }

    boolean isPointInside(final View view, final float x, final float y) {
        if (view == null || mDesktopRoot == null || !view.isShown()) {
            return false;
        }
        final int[] rootLocation = new int[2];
        final int[] viewLocation = new int[2];
        mDesktopRoot.getLocationOnScreen(rootLocation);
        view.getLocationOnScreen(viewLocation);
        final Rect bounds = new Rect(
                viewLocation[0] - rootLocation[0],
                viewLocation[1] - rootLocation[1],
                viewLocation[0] - rootLocation[0] + view.getWidth(),
                viewLocation[1] - rootLocation[1] + view.getHeight());
        return bounds.contains(Math.round(x), Math.round(y));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mHomeStart != null) {
            if (FullscreenStartController.isReleasing()) { return; }
            if (FullscreenStartController.canHost(this)) { mHomeStart.resume(); }
            else if (hasRequiredHomeLease()) { recreate(); }
            else { finishAndRemoveTask(); }
            return;
        }
        if (mHomeDelegate) {
            if (mHomeDelegateReady && hasRequiredHomeLease()) {
                DesktopRuntimeBridge.delegateDesktopHome(this);
            }
            return;
        }
        if (isFinishing()) {
            return;
        }
        MagicDeskRuntime.refreshNotification();
        refreshDisplayProfile();
        setDesktopWindowFocusable(true);
        if (mLastApps.isEmpty()) {
            renderApps();
        } else {
            refreshTaskSnapshot();
        }
        refreshDesktopFolder(true);
        updateDesktopControls();
        mNotifications.refresh();
        ensurePreferredDesktopDensity();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (mHomeStart != null) { mHomeStart.start(); return; }
        if (mDesktopWorkspaceController != null) {
            mDesktopWorkspaceController.start();
        }
        if (mApplicationCatalog != null) mApplicationCatalog.ensureAndroid();
    }

    @Override
    protected void onStop() {
        if (mHomeStart != null) {
            ResourceCleanup.run(mHomeStart::stop, super::onStop);
            return;
        }
        // On the phone, covering HOME also retires its transient panels.
        ResourceCleanup.run(() -> { if (mDesktopWorkspaceController != null) mDesktopWorkspaceController.stop(); },
                () -> { if (getCurrentDisplayId() == Display.DEFAULT_DISPLAY) hideAllPanels(); }, super::onStop);
    }

    @Override
    public void onMultiWindowModeChanged(
            final boolean inMultiWindowMode,
            final Configuration newConfig) {
        super.onMultiWindowModeChanged(inMultiWindowMode, newConfig);
        DesktopSelfTestHostObserver.modeChanged(this);
    }

    @Override
    protected void onActivityResult(final int requestCode, final int resultCode,
            final Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (mDesktopWorkspaceController != null) {
            mDesktopWorkspaceController.handleActivityResult(requestCode, resultCode, data);
        }
    }

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mUi == null) {
            return;
        }
        refreshDisplayProfile();
        setDesktopWindowFocusable(true);
    }

    void setDesktopWindowFocusable(final boolean focusable) {
        if (mDesktopWindowFocusable == focusable) {
            return;
        }
        mDesktopWindowFocusable = focusable;
        mInputFocusRefreshGeneration++;
        setWindowFocusable(getWindow(), focusable);
    }

    void refreshDesktopInputFocus() {
        refreshDesktopInputFocus(null);
    }

    void refreshDesktopInputFocus(final Runnable completion) {
        if (isActivityUnavailable()) {
            runIfPresent(completion);
            return;
        }
        final Window window = getWindow();
        final View decor = window.getDecorView();
        final int generation = ++mInputFocusRefreshGeneration;
        final boolean finalFocusable = mDesktopWindowFocusable;

        // A real window relayout makes Nubia WMS recompute the focused window;
        // task-level focus operations update only its activity-side state.
        // Pulse away from the requested final state so the same repair works
        // both when focus leaves the host and when it returns to the desktop.
        decor.getViewTreeObserver().registerFrameCommitCallback(() ->
                decor.post(() -> {
                    if (generation != mInputFocusRefreshGeneration
                            || isActivityUnavailable()
                            || mDesktopWindowFocusable != finalFocusable) {
                        runIfPresent(completion);
                        return;
                    }
                    setWindowFocusable(window, finalFocusable);
                    // Completion describes the final requested host relayout,
                    // not merely submission of its LayoutParams.
                    decor.getViewTreeObserver().registerFrameCommitCallback(
                            () -> decor.post(() ->
                                    runIfPresent(completion)));
                    decor.invalidate();
                }));
        setWindowFocusable(window, !finalFocusable);
        decor.invalidate();
    }

    private static void setWindowFocusable(
            final Window window, final boolean focusable) {
        if (focusable) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        }
    }

    private static void runIfPresent(final Runnable action) {
        if (action != null) {
            action.run();
        }
    }

    boolean isDesktopHostReady() {
        return mDesktopHostReady;
    }

    private void observeDesktopHomeReady() {
        final View root = mDesktopRoot;
        if (root == null) {
            return;
        }
        root.getViewTreeObserver().addOnPreDrawListener(
                new ViewTreeObserver.OnPreDrawListener() {
                    @Override
                    public boolean onPreDraw() {
                        final ViewTreeObserver observer =
                                root.getViewTreeObserver();
                        if (observer.isAlive()) {
                            observer.removeOnPreDrawListener(this);
                        }
                        if (!isActivityUnavailable()
                                && getCurrentDisplayId() == mExpectedDisplayId) {
                            mDesktopHostReady = true;
                            onDesktopHostReady();
                        }
                        return true;
                    }
                });
    }

    private void onDesktopHostReady() {
        MagicDeskRuntime.onDesktopHostReadyForParkedTasks(
                getCurrentDisplayId());
    }

    @Override
    public void onWindowFocusChanged(final boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (mUi == null) {
            return;
        }
        if (hasFocus) {
            refreshDisplayProfile();
        }
        refreshTaskSnapshot();
    }

    private void registerDesktopBackCallback() {
        if (mDesktopBackCallbackRegistered) {
            return;
        }
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                mDesktopBackCallback);
        mDesktopBackCallbackRegistered = true;
    }

    private void unregisterDesktopBackCallback() {
        if (!mDesktopBackCallbackRegistered) {
            return;
        }
        getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                mDesktopBackCallback);
        mDesktopBackCallbackRegistered = false;
    }

    private void handleDesktopBack() {
        // Back may be routed to the desktop Home while no app owns focus.
        // Finishing Home would leave its display without a workspace surface.
        if (hasVisiblePanel()) {
            resetAltTabState();
            hideTopPanel();
            return;
        }
        Log.i(TAG, "ignored Back on desktop host display="
                + getCurrentDisplayId());
    }

    @Override
    protected void onNewIntent(final Intent intent) {
        super.onNewIntent(intent);
        // A misrouted request must neither replace nor finish an already valid HOME instance.
        if (!acceptsHomeIntent(intent)) { return; }
        if (mHomeStart != null) {
            if (FullscreenStartController.isReleasing()) { return; }
            if (FullscreenStartController.canHost(this)) { mHomeStart.newIntent(intent); }
            else if (hasRequiredHomeLease()) { setIntent(intent); recreate(); }
            else { finishAndRemoveTask(); }
            return;
        }
        // A HOME handoff does not own this host's destruction. The close
        // coordinator retains it until application tasks have left the workspace.
        if (DesktopHomeRoleLease.isReleasingForDisplay(mExpectedDisplayId)) {
            return;
        }
        if (!hasRequiredHomeLease()) {
            Log.i(TAG, "finishing inactive primary HOME host");
            finishAndRemoveTask();
            return;
        }
        setIntent(intent);
        if (mHomeDelegate) {
            return;
        }
        handleLaunchAction(intent);
    }

    private boolean acceptsHomeIntent(final Intent intent) {
        final boolean accepted = DesktopHomeSurfaceRouter.acceptsHomeIntent(getCurrentDisplayId(),
                intent != null && intent.hasCategory(Intent.CATEGORY_SECONDARY_HOME));
        if (!accepted) { Log.w(TAG, "discarding HOME intent on incompatible display=" + getCurrentDisplayId()); }
        return accepted;
    }

    private boolean hasRequiredHomeLease() {
        return DesktopHomeRoleLease.isActiveForDisplay(getCurrentDisplayId())
                && (this instanceof IndependentDesktopActivity)
                        != DesktopHomeRoleLease.usesHomeRole(getCurrentDisplayId());
    }

    private DesktopDisplayTarget resolvedDesktopTarget() {
        return mDisplayTarget;
    }

    void handleLaunchAction(final Intent intent) {
        if (intent == null) {
            return;
        }
        final String action = intent.getStringExtra(EXTRA_ACTION);
        intent.removeExtra(EXTRA_ACTION);
        if (ACTION_SHOW_START.equals(action)) {
            captureInteractionStackForPanel();
            setStartMenuVisible(true);
        } else if (ACTION_RESTORE_WINDOWS.equals(action)) {
            restoreLastVisibleWindows();
        } else if (ACTION_RETURN_TO_ANDROID.equals(action)) {
            // Only the phone workspace returns to Android; another display's host ignores it.
            if (hostsPhoneDesktop()) returnToAndroid();
        } else if (isPhoneDesktopHomeIntent(intent)) {
            revealTaskbar();
        }
    }

    private boolean isPhoneDesktopHomeIntent(final Intent intent) {
        return hostsPhoneDesktop()
                && Intent.ACTION_MAIN.equals(intent.getAction())
                && intent.hasCategory(Intent.CATEGORY_HOME);
    }

    /** Whether this host shows the phone's own Desktop rather than another display's. */
    boolean hostsPhoneDesktop() {
        return mDisplayTarget != null && mDisplayTarget.isDefaultWorkspace();
    }

    static Intent createShowStartIntent(
            final Context context,
            final DesktopDisplayTarget target) {
        return hostLaunchIntent(context, target)
                .putExtra(EXTRA_ACTION, ACTION_SHOW_START);
    }

    /** Asks the running phone host to close its Desktop to Android's restored HOME. */
    static Intent createReturnToAndroidIntent(
            final Context context,
            final DesktopDisplayTarget target) {
        return hostLaunchIntent(context, target)
                .putExtra(EXTRA_ACTION, ACTION_RETURN_TO_ANDROID);
    }

    private static Intent hostLaunchIntent(
            final Context context,
            final DesktopDisplayTarget target) {
        if (target == null) {
            throw new IllegalArgumentException("desktop target is required");
        }
        return !DesktopHomeRoleLease.usesHomeRole(target.workspaceDisplayId)
                ? IndependentDesktopActivity.createLaunchIntent(context)
                : target.isDefaultWorkspace()
                ? PhoneHomeActivity.createLaunchIntent(context)
                : DesktopActivity.createLaunchIntent(context);
    }

    void syncTaskbarWithSnapshot(final TaskRepository.Snapshot snapshot) {
        mTaskSnapshots.sync(snapshot);
    }

    void syncTaskbarWithSnapshot(final TaskRepository.Snapshot display, final TaskRepository.Snapshot workspace) {
        mTaskSnapshots.sync(display, workspace);
    }

    void setSystemDialogVisible(final boolean visible) {
        if (!mTaskSnapshots.setSystemDialogVisible(visible)) {
            return;
        }
        try {
            DesktopAutomationEventJournal.record(
                    "ui",
                    "system_dialog_focus_changed",
                    true,
                    "display=" + getCurrentDisplayId(),
                    new org.json.JSONObject()
                            .put("displayId", getCurrentDisplayId())
                            .put("visible", visible));
        } catch (org.json.JSONException ignored) {
            DesktopAutomationEventJournal.record(
                    "ui",
                    "system_dialog_focus_changed",
                    true,
                    "display=" + getCurrentDisplayId());
        }
    }

    private void publishShellObservation() {
        try {
            DesktopAutomationEventJournal.record("workspace", "shell_changed", true, "",
                    new org.json.JSONObject().put("displayId", getCurrentDisplayId()));
        } catch (org.json.JSONException error) { throw new IllegalStateException(error); }
    }

    ShellPresentationScope shellPresentation() {
        if (mShellPresentation == null) throw new IllegalStateException("Desktop shell presentation is unavailable");
        return mShellPresentation;
    }

    ShellTaskCatalog shellTasks() {
        if (mShellTasks == null) throw new IllegalStateException("Desktop shell catalog is unavailable");
        return mShellTasks.catalog;
    }

    void publishShellTasks(TaskRepository.Snapshot snapshot) {
        if (mShellTasks == null) return;
        mShellTasks.update(snapshot);
        WindowFrameActivity.publish(getCurrentDisplayId(), mShellTasks.catalog);
    }

    AppItem shellTaskApplication(int taskId) {
        return mShellTasks == null ? null : mShellTasks.application(taskId);
    }

    /** Shows the menu of a published window at display coordinates, as its frame asks. */
    boolean showWindowMenu(final int taskId, final float x, final float y) {
        if (mShellTasks == null || mContextMenuController == null) return false;
        final TaskRepository.TaskEntry task = mShellTasks.task(taskId);
        final AppItem app = mShellTasks.application(taskId);
        if (task == null || app == null) return false;
        mContextMenuController.showWindowMenu(x, y, app, task);
        return true;
    }

    HostedShellWindows.Host shellSurfaceHost(
            java.util.function.Function<HostedShellWindows.Surface, HostedShellOutput> outputs) {
        if (mHomeSurfaceHost == null || mDesktopPanelWindowController == null)
            throw new IllegalStateException("Desktop shell hosts are unavailable");
        var home = mHomeSurfaceHost.host(outputs);
        var chrome = mDesktopPanelWindowController.shellHost(this, outputs);
        return new HostedShellWindows.Host() {
            private HostedShellWindows.Host owner(HostedShellWindows.Surface surface) {
                return switch (surface.layer()) {
                    case BACKGROUND, BOTTOM -> home;
                    case TOP, OVERLAY -> chrome;
                };
            }
            @Override public void validate(HostedShellWindows.Surface surface) { owner(surface).validate(surface); }
            @Override public HostedShellWindows.Window open(HostedShellWindows.Surface surface) {
                return owner(surface).open(surface);
            }
        };
    }

    private static android.graphics.drawable.Drawable systemBarScrim(boolean top) {
        var direction = top ? android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM
                : android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP;
        return new android.graphics.drawable.GradientDrawable(direction, new int[] {
                0x99000000, 0x99000000, 0x00000000 });
    }

    // GestureDetector routes confirmed taps through performClick().
    @SuppressLint("ClickableViewAccessibility")
    private View createDesktopContentView() {
        final FrameLayout root = new FrameLayout(this);
        mShellPresentation = new ShellPresentationScope();
        mShellTasks = new DesktopShellTasks(this);
        mDesktopRoot = root;
        mDesktopPanelWindowController = new DesktopPanelWindowController(
                this,
                getCurrentDisplayId(),
                mDesktopLayout.shellLayout(),
                this::onPanelVisibilityChanged);
        mShellObservation = this::publishShellObservation;
        mDesktopPanelWindowController.shellScope().listen(mShellObservation);
        mShellPresentation.listen(mShellObservation);
        mShellTasks.catalog.listen(mShellObservation);

        final FrameLayout desktopViewport = new FrameLayout(this);

        mDesktopWallpaperController = new DesktopWallpaperController(this, root);
        mDesktopWallpaperController.start();

        final FrameLayout shellBackground = new FrameLayout(this);
        root.addView(shellBackground, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Android keeps the phone status bar transparent above freeform
        // tasks. Cover its reserved viewport inset so desktop wallpaper does
        // not reduce the contrast of the system icons.
        final View statusBarBackdrop = new View(this);
        statusBarBackdrop.setBackground(systemBarScrim(true));
        statusBarBackdrop.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(statusBarBackdrop, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, 0));
        final View navigationBarBackdrop = new View(this);
        navigationBarBackdrop.setBackground(systemBarScrim(false));
        navigationBarBackdrop.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        final FrameLayout.LayoutParams navigationBackdropParams =
                new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, 0);
        navigationBackdropParams.gravity = Gravity.BOTTOM;
        root.addView(navigationBarBackdrop, navigationBackdropParams);
        mDesktopLayout.attachDesktopViews(
                root,
                desktopViewport,
                statusBarBackdrop,
                navigationBarBackdrop);

        final LinearLayout desktop = new LinearLayout(this);
        desktop.setOrientation(LinearLayout.VERTICAL);
        desktop.setPadding(desktopDp(24, 10), desktopDp(22, 8),
                desktopDp(24, 10), desktopDp(12, 6));
        // Empty-space gestures are the parent's fallback, after native icons and shell input holes.
        root.setClickable(true);
        root.setFocusable(false);
        root.setFocusableInTouchMode(false);
        root.setDefaultFocusHighlightEnabled(false);
        desktop.setFocusable(false);
        desktop.setFocusableInTouchMode(false);
        desktop.setDefaultFocusHighlightEnabled(false);
        final GestureDetector desktopGestures = new GestureDetector(
                this,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(final MotionEvent event) {
                        hideAllPanels();
                        mDesktopWorkspaceController.cancelEditMode();
                        clearInteractionVisibleTasks();
                        return true;
                    }

                    @Override
                    public boolean onSingleTapUp(final MotionEvent event) {
                        root.performClick();
                        return true;
                    }

                    @Override
                    public void onLongPress(final MotionEvent event) {
                        captureInteractionStackForPanel();
                        showDesktopContextMenu(event.getRawX(), event.getRawY());
                    }
                });
        root.setOnTouchListener((view, event) -> {
            if (mInputController.handleTouchEvent(event, true)) return true;
            final boolean handled = desktopGestures.onTouchEvent(event);
            if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                hideAllPanels();
                clearInteractionVisibleTasks();
            }
            return handled;
        });
        root.setOnGenericMotionListener((view, event) -> mInputController.handleGenericMotionEvent(event, true));
        root.setOnClickListener(view -> {
            mDesktopWorkspaceController.clearFileSelection();
            mInputController.onDesktopClick();
        });
        registerAutomationUiElement(
                root, "desktop", "desktop", "Desktop");

        final DesktopGridLayout desktopIcons =
                mDesktopWorkspaceController.createGrid();
        final LinearLayout.LayoutParams iconsParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1);
        desktop.addView(desktopIcons, iconsParams);

        desktopViewport.addView(desktop, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(desktopViewport, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        final FrameLayout shellBottom = new FrameLayout(this);
        root.addView(shellBottom, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.bringChildToFront(statusBarBackdrop);
        root.bringChildToFront(navigationBarBackdrop);
        mHomeSurfaceHost = new DesktopHomeSurfaceHost(shellBackground, shellBottom);

        mStartMenuController.create();
        mTaskbarController.create();
        if (!mDesktopLayout.attachPanels(mTaskbarController, mTaskbarHost)) {
            setErrorStatus("TASKBAR-001",
                    getString(R.string.status_taskbar_unavailable));
        }
        if (mTitleBand != null) mTitleBand.close();
        mTitleBand = new DesktopTitleBand(this, mUi, mTaskbarHost, mDesktopLayout);

        mContextMenuController.create();
        mTaskOverviewController.create();
        mNotifications.createPanel();
        mControlCenter.createPanel();
        mCalendarController.createPanel();
        mShortcutHelpController.createPanel();
        return root;
    }

    void toggleCalendarPanel() {
        mCalendarController.toggle(
                mDesktopPanelWindowController,
                getDesktopPanelAreaBounds());
    }

    private void openCalendarApplication() {
        final Intent intent = Intent.makeMainSelectorActivity(
                Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR);
        final ResolveInfo resolved = getPackageManager().resolveActivity(
                intent, PackageManager.MATCH_DEFAULT_ONLY);
        if (resolved == null || resolved.activityInfo == null) {
            hideAllPanels();
            setErrorStatus("CALENDAR-001",
                    getString(R.string.status_calendar_open_failed));
            return;
        }

        final AppItem app = LauncherAppRepository.findApplication(
                mLastApps, appProfile().application(resolved.activityInfo.packageName));
        hideAllPanels();
        if (app != null) {
            launchFloating(app);
            return;
        }
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(getCurrentDisplayId());
        try {
            startActivity(intent, options.toBundle());
        } catch (RuntimeException e) {
            setErrorStatus(
                    "CALENDAR-001",
                    getString(R.string.status_calendar_open_failed),
                    "package=" + resolved.activityInfo.packageName,
                    e);
        }
    }


    void toggleTaskOverview() {
        mTaskOverviewController.toggle();
    }

    void showTaskOverview() {
        mTaskOverviewController.show();
    }

    void populateTaskOverview(final TaskRepository.Snapshot snapshot) {
        mTaskOverviewController.populate(snapshot);
    }

    boolean showAltTabPanel() {
        return mTaskOverviewController.showAltTabPanel();
    }

    void registerContextTarget(final View view, final AppItem app,
            final TaskRepository.TaskEntry task) {
        mContextMenuController.registerTarget(view, app, task);
    }

    void registerDraggableDesktopAppContextTarget(
            final View view,
            final AppItem app,
            final DesktopFile file) {
        mContextMenuController.registerDraggableDesktopAppTarget(
                view, app, file);
    }

    void registerDraggableFileContextTarget(
            final View view,
            final DesktopFile file) {
        mContextMenuController.registerDraggableFileTarget(view, file);
    }

    void registerFileContextTarget(
            final View view,
            final DesktopFile file) {
        mContextMenuController.registerFileTarget(view, file);
    }

    void registerActionsContextTarget(final View view,
            final java.util.function.Supplier<ContextTarget.Actions> actions) {
        mContextMenuController.registerActionsTarget(view, actions);
    }

    void registerWidgetContextTarget(
            final View view,
            final int appWidgetId,
            final String label,
            final boolean configurable,
            final int resizeMode) {
        mContextMenuController.registerWidgetTarget(
                view, appWidgetId, label, configurable, resizeMode);
    }

    void showDesktopContextMenu(final float x, final float y) {
        mContextMenuController.showDesktopMenu(x, y);
    }

    void showStartButtonContextMenu(final float x, final float y) {
        mContextMenuController.showStartButtonMenu(x, y);
    }

    void showTaskbarContextMenu(final float x, final float y) {
        mContextMenuController.showTaskbarMenu(x, y);
    }

    void showRegisteredContextMenu(final View view) {
        mContextMenuController.showForRegisteredView(view);
    }

    /** Shows a component menu at its control, as a click on a menu-only tray icon does. */
    void showActionsMenu(final View anchor, final ContextTarget.Actions menu) {
        mContextMenuController.showActionsFor(anchor, menu);
    }

    private long mExternalStateRevision = DesktopStateStore.publication().external();

    void onDesktopMetadataChanged(
            final DesktopStateStore.Publication publication,
            final boolean wallpaperChanged) {
        if (wallpaperChanged && mDesktopWallpaperController != null) {
            mDesktopWallpaperController.reloadExternal();
        }
        if (publication == null) return;
        if (publication.external() == mExternalStateRevision) {
            mTaskbarController.refreshPublishedPins(publication.pins(), mLastApps);
            mDesktopWorkspaceController.refreshPublishedPlacements(publication.placements());
            return;
        }
        mExternalStateRevision = publication.external();
        mDisplayProfiles.reloadStoredProfile();
        refreshSettings();
        MagicDeskRuntime.refreshSettings();
        renderApps();
        updateDesktopControls();
    }

    void addDesktopWidget() {
        mDesktopWorkspaceController.addWidget();
    }

    boolean hasDesktopWidgets(final String packageName) {
        return mDesktopWorkspaceController.hasWidgets(packageName);
    }

    void addDesktopWidgets(final String packageName) {
        mDesktopWorkspaceController.addWidgets(packageName);
    }

    void chooseDesktopWallpaper() {
        hideAllPanels();
        final AppItem files = findOrLoadApp(
                mLastApps, appProfile().application(getPackageName()), FileManagerActivity.launchTarget(this));
        if (files == null) {
            setErrorStatus(
                    "FILES-003",
                    getString(R.string.status_desktop_folder_open_failed));
            return;
        }
        launchDefault(files);
    }

    void useDefaultDesktopWallpaper() {
        hideAllPanels();
        mDesktopWallpaperController.useDefaultWallpaper();
    }

    WorkspaceWallpaperSource wallpaperSource() { return mDesktopWallpaperController.source(); }

    void setWallpaperFit(final ShellResources.WallpaperFit fit) {
        try {
            final String scope = AppearanceScopeBindings.find(this);
            final ShellAppearance theme = AppearanceStore.current(this);
            if (scope == null) {
                var r = theme.resources();
                AppearanceStore.apply(theme.withResources(new ShellResources(r.icons(), r.bundle(), r.iconAssets(),
                        r.font(), r.wallpaper(), r.shader(), fit)));
            } else {
                var patch = new org.json.JSONObject(AppearanceStore.snapshot(scope).patch());
                var resources = patch.optJSONObject("resources");
                if (resources == null) { resources = new org.json.JSONObject(); patch.put("resources", resources); }
                resources.put("wallpaperFit", fit.name().toLowerCase(java.util.Locale.ROOT));
                AppearanceStore.apply(scope, patch.toString());
            }
        } catch (org.json.JSONException | RuntimeException error) {
            setErrorStatus("WALLPAPER-005", getString(R.string.status_desktop_wallpaper_failed,
                    ShellAccess.usefulMessage(error)), "appearance wallpaper fit", error);
        }
    }

    boolean isUsingCustomDesktopWallpaper() {
        return mDesktopWallpaperController != null
                && mDesktopWallpaperController.isUsingCustomWallpaper();
    }

    boolean isDesktopWallpaperRendered() {
        return mDesktopWallpaperController != null
                && mDesktopWallpaperController.isRendered();
    }

    boolean isUsingFallbackDesktopWallpaper() {
        return mDesktopWallpaperController != null
                && mDesktopWallpaperController.isUsingFallbackWallpaper();
    }

    void configureDesktopWidget(final int appWidgetId) {
        hideAllPanels();
        mDesktopWorkspaceController.configureWidget(appWidgetId);
    }

    void beginDesktopWidgetMove(final int appWidgetId) {
        hideAllPanels();
        mDesktopWorkspaceController.beginWidgetMove(appWidgetId);
    }

    void removeDesktopWidget(final int appWidgetId) {
        hideAllPanels();
        mDesktopWorkspaceController.removeWidget(appWidgetId);
    }

    void resizeDesktopWidget(
            final int appWidgetId,
            final int columnDelta,
            final int rowDelta) {
        hideAllPanels();
        mDesktopWorkspaceController.resizeWidget(
                appWidgetId, columnDelta, rowDelta);
    }

    void openDesktopFile(final DesktopFile file) {
        mDesktopWorkspaceController.openFile(file);
    }

    void openDesktopFileWith(final DesktopFile file) {
        mDesktopWorkspaceController.openFileWith(file);
    }

    void shareDesktopFile(final DesktopFile file) {
        mDesktopWorkspaceController.shareFile(file);
    }

    void copyDesktopFile(final DesktopFile file, final boolean move) {
        mDesktopWorkspaceController.copyFile(file, move);
    }

    void pasteDesktopFiles() {
        hideAllPanels();
        mDesktopWorkspaceController.pasteFiles();
    }

    void openClipboardContent() {
        mDesktopWorkspaceController.openClipboardContent();
    }

    void shareClipboardContent() {
        mDesktopWorkspaceController.shareClipboardContent();
    }

    void copyDesktopFilePath(final DesktopFile file) {
        mDesktopWorkspaceController.copyFilePath(file);
    }

    void showDesktopFileProperties(final DesktopFile file) {
        mDesktopWorkspaceController.showFileProperties(file);
    }

    void showDesktopFileProperties(final ShellFileInfo file) {
        showDesktopDialog(host -> UiDialogs.builder(host)
                .setTitle(file.name)
                .setMessage(FilePropertiesFormatter.format(this, file))
                .setNeutralButton(
                        R.string.file_manager_copy_path,
                        (ignored, which) -> {
                            AndroidClipboardGateway.get(this).writeText(
                                    file.name, file.absolutePath, false);
                        })
                .setPositiveButton(android.R.string.ok, null)
                .create());
    }

    void showDesktopFolderShortcutProperties(
            final ShellFileInfo file,
            final DesktopFolderShortcut shortcut) {
        final StringBuilder message = new StringBuilder(
                FilePropertiesFormatter.format(this, file));
        message.append('\n').append(getString(
                R.string.desktop_shortcut_target,
                shortcut.targetPath));
        if (!shortcut.available) {
            message.append('\n').append(getString(
                    R.string.desktop_shortcut_unavailable));
        }
        showDesktopDialog(host -> UiDialogs.builder(host)
                .setTitle(shortcut.name)
                .setMessage(message)
                .setNeutralButton(
                        R.string.file_manager_copy_path,
                        (ignored, which) -> {
                            AndroidClipboardGateway.get(this).writeText(
                                    shortcut.name,
                                    shortcut.targetPath,
                                    false);
                        })
                .setPositiveButton(android.R.string.ok, null)
                .create());
    }

    void installDesktopApk(final DesktopFile file) {
        showDesktopDialog(host -> UiDialogs.builder(host)
                .setTitle(R.string.file_manager_install_title)
                .setMessage(getString(
                        R.string.file_manager_install_message,
                        ProfileSharedStorage.app().desktop
                                + "/" + file.relativePath))
                .setPositiveButton(
                        R.string.file_manager_install_apk,
                        (ignored, which) ->
                                mDesktopWorkspaceController.installApk(file))
                .setNegativeButton(android.R.string.cancel, null)
                .create());
    }

    void runDesktopScript(final DesktopFile file) {
        mDesktopWorkspaceController.runScript(file);
    }

    void setDesktopWallpaperFromFile(final DesktopFile file) {
        mDesktopWorkspaceController.setWallpaper(file);
    }

    void createDesktopFile(final boolean directory) {
        showDesktopNameDialog(
                directory
                        ? R.string.new_folder_title
                        : R.string.new_file_title,
                "",
                directory
                        ? R.string.new_folder_name_hint
                        : R.string.new_file_name_hint,
                name -> mDesktopWorkspaceController.createFile(
                        name, directory));
    }

    void createCommandApplication() {
        showDesktopDialog(host -> DesktopCommandApplicationDialog.create(
                host,
                DesktopCommandApplicationDialog.InitialValues.empty(
                        ProfileSharedStorage.app().desktop,
                        DesktopExecBackend.SHELL),
                () -> refreshDesktopFolder(true)));
    }

    void createCommandApplication(final DesktopFile file) {
        if (file == null || file.directory) {
            return;
        }
        final String absolutePath = ProfileSharedStorage.app().desktop
                + "/" + file.relativePath;
        showDesktopDialog(host -> DesktopCommandApplicationDialog.create(
                host,
                DesktopCommandApplicationDialog.InitialValues.fromFile(
                        file.name,
                        file.mimeType,
                        absolutePath,
                        false),
                () -> refreshDesktopFolder(true)));
    }

    void renameDesktopFile(final DesktopFile file) {
        showDesktopNameDialog(
                R.string.rename_desktop_entry_title,
                file.name,
                R.string.desktop_entry_name_hint,
                name -> mDesktopWorkspaceController.renameFile(
                        file, name));
    }

    void confirmDeleteDesktopFile(final DesktopFile file) {
        showDesktopDialog(host -> UiDialogs.builder(host)
                .setTitle(R.string.delete_desktop_entry_title)
                .setMessage(getString(
                        file.desktopEntry != null
                                ? R.string.delete_desktop_shortcut_message
                                : file.directory
                                        ? R.string.delete_desktop_folder_message
                                        : R.string.delete_desktop_file_message,
                        file.displayName()))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(
                        R.string.action_delete,
                        (confirmedDialog, which) ->
                                mDesktopWorkspaceController.deleteFile(file))
                .create());
    }

    void showStartSection(final int mode) {
        mStartMenuController.showSection(mode);
    }

    void showStartSection(final int mode, final boolean focusable) {
        mStartMenuController.showSection(mode, focusable);
    }

    void confirmForceStop(final ApplicationMenuActions.Stop action) {
        showDesktopDialog(host -> action.confirmation(host, () -> mAppTasks.forceStop(action)));
    }

    TaskRepository.TaskEntry findFirstTask(final AppItem app) {
        return mTaskSnapshots.findFirstTask(app);
    }

    static TaskRepository.TaskEntry findTask(
            final TaskRepository.Snapshot snapshot, final int taskId) {
        if (snapshot == null) {
            return null;
        }
        for (final TaskRepository.TaskEntry task : snapshot.tasks) {
            if (task.taskId == taskId) {
                return task;
            }
        }
        return null;
    }

    void renderApps() {
        if (mApplicationCatalog == null) {
            mApplicationCatalog = ApplicationCatalog.get(this);
            mApplicationCatalog.subscribe(mApplicationsChanged);
        }
        mApplicationCatalog.ensureAndroid();
        renderCatalogApps(false);
    }

    private void onApplicationsChanged() {
        if (!isActivityUnavailable()) renderCatalogApps(true);
    }

    private void renderCatalogApps(boolean onlyIfChanged) {
        if (!mApplicationCatalog.snapshot().android().ready()) return;
        final List<AppItem> apps = mApplicationCatalog.androidApps(isUniversalFreeformEnabled());
        if (onlyIfChanged && mLastApps == apps) return;
        mLastApps = apps;

        renderDesktop(apps);
    }

    private void renderDesktop(final List<AppItem> apps) {
        refreshDisplayProfile();
        renderDesktopIcons(apps);
        renderTaskbarPins(apps);
        renderStartMenuContent();
        refreshTaskSnapshot();
        refreshDesktopFolder(false);
    }

    void renderDesktopIcons(final List<AppItem> apps) {
        mDesktopWorkspaceController.render(apps);
    }

    void openDesktopFolder() {
        hideAllPanels();
        mDesktopWorkspaceController.openFolder();
    }

    void refreshDesktopFolder(final boolean force) {
        mDesktopWorkspaceController.refreshFolder(force);
    }

    List<DesktopApplicationRepository.Entry> getDesktopApplications() {
        return mDesktopWorkspaceController == null
                ? java.util.Collections.emptyList()
                : mDesktopWorkspaceController.desktopApplications();
    }

    private void showDesktopNameDialog(
            final int titleResId,
            final String initialValue,
            final int hintResId,
            final DesktopNameAction action) {
        showDesktopDialog(host -> {
            final EditText input = new EditText(host);
            input.setSingleLine(true);
            input.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            input.setHint(hintResId);
            input.setText(initialValue);
            input.setSelectAllOnFocus(true);
            final int padding = mUi.dp(20);
            final FrameLayout container = new FrameLayout(host);
            container.setPadding(padding, 0, padding, 0);
            container.addView(input, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT));
            final AlertDialog dialog = UiDialogs.builder(host)
                    .setTitle(titleResId)
                    .setView(container)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.action_create, null)
                    .create();
            dialog.setOnShowListener(ignored -> {
                final Button positive = dialog.getButton(
                        AlertDialog.BUTTON_POSITIVE);
                positive.setText(initialValue.length() == 0
                        ? R.string.action_create : R.string.action_rename);
                positive.setOnClickListener(view -> {
                    final String name = input.getText().toString().trim();
                    if (name.length() == 0) {
                        input.setError(getString(
                                R.string.desktop_entry_name_required));
                        return;
                    }
                    dialog.dismiss();
                    action.run(name);
                });
                input.requestFocus();
                final Window window = dialog.getWindow();
                if (window != null) {
                    window.setSoftInputMode(
                            WindowManager.LayoutParams
                                    .SOFT_INPUT_STATE_ALWAYS_VISIBLE);
                }
                input.post(() -> {
                    final InputMethodManager inputMethodManager =
                            host.getSystemService(InputMethodManager.class);
                    if (inputMethodManager != null) {
                        inputMethodManager.showSoftInput(
                                input, InputMethodManager.SHOW_IMPLICIT);
                    }
                });
            });
            return dialog;
        });
    }

    boolean showDesktopDialog(
            final DesktopDialogPresenter.Factory factory) {
        hideAllPanels();
        if (mDesktopPanelWindowController == null
                || !mDesktopPanelWindowController.showDialog(factory)) {
            setErrorStatus(
                    "PANEL-001",
                    getString(R.string.status_desktop_panel_unavailable));
            return false;
        }
        return true;
    }

    @FunctionalInterface
    private interface DesktopNameAction {
        void run(String name);
    }

    public void refreshTaskSnapshot() {
        mTaskSnapshots.refresh();
    }

    boolean isTaskbarTask(final TaskRepository.TaskEntry task) {
        return mTaskSnapshots.isTaskbarTask(task);
    }

    boolean isAltTabTask(final TaskRepository.TaskEntry task) {
        return isTaskbarTask(task)
                || (DesktopSelfTestController.isRunning()
                        && DesktopSelfTestComponents.isFixtureTask(task));
    }

    AppProfile appProfile() {
        return mLauncherApps.profile();
    }

    AppItem findOrLoadApp(final List<AppItem> apps, final AppIdentity application) {
        return mLauncherApps.findOrLoad(
                apps, application, isUniversalFreeformEnabled());
    }

    AppItem findOrLoadApp(
            final List<AppItem> apps,
            final TaskRepository.TaskEntry task) {
        return mLauncherApps.findOrLoadTask(apps, task, isUniversalFreeformEnabled());
    }

    AppItem findOrLoadApp(
            final List<AppItem> apps,
            final AppIdentity application,
            final AppLaunchTarget target) {
        return mLauncherApps.findOrLoad(
                apps, application, target, isUniversalFreeformEnabled());
    }

    void setPinned(final AppItem app, final boolean pinned) {
        mTaskbarController.setPinned(app.reference, app.recipe, pinned);
    }

    /** Pins or unpins a hosted application started by {@code recipe}. */
    void setPinned(final RecentApplicationStore.Entry recipe, final boolean pinned) {
        mTaskbarController.setPinned(GraphicalApplicationLaunch.reference(this, recipe), recipe, pinned);
    }

    boolean isDesktopShortcut(final AppItem app) {
        return mDesktopWorkspaceController.isDesktopShortcut(app);
    }

    void toggleDesktopShortcut(final AppItem app) {
        mDesktopWorkspaceController.toggleDesktopShortcut(app);
    }

    void addDesktopShortcut(
            final AppItem app,
            final AppShortcutAction shortcut) {
        mDesktopWorkspaceController.addDesktopShortcut(app, shortcut);
    }

    void focusTask(final AppItem app, final TaskRepository.TaskEntry task) {
        mAppTasks.focusTask(app, task);
    }

    void toggleTaskbarTask(
            final AppItem app,
            final TaskRepository.TaskEntry task) {
        if (task != null && !task.active) {
            mAltTabController.activateTask(task.taskId);
            return;
        }
        mAppTasks.toggleTaskbarTask(app, task);
    }

    void advanceAltTab(final boolean reverse) {
        mAltTabController.advance(reverse);
    }

    void finishAltTab() {
        mAltTabController.finish();
    }

    void cancelAltTabFromRuntime() {
        resetAltTabState();
        if (mTaskOverviewController.isVisible()) {
            hideAllPanels();
        }
    }

    void resetAltTabState() {
        mAltTabController.reset();
    }

    void openTaskFullscreen(final AppItem app,
            final TaskRepository.TaskEntry task) {
        mAppTasks.openTaskFullscreen(app, task);
    }

    int getOtherDisplayId(final TaskRepository.TaskEntry task) {
        return mAppTasks.getOtherDisplayId(task);
    }

    void moveTaskToOtherDisplay(
            final AppItem app,
            final TaskRepository.TaskEntry task) {
        mAppTasks.moveTaskToOtherDisplay(app, task);
    }

    void closeTask(final AppItem app, final TaskRepository.TaskEntry task) {
        mAppTasks.closeTask(app, task);
    }

    void toggleDesktopWorkspace() {
        mSystemActions.showDesktop();
    }

    void captureDesktopScreenshot() {
        mSystemActions.captureScreenshot();
    }

    void toggleDesktopRecording() {
        mSystemActions.toggleRecording();
    }

    void restoreLastVisibleWindows() {
        mAppTasks.restoreLastVisibleWindows();
    }

    void captureInteractionStackForPanel() {
        mAppTasks.captureInteractionStackForPanel();
    }

    TaskRepository.TaskEntry interactionActiveTask() {
        return mAppTasks.interactionActiveTask();
    }

    void arrangeTask(final TaskRepository.TaskEntry task, final DesktopWindowAction arrangement) {
        mAppTasks.arrangeTask(task, arrangement);
    }

    void backToTask(final TaskRepository.TaskEntry task) {
        mAppTasks.backToTask(task);
    }

    void renderTaskbarPins(final List<AppItem> apps) {
        mTaskbarController.renderPins(apps);
    }

    void renderStartMenuContent() {
        mStartMenuController.render();
    }

    void toggleStartMenu() {
        mStartMenuController.toggle();
    }

    /** The keyboard's Start key: the same toggle as the taskbar button. */
    void toggleStartFromShortcut() {
        captureInteractionStackForPanel();
        toggleStartMenu();
    }

    void showStartFromRuntime() {
        captureInteractionStackForPanel();
        setStartMenuVisible(true);
    }

    private void setStartMenuVisible(final boolean visible) {
        mStartMenuController.setVisible(visible);
    }

    void toggleSystemPanel() {
        mControlCenter.toggle();
    }

    /** A tray icon's own panel, beside {@code anchor}. */
    void toggleTrayPanel(final ControlCenterController.Page page, final View anchor) {
        mControlCenter.toggleFromTray(page, anchor);
    }

    ControlCenterController controlCenter() {
        return mControlCenter;
    }

    /** The taskbar's Control Center button, which Control Center opens beside; null without a taskbar. */
    View controlCenterButton() {
        return mTaskbarController == null ? null : mTaskbarController.controlCenterButton();
    }

    void openNetworkSettings() {
        mSystemActions.openNetworkSettings();
    }

    void openBluetoothSettings() {
        mSystemActions.openBluetoothSettings();
    }

    void openDeviceSetup() {
        mSystemActions.openDeviceSetup();
    }

    void openControlPanel() {
        mSystemActions.openControlPanel();
    }

    void openSettings() {
        mSystemActions.openSettings();
    }

    void openApplicationSettings(final AppIdentity application) {
        mSystemActions.openApplicationSettings(application);
    }

    void openFiles() {
        mSystemActions.openFiles();
    }

    void openConsole() {
        mSystemActions.openConsole();
    }

    void openTermuxConsole() {
        mSystemActions.openTermuxConsole();
    }

    void openConsole(
            final String directory,
            final String command,
            final String terminalId,
            final DesktopExecBackend backend) {
        android.content.Intent intent = command == null
                || command.isEmpty()
                ? CommandConsoleActivity.createIntentAtDirectory(
                        this, directory, backend)
                : CommandConsoleActivity.createPreparedCommandIntent(
                        this, command, directory, backend);
        if (terminalId != null && !terminalId.isEmpty()) {
            intent = CommandConsoleActivity.withTerminalId(intent, terminalId);
        }
        mSystemActions.openConsole(intent);
    }

    void openTaskManager() {
        mSystemActions.openTaskManager();
    }

    void openActivityExplorer() {
        mSystemActions.openActivityExplorer();
    }

    void invokeDesktopAction(final String actionId) {
        try {
            AndroidDesktopActionDispatcher.dispatch(
                    this,
                    AndroidDesktopActionCatalog.create(
                            actionId, null, "start"),
                    getCurrentDisplayId(),
                    result -> {
                        if (!result.success) {
                            setErrorStatus(
                                    "ANDROID-ACTION-001",
                                    result.message);
                        }
                    });
        } catch (Exception error) {
            showLaunchFailure(error);
        }
    }

    void launchInternalWindow(
            final android.content.Intent intent,
            final AppLaunchTarget target,
            final String label) {
        mAppTasks.launchInternalWindow(intent, target, label);
    }

    void toggleShortcutHelp() {
        mShortcutHelpController.toggle(
                mDesktopPanelWindowController,
                getDesktopPanelAreaBounds());
    }

    void hideAllPanels() {
        if (mTaskOverviewController != null) {
            mTaskOverviewController.cancelPendingShow();
        }
        if (mDesktopPanelWindowController != null) {
            mDesktopPanelWindowController.hideAll();
        }
    }

    void hideTopPanel() {
        if (mTaskOverviewController != null) {
            mTaskOverviewController.cancelPendingShow();
        }
        if (mDesktopPanelWindowController != null) {
            mDesktopPanelWindowController.hideTop();
        }
    }

    Rect getDesktopPanelAreaBounds() {
        return mDesktopLayout.panelAreaBounds();
    }

    Rect getDesktopWorkAreaBounds() {
        return mDesktopLayout.workAreaBounds();
    }

    /** Whether the title strip hosts maximized window controls; null until it can say. */
    Boolean hostsWindowControls() {
        return mTitleBand == null ? null : mTitleBand.hostsWindowControls();
    }

    int getPanelThickness(ShellPanel panel) {
        return mUi.dp(ShellPanelMetrics.resolve(panel.style(), isCompactDesktopPreview()).thickness());
    }

    void onTaskbarContentChanged() {
        if (mDesktopLayout != null) mDesktopLayout.refreshShellLayout();
    }

    void setTaskbarAutoHide(final boolean enabled, final Runnable completion) {
        saveTaskbarSetting(MagicDeskSettings.setTaskbarAutoHide(enabled), completion);
    }

    void setKeyboardOnAppDisplay(final boolean enabled, final Runnable completion) {
        saveTaskbarSetting(MagicDeskSettings.setKeyboardOnAppDisplay(enabled), completion);
    }

    private void saveTaskbarSetting(final boolean saved, final Runnable completion) {
        if (!saved) {
            setFailureStatus(R.string.settings_save_failed);
            completion.run();
            return;
        }
        DesktopRuntimeBridge.refreshSettings();
        MagicDeskRuntime.refreshSettings(completion);
    }

    DesktopViewport getDesktopViewport() {
        return mDesktopLayout.viewport();
    }

    Rect getTaskbarBounds() {
        return mDesktopLayout.taskbarBounds();
    }

    boolean automationUiVisible(DesktopUiSnapshot.Element element) {
        return switch (element) {
            case TASKBAR -> isTaskbarVisible();
            case START -> mStartMenuController != null && mStartMenuController.isVisible();
            case POPUP -> mDesktopPanelWindowController != null && mDesktopPanelWindowController.hasVisiblePanel();
            case WALLPAPER -> isDesktopWallpaperRendered();
        };
    }

    DesktopUiSnapshot getAutomationUiSnapshot() {
        final DesktopPanelWindowController panels = mDesktopPanelWindowController;
        return new DesktopUiSnapshot(
                !isActivityUnavailable() && isDesktopShell(),
                getCurrentDisplayId(),
                isTaskbarVisible(),
                getTaskbarBounds(),
                automationUiVisible(DesktopUiSnapshot.Element.START),
                automationUiVisible(DesktopUiSnapshot.Element.POPUP),
                panels == null ? null : panels.visibleBounds(),
                panels == null ? "" : panels.visibleTitle(),
                isDesktopWallpaperRendered(),
                isUsingFallbackDesktopWallpaper(),
                mTaskbarHost == null ? List.of() : mTaskbarHost.panels().stream()
                        .map(panel -> new DesktopUiSnapshot.Panel(panel.id(), panel.edge(),
                                panel.content(), panel.paint(), panel.output())).toList(),
                mDesktopLayout.shellLayout().observe());
    }

    List<PanelPixelReference.Point> getPanelRenderReference(boolean popup) {
        if (popup) return UiRenderReference.capture(mDesktopPanelWindowController == null
                ? null : mDesktopPanelWindowController.visiblePanel());
        if (!isTaskbarVisible() || mTaskbarHost == null) return List.of();
        var panels = mTaskbarHost.panels();
        if (panels.isEmpty()) return List.of();
        var result = new java.util.ArrayList<PanelPixelReference.Point>();
        int budget = 64 / panels.size();
        for (var panel : panels) {
            var points = UiRenderReference.capture(panel.view());
            if (points.size() < 8) return List.of();
            int count = Math.min(points.size(), budget);
            for (int i = 0; i < count; i++) result.add(points.get(i * (points.size() - 1) / Math.max(1, count - 1)));
        }
        return List.copyOf(result);
    }

    DesktopAutomationUiRegistry.Snapshot getAutomationUiElements(
            final String query,
            final boolean includeHidden) throws org.json.JSONException {
        if (mAutomationUi == null || isActivityUnavailable()) {
            return DesktopAutomationUiRegistry.Snapshot.UNAVAILABLE;
        }
        return mAutomationUi.snapshot(
                getCurrentDisplayId(), query, includeHidden);
    }

    DesktopAutomationUiRegistry.ActionResult invokeAutomationUiAction(
            final String elementId,
            final String action) throws org.json.JSONException {
        if (mAutomationUi == null || isActivityUnavailable()) {
            return new DesktopAutomationUiRegistry.ActionResult(
                    false, "desktop UI is unavailable", null);
        }
        return mAutomationUi.invoke(elementId, action);
    }

    DesktopAutomationUiRegistry automationUi() {
        return mAutomationUi;
    }

    void registerAutomationUiElement(
            final View view,
            final String id,
            final String role,
            final CharSequence label) {
        if (mAutomationUi != null) {
            mAutomationUi.register(view, id, role, label);
        }
    }

    void registerAutomationUiElement(
            final View view,
            final String id,
            final String role,
            final CharSequence label,
            final String packageName,
            final int taskId) {
        if (mAutomationUi != null) {
            mAutomationUi.register(
                    view, id, role, label, packageName, taskId);
        }
    }

    void updateDesktopControls() {
        mDesktopControls.update();
    }

    void setQuickControlsVisible(final boolean visible) {
        mDesktopControls.setQuickControlsVisible(visible);
    }

    void togglePhoneScreen() {
        mDesktopControls.togglePhoneScreen();
    }

    List<DesktopControlsController.PowerAction> powerActions() {
        return mDesktopControls.powerActions();
    }

    void populateAudioControls(final LinearLayout parent, final int spacing) {
        mDesktopControls.populateAudio(parent, spacing);
    }

    void populateDisplayControls(final LinearLayout parent, final int spacing) {
        mDesktopControls.populateDisplay(parent, spacing);
    }

    int getPreferredDesktopDpi() {
        return getDisplayProfile().dpi;
    }

    void setPreferredDesktopDpi(final int dpi) {
        final DisplayProfileStore.Profile profile = getDisplayProfile();
        profile.dpi = dpi;
        profile.dpiExplicit = true;
        saveDisplayProfile();
    }

    DisplayProfileStore.Profile getDisplayProfile() {
        return mDisplayProfiles.getProfile();
    }

    private void refreshDisplayProfile() {
        mDisplayProfiles.refreshForDisplay();
    }

    String getDisplayProfileLabel() {
        return mDisplayProfiles.getDisplayLabel();
    }

    void saveDisplayProfile() {
        mDisplayProfiles.save();
    }

    @Override
    public void onDisplayProfileReset() {
        mDesktopWorkspaceController.resetDisplayProfile();
    }

    DesktopContextMenuController contextMenus() { return mContextMenuController; }

    void launchDefault(final AppItem app) {
        mAppTasks.launchDefault(app);
    }

    void launchForPresentation(
            final AppItem app,
            final DesktopLaunchPresentation presentation,
            final Runnable onPrepared,
            final DesktopActivityLaunchResult.Completion completion) {
        mAppTasks.launchForPresentation(
                app, presentation, onPrepared, completion);
    }

    void launchFloating(final AppItem app) {
        mAppTasks.launchFloating(app);
    }

    void launchWindowed(final AppItem app) {
        mAppTasks.launchWindowed(app);
    }

    void launchNewWindow(final AppItem app) {
        mAppTasks.launchNewWindow(app);
    }

    void launchShortcut(
            final AppItem app,
            final AppShortcutAction shortcut) {
        mAppTasks.launchShortcut(app, shortcut);
    }

    void launchShortcut(
            final AppItem app,
            final AppShortcutAction shortcut,
            final DesktopLaunchMode launchMode) {
        mAppTasks.launchShortcut(app, shortcut, launchMode);
    }

    void launchShortcut(
            final AppItem app,
            final AppShortcutAction shortcut,
            final DesktopLaunchMode launchMode,
            final DesktopActivityLaunchResult.Completion completion) {
        mAppTasks.launchShortcut(app, shortcut, launchMode, completion);
    }

    void launchShortcut(
            final AppItem app,
            final AppShortcutAction shortcut,
            final DesktopActivityLaunchResult.Completion completion) {
        mAppTasks.launchShortcut(
                app, shortcut, DesktopLaunchMode.AUTO, completion);
    }

    boolean launchDesktopShortcut(
            final DesktopApplicationShortcut shortcut) {
        return mLaunchCoordinator.launchShortcut(shortcut);
    }

    boolean launchDesktopShortcut(
            final DesktopApplicationShortcut shortcut,
            final DesktopLaunchArguments arguments,
            final String desktopFilePath) {
        return mLaunchCoordinator.launchShortcut(
                shortcut, arguments, desktopFilePath);
    }

    void launchResolvedAndroidIntent(
            final AppItem app,
            final String name,
            final Intent intent,
            final AppLaunchTarget taskTarget,
            final DesktopLaunchPresentation presentation,
            final AndroidLaunchSpec.Delivery delivery,
            final DesktopActivityLaunchResult.Completion completion) {
        mAppTasks.launchIntent(
                app,
                name,
                intent,
                taskTarget,
                presentation,
                delivery,
                completion);
    }

    void launchResolvedPendingActivity(
            final AppItem app,
            final String name,
            final android.app.PendingIntent pendingIntent,
            final AppLaunchTarget taskTarget,
            final DesktopLaunchPresentation presentation,
            final DesktopActivityLaunchResult.Completion completion) {
        mAppTasks.launchPendingActivity(
                app,
                name,
                pendingIntent,
                taskTarget,
                presentation,
                completion);
    }

    boolean launchDesktopWebShortcut(final DesktopWebShortcut shortcut) {
        if (shortcut == null) {
            return false;
        }
        final DesktopApplicationShortcut resolved =
                shortcut.resolveApplicationShortcut(getPackageManager());
        if (resolved != null && launchDesktopShortcut(resolved)) {
            return true;
        }
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(getCurrentDisplayId());
        try {
            startActivity(shortcut.createViewIntent(), options.toBundle());
            return true;
        } catch (RuntimeException error) {
            setErrorStatus(
                    "APP-LAUNCH-003",
                    getString(R.string.status_launch_failed, shortcut.name),
                    "url=" + shortcut.url,
                    error);
            return false;
        }
    }

    boolean launchAutomationRequest(
            final DesktopLaunchRequest request,
            final DesktopActivityLaunchResult.Completion completion) {
        return mLaunchCoordinator.launch(request, completion);
    }

    void openFilesAt(final String path) {
        launchInternalWindow(
                FileManagerActivity.createIntent(this, path),
                BuiltInDesktopAppCatalog.filesTarget(),
                getString(R.string.file_manager_title));
    }

    void openAppInfo(final AppItem app) {
        mAppTasks.openAppInfo(app);
    }

    void launchFullscreen(final AppItem app) {
        mAppTasks.launchFullscreen(app);
    }

    void setTaskbarVisible(final boolean visible) {
        // Keep policy separate from presentation: auto-hide may collapse a
        // policy-visible taskbar to its reveal edge.
        final boolean changed = mTaskbarVisible != visible;
        mTaskbarVisible = visible;
        if (mTaskbarRevealController != null) {
            mTaskbarRevealController.setPolicyVisible(visible);
        } else {
            mTaskbarController.setVisible(visible);
        }
        if (changed) {
            DesktopSelfTestHostObserver.noteTaskbarVisibilityChanged(
                    this, visible);
            try {
                DesktopAutomationEventJournal.record(
                        "ui",
                        visible ? "taskbar_shown" : "taskbar_hidden",
                        true,
                        "display=" + getCurrentDisplayId(),
                        new org.json.JSONObject()
                                .put("displayId", getCurrentDisplayId())
                                .put("visible", visible));
            } catch (org.json.JSONException ignored) {
                DesktopAutomationEventJournal.record(
                        "ui",
                        visible ? "taskbar_shown" : "taskbar_hidden",
                        true,
                        "display=" + getCurrentDisplayId());
            }
        }
    }

    void revealTaskbar() {
        if (hasRequiredHomeLease() && mTaskbarRevealController != null) {
            mTaskbarRevealController.reveal();
        }
    }

    boolean isTaskbarVisible() {
        return mTaskbarVisible;
    }

    void refreshSettings() {
        final MagicDeskSettings.Values settings = MagicDeskSettings.load();
        mTaskbarAutoHide = settings.taskbarAutoHide;
        if (mDesktopLayout != null) {
            mDesktopLayout.refreshShellLayout();
        }
        if (mTaskbarRevealController != null) {
            mTaskbarRevealController.setAutoHide(mTaskbarAutoHide);
        }
        if (mDesktopWorkspaceController != null) {
            mDesktopWorkspaceController.refreshSettings(settings);
        }
    }

    void closeDesktop() {
        mSessionController.closeDesktop();
    }

    /** Closes the phone Desktop to Android's restored HOME; applications keep running. */
    void returnToAndroid() {
        hideAllPanels();
        mSessionController.returnToAndroid();
    }

    void applyDensity(final int dpi) {
        retainControlCenterAcrossDensityChange(dpi);
        mDisplayDensityController.apply(dpi);
    }

    void applyRecommendedDensity() {
        retainControlCenterAcrossDensityChange(getRecommendedDesktopDpi());
        mDisplayDensityController.applyRecommended();
    }

    void resetDensity() {
        retainControlCenterAcrossDensityChange(DesktopPreferences.SYSTEM_DESKTOP_DPI);
        mDisplayDensityController.reset();
    }

    /**
     * A density change recreates the Desktop; the Control Center then reopens on the page
     * that requested it. A request that keeps the density leaves no page to reopen later.
     */
    private void retainControlCenterAcrossDensityChange(final int dpi) {
        if (mControlCenter == null || !ShellAccess.isReady()) return;
        final boolean changes = dpi == DesktopPreferences.SYSTEM_DESKTOP_DPI
                ? getPreferredDesktopDpi() != DesktopPreferences.SYSTEM_DESKTOP_DPI
                : dpi != getResources().getConfiguration().densityDpi;
        if (changes) mControlCenter.retainPageForRelaunch();
    }

    int getRecommendedDesktopDpi() {
        return mDisplayProfiles.getRecommendedDpi();
    }

    private void ensurePreferredDesktopDensity() {
        mDisplayDensityController.ensurePreferred();
    }

    void showLaunchFailure(final Exception e) {
        Log.w(TAG, "launch failed", e);
        final String message = conciseLaunchFailure(e);
        final String userMessage = getString(
                R.string.status_launch_failed, message);
        CompatibilityDiagnostics.record(
                "APP-LAUNCH-001",
                userMessage,
                "activityDisplay=" + getCurrentDisplayId()
                        + ", "
                        + CompatibilityDiagnostics
                                .desktopTaskRuntimeDetail(),
                e);
        Toast.makeText(this, userMessage, Toast.LENGTH_LONG).show();
    }

    private static String conciseLaunchFailure(final Throwable error) {
        String message = ShellAccess.usefulMessage(error).trim();
        final int remoteStack = message.indexOf(": Remote stack trace:");
        if (remoteStack >= 0) {
            message = message.substring(0, remoteStack);
        }
        final int newline = message.indexOf('\n');
        return newline < 0 ? message : message.substring(0, newline).trim();
    }

    void openDiagnostics() {
        mSystemActions.openDiagnostics();
    }

    public int getCurrentDisplayId() {
        final Display display = getWindowManager().getDefaultDisplay();
        return display == null ? 0 : display.getDisplayId();
    }

    @Override
    public DesktopDisplayOutput getDesktopOutput() {
        return mDisplayTarget == null ? null : mDisplayTarget.output;
    }

    @Override
    public DesktopSessionPolicy getSessionPolicy() {
        return mSessionPolicy;
    }

    static void setLaunchWindowingMode(
            final ActivityOptions options,
            final int value) {
        try {
            FrameworkActivityLaunchApi.setWindowingMode(options, value);
        } catch (ReflectiveOperationException e) {
            Log.w(TAG, "setLaunchWindowingMode unavailable", e);
        } catch (RuntimeException e) {
            Log.w(TAG, "setLaunchWindowingMode failed", e);
        }
    }

    private boolean isUniversalFreeformEnabled() {
        return Settings.Global.getInt(getContentResolver(),
                "enable_freeform_support", 0) == 1
                && Settings.Global.getInt(getContentResolver(),
                "force_resizable_activities", 0) == 1;
    }


    public void setErrorStatus(final String code, final String message) {
        setErrorStatus(code, message, "", null);
    }

    public void setErrorStatus(final String code, final String message,
            final String technicalDetail, final Throwable error) {
        CompatibilityDiagnostics.record(code, message, technicalDetail, error);
        setFailureStatus(message + " [" + code + "]");
    }

    void setFailureStatus(final int stringResId) {
        setFailureStatus(getString(stringResId));
    }

    /** A failed user action has no other visible result, so it is reported in a toast. */
    void setFailureStatus(final String text) {
        if (isActivityUnavailable()) return;
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show();
    }

    private int desktopDp(final int normalValue, final int compactValue) {
        return mUi.desktopDp(
                normalValue, compactValue, isCompactDesktopPreview());
    }

    boolean isCompactDesktopPreview() {
        return getResources().getConfiguration().screenWidthDp < 700;
    }

    @Override
    public Activity sessionActivity() {
        return this;
    }

    @Override
    public void showSessionStatus(final String message) {
    }

    @Override
    public void showSessionError(
            final String code,
            final String message,
            final Throwable error) {
        setErrorStatus(code, message, "", error);
    }

}
