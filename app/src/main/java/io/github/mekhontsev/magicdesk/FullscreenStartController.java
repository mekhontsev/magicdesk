package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.util.Collections;
import java.util.List;

/** Fullscreen Start, hosted either by HOME or by the independent Apps Activity. */
final class FullscreenStartController implements StartMenuContent.Host {
    enum HostMode { APPS, LAUNCHER, SESSION_HOME }
    private final Activity mActivity;
    private final int mDisplayId;
    private final boolean mHome;
    private final HostMode mMode;

    private FrameLayout mRoot;
    private ImageButton mCloseDesktop;
    private ImageButton mTouchpad;
    private boolean mClosing;
    private boolean mLaunching;
    private StartMenuContent mStart;
    private final DesktopAutomationUiRegistry mAutomation = new DesktopAutomationUiRegistry();
    private final ApplicationCatalog mCatalog;
    private List<StartMenuEntry> mRunningEntries = Collections.emptyList();
    private String mRunningError = "";
    private boolean mRunningLoading;
    private int mRunningGeneration;
    private boolean mStarted;
    private final OnBackInvokedCallback mBackCallback = this::back;

    private void back() {
        // Back clears navigation within Start but never finishes HOME.
        if (!mHome) {
            mActivity.finish();
        } else if (mStart != null) {
            mStart.showSection(StartMenuContent.MENU_APPS);
        }
    }

    FullscreenStartController(final Activity activity, final HostMode mode) {
        mActivity = activity;
        mCatalog = ApplicationCatalog.get(activity);
        mMode = mode;
        mHome = mode != HostMode.APPS;
        mDisplayId = activity.getDisplay().getDisplayId();
        if (mHome) { activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER); }
        activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, mBackCallback);
        mRoot = new FrameLayout(activity);
        activity.setContentView(mRoot, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        showHome();
        if (mHome) { applyHomeIntent(true); }
        MagicDeskRuntime.startTools(activity, false);
    }

    static boolean canHost(final Activity activity) {
        final DesktopHomeRoleLease.State lease = activeLease();
        return lease != null && lease.homeRole && activity.getDisplay() != null
                && lease.targetForDisplay(activity.getDisplay().getDisplayId()) == null;
    }

    static boolean isReleasing() {
        final DesktopHomeRoleLease.State lease = DesktopHomeRoleLease.snapshot();
        return lease != null && lease.phase == DesktopHomeRoleLease.Phase.RELEASING;
    }

    void newIntent(final Intent intent) {
        mActivity.setIntent(intent);
        applyHomeIntent(false);
        refreshCloseAction();
    }

    void start() {
        mStarted = true;
        DesktopRuntimeBridge.registerUiWindow(mActivity.getWindow(), mAutomation);
    }

    void stop() {
        mStarted = false;
        ++mRunningGeneration;
        mRunningLoading = false;
        ResourceCleanup.run(() -> DesktopRuntimeBridge.unregisterUiWindow(mActivity.getWindow()), mStart::pause);
    }

    void resume() {
        refreshCloseAction();
        mStart.prepare(true);
        loadRunning();
    }

    void destroy() {
        ResourceCleanup.run(() -> DesktopRuntimeBridge.unregisterUiWindow(mActivity.getWindow()), mStart::release,
                () -> mActivity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(mBackCallback));
    }

    private void showHome() {
        mRoot.removeAllViews();
        mRoot.setBackgroundColor(Color.TRANSPARENT);

        final LinearLayout content = new LinearLayout(mActivity);
        content.setOrientation(LinearLayout.VERTICAL);
        UiAppearance.background(content, UiColor.PANEL);
        SystemBarInsets.addToPadding(content, true);

        final DesktopUiFactory ui = new DesktopUiFactory(mActivity);
        mStart = new StartMenuContent(mActivity, ui, StartMenuScope.APPLICATIONS, this);
        content.addView(mStart.create(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final LinearLayout actions = new LinearLayout(mActivity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(dp(14), 0, dp(14), dp(12));
        addAction(actions, ui, R.drawable.ic_settings,
                R.string.action_open_control_panel, "phone.controls",
                () -> PhoneControlPanelLauncher.open(mActivity));
        mTouchpad = addAction(actions, ui, R.drawable.ic_touchpad,
                R.string.action_open_touchpad, "phone.touchpad",
                DesktopOperations::openTouchpad);
        mCloseDesktop = ui.menuIconButton(R.drawable.ic_close, R.string.action_close_desktop);
        actions.addView(mCloseDesktop, actionParams());
        mCloseDesktop.setOnClickListener(view -> closeDesktop());
        mAutomation.register(mCloseDesktop, "phone.close_desktop", "button",
                mActivity.getString(R.string.action_close_desktop));
        content.addView(actions);

        mRoot.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        refreshCloseAction();
    }

    private ImageButton addAction(final LinearLayout parent, final DesktopUiFactory ui,
            final int icon, final int label, final String id, final Runnable action) {
        final ImageButton button = ui.menuIconButton(icon, label);
        button.setOnClickListener(view -> action.run());
        parent.addView(button, actionParams());
        mAutomation.register(button, id, "button", mActivity.getString(label));
        return button;
    }

    private LinearLayout.LayoutParams actionParams() {
        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, dp(48), 1f);
        params.setMargins(dp(3), 0, dp(3), 0);
        return params;
    }

    @Override public ApplicationCatalog.Snapshot catalog() { return mCatalog.snapshot(); }
    @Override public List<AppItem> apps() { return mCatalog.androidApps(false); }
    @Override public boolean hasRunningSection() { return true; }
    @Override public List<StartMenuEntry> runningEntries() {
        if (!ShellAccess.isReady() || !hostAvailable()) return List.of();
        final List<StartMenuEntry> entries = new java.util.ArrayList<>();
        for (final var entry : mRunningEntries) {
            final var task = entry.task;
            final String placement = mActivity.getString(task.displayId == mStart.destination().displayId()
                    ? R.string.display_show_task : R.string.display_move_task, task.displayId, task.taskId);
            entries.add(StartMenuEntry.task(entry.app, task, entry.label,
                    entry.detail.isEmpty() ? placement : entry.detail + " | " + placement));
        }
        return entries;
    }
    @Override public List<StartMenuEntry> entries(int section) {
        final List<StartMenuEntry> entries = new java.util.ArrayList<>(StartMenuContent.Host.super.entries(section));
        if (section == StartMenuContent.MENU_APPS) {
            entries.add(0, StartMenuEntry.terminals(mActivity.getString(R.string.terminal_sessions)));
        }
        return entries;
    }
    @Override public String runningAppsError() { return mRunningError; }
    @Override public void onSectionShown(final int section) {
        if (section == StartMenuContent.MENU_RUNNING) {
            loadRunning();
        }
    }
    @Override public DesktopAutomationUiRegistry automation() { return mAutomation; }
    @Override public void dismiss() {
        if (mHome) { mStart.showSection(StartMenuContent.MENU_APPS); }
        else { mActivity.finish(); }
    }

    @Override public void appContext(android.view.View view, StartMenuEntry entry, Runnable removeRecent) {
        view.setOnContextClickListener(anchor -> anchor.performLongClick());
        view.setOnLongClickListener(anchor -> {
            final var menu = new ApplicationContextMenu(mActivity, anchor, entry.label,
                    entry.task == null && BuiltInDesktopAppCatalog.supportsMultipleWindows(entry.app.launchTarget), mAutomation);
            final StartDisplaySelector.Target target = mStart.destination();
            final DesktopLaunchPresentation selected = mStart.presentation();
            StartLaunchControls.addMenuItems(menu, target, selected,
                    (destination, presentation) -> open(entry, destination, presentation));
            if (!BuildConfig.APPLICATION_ID.equals(entry.app.packageName)) {
                menu.add(R.string.app_presentation_scale, DesktopRuntimeBridge.hasWorkspace(target.displayId()), () -> {
                    ToolApplications.openSibling(mActivity,
                            AppPresentationSettingsActivity.createIntent(mActivity, entry.app.identity),
                            error -> {
                                if (error != null) Toast.makeText(mActivity,
                                        ShellAccess.usefulMessage(error), Toast.LENGTH_LONG).show();
                            });
                });
            }
            if (removeRecent != null) menu.add(R.string.action_remove_recent, removeRecent);
            menu.add(R.string.action_app_info, () -> ApplicationMenuActions.openInfo(mActivity, entry.app.identity,
                    mDisplayId, message -> Toast.makeText(mActivity, message, Toast.LENGTH_LONG).show()));
            final var stop = ApplicationMenuActions.Stop.forEntry(entry.app, entry.task);
            if (stop != null) menu.add(stop.label(), UiColor.DANGER, stop.enabled(),
                    () -> stop.confirmation(mActivity, () -> forceStop(stop)).show());
            menu.show();
            return true;
        });
    }

    private void forceStop(ApplicationMenuActions.Stop stop) {
        stop.execute(result -> mActivity.runOnUiThread(() -> {
            if (!mStarted || !hostAvailable()) return;
            Toast.makeText(mActivity, result.success
                    ? mActivity.getString(R.string.status_app_force_stopped, stop.app().label)
                    : mActivity.getString(R.string.status_force_stop_failed, result.message),
                    Toast.LENGTH_SHORT).show();
            loadRunning();
        }));
    }

    @Override
    public void open(StartMenuEntry result, StartDisplaySelector.Target target,
            DesktopLaunchPresentation presentation) {
        if (!canLaunch() || mLaunching) { return; }
        mLaunching = true;
        if (mHome && mDisplayId == android.view.Display.DEFAULT_DISPLAY) {
            PhoneTouchpadController.release(MagicDeskRuntime.inputDisplayId());
        }
        StartEntryLauncher.open(mActivity, result, target, presentation, this::canLaunch,
                () -> { mLaunching = false; }, error -> {
                    mLaunching = false;
                    CompatibilityDiagnostics.record("START-LAUNCH-001",
                            "Could not launch Start item", result.stableKey(), error);
                    Toast.makeText(mActivity, ShellAccess.usefulMessage(error), Toast.LENGTH_LONG).show();
                });
    }

    private boolean canLaunch() {
        return !mActivity.isFinishing() && !mActivity.isDestroyed() && !mClosing
                && hostAvailable();
    }

    private void applyHomeIntent(final boolean initialLaunch) {
        final Intent intent = mActivity.getIntent();
        final boolean showRecent = mMode == HostMode.SESSION_HOME && intent != null
                && intent.getBooleanExtra(PhoneHomeActivity.EXTRA_SHOW_RECENT, false);
        // Initial session HOME permits automatic touchpad startup. Explicit
        // HOME/Recents navigation, including a cold Recents launch, retires it.
        if (!initialLaunch || showRecent) {
            final DesktopHomeRoleLease.State lease = activeLease();
            if (lease != null) {
                if (mDisplayId == android.view.Display.DEFAULT_DISPLAY) {
                    PhoneTouchpadController.release(MagicDeskRuntime.inputDisplayId());
                }
            }
        }
        if (showRecent) {
            intent.removeExtra(PhoneHomeActivity.EXTRA_SHOW_RECENT);
            mStart.showSection(StartMenuContent.MENU_RUNNING);
        }
    }

    private void loadRunning() {
        if (!ShellAccess.isReady()) {
            ++mRunningGeneration;
            mRunningLoading = false;
            mRunningEntries = Collections.emptyList();
            mRunningError = mActivity.getString(R.string.capability_access_required);
            return;
        }
        final DesktopHomeRoleLease.State lease = activeLease();
        if (!mStarted || mRunningLoading || !hostAvailable()) {
            return;
        }
        final int generation = ++mRunningGeneration;
        mRunningLoading = true;
        final var apps = apps();
        // Snapshot and metadata resolution share the worker. Rendering never queries packages.
        TaskCommandQueue.execute(() -> {
            final TaskRepository.Snapshot snapshot = mHome
                    ? TaskRepository.loadNow(mDisplayId) : TaskRepository.loadAllNow();
            final List<StartMenuEntry> entries = new java.util.ArrayList<>();
            String error = snapshot.available ? "" : snapshot.error;
            if (snapshot.available) try {
                final var repository = new LauncherAppRepository(mActivity);
                for (final var task : RunningTasks.select(snapshot.tasks, repository.profile(),
                        mHome ? mDisplayId : -1, mHome && lease != null ? lease.previousHome.packageName : null)) {
                    final AppItem app = repository.findOrLoadTask(apps, task, false);
                    if (app != null) {
                        var labels = TaskTitle.describe(mActivity, app, task);
                        entries.add(StartMenuEntry.task(app, task, labels.title(), labels.detail()));
                    }
                }
            } catch (RuntimeException failure) {
                entries.clear();
                error = ShellAccess.usefulMessage(failure);
            }
            final String loadError = error;
            mActivity.runOnUiThread(() -> {
                    if (generation != mRunningGeneration || !mStarted
                            || mActivity.isFinishing() || mActivity.isDestroyed()) {
                        return;
                    }
                    mRunningLoading = false;
                    if (!hostAvailable()) {
                        return;
                    }
                    mRunningEntries = List.copyOf(entries);
                    mRunningError = loadError.isEmpty() ? ""
                            : mActivity.getString(R.string.phone_recent_unavailable, loadError);
                    mStart.prepare(true);
                });
        });
    }

    private void closeDesktop() {
        if (!mClosing) { DesktopWorkspacePicker.select(mActivity, this::closeDesktop); }
    }

    private void closeDesktop(final DesktopDisplayTarget target) {
        if (mClosing) {
            return;
        }
        final DesktopHomeRoleLease.State lease = activeLease();
        if (lease == null) {
            refreshCloseAction();
            return;
        }
        mClosing = true;
        mCloseDesktop.setEnabled(false);
        mCloseDesktop.setContentDescription(mActivity.getString(R.string.status_desktop_closing));
        DesktopOperations.closeDesktop(
                target,
                DesktopCloseMode.HOME,
                success -> mActivity.runOnUiThread(() -> {
                    if (mActivity.isFinishing() || mActivity.isDestroyed()) {
                        return;
                    }
                    if (!hostAvailable()) {
                        mActivity.finishAndRemoveTask();
                        return;
                    }
                    mClosing = false;
                    mCloseDesktop.setContentDescription(mActivity.getString(R.string.action_close_desktop));
                    refreshCloseAction();
                }));
    }

    private void refreshCloseAction() {
        if (mTouchpad != null) {
            mTouchpad.setEnabled(PhoneTouchpadController.canOpen());
        }
        if (mCloseDesktop == null || mClosing) {
            return;
        }
        mCloseDesktop.setEnabled(activeLease() != null);
    }

    private boolean hostAvailable() {
        return mMode != HostMode.SESSION_HOME || canHost(mActivity);
    }

    private static DesktopHomeRoleLease.State activeLease() {
        final DesktopHomeRoleLease.State lease =
                DesktopHomeRoleLease.snapshot();
        return lease != null && lease.phase == DesktopHomeRoleLease.Phase.ACTIVE
                ? lease : null;
    }

    private int dp(final int value) {
        return Math.round(value * mActivity.getResources().getDisplayMetrics().density);
    }
}
